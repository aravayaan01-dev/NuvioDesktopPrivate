package com.nuvio.app.features.settings

import com.nuvio.app.core.storage.DesktopStorage

private const val seekPreviewStoreName = "nuvio_seek_preview"
private const val seekPreviewEnabledKey = "enabled"
private const val seekPreviewSeekrApiKey = "seekr_api_key"

internal actual object SeekPreviewSettingsPlatform {
    actual val isSupported: Boolean = true
}

internal actual object SeekPreviewSettingsStorage {
    private val store = DesktopStorage.store(seekPreviewStoreName)

    actual fun loadEnabled(): Boolean? = store.getBoolean(seekPreviewEnabledKey)

    actual fun saveEnabled(enabled: Boolean) {
        store.putBoolean(seekPreviewEnabledKey, enabled)
    }

    actual fun loadSeekrApiKey(): String? = store.getString(seekPreviewSeekrApiKey)

    actual fun saveSeekrApiKey(apiKey: String) {
        store.putString(seekPreviewSeekrApiKey, apiKey.trim().ifBlank { null })
    }
}
