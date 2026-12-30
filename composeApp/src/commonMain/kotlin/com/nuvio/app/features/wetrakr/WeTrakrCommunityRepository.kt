package com.nuvio.app.features.wetrakr

import com.nuvio.app.features.details.MetaDetails
import com.nuvio.app.features.trakt.CommentSource
import com.nuvio.app.features.trakt.TraktCommentReview
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

private val WETRAKR_INLINE_SPOILER_REGEX = Regex("(?is)\\[spoiler\\].*?\\[/spoiler\\]")
private val WETRAKR_INLINE_SPOILER_TAG_REGEX = Regex("\\[/?spoiler\\]", RegexOption.IGNORE_CASE)
private val WETRAKR_HTML_TAG_REGEX = Regex("<[^>]+>")
private val WETRAKR_BR_REGEX = Regex("<br\\s*/?>", RegexOption.IGNORE_CASE)
private val WETRAKR_P_CLOSE_REGEX = Regex("</p\\s*>", RegexOption.IGNORE_CASE)
private val WETRAKR_WHITESPACE_REGEX = Regex("\\n{3,}")
private val IMDB_REGEX = Regex("tt\\d+")
private const val WETRAKR_COMMENT_ID_OFFSET = 8_000_000_000_000L

internal object WeTrakrCommunityRepository {
    private val lock = Mutex()
    private val inFlightMediaLookups = mutableMapOf<String, CompletableDeferred<Long?>>()
    private val mediaIds = mutableMapOf<String, Long>()
    private val episodeIds = mutableMapOf<String, Long>()
    private val commentsCache = mutableMapOf<String, List<TraktCommentReview>>()
    private val ratingsCache = mutableMapOf<String, Double>()

    fun isConfigured(): Boolean = WeTrakrConfig.CLIENT_ID.isNotBlank()

    suspend fun getComments(
        meta: MetaDetails,
        page: Int = 1,
        season: Int? = null,
        episode: Int? = null,
        forceRefresh: Boolean = false,
    ): List<TraktCommentReview> {
        if (!isConfigured()) return emptyList()
        val isShow = !meta.type.equals("movie", ignoreCase = true)
        val mediaId = resolveMediaId(meta, isShow) ?: return emptyList()

        val (path, cacheKey) = if (isShow && season != null && episode != null) {
            val epId = resolveEpisodeId(mediaId, season, episode) ?: return emptyList()
            "/episodes/$epId/comments" to "ep|$epId|$page"
        } else {
            val section = if (isShow) "shows" else "movies"
            "/$section/$mediaId/comments" to "$section|$mediaId|$page"
        }

        if (!forceRefresh) {
            lock.withLock { commentsCache[cacheKey] }?.let { return it }
        }

        val response = runCatching {
            WeTrakrTracker.api.getOptionalAuth(
                path = path,
                query = listOf("page" to page.toString(), "limit" to "100", "sort" to "top"),
            )
        }.getOrNull() ?: return emptyList()
        if (response.status != 200) return emptyList()

        val parsed = decodeComments(response.body)
        val balanced = prioritizeOriginalWeTrakr(parsed)
        lock.withLock {
            if (commentsCache.size > 120) commentsCache.clear()
            commentsCache[cacheKey] = balanced
        }
        return balanced
    }

    private fun prioritizeOriginalWeTrakr(items: List<TraktCommentReview>): List<TraktCommentReview> {
        if (items.size <= 1) return items
        val native = items.filter { it.sourceOrigin.equals("wetrakr", ignoreCase = true) }
        val imported = items.filterNot { it.sourceOrigin.equals("wetrakr", ignoreCase = true) }
        if (native.isEmpty() || imported.isEmpty()) return items
        val out = ArrayList<TraktCommentReview>(items.size)
        var ni = 0
        var ii = 0
        while (ni < native.size || ii < imported.size) {
            if (ni < native.size) out.add(native[ni++])
            if (ii < imported.size) out.add(imported[ii++])
        }
        return out
    }

    suspend fun getCommunityRating(meta: MetaDetails): Double? {
        if (!isConfigured()) return null
        val isShow = !meta.type.equals("movie", ignoreCase = true)
        val mediaId = resolveMediaId(meta, isShow) ?: return null
        val section = if (isShow) "shows" else "movies"
        val cacheKey = "rating|$section|$mediaId"
        lock.withLock { ratingsCache[cacheKey] }?.let { return if (it > 0.0) it else null }

        val response = runCatching {
            WeTrakrTracker.api.getOptionalAuth(path = "/$section/$mediaId/ratings")
        }.getOrNull() ?: return null
        if (response.status != 200) return null

        val rating = runCatching {
            val root = response.json() as? JsonObject
            val wetrakrObj = root?.get("wetrakr") as? JsonObject
            val score = (wetrakrObj?.get("rating") as? JsonPrimitive)?.doubleOrNull
            val votes = (wetrakrObj?.get("votes") as? JsonPrimitive)?.longOrNull ?: 1L
            if (score != null && score > 0.0 && votes > 0L) score else null
        }.getOrNull()

        lock.withLock {
            if (ratingsCache.size > 500) ratingsCache.clear()
            ratingsCache[cacheKey] = rating ?: -1.0
        }
        return rating
    }

    private suspend fun resolveMediaId(meta: MetaDetails, isShow: Boolean): Long? {
        val imdb = listOfNotNull(meta.imdbId, meta.id).firstNotNullOfOrNull { IMDB_REGEX.find(it)?.value }
        val tmdb = meta.id.removePrefix("tmdb:").toLongOrNull()?.takeIf { it > 0L }
        val lookup = imdb?.let { "imdb" to it } ?: tmdb?.let { "tmdb" to it.toString() } ?: return null
        val type = if (isShow) "show" else "movie"
        val key = "$type|${lookup.first}|${lookup.second}"
        val (deferred, isOwner) = lock.withLock {
            mediaIds[key]?.let { return it }
            val existing = inFlightMediaLookups[key]
            if (existing != null) existing to false
            else CompletableDeferred<Long?>().also { inFlightMediaLookups[key] = it } to true
        }
        if (!isOwner) return deferred.await()

        try {
            val response = runCatching {
                WeTrakrTracker.api.getOptionalAuth(
                    path = "/media/external/${lookup.first}/${lookup.second}",
                    query = listOf("type" to type),
                )
            }.getOrNull()
            val id = if (response != null && response.status == 200) {
                ((response.json() as? JsonObject)?.get("id") as? JsonPrimitive)?.longOrNull?.takeIf { it > 0L }
            } else {
                null
            }
            if (id != null) {
                lock.withLock {
                    if (mediaIds.size > 500) mediaIds.clear()
                    mediaIds[key] = id
                }
            }
            deferred.complete(id)
            return id
        } catch (t: Throwable) {
            deferred.complete(null)
            throw t
        } finally {
            lock.withLock {
                if (inFlightMediaLookups[key] === deferred) {
                    inFlightMediaLookups.remove(key)
                }
            }
        }
    }

    private suspend fun resolveEpisodeId(showId: Long, season: Int, episode: Int): Long? {
        val key = "$showId|$season|$episode"
        lock.withLock { episodeIds[key] }?.let { return it }
        val response = runCatching {
            WeTrakrTracker.api.getOptionalAuth(path = "/shows/$showId/seasons/$season/episodes/$episode")
        }.getOrNull() ?: return null
        if (response.status != 200) return null
        val id = ((response.json() as? JsonObject)?.get("id") as? JsonPrimitive)?.longOrNull?.takeIf { it > 0L }
        if (id != null) {
            lock.withLock {
                if (episodeIds.size > 120) episodeIds.clear()
                episodeIds[key] = id
            }
        }
        return id
    }

    private fun decodeComments(body: String): List<TraktCommentReview> {
        val root = runCatching { weTrakrJson.parseToJsonElement(body) }.getOrNull() ?: return emptyList()
        val array = (root as? JsonArray) ?: (root as? JsonObject)?.get("data") as? JsonArray ?: return emptyList()
        return array.mapNotNull { elem ->
            val obj = elem as? JsonObject ?: return@mapNotNull null
            if (obj.bool("hidden") == true) return@mapNotNull null
            val rawId = obj.longVal("id")?.takeIf { it > 0L } ?: return@mapNotNull null
            val rawText = obj.strVal("text") ?: obj.strVal("comment") ?: return@mapNotNull null
            val hasInlineSpoilers = WETRAKR_INLINE_SPOILER_REGEX.containsMatchIn(rawText)
            val cleanedText = cleanWeTrakrCommentText(rawText)
            if (cleanedText.isBlank()) return@mapNotNull null

            val userObj = obj["user"] as? JsonObject
            val infoObj = userObj?.get("info") as? JsonObject
            val username = infoObj?.strVal("username") ?: userObj?.strVal("username")
            val displayName = infoObj?.strVal("display_name") ?: userObj?.strVal("display_name") ?: username ?: "WeTrakr User"
            val likes = obj.intVal("likes")
                ?: ((obj["interactions"] as? JsonObject)?.get("counter") as? JsonObject)?.intVal("likes")
                ?: 0
            val rating = obj.intVal("rating")?.takeIf { it in 1..10 }
            val origin = obj.strVal("source")?.lowercase() ?: "wetrakr"

            TraktCommentReview(
                id = WETRAKR_COMMENT_ID_OFFSET + rawId,
                authorDisplayName = displayName,
                authorUsername = username,
                comment = cleanedText,
                spoiler = obj.bool("spoiler") == true,
                containsInlineSpoilers = hasInlineSpoilers,
                review = obj.bool("is_long") == true,
                likes = likes.coerceAtLeast(0),
                rating = rating,
                createdAt = obj.strVal("comment_added_at") ?: obj.strVal("created_at"),
                updatedAt = obj.strVal("comment_updated_at") ?: obj.strVal("updated_at"),
                source = CommentSource.WETRAKR,
                sourceOrigin = origin,
                sourceUrl = "https://wetrakr.com/comments/$rawId",
            )
        }
    }

    private fun cleanWeTrakrCommentText(raw: String): String {
        val withoutSpoilers = raw.replace(WETRAKR_INLINE_SPOILER_TAG_REGEX, "")
        val withLineBreaks = withoutSpoilers
            .replace(WETRAKR_BR_REGEX, "\n")
            .replace(WETRAKR_P_CLOSE_REGEX, "\n\n")
            .replace(WETRAKR_HTML_TAG_REGEX, "")
        val decoded = withLineBreaks
            .replace("&amp;", "&")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&apos;", "'")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&nbsp;", " ")
        return decoded.replace(WETRAKR_WHITESPACE_REGEX, "\n\n").trim()
    }

    private fun JsonObject.strVal(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotBlank)

    private fun JsonObject.longVal(key: String): Long? =
        (this[key] as? JsonPrimitive)?.let { it.longOrNull ?: it.contentOrNull?.toLongOrNull() }

    private fun JsonObject.intVal(key: String): Int? =
        (this[key] as? JsonPrimitive)?.let { it.intOrNull ?: it.contentOrNull?.toIntOrNull() }

    private fun JsonObject.bool(key: String): Boolean? =
        (this[key] as? JsonPrimitive)?.booleanOrNull
}

internal fun weTrakrSourceDisplayName(origin: String?): String = when (origin?.lowercase()) {
    "letterboxd" -> "Letterboxd"
    "tvtime", "tv_time" -> "TV Time"
    "trakt" -> "Trakt"
    "tmdb" -> "TMDB"
    "imdb" -> "IMDb"
    "serializd" -> "Serializd"
    "simkl" -> "SIMKL"
    "senscritique" -> "SensCritique"
    "wetrakr", null, "" -> "WeTrakr"
    else -> origin.replaceFirstChar { it.uppercase() }
}
