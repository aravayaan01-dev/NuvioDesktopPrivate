package com.nuvio.app.features.streams

/**
 * Matches Nuvio Enhanced stream search + quick quality/codec/HDR/audio/cached filters + sorting.
 */
internal enum class DesktopStreamSort(val label: String) {
    DEFAULT("Default"),
    QUALITY("Quality"),
    SMALLEST("Smallest"),
    LARGEST("Largest"),
}

internal data class DesktopStreamFilterState(
    val searchQuery: String = "",
    val resolution: String? = null, // "4K", "1080p", "720p"
    val dvOnly: Boolean = false,
    val hdrOnly: Boolean = false,
    val hevcOnly: Boolean = false,
    val atmosOnly: Boolean = false,
    val cachedOnly: Boolean = false,
    val sort: DesktopStreamSort = DesktopStreamSort.DEFAULT,
) {
    val activeCount: Int
        get() = (if (searchQuery.isNotBlank()) 1 else 0) +
            (if (resolution != null) 1 else 0) +
            (if (dvOnly) 1 else 0) +
            (if (hdrOnly) 1 else 0) +
            (if (hevcOnly) 1 else 0) +
            (if (atmosOnly) 1 else 0) +
            (if (cachedOnly) 1 else 0) +
            (if (sort != DesktopStreamSort.DEFAULT) 1 else 0)
}

internal object DesktopStreamFiltering {
    private val res4k = Regex("""(?<![a-z0-9])(2160p|4k|uhd|3840x2160)(?![a-z0-9])""", RegexOption.IGNORE_CASE)
    private val res1080 = Regex("""(?<![a-z0-9])(1080p|1080i|fhd|1920x1080)(?![a-z0-9])""", RegexOption.IGNORE_CASE)
    private val res720 = Regex("""(?<![a-z0-9])(720p|1280x720)(?![a-z0-9])""", RegexOption.IGNORE_CASE)
    private val dvRegex = Regex("""(?<![a-z0-9])(dv|dovi|dolby ?vision)(?![a-z0-9])""", RegexOption.IGNORE_CASE)
    private val hdrRegex = Regex("""(?<![a-z0-9])(hdr10\+?|hdr|hlg|dv|dovi|dolby ?vision)(?![a-z0-9])""", RegexOption.IGNORE_CASE)
    private val hevcRegex = Regex("""(?<![a-z0-9])(hevc|x265|h\.? ?265)(?![a-z0-9])""", RegexOption.IGNORE_CASE)
    private val atmosRegex = Regex("""(?<![a-z0-9])atmos(?![a-z0-9])""", RegexOption.IGNORE_CASE)
    private val cachedMarkers = Regex("""(⚡|\+\]|(?<![a-z0-9])(instant|cached)(?![a-z0-9]))""", RegexOption.IGNORE_CASE)

    private fun searchableText(stream: StreamItem): String = buildString {
        stream.name?.let { append(it).append(' ') }
        stream.title?.let { append(it).append(' ') }
        stream.description?.let { append(it).append(' ') }
        stream.addonName.let { append(it).append(' ') }
        stream.sourceName?.let { append(it).append(' ') }
        stream.behaviorHints.filename?.let { append(it).append(' ') }
        stream.badges.forEach { append(it.name).append(' ') }
    }

    private fun resolutionRank(text: String): Int = when {
        res4k.containsMatchIn(text) -> 4
        res1080.containsMatchIn(text) -> 3
        res720.containsMatchIn(text) -> 2
        else -> 1
    }

    fun apply(
        streams: List<StreamItem>,
        filter: DesktopStreamFilterState,
        runtimeMinutes: Int? = null,
    ): List<StreamItem> {
        val query = filter.searchQuery.trim().lowercase()
        val filtered = streams.filter { stream ->
            val text = searchableText(stream)
            if (query.isNotEmpty() && !text.lowercase().contains(query)) return@filter false
            if (filter.resolution == "4K" && !res4k.containsMatchIn(text)) return@filter false
            if (filter.resolution == "1080p" && !res1080.containsMatchIn(text)) return@filter false
            if (filter.resolution == "720p" && !res720.containsMatchIn(text)) return@filter false
            if (filter.dvOnly && !dvRegex.containsMatchIn(text)) return@filter false
            if (filter.hdrOnly && !hdrRegex.containsMatchIn(text)) return@filter false
            if (filter.hevcOnly && !hevcRegex.containsMatchIn(text)) return@filter false
            if (filter.atmosOnly && !atmosRegex.containsMatchIn(text)) return@filter false
            if (filter.cachedOnly && !(stream.isCachedDebridTorrentStream || cachedMarkers.containsMatchIn(text))) return@filter false
            true
        }

        val sorted = when (filter.sort) {
            DesktopStreamSort.DEFAULT -> filtered
            DesktopStreamSort.QUALITY -> filtered.sortedByDescending { resolutionRank(searchableText(it)) }
            DesktopStreamSort.SMALLEST -> filtered.sortedBy { StreamConnectionFitRepository.estimateSizeBytes(it) ?: Long.MAX_VALUE }
            DesktopStreamSort.LARGEST -> filtered.sortedByDescending { StreamConnectionFitRepository.estimateSizeBytes(it) ?: 0L }
        }

        return StreamConnectionFitRepository.apply(sorted, runtimeMinutes)
    }
}
