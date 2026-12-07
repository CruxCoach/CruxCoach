package com.cruxcoach.android.communityclient

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Logout
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.Group
import androidx.compose.material.icons.outlined.LockOpen
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.PersonAdd
import androidx.compose.material.icons.outlined.PersonOff
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.cruxcoach.android.R

/** Everything a DM's screen can ask for besides a room's. Each does nothing by default (design previews, tests). */
data class DmActions(
    val onMenu: (Boolean) -> Unit = {},
    val onHonesty: (Boolean) -> Unit = {},
    /** Out of the list (kind:41012) until someone writes. */
    val onHide: () -> Unit = {},
    val onAskLeave: () -> Unit = {},
    val onCancelLeave: () -> Unit = {},
    val onLeave: () -> Unit = {},
    /** "Hide person" on the stranger line. */
    val onHidePerson: (String) -> Unit = {},
    /** "Add person": the picker. */
    val onAdd: () -> Unit = {},
    val picker: PickerActions = PickerActions(),
)

/** A DM's name: its people, never "#"; "Direct message" when nobody else is left. */
@Composable
internal fun dmTitle(look: DmLook): String = look.title.ifEmpty { stringResource(R.string.community_dm_untitled) }

/**
 * Under a DM's title, always: "Server can read" with an open lock (a tap says what that means);
 * a group DM also shows how many are in it.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DmChips(info: DmInfo, members: Int?, onHonesty: () -> Unit) {
    FlowRow(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 6.dp).testTag("community_room_chips"),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        val reads = stringResource(R.string.community_dm_server_reads)
        HeaderChip(Icons.Outlined.LockOpen, reads, reads, onHonesty, "community_dm_server_reads", caution = true)
        if (info.look.group && members != null) {
            HeaderChip(Icons.Outlined.Group, members.toString(), pluralStringResource(R.plurals.community_room_members, members, members), onHonesty, "community_chip_members")
        }
    }
}

/**
 * The DM's menu in the app bar: Hide (for the user, until someone writes), and for a group "Add
 * person" (while there is room) and Leave.
 */
@Composable
internal fun DmMenuButton(info: DmInfo, actions: DmActions) {
    Box {
        IconButton(onClick = { actions.onMenu(true) }, enabled = !info.busy, modifier = Modifier.testTag("community_dm_menu_button")) {
            Icon(Icons.Outlined.MoreVert, stringResource(R.string.community_list_options))
        }
        DropdownMenu(expanded = info.menuOpen, onDismissRequest = { actions.onMenu(false) }, modifier = Modifier.testTag("community_dm_menu")) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.community_dm_hide)) },
                leadingIcon = { Icon(Icons.Outlined.VisibilityOff, null) },
                onClick = actions.onHide,
                modifier = Modifier.testTag("community_dm_menu_hide"),
            )
            if (info.canAdd) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.community_dm_add)) },
                    leadingIcon = { Icon(Icons.Outlined.PersonAdd, null) },
                    onClick = actions.onAdd,
                    modifier = Modifier.testTag("community_dm_menu_add"),
                )
            }
            if (info.look.group) {
                HorizontalDivider()
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.community_list_leave), color = MaterialTheme.colorScheme.error) },
                    leadingIcon = { Icon(Icons.AutoMirrored.Outlined.Logout, null, tint = MaterialTheme.colorScheme.error) },
                    onClick = actions.onAskLeave,
                    modifier = Modifier.testTag("community_dm_menu_leave"),
                )
            }
        }
    }
}

/**
 * On top of a DM someone opened and the user never wrote in: who it is, "Hide" (this DM) and
 * "Hide person" (everywhere on this phone). No accept or decline: the relay has none.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun StrangerLine(pubkey: String, people: RoomPeople, me: String, busy: Boolean, actions: DmActions) {
    Surface(color = MaterialTheme.colorScheme.surfaceVariant, modifier = Modifier.fillMaxWidth().testTag("community_dm_stranger")) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Avatar(pubkey, people)
                Text(
                    authorName(pubkey, people, me),
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                NewChip()
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                StrangerButton(Icons.Outlined.VisibilityOff, stringResource(R.string.community_dm_hide), enabled = !busy, tag = "community_dm_stranger_hide", onClick = actions.onHide)
                StrangerButton(Icons.Outlined.PersonOff, stringResource(R.string.community_client_action_hide), enabled = true, tag = "community_dm_stranger_hide_person") {
                    actions.onHidePerson(pubkey)
                }
            }
        }
    }
}

/** A button of the stranger line; at large font sizes without its symbol, so "Person ausblenden" fits at 320 dp. */
@Composable
private fun StrangerButton(icon: ImageVector, label: String, enabled: Boolean, tag: String, onClick: () -> Unit) {
    val large = LocalDensity.current.fontScale > COMPACT_FONT_SCALE
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        contentPadding = if (large) PaddingValues(horizontal = 16.dp, vertical = 8.dp) else ButtonDefaults.ContentPadding,
        modifier = Modifier.testTag(tag),
    ) {
        if (!large) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
        }
        Text(label, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

/** The sheets and dialogs of a DM's screen: what "Server can read" means, the leave question, the picker. */
@Composable
internal fun DmOverlays(info: DmInfo, actions: DmActions) {
    if (info.honestyOpen) HonestySheet(onDismiss = { actions.onHonesty(false) })
    if (info.confirmLeave) {
        AlertDialog(
            onDismissRequest = actions.onCancelLeave,
            title = { Text(stringResource(R.string.community_dm_leave_title, dmTitle(info.look))) },
            text = { Text(stringResource(R.string.community_list_leave_private)) },
            confirmButton = {
                TextButton(onClick = actions.onLeave, modifier = Modifier.testTag("community_leave_confirm")) {
                    Text(stringResource(R.string.community_list_leave), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = actions.onCancelLeave) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
    info.picker?.let { PeoplePickerSheet(it, actions.picker) }
}

/** Three lines: not end-to-end encrypted, the operator can read it, attachments open for any member with the link. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun HonestySheet(onDismiss: () -> Unit) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        modifier = Modifier.testTag("community_dm_honesty"),
    ) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 24.dp, end = 24.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                stringResource(R.string.community_dm_server_reads),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.semantics { heading() },
            )
            HonestyLine(Icons.Outlined.LockOpen, stringResource(R.string.community_dm_honesty_e2e))
            HonestyLine(Icons.Outlined.Dns, stringResource(R.string.community_dm_honesty_operator))
            HonestyLine(Icons.Outlined.AttachFile, stringResource(R.string.community_dm_honesty_links))
        }
    }
}

@Composable
private fun HonestyLine(icon: ImageVector, text: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(22.dp))
        Text(text, style = MaterialTheme.typography.bodyLarge)
    }
}

/** The DM screen's callbacks into [controls]. */
internal fun dmActions(controls: DmControls): DmActions = DmActions(
    onMenu = controls::setMenu,
    onHonesty = controls::setHonesty,
    onHide = controls::hide,
    onAskLeave = controls::askLeave,
    onCancelLeave = controls::cancelLeave,
    onLeave = controls::leave,
    onHidePerson = controls::hidePerson,
    onAdd = controls::startAdd,
    picker = PickerActions(controls::pickerQuery, controls::togglePick, controls::addPicked, controls::closePicker),
)

/**
 * What a room screen does on its own after a DM action: goes to a DM opened from here ([onOpen]),
 * back once the DM was hidden or left ([gone]), and says in one line why an action did not work.
 */
@Composable
internal fun DmEffects(controls: DmControls, gone: Boolean, snackbar: SnackbarHostState, onBack: () -> Unit, onOpen: (String) -> Unit) {
    val opened by controls.opened.collectAsStateWithLifecycle()
    opened?.let { id ->
        LaunchedEffect(id) {
            controls.openedShown()
            onOpen(id)
        }
    }
    if (gone) LaunchedEffect(Unit) { onBack() }
    val failure by controls.failure.collectAsStateWithLifecycle()
    ActionFeedbackEffect(failure?.let { ActionFeedback.Failed(it) }, snackbar, controls::clearError)
}
