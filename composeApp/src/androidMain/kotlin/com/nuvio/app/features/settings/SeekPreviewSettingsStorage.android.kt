package com.nuvio.app.features.settings

internal actual object SeekPreviewSettingsPlatform {
    actual val isSupported: Boolean = false
}

internal actual object SeekPreviewSettingsStorage {
    actual fun loadEnabled(): Boolean? = false

    actual fun saveEnabled(enabled: Boolean) = Unit

    actual fun loadSeekrApiKey(): String? = null

    actual fun saveSeekrApiKey(apiKey: String) = Unit
}
