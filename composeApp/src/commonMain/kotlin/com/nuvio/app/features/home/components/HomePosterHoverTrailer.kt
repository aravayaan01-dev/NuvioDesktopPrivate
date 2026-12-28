package com.nuvio.app.features.home.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import com.nuvio.app.features.details.MetaDetailsRepository
import com.nuvio.app.features.details.components.HeroTrailerPlayerSurface
import com.nuvio.app.features.details.selectHeroTrailer
import com.nuvio.app.features.details.youtubePlaybackUrl
import com.nuvio.app.features.home.MetaPreview
import com.nuvio.app.features.home.stableKey
import com.nuvio.app.features.trailer.TrailerPlaybackResolver
import com.nuvio.app.features.trailer.TrailerPlaybackSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

private const val HoverTrailerFadeDurationMillis = 480
private const val HoverTrailerInstantFadeDurationMillis = 120
private const val HoverTrailerCacheTtlMillis = 15 * 60_000L

private data class CachedHoverTrailer(
    val source: TrailerPlaybackSource,
    val cachedAtMs: Long,
)

private val hoverTrailerCache = mutableMapOf<String, CachedHoverTrailer>()

@Composable
internal fun HomePosterHoverTrailer(
    playbackSource: TrailerPlaybackSource?,
    soundEnabled: Boolean,
    startPositionSeconds: Int,
    instant: Boolean = false,
    modifier: Modifier = Modifier,
    onFinished: () -> Unit = {},
) {
    val fadeMillis = if (instant) HoverTrailerInstantFadeDurationMillis else HoverTrailerFadeDurationMillis
    var trailerReady by remember(playbackSource?.videoUrl, playbackSource?.audioUrl) { mutableStateOf(false) }
    var trailerFinished by remember(playbackSource?.videoUrl, playbackSource?.audioUrl) { mutableStateOf(false) }
    var playerMounted by remember(playbackSource?.videoUrl, playbackSource?.audioUrl) {
        mutableStateOf(playbackSource != null)
    }
    val trailerAlpha by animateFloatAsState(
        targetValue = if (trailerReady && !trailerFinished) 1f else 0f,
        animationSpec = tween(durationMillis = fadeMillis),
        label = "poster_hover_trailer_alpha",
    )

    LaunchedEffect(trailerFinished, playbackSource, fadeMillis) {
        if (trailerFinished && playbackSource != null) {
            delay(fadeMillis.toLong())
            playerMounted = false
            onFinished()
        }
    }

    playbackSource?.takeIf { playerMounted }?.let { source ->
        HeroTrailerPlayerSurface(
            sourceUrl = source.videoUrl,
            sourceAudioUrl = source.audioUrl,
            playWhenReady = !trailerFinished,
            muted = !soundEnabled,
            startPositionMillis = startPositionSeconds.toLong() * 1_000L,
            fillFrame = true,
            modifier = modifier.graphicsLayer { alpha = trailerAlpha },
            onReady = {
                if (!trailerFinished) {
                    trailerReady = true
                }
            },
            onEnded = {
                trailerReady = false
                trailerFinished = true
            },
            onError = {
                trailerReady = false
                trailerFinished = true
            },
        )
    }
}

internal suspend fun resolveHomePosterHoverTrailerPlaybackSource(
    item: MetaPreview,
): TrailerPlaybackSource? {
    val cacheKey = item.stableKey()
    val now = com.nuvio.app.features.trakt.TraktPlatformClock.nowEpochMs()
    hoverTrailerCache[cacheKey]?.let { cached ->
        if (now - cached.cachedAtMs <= HoverTrailerCacheTtlMillis) {
            return cached.source
        }
    }
    val meta = MetaDetailsRepository.peek(type = item.type, id = item.id)
        ?: MetaDetailsRepository.fetch(type = item.type, id = item.id)
    val trailer = selectHeroTrailer(meta?.trailers.orEmpty())
        ?: return null
    return try {
        TrailerPlaybackResolver.resolveFromYouTubeUrl(trailer.youtubePlaybackUrl())?.also { resolved ->
            hoverTrailerCache[cacheKey] = CachedHoverTrailer(source = resolved, cachedAtMs = now)
        }
    } catch (cancellation: CancellationException) {
        throw cancellation
    } catch (_: Throwable) {
        null
    }
}
