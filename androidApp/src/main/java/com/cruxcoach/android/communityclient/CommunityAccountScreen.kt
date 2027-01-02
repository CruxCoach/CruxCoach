package com.cruxcoach.android.communityclient

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.Logout
import androidx.compose.material.icons.outlined.AdminPanelSettings
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.PhonelinkErase
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.cruxcoach.android.R
import com.cruxcoach.android.ui.common.AlertDialog
import com.cruxcoach.android.ui.common.InfoButton
import com.cruxcoach.communityclient.MAX_DISPLAY_NAME_LENGTH

/** What the account screen does; the defaults do nothing (design review). */
internal class AccountActions(
    val onBack: () -> Unit = {},
    val onShown: () -> Unit = {},
    val onSaveName: (String) -> Unit = {},
    val onClearNameError: () -> Unit = {},
    val onRemove: () -> Unit = {},
    val onLeave: () -> Unit = {},
    val onShowPerson: (String) -> Unit = {},
    val keys: AccountKeyActions = AccountKeyActions({}, {}, {}, {}),
    val notify: NotifyActions = NotifyActions(),
)

/** The confirmation open on the account screen. */
internal enum class AccountConfirm { REMOVE, LEAVE }

/**
 * Account (screen 10): the nickname, notifications (a switch), "Remove from device" (this phone only), "Leave community"
 * (on the server, then this phone) and, folded under "Advanced", the community key: who signs,
 * its backup, the identity choice, and the people hidden on this device. Each of the two ways out
 * has one honest confirmation. The owner cannot leave (the relay refuses), so it is not offered.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CommunityAccountScreen(
    state: CommunityAccountState,
    actions: AccountActions,
    startAdvanced: Boolean = false,
    startConfirm: AccountConfirm? = null,
) {
    var advanced by rememberSaveable { mutableStateOf(startAdvanced) }
    var confirm by rememberSaveable { mutableStateOf(startConfirm) }
    LaunchedEffect(Unit) { actions.onShown() }
    // "Not backed up" sits next to the backup button, under "Advanced": folded, nobody would see it.
    LaunchedEffect(state.notBackedUp) { if (state.notBackedUp) advanced = true }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.community_account_section)) },
                navigationIcon = {
                    IconButton(onClick = actions.onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.action_back)) }
                },
                actions = {
                    // Which signatures to allow for good in Amber, and which not.
                    if (state.usesAmber) InfoButton(stringResource(R.string.community_client_amber_title), stringResource(R.string.community_client_amber_body))
                },
            )
        },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(vertical = 8.dp)
                .testTag("community_account_pane"),
        ) {
            NameHeader(state, actions)
            HorizontalDivider(Modifier.padding(vertical = 8.dp))
            CommunityNotifyRow(state.notify, actions.notify)
            HorizontalDivider(Modifier.padding(vertical = 8.dp))
            ActionRow(Icons.Outlined.PhonelinkErase, stringResource(R.string.community_account_remove), tag = "community_account_remove") {
                confirm = AccountConfirm.REMOVE
            }
            if (state.canLeave) {
                ActionRow(
                    Icons.AutoMirrored.Outlined.Logout,
                    stringResource(R.string.community_account_leave),
                    color = MaterialTheme.colorScheme.error,
                    busy = state.leaving,
                    tag = "community_account_leave",
                ) { if (!state.leaving) confirm = AccountConfirm.LEAVE }
            }
            state.leaveProblem?.let { problem ->
                StatusLine(
                    stringResource(R.string.community_account_leave_failed, leaveProblemText(problem)),
                    LineFix(stringResource(R.string.community_list_retry), Icons.Outlined.Refresh, actions.onLeave, enabled = !state.leaving),
                    modifier = Modifier.padding(start = 16.dp, end = 8.dp),
                    tag = "community_leave_problem",
                )
            }
            HorizontalDivider(Modifier.padding(vertical = 8.dp))
            ActionRow(
                if (advanced) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                stringResource(R.string.community_account_advanced),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                tag = "community_account_advanced",
            ) { advanced = !advanced }
            if (advanced) {
                Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    IdentityRow(state)
                    AccountSection(state.mode, state.hasOwnKey, state.notBackedUp, edit = state.account, actions = actions.keys)
                    HiddenPeopleRow(state.hidden, state.profiles, actions.onShowPerson)
                }
            }
        }
    }
    when (confirm) {
        AccountConfirm.REMOVE -> ConfirmDialog(
            title = stringResource(R.string.community_account_remove_title),
            lines = listOfNotNull(
                stringResource(R.string.community_account_remove_body) to false,
                if (state.keyComesBack) null else (stringResource(R.string.community_account_remove_key_lost) to true),
            ),
            confirmLabel = stringResource(R.string.community_account_remove_confirm),
            onConfirm = { confirm = null; actions.onRemove() },
            onDismiss = { confirm = null },
        )
        AccountConfirm.LEAVE -> ConfirmDialog(
            title = stringResource(R.string.community_account_leave_title),
            lines = listOfNotNull(
                stringResource(R.string.community_account_leave_body) to false,
                if (state.isAdmin) (stringResource(R.string.community_account_leave_admin) to false) else null,
                // Leaving removes the keys from this device as well.
                if (state.keyComesBack) null else (stringResource(R.string.community_account_remove_key_lost) to true),
            ),
            confirmLabel = stringResource(R.string.community_account_leave_confirm),
            onConfirm = { confirm = null; actions.onLeave() },
            onDismiss = { confirm = null },
        )
        null -> Unit
    }
}

/** Initials, the nickname (or that there is none), the role chip for owners and admins, "Change". */
@Composable
private fun NameHeader(state: CommunityAccountState, actions: AccountActions) {
    var editing by rememberSaveable { mutableStateOf(false) }
    var openedAt by rememberSaveable { mutableStateOf(0) }
    var text by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(state.name.savedCount) { if (editing && state.name.savedCount != openedAt) editing = false }
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        InitialsAvatar(state.pubkey, state.myName)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                state.myName ?: stringResource(R.string.community_name_none),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = if (state.myName != null) FontWeight.SemiBold else null,
                color = if (state.myName != null) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("community_account_name"),
            )
            when (state.role) {
                CommunityAccountState.ROLE_OWNER -> StateChip(Icons.Outlined.Shield, stringResource(R.string.community_chip_owner), MaterialTheme.colorScheme.primary)
                CommunityAccountState.ROLE_ADMIN -> StateChip(Icons.Outlined.AdminPanelSettings, stringResource(R.string.community_chip_admin), MaterialTheme.colorScheme.primary)
            }
        }
        val change = stringResource(R.string.community_client_name_change)
        val onChange = {
            text = state.myName.orEmpty().take(MAX_DISPLAY_NAME_LENGTH)
            openedAt = state.name.savedCount
            actions.onClearNameError()
            editing = true
        }
        // With large fonts the word would squeeze name and role into a sliver; the pencil keeps them readable.
        if (LocalDensity.current.fontScale > COMPACT_FONT_SCALE) {
            IconButton(onClick = onChange, modifier = Modifier.testTag("community_name_change")) {
                Icon(Icons.Outlined.Edit, contentDescription = change)
            }
        } else {
            TextButton(onClick = onChange, modifier = Modifier.testTag("community_name_change")) { Text(change) }
        }
    }
    if (editing) {
        AlertDialog(
            onDismissRequest = { if (!state.name.saving) editing = false },
            title = { Text(stringResource(R.string.community_name_title)) },
            text = { NameField(text, onChange = { text = it }, error = state.name.error) },
            confirmButton = {
                TextButton(
                    onClick = { actions.onSaveName(text) },
                    enabled = text.isNotBlank() && !state.name.saving && text.trim() != state.myName,
                ) { Text(stringResource(R.string.action_save)) }
            },
            dismissButton = {
                TextButton(onClick = { editing = false }, enabled = !state.name.saving) { Text(stringResource(R.string.action_cancel)) }
            },
        )
    }
}

/** A full-width row: symbol and word, the whole row is the button. */
@Composable
private fun ActionRow(
    icon: ImageVector,
    text: String,
    color: Color = MaterialTheme.colorScheme.onSurface,
    busy: Boolean = false,
    tag: String,
    onClick: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 8.dp).testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Icon(icon, null, tint = color, modifier = Modifier.size(24.dp))
        Text(text, style = MaterialTheme.typography.bodyLarge, color = color, modifier = Modifier.weight(1f))
        if (busy) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
    }
}

/** A confirmation: its lines (an error-coloured one for a loss that cannot be undone), "Cancel" and the action. */
@Composable
private fun ConfirmDialog(title: String, lines: List<Pair<String, Boolean>>, confirmLabel: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                lines.forEach { (line, warning) ->
                    Text(
                        line,
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (warning) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                        fontWeight = if (warning) FontWeight.SemiBold else null,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onConfirm, modifier = Modifier.testTag("community_confirm")) {
                Text(confirmLabel, color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

/** Who signs, as a short npub the user can copy and give to a community admin. */
@Composable
private fun IdentityRow(state: CommunityAccountState) {
    val clipboard = LocalClipboardManager.current
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            when {
                state.mode == CommunityAccountMode.APP_IDENTITY -> stringResource(
                    if (state.usesAmber) R.string.community_client_identity_amber else R.string.community_client_identity_local,
                    shortNpub(state.npub),
                )
                state.npub.isEmpty() -> stringResource(R.string.community_client_identity_new)
                else -> stringResource(R.string.community_client_identity_own, shortNpub(state.npub))
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        if (state.npub.isNotEmpty()) {
            TextButton(onClick = { clipboard.setText(AnnotatedString(state.npub)) }, modifier = Modifier.testTag("community_copy_npub")) {
                Text(stringResource(R.string.community_client_copy_key))
            }
        }
    }
}

@Composable
private fun leaveProblemText(problem: LeaveProblem): String = stringResource(
    when (problem) {
        LeaveProblem.OFFLINE -> R.string.community_list_reason_network
        LeaveProblem.RATE_LIMITED -> R.string.community_list_reason_rate_limited
        LeaveProblem.SIGN_REFUSED -> R.string.community_list_reason_sign_refused
        LeaveProblem.SIGN_NO_ANSWER -> R.string.community_list_reason_sign_no_answer
        LeaveProblem.REFUSED -> R.string.community_list_reason_refused
    },
)
