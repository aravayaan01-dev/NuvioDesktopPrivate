package com.nuvio.app.features.settings

import com.nuvio.app.core.storage.DesktopStorage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration

private const val seekPreviewStoreName = "nuvio_seek_preview"
private const val seekPreviewEnabledKey = "enabled"
private const val seekPreviewGenerateLocallyKey = "generate_locally"
private const val seekPreviewSeekrApiKey = "seekr_api_key"

private val seekrValidateClient: HttpClient by lazy {
    HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(6))
        .followRedirects(HttpClient.Redirect.NORMAL)
        .build()
}

internal actual object SeekPreviewSettingsPlatform {
    actual val isSupported: Boolean = true

    actual suspend fun validateSeekrApiKey(apiKey: String): SeekrKeyCheckResult =
        withContext(Dispatchers.IO) {
            val trimmed = apiKey.trim()
            if (trimmed.isEmpty()) return@withContext SeekrKeyCheckResult.INVALID
            runCatching {
                val request = HttpRequest.newBuilder()
                    .uri(URI.create("https://api.seekr.tv/v1/keys/validate"))
                    .header("X-API-Key", trimmed)
                    .header("Accept", "application/json")
                    .timeout(Duration.ofSeconds(8))
                    .GET()
                    .build()
                val response = seekrValidateClient.send(request, HttpResponse.BodyHandlers.ofString())
                val compact = response.body().orEmpty().replace(" ", "")
                when {
                    response.statusCode() in 200..299 && compact.contains("\"valid\":true") -> SeekrKeyCheckResult.VALID
                    response.statusCode() in listOf(400, 401, 403) || compact.contains("\"valid\":false") -> SeekrKeyCheckResult.INVALID
                    else -> SeekrKeyCheckResult.NETWORK_ERROR
                }
            }.getOrDefault(SeekrKeyCheckResult.NETWORK_ERROR)
        }
}

internal actual object SeekPreviewSettingsStorage {
    private val store = DesktopStorage.store(seekPreviewStoreName)

    actual fun loadEnabled(): Boolean? = store.getBoolean(seekPreviewEnabledKey)

    actual fun saveEnabled(enabled: Boolean) {
        store.putBoolean(seekPreviewEnabledKey, enabled)
    }

    actual fun loadGenerateLocally(): Boolean? = store.getBoolean(seekPreviewGenerateLocallyKey)

    actual fun saveGenerateLocally(enabled: Boolean) {
        store.putBoolean(seekPreviewGenerateLocallyKey, enabled)
    }

    actual fun loadSeekrApiKey(): String? = store.getString(seekPreviewSeekrApiKey)

    actual fun saveSeekrApiKey(apiKey: String) {
        store.putString(seekPreviewSeekrApiKey, apiKey.trim().ifBlank { null })
    }
}
