package com.cruxcoach.android.ui.settings

import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.Icons
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.text.format.DateUtils
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.cruxcoach.android.R
import com.cruxcoach.android.ui.common.AlertDialog
import com.cruxcoach.android.updater.CheckResult
import com.cruxcoach.android.updater.PipelineStage
import com.cruxcoach.android.updater.UpdateAutomationMode
import com.cruxcoach.android.updater.UpdateNotificationReliabilityHelper
import com.cruxcoach.android.updater.UpdateNotifier
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.text.style.TextOverflow

/**
 * Settings section for the in-app updater (§6.15). Layout matches the
 * spec's ASCII mock: permission nudge → status + Check now → toggles →
 * pending-update inline row (only when relevant). When the install
 * source is gated (Zapstore), the whole section collapses to a single
 * info row (§6.6).
 */
@Composable
internal fun UpdaterSettingsSection(
    viewModel: UpdaterSettingsViewModel = hiltViewModel(),
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    if (viewModel.storeGated) {
        Text(
            text = stringResource(R.string.updater_settings_gated_info),
            style = MaterialTheme.typography.bodyMedium,
        )
        return
    }

    // End of support outranks every other state here: no toggle below this
    // point can change the outcome, and showing update controls that will
    // never do anything again would be actively misleading.
    if (!viewModel.receivesFutureUpdates) {
        Card(
            shape = RoundedCornerShape(12.dp),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.errorContainer,
            ),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = stringResource(R.string.updater_settings_end_of_support_title),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                )
                Text(
                    text = stringResource(
                        R.string.updater_settings_end_of_support_body,
                        viewModel.requiredAndroidVersionName,
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                )
            }
        }
        return
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.refreshNotificationNudge()
                viewModel.refreshInstallPermission()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val state by viewModel.state.collectAsStateWithLifecycle()
    val checkingNow by viewModel.checkingNow.collectAsStateWithLifecycle()
    val nudgeVisible by viewModel.notificationNudgeVisible.collectAsStateWithLifecycle()
    val downloadProgress by viewModel.downloadProgress.collectAsStateWithLifecycle()
    val dialogRequested by viewModel.downloadDialogRequested.collectAsStateWithLifecycle()
    val installPermissionGranted by viewModel.installPermissionGranted.collectAsStateWithLifecycle()

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (nudgeVisible) {
            Card(
                shape = RoundedCornerShape(12.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.errorContainer,
                    contentColor = MaterialTheme.colorScheme.onErrorContainer,
                ),
            ) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = stringResource(R.string.updater_settings_nudge_title),
                        fontWeight = FontWeight.Bold,
                    )
                    Text(text = stringResource(R.string.updater_settings_nudge_body))
                    OutlinedButton(onClick = {
                        val intent = UpdateNotificationReliabilityHelper.nudgeIntent(context)
                        try {
                            context.startActivity(intent)
                        } catch (_: Exception) {
                            context.startActivity(
                                Intent(android.provider.Settings.ACTION_SETTINGS).apply {
                                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                }
                            )
                        }
                    }, colors = ButtonDefaults.outlinedButtonColors(
                        contentColor = MaterialTheme.colorScheme.onErrorContainer,
                    )) {
                        Text(stringResource(R.string.updater_settings_nudge_enable))
                    }
                }
            }
        }

        // Status row
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.updater_settings_status_title),
                    fontWeight = FontWeight.Bold,
                )
                val justNow = stringResource(R.string.relative_time_just_now)
                val lastCheckText = state.lastCheckAtEpochMs?.let {
                    // The platform renders the first minute as "0 minutes ago".
                    val relative = if (System.currentTimeMillis() - it < DateUtils.MINUTE_IN_MILLIS) justNow
                    else DateUtils.getRelativeTimeSpanString(
                        it,
                        System.currentTimeMillis(),
                        DateUtils.MINUTE_IN_MILLIS,
                    ).toString()
                    stringResource(R.string.updater_settings_status_last_check, relative)
                } ?: stringResource(R.string.updater_settings_status_never)
                Text(
                    text = lastCheckText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                // A failed check left only the older "Last checked" time, so
                // "Check now" offline looked like it did nothing at all.
                if (state.lastCheckResult == CheckResult.ERROR) {
                    Text(
                        text = stringResource(R.string.updater_settings_status_failed),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
            OutlinedButton(onClick = { viewModel.checkNow() }, enabled = !checkingNow) {
                Text(stringResource(R.string.updater_settings_check_now))
            }
        }

        SettingsToggleRow(
            title = stringResource(R.string.updater_settings_auto_check),
            description = stringResource(R.string.updater_settings_auto_check_desc),
            checked = state.autoCheckEnabled,
            onCheckedChange = viewModel::setAutoCheck,
        )

        if (state.autoCheckEnabled) {
            SettingsInfoHeading(
                title = stringResource(R.string.updater_settings_automation_title),
                description = stringResource(R.string.updater_mode_notify) + "\n" +
                    stringResource(R.string.updater_mode_notify_desc) + "\n\n" +
                    stringResource(R.string.updater_mode_auto_update) + "\n" +
                    stringResource(R.string.updater_mode_auto_update_desc),
            )
            val modes = UpdateAutomationMode.entries
            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                modes.forEachIndexed { index, mode ->
                    val label = when (mode) {
                        UpdateAutomationMode.NOTIFY -> R.string.updater_mode_notify
                        UpdateAutomationMode.AUTO_UPDATE -> R.string.updater_mode_auto_update
                    }
                    SegmentedButton(
                        selected = state.automationMode == mode,
                        onClick = { viewModel.setAutomationMode(mode) },
                        shape = SegmentedButtonDefaults.itemShape(index, modes.size),
                        label = { Text(stringResource(label)) },
                    )
                }
            }

            if (state.automationMode != UpdateAutomationMode.NOTIFY) {
                SettingsToggleRow(
                    title = stringResource(R.string.updater_settings_auto_mobile),
                    description = stringResource(R.string.updater_settings_auto_mobile_desc),
                    checked = state.autoDownloadOnMobile,
                    onCheckedChange = viewModel::setAutoDownloadOnMobile,
                )
            }

            if (state.automationMode == UpdateAutomationMode.AUTO_UPDATE) {
                UpdateInstallPermissionInfo(
                    permissionGranted = installPermissionGranted,
                    onGrantPermission = {
                        val intent = Intent(
                            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                            Uri.parse("package:${context.packageName}"),
                        )
                        runCatching { context.startActivity(intent) }
                            .onFailure {
                                context.startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS))
                            }
                    },
                )
            }
        }

        if (viewModel.anonymousUpdateMetricsAvailable) {
            SettingsToggleRow(
                title = stringResource(R.string.updater_settings_anonymous_metrics),
                description = stringResource(R.string.updater_settings_anonymous_metrics_desc),
                checked = state.anonymousUpdateMetricsEnabled,
                onCheckedChange = viewModel::setAnonymousUpdateMetricsEnabled,
            )
        }

        var downloadConfirmFor by remember { mutableStateOf<com.cruxcoach.android.updater.UpdateInfo?>(null) }

        val info = state.pendingUpdate()

        // Notification tap → open-dialog request. Auto-surface the dialog
        // here so the user lands directly on the confirmation prompt.
        // Consume the request ONLY after we've actually opened the dialog;
        // otherwise a first composition with info==null (state still
        // loading) would silently swallow the trigger.
        LaunchedEffect(dialogRequested, info, state.pipelineStage) {
            if (dialogRequested && info != null &&
                state.pipelineStage != PipelineStage.READY_TO_INSTALL &&
                state.pipelineStage != PipelineStage.DOWNLOADING
            ) {
                downloadConfirmFor = info
                viewModel.consumeDownloadDialogRequest()
            }
        }

        when {
            info != null && state.pipelineStage == PipelineStage.BLOCKED_CERT_MISMATCH -> {
                CertMismatchRow(onOpen = viewModel::openReleasePage)
            }
            info != null -> {
                Spacer(Modifier.height(4.dp))
                PendingUpdateRow(
                    version = info.versionName,
                    sizeBytes = info.apkSizeBytes,
                    stage = state.pipelineStage,
                    downloadProgress = downloadProgress,
                    releaseNotesMarkdown = info.releaseNotesMarkdown,
                    downloadError = state.lastDownloadError,
                    onDownload = { downloadConfirmFor = info },
                    onInstall = viewModel::installPending,
                )
            }
        }

        downloadConfirmFor?.let { pending ->
            AlertDialog(
                onDismissRequest = { downloadConfirmFor = null },
                title = { Text(stringResource(R.string.updater_download_confirm_title, pending.versionName)) },
                text = {
                    Text(
                        stringResource(
                            R.string.updater_download_confirm_body,
                            humanSize(pending.apkSizeBytes),
                        )
                    )
                },
                confirmButton = {
                    TextButton(onClick = {
                        downloadConfirmFor = null
                        viewModel.downloadNow()
                    }) {
                        Text(stringResource(R.string.updater_download_confirm_start))
                    }
                },
                dismissButton = {
                    TextButton(onClick = { downloadConfirmFor = null }) {
                        Text(stringResource(R.string.action_cancel))
                    }
                },
            )
        }
    }
}

@Composable
private fun UpdateInstallPermissionInfo(
    permissionGranted: Boolean,
    onGrantPermission: () -> Unit,
) {
    Card(
        shape = RoundedCornerShape(8.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant,
        ),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = stringResource(R.string.updater_auto_update_info_title),
                fontWeight = FontWeight.Bold,
            )
            val body = if (permissionGranted) {
                R.string.updater_auto_update_ready_desc
            } else {
                R.string.updater_auto_update_permission_desc
            }
            Text(
                text = stringResource(body),
                style = MaterialTheme.typography.bodySmall,
            )
            if (!permissionGranted) {
                OutlinedButton(onClick = onGrantPermission) {
                    Text(stringResource(R.string.updater_auto_update_permission_action))
                }
            }
        }
    }
}

@Composable
internal fun PendingUpdateRow(
    version: String,
    sizeBytes: Long,
    stage: PipelineStage,
    downloadProgress: Int?,
    releaseNotesMarkdown: String?,
    downloadError: UpdateNotifier.DownloadError?,
    onDownload: () -> Unit,
    onInstall: () -> Unit,
) {
    Card(shape = RoundedCornerShape(12.dp)) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = stringResource(R.string.updater_settings_pending_title, version),
                fontWeight = FontWeight.Bold,
            )
            Text(
                text = stringResource(
                    R.string.updater_settings_pending_size,
                    humanSize(sizeBytes),
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            // Fetched from the release since 0.2.2, carried through the
            // DataStore, and read by nobody — so "download update?" offered a
            // size and nothing about what changes, and automatic update asked
            // nothing at all. Collapsed by default: changelogs run long, and
            // an update row should not push the rest of the screen away.
            if (!releaseNotesMarkdown.isNullOrBlank()) {
                var expanded by rememberSaveable(version) { mutableStateOf(false) }
                Text(
                    text = stringResource(R.string.updater_settings_pending_release_notes),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = releaseNotesMarkdown.trim(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = if (expanded) Int.MAX_VALUE else COLLAPSED_NOTES_LINES,
                    overflow = TextOverflow.Ellipsis,
                    modifier = if (expanded) {
                        Modifier.heightIn(max = EXPANDED_NOTES_MAX_HEIGHT).verticalScroll(
                            rememberScrollState()
                        )
                    } else Modifier,
                )
                TextButton(
                    onClick = { expanded = !expanded },
                    contentPadding = PaddingValues(0.dp),
                ) {
                    Text(
                        stringResource(
                            if (expanded) R.string.updater_settings_release_notes_less
                            else R.string.updater_settings_release_notes_more
                        ),
                        style = MaterialTheme.typography.labelMedium,
                    )
                    Icon(
                        if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
            when (stage) {
                PipelineStage.READY_TO_INSTALL -> {
                    OutlinedButton(onClick = onInstall) {
                        Text(stringResource(R.string.updater_notif_action_install))
                    }
                }
                PipelineStage.DOWNLOADING -> {
                    val pct = downloadProgress ?: 0
                    Text(
                        text = stringResource(R.string.updater_notif_downloading_body, pct),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    androidx.compose.material3.LinearProgressIndicator(
                        progress = { pct / 100f },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                PipelineStage.INSTALLING -> {
                    Text(
                        text = stringResource(R.string.updater_settings_installing),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    androidx.compose.material3.LinearProgressIndicator(
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                else -> {
                    // Said only by a notification before: with those off, a rejected download just offered itself again.
                    downloadError?.let {
                        Text(
                            text = stringResource(it.text),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.testTag("updater_download_error"),
                        )
                    }
                    OutlinedButton(onClick = onDownload) {
                        Text(stringResource(R.string.updater_notif_action_download))
                    }
                }
            }
        }
    }
}

@Composable
private fun CertMismatchRow(onOpen: () -> Unit) {
    Card(
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.errorContainer,
            contentColor = MaterialTheme.colorScheme.onErrorContainer,
        ),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = stringResource(R.string.updater_settings_cert_title),
                fontWeight = FontWeight.Bold,
            )
            Text(
                text = stringResource(R.string.updater_settings_cert_body),
                style = MaterialTheme.typography.bodySmall,
            )
            TextButton(
                onClick = onOpen,
                colors = ButtonDefaults.textButtonColors(
                    contentColor = MaterialTheme.colorScheme.onErrorContainer,
                ),
            ) {
                Text(
                    stringResource(R.string.updater_notif_action_open_release),
                    color = Color.Unspecified,
                )
            }
        }
    }
}

private fun humanSize(bytes: Long): String {
    if (bytes <= 0) return "—"
    val mb = bytes.toDouble() / (1024.0 * 1024.0)
    return "%.1f MB".format(mb)
}

/** Enough to see what kind of release it is without taking over the screen. */
private const val COLLAPSED_NOTES_LINES = 4
private val EXPANDED_NOTES_MAX_HEIGHT = 220.dp
