package com.nuvio.app.features.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.action_cancel
import nuvio.composeapp.generated.resources.action_save
import nuvio.composeapp.generated.resources.settings_playback_seek_previews_enable
import nuvio.composeapp.generated.resources.settings_playback_seek_previews_help
import nuvio.composeapp.generated.resources.settings_playback_seek_previews_seekr_key
import nuvio.composeapp.generated.resources.settings_playback_seek_previews_title
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun SeekPreviewSettingsDialog(
    onDismiss: () -> Unit,
) {
    val currentEnabled by SeekPreviewRepository.enabled.collectAsStateWithLifecycle()
    val currentKey by SeekPreviewRepository.seekrApiKey.collectAsStateWithLifecycle()

    var enabledDraft by remember(currentEnabled) { mutableStateOf(currentEnabled) }
    var seekrKeyDraft by remember(currentKey) { mutableStateOf(currentKey) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(text = stringResource(Res.string.settings_playback_seek_previews_title))
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(Res.string.settings_playback_seek_previews_enable),
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f),
                    )
                    Switch(
                        checked = enabledDraft,
                        onCheckedChange = { enabledDraft = it },
                    )
                }

                SettingsSecretTextField(
                    value = seekrKeyDraft,
                    onValueChange = { seekrKeyDraft = it },
                    label = stringResource(Res.string.settings_playback_seek_previews_seekr_key),
                    modifier = Modifier.fillMaxWidth(),
                    enabled = enabledDraft,
                )

                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = stringResource(Res.string.settings_playback_seek_previews_help),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    SeekPreviewRepository.save(enabled = enabledDraft, seekrKey = seekrKeyDraft)
                    onDismiss()
                },
            ) {
                Text(text = stringResource(Res.string.action_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(text = stringResource(Res.string.action_cancel))
            }
        },
    )
}
