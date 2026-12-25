package com.nuvio.app.features.settings

internal expect object SeekPreviewSettingsPlatform {
    val isSupported: Boolean
}

internal expect object SeekPreviewSettingsStorage {
    fun loadEnabled(): Boolean?
    fun saveEnabled(enabled: Boolean)
    fun loadSeekrApiKey(): String?
    fun saveSeekrApiKey(apiKey: String)
}
