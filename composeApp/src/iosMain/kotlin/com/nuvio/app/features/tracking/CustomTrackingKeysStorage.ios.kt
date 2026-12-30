package com.nuvio.app.features.tracking

internal actual object CustomTrackingKeysStorage {
    actual fun loadPublicTraktCommentsEnabled(): Boolean? = null
    actual fun savePublicTraktCommentsEnabled(enabled: Boolean) = Unit
    actual fun loadCustomTraktClientId(): String? = null
    actual fun saveCustomTraktClientId(clientId: String) = Unit
    actual fun loadCustomSimklClientId(): String? = null
    actual fun saveCustomSimklClientId(clientId: String) = Unit
    actual fun loadIncludeNuvioLibraryWithTracker(): Boolean? = null
    actual fun saveIncludeNuvioLibraryWithTracker(enabled: Boolean) = Unit
    actual fun loadTmdbReviewsEnabled(): Boolean? = null
    actual fun saveTmdbReviewsEnabled(enabled: Boolean) = Unit
    actual fun loadWetrakrCommentsEnabled(): Boolean? = null
    actual fun saveWetrakrCommentsEnabled(enabled: Boolean) = Unit
    actual fun loadCommentTranslationLang(): String? = null
    actual fun saveCommentTranslationLang(lang: String) = Unit
}
