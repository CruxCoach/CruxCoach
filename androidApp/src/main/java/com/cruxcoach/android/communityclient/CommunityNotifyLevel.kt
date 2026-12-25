package com.cruxcoach.android.communityclient

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Box
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.NotificationsOff
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import com.cruxcoach.android.R
import com.cruxcoach.android.ui.theme.OrangeAccent

/** A ringing bell for "all", a plain one for mentions and replies, a crossed-out one for muted. */
internal fun notifyLevelIcon(level: RoomNotifyLevel): ImageVector = when (level) {
    RoomNotifyLevel.ALL -> Icons.Outlined.NotificationsActive
    RoomNotifyLevel.MENTIONS -> Icons.Outlined.Notifications
    RoomNotifyLevel.MUTED -> Icons.Outlined.NotificationsOff
}

/** The level's line in a menu. */
@StringRes
internal fun notifyLevelLabel(level: RoomNotifyLevel): Int = when (level) {
    RoomNotifyLevel.ALL -> R.string.community_notify_all
    RoomNotifyLevel.MENTIONS -> R.string.community_notify_mentions
    RoomNotifyLevel.MUTED -> R.string.community_list_mute
}

/** The level in one word, for the chip under a room's title. */
@StringRes
private fun notifyLevelWord(level: RoomNotifyLevel): Int = when (level) {
    RoomNotifyLevel.ALL -> R.string.community_notify_all_short
    RoomNotifyLevel.MENTIONS -> R.string.community_notify_mentions_short
    RoomNotifyLevel.MUTED -> R.string.community_list_muted
}

private fun notifyLevelTag(level: RoomNotifyLevel): String = when (level) {
    RoomNotifyLevel.ALL -> "community_menu_notify_all"
    RoomNotifyLevel.MENTIONS -> "community_menu_notify_mentions"
    RoomNotifyLevel.MUTED -> "community_menu_mute"
}

/**
 * What a room notifies for, as three menu lines with [level] ticked: every message, mentions and
 * replies (the default), muted. The room list's long-press menu and the chip in the room show them.
 */
@Composable
internal fun NotifyLevelItems(level: RoomNotifyLevel, onPick: (RoomNotifyLevel) -> Unit) {
    for (item in RoomNotifyLevel.entries) {
        val chosen = item == level
        DropdownMenuItem(
            text = { Text(stringResource(notifyLevelLabel(item))) },
            leadingIcon = { Icon(notifyLevelIcon(item), null, tint = if (chosen) OrangeAccent else MaterialTheme.colorScheme.onSurfaceVariant) },
            trailingIcon = if (chosen) ({ Icon(Icons.Filled.Check, null) }) else null,
            onClick = { onPick(item) },
            modifier = Modifier.semantics { selected = chosen }.testTag(notifyLevelTag(item)),
        )
    }
}

/**
 * The room's notification level as a chip under its title: the level's bell and one word. A tap
 * opens the three levels; the choice is kept on this device.
 */
@Composable
internal fun NotifyLevelChip(level: RoomNotifyLevel, onPick: (RoomNotifyLevel) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val description = stringResource(R.string.community_notify_level) + ": " + stringResource(notifyLevelLabel(level))
    Box {
        HeaderChip(notifyLevelIcon(level), stringResource(notifyLevelWord(level)), description, { open = true }, "community_chip_notify")
        DropdownMenu(expanded = open, onDismissRequest = { open = false }, modifier = Modifier.testTag("community_notify_menu")) {
            NotifyLevelItems(level) {
                open = false
                onPick(it)
            }
        }
    }
}

/**
 * The bell on a thread or forum topic: filled while the user follows it (its replies notify and
 * count as unread), crossed out while not. A tap follows, or stops.
 */
@Composable
internal fun FollowButton(following: Boolean, onFollow: (Boolean) -> Unit) {
    IconToggleButton(checked = following, onCheckedChange = onFollow, modifier = Modifier.testTag("community_thread_follow")) {
        Icon(
            if (following) Icons.Filled.NotificationsActive else Icons.Outlined.NotificationsOff,
            contentDescription = stringResource(R.string.community_thread_follow),
            tint = if (following) OrangeAccent else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
