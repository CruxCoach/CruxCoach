package com.cruxcoach.android.communityclient

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Logout
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.Group
import androidx.compose.material.icons.outlined.NotificationsOff
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.cruxcoach.android.R
import com.cruxcoach.android.ui.theme.OrangeAccent

/**
 * "Direct" after the forums, with "+" for a new DM (the people picker), then the user's DMs:
 * counts and `@` as in rooms, "New" on a stranger's. Shown also without DMs, so "+" is there.
 */
internal fun LazyListScope.dmSection(state: CommunityListState, actions: CommunityListActions) {
    if (!state.showDms) return
    item(key = "section_dms") { DmSectionTitle(actions.onNewDm) }
    items(state.dms, key = { it.id }) { row -> RoomRowItem(row, busy = row.id in state.busy, menuOpen = state.menuFor == row.id, actions) }
}

@Composable
private fun DmSectionTitle(onNew: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            stringResource(R.string.community_dm_section),
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.weight(1f).semantics { heading() },
        )
        IconButton(onClick = onNew, modifier = Modifier.testTag("community_dm_new")) {
            Icon(Icons.Filled.Add, contentDescription = stringResource(R.string.community_dm_new), tint = OrangeAccent)
        }
    }
}

/** The other person's initials for a 1:1 DM, a group symbol for more. */
@Composable
internal fun DmSymbol(look: DmLook, tint: Color) {
    val person = look.person
    if (look.group || person == null) {
        Icon(Icons.Outlined.Group, contentDescription = null, tint = tint, modifier = Modifier.size(24.dp))
    } else {
        Avatar(person, look.personLabel, size = 24.dp)
    }
}

/** "New": someone opened this DM and the user never wrote there. */
@Composable
internal fun NewChip() {
    Surface(
        shape = RoundedCornerShape(50),
        color = Color.Transparent,
        contentColor = OrangeAccent,
        border = BorderStroke(1.dp, OrangeAccent),
        modifier = Modifier.testTag("community_dm_new_chip"),
    ) {
        Box(Modifier.heightIn(min = 20.dp).padding(horizontal = 8.dp, vertical = 1.dp), contentAlignment = Alignment.Center) {
            Text(stringResource(R.string.community_dm_new_chip), style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, maxLines = 1)
        }
    }
}

/** Long press on a DM: Mute (ticked when on), Hide, and Leave for a group DM. */
@Composable
internal fun DmRowMenu(row: RoomRow, look: DmLook, expanded: Boolean, actions: CommunityListActions) {
    DropdownMenu(expanded = expanded, onDismissRequest = actions.onCloseMenu, modifier = Modifier.testTag("community_room_menu")) {
        DropdownMenuItem(
            text = { Text(stringResource(R.string.community_list_mute)) },
            leadingIcon = { Icon(Icons.Outlined.NotificationsOff, null, tint = MaterialTheme.colorScheme.onSurfaceVariant) },
            trailingIcon = if (row.muted) ({ Icon(Icons.Filled.Check, null) }) else null,
            onClick = { actions.onMute(row.id, !row.muted) },
            modifier = Modifier.semantics { selected = row.muted }.testTag("community_menu_mute"),
        )
        DropdownMenuItem(
            text = { Text(stringResource(R.string.community_dm_hide)) },
            leadingIcon = { Icon(Icons.Outlined.VisibilityOff, null, tint = MaterialTheme.colorScheme.onSurfaceVariant) },
            onClick = { actions.onHideDm(row.id) },
            modifier = Modifier.testTag("community_menu_hide_dm"),
        )
        if (look.group) {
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
