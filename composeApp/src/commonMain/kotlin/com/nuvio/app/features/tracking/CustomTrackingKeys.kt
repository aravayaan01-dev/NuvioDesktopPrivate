package com.nuvio.app.features.tracking

import com.nuvio.app.features.simkl.SimklConfig
import com.nuvio.app.features.trakt.TraktConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

internal expect object CustomTrackingKeysStorage {
    fun loadPublicTraktCommentsEnabled(): Boolean?
    fun savePublicTraktCommentsEnabled(enabled: Boolean)
    fun loadCustomTraktClientId(): String?
    fun saveCustomTraktClientId(clientId: String)
    fun loadCustomSimklClientId(): String?
    fun saveCustomSimklClientId(clientId: String)
    fun loadIncludeNuvioLibraryWithTracker(): Boolean?
    fun saveIncludeNuvioLibraryWithTracker(enabled: Boolean)
    fun loadTmdbReviewsEnabled(): Boolean?
    fun saveTmdbReviewsEnabled(enabled: Boolean)
    fun loadWetrakrCommentsEnabled(): Boolean?
    fun saveWetrakrCommentsEnabled(enabled: Boolean)
    fun loadCommentTranslationLang(): String?
    fun saveCommentTranslationLang(lang: String)
}

/**
 * User-editable tracking app Client IDs and the read-only public Trakt comments toggle.
 *
 * When a user pastes their own Trakt Client ID here, every device configured with that
 * same Client ID counts as a single connected app slot on Trakt.
 */
internal object CustomTrackingKeys {
    private val _publicTraktCommentsEnabled = MutableStateFlow(true)
    val publicTraktCommentsEnabled: StateFlow<Boolean> = _publicTraktCommentsEnabled.asStateFlow()

    private val _customTraktClientId = MutableStateFlow("")
    val customTraktClientId: StateFlow<String> = _customTraktClientId.asStateFlow()

    private val _customSimklClientId = MutableStateFlow("")
    val customSimklClientId: StateFlow<String> = _customSimklClientId.asStateFlow()

    private val _includeNuvioLibraryWithTracker = MutableStateFlow(false)
    val includeNuvioLibraryWithTracker: StateFlow<Boolean> = _includeNuvioLibraryWithTracker.asStateFlow()

    private val _tmdbReviewsEnabled = MutableStateFlow(true)
    val tmdbReviewsEnabled: StateFlow<Boolean> = _tmdbReviewsEnabled.asStateFlow()

    private val _wetrakrCommentsEnabled = MutableStateFlow(true)
    val wetrakrCommentsEnabled: StateFlow<Boolean> = _wetrakrCommentsEnabled.asStateFlow()

    private val _commentTranslationLang = MutableStateFlow("")
    val commentTranslationLang: StateFlow<String> = _commentTranslationLang.asStateFlow()

    val COMMENT_TRANSLATION_LANGUAGES: List<Pair<String, String>> = listOf(
        "" to "None (original language)",
        "en" to "English",
        "hi" to "Hindi",
        "es" to "Spanish",
        "fr" to "French",
        "de" to "German",
        "it" to "Italian",
        "pt" to "Portuguese",
        "ja" to "Japanese",
        "ko" to "Korean",
        "zh" to "Chinese",
        "ar" to "Arabic",
        "ru" to "Russian",
        "tr" to "Turkish",
    )

    private var loaded = false

    fun ensureLoaded() {
        if (loaded) return
        loaded = true
        runCatching {
            _publicTraktCommentsEnabled.value =
                CustomTrackingKeysStorage.loadPublicTraktCommentsEnabled() ?: true
            _customTraktClientId.value =
                CustomTrackingKeysStorage.loadCustomTraktClientId().orEmpty().trim()
            _customSimklClientId.value =
                CustomTrackingKeysStorage.loadCustomSimklClientId().orEmpty().trim()
            _includeNuvioLibraryWithTracker.value = false
            _tmdbReviewsEnabled.value =
                CustomTrackingKeysStorage.loadTmdbReviewsEnabled() ?: true
            _wetrakrCommentsEnabled.value =
                CustomTrackingKeysStorage.loadWetrakrCommentsEnabled() ?: true
            _commentTranslationLang.value =
                CustomTrackingKeysStorage.loadCommentTranslationLang().orEmpty().trim()
        }
    }

    fun effectiveTraktClientId(): String {
        ensureLoaded()
        return _customTraktClientId.value.ifBlank { TraktConfig.CLIENT_ID.trim() }
    }

    fun effectiveSimklClientId(): String {
        ensureLoaded()
        return _customSimklClientId.value.ifBlank { SimklConfig.CLIENT_ID.trim() }
    }

    fun setPublicTraktCommentsEnabled(enabled: Boolean) {
        ensureLoaded()
        runCatching { CustomTrackingKeysStorage.savePublicTraktCommentsEnabled(enabled) }
        _publicTraktCommentsEnabled.value = enabled
    }

    fun setCustomTraktClientId(clientId: String) {
        ensureLoaded()
        val trimmed = clientId.trim()
        runCatching { CustomTrackingKeysStorage.saveCustomTraktClientId(trimmed) }
        _customTraktClientId.value = trimmed
    }

    fun setCustomSimklClientId(clientId: String) {
        ensureLoaded()
        val trimmed = clientId.trim()
        runCatching { CustomTrackingKeysStorage.saveCustomSimklClientId(trimmed) }
        _customSimklClientId.value = trimmed
    }

    fun setIncludeNuvioLibraryWithTracker(enabled: Boolean) {
        ensureLoaded()
        runCatching { CustomTrackingKeysStorage.saveIncludeNuvioLibraryWithTracker(enabled) }
        _includeNuvioLibraryWithTracker.value = enabled
    }

    fun setTmdbReviewsEnabled(enabled: Boolean) {
        ensureLoaded()
        runCatching { CustomTrackingKeysStorage.saveTmdbReviewsEnabled(enabled) }
        _tmdbReviewsEnabled.value = enabled
    }

    fun setWetrakrCommentsEnabled(enabled: Boolean) {
        ensureLoaded()
        runCatching { CustomTrackingKeysStorage.saveWetrakrCommentsEnabled(enabled) }
        _wetrakrCommentsEnabled.value = enabled
    }

    fun setCommentTranslationLang(langCode: String) {
        ensureLoaded()
        val trimmed = langCode.trim().lowercase()
        runCatching { CustomTrackingKeysStorage.saveCommentTranslationLang(trimmed) }
        _commentTranslationLang.value = trimmed
    }

    fun commentTranslationLabel(code: String): String =
        COMMENT_TRANSLATION_LANGUAGES.firstOrNull { it.first == code }?.second ?: "None (original language)"
}
