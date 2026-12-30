package com.nuvio.app.features.wetrakr

import com.nuvio.app.features.tracking.TrackingMediaKind
import com.nuvio.app.features.tracking.TrackingMediaReference
import com.nuvio.app.features.tracking.TrackingMutationResult
import com.nuvio.app.features.tracking.TrackingProviderId
import com.nuvio.app.features.tracking.TrackingRatingProvider
import com.nuvio.app.features.tracking.TrackingRatings
import com.nuvio.app.features.tracking.TrackingRefreshIntent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal class WeTrakrRatingsProvider(
    private val sync: WeTrakrSyncRepository,
    private val api: WeTrakrApiClient,
    private val writes: WeTrakrTrackingWrites,
) : TrackingRatingProvider {
    override val providerId = TrackingProviderId.WETRAKR
    override val changes: Flow<Any?> = sync.state

    override fun supports(media: TrackingMediaReference): Boolean = writes.resolve(media) != null

    override fun rating(media: TrackingMediaReference): Double? {
        val target = writes.resolve(media) ?: return null
        val type = ratingType(media, target)
        val season = media.episode?.season
        val episode = media.episode?.number
        return sync.currentProjection().snapshot.ratings.firstOrNull { entry ->
            entry.type.equals(type, ignoreCase = true) &&
                entry.ids.aliases().any { alias -> target.ids.aliases().any { it.equals(alias, ignoreCase = true) } } &&
                (type != WeTrakrMediaType.EPISODE || (entry.season == season && entry.number == episode))
        }?.rating
    }

    override suspend fun rate(
        profileId: Int,
        media: TrackingMediaReference,
        rating: Int?,
    ): TrackingMutationResult {
        val authScope = sync.currentScope()
        if (authScope.profileId != profileId) return TrackingMutationResult(attemptedCount = 1, notFoundCount = 1)
        val resolved = writes.resolve(media) ?: return TrackingMutationResult(attemptedCount = 1, notFoundCount = 1)
        val type = ratingType(media, resolved)
        val value = rating?.coerceIn(1, TrackingRatings.MAX)
        val season = media.episode?.season
        val episode = media.episode?.number
        return try {
            val doc = buildRatingDocument(type, resolved, season, episode, value)
            val response = api.post(
                authScope,
                if (value == null) "/sync/ratings/remove" else "/sync/ratings",
                doc,
            )
            val notFound = response.notFoundCount()
            if (notFound == 0) {
                sync.applyRating(
                    authScope,
                    WeTrakrRatingEntry(
                        type = type,
                        ids = resolved.ids,
                        season = season.takeIf { type == WeTrakrMediaType.EPISODE },
                        number = episode.takeIf { type == WeTrakrMediaType.EPISODE },
                        rating = value?.toDouble() ?: 0.0,
                    ),
                    value?.toDouble(),
                )
            }
            TrackingMutationResult(attemptedCount = 1, notFoundCount = notFound)
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            TrackingMutationResult(attemptedCount = 1, notFoundCount = 1)
        }
    }

    override fun onEnabled() {
        sync.refreshAsync(TrackingRefreshIntent.INVALIDATED)
    }

    private fun ratingType(media: TrackingMediaReference, target: WeTrakrTarget): String = when {
        target.isMovie -> WeTrakrMediaType.MOVIE
        media.episode != null -> WeTrakrMediaType.EPISODE
        else -> WeTrakrMediaType.SHOW
    }

    private fun buildRatingDocument(
        type: String,
        target: WeTrakrTarget,
        season: Int?,
        episode: Int?,
        rating: Int?,
    ): JsonObject = buildJsonObject {
        val item = buildJsonObject {
            target.putIdentity(this)
            when (type) {
                WeTrakrMediaType.MOVIE, WeTrakrMediaType.SHOW -> rating?.let { put("rating", it) }
                WeTrakrMediaType.EPISODE -> put("seasons", buildJsonArray {
                    add(buildJsonObject {
                        put("number", season ?: 1)
                        put("episodes", buildJsonArray {
                            add(buildJsonObject {
                                put("number", episode ?: 1)
                                rating?.let { put("rating", it) }
                            })
                        })
                    })
                })
            }
        }
        put(if (target.isMovie) "movies" else "shows", buildJsonArray { add(item) })
    }
}
