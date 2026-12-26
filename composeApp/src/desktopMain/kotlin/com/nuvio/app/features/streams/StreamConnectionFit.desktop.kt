package com.nuvio.app.features.streams

import com.nuvio.app.core.storage.DesktopStorage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration

private const val connectionFitStoreName = "nuvio_connection_fit"
private const val modeKey = "heavy_stream_mode"
private const val speedMbpsKey = "connection_speed_mbps"

private val speedTestClient: HttpClient by lazy {
    HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(6))
        .followRedirects(HttpClient.Redirect.NORMAL)
        .build()
}

internal actual object StreamConnectionFitPlatform {
    private val store = DesktopStorage.store(connectionFitStoreName)

    actual val isSupported: Boolean = true

    actual fun loadMode(): String? = store.getString(modeKey)

    actual fun saveMode(modeName: String) {
        store.putString(modeKey, modeName)
    }

    actual fun loadSpeedMbps(): Double? = store.getString(speedMbpsKey)?.toDoubleOrNull()

    actual fun saveSpeedMbps(mbps: Double) {
        store.putString(speedMbpsKey, "%.1f".format(mbps))
    }

    actual suspend fun measureSpeedMbps(): Double? = withContext(Dispatchers.IO) {
        runCatching {
            val request = HttpRequest.newBuilder()
                .uri(URI.create("https://speed.cloudflare.com/__down?bytes=5000000"))
                .timeout(Duration.ofSeconds(10))
                .GET()
                .build()
            val startNs = System.nanoTime()
            val response = speedTestClient.send(request, HttpResponse.BodyHandlers.ofInputStream())
            if (response.statusCode() !in 200..299) return@withContext null
            var totalBytes = 0L
            val buf = ByteArray(16_384)
            response.body().use { input ->
                while (true) {
                    val read = input.read(buf)
                    if (read <= 0) break
                    totalBytes += read
                }
            }
            val elapsedSec = (System.nanoTime() - startNs) / 1_000_000_000.0
            if (totalBytes < 500_000L || elapsedSec <= 0.05) return@withContext null
            ((totalBytes * 8.0) / elapsedSec / 1_000_000.0).coerceIn(1.0, 2000.0)
        }.getOrNull()
    }
}
