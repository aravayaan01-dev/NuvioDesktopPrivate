package com.nuvio.app.features.tracking

import com.nuvio.app.features.addons.httpGetTextWithHeaders
import io.ktor.http.encodeURLParameter
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

internal object CommentTranslator {
    private val lock = Mutex()
    private val cache = mutableMapOf<String, String>()
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun translateIfNeeded(
        commentId: Long,
        originalText: String,
        targetLang: String,
    ): String? {
        val lang = targetLang.trim().lowercase()
        if (lang.isBlank() || originalText.isBlank()) return null
        val key = "$commentId|$lang"
        lock.withLock { cache[key] }?.let { return if (it == originalText) null else it }

        val encoded = originalText.take(2500).encodeURLParameter()
        val url = "https://translate.googleapis.com/translate_a/single?client=gtx&sl=auto&tl=$lang&dt=t&q=$encoded"
        val body = runCatching {
            httpGetTextWithHeaders(url, mapOf("User-Agent" to "NuvioElevated/1.0"))
        }.getOrNull() ?: return null
        val translated = parseGoogleTranslate(body)?.trim()?.takeIf { it.isNotBlank() } ?: return null
        lock.withLock {
            if (cache.size > 400) cache.clear()
            cache[key] = translated
        }
        return if (translated.equals(originalText.trim(), ignoreCase = true)) null else translated
    }

    private fun parseGoogleTranslate(body: String): String? = runCatching {
        val outer = json.parseToJsonElement(body) as? JsonArray ?: return null
        val segments = outer.getOrNull(0) as? JsonArray ?: return null
        buildString {
            for (elem in segments) {
                val pair = elem as? JsonArray ?: continue
                val part = (pair.getOrNull(0) as? JsonPrimitive)?.contentOrNull
                if (!part.isNullOrEmpty() && part != "null") append(part)
            }
        }.takeIf { it.isNotBlank() }
    }.getOrNull()
}
