package com.nuvio.app.features.tracking

import com.nuvio.app.core.storage.DesktopStorage

private const val trackingKeysStoreName = "nuvio_custom_tracking_keys"
private const val publicTraktCommentsKey = "public_trakt_comments_enabled"
private const val customTraktClientIdKey = "custom_trakt_client_id"
private const val customSimklClientIdKey = "custom_simkl_client_id"
private const val includeNuvioLibraryKey = "include_nuvio_library_with_tracker"
private const val tmdbReviewsEnabledKey = "tmdb_reviews_enabled"
private const val wetrakrCommentsEnabledKey = "wetrakr_comments_enabled"
private const val commentTranslationLangKey = "comment_translation_lang"

internal actual object CustomTrackingKeysStorage {
    private val store = DesktopStorage.store(trackingKeysStoreName)

    actual fun loadPublicTraktCommentsEnabled(): Boolean? =
        store.getBoolean(publicTraktCommentsKey)

    actual fun savePublicTraktCommentsEnabled(enabled: Boolean) {
        store.putBoolean(publicTraktCommentsKey, enabled)
    }

    actual fun loadCustomTraktClientId(): String? =
        store.getString(customTraktClientIdKey)

    actual fun saveCustomTraktClientId(clientId: String) {
        store.putString(customTraktClientIdKey, clientId.trim().ifBlank { null })
    }

    actual fun loadCustomSimklClientId(): String? =
        store.getString(customSimklClientIdKey)

    actual fun saveCustomSimklClientId(clientId: String) {
        store.putString(customSimklClientIdKey, clientId.trim().ifBlank { null })
    }

    actual fun loadIncludeNuvioLibraryWithTracker(): Boolean? =
        store.getBoolean(includeNuvioLibraryKey)

    actual fun saveIncludeNuvioLibraryWithTracker(enabled: Boolean) {
        store.putBoolean(includeNuvioLibraryKey, enabled)
    }

    actual fun loadTmdbReviewsEnabled(): Boolean? =
        store.getBoolean(tmdbReviewsEnabledKey)

    actual fun saveTmdbReviewsEnabled(enabled: Boolean) {
        store.putBoolean(tmdbReviewsEnabledKey, enabled)
    }

    actual fun loadWetrakrCommentsEnabled(): Boolean? =
        store.getBoolean(wetrakrCommentsEnabledKey)

    actual fun saveWetrakrCommentsEnabled(enabled: Boolean) {
        store.putBoolean(wetrakrCommentsEnabledKey, enabled)
    }

    actual fun loadCommentTranslationLang(): String? =
        store.getString(commentTranslationLangKey)

    actual fun saveCommentTranslationLang(lang: String) {
        store.putString(commentTranslationLangKey, lang.trim().ifBlank { null })
    }
}
