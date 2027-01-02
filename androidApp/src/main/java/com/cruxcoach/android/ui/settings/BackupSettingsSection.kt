package com.cruxcoach.android.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.cruxcoach.android.R
import com.cruxcoach.android.data.SyncInterval
import com.cruxcoach.android.nostr.backup.BackupInfo
import com.cruxcoach.android.ui.common.AlertDialog
import com.cruxcoach.android.ui.common.BackupKeyWarningCard
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

/** The last backup's time, short and in the language on screen: "16.11.26, 20:40", "11/16/26, 8:40 PM". */
internal fun backupTimeLabel(epochSeconds: Long, locale: Locale, zone: ZoneId = ZoneId.systemDefault()): String =
    Instant.ofEpochSecond(epochSeconds).atZone(zone)
        .format(DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT).withLocale(locale))

@Composable
internal fun BackupSettingsSection(
    state: BackupSettingsState,
    onSetBackupEnabled: (Boolean) -> Unit,
    onSetInterval: (SyncInterval) -> Unit,
    onRunBackupNow: () -> Unit,
    onTriggerRestore: () -> Unit,
    onRequestDeleteRemote: () -> Unit = {},
    onNavigateToKeyManagement: () -> Unit = {},
) {
    if (!state.featureEnabled) return

    Column(modifier = Modifier.fillMaxWidth()) {
        SettingsInfoHeading(
            title = stringResource(R.string.settings_backup_title),
            description = stringResource(R.string.settings_backup_description) + "\n\n" +
                stringResource(R.string.settings_backup_device_local_note) + "\n\n" +
                stringResource(R.string.backup_public_storage_notice),
        )

        Spacer(Modifier.height(12.dp))

        // Explicit status line — stays visible regardless of
        // backupEnabled, so the user never has to infer state from
        // "the section went blank after I clicked delete". Covers
        // every combination of (hasKey × enabled × hasLastSync).
        val lastBackup = state.lastBackupAt?.let {
            backupTimeLabel(it, LocalConfiguration.current.locales[0])
        }
        val statusText = when {
            !state.hasNostrKey -> stringResource(R.string.settings_backup_status_no_key)
            !state.backupEnabled && lastBackup == null ->
                stringResource(R.string.settings_backup_status_disabled_no_history)
            !state.backupEnabled && lastBackup != null ->
                stringResource(R.string.settings_backup_status_disabled_with_history, lastBackup)
            state.backupEnabled && lastBackup == null ->
                stringResource(R.string.settings_backup_status_enabled_no_backup)
            else ->
                stringResource(R.string.settings_backup_status_enabled_with_backup, lastBackup.orEmpty())
        }
        Text(
            statusText,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        Spacer(Modifier.height(12.dp))

        Text(stringResource(R.string.account_data_backup_explanation), style = MaterialTheme.typography.bodyMedium)
        Spacer(Modifier.height(8.dp))
        Text(stringResource(R.string.backup_storage_short), style = MaterialTheme.typography.bodyMedium)
        Spacer(Modifier.height(12.dp))

        // Toggle row
        SettingsToggleRow(
            title = stringResource(R.string.settings_backup_enable),
            description = "",
            checked = state.backupEnabled,
            onCheckedChange = onSetBackupEnabled,
            enabled = state.hasNostrKey,
        )

        if (!state.hasNostrKey) {
            Text(
                stringResource(R.string.settings_backup_needs_key),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
            )
        }

        // Persistent backup-key warning card. Shown whenever the user has
        // enabled the cloud backup but hasn't acknowledged saving the key
        // somewhere safe (= the existing UserPreferences.keyBackedUp flag,
        // shared with KeyManagementScreen's "Mark as backed up" flow).
        // "Open Account" navigates to KeyManagementScreen for the actual
        // show + copy. "Schlüssel ist gesichert" raises an explicit
        // confirm-dialog before flipping the flag — defeats accidental
        // taps and makes the user-responsibility moment explicit.
        if (state.backupEnabled && !state.keyBackedUp) {
            Spacer(Modifier.height(12.dp))
            BackupKeyWarningCard(
                signerMode = state.signerMode,
                onOpenAccount = onNavigateToKeyManagement,
            )
        }

        if (state.backupEnabled) {
            Spacer(Modifier.height(12.dp))
            Text(
                stringResource(R.string.settings_backup_interval),
                style = MaterialTheme.typography.bodyMedium,
            )
            SettingsChoices(
                options = SyncInterval.entries.map { it to stringResource(it.labelRes) },
                selected = state.interval,
                onSelect = onSetInterval,
            )

            if (state.interval == SyncInterval.MANUAL) Text(
                stringResource(R.string.backup_manual_schedule_notice),
                style = MaterialTheme.typography.bodyMedium,
            )

            // "Letzte Sicherung" / "Noch keine Sicherung" has moved up
            // into the always-visible status line above the toggle, so
            // we don't duplicate it here. Inside-this-block, go
            // straight to the actionable button.
            Spacer(Modifier.height(12.dp))
            Button(
                onClick = onRunBackupNow,
                enabled = !state.isRunningOneShot && !state.isRestoring && !state.isDeletingRemote,
            ) {
                if (state.isRunningOneShot) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        color = MaterialTheme.colorScheme.onPrimary,
                        strokeWidth = 2.dp,
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.settings_backup_run_now_progress))
                } else {
                    Text(stringResource(R.string.settings_backup_run_now))
                }
            }
        }

        if (state.hasNostrKey) {
            Spacer(Modifier.height(8.dp))
            OutlinedButton(
                onClick = onTriggerRestore,
                enabled = !state.isCheckingForBackup && !state.isRestoring,
            ) {
                if (state.isCheckingForBackup || state.isRestoring) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        color = MaterialTheme.colorScheme.primary,
                        strokeWidth = 2.dp,
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        stringResource(
                            if (state.isRestoring) {
                                R.string.settings_backup_restoring
                            } else {
                                R.string.settings_backup_restore_checking
                            },
                        ),
                    )
                } else {
                    Text(stringResource(R.string.settings_backup_restore))
                }
            }
            // The restore never waits for a catalogue download; say what
            // follows once it is in.
            if (state.catalogueLoading) {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = stringResource(R.string.settings_backup_restore_catalogue_loading),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            // FEAT-002 §20.2 active opt-out. Shown only when there is
            // plausibly something to delete (= a key exists); gated further
            // by a confirmation dialog.
            Spacer(Modifier.height(8.dp))
            TextButton(
                onClick = onRequestDeleteRemote,
                enabled = !state.isDeletingRemote,
            ) {
                Text(
                    stringResource(
                        if (state.isDeletingRemote) {
                            R.string.settings_backup_delete_remote_in_progress
                        } else {
                            R.string.settings_backup_delete_remote
                        },
                    ),
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}

@Composable
internal fun DeleteRemoteBackupsDialog(
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.settings_backup_delete_remote_dialog_title)) },
        textScrolls = false,
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(stringResource(R.string.settings_backup_delete_remote_dialog_body))
            }
        },
        confirmButton = {
            Button(
                onClick = onConfirm,
                colors = androidx.compose.material3.ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.error,
                ),
            ) {
                Text(stringResource(R.string.settings_backup_delete_remote_confirm))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.settings_backup_restore_cancel))
            }
        },
    )
}

@Composable
internal fun BackupRestoreDialog(
    info: BackupInfo,
    catalogueLoading: Boolean,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.settings_backup_restore_dialog_title)) },
        textScrolls = false,
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    stringResource(
                        R.string.settings_backup_restore_dialog_body,
                        formatSize(info.pointer.size),
                    ),
                )
                if (catalogueLoading) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = stringResource(R.string.settings_backup_restore_catalogue_loading),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
        confirmButton = {
            Button(onClick = onConfirm) {
                Text(stringResource(R.string.settings_backup_restore_confirm))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.settings_backup_restore_cancel))
            }
        },
    )
}

private fun formatSize(bytes: Long): String {
    val kb = bytes / 1024.0
    return if (kb < 1024) "${"%.0f".format(kb)} KB" else "${"%.1f".format(kb / 1024.0)} MB"
}
