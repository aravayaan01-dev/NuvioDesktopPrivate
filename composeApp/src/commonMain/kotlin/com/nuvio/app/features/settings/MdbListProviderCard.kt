package com.nuvio.app.features.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.format.formatLocalDateTime
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.features.mdblist.MdbListAuthError
import com.nuvio.app.features.mdblist.MdbListSettingsRepository
import com.nuvio.app.features.mdblist.MdbListSyncError
import com.nuvio.app.features.mdblist.MdbListTracker
import com.nuvio.app.features.mdblist.messageResource
import com.nuvio.app.features.tracking.TrackingProviderId
import com.nuvio.app.features.tracking.TrackingRefreshIntent
import com.nuvio.app.features.watchprogress.WatchProgressSourceCoordinator
import kotlinx.coroutines.launch
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun MdbListProviderCard(modifier: Modifier = Modifier) {
    val auth by remember { MdbListTracker.ensureLoaded(); MdbListTracker.auth.state }.collectAsStateWithLifecycle()
    val accountStatus by MdbListTracker.account.status.collectAsStateWithLifecycle()
    val sync by MdbListTracker.sync.state.collectAsStateWithLifecycle()
    val mdbSettings by MdbListSettingsRepository.uiState.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val status = accountStatus.takeIf { it.scope == auth.scope }
    val syncStatus = sync.takeIf { it.scope == auth.scope }
    var apiKeyInput by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(mdbSettings.apiKey) {
        if (apiKeyInput.isBlank() && mdbSettings.apiKey.isNotBlank()) {
            apiKeyInput = mdbSettings.apiKey
        }
    }
    LaunchedEffect(auth.scope) {
        if (auth.session != null) MdbListTracker.account.resumePolling(auth.scope)
    }
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        TrackingProviderCard(
            brand = TrackingBrand.MDBLIST,
            mode = when {
                auth.isAuthenticated -> TrackingConnectionCardMode.CONNECTED
                auth.session != null -> TrackingConnectionCardMode.AWAITING_APPROVAL
                else -> TrackingConnectionCardMode.DISCONNECTED
            },
            credentialsConfigured = MdbListTracker.auth.hasRequiredCredentials(),
            isLoading = status?.isBusy == true,
            connectedLabel = stringResource(Res.string.settings_mdblist_connected_as, auth.user?.username ?: stringResource(Res.string.settings_mdblist_account_fallback)),
            connectedDescription = stringResource(Res.string.settings_mdblist_connected_description),
            signInDescription = stringResource(Res.string.settings_mdblist_sign_in_description),
            finishSignInLabel = stringResource(Res.string.settings_mdblist_finish_sign_in),
            approvalDescription = stringResource(Res.string.settings_mdblist_approval_description),
            authorizationCode = auth.session?.userCode,
            connectLabel = stringResource(Res.string.settings_mdblist_connect),
            openLoginLabel = stringResource(Res.string.settings_mdblist_open_login),
            disconnectLabel = stringResource(Res.string.settings_mdblist_disconnect),
            missingCredentialsMessage = "Use your free personal MDBList API key below (from mdblist.com/preferences/#api).",
            syncLabel = stringResource(Res.string.settings_mdblist_sync_now),
            isSyncing = syncStatus?.isLoading == true,
            statusMessage = when {
                syncStatus?.isLoading == true -> stringResource(Res.string.settings_mdblist_syncing)
                auth.isAuthenticated && syncStatus?.snapshot?.checkedAtEpochMs != null -> stringResource(
                    Res.string.settings_mdblist_last_synced, formatLocalDateTime(syncStatus.snapshot.checkedAtEpochMs))
                else -> null
            },
            errorMessage = if (status?.revokeFailed == true) stringResource(Res.string.settings_mdblist_revoke_failed)
                else mdbListAccountError(auth.error ?: status?.authError, status?.error ?: syncStatus?.error),
            websiteLabel = stringResource(Res.string.settings_mdblist_visit),
            websiteUrl = "https://mdblist.com/preferences/#api",
            onConnectRequested = { MdbListTracker.account.connect(auth.scope) },
            onResumeAuthorization = { MdbListTracker.account.resumePolling(auth.scope) },
            onCancelAuthorization = { MdbListTracker.account.cancel(auth.scope) },
            onDisconnect = { scope.launch { MdbListTracker.account.disconnect(auth.scope) } },
            onSyncRequested = {
                scope.launch {
                    WatchProgressSourceCoordinator.refreshProviderAndActiveSource(
                        profileId = auth.scope.profileId,
                        providerId = TrackingProviderId.MDBLIST,
                        refreshProvider = {
                            MdbListTracker.store.checkScope(auth.scope)
                            MdbListTracker.sync.refresh(TrackingRefreshIntent.USER_INITIATED)
                            MdbListTracker.sync.state.value.let { it.scope == auth.scope && it.hasLoaded && it.error == null }
                        },
                    )
                }
            },
        )
        if (!auth.isAuthenticated) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedTextField(
                    value = apiKeyInput,
                    onValueChange = { apiKeyInput = it },
                    label = { Text("MDBList API Key") },
                    placeholder = { Text("Paste key from mdblist.com/preferences/#api") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    enabled = status?.isBusy != true,
                    modifier = Modifier.weight(1f),
                )
                Button(
                    onClick = {
                        val trimmed = apiKeyInput.trim()
                        if (trimmed.isNotEmpty()) {
                            scope.launch {
                                val ok = MdbListTracker.account.connectWithApiKey(trimmed, auth.scope)
                                if (ok) {
                                    MdbListSettingsRepository.setApiKey(trimmed)
                                }
                            }
                        }
                    },
                    enabled = status?.isBusy != true && apiKeyInput.trim().isNotEmpty(),
                ) {
                    Text(if (status?.isBusy == true) "Connecting..." else "Connect API Key")
                }
            }
            Text(
                text = "Connects tracking, library, lists, watch progress, and ratings without needing OAuth.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.nuvio.colors.textSecondary,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
        }
    }
}

@Composable
private fun mdbListAccountError(auth: MdbListAuthError?, sync: MdbListSyncError?): String? =
    (auth?.messageResource() ?: sync?.messageResource())?.let { stringResource(it) }
