package com.nuvio.app.features.streams

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

internal enum class HeavyStreamMode(val label: String) {
    OFF("Off"),
    PUSH_DOWN("Push to bottom"),
    HIDE("Hide heavy streams"),
}

internal data class StreamConnectionFitState(
    val mode: HeavyStreamMode = HeavyStreamMode.PUSH_DOWN,
    val connectionMbps: Double = 25.0,
)

internal expect object StreamConnectionFitPlatform {
    val isSupported: Boolean
    fun loadMode(): String?
    fun saveMode(modeName: String)
    fun loadSpeedMbps(): Double?
    fun saveSpeedMbps(mbps: Double)
    suspend fun measureSpeedMbps(): Double?
}

/**
 * Matches Nuvio Reshaped's connection-aware stream filtering:
 * estimates each stream's average bitrate (size * 8 / runtime) and compares against
 * `connectionMbps / 1.5` headroom. Streams without known size stay untouched.
 */
internal object StreamConnectionFitRepository {
    private const val BITRATE_HEADROOM = 1.5
    private const val DEFAULT_RUNTIME_MINUTES = 120
    private const val MIN_SIZE_BYTES = 50L * 1024L * 1024L
    private const val MIN_PLAUSIBLE_MBPS = 0.2
    private const val MAX_PLAUSIBLE_MBPS = 250.0

    private val sizePattern = Regex("""(\d+(?:[.,]\d+)?)\s?(tb|gb|gib|mb|mib)\b""", RegexOption.IGNORE_CASE)

    private val _state = MutableStateFlow(StreamConnectionFitState())
    val state: StateFlow<StreamConnectionFitState> = _state.asStateFlow()

    private var loaded = false

    fun ensureLoaded() {
        if (loaded) return
        loaded = true
        runCatching {
            val savedMode = StreamConnectionFitPlatform.loadMode()
            val mode = HeavyStreamMode.entries.firstOrNull { it.name == savedMode } ?: HeavyStreamMode.PUSH_DOWN
            val mbps = StreamConnectionFitPlatform.loadSpeedMbps()?.takeIf { it in 1.0..2000.0 } ?: 25.0
            _state.value = StreamConnectionFitState(mode = mode, connectionMbps = mbps)
        }
    }

    fun setMode(mode: HeavyStreamMode) {
        ensureLoaded()
        _state.value = _state.value.copy(mode = mode)
        runCatching { StreamConnectionFitPlatform.saveMode(mode.name) }
    }

    fun setConnectionMbps(mbps: Double) {
        ensureLoaded()
        val clamped = mbps.coerceIn(1.0, 2000.0)
        _state.value = _state.value.copy(connectionMbps = clamped)
        runCatching { StreamConnectionFitPlatform.saveSpeedMbps(clamped) }
    }

    fun maxBitrateMbps(): Double {
        ensureLoaded()
        return _state.value.connectionMbps / BITRATE_HEADROOM
    }

    fun estimateSizeBytes(stream: StreamItem): Long? {
        stream.behaviorHints.videoSize?.takeIf { it >= MIN_SIZE_BYTES }?.let { return it }
        val combined = listOfNotNull(stream.name, stream.title, stream.description).joinToString(" ")
        val match = sizePattern.find(combined) ?: return null
        val number = match.groupValues[1].replace(',', '.').toDoubleOrNull() ?: return null
        val bytes = when (match.groupValues[2].lowercase()) {
            "tb" -> (number * 1_000_000_000_000.0).toLong()
            "gb", "gib" -> (number * 1_000_000_000.0).toLong()
            "mb", "mib" -> (number * 1_000_000.0).toLong()
            else -> return null
        }
        return bytes.takeIf { it >= MIN_SIZE_BYTES }
    }

    fun averageBitrateMbps(stream: StreamItem, runtimeMinutes: Int? = null): Double? {
        val sizeBytes = estimateSizeBytes(stream) ?: return null
        val minutes = runtimeMinutes?.takeIf { it in 10..600 } ?: DEFAULT_RUNTIME_MINUTES
        val mbps = sizeBytes * 8.0 / (minutes * 60.0) / 1_000_000.0
        return mbps.takeIf { it in MIN_PLAUSIBLE_MBPS..MAX_PLAUSIBLE_MBPS }
    }

    fun isHeavy(stream: StreamItem, runtimeMinutes: Int? = null): Boolean {
        ensureLoaded()
        val bitrate = averageBitrateMbps(stream, runtimeMinutes) ?: return false
        return bitrate > maxBitrateMbps()
    }

    fun apply(streams: List<StreamItem>, runtimeMinutes: Int? = null): List<StreamItem> {
        ensureLoaded()
        val mode = _state.value.mode
        if (mode == HeavyStreamMode.OFF || streams.isEmpty()) return streams
        return when (mode) {
            HeavyStreamMode.OFF -> streams
            HeavyStreamMode.HIDE -> streams.filterNot { isHeavy(it, runtimeMinutes) }
            HeavyStreamMode.PUSH_DOWN -> {
                val normal = ArrayList<StreamItem>(streams.size)
                val heavy = ArrayList<StreamItem>()
                for (stream in streams) {
                    if (isHeavy(stream, runtimeMinutes)) heavy += stream else normal += stream
                }
                if (heavy.isEmpty()) streams else normal + heavy
            }
        }
    }
}
