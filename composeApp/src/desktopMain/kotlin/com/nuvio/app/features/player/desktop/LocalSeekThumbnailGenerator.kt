package com.nuvio.app.features.player.desktop

import co.touchlab.kermit.Logger
import com.nuvio.app.core.storage.DesktopStorage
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
import java.security.MessageDigest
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
import kotlin.math.abs

/**
 * Generates local seek-preview JPEG thumbnails when Seekr.tv is unavailable.
 *
 * Follows Nuvio Enhanced / SeekThumbs' proven strategy:
 * - Adaptive interval (10s–25s depending on duration) instead of noisy 5s buckets
 * - Coarse-first progressive pass (every 6th slot first) so the whole bar fills quickly while paused
 * - Disk + memory LRU cache (DesktopStorage.cacheDir/seek-thumbs) for instant replay
 * - MIN_PRIORITY worker + 8s cooldown after any user seek/skip/fast-forward so thumbnail reads
 *   never fight the main video player or cause seek lag
 * - Immediate nearest-frame fallback if exact bucket is still decoding
 *
 * Uses the already-bundled libmpv library via JNA software rendering (MPV_RENDER_API_TYPE_SW).
 * Served only on 127.0.0.1 with a random per-session token.
 */
internal object LocalSeekThumbnailGenerator {
    private const val THUMB_WIDTH = 320
    private const val THUMB_HEIGHT = 180
    private const val BYTES_PER_PIXEL = 4
    private const val MAX_CACHE_ENTRIES = 240
    private const val MAX_DISK_BYTES = 40L * 1024L * 1024L
    private const val JPEG_QUALITY = 0.84f
    private const val COARSE_STEP = 6
    private const val SEEK_ACTIVE_COOLDOWN_MS = 8_000L
    private const val SETTLE_AFTER_LOAD_MS = 4_000L
    private const val NEAREST_MAX_DISTANCE_MS = 90_000L

    // mpv/client.h event IDs
    private const val MPV_EVENT_END_FILE = 7
    private const val MPV_EVENT_FILE_LOADED = 8
    private const val MPV_EVENT_SHUTDOWN = 1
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
    private var currentSourceKey: String = ""
    private var currentHeaders: List<String> = emptyList()
    private var sourceGeneration: Long = 0L
    private var sourceConfiguredAtMs: Long = 0L

    @Volatile private var generationEnabled: Boolean = true
    @Volatile private var prefetchAllowed: Boolean = false
    @Volatile private var playbackPaused: Boolean = false
    @Volatile private var lastUserSeekMs: Long = 0L
    @Volatile private var currentPositionMs: Long = 0L
    @Volatile private var currentDurationMs: Long = 0L
    @Volatile private var prefetchScheduledGen: Long = -1L

    private val latestRequestId = AtomicLong(0L)
    private val worker = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "nuvio-local-seek-thumbs").apply {
            isDaemon = true
            priority = Thread.MIN_PRIORITY
        }
    }
    private val prefetchExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "nuvio-seek-thumbs-prefetch").apply {
            isDaemon = true
            priority = Thread.MIN_PRIORITY
        }
    }

    private val cacheRootDir: File by lazy {
        DesktopStorage.cacheDir.resolve("seek-thumbs").toFile().also { it.mkdirs() }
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

    fun intervalFor(durationMs: Long): Long = when {
        durationMs <= 15L * 60_000L -> 10_000L
        durationMs <= 45L * 60_000L -> 15_000L
        durationMs <= 110L * 60_000L -> 20_000L
        else -> 25_000L
    }

    fun noteUserSeek() {
        lastUserSeekMs = System.currentTimeMillis()
        // Cancel any in-flight background decode so the main player gets full bandwidth & CPU.
        latestRequestId.incrementAndGet()
    }

    private fun isSeekCooldownActive(): Boolean {
        val now = System.currentTimeMillis()
        if (now - lastUserSeekMs < SEEK_ACTIVE_COOLDOWN_MS) return true
        val configured = synchronized(lock) { sourceConfiguredAtMs }
        return configured > 0L && now - configured < SETTLE_AFTER_LOAD_MS
    }

    fun configureSource(sourceUrl: String, headerLines: List<String>) {
        synchronized(lock) {
            if (sourceUrl == currentSourceUrl && headerLines == currentHeaders) return
            currentSourceUrl = sourceUrl
            currentSourceKey = hashKey(sourceUrl)
            currentHeaders = headerLines
            sourceGeneration++
            sourceConfiguredAtMs = System.currentTimeMillis()
            prefetchScheduledGen = -1L
            cache.clear()
        }
        pruneDiskCacheAsync()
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
        val srcKey: String
        val headers: List<String>
        synchronized(lock) {
            if (currentSourceUrl.isBlank() || prefetchScheduledGen == sourceGeneration) return
            gen = sourceGeneration
            srcUrl = currentSourceUrl
            srcKey = currentSourceKey
            headers = currentHeaders
            prefetchScheduledGen = gen
        }

        // Exact SeekThumbs/Nuvio Enhanced strategy:
        // Pass 1: near current position so immediate scrub hits are warm
        // Pass 2: COARSE pass (every 6th slot) so the entire bar fills from 0% to 100%
        // Pass 3: fill remaining gaps while still paused & idle
        prefetchExecutor.execute {
            val dur = currentDurationMs
            val interval = intervalFor(dur)
            val totalSlots = ((dur / interval).toInt() + 1).coerceAtMost(480)
            val posSlot = (currentPositionMs / interval).toInt().coerceIn(0, (totalSlots - 1).coerceAtLeast(0))

            val orderedSlots = LinkedHashSet<Int>()
            for (delta in listOf(0, 1, -1, 2, -2, 4, -4, 6, -6)) {
                val idx = posSlot + delta
                if (idx in 0 until totalSlots) orderedSlots += idx
            }
            var idx = 0
            while (idx < totalSlots) {
                orderedSlots += idx
                idx += COARSE_STEP
            }
            for (s in 0 until totalSlots) {
                if (orderedSlots.size >= 140) break
                orderedSlots += s
            }

            for (slot in orderedSlots) {
                if (!prefetchAllowed || !playbackPaused || !generationEnabled) break
                while (isSeekCooldownActive() && prefetchAllowed && playbackPaused) {
                    runCatching { Thread.sleep(400) }
                }
                if (!prefetchAllowed || !playbackPaused || !generationEnabled) break
                synchronized(lock) {
                    if (gen != sourceGeneration) return@execute
                }
                val targetMs = (slot * interval).coerceAtMost(dur)
                if (readCachedFrame(gen, srcKey, targetMs) != null) continue

                val reqBefore = latestRequestId.get()
                val future = CompletableFuture<ByteArray?>()
                worker.execute {
                    if (latestRequestId.get() != reqBefore || !prefetchAllowed || isSeekCooldownActive()) {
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
                        storeCachedFrame(gen, srcKey, targetMs, jpeg)
                    }
                    future.complete(jpeg)
                }
                runCatching { future.get(6, TimeUnit.SECONDS) }
                runCatching { Thread.sleep(180) }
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
            currentSourceKey = ""
            currentHeaders = emptyList()
            sourceGeneration++
            sourceConfiguredAtMs = 0L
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

    private fun handleThumbRequest(exchange: HttpExchange) {
        try {
            val params = parseQueryParams(exchange.requestURI.rawQuery.orEmpty())
            val reqToken = params["token"].orEmpty()
            val targetMs = params["ms"]?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L

            val expectedToken: String
            val srcUrl: String
            val srcKey: String
            val headers: List<String>
            val gen: Long
            val dur: Long
            synchronized(lock) {
                expectedToken = sessionToken
                srcUrl = currentSourceUrl
                srcKey = currentSourceKey
                headers = currentHeaders
                gen = sourceGeneration
                dur = currentDurationMs
            }

            if (reqToken.isBlank() || reqToken != expectedToken) {
                sendStatus(exchange, 403)
                return
            }
            if (srcUrl.isBlank() || !generationEnabled) {
                sendStatus(exchange, 404)
                return
            }

            val interval = intervalFor(dur)
            val snappedMs = ((targetMs + interval / 2L) / interval) * interval
            readCachedFrame(gen, srcKey, snappedMs)?.let { cached ->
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
                    storeCachedFrame(gen, srcKey, snappedMs, jpeg)
                }
                future.complete(jpeg)
            }

            val bytes = runCatching { future.get(6, TimeUnit.SECONDS) }.getOrNull()
            if (bytes != null && bytes.isNotEmpty()) {
                sendJpeg(exchange, bytes)
            } else {
                // Fall back to nearest already-cached frame so scrubbing never flashes blank.
                val nearest = findNearestCachedFrame(gen, snappedMs)
                if (nearest != null) {
                    sendJpeg(exchange, nearest)
                } else {
                    sendStatus(exchange, 204)
                }
            }
        } catch (_: Throwable) {
            runCatching { sendStatus(exchange, 500) }
        } finally {
            runCatching { exchange.close() }
        }
    }

    private fun readCachedFrame(gen: Long, srcKey: String, bucketMs: Long): ByteArray? {
        val memKey = "$gen:$bucketMs"
        cache[memKey]?.let { return it }
        if (srcKey.isBlank()) return null
        val diskFile = File(File(cacheRootDir, srcKey), "$bucketMs.jpg")
        if (diskFile.isFile && diskFile.length() > 0L) {
            val bytes = runCatching { diskFile.readBytes() }.getOrNull() ?: return null
            cache[memKey] = bytes
            return bytes
        }
        return null
    }

    private fun storeCachedFrame(gen: Long, srcKey: String, bucketMs: Long, bytes: ByteArray) {
        cache["$gen:$bucketMs"] = bytes
        if (srcKey.isNotBlank()) {
            runCatching {
                val dir = File(cacheRootDir, srcKey)
                dir.mkdirs()
                File(dir, "$bucketMs.jpg").writeBytes(bytes)
            }
        }
    }

    private fun findNearestCachedFrame(gen: Long, targetMs: Long): ByteArray? {
        val prefix = "$gen:"
        var bestKey: String? = null
        var bestDist = Long.MAX_VALUE
        synchronized(cache) {
            for (k in cache.keys) {
                if (!k.startsWith(prefix)) continue
                val ms = k.substring(prefix.length).toLongOrNull() ?: continue
                val dist = abs(ms - targetMs)
                if (dist < bestDist && dist <= NEAREST_MAX_DISTANCE_MS) {
                    bestDist = dist
                    bestKey = k
                }
            }
            return bestKey?.let { cache[it] }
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

        val secStr = String.format(Locale.ROOT, "%.2f", targetMs / 1000.0)
        val seekRc = lib.mpv_command(mpv, arrayOf("seek", secStr, "absolute+keyframes", null))
        if (seekRc < 0) return null

        val seekDeadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(3_500)
        var restarted = false
        while (System.nanoTime() < seekDeadline) {
            if (requestId != latestRequestId.get()) return null
            val evPtr = lib.mpv_wait_event(mpv, 0.06) ?: continue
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

        val frameDeadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(1_200)
        var attempts = 0
        while (System.nanoTime() < frameDeadline && attempts < 3) {
            if (requestId != latestRequestId.get()) return null
            val flags = lib.mpv_render_context_update(ctx)
            if ((flags and MPV_RENDER_UPDATE_FRAME) != 0L || attempts == 0) {
                val jpeg = renderBufferToJpeg(lib, ctx)
                if (jpeg != null) return jpeg
                attempts++
            }
            Thread.sleep(40)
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
        lib.mpv_set_property_string(mpv, "http-header-fields", otherHeaders.joinToString(","))

        val rc = lib.mpv_command(mpv, arrayOf("loadfile", sourceUrl, "replace", null))
        if (rc < 0) return false

        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (System.nanoTime() < deadline) {
            if (requestId != latestRequestId.get()) return false
            synchronized(lock) {
                if (generation != sourceGeneration) return false
            }
            val evPtr = lib.mpv_wait_event(mpv, 0.08) ?: continue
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
        params.forEach { it.write() }

        val rc = lib.mpv_render_context_render(ctx, params[0].pointer)
        if (rc < 0) return null

        val totalBytes = rowStrideBytes * THUMB_HEIGHT
        val raw = pixelPtr.getByteArray(0, totalBytes)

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
        val out = ByteArrayOutputStream(20_480)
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
            "keepaspect" to "yes",
            "idle" to "yes",
            "osc" to "no",
            "osd-level" to "0",
            "terminal" to "no",
            "msg-level" to "all=no",
            "cache" to "no",
            "sw-fast" to "yes",
            "vd-lavc-threads" to "2",
            "vd-lavc-skiploopfilter" to "nonref",
            "demuxer-max-bytes" to "4MiB",
            "demuxer-max-back-bytes" to "1MiB",
            "demuxer-readahead-secs" to "1",
            "hr-seek" to "no",
            "network-timeout" to "6",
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
        return true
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
        }.onFailure { error ->
            log.w(error) { "Failed to start local seek preview HTTP server" }
            server = null
            serverPort = 0
        }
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
            }.getOrNull()
            if (loaded != null) return loaded
        }

        if (!mpvUnavailableLogged) {
            mpvUnavailableLogged = true
            log.w { "No bundled libmpv found for local seek thumbnails (dir=${libDir?.absolutePath})" }
        }
        return null
    }

    private fun hashKey(value: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(StandardCharsets.UTF_8))
        return digest.take(8).joinToString("") { "%02x".format(it) }
    }

    private fun pruneDiskCacheAsync() {
        prefetchExecutor.execute {
            runCatching {
                val files = cacheRootDir.walkTopDown().filter { it.isFile }.toList()
                var total = files.sumOf { it.length() }
                if (total <= MAX_DISK_BYTES) return@runCatching
                files.sortedBy { it.lastModified() }.forEach { f ->
                    if (total <= MAX_DISK_BYTES) return@runCatching
                    val len = f.length()
                    if (f.delete()) total -= len
                }
            }
        }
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
