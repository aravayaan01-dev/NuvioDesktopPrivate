package com.nuvio.app.features.settings

import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.features.p2p.P2pSettingsRepository
import com.nuvio.app.features.player.PlayerSettingsRepository
import com.nuvio.app.features.streams.StreamConnectionFitPlatform
import com.nuvio.app.features.streams.StreamConnectionFitRepository
import com.nuvio.app.isIos
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.settings_playback_connection_fit_description
import nuvio.composeapp.generated.resources.settings_playback_connection_fit_title
import nuvio.composeapp.generated.resources.settings_playback_seek_previews_description
import nuvio.composeapp.generated.resources.settings_playback_seek_previews_title
import org.jetbrains.compose.resources.stringResource

internal fun LazyListScope.playbackSettingsContent(
    isTablet: Boolean,
    page: SettingsPage,
    onPageChange: (SettingsPage) -> Unit,
) {
    item {
        val settings by remember {
            PlayerSettingsRepository.ensureLoaded()
            PlayerSettingsRepository.uiState
        }.collectAsStateWithLifecycle()
        when (page) {
            SettingsPage.Playback -> {
                val sections = visiblePlaybackSections(isIos, settings.androidPlaybackEngine, P2pSettingsRepository.isVisible)
                var showSeekPreviewDialog by remember { mutableStateOf(false) }
                var showConnectionFitDialog by remember { mutableStateOf(false) }
                if (SeekPreviewSettingsPlatform.isSupported) {
                    remember {
                        SeekPreviewRepository.ensureLoaded()
                        true
                    }
                }
                if (StreamConnectionFitPlatform.isSupported) {
                    remember {
                        StreamConnectionFitRepository.ensureLoaded()
                        true
                    }
                }
                SettingsGroup(isTablet = isTablet) {
                    sections.forEachIndexed { index, section ->
                        if (index > 0) SettingsGroupDivider(isTablet = isTablet)
                        SettingsNavigationRow(
                            title = stringResource(section.page.titleRes),
                            description = stringResource(section.descriptionRes),
                            isTablet = isTablet,
                            onClick = { onPageChange(section.page) },
                        )
                        if (SeekPreviewSettingsPlatform.isSupported && section == PlaybackSection.Subtitles) {
                            SettingsGroupDivider(isTablet = isTablet)
                            SettingsNavigationRow(
                                title = stringResource(Res.string.settings_playback_seek_previews_title),
                                description = stringResource(Res.string.settings_playback_seek_previews_description),
                                isTablet = isTablet,
                                onClick = { showSeekPreviewDialog = true },
                            )
                        }
                        if (StreamConnectionFitPlatform.isSupported && section == PlaybackSection.StreamSelection) {
                            SettingsGroupDivider(isTablet = isTablet)
                            SettingsNavigationRow(
                                title = stringResource(Res.string.settings_playback_connection_fit_title),
                                description = stringResource(Res.string.settings_playback_connection_fit_description),
                                isTablet = isTablet,
                                onClick = { showConnectionFitDialog = true },
                            )
                        }
                    }
                }
                if (showSeekPreviewDialog) {
                    SeekPreviewSettingsDialog(
                        onDismiss = { showSeekPreviewDialog = false },
                    )
                }
                if (showConnectionFitDialog) {
                    StreamConnectionFitSettingsDialog(
                        onDismiss = { showConnectionFitDialog = false },
                    )
                }
            }
            SettingsPage.PlaybackPlayer -> PlaybackPlayerSettings(isTablet, settings)
            SettingsPage.PlaybackStreamSelection -> PlaybackStreamSettings(isTablet, settings)
            SettingsPage.PlaybackUpNext -> PlaybackUpNextSettings(isTablet, settings)
            SettingsPage.PlaybackSkipSegments -> PlaybackSkipSettings(isTablet, settings)
            SettingsPage.PlaybackInterface -> PlaybackInterfaceSettings(isTablet, settings)
            SettingsPage.PlaybackAudio -> PlaybackAudioSettings(isTablet, settings)
            SettingsPage.PlaybackSubtitles -> PlaybackSubtitleSettings(isTablet, settings)
            SettingsPage.PlaybackVideo -> PlaybackVideoSettings(isTablet, settings)
            SettingsPage.PlaybackBuffer -> if (!isIos) PlaybackBufferSettings(isTablet, settings)
            SettingsPage.PlaybackP2p -> if (P2pSettingsRepository.isVisible) PlaybackP2pSettings(isTablet)
            else -> Unit
        }
    }
}
