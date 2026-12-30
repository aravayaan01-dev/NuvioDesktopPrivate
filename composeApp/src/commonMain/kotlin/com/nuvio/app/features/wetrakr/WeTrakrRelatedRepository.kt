package com.nuvio.app.features.wetrakr

import com.nuvio.app.features.details.MetaDetails
import com.nuvio.app.features.home.MetaPreview
import com.nuvio.app.features.home.PosterShape
import com.nuvio.app.features.tracking.parseTrackingExternalIds
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull

private const val WETRAKR_RELATED_LIMIT = 20
private const val WETRAKR_RELATED_CACHE_TTL_MS = 10L * 60_000L

object WeTrakrRelatedRepository {
    private data class CachedEntry(val items: List<MetaPreview>, val updatedAtMs: Long)

    private val cache = mutableMapOf<String, CachedEntry>()
    private val resolvedIds = mutableMapOf<String, Long>()

    fun isAvailable(): Boolean {
        WeTrakrTracker.ensureLoaded()
        return WeTrakrTracker.isAuthenticated.value
    }

    suspend fun getRelated(
        meta: MetaDetails,
        fallbackItemId: String? = null,
        fallbackItemType: String? = null,
    ): List<MetaPreview> {
        if (!isAvailable()) return emptyList()
        val scope = WeTrakrTracker.store.scope()
        val rawType = meta.type.ifBlank { fallbackItemType.orEmpty() }.lowercase()
        val isShow = rawType != "movie" && rawType != "film"
        val type = if (isShow) "show" else "movie"

        val external = listOfNotNull(meta.imdbId, meta.id, fallbackItemId)
            .map(::parseTrackingExternalIds)
        val imdb = external.firstNotNullOfOrNull { it.imdb?.takeIf(String::isNotBlank) }
        val tmdb = external.firstNotNullOfOrNull { it.tmdb?.takeIf { id -> id > 0 } }
        val tvdb = external.firstNotNullOfOrNull { it.tvdb?.takeIf(String::isNotBlank) }

        val lookup = when {
            imdb != null -> "imdb" to imdb
            tmdb != null -> "tmdb" to tmdb.toString()
            tvdb != null -> "tvdb" to tvdb.toString()
            else -> return emptyList()
        }

        val key = "$type|${lookup.first}|${lookup.second}"
        val now = kotlin.time.Clock.System.now().toEpochMilliseconds()
        cache[key]?.takeIf { now - it.updatedAtMs <= WETRAKR_RELATED_CACHE_TTL_MS }?.let {
            return it.items
        }

        val weTrakrId = resolvedIds[key] ?: resolveExternalId(scope, lookup.first, lookup.second, type)?.also {
            resolvedIds[key] = it
        } ?: return emptyList()

        val response = WeTrakrTracker.api.get(
            scope = scope,
            path = "/${if (isShow) "shows" else "movies"}/$weTrakrId/similar",
            query = listOf("limit" to WETRAKR_RELATED_LIMIT.toString()),
            allowNotFound = true,
        )
        if (response.status == 404 || response.status !in 200..299) {
            cache[key] = CachedEntry(emptyList(), now)
            return emptyList()
        }
        val items = parseSimilarItems(response.json(), isShow).distinctBy { "${it.type}:${it.id}" }
        cache[key] = CachedEntry(items, now)
        return items
    }

    private suspend fun resolveExternalId(
        scope: WeTrakrAuthScope,
        source: String,
        value: String,
        type: String,
    ): Long? {
        val response = WeTrakrTracker.api.get(
            scope = scope,
            path = "/media/external/$source/$value",
            query = listOf("type" to type),
            allowNotFound = true,
        )
        if (response.status !in 200..299) return null
        val obj = response.json() as? JsonObject ?: return null
        return (obj["id"] as? JsonPrimitive)?.longOrNull?.takeIf { it > 0L }
    }

    private fun parseSimilarItems(root: kotlinx.serialization.json.JsonElement?, defaultShow: Boolean): List<MetaPreview> {
        val array = when (root) {
            is JsonArray -> root
            is JsonObject -> listOf("items", "results", "data").firstNotNullOfOrNull { root[it] as? JsonArray }
            else -> null
        } ?: return emptyList()
        return array.mapNotNull { el ->
            val obj = el as? JsonObject ?: return@mapNotNull null
            val mediaObj = (obj["show"] as? JsonObject) ?: (obj["movie"] as? JsonObject) ?: obj
            val title = mediaObj.str("title", "name") ?: return@mapNotNull null
            val idsObj = mediaObj["ids"] as? JsonObject
            val imdb = idsObj?.str("imdb")
            val tmdb = idsObj?.long("tmdb")
            val contentId = imdb ?: tmdb?.let { "tmdb:$it" } ?: return@mapNotNull null
            val typeStr = mediaObj.str("type")?.lowercase()
            val isMovie = when (typeStr) {
                "movie" -> true
                "show", "series" -> false
                else -> !defaultShow
            }
            val poster = mediaObj.str("poster_path")?.toTmdbUrl("w500")
            val banner = mediaObj.str("backdrop_path")?.toTmdbUrl("w1280")
            val year = mediaObj.str("release_date", "first_air_date")?.take(4)?.takeIf { it.length == 4 }
            MetaPreview(
                id = contentId,
                type = if (isMovie) "movie" else "series",
                name = title,
                poster = poster,
                banner = banner,
                posterShape = PosterShape.Poster,
                releaseInfo = year,
                rawPosterUrl = poster,
            )
        }
    }

    private fun JsonObject.str(vararg keys: String): String? = keys.firstNotNullOfOrNull { k ->
        (this[k] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
    }

    private fun JsonObject.long(key: String): Long? =
        (this[key] as? JsonPrimitive)?.let { it.longOrNull ?: it.contentOrNull?.toLongOrNull() }?.takeIf { it > 0L }

    private fun String.toTmdbUrl(size: String): String =
        if (startsWith("http://") || startsWith("https://")) this
        else "${WeTrakrConfig.IMAGE_BASE_URL}/$size/${trimStart('/')}"

    fun clearCache() {
        cache.clear()
        resolvedIds.clear()
    }
}
