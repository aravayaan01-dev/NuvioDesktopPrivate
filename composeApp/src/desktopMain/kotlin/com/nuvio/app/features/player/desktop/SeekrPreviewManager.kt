package com.nuvio.app.features.player.desktop

import co.touchlab.kermit.Logger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets
import java.time.Duration

internal enum class SeekrLookupStatus {
    IDLE,
    LOADING,
    READY,
    UNAVAILABLE,
}

internal data class SeekPreviewCue(
    val startMs: Long,
    val endMs: Long,
    val sheetUrl: String,
    val x: Int,
    val y: Int,
    val w: Int,
    val h: Int,
)

/**
 * Fetches pre-generated Seekr.tv WebVTT sprite tiles when a key is configured
 * and the title is available. Marks [status] as [SeekrLookupStatus.UNAVAILABLE]
 * on missing key, 404, empty cues, or network failure so the local libmpv
 * thumbnail generator takes over seamlessly.
 */
internal object SeekrPreviewManager {
    private val log = Logger.withTag("SeekrPreviewManager")
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val httpClient: HttpClient = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(6))
        .followRedirects(HttpClient.Redirect.NORMAL)
        .build()

    @Volatile
    private var sessionToken: Long = 0L

    @Volatile
    private var currentLookupKey: String? = null

    @Volatile
    var currentCues: List<SeekPreviewCue> = emptyList()
        private set

    @Volatile
    var currentScale: Float = 1.0f
        private set

    @Volatile
    var status: SeekrLookupStatus = SeekrLookupStatus.IDLE
        private set

    @Synchronized
    fun reset() {
        sessionToken++
        currentLookupKey = null
        currentCues = emptyList()
        currentScale = 1.0f
        status = SeekrLookupStatus.IDLE
    }

    fun ensureLoaded(
        enabled: Boolean,
        apiKey: String,
        videoId: String,
        imdbId: String,
        tmdbId: Int?,
        isSeries: Boolean,
        season: Int?,
        episode: Int?,
        durationMs: Long,
        onStateChanged: () -> Unit,
    ) {
        if (!enabled) {
            if (status != SeekrLookupStatus.IDLE || currentCues.isNotEmpty()) {
                reset()
                onStateChanged()
            }
            return
        }

        val trimmedKey = apiKey.trim()
        if (trimmedKey.isBlank()) {
            if (status != SeekrLookupStatus.UNAVAILABLE) {
                currentLookupKey = "no_key"
                currentCues = emptyList()
                currentScale = 1.0f
                status = SeekrLookupStatus.UNAVAILABLE
                onStateChanged()
            }
            return
        }

        if (durationMs <= 0L) return

        val cleanImdbId = imdbId.ifBlank {
            Regex("tt\\d+").find(videoId)?.value.orEmpty()
        }
        val cleanTmdbId = tmdbId ?: if (cleanImdbId.isBlank()) {
            videoId.substringBefore(':').filter { it.isDigit() }.toIntOrNull()
        } else {
            null
        }

        if (cleanImdbId.isBlank() && cleanTmdbId == null) {
            if (status != SeekrLookupStatus.UNAVAILABLE) {
                currentLookupKey = "no_id"
                currentCues = emptyList()
                status = SeekrLookupStatus.UNAVAILABLE
                onStateChanged()
            }
            return
        }

        var sNum = season
        var epNum = episode
        if (sNum == null || epNum == null) {
            val seriesMatch = Regex(""":(\d+):(\d+)""").find(videoId)
            if (seriesMatch != null) {
                sNum = seriesMatch.groupValues[1].toIntOrNull()
                epNum = seriesMatch.groupValues[2].toIntOrNull()
            }
        }

        val hasSeriesInfo = (isSeries || (sNum != null && epNum != null)) && sNum != null && epNum != null
        // 5s bucket matches NuvioTV-Reshaped so refined demuxer durations trigger a fresh accurate scale lookup.
        val durationBucket = durationMs / 5_000L
        val keyHash = trimmedKey.hashCode()
        val lookupKey = "${cleanImdbId}_${cleanTmdbId}_${hasSeriesInfo}_${sNum}_${epNum}_${durationBucket}_$keyHash"

        val token: Long
        synchronized(this) {
            if (lookupKey == currentLookupKey && status != SeekrLookupStatus.IDLE) return
            currentLookupKey = lookupKey
            currentCues = emptyList()
            currentScale = 1.0f
            status = SeekrLookupStatus.LOADING
            token = ++sessionToken
        }
        onStateChanged()

        scope.launch {
            val result = runCatching {
                fetchSprites(
                    apiKey = trimmedKey,
                    cleanImdbId = cleanImdbId,
                    cleanTmdbId = cleanTmdbId,
                    hasSeriesInfo = hasSeriesInfo,
                    season = sNum,
                    episode = epNum,
                    durationMs = durationMs,
                )
            }.onFailure { error ->
                log.w(error) { "Seekr lookup exception" }
            }.getOrNull()

            synchronized(this@SeekrPreviewManager) {
                if (token != sessionToken) return@launch
                if (result != null && result.first.isNotEmpty()) {
                    currentCues = result.first
                    currentScale = result.second
                    status = SeekrLookupStatus.READY
                    log.d { "Seekr loaded ${result.first.size} cues (scale=${result.second})" }
                } else {
                    currentCues = emptyList()
                    currentScale = 1.0f
                    status = SeekrLookupStatus.UNAVAILABLE
                    log.d { "Seekr unavailable for $lookupKey; using local libmpv fallback" }
                }
            }
            onStateChanged()
        }
    }

    private fun fetchSprites(
        apiKey: String,
        cleanImdbId: String,
        cleanTmdbId: Int?,
        hasSeriesInfo: Boolean,
        season: Int?,
        episode: Int?,
        durationMs: Long,
    ): Pair<List<SeekPreviewCue>, Float>? {
        val params = StringBuilder()
        params.append("duration_ms=").append(durationMs)

        if (hasSeriesInfo) {
            if (cleanTmdbId != null) {
                params.append("&show_tmdb_id=").append(cleanTmdbId)
            } else if (cleanImdbId.isNotBlank()) {
                params.append("&show_imdb_id=").append(URLEncoder.encode(cleanImdbId, StandardCharsets.UTF_8))
            }
            params.append("&season=").append(season)
            params.append("&episode=").append(episode)
        } else {
            if (cleanTmdbId != null) {
                params.append("&tmdb_id=").append(cleanTmdbId)
            } else if (cleanImdbId.isNotBlank()) {
                params.append("&imdb_id=").append(URLEncoder.encode(cleanImdbId, StandardCharsets.UTF_8))
            }
        }

        val apiUrl = "https://api.seekr.tv/sprites?$params"
        val request = HttpRequest.newBuilder()
            .uri(URI.create(apiUrl))
            .header("X-API-Key", apiKey)
            .header("Accept", "application/json")
            .timeout(Duration.ofSeconds(8))
            .GET()
            .build()

        val response = httpClient.send(request, HttpResponse.BodyHandlers.ofString())
        if (response.statusCode() !in 200..299) {
            log.d { "Seekr lookup HTTP ${response.statusCode()}" }
            return null
        }

        val body = response.body()
        val vttUrl = Regex(""""vtt_url"\s*:\s*"([^"]+)"""").find(body)?.groupValues?.get(1)
            ?.replace("\\/", "/")
            ?.replace("\\u0026", "&")
            ?.takeIf { it.isNotBlank() }
            ?: return null
        val scale = Regex(""""scale"\s*:\s*([0-9.]+)""").find(body)?.groupValues?.get(1)
            ?.toFloatOrNull()
            ?.takeIf { it > 0f }
            ?: 1.0f

        val vttRequest = HttpRequest.newBuilder()
            .uri(URI.create(vttUrl))
            .timeout(Duration.ofSeconds(8))
            .GET()
            .build()

        val vttResponse = httpClient.send(vttRequest, HttpResponse.BodyHandlers.ofString())
        if (vttResponse.statusCode() !in 200..299) return null

        val cues = parseWebVtt(vttResponse.body(), vttUrl)
        return if (cues.isNotEmpty()) cues to scale else null
    }

    internal fun parseWebVtt(vttText: String, baseVttUrl: String): List<SeekPreviewCue> {
        val cues = mutableListOf<SeekPreviewCue>()
        val lines = vttText.lines()
        var i = 0
        while (i < lines.size) {
            val line = lines[i].trim()
            if (line.contains("-->")) {
                val times = line.split("-->")
                val startMs = parseVttTimestamp(times[0].trim())
                val endMs = parseVttTimestamp(times[1].trim().substringBefore(' '))
                val payload = StringBuilder()
                while (i + 1 < lines.size && lines[i + 1].isNotBlank() && !lines[i + 1].contains("-->")) {
                    i++
                    payload.append(lines[i].trim())
                }
                val payloadStr = payload.toString()
                if (payloadStr.isNotEmpty()) {
                    val hashIdx = payloadStr.indexOf("#xywh=")
                    if (hashIdx != -1) {
                        var sheetUrl = payloadStr.substring(0, hashIdx)
                        if (!sheetUrl.startsWith("http://") && !sheetUrl.startsWith("https://")) {
                            sheetUrl = runCatching { URI(baseVttUrl).resolve(sheetUrl).toASCIIString() }
                                .getOrDefault(sheetUrl)
                        }
                        val coords = payloadStr.substring(hashIdx + 6)
                            .split(',')
                            .mapNotNull { it.trim().toIntOrNull() }
                        cues.add(
                            SeekPreviewCue(
                                startMs = startMs,
                                endMs = endMs,
                                sheetUrl = sheetUrl,
                                x = coords.getOrElse(0) { 0 },
                                y = coords.getOrElse(1) { 0 },
                                w = coords.getOrElse(2) { 320 },
                                h = coords.getOrElse(3) { 180 },
                            ),
                        )
                    }
                }
            }
            i++
        }
        return cues.sortedBy { it.startMs }
    }

    private fun parseVttTimestamp(timeStr: String): Long {
        val parts = timeStr.trim().split(':')
        val seconds = when (parts.size) {
            3 -> (parts[0].toDoubleOrNull() ?: 0.0) * 3600 +
                (parts[1].toDoubleOrNull() ?: 0.0) * 60 +
                (parts[2].toDoubleOrNull() ?: 0.0)
            2 -> (parts[0].toDoubleOrNull() ?: 0.0) * 60 +
                (parts[1].toDoubleOrNull() ?: 0.0)
            else -> parts[0].toDoubleOrNull() ?: 0.0
        }
        return Math.round(seconds * 1000.0)
    }
}
