package com.nuvio.app.features.streams

internal actual object StreamConnectionFitPlatform {
    actual val isSupported: Boolean = false
    actual fun loadMode(): String? = null
    actual fun saveMode(modeName: String) = Unit
    actual fun loadSpeedMbps(): Double? = null
    actual fun saveSpeedMbps(mbps: Double) = Unit
    actual suspend fun measureSpeedMbps(): Double? = null
}
