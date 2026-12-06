package com.cruxcoach.android.communityclient

import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Logout
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.AlternateEmail
import androidx.compose.material.icons.outlined.Forum
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.NotificationsOff
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material.icons.outlined.Tag
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedIconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.cruxcoach.android.R
import com.cruxcoach.android.ui.theme.CruxCoachDesign
import com.cruxcoach.android.ui.theme.OrangeAccent

/**
 * One room: symbol, name, and on the right what is new (count, `@`) and whether it is muted.
 * A room the user is not in has "Join" there instead. Long press opens Favourite, Mute, Leave.
 */
@Composable
internal fun RoomRowItem(row: RoomRow, busy: Boolean, menuOpen: Boolean, actions: CommunityListActions) {
    val options = stringResource(R.string.community_list_options)
    val lively = row.isMember && !row.muted && row.unread > 0
    Box {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 56.dp)
                .combinedClickable(
                    onClick = { actions.onOpenRoom(row.id, row.type) },
                    onLongClick = if (row.isMember) ({ actions.onOpenMenu(row.id) }) else null,
                    onLongClickLabel = options.takeIf { row.isMember },
                )
                .padding(horizontal = 16.dp, vertical = 8.dp)
                .testTag("community_room_${row.id}"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(
                when {
                    row.isForum -> Icons.Outlined.Forum
                    row.isPrivate -> Icons.Outlined.Lock
                    else -> Icons.Outlined.Tag
                },
                contentDescription = null,
                tint = if (lively) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(24.dp),
            )
            Text(
                row.name,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = if (lively) FontWeight.SemiBold else FontWeight.Normal,
                color = if (row.isMember && !row.muted) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            when {
                busy -> CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                !row.isMember -> JoinChip(compact = LocalDensity.current.fontScale > COMPACT_FONT_SCALE, onClick = { actions.onJoin(row.id) })
                else -> RoomMarks(row)
            }
        }
        if (row.isMember) RoomMenu(row, expanded = menuOpen, actions)
    }
}

/** Muted bell, `@` and the count, in that order towards the edge. */
@Composable
private fun RoomMarks(row: RoomRow) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        if (row.muted) {
            Icon(
                Icons.Outlined.NotificationsOff,
                contentDescription = stringResource(R.string.community_list_muted),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
        }
        if (row.mentioned) {
            Icon(
                Icons.Outlined.AlternateEmail,
                contentDescription = stringResource(R.string.community_list_mentioned),
                tint = if (row.muted) MaterialTheme.colorScheme.onSurfaceVariant else OrangeAccent,
                modifier = Modifier.size(20.dp),
            )
        }
        if (row.unread > 0) {
            val label = unreadLabel(row.unread)
            CountPill(
                row.unread,
                muted = row.muted,
                description = pluralStringResource(R.plurals.community_client_unread, row.unread.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(), label),
            )
        }
    }
}

/** "99+" above 99. */
internal fun unreadLabel(count: Long): String = if (count > 99) "99+" else count.toString()

/** A count in a pill: orange for new messages, grey where it should not draw the eye (muted, folded). */
@Composable
internal fun CountPill(count: Long, muted: Boolean, description: String?) {
    val background = if (muted) MaterialTheme.colorScheme.surfaceVariant else OrangeAccent
    val foreground = if (muted) MaterialTheme.colorScheme.onSurfaceVariant else CruxCoachDesign.colors.onBrandAccent
    Box(
        Modifier.defaultMinSize(minWidth = 24.dp)
            .background(background, RoundedCornerShape(12.dp))
            .padding(horizontal = 8.dp, vertical = 2.dp)
            .then(if (description != null) Modifier.clearAndSetSemantics { contentDescription = description } else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        Text(unreadLabel(count), style = MaterialTheme.typography.labelMedium, color = foreground, fontWeight = FontWeight.Bold, maxLines = 1)
    }
}

/** Above this font scale "Join" is a plus alone, so the room's name keeps its room on small screens. */
private const val COMPACT_FONT_SCALE = 1.3f

@Composable
private fun JoinChip(compact: Boolean, onClick: () -> Unit) {
    val join = stringResource(R.string.community_client_join_room)
    if (compact) {
        OutlinedIconButton(onClick = onClick, modifier = Modifier.testTag("community_join_chip")) {
            Icon(Icons.Filled.Add, contentDescription = join, tint = OrangeAccent)
        }
        return
    }
    AssistChip(
        onClick = onClick,
        label = { Text(join, maxLines = 1) },
        leadingIcon = { Icon(Icons.Filled.Add, null, Modifier.size(AssistChipDefaults.IconSize), tint = OrangeAccent) },
        modifier = Modifier.testTag("community_join_chip"),
    )
}

/** Long press on a room the user is in: Favourite and Mute (ticked when on), Leave. */
@Composable
private fun RoomMenu(row: RoomRow, expanded: Boolean, actions: CommunityListActions) {
    DropdownMenu(expanded = expanded, onDismissRequest = actions.onCloseMenu, modifier = Modifier.testTag("community_room_menu")) {
        DropdownMenuItem(
            text = { Text(stringResource(R.string.community_list_favorite)) },
            leadingIcon = {
                Icon(
                    if (row.favorite) Icons.Filled.Star else Icons.Outlined.StarBorder,
                    null,
                    tint = if (row.favorite) OrangeAccent else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            },
            trailingIcon = if (row.favorite) ({ Icon(Icons.Filled.Check, null) }) else null,
            onClick = { actions.onFavorite(row.id, !row.favorite) },
            modifier = Modifier.semantics { selected = row.favorite }.testTag("community_menu_favorite"),
        )
        DropdownMenuItem(
            text = { Text(stringResource(R.string.community_list_mute)) },
            leadingIcon = { Icon(Icons.Outlined.NotificationsOff, null, tint = MaterialTheme.colorScheme.onSurfaceVariant) },
            trailingIcon = if (row.muted) ({ Icon(Icons.Filled.Check, null) }) else null,
            onClick = { actions.onMute(row.id, !row.muted) },
            modifier = Modifier.semantics { selected = row.muted }.testTag("community_menu_mute"),
        )
        HorizontalDivider()
        DropdownMenuItem(
            text = { Text(stringResource(R.string.community_list_leave), color = MaterialTheme.colorScheme.error) },
            leadingIcon = { Icon(Icons.AutoMirrored.Outlined.Logout, null, tint = MaterialTheme.colorScheme.error) },
            onClick = { actions.onAskLeave(row.id) },
            modifier = Modifier.testTag("community_menu_leave"),
        )
    }
}

/** Leaving asks first; for a private room it says the way back needs someone to add the user. */
@Composable
internal fun LeaveDialog(row: RoomRow, actions: CommunityListActions) {
    AlertDialog(
        onDismissRequest = actions.onCancelLeave,
        title = { Text(stringResource(R.string.community_list_leave_title, row.name)) },
        text = if (row.isPrivate) ({ Text(stringResource(R.string.community_list_leave_private)) }) else null,
        confirmButton = {
            TextButton(onClick = { actions.onLeave(row.id) }, modifier = Modifier.testTag("community_leave_confirm")) {
                Text(stringResource(R.string.community_list_leave), color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = {
            TextButton(onClick = actions.onCancelLeave) { Text(stringResource(R.string.action_cancel)) }
        },
    )
}
