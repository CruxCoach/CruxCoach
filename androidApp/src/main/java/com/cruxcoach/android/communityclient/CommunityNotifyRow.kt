package com.cruxcoach.android.communityclient

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.NotificationAdd
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.NotificationsOff
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.Hyphens
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.cruxcoach.android.R

/** The row "Benachrichtigungen" on the account screen. */
data class NotifyRowState(
    val on: Boolean = true,
    /** Signatures go through Amber: nothing runs in the background, only while the app is open. */
    val amber: Boolean = false,
    val permission: NotifyPermission = NotifyPermission.ALLOWED,
) {
    /** On here, but the phone shows nothing: the line under the row and its fix. */
    val blocked: NotifyPermission? get() = permission.takeIf { on && !amber && it != NotifyPermission.ALLOWED }

    /** Checks run every 15 minutes. */
    val running: Boolean get() = on && !amber && permission == NotifyPermission.ALLOWED
}

/** What the row does; the defaults do nothing (design review). */
internal class NotifyActions(
    val onSwitch: (Boolean) -> Unit = {},
    val onAllow: () -> Unit = {},
    val onSettings: () -> Unit = {},
    /** Back on screen: the user may have changed the system settings. */
    val onResume: () -> Unit = {},
)

/**
 * "Benachrichtigungen" with its switch, and one chip for what it does: every 15 minutes, or with
 * Amber only while the app is open (the switch then rests). Allowed by the switch but not by the
 * phone: one red line "Benachrichtigungen aus" with "Erlauben" (the permission) or "Einstellungen"
 * (the channel turned off in the system settings).
 */
@Composable
internal fun CommunityNotifyRow(state: NotifyRowState, actions: NotifyActions, modifier: Modifier = Modifier) {
    val onResume by rememberUpdatedState(actions.onResume)
    LifecycleResumeEffect(Unit) {
        onResume()
        onPauseOrDispose {}
    }
    val label = stringResource(R.string.community_notify_row)
    val chip = when {
        state.amber -> stringResource(R.string.community_notify_amber)
        state.running -> stringResource(R.string.community_notify_interval)
        else -> null
    }
    val chipSpoken = if (state.running) stringResource(R.string.community_notify_interval_spoken) else chip
    Column(modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 56.dp)
                .toggleable(value = state.on && !state.amber, enabled = !state.amber, role = Role.Switch, onValueChange = actions.onSwitch)
                // Soft hyphens (the German label) are for the line break, not for TalkBack.
                .semantics(mergeDescendants = true) { contentDescription = listOfNotNull(label, chipSpoken).joinToString(", ").replace(SOFT_HYPHEN, "") }
                .padding(horizontal = 16.dp, vertical = 8.dp)
                .testTag("community_notify_row"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            val dim = !state.on || state.amber
            Icon(
                if (dim) Icons.Outlined.NotificationsOff else Icons.Outlined.Notifications,
                null,
                tint = if (dim) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(24.dp),
            )
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                // A long German word at a large font breaks at a hyphen, not anywhere.
                Text(label, style = MaterialTheme.typography.bodyLarge.copy(hyphens = Hyphens.Auto))
                if (chip != null) {
                    NotifyChip(
                        if (state.amber) Icons.Outlined.PhoneAndroid else Icons.Outlined.Schedule,
                        chip,
                        tint = if (state.amber) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary,
                    )
                }
            }
            // The row toggles; the switch only shows the state (TalkBack reads the row once).
            Switch(checked = state.on && !state.amber, onCheckedChange = null, enabled = !state.amber, modifier = Modifier.testTag("community_notify_switch"))
        }
        when (state.blocked) {
            NotifyPermission.NOT_ALLOWED -> StatusLine(
                stringResource(R.string.community_notify_off),
                LineFix(stringResource(R.string.community_notify_allow), Icons.Outlined.NotificationAdd, actions.onAllow),
                modifier = Modifier.padding(start = 16.dp, end = 8.dp),
                tag = "community_notify_blocked",
            )
            NotifyPermission.CHANNEL_BLOCKED -> StatusLine(
                stringResource(R.string.community_notify_off),
                LineFix(stringResource(R.string.community_notify_settings), Icons.Outlined.Settings, actions.onSettings),
                modifier = Modifier.padding(start = 16.dp, end = 8.dp),
                tag = "community_notify_blocked",
            )
            else -> Unit
        }
    }
}

/**
 * The chip under the label, as [StateChip] looks; at a large font its words wrap instead of being
 * cut ("Nur bei offener App" does not fit beside the switch at 320 dp).
 */
@Composable
private fun NotifyChip(icon: ImageVector, text: String, tint: Color) {
    val large = LocalDensity.current.fontScale > COMPACT_FONT_SCALE
    Row(
        Modifier.background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(16.dp)).padding(horizontal = 10.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(icon, null, tint = tint, modifier = Modifier.size(16.dp))
        Text(
            text,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = if (large) 3 else 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

private const val SOFT_HYPHEN = "\u00AD"

/**
 * The row's actions on this phone. "Erlauben" asks for the permission (Android 13 and later); when
 * the system no longer asks (refused for good) or below Android 13, the app's notification settings
 * open. "Einstellungen" opens the channel's settings.
 */
@Composable
internal fun rememberNotifyActions(onSwitch: (Boolean) -> Unit, onChanged: () -> Unit): NotifyActions {
    val context = LocalContext.current
    val changed by rememberUpdatedState(onChanged)
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val activity = context.findActivity()
        if (!granted && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && activity != null &&
            !ActivityCompat.shouldShowRequestPermissionRationale(activity, Manifest.permission.POST_NOTIFICATIONS)
        ) {
            openNotificationSettings(context, channel = null)
        }
        changed()
    }
    return remember(context, launcher, onSwitch) {
        NotifyActions(
            onSwitch = onSwitch,
            onAllow = {
                val ask = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                    ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                if (ask) launcher.launch(Manifest.permission.POST_NOTIFICATIONS) else openNotificationSettings(context, channel = null)
            },
            onSettings = {
                // With the app's notifications on, the channel's own page; else the app's.
                val channel = CommunityNotifications.CHANNEL_ID.takeIf { NotificationManagerCompat.from(context).areNotificationsEnabled() }
                openNotificationSettings(context, channel)
            },
            onResume = { changed() },
        )
    }
}

private fun openNotificationSettings(context: Context, channel: String?) {
    val intent = if (channel != null) {
        Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_CHANNEL_ID, channel)
    } else {
        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
    }.putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
    if (context.findActivity() == null) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { context.startActivity(intent) }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
