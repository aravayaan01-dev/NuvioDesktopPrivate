package com.nuvio.app.features.settings

internal enum class SeekrKeyCheckResult {
    VALID,
    INVALID,
    NETWORK_ERROR,
}

internal expect object SeekPreviewSettingsPlatform {
    val isSupported: Boolean

    suspend fun validateSeekrApiKey(apiKey: String): SeekrKeyCheckResult
}

internal expect object SeekPreviewSettingsStorage {
    fun loadEnabled(): Boolean?
    fun saveEnabled(enabled: Boolean)
    fun loadGenerateLocally(): Boolean?
    fun saveGenerateLocally(enabled: Boolean)
    fun loadSeekrApiKey(): String?
    fun saveSeekrApiKey(apiKey: String)
}
