package com.cruxcoach.android.ui.settings

import com.cruxcoach.android.data.kilter.KilterUploadStatus
import com.cruxcoach.android.data.kilter.localized
import androidx.compose.ui.platform.LocalContext

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.cruxcoach.android.R
import com.cruxcoach.android.data.kilter.KilterImportPreview
import com.cruxcoach.android.ui.common.AlertDialog
import com.cruxcoach.android.ui.theme.OrangeAccent
import com.cruxcoach.android.ui.theme.SuccessGreen

data class KilterAccountState(
    val uploadStatus: KilterUploadStatus? = null,
    /** Loaded when the user opens the list of entries Kilter did not take. */
    val notUploaded: List<com.cruxcoach.android.data.kilter.KilterNotUploadedEntry>? = null,
    /** Loading [notUploaded] failed. */
    val notUploadedFailed: Boolean = false,
    val isConnected: Boolean = false,
    val username: String = "",
    val lastSync: String? = null,
    val pushEnabled: Boolean = false,
    val sessionExpired: Boolean = false,
    val showLoginSheet: Boolean = false,
    val loginEmail: String = "",
    val loginPassword: String = "",
    val loginError: String? = null,
    val isLoggingIn: Boolean = false,
    val showImportPreview: Boolean = false,
    val importPreview: KilterImportPreview? = null,
    val isImporting: Boolean = false,
    val isSyncing: Boolean = false,
    val showDisconnectConfirm: Boolean = false,
    val resultMessage: String? = null,
    /** Whether [resultMessage] reports a failure — drives the card's error
     *  styling (replaces the old "contains 'failed'" string heuristic). */
    val resultIsError: Boolean = false,
    /** Master toggle: should newly created CruxCoach climbs be pushed to
     *  the official Kilter DB via the user's own account? Default false
     *  (opt-in). Greyed out when the user isn't connected; tapping then
     *  nudges them through the Kilter login flow. */
    val climbPublishEnabled: Boolean = false,
    /** Climbs awaiting Kilter sync (`origin='cruxcoach'`,
     *  `sync_status='published_nostr'`, `kilter_status` NULL or 'failed').
     *  Drives the queue-health row in the connected card. */
    val publishPendingCount: Long = 0,
    /** Subset of [publishPendingCount] whose latest status is 'failed'
     *  (vs. NULL, never-attempted). UI renders this as the "X mit Fehler"
     *  hint inside the queue-health row. */
    val publishFailedCount: Long = 0,
    /** Wall-clock millis of the most recent attempt across all climbs;
     *  pulled from `kilter_publish_attempts.attempted_at`. Null when no
     *  attempt has ever been recorded. */
    val publishLastAttemptAtMs: Long? = null,
    /** True while a manual `KilterPublishRetryWorker.runOnce` is queued
     *  but the next state refresh hasn't observed the resulting writes.
     *  Suppresses double-tap re-fires on the "Retry now" button. */
    val publishRetryRunning: Boolean = false,
)

@Composable
internal fun KilterAccountSection(
    state: KilterAccountState,
    onShowLogin: () -> Unit,
    onDismissLogin: () -> Unit,
    onEmailChanged: (String) -> Unit,
    onPasswordChanged: (String) -> Unit,
    onLogin: () -> Unit,
    onImportOneTime: () -> Unit,
    onImportPersistent: () -> Unit,
    onDismissPreview: () -> Unit,
    onSyncNow: () -> Unit,
    onPushEnabledChanged: (Boolean) -> Unit,
    onClimbPublishEnabledChanged: (Boolean) -> Unit,
    onDisconnect: () -> Unit,
    onShowDisconnectConfirm: () -> Unit,
    onDismissDisconnectConfirm: () -> Unit,
    onDismissResult: () -> Unit,
    onRetryPublishQueueNow: () -> Unit,
    onRetryUpload: () -> Unit = {},
    onReportUpload: (description: String) -> Unit = {},
    onUploadImported: () -> Unit = {},
    onLoadNotUploaded: () -> Unit = {},
) {
    if (state.isConnected) {
        KilterConnectedCard(
            username = state.username,
            lastSync = state.lastSync,
            pushEnabled = state.pushEnabled,
            climbPublishEnabled = state.climbPublishEnabled,
            sessionExpired = state.sessionExpired,
            isSyncing = state.isSyncing,
            publishPendingCount = state.publishPendingCount,
            publishFailedCount = state.publishFailedCount,
            publishLastAttemptAtMs = state.publishLastAttemptAtMs,
            publishRetryRunning = state.publishRetryRunning,
            onSyncNow = onSyncNow,
            onPushEnabledChanged = onPushEnabledChanged,
            onClimbPublishEnabledChanged = onClimbPublishEnabledChanged,
            onReLogin = onShowLogin,
            onDisconnect = onShowDisconnectConfirm,
            onRetryPublishQueueNow = onRetryPublishQueueNow,
        )
    } else {
        SettingsInfoHeading(
            title = stringResource(R.string.kilter_section_title),
            description = stringResource(R.string.kilter_connect_desc),
        )
        OutlinedButton(
            onClick = onShowLogin,
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(12.dp),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = OrangeAccent)
        ) { Text(stringResource(R.string.kilter_connect_button)) }

        // Greyed-out climb-publish toggle: discoverable but inert until
        // the user connects. Tapping the row jumps to the login flow.
        DisconnectedClimbPublishHint(onConnect = onShowLogin)
    }

    if (state.isConnected) {
        KilterLogbookSyncStatus(state, onShowLogin, onRetryUpload, onReportUpload, onUploadImported, onLoadNotUploaded)
    }

    // Result message (success/error)
    state.resultMessage?.let { msg ->
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(12.dp),
            colors = CardDefaults.cardColors(
                containerColor = if (state.resultIsError)
                    MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.3f)
                else SuccessGreen.copy(alpha = 0.1f)
            )
        ) {
            Column(modifier = Modifier.padding(12.dp)) {
                // Selectable so error details can be copied into a bug report.
                SelectionContainer {
                    Text(msg, style = MaterialTheme.typography.bodyMedium)
                }
                TextButton(onClick = onDismissResult) {
                    Text(stringResource(R.string.action_ok))
                }
            }
        }
    }

    // Login bottom sheet
    if (state.showLoginSheet) {
        KilterLoginSheet(
            email = state.loginEmail,
            password = state.loginPassword,
            error = state.loginError,
            isLoading = state.isLoggingIn,
            onEmailChanged = onEmailChanged,
            onPasswordChanged = onPasswordChanged,
            onLogin = onLogin,
            onDismiss = onDismissLogin
        )
    }

    // Import preview dialog
    if (state.showImportPreview && state.importPreview != null) {
        KilterImportPreviewDialog(
            preview = state.importPreview,
            isImporting = state.isImporting,
            onImportOneTime = onImportOneTime,
            onImportPersistent = onImportPersistent,
            onDismiss = onDismissPreview
        )
    }

    // Disconnect confirmation
    if (state.showDisconnectConfirm) {
        AlertDialog(
            onDismissRequest = onDismissDisconnectConfirm,
            title = { Text(stringResource(R.string.kilter_disconnect)) },
            text = { Text(stringResource(R.string.kilter_disconnect_confirm)) },
            confirmButton = {
                TextButton(onClick = onDisconnect) {
                    Text(stringResource(R.string.kilter_disconnect),
                        color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = onDismissDisconnectConfirm) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }
}

/** Compact upload status; detailed counts, timestamps and HTTP codes stay in diagnostics. */
@Composable
internal fun KilterLogbookSyncStatus(
    state: KilterAccountState,
    onLogin: () -> Unit,
    onRetry: () -> Unit,
    onReport: (description: String) -> Unit,
    onUploadImported: () -> Unit = {},
    onLoadNotUploaded: () -> Unit = {},
) {
    val upload = state.uploadStatus
    var confirmImported by rememberSaveable { mutableStateOf(false) }
    // Not saveable: restored after the process died, the list would never load.
    var showNotUploaded by remember { mutableStateOf(false) }
    val needsLogin = state.sessionExpired || upload?.reason ==
        com.cruxcoach.android.data.kilter.KilterUploadReason.AUTHENTICATION
    val active = state.pushEnabled && !state.isSyncing
    val problem = active && (needsLogin || upload?.failed == true)
    val message = when {
        state.isSyncing -> stringResource(R.string.kilter_upload_syncing)
        !state.pushEnabled -> stringResource(R.string.kilter_upload_disabled)
        needsLogin -> stringResource(R.string.kilter_upload_auth)
        upload == null -> stringResource(R.string.kilter_upload_unchecked)
        else -> upload.localized(LocalContext.current)
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)) {
        Text(message, style = MaterialTheme.typography.bodyMedium,
            color = if (problem) MaterialTheme.colorScheme.error
                else MaterialTheme.colorScheme.onSurface)
        if (active && (needsLogin || upload == null || upload.failed || upload.pending > 0)) {
            Row {
                TextButton(onClick = if (needsLogin) onLogin else onRetry) {
                    Text(stringResource(if (needsLogin) R.string.kilter_login_button
                        else R.string.kilter_sync_now))
                }
                if (problem) {
                    TextButton(onClick = { onReport("") }) { Text(stringResource(R.string.devcontact_report_bug)) }
                }
            }
        }
        if (!state.isSyncing && (upload?.notUploaded ?: 0) > 0) {
            TextButton(onClick = {
                onLoadNotUploaded()
                showNotUploaded = true
            }) { Text(stringResource(R.string.kilter_upload_show_entries)) }
        }
        if (active && !needsLogin && (upload?.heldImported ?: 0) > 0) {
            TextButton(onClick = { confirmImported = true }) {
                Text(stringResource(R.string.kilter_upload_imported_action))
            }
        }
    }
    if (showNotUploaded) {
        KilterNotUploadedDialog(
            entries = state.notUploaded,
            failed = state.notUploadedFailed,
            onDismiss = { showNotUploaded = false },
            onReport = { report ->
                showNotUploaded = false
                onReport(report)
            },
        )
    }
    if (confirmImported) {
        AlertDialog(
            onDismissRequest = { confirmImported = false },
            title = { Text(stringResource(R.string.kilter_upload_imported_title)) },
            text = { Text(stringResource(R.string.kilter_upload_imported_message)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmImported = false
                    onUploadImported()
                }) { Text(stringResource(R.string.kilter_upload_imported_confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmImported = false }) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun KilterLoginSheet(
    email: String,
    password: String,
    error: String?,
    isLoading: Boolean,
    onEmailChanged: (String) -> Unit,
    onPasswordChanged: (String) -> Unit,
    onLogin: () -> Unit,
    onDismiss: () -> Unit
) {
    // A stray scrim tap / back press must not dismiss the sheet while the
    // login runs — a late error would land in state nothing renders.
    ModalBottomSheet(
        onDismissRequest = { if (!isLoading) onDismiss() },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(
            modifier = Modifier
                .padding(horizontal = 24.dp)
                .padding(bottom = 32.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    stringResource(R.string.kilter_login_title),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f),
                )
                // ⓘ explains the Kilter data exchange (import / local / publish).
                com.cruxcoach.android.ui.common.KilterDataInfoButton()
            }

            OutlinedTextField(
                value = email,
                onValueChange = onEmailChanged,
                label = { Text(stringResource(R.string.kilter_email_label)) },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Email,
                    imeAction = ImeAction.Next
                ),
                enabled = !isLoading
            )

            OutlinedTextField(
                value = password,
                onValueChange = onPasswordChanged,
                label = { Text(stringResource(R.string.kilter_password_label)) },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Password,
                    imeAction = ImeAction.Done
                ),
                // IME "Done" submits — without this the key only closed the
                // keyboard, which read as a silently failed login attempt.
                keyboardActions = KeyboardActions(onDone = {
                    if (!isLoading && email.isNotBlank() && password.isNotBlank()) onLogin()
                }),
                enabled = !isLoading
            )

            error?.let {
                Text(it, color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall)
            }

            Button(
                onClick = onLogin,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                enabled = !isLoading && email.isNotBlank() && password.isNotBlank(),
                colors = ButtonDefaults.buttonColors(containerColor = OrangeAccent)
            ) {
                if (isLoading) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary
                    )
                    Spacer(Modifier.width(8.dp))
                }
                Text(stringResource(R.string.kilter_login_button))
            }


        }
    }
}

@Composable
private fun KilterImportPreviewDialog(
    preview: KilterImportPreview,
    isImporting: Boolean,
    onImportOneTime: () -> Unit,
    onImportPersistent: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = { if (!isImporting) onDismiss() },
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.kilter_preview_title), Modifier.weight(1f))
                com.cruxcoach.android.ui.common.KilterDataInfoButton()
            }
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(stringResource(
                    R.string.kilter_preview_found,
                    preview.totalLogs,
                    preview.newAscents + preview.newBids,
                    preview.duplicateCount
                ))

                if (isImporting) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }

                // One-time import
                OutlinedButton(
                    onClick = onImportOneTime,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    enabled = !isImporting
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(stringResource(R.string.kilter_import_one_time),
                            fontWeight = FontWeight.Bold)

                    }
                }

                // Persistent sync
                Button(
                    onClick = onImportPersistent,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    enabled = !isImporting,
                    colors = ButtonDefaults.buttonColors(containerColor = OrangeAccent)
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(stringResource(R.string.kilter_import_persistent),
                            fontWeight = FontWeight.Bold)

                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            if (!isImporting) {
                TextButton(onClick = onDismiss) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        }
    )
}

@Composable
private fun KilterConnectedCard(
    username: String,
    lastSync: String?,
    pushEnabled: Boolean,
    climbPublishEnabled: Boolean,
    sessionExpired: Boolean,
    isSyncing: Boolean,
    publishPendingCount: Long,
    publishFailedCount: Long,
    publishLastAttemptAtMs: Long?,
    publishRetryRunning: Boolean,
    onSyncNow: () -> Unit,
    onPushEnabledChanged: (Boolean) -> Unit,
    onClimbPublishEnabledChanged: (Boolean) -> Unit,
    onReLogin: () -> Unit,
    onDisconnect: () -> Unit,
    onRetryPublishQueueNow: () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (sessionExpired) OrangeAccent.copy(alpha = 0.1f)
            else SuccessGreen.copy(alpha = 0.1f)
        )
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (sessionExpired) {
                Text(
                    stringResource(R.string.kilter_session_expired),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    color = OrangeAccent
                )
                OutlinedButton(
                    onClick = onReLogin,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = OrangeAccent)
                ) { Text(stringResource(R.string.kilter_relogin_button)) }
            } else {
                Text(
                    stringResource(R.string.kilter_connected_as, username),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    color = SuccessGreen
                )
            }

            lastSync?.let {
                Text(
                    stringResource(R.string.kilter_last_sync, it),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            SettingsToggleRow(
                title = stringResource(R.string.kilter_push_label),
                description = stringResource(R.string.kilter_push_desc),
                checked = pushEnabled,
                onCheckedChange = onPushEnabledChanged,
            )

            // Climb-publish toggle: also lives here, alongside the
            // ascent-push toggle, since both are "what should we mirror
            // to the connected Kilter account" choices.
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    stringResource(R.string.kilter_climb_publish_label),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f),
                )
                Switch(
                    checked = climbPublishEnabled,
                    onCheckedChange = onClimbPublishEnabledChanged,
                    colors = SwitchDefaults.colors(checkedTrackColor = OrangeAccent)
                )
            }

            // Publish-queue health row — only rendered when there's
            // anything to surface. Pre-fix users saw only per-climb
            // badges deep in the browse view, so a queue of 20 stranded
            // climbs was invisible from the Kilter settings card.
            if (publishPendingCount > 0 || publishFailedCount > 0) {
                KilterPublishQueueRow(
                    pendingCount = publishPendingCount,
                    failedCount = publishFailedCount,
                    lastAttemptAtMs = publishLastAttemptAtMs,
                    retryRunning = publishRetryRunning,
                    onRetryNow = onRetryPublishQueueNow,
                )
            }

            OutlinedButton(
                onClick = onSyncNow,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = OrangeAccent),
                enabled = !isSyncing && !sessionExpired
            ) {
                if (isSyncing) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = OrangeAccent
                    )
                    Spacer(Modifier.width(8.dp))
                }
                Text(stringResource(R.string.kilter_sync_now))
            }

            if (!sessionExpired) {
                TextButton(
                    onClick = onDisconnect,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        stringResource(R.string.kilter_disconnect),
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        }
    }
}

/**
 * "Publish queue" health row inside [KilterConnectedCard]. Renders queue
 * depth, last-attempt time, and a "Retry now" button that fans out to
 * `KilterPublishRetryWorker.runOnce`. Hidden when both pending and
 * failed counts are zero — the steady state needs no UI noise.
 */
@Composable
private fun KilterPublishQueueRow(
    pendingCount: Long,
    failedCount: Long,
    lastAttemptAtMs: Long?,
    retryRunning: Boolean,
    onRetryNow: () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (failedCount > 0) MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.4f)
            else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)
        ),
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Text(
                stringResource(R.string.kilter_publish_queue_title),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
            )
            Text(
                stringResource(R.string.kilter_publish_queue_pending, pendingCount.toInt()),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (failedCount > 0) {
                Text(
                    stringResource(R.string.kilter_publish_queue_failed, failedCount.toInt()),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            lastAttemptAtMs?.let {
                Text(
                    stringResource(R.string.kilter_publish_queue_last_attempt) + " " +
                        com.cruxcoach.android.ui.board.creator.relativeTimeLabel(it),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(4.dp))
            OutlinedButton(
                onClick = onRetryNow,
                enabled = !retryRunning,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = OrangeAccent),
            ) {
                if (retryRunning) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = OrangeAccent,
                    )
                    Spacer(Modifier.width(8.dp))
                }
                Text(stringResource(R.string.kilter_publish_queue_retry_now))
            }
        }
    }
}

/**
 * Greyed-out hint shown when the user has no Kilter connection — keeps
 * the climb-publish toggle discoverable without lying about its effect.
 * Tapping the row opens the Kilter login flow.
 */
@Composable
private fun DisconnectedClimbPublishHint(onConnect: () -> Unit) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onConnect() },
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f)
        )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    stringResource(R.string.kilter_climb_publish_label),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    stringResource(R.string.kilter_climb_publish_disconnected_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Switch(
                checked = false,
                onCheckedChange = null,
                enabled = false,
                colors = SwitchDefaults.colors(checkedTrackColor = OrangeAccent)
            )
        }
    }
}

/** The entries the upload could not hand to Kilter, with the reason, and a way to report them. */
@Composable
internal fun KilterNotUploadedDialog(
    entries: List<com.cruxcoach.android.data.kilter.KilterNotUploadedEntry>?,
    failed: Boolean = false,
    onDismiss: () -> Unit,
    onReport: (String) -> Unit,
) {
    val context = LocalContext.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.kilter_upload_list_title)) },
        textScrolls = false,
        text = {
            Column(
                Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(stringResource(R.string.kilter_upload_list_intro), style = MaterialTheme.typography.bodySmall)
                when {
                    failed -> Text(stringResource(R.string.kilter_upload_list_failed))
                    entries == null -> CircularProgressIndicator(Modifier.padding(8.dp))
                    entries.isEmpty() -> Text(stringResource(R.string.kilter_upload_list_empty))
                    else -> entries.forEach { entry ->
                        Column {
                            Text(entry.headline(context), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                            Text(entry.details(context), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (!entries.isNullOrEmpty()) {
                TextButton(onClick = { onReport(kilterNotUploadedReport(context, entries)) }) {
                    Text(stringResource(R.string.kilter_upload_list_report))
                }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_close)) } },
    )
}

private fun com.cruxcoach.android.data.kilter.KilterNotUploadedEntry.headline(context: android.content.Context): String =
    climbName?.takeIf { it.isNotBlank() } ?: context.getString(R.string.kilter_upload_unknown_climb)

private fun com.cruxcoach.android.data.kilter.KilterNotUploadedEntry.details(context: android.content.Context): String {
    val date = climbedAt.take(10).split('-').takeIf { it.size == 3 }?.let { (y, m, d) -> "$d.$m.$y" } ?: climbedAt.take(10)
    val parts = mutableListOf("$angle°", date)
    if (!isAscent) parts += context.getString(R.string.kilter_upload_entry_bid)
    parts += context.getString(
        when (reason) {
            com.cruxcoach.android.data.kilter.KilterNotUploadedReason.NOT_ON_KILTER -> R.string.kilter_upload_reason_not_on_kilter
            com.cruxcoach.android.data.kilter.KilterNotUploadedReason.RETRY_LATER -> R.string.kilter_upload_reason_retry_later
            com.cruxcoach.android.data.kilter.KilterNotUploadedReason.CONFLICT -> R.string.kilter_upload_reason_conflict
            com.cruxcoach.android.data.kilter.KilterNotUploadedReason.INVALID_DATE -> R.string.kilter_upload_reason_invalid_date
        },
    )
    return parts.joinToString(" · ")
}

/** Plain text for the bug report: what the user saw, plus the climb ids needed to look the climbs up. */
internal fun kilterNotUploadedReport(
    context: android.content.Context,
    entries: List<com.cruxcoach.android.data.kilter.KilterNotUploadedEntry>,
    limit: Int = 60,
): String = buildString {
    val version = "${com.cruxcoach.android.BuildConfig.VERSION_NAME} (${com.cruxcoach.android.BuildConfig.VERSION_CODE})"
    appendLine(context.getString(R.string.kilter_upload_report_list_header, version))
    for (entry in entries.take(limit)) {
        append("- ").append(entry.headline(context)).append(" · ").append(entry.details(context))
        append(" · id ").appendLine(entry.wireId ?: entry.climbUuid)
    }
    if (entries.size > limit) appendLine(context.getString(R.string.kilter_upload_report_list_more, entries.size - limit))
}.trimEnd()

