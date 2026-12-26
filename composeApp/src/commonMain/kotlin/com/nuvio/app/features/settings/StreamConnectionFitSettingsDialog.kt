package com.nuvio.app.features.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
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
import com.nuvio.app.features.streams.HeavyStreamMode
import com.nuvio.app.features.streams.StreamConnectionFitPlatform
import com.nuvio.app.features.streams.StreamConnectionFitRepository
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.action_cancel
import nuvio.composeapp.generated.resources.action_save
import org.jetbrains.compose.resources.stringResource
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun StreamConnectionFitSettingsDialog(
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val currentState by StreamConnectionFitRepository.state.collectAsStateWithLifecycle()

    var modeDraft by remember(currentState.mode) { mutableStateOf(currentState.mode) }
    var mbpsText by remember(currentState.connectionMbps) {
        mutableStateOf(currentState.connectionMbps.roundToInt().toString())
    }
    val mutedStatusColor = MaterialTheme.colorScheme.onSurfaceVariant
    var testing by remember { mutableStateOf(false) }
    var statusText by remember { mutableStateOf<String?>(null) }
    var statusColor by remember { mutableStateOf(Color(0xFF4ADE80)) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Connection & heavy streams") },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = "Streams whose average bitrate exceeds your connection (with 1.5x headroom) are treated as too heavy.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                HeavyStreamMode.entries.forEach { option ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(
                            selected = modeDraft == option,
                            onClick = { modeDraft = option },
                        )
                        Text(
                            text = option.label,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }

                OutlinedTextField(
                    value = mbpsText,
                    onValueChange = { raw ->
                        mbpsText = raw.filter { it.isDigit() || it == '.' }.take(6)
                        statusText = null
                    },
                    label = { Text("Connection speed (Mbps)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    listOf(10, 25, 50, 100, 250).forEach { preset ->
                        FilterChip(
                            selected = mbpsText.toDoubleOrNull()?.roundToInt() == preset,
                            onClick = { mbpsText = preset.toString() },
                            label = { Text("$preset Mbps") },
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedButton(
                        enabled = !testing,
                        onClick = {
                            testing = true
                            statusColor = mutedStatusColor
                            statusText = "Testing speed..."
                            scope.launch {
                                val result = StreamConnectionFitPlatform.measureSpeedMbps()
                                testing = false
                                if (result != null) {
                                    mbpsText = result.roundToInt().coerceAtLeast(1).toString()
                                    statusColor = Color(0xFF4ADE80)
                                    statusText = "Measured ${result.roundToInt()} Mbps"
                                } else {
                                    statusColor = Color(0xFFFBBF24)
                                    statusText = "Speed test failed"
                                }
                            }
                        },
                    ) {
                        Text(if (testing) "Testing..." else "Run speed test")
                    }

                    statusText?.let { msg ->
                        Text(
                            text = msg,
                            style = MaterialTheme.typography.bodySmall,
                            color = statusColor,
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !testing,
                onClick = {
                    val speed = mbpsText.toDoubleOrNull()?.coerceIn(1.0, 2000.0) ?: 25.0
                    StreamConnectionFitRepository.setMode(modeDraft)
                    StreamConnectionFitRepository.setConnectionMbps(speed)
                    statusColor = Color(0xFF4ADE80)
                    statusText = "Saved (${modeDraft.label}, ${speed.roundToInt()} Mbps)"
                    scope.launch {
                        delay(750)
                        onDismiss()
                    }
                },
            ) {
                Text(stringResource(Res.string.action_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(Res.string.action_cancel))
            }
        },
    )
}
