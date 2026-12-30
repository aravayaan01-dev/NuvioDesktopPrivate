package com.nuvio.app.features.mdblist

import com.nuvio.app.features.details.MetaDetails
import com.nuvio.app.features.details.MetaExternalRating
import com.nuvio.app.features.wetrakr.WeTrakrCommunityRepository
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope

object MdbListMetadataService {
    const val PROVIDER_IMDB = "imdb"
    const val PROVIDER_TMDB = "tmdb"
    const val PROVIDER_TOMATOES = "tomatoes"
    const val PROVIDER_METACRITIC = "metacritic"
    const val PROVIDER_TRAKT = "trakt"
    const val PROVIDER_LETTERBOXD = "letterboxd"
    const val PROVIDER_AUDIENCE = "audience"
    const val PROVIDER_MAL = "mal"
    const val PROVIDER_WETRAKR = "wetrakr"

    val PROVIDER_PRIORITY_ORDER = listOf(
        PROVIDER_IMDB,
        PROVIDER_TMDB,
        PROVIDER_TOMATOES,
        PROVIDER_METACRITIC,
        PROVIDER_TRAKT,
        PROVIDER_LETTERBOXD,
        PROVIDER_AUDIENCE,
        PROVIDER_MAL,
        PROVIDER_WETRAKR,
    )

    private val ratingsRepository = lazy { MdbListRatingsRepository(MdbListTracker.ratings) }
    private val repository by ratingsRepository
    private val imdbRegex = Regex("tt\\d+")

    fun shouldFetchForMeta(
        meta: MetaDetails,
        fallbackItemId: String,
        settings: MdbListSettings,
    ): Boolean {
        if (!settings.isActive) return false
        if (settings.enabledMdbListApiProviders().isEmpty()) return false
        return extractImdbId(meta.id) != null || extractImdbId(fallbackItemId) != null || extractImdbId(meta.imdbId) != null
    }

    suspend fun enrichMeta(
        meta: MetaDetails,
        fallbackItemId: String,
        settings: MdbListSettings,
    ): MetaDetails = coroutineScope {
        val wetrakrDeferred = if (settings.enabled && settings.useWeTrakr) {
            async {
                runCatching { WeTrakrCommunityRepository.getCommunityRating(meta) }.getOrNull()
                    ?.let { MetaExternalRating(source = PROVIDER_WETRAKR, value = it) }
            }
        } else {
            null
        }

        val credential = if (shouldFetchForMeta(meta, fallbackItemId, settings)) settings.credential else null
        val imdbId = if (credential != null) {
            extractImdbId(meta.id)
                ?: extractImdbId(fallbackItemId)
                ?: extractImdbId(meta.imdbId)
        } else {
            null
        }
        val mdbDeferred = if (credential != null && imdbId != null) {
            val mediaType = toMdbListMediaType(meta.type)
            val enabledProviders = settings.enabledMdbListApiProviders()
            async {
                repository.getRatings(
                    imdbId = imdbId,
                    mediaType = mediaType,
                    credential = credential,
                    providers = enabledProviders,
                )
            }
        } else {
            null
        }

        val ratings = mdbDeferred?.await().orEmpty()
        val weTrakrRating = wetrakrDeferred?.await()
        val merged = if (weTrakrRating != null && ratings.none { it.source == PROVIDER_WETRAKR }) {
            ratings + weTrakrRating
        } else {
            ratings
        }
        meta.copy(externalRatings = merged)
    }

    fun clearCache() {
        if (ratingsRepository.isInitialized()) repository.clearCache()
    }

    private fun extractImdbId(value: String?): String? {
        if (value.isNullOrBlank()) return null
        return imdbRegex.find(value)?.value
    }

    private fun toMdbListMediaType(metaType: String): String {
        val normalized = metaType.trim().lowercase()
        return if (normalized == "movie") "movie" else "show"
    }
}
