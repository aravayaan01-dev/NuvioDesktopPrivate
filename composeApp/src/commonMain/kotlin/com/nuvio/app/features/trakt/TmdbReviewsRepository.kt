package com.nuvio.app.features.trakt

import com.nuvio.app.features.addons.httpGetText
import com.nuvio.app.features.details.MetaDetails
import com.nuvio.app.features.tmdb.TmdbService
import com.nuvio.app.features.tmdb.TmdbSettingsRepository
import com.nuvio.app.features.tmdb.buildTmdbUrl
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.math.abs
import kotlin.math.roundToInt

private const val TMDB_REVIEWS_CACHE_TTL_MS = 10 * 60_000L
private val TMDB_SPOILER_TAG_REGEX = Regex("(?is)\\[spoiler\\].*?\\[/spoiler\\]|>!.*?!<")
private val TMDB_SPOILER_MARKER_REGEX = Regex("\\[/?spoiler\\]|>!|!<", RegexOption.IGNORE_CASE)
private val TMDB_SPOILER_PHRASE_REGEX = Regex(
    "(?i)(\\*{1,2}\\s*spoilers?\\s*\\*{1,2}|\\bspoilers?\\s*:|\\b(?:spoilers?\\s+(?:alert|warning|ahead)|contains\\s+spoilers?|major\\s+spoilers?)\\b)",
)

internal object TmdbReviewsRepository {
    private val json = Json { ignoreUnknownKeys = true }
    private val cacheMutex = Mutex()
    private val cache = mutableMapOf<String, CachedReviews>()

    private data class CachedReviews(
        val items: List<TraktCommentReview>,
        val updatedAtMs: Long,
    )

    suspend fun getReviews(meta: MetaDetails): List<TraktCommentReview> {
        val apiKey = TmdbSettingsRepository.effectiveApiKey().trim()
        if (apiKey.isBlank()) return emptyList()

        val mediaType = when (meta.type.trim().lowercase()) {
            "movie", "film" -> "movie"
            "series", "show", "tv", "tvshow" -> "tv"
            else -> return emptyList()
        }

        val tmdbId = runCatching {
            TmdbService.ensureTmdbId(meta.id, mediaType)?.toIntOrNull()
        }.getOrNull() ?: return emptyList()

        val cacheKey = "$mediaType|$tmdbId"
        cacheMutex.withLock {
            val cached = cache[cacheKey]
            if (cached != null && TraktPlatformClock.nowEpochMs() - cached.updatedAtMs <= TMDB_REVIEWS_CACHE_TTL_MS) {
                return cached.items
            }
        }

        val endpoint = if (mediaType == "movie") "movie/$tmdbId/reviews" else "tv/$tmdbId/reviews"
        val url = buildTmdbUrl(endpoint = endpoint, apiKey = apiKey, query = mapOf("page" to "1"))
        val raw = runCatching { httpGetText(url) }.getOrNull() ?: return emptyList()
        val parsed = runCatching { json.decodeFromString<TmdbReviewsResponseDto>(raw) }.getOrNull() ?: return emptyList()

        val items = parsed.results
            .filter { !it.content.isNullOrBlank() }
            .mapIndexed { idx, dto ->
                val displayName = dto.authorDetails?.name?.takeIf { it.isNotBlank() }
                    ?: dto.author?.takeIf { it.isNotBlank() }
                    ?: dto.authorDetails?.username?.takeIf { it.isNotBlank() }
                    ?: "TMDB User"
                val username = dto.authorDetails?.username?.takeIf { it.isNotBlank() }
                val rating = dto.authorDetails?.rating?.roundToInt()?.takeIf { it in 1..10 }
                val stableId = -(abs(dto.id.hashCode().toLong()) + 1_000_000L + idx.toLong())
                val rawContent = dto.content.orEmpty().trim()
                val hasSpoiler = TMDB_SPOILER_TAG_REGEX.containsMatchIn(rawContent) ||
                    TMDB_SPOILER_PHRASE_REGEX.containsMatchIn(rawContent)
                val cleanedContent = rawContent.replace(TMDB_SPOILER_MARKER_REGEX, "").trim()
                TraktCommentReview(
                    id = stableId,
                    authorDisplayName = displayName,
                    authorUsername = username,
                    comment = cleanedContent,
                    spoiler = false,
                    containsInlineSpoilers = hasSpoiler,
                    review = true,
                    likes = 0,
                    rating = rating,
                    createdAt = dto.createdAt,
                    updatedAt = dto.updatedAt,
                    source = CommentSource.TMDB,
                )
            }

        cacheMutex.withLock {
            cache[cacheKey] = CachedReviews(items = items, updatedAtMs = TraktPlatformClock.nowEpochMs())
        }
        return items
    }
}

@Serializable
private data class TmdbReviewsResponseDto(
    @SerialName("results") val results: List<TmdbReviewItemDto> = emptyList(),
)

@Serializable
private data class TmdbReviewItemDto(
    @SerialName("id") val id: String = "",
    @SerialName("author") val author: String? = null,
    @SerialName("author_details") val authorDetails: TmdbReviewAuthorDto? = null,
    @SerialName("content") val content: String? = null,
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("updated_at") val updatedAt: String? = null,
)

@Serializable
private data class TmdbReviewAuthorDto(
    @SerialName("name") val name: String? = null,
    @SerialName("username") val username: String? = null,
    @SerialName("rating") val rating: Double? = null,
)
