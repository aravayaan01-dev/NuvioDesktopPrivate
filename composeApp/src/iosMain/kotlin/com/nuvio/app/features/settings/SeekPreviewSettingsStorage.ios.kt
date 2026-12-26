package com.nuvio.app.features.settings

internal actual object SeekPreviewSettingsPlatform {
    actual val isSupported: Boolean = false

    actual suspend fun validateSeekrApiKey(apiKey: String): SeekrKeyCheckResult = SeekrKeyCheckResult.NETWORK_ERROR
}

internal actual object SeekPreviewSettingsStorage {
    actual fun loadEnabled(): Boolean? = false
    actual fun saveEnabled(enabled: Boolean) = Unit
    actual fun loadGenerateLocally(): Boolean? = false
    actual fun saveGenerateLocally(enabled: Boolean) = Unit
    actual fun loadSeekrApiKey(): String? = null
    actual fun saveSeekrApiKey(apiKey: String) = Unit
}
