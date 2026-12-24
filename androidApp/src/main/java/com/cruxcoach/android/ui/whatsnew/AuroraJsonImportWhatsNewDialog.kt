package com.cruxcoach.android.ui.whatsnew

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.cruxcoach.android.R
import com.cruxcoach.android.ui.common.AlertDialog

/**
 * "What's new in 0.1.4" dialog announcing the FEAT-005 Aurora JSON
 * import. Simpler shape than [NostrBackupWhatsNewDialog]: no toggle,
 * no settings to capture — the dialog is just the discovery surface
 * for users who already have an Aurora email export sitting in their
 * Downloads. Two buttons: "Jetzt importieren" navigates to the full
 * `AuroraMigrationScreen`, "Später" just dismisses.
 *
 * Same pattern the spec mandates — see FEAT-005 §6.3.
 */
@Composable
internal fun AuroraJsonImportWhatsNewDialog(
    onDismiss: () -> Unit,
    onNavigateToAuroraMigration: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        // Explicit-button dismissal only — see MoonBoardWhatsNewDialog: an
        // accidental scrim/back dismiss advances the lastSeen watermark and
        // silently marks the announcement read before the user sees it.
        properties = androidx.compose.ui.window.DialogProperties(
            dismissOnClickOutside = false,
            dismissOnBackPress = false,
        ),
        title = {
            Text(stringResource(R.string.whatsnew_aurora_import_title))
        },
        text = {
            // AlertDialog clips its text slot rather than scrolling it, and
            // these dialogs cannot be dismissed by tapping outside — so on a
            // short screen, or at a large system font size, the part below the
            // fold was simply unreachable.
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    stringResource(R.string.whatsnew_aurora_import_body),
                    style = MaterialTheme.typography.bodyMedium,
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    stringResource(R.string.whatsnew_aurora_import_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            Button(onClick = {
                onDismiss()
                onNavigateToAuroraMigration()
            }) {
                Text(stringResource(R.string.whatsnew_aurora_import_action_now))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.whatsnew_aurora_import_action_later))
            }
        },
    )
}
