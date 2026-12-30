package com.nuvio.app.features.details.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nuvio.app.core.ui.SkeletonBlock
import com.nuvio.app.core.ui.ShelfRow
import com.nuvio.app.core.ui.nuvioDesktopDragScroll
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.core.ui.nuvioHorizontalScrollBleed
import com.nuvio.app.core.ui.withDuplicateSafeLazyKeys
import com.nuvio.app.features.details.MetaVideo
import com.nuvio.app.features.tracking.CommentTranslator
import com.nuvio.app.features.tracking.CustomTrackingKeys
import com.nuvio.app.features.trakt.CommentSource
import com.nuvio.app.features.trakt.TraktCommentReview
import com.nuvio.app.features.wetrakr.weTrakrSourceDisplayName
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.distinctUntilChanged
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource

enum class CommentsMode {
    TITLE,
    EPISODE,
}

@Composable
fun DetailCommentsSection(
    comments: List<TraktCommentReview>,
    isLoading: Boolean,
    isLoadingMore: Boolean,
    canLoadMore: Boolean,
    error: String?,
    onRetry: () -> Unit,
    onLoadMore: () -> Unit,
    onCommentClick: (TraktCommentReview) -> Unit,
    modifier: Modifier = Modifier,
    showHeader: Boolean = true,
    horizontalScrollPadding: Dp = 0.dp,
    commentsMode: CommentsMode = CommentsMode.TITLE,
    availableEpisodes: List<MetaVideo> = emptyList(),
    selectedEpisode: MetaVideo? = null,
    onCommentsModeSelected: (CommentsMode) -> Unit = {},
    onEpisodeSelected: (MetaVideo) -> Unit = {},
) {
    val listState = rememberLazyListState()
    val translationLang by remember {
        CustomTrackingKeys.ensureLoaded()
        CustomTrackingKeys.commentTranslationLang
    }.collectAsStateWithLifecycle()

    LaunchedEffect(listState, comments.size, canLoadMore, isLoadingMore, isLoading, error) {
        if (isLoading || !error.isNullOrBlank()) return@LaunchedEffect
        snapshotFlow {
            val lastVisibleIndex = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1
            val totalItems = listState.layoutInfo.totalItemsCount
            canLoadMore && !isLoadingMore && totalItems > 0 && lastVisibleIndex >= totalItems - 3
        }
            .distinctUntilChanged()
            .collect { shouldLoadMore ->
                if (shouldLoadMore) onLoadMore()
            }
    }

    Column(modifier = modifier.fillMaxWidth()) {
        if (showHeader) {
            CommentsHeader(
                commentsMode = commentsMode,
                availableEpisodes = availableEpisodes,
                selectedEpisode = selectedEpisode,
                onCommentsModeSelected = onCommentsModeSelected,
                onEpisodeSelected = onEpisodeSelected,
            )
            Spacer(modifier = Modifier.height(12.dp))
        }

        when {
            isLoading -> {
                val loadingListState = rememberLazyListState()
                LazyRow(
                    state = loadingListState,
                    modifier = Modifier
                        .nuvioHorizontalScrollBleed(horizontalScrollPadding)
                        .fillMaxWidth()
                        .nuvioDesktopDragScroll(loadingListState),
                    contentPadding = PaddingValues(horizontal = horizontalScrollPadding),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    items(3) {
                        LoadingCommentCard()
                    }
                }
            }

            !error.isNullOrBlank() -> {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = error,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Button(
                        onClick = onRetry,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.surfaceVariant,
                            contentColor = MaterialTheme.colorScheme.onSurface,
                        ),
                    ) {
                        Text(stringResource(Res.string.action_retry))
                    }
                }
            }

            comments.isEmpty() -> {
                Text(
                    text = stringResource(Res.string.detail_comments_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            else -> {
                ShelfRow(
                    state = listState,
                    modifier = Modifier
                        .nuvioHorizontalScrollBleed(horizontalScrollPadding)
                        .fillMaxWidth(),
                    contentPadding = PaddingValues(horizontal = horizontalScrollPadding),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    items(
                        items = comments.withDuplicateSafeLazyKeys { it.id },
                        key = { it.lazyKey },
                    ) { keyedReview ->
                        val review = keyedReview.value
                        CommentCard(
                            review = review,
                            translationLang = translationLang,
                            onClick = { onCommentClick(review) },
                        )
                    }
                    if (isLoadingMore) {
                        item(key = "loading_more_comments") {
                            LoadingCommentCard()
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CommentsHeader(
    commentsMode: CommentsMode,
    availableEpisodes: List<MetaVideo>,
    selectedEpisode: MetaVideo?,
    onCommentsModeSelected: (CommentsMode) -> Unit,
    onEpisodeSelected: (MetaVideo) -> Unit,
) {
    val tmdbReviewsEnabled by remember {
        CustomTrackingKeys.ensureLoaded()
        CustomTrackingKeys.tmdbReviewsEnabled
    }.collectAsStateWithLifecycle()
    val wetrakrCommentsEnabled by remember {
        CustomTrackingKeys.ensureLoaded()
        CustomTrackingKeys.wetrakrCommentsEnabled
    }.collectAsStateWithLifecycle()
    var episodeMenuExpanded by remember { mutableStateOf(false) }

    BoxWithConstraints {
        val isTablet = maxWidth >= 720.dp
        val titleSize = if (isTablet) 22.sp else 20.sp

        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(Res.string.detail_comments_title),
                    style = MaterialTheme.typography.titleLarge.copy(
                        fontSize = titleSize,
                        fontWeight = FontWeight.SemiBold,
                    ),
                    color = MaterialTheme.colorScheme.onBackground,
                )

                if (availableEpisodes.isNotEmpty()) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        CommentModePill(
                            text = "Show",
                            selected = commentsMode == CommentsMode.TITLE,
                            onClick = { onCommentsModeSelected(CommentsMode.TITLE) },
                        )
                        Box {
                            val epLabel = if (commentsMode == CommentsMode.EPISODE && selectedEpisode != null) {
                                "S${selectedEpisode.season ?: 0}E${selectedEpisode.episode ?: 0}"
                            } else {
                                "Episode"
                            }
                            CommentModePill(
                                text = epLabel,
                                selected = commentsMode == CommentsMode.EPISODE,
                                showDropdownArrow = true,
                                onClick = {
                                    if (commentsMode == CommentsMode.EPISODE) {
                                        episodeMenuExpanded = true
                                    } else {
                                        onCommentsModeSelected(CommentsMode.EPISODE)
                                    }
                                },
                            )
                            DropdownMenu(
                                expanded = episodeMenuExpanded,
                                onDismissRequest = { episodeMenuExpanded = false },
                            ) {
                                availableEpisodes.forEach { ep ->
                                    val code = "S${ep.season ?: 0}E${ep.episode ?: 0}"
                                    val titlePart = ep.title.takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty()
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                text = "$code$titlePart",
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        },
                                        onClick = {
                                            episodeMenuExpanded = false
                                            onEpisodeSelected(ep)
                                            onCommentsModeSelected(CommentsMode.EPISODE)
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
            }

            val subtitle = when {
                commentsMode == CommentsMode.EPISODE && selectedEpisode != null -> {
                    val label = if (wetrakrCommentsEnabled) "Trakt & WeTrakr" else "Trakt"
                    "$label reviews for S${selectedEpisode.season ?: 0}E${selectedEpisode.episode ?: 0}"
                }
                else -> {
                    val sources = buildList {
                        add("Trakt")
                        if (tmdbReviewsEnabled) add("TMDB")
                        if (wetrakrCommentsEnabled) add("WeTrakr")
                    }
                    when (sources.size) {
                        1 -> "Reviews from Trakt"
                        2 -> "Reviews from ${sources[0]} and ${sources[1]}"
                        else -> "Reviews from ${sources.dropLast(1).joinToString(", ")}, and ${sources.last()}"
                    }
                }
            }
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun CommentModePill(
    text: String,
    selected: Boolean,
    showDropdownArrow: Boolean = false,
    onClick: () -> Unit,
) {
    Surface(
        modifier = Modifier.clickable(onClick = onClick),
        shape = RoundedCornerShape(999.dp),
        color = if (selected) {
            MaterialTheme.colorScheme.primary
        } else {
            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f)
        },
        contentColor = if (selected) {
            MaterialTheme.colorScheme.onPrimary
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        },
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = text,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1,
            )
            if (showDropdownArrow) {
                Icon(
                    imageVector = Icons.Rounded.KeyboardArrowDown,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    }
}

@Composable
private fun CommentCard(
    review: TraktCommentReview,
    translationLang: String = "",
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colorScheme = MaterialTheme.colorScheme
    val isAmoled = colorScheme.background == Color.Black && colorScheme.surface == Color(0xFF050505)
    var translatedText by remember(review.id, translationLang) { mutableStateOf<String?>(null) }
    LaunchedEffect(review.id, translationLang, review.hasSpoilerContent) {
        translatedText = if (translationLang.isNotBlank() && !review.hasSpoilerContent) {
            CommentTranslator.translateIfNeeded(review.id, review.comment, translationLang)
        } else {
            null
        }
    }
    val bodyText = if (review.hasSpoilerContent) {
        stringResource(Res.string.detail_comments_spoiler_card)
    } else {
        translatedText ?: review.comment
    }

    BoxWithConstraints {
        val isTablet = maxWidth >= 720.dp
        val cardWidth = if (isTablet) 340.dp else 280.dp
        val cardHeight = if (isTablet) 210.dp else 190.dp

        Surface(
            modifier = modifier
                .width(cardWidth)
                .height(cardHeight)
                .clickable(onClick = onClick),
            shape = RoundedCornerShape(16.dp),
            color = if (isAmoled) Color(0xFF121212) else colorScheme.surfaceVariant.copy(alpha = 0.5f),
            tonalElevation = 1.dp,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(cardHeight)
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = review.authorDisplayName,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    fontWeight = FontWeight.SemiBold,
                )

                if (review.review && review.source != CommentSource.TMDB) {
                    CommentChip(text = stringResource(Res.string.detail_comments_badge_review))
                }

                Text(
                    text = bodyText,
                    style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 20.sp),
                    color = if (review.hasSpoilerContent) {
                        MaterialTheme.nuvio.colors.warning
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    maxLines = 5,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = true),
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        review.rating?.let { rating ->
                            Text(
                                text = "★ ${stringResource(Res.string.detail_comments_badge_rating, rating)}",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = Color(0xFFF5C518),
                                maxLines = 1,
                            )
                        }
                        if (review.source == CommentSource.TRAKT || review.source == CommentSource.WETRAKR) {
                            Text(
                                text = stringResource(Res.string.detail_comments_likes, review.likes),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    CommentSourceBadge(source = review.source, sourceOrigin = review.sourceOrigin)
                }
            }
        }
    }
}

@Composable
internal fun CommentSourceBadge(
    source: CommentSource,
    sourceOrigin: String? = null,
) {
    val drawable = when (source) {
        CommentSource.TMDB -> Res.drawable.rating_tmdb_small
        CommentSource.WETRAKR -> Res.drawable.wetrakr_logo
        CommentSource.TRAKT -> Res.drawable.rating_trakt
    }
    val label = when (source) {
        CommentSource.TMDB -> "TMDB"
        CommentSource.WETRAKR -> {
            val originName = weTrakrSourceDisplayName(sourceOrigin)
            if (originName == "WeTrakr") "WeTrakr" else "$originName · WeTrakr"
        }
        CommentSource.TRAKT -> "Trakt"
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Image(
            painter = painterResource(drawable),
            contentDescription = label,
            modifier = if (source == CommentSource.WETRAKR) {
                Modifier.width(22.dp).height(14.dp)
            } else {
                Modifier.size(15.dp)
            },
            contentScale = ContentScale.Fit,
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
            maxLines = 1,
        )
    }
}

@Composable
private fun CommentChip(text: String) {
    Box(
        modifier = Modifier
            .background(
                color = MaterialTheme.colorScheme.surfaceVariant,
                shape = RoundedCornerShape(999.dp),
            )
            .padding(horizontal = 10.dp, vertical = 4.dp),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
        )
    }
}

@Composable
private fun LoadingCommentCard() {
    BoxWithConstraints {
        val isTablet = maxWidth >= 720.dp
        val cardWidth = if (isTablet) 340.dp else 280.dp
        val cardHeight = if (isTablet) 210.dp else 190.dp

        Surface(
            modifier = Modifier.width(cardWidth).height(cardHeight),
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                SkeletonBlock(width = 96.dp, height = 14.dp)
                Spacer(modifier = Modifier.height(6.dp))
                SkeletonBlock(modifier = Modifier.fillMaxWidth(), height = 12.dp)
                SkeletonBlock(modifier = Modifier.fillMaxWidth(0.94f), height = 12.dp)
                SkeletonBlock(modifier = Modifier.fillMaxWidth(0.68f), height = 12.dp)
                Spacer(modifier = Modifier.weight(1f))
                SkeletonBlock(width = 64.dp, height = 10.dp)
            }
        }
    }
}
