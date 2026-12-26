package com.nuvio.app.features.settings

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

internal object SeekPreviewRepository {
    private val _enabled = MutableStateFlow(true)
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    private val _generateLocally = MutableStateFlow(true)
    val generateLocally: StateFlow<Boolean> = _generateLocally.asStateFlow()

    private val _seekrApiKey = MutableStateFlow("")
    val seekrApiKey: StateFlow<String> = _seekrApiKey.asStateFlow()

    private var loaded = false

    fun ensureLoaded() {
        if (loaded) return
        loaded = true
        runCatching {
            _enabled.value = SeekPreviewSettingsStorage.loadEnabled() ?: true
            _generateLocally.value = SeekPreviewSettingsStorage.loadGenerateLocally() ?: true
            _seekrApiKey.value = SeekPreviewSettingsStorage.loadSeekrApiKey().orEmpty().trim()
        }
    }

    fun isEnabled(): Boolean {
        ensureLoaded()
        return _enabled.value
    }

    fun isGenerateLocallyEnabled(): Boolean {
        ensureLoaded()
        return _generateLocally.value
    }

    fun getSeekrKey(): String {
        ensureLoaded()
        return _seekrApiKey.value
    }

    fun save(enabled: Boolean, generateLocally: Boolean, seekrKey: String) {
        val cleanKey = seekrKey.trim()
        loaded = true
        runCatching {
            SeekPreviewSettingsStorage.saveEnabled(enabled)
            SeekPreviewSettingsStorage.saveGenerateLocally(generateLocally)
            SeekPreviewSettingsStorage.saveSeekrApiKey(cleanKey)
        }
        _enabled.value = enabled
        _generateLocally.value = generateLocally
        _seekrApiKey.value = cleanKey
    }
}
