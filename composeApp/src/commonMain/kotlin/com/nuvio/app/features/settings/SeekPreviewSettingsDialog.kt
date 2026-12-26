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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.action_cancel
import nuvio.composeapp.generated.resources.action_save
import nuvio.composeapp.generated.resources.settings_playback_seek_previews_enable
import nuvio.composeapp.generated.resources.settings_playback_seek_previews_generate_desc
import nuvio.composeapp.generated.resources.settings_playback_seek_previews_generate_title
import nuvio.composeapp.generated.resources.settings_playback_seek_previews_help
import nuvio.composeapp.generated.resources.settings_playback_seek_previews_seekr_key
import nuvio.composeapp.generated.resources.settings_playback_seek_previews_title
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun SeekPreviewSettingsDialog(
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val currentEnabled by SeekPreviewRepository.enabled.collectAsStateWithLifecycle()
    val currentGenerateLocally by SeekPreviewRepository.generateLocally.collectAsStateWithLifecycle()
    val currentKey by SeekPreviewRepository.seekrApiKey.collectAsStateWithLifecycle()

    var enabledDraft by remember(currentEnabled) { mutableStateOf(currentEnabled) }
    var generateDraft by remember(currentGenerateLocally) { mutableStateOf(currentGenerateLocally) }
    var seekrKeyDraft by remember(currentKey) { mutableStateOf(currentKey) }

    val mutedStatusColor = MaterialTheme.colorScheme.onSurfaceVariant
    var statusText by remember { mutableStateOf<String?>(null) }
    var statusColor by remember { mutableStateOf(Color(0xFF4ADE80)) }
    var isVerifying by remember { mutableStateOf(false) }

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

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(Res.string.settings_playback_seek_previews_generate_title),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Text(
                            text = stringResource(Res.string.settings_playback_seek_previews_generate_desc),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = generateDraft,
                        enabled = enabledDraft,
                        onCheckedChange = { generateDraft = it },
                    )
                }

                SettingsSecretTextField(
                    value = seekrKeyDraft,
                    onValueChange = {
                        seekrKeyDraft = it
                        statusText = null
                    },
                    label = stringResource(Res.string.settings_playback_seek_previews_seekr_key),
                    modifier = Modifier.fillMaxWidth(),
                    enabled = enabledDraft && !isVerifying,
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(
                        enabled = enabledDraft && !isVerifying && seekrKeyDraft.isNotBlank(),
                        onClick = {
                            val keyToCheck = seekrKeyDraft.trim()
                            isVerifying = true
                            statusColor = mutedStatusColor
                            statusText = "Checking Seekr API key..."
                            scope.launch {
                                val result = SeekPreviewSettingsPlatform.validateSeekrApiKey(keyToCheck)
                                isVerifying = false
                                when (result) {
                                    SeekrKeyCheckResult.VALID -> {
                                        statusColor = Color(0xFF4ADE80)
                                        statusText = "Valid Seekr API key"
                                    }
                                    SeekrKeyCheckResult.INVALID -> {
                                        statusColor = Color(0xFFF87171)
                                        statusText = "Invalid Seekr API key"
                                    }
                                    SeekrKeyCheckResult.NETWORK_ERROR -> {
                                        statusColor = Color(0xFFFBBF24)
                                        statusText = "Could not reach Seekr to verify"
                                    }
                                }
                            }
                        },
                    ) {
                        Text(text = if (isVerifying) "Checking..." else "Verify key")
                    }

                    statusText?.let { msg ->
                        Text(
                            text = msg,
                            style = MaterialTheme.typography.bodySmall,
                            color = statusColor,
                        )
                    }
                }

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
                enabled = !isVerifying,
                onClick = {
                    val trimmed = seekrKeyDraft.trim()
                    SeekPreviewRepository.save(
                        enabled = enabledDraft,
                        generateLocally = generateDraft,
                        seekrKey = trimmed,
                    )
                    statusColor = Color(0xFF4ADE80)
                    statusText = when {
                        !enabledDraft -> "Saved (Seek Previews off)"
                        trimmed.isNotEmpty() && generateDraft -> "Saved (Seekr + local generation)"
                        trimmed.isNotEmpty() -> "Saved (Seekr key saved)"
                        generateDraft -> "Saved (local generation on)"
                        else -> "Saved"
                    }
                    scope.launch {
                        delay(850)
                        onDismiss()
                    }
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
