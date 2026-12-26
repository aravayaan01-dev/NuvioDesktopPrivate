package com.nuvio.app.features.player.desktop

import co.touchlab.kermit.Logger
import com.sun.jna.Library
import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.Structure
import com.sun.jna.ptr.PointerByReference
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.util.Collections
import java.util.LinkedHashMap
import java.util.Locale
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import javax.imageio.IIOImage
import javax.imageio.ImageIO
import javax.imageio.ImageWriteParam

/**
 * Generates seek-preview JPEG thumbnails locally when Seekr.tv is unavailable.
 *
 * Uses the already-bundled libmpv library (Windows libmpv-2.dll, macOS libmpv.2.dylib,
 * Linux libmpv.so.2) via JNA software rendering (MPV_RENDER_API_TYPE_SW) so no extra
 * binaries or native bridge recompilation are needed on Windows or macOS.
 *
 * Served only on 127.0.0.1 with a random per-session token.
 */
internal object LocalSeekThumbnailGenerator {
    private const val THUMB_WIDTH = 320
    private const val THUMB_HEIGHT = 180
    private const val BYTES_PER_PIXEL = 4
    private const val BUCKET_MS = 5_000L
    private const val MAX_CACHE_ENTRIES = 120
    private const val JPEG_QUALITY = 0.78f

    // mpv/client.h event IDs
    private const val MPV_EVENT_NONE = 0
    private const val MPV_EVENT_SHUTDOWN = 1
    private const val MPV_EVENT_END_FILE = 7
    private const val MPV_EVENT_FILE_LOADED = 8
    private const val MPV_EVENT_PLAYBACK_RESTART = 21

    // mpv/render.h param types
    private const val MPV_RENDER_PARAM_INVALID = 0
    private const val MPV_RENDER_PARAM_API_TYPE = 1
    private const val MPV_RENDER_PARAM_SW_SIZE = 17
    private const val MPV_RENDER_PARAM_SW_FORMAT = 18
    private const val MPV_RENDER_PARAM_SW_STRIDE = 19
    private const val MPV_RENDER_PARAM_SW_POINTER = 20
    private const val MPV_RENDER_UPDATE_FRAME = 1L

    private val log = Logger.withTag("LocalSeekThumbs")
    private val rng = SecureRandom()

    private val lock = Any()
    private var server: HttpServer? = null
    private var serverPort: Int = 0
    private var sessionToken: String = ""
    private var currentSourceUrl: String = ""
    private var currentHeaders: List<String> = emptyList()
    private var sourceGeneration: Long = 0L
    @Volatile private var generationEnabled: Boolean = true
    @Volatile private var prefetchAllowed: Boolean = false
    @Volatile private var playbackPaused: Boolean = false
    @Volatile private var currentPositionMs: Long = 0L
    @Volatile private var currentDurationMs: Long = 0L
    @Volatile private var prefetchScheduledGen: Long = -1L

    private val latestRequestId = AtomicLong(0L)
    private val worker = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "nuvio-local-seek-thumbs").apply { isDaemon = true }
    }
    private val prefetchExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "nuvio-seek-thumbs-prefetch").apply { isDaemon = true }
    }

    private val cache: MutableMap<String, ByteArray> = Collections.synchronizedMap(
        object : LinkedHashMap<String, ByteArray>(MAX_CACHE_ENTRIES + 1, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ByteArray>?): Boolean =
                size > MAX_CACHE_ENTRIES
        },
    )

    // Owned exclusively by [worker] thread
    private var mpvLib: MpvLibrary? = null
    private var mpvHandle: Pointer? = null
    private var renderCtx: Pointer? = null
    private var loadedSourceUrl: String = ""
    private var loadedGeneration: Long = -1L
    private var apiTypeMem: Memory? = null
    private var swFormatMem: Memory? = null
    private var swSizeMem: Memory? = null
    private var swStrideMem: Memory? = null
    private var pixelBufferMem: Memory? = null
    private var alignedPixelPtr: Pointer? = null
    private var rowStrideBytes: Int = 0

    @Volatile
    private var mpvUnavailableLogged = false

    fun configureSource(sourceUrl: String, headerLines: List<String>) {
        synchronized(lock) {
            if (sourceUrl == currentSourceUrl && headerLines == currentHeaders) return
            currentSourceUrl = sourceUrl
            currentHeaders = headerLines
            sourceGeneration++
            prefetchScheduledGen = -1L
            cache.clear()
        }
    }

    fun updateGenerationState(
        generateLocally: Boolean,
        seekrUnavailable: Boolean,
        isPaused: Boolean,
        positionMs: Long,
        durationMs: Long,
    ) {
        generationEnabled = generateLocally
        val shouldPrefetch = generateLocally && seekrUnavailable && isPaused && durationMs > 30_000L
        prefetchAllowed = shouldPrefetch
        playbackPaused = isPaused
        currentPositionMs = positionMs.coerceAtLeast(0L)
        currentDurationMs = durationMs.coerceAtLeast(0L)

        if (!shouldPrefetch) return
        val gen: Long
        val srcUrl: String
        val headers: List<String>
        synchronized(lock) {
            if (currentSourceUrl.isBlank() || prefetchScheduledGen == sourceGeneration) return
            gen = sourceGeneration
            srcUrl = currentSourceUrl
            headers = currentHeaders
            prefetchScheduledGen = gen
        }

        // Nuvio Enhanced-style pause pre-generation: fill nearby & evenly spaced keyframes into cache
        // while paused, yielding immediately if the user resumes playback or hovers to scrub.
        prefetchExecutor.execute {
            val pos = currentPositionMs
            val dur = currentDurationMs
            val targets = buildList {
                val offsets = listOf(0L, 15_000L, -15_000L, 45_000L, -45_000L, 90_000L, -90_000L, 180_000L, -180_000L)
                offsets.forEach { delta ->
                    val t = (pos + delta).coerceIn(0L, dur)
                    add(((t + BUCKET_MS / 2L) / BUCKET_MS) * BUCKET_MS)
                }
                val step = (dur / 10L).coerceAtLeast(30_000L)
                var cursor = step
                while (cursor < dur && size < 16) {
                    add(((cursor + BUCKET_MS / 2L) / BUCKET_MS) * BUCKET_MS)
                    cursor += step
                }
            }.distinct()

            for (targetMs in targets) {
                if (!prefetchAllowed || !playbackPaused || !generationEnabled) break
                synchronized(lock) {
                    if (gen != sourceGeneration) return@execute
                }
                val cacheKey = "$gen:$targetMs"
                if (cache.containsKey(cacheKey)) continue
                val reqBefore = latestRequestId.get()
                val future = CompletableFuture<ByteArray?>()
                worker.execute {
                    if (latestRequestId.get() != reqBefore || !prefetchAllowed) {
                        future.complete(null)
                        return@execute
                    }
                    val jpeg = runCatching {
                        extractFrameOnWorker(
                            requestId = reqBefore,
                            generation = gen,
                            sourceUrl = srcUrl,
                            headerLines = headers,
                            targetMs = targetMs,
                        )
                    }.getOrNull()
                    if (jpeg != null) {
                        cache[cacheKey] = jpeg
                    }
                    future.complete(jpeg)
                }
                runCatching { future.get(7, TimeUnit.SECONDS) }
                runCatching { Thread.sleep(150) }
            }
        }
    }

    fun getPreviewBaseUrl(): String {
        if (!generationEnabled) return ""
        synchronized(lock) {
            if (currentSourceUrl.isBlank()) return ""
            if (server == null) {
                startServerLocked()
            }
            if (serverPort <= 0 || sessionToken.isBlank()) return ""
            return "http://127.0.0.1:$serverPort/thumb?token=$sessionToken"
        }
    }

    fun reset() {
        val gen: Long
        synchronized(lock) {
            currentSourceUrl = ""
            currentHeaders = emptyList()
            sourceGeneration++
            prefetchScheduledGen = -1L
            prefetchAllowed = false
            playbackPaused = false
            gen = sourceGeneration
            cache.clear()
            latestRequestId.incrementAndGet()
        }
        worker.execute {
            if (loadedGeneration != gen) {
                teardownMpvOnWorker()
            }
        }
    }

    private fun startServerLocked() {
        runCatching {
            val tokenBytes = ByteArray(16)
            rng.nextBytes(tokenBytes)
            sessionToken = tokenBytes.joinToString("") { "%02x".format(it) }

            val http = HttpServer.create(
                InetSocketAddress(InetAddress.getLoopbackAddress(), 0),
                8,
            )
            http.executor = Executors.newCachedThreadPool { r ->
                Thread(r, "nuvio-seek-thumb-http").apply { isDaemon = true }
            }
            http.createContext("/thumb") { exchange -> handleThumbRequest(exchange) }
            http.start()
            server = http
            serverPort = http.address.port
            log.d { "Local seek preview server listening on 127.0.0.1:$serverPort" }
        }.onFailure { error ->
            log.w(error) { "Failed to start local seek preview HTTP server" }
            server = null
            serverPort = 0
        }
    }

    private fun handleThumbRequest(exchange: HttpExchange) {
        try {
            val params = parseQueryParams(exchange.requestURI.rawQuery.orEmpty())
            val reqToken = params["token"].orEmpty()
            val targetMs = params["ms"]?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L

            val expectedToken: String
            val srcUrl: String
            val headers: List<String>
            val gen: Long
            synchronized(lock) {
                expectedToken = sessionToken
                srcUrl = currentSourceUrl
                headers = currentHeaders
                gen = sourceGeneration
            }

            if (reqToken.isBlank() || reqToken != expectedToken) {
                sendStatus(exchange, 403)
                return
            }
            if (srcUrl.isBlank()) {
                sendStatus(exchange, 404)
                return
            }

            val snappedMs = ((targetMs + BUCKET_MS / 2L) / BUCKET_MS) * BUCKET_MS
            val cacheKey = "$gen:$snappedMs"
            cache[cacheKey]?.let { cached ->
                sendJpeg(exchange, cached)
                return
            }

            val requestId = latestRequestId.incrementAndGet()
            val future = CompletableFuture<ByteArray?>()
            worker.execute {
                val jpeg = runCatching {
                    extractFrameOnWorker(
                        requestId = requestId,
                        generation = gen,
                        sourceUrl = srcUrl,
                        headerLines = headers,
                        targetMs = snappedMs,
                    )
                }.onFailure { error ->
                    log.w(error) { "Local frame extraction failed at ${snappedMs}ms" }
                }.getOrNull()
                if (jpeg != null) {
                    cache[cacheKey] = jpeg
                }
                future.complete(jpeg)
            }

            val bytes = runCatching { future.get(8, TimeUnit.SECONDS) }.getOrNull()
            if (bytes != null && bytes.isNotEmpty()) {
                sendJpeg(exchange, bytes)
            } else {
                sendStatus(exchange, 204)
            }
        } catch (_: Throwable) {
            runCatching { sendStatus(exchange, 500) }
        } finally {
            runCatching { exchange.close() }
        }
    }

    private fun extractFrameOnWorker(
        requestId: Long,
        generation: Long,
        sourceUrl: String,
        headerLines: List<String>,
        targetMs: Long,
    ): ByteArray? {
        if (requestId != latestRequestId.get()) return null
        synchronized(lock) {
            if (generation != sourceGeneration) return null
        }

        if (!ensureMpvInitializedOnWorker()) return null
        val lib = mpvLib ?: return null
        val mpv = mpvHandle ?: return null
        val ctx = renderCtx ?: return null

        if (loadedSourceUrl != sourceUrl || loadedGeneration != generation) {
            if (!loadSourceOnWorker(lib, mpv, sourceUrl, headerLines, requestId, generation)) {
                return null
            }
            loadedSourceUrl = sourceUrl
            loadedGeneration = generation
        }

        if (requestId != latestRequestId.get()) return null

        // Fast keyframe seek
        val secStr = String.format(Locale.ROOT, "%.2f", targetMs / 1000.0)
        val seekRc = lib.mpv_command(mpv, arrayOf("seek", secStr, "absolute+keyframes", null))
        if (seekRc < 0) return null

        // Wait for playback restart after seek (or cancel early if a newer scrub arrives)
        val seekDeadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(4_000)
        var restarted = false
        while (System.nanoTime() < seekDeadline) {
            if (requestId != latestRequestId.get()) return null
            val evPtr = lib.mpv_wait_event(mpv, 0.08) ?: continue
            val eventId = evPtr.getInt(0)
            if (eventId == MPV_EVENT_PLAYBACK_RESTART) {
                restarted = true
                break
            }
            if (eventId == MPV_EVENT_END_FILE || eventId == MPV_EVENT_SHUTDOWN) {
                return null
            }
        }
        if (!restarted) return null

        // Wait briefly for libmpv to mark a fresh frame ready, then render to rgb0 buffer
        val frameDeadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(1_500)
        var attempts = 0
        while (System.nanoTime() < frameDeadline && attempts < 3) {
            if (requestId != latestRequestId.get()) return null
            val flags = lib.mpv_render_context_update(ctx)
            if ((flags and MPV_RENDER_UPDATE_FRAME) != 0L || attempts == 0) {
                val jpeg = renderBufferToJpeg(lib, ctx)
                if (jpeg != null) return jpeg
                attempts++
            }
            Thread.sleep(50)
        }
        return null
    }

    private fun loadSourceOnWorker(
        lib: MpvLibrary,
        mpv: Pointer,
        sourceUrl: String,
        headerLines: List<String>,
        requestId: Long,
        generation: Long,
    ): Boolean {
        val uaHeader = headerLines.firstOrNull { it.startsWith("User-Agent:", ignoreCase = true) }
            ?.substringAfter(':')
            ?.trim()
            .orEmpty()
        if (uaHeader.isNotBlank()) {
            lib.mpv_set_property_string(mpv, "user-agent", uaHeader)
        }
        val otherHeaders = headerLines
            .filterNot { it.startsWith("User-Agent:", ignoreCase = true) }
            .filter { it.contains(':') }
        lib.mpv_set_property_string(
            mpv,
            "http-header-fields",
            otherHeaders.joinToString(","),
        )

        val rc = lib.mpv_command(mpv, arrayOf("loadfile", sourceUrl, "replace", null))
        if (rc < 0) return false

        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (System.nanoTime() < deadline) {
            if (requestId != latestRequestId.get()) return false
            synchronized(lock) {
                if (generation != sourceGeneration) return false
            }
            val evPtr = lib.mpv_wait_event(mpv, 0.1) ?: continue
            val eventId = evPtr.getInt(0)
            if (eventId == MPV_EVENT_FILE_LOADED) return true
            if (eventId == MPV_EVENT_END_FILE || eventId == MPV_EVENT_SHUTDOWN) return false
        }
        return false
    }

    private fun renderBufferToJpeg(lib: MpvLibrary, ctx: Pointer): ByteArray? {
        val sizeMem = swSizeMem ?: return null
        val formatMem = swFormatMem ?: return null
        val strideMem = swStrideMem ?: return null
        val pixelPtr = alignedPixelPtr ?: return null

        val params = MpvRenderParam().toArray(5) as Array<MpvRenderParam>
        params[0].type = MPV_RENDER_PARAM_SW_SIZE
        params[0].data = sizeMem
        params[1].type = MPV_RENDER_PARAM_SW_FORMAT
        params[1].data = formatMem
        params[2].type = MPV_RENDER_PARAM_SW_STRIDE
        params[2].data = strideMem
        params[3].type = MPV_RENDER_PARAM_SW_POINTER
        params[3].data = pixelPtr
        params[4].type = MPV_RENDER_PARAM_INVALID
        params[4].data = null
        params[0].write()
        params[1].write()
        params[2].write()
        params[3].write()
        params[4].write()

        val rc = lib.mpv_render_context_render(ctx, params[0].pointer)
        if (rc < 0) return null

        val totalBytes = rowStrideBytes * THUMB_HEIGHT
        val raw = pixelPtr.getByteArray(0, totalBytes)

        // Skip completely black uninitialized frames
        var hasNonBlack = false
        val image = BufferedImage(THUMB_WIDTH, THUMB_HEIGHT, BufferedImage.TYPE_INT_RGB)
        val pixels = IntArray(THUMB_WIDTH * THUMB_HEIGHT)
        var dstIdx = 0
        for (y in 0 until THUMB_HEIGHT) {
            var srcIdx = y * rowStrideBytes
            for (x in 0 until THUMB_WIDTH) {
                val r = raw[srcIdx].toInt() and 0xFF
                val g = raw[srcIdx + 1].toInt() and 0xFF
                val b = raw[srcIdx + 2].toInt() and 0xFF
                if (!hasNonBlack && (r or g or b) != 0) {
                    hasNonBlack = true
                }
                pixels[dstIdx++] = (r shl 16) or (g shl 8) or b
                srcIdx += BYTES_PER_PIXEL
            }
        }
        if (!hasNonBlack) return null

        image.setRGB(0, 0, THUMB_WIDTH, THUMB_HEIGHT, pixels, 0, THUMB_WIDTH)
        val out = ByteArrayOutputStream(16_384)
        val writers = ImageIO.getImageWritersByFormatName("jpeg")
        if (writers.hasNext()) {
            val writer = writers.next()
            try {
                val param = writer.defaultWriteParam
                if (param.canWriteCompressed()) {
                    param.compressionMode = ImageWriteParam.MODE_EXPLICIT
                    param.compressionQuality = JPEG_QUALITY
                }
                ImageIO.createImageOutputStream(out).use { ios ->
                    writer.output = ios
                    writer.write(null, IIOImage(image, null, null), param)
                }
            } finally {
                writer.dispose()
            }
        } else {
            ImageIO.write(image, "jpg", out)
        }
        return out.toByteArray()
    }

    private fun ensureMpvInitializedOnWorker(): Boolean {
        if (mpvHandle != null && renderCtx != null && mpvLib != null) return true

        val lib = loadMpvLibrary() ?: return false
        val handle = lib.mpv_create() ?: return false

        val options = linkedMapOf(
            "vo" to "libmpv",
            "ao" to "null",
            "vid" to "auto",
            "aid" to "no",
            "sid" to "no",
            "sub-auto" to "no",
            "audio-file-auto" to "no",
            "hwdec" to "no",
            "pause" to "yes",
            "keep-open" to "yes",
            "idle" to "yes",
            "osc" to "no",
            "osd-level" to "0",
            "terminal" to "no",
            "msg-level" to "all=no",
            "sw-fast" to "yes",
            "vd-lavc-threads" to "2",
            "vd-lavc-fast" to "yes",
            "vd-lavc-skiploopfilter" to "all",
            "demuxer-max-bytes" to "16MiB",
            "demuxer-max-back-bytes" to "4MiB",
            "demuxer-readahead-secs" to "2",
            "hr-seek" to "no",
            "network-timeout" to "8",
            "tls-verify" to "yes",
        )
        options.forEach { (k, v) -> lib.mpv_set_option_string(handle, k, v) }

        if (lib.mpv_initialize(handle) < 0) {
            lib.mpv_terminate_destroy(handle)
            return false
        }

        val apiType = Memory(4L).apply { setString(0, "sw", StandardCharsets.UTF_8.name()) }
        val params = MpvRenderParam().toArray(2) as Array<MpvRenderParam>
        params[0].type = MPV_RENDER_PARAM_API_TYPE
        params[0].data = apiType
        params[1].type = MPV_RENDER_PARAM_INVALID
        params[1].data = null
        params[0].write()
        params[1].write()

        val ctxRef = PointerByReference()
        val renderRc = lib.mpv_render_context_create(ctxRef, handle, params[0].pointer)
        if (renderRc < 0 || ctxRef.value == null) {
            log.w { "mpv_render_context_create(sw) failed rc=$renderRc" }
            lib.mpv_terminate_destroy(handle)
            return false
        }

        val stride = ((THUMB_WIDTH * BYTES_PER_PIXEL) + 63) and 63.inv()
        val rawMem = Memory(stride.toLong() * THUMB_HEIGHT + 64L)
        val rawPeer = Pointer.nativeValue(rawMem)
        val alignedOffset = ((64L - (rawPeer and 63L)) and 63L)

        mpvLib = lib
        mpvHandle = handle
        renderCtx = ctxRef.value
        apiTypeMem = apiType
        swFormatMem = Memory(8L).apply { setString(0, "rgb0", StandardCharsets.UTF_8.name()) }
        swSizeMem = Memory(8L).apply {
            setInt(0, THUMB_WIDTH)
            setInt(4, THUMB_HEIGHT)
        }
        swStrideMem = Memory(8L).apply { setLong(0, stride.toLong()) }
        pixelBufferMem = rawMem
        alignedPixelPtr = rawMem.share(alignedOffset)
        rowStrideBytes = stride
        log.d { "Initialized headless libmpv SW thumbnailer (${THUMB_WIDTH}x$THUMB_HEIGHT, stride=$stride)" }
        return true
    }

    private fun teardownMpvOnWorker() {
        val lib = mpvLib
        val ctx = renderCtx
        val handle = mpvHandle
        renderCtx = null
        mpvHandle = null
        loadedSourceUrl = ""
        loadedGeneration = -1L
        if (lib != null) {
            if (ctx != null) runCatching { lib.mpv_render_context_free(ctx) }
            if (handle != null) runCatching { lib.mpv_terminate_destroy(handle) }
        }
    }

    private fun loadMpvLibrary(): MpvLibrary? {
        mpvLib?.let { return it }
        runCatching { NativePlayerBridge.ensureLoaded() }
        val libDir = NativePlayerBridge.nativeLibraryDirectory
        val candidateNames = when (DesktopHostOs.current) {
            DesktopHostOs.WINDOWS -> listOf("libmpv-2.dll", "mpv-2.dll")
            DesktopHostOs.MACOS -> listOf("libmpv.2.dylib", "libmpv.dylib")
            DesktopHostOs.LINUX -> listOf("libmpv.so.2", "libmpv.so")
            DesktopHostOs.UNKNOWN -> emptyList()
        }

        val candidates = buildList {
            if (libDir != null) {
                candidateNames.forEach { add(File(libDir, it)) }
            }
        }.filter { it.isFile }

        for (file in candidates) {
            val loaded = runCatching {
                Native.load(file.absolutePath, MpvLibrary::class.java)
            }.onFailure { error ->
                log.w(error) { "Failed to load libmpv from ${file.absolutePath}" }
            }.getOrNull()
            if (loaded != null) {
                log.d { "Loaded libmpv for seek thumbnails from ${file.absolutePath}" }
                return loaded
            }
        }

        if (!mpvUnavailableLogged) {
            mpvUnavailableLogged = true
            log.w { "No bundled libmpv found for local seek thumbnails (dir=${libDir?.absolutePath})" }
        }
        return null
    }

    private fun parseQueryParams(rawQuery: String): Map<String, String> =
        if (rawQuery.isBlank()) {
            emptyMap()
        } else {
            rawQuery.split('&').mapNotNull { part ->
                val idx = part.indexOf('=')
                if (idx <= 0) return@mapNotNull null
                val key = URLDecoder.decode(part.substring(0, idx), StandardCharsets.UTF_8)
                val value = URLDecoder.decode(part.substring(idx + 1), StandardCharsets.UTF_8)
                key to value
            }.toMap()
        }

    private fun sendJpeg(exchange: HttpExchange, bytes: ByteArray) {
        exchange.responseHeaders.add("Content-Type", "image/jpeg")
        exchange.responseHeaders.add("Cache-Control", "no-store")
        exchange.responseHeaders.add("Access-Control-Allow-Origin", "*")
        exchange.sendResponseHeaders(200, bytes.size.toLong())
        exchange.responseBody.use { it.write(bytes) }
    }

    private fun sendStatus(exchange: HttpExchange, status: Int) {
        exchange.responseHeaders.add("Access-Control-Allow-Origin", "*")
        exchange.sendResponseHeaders(status, -1)
    }

    @Structure.FieldOrder("type", "data")
    class MpvRenderParam : Structure() {
        @JvmField var type: Int = 0
        @JvmField var data: Pointer? = null
    }

    interface MpvLibrary : Library {
        fun mpv_create(): Pointer?
        fun mpv_set_option_string(ctx: Pointer, name: String, data: String): Int
        fun mpv_initialize(ctx: Pointer): Int
        fun mpv_terminate_destroy(ctx: Pointer)
        fun mpv_command(ctx: Pointer, args: Array<String?>): Int
        fun mpv_set_property_string(ctx: Pointer, name: String, data: String): Int
        fun mpv_wait_event(ctx: Pointer, timeout: Double): Pointer?
        fun mpv_render_context_create(res: PointerByReference, mpv: Pointer, params: Pointer): Int
        fun mpv_render_context_update(ctx: Pointer): Long
        fun mpv_render_context_render(ctx: Pointer, params: Pointer): Int
        fun mpv_render_context_free(ctx: Pointer)
    }
}
