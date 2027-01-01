package com.cruxcoach.android.communityclient

import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Logout
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.AlternateEmail
import androidx.compose.material.icons.outlined.Forum
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.NotificationsOff
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material.icons.outlined.Tag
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
import com.cruxcoach.android.ui.common.AlertDialog
import com.cruxcoach.android.ui.common.InfoButton
import com.cruxcoach.android.ui.theme.CruxCoachDesign
import com.cruxcoach.android.ui.theme.OrangeAccent

/**
 * One room: symbol (a lock for a private room, which TalkBack names; a pen on it while the composer
 * keeps unsent text), name, and on the right
 * what is new (count, `@`) and whether it is muted or notifies for everything. A room the user is
 * not in has an "i" with what it is about next to its name, and "Join" on the right instead. Long
 * press opens Favourite, the notification level, Leave.
 * A DM has its newest message under its name ([RoomRowFrame]).
 */
@Composable
internal fun RoomRowItem(row: RoomRow, busy: Boolean, menuOpen: Boolean, actions: CommunityListActions) {
    val options = stringResource(R.string.community_list_options)
    val lively = row.isMember && !row.muted && row.unread > 0
    val large = LocalDensity.current.fontScale > COMPACT_FONT_SCALE
    Box {
        RoomRowFrame(
            row.dm,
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
            val tint = if (lively) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
            Box {
                row.dm?.let { DmSymbol(it, tint) } ?: RoomSymbol(row, tint = tint)
                if (row.draft) DraftBadge(Modifier.align(Alignment.TopEnd))
            }
            val name = row.name.ifEmpty { stringResource(R.string.community_dm_untitled) }
            val draft = stringResource(R.string.community_list_draft)
            Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    name,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = if (lively) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (row.isMember && !row.muted) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                    // At large font sizes a long name gets a second line, so similar names stay apart.
                    maxLines = if (large) 2 else 1,
                    overflow = TextOverflow.Ellipsis,
                    // The pen is heard right after the name, on the name: it is always laid out, where the
                    // marks give way to a spinner while the row is busy and take no room without any.
                    modifier = Modifier.weight(1f, fill = false)
                        .then(if (row.draft) Modifier.semantics { contentDescription = "$name, $draft" } else Modifier),
                )
                // What a room is about, before joining it; inside, the room's own info says it.
                if (!row.isMember && row.about.isNotEmpty()) InfoButton(name, row.about, Modifier.testTag("community_room_about"))
            }
            when {
                busy -> CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                !row.isMember -> JoinChip(compact = large, onClick = { actions.onJoin(row.id) })
                else -> RoomMarks(row)
            }
        }
        if (row.isMember) RoomMenu(row, expanded = menuOpen, actions)
    }
}

/**
 * A small pen on the room's or DM's symbol: its composer keeps text not sent. On the symbol, so the
 * name keeps its width at large font sizes. TalkBack hears it with the name ([RoomRowItem]).
 */
@Composable
private fun DraftBadge(modifier: Modifier) {
    Icon(
        Icons.Filled.Edit,
        contentDescription = null,
        tint = MaterialTheme.colorScheme.onSurface,
        modifier = modifier.offset(x = 5.dp, y = (-5).dp).size(14.dp)
            .background(MaterialTheme.colorScheme.surface, CircleShape).padding(1.dp)
            .testTag("community_room_draft"),
    )
}

/**
 * `#` for a room, a speech bubble for a forum, a lock for a private room; a private forum has a
 * small lock on its bubble. "Private" is spoken with the row's name.
 */
@Composable
private fun RoomSymbol(row: RoomRow, tint: androidx.compose.ui.graphics.Color) {
    val private = stringResource(R.string.community_list_private).takeIf { row.isPrivate }
    if (row.isForum && row.isPrivate) {
        Box(Modifier.size(24.dp)) {
            Icon(Icons.Outlined.Forum, null, tint = tint, modifier = Modifier.size(24.dp))
            Icon(
                Icons.Filled.Lock,
                contentDescription = private,
                tint = tint,
                modifier = Modifier.align(Alignment.BottomEnd).offset(x = 3.dp, y = 3.dp).size(14.dp)
                    .background(MaterialTheme.colorScheme.surface, CircleShape).padding(1.dp),
            )
        }
        return
    }
    Icon(
        when {
            row.isForum -> Icons.Outlined.Forum
            row.isPrivate -> Icons.Outlined.Lock
            else -> Icons.Outlined.Tag
        },
        contentDescription = private,
        tint = tint,
        modifier = Modifier.size(24.dp),
    )
}

/** The bell (crossed out: muted; ringing: every message notifies), `@` and the count, in that order towards the edge. */
@Composable
private fun RoomMarks(row: RoomRow) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        if (row.dm?.stranger == true) NewChip()
        if (row.loud) {
            Icon(
                Icons.Outlined.NotificationsActive,
                contentDescription = stringResource(R.string.community_notify_all),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp).testTag("community_room_loud"),
            )
        }
        if (row.muted) {
            Icon(
                Icons.Outlined.NotificationsOff,
                contentDescription = stringResource(R.string.community_list_muted),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
        }
        if (row.mentioned) {
            // Orange also in a muted room: a mention gets past mute, as in the Buzz apps.
            Icon(
                Icons.Outlined.AlternateEmail,
                contentDescription = stringResource(R.string.community_list_mentioned),
                tint = OrangeAccent,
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

/**
 * Above this font scale "Join" is a plus alone and a status line's button its symbol alone, so
 * names and messages keep their room on small screens.
 */
internal const val COMPACT_FONT_SCALE = 1.3f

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

/**
 * Long press on a room the user is in: Favourite (ticked when on), the three notification levels
 * (the room's one ticked), Leave. Not Leave for the room's only owner: the relay would refuse it.
 */
@Composable
private fun RoomMenu(row: RoomRow, expanded: Boolean, actions: CommunityListActions) {
    if (row.dm != null) {
        DmRowMenu(row, expanded, actions)
        return
    }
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
        HorizontalDivider()
        NotifyLevelItems(row.notifyLevel) { actions.onNotifyLevel(row.id, it) }
        if (!row.onlyOwner) {
            HorizontalDivider()
            DropdownMenuItem(
                text = { Text(stringResource(R.string.community_list_leave), color = MaterialTheme.colorScheme.error) },
                leadingIcon = { Icon(Icons.AutoMirrored.Outlined.Logout, null, tint = MaterialTheme.colorScheme.error) },
                onClick = { actions.onAskLeave(row.id) },
                modifier = Modifier.testTag("community_menu_leave"),
            )
        }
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
