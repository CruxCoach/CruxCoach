package com.cruxcoach.android.communityclient

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material.icons.automirrored.outlined.Login
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.Forum
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Tag
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.cruxcoach.android.R
import com.cruxcoach.android.ui.common.AlertDialog
import com.cruxcoach.android.ui.common.InfoButton

/** What the start screen and the rules sheet do; the defaults do nothing (design review). */
internal class StartActions(
    val onBack: () -> Unit = {},
    val onJoin: () -> Unit = {},
    val onRetry: () -> Unit = {},
    val onAccept: (Boolean) -> Unit = {},
    val onCloseRules: () -> Unit = {},
    val onConnectAsMember: () -> Unit = {},
    val onImport: (String, String?) -> Unit = { _, _ -> },
    val onClearImportError: () -> Unit = {},
    val onTryEarlier: () -> Unit = {},
    val onUseAccount: (CommunityAccountMode) -> Unit = {},
    /** "Already a member?" with the account in Amber. */
    val onConnectWithAmber: () -> Unit = {},
    /** To the place where CruxCoach connects with Amber; null where Amber is not installed. */
    val onSetUpAmber: (() -> Unit)? = null,
)

/**
 * Start, not a member yet: three symbol points, the one consent that must stay visible right at
 * the button, "Join" and "Already a member?". Those three stay at the bottom, always on screen;
 * the rest scrolls above them. Where CruxCoach signs with Amber, two chips there choose the account
 * both buttons use; the one in Amber joins after one more question, as it links the public profile.
 * The facts behind joining are at the info button. Nothing is sent before a tap. Problems of the join pass show as one line with their fix; the rules open as a
 * sheet ([RulesSheet]).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CommunityStartScreen(state: CommunityHomeState, actions: StartActions, rulesExpanded: Boolean = false) {
    var importing by rememberSaveable { mutableStateOf(false) }
    var confirming by rememberSaveable { mutableStateOf(false) }
    val withIdentity = state.mode == CommunityAccountMode.APP_IDENTITY
    val onJoin: () -> Unit = { if (withIdentity) confirming = true else actions.onJoin() }
    // This device's key first (it may be the member); if the relay does not know it, the
    // "not a member" line offers the Buzz key and earlier keys.
    val onAlreadyMember: () -> Unit = {
        if (state.canConnect && !state.notMember) actions.onConnectAsMember() else { importing = true }
    }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.community_client_title)) },
                navigationIcon = {
                    IconButton(onClick = actions.onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.action_back)) }
                },
                actions = { InfoButton(stringResource(R.string.community_start_info_title), stringResource(R.string.community_start_info)) },
            )
        },
        bottomBar = { JoinBottomBar(state, onJoin = onJoin, onAlreadyMember = onAlreadyMember, onUseAccount = actions.onUseAccount) },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 24.dp)
                .testTag("community_start"),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            Box(
                Modifier.size(88.dp).background(MaterialTheme.colorScheme.primaryContainer, CircleShape).align(Alignment.CenterHorizontally),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Outlined.Groups, null, tint = MaterialTheme.colorScheme.onPrimaryContainer, modifier = Modifier.size(48.dp))
            }
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                PointRow(Icons.Outlined.Tag, stringResource(R.string.community_start_point_read))
                PointRow(Icons.Outlined.Forum, stringResource(R.string.community_start_point_talk))
                PointRow(Icons.AutoMirrored.Outlined.HelpOutline, stringResource(R.string.community_start_point_ask))
            }
            StartLines(state, actions, onImport = { importing = true }, onJoin = onJoin)
        }
    }
    state.rules?.let { step ->
        RulesSheet(step, state.waitSeconds, actions.onAccept, actions.onRetry, actions.onCloseRules, startExpanded = rulesExpanded)
    }
    if (confirming) {
        JoinWithIdentityDialog(state.amber, onJoin = { confirming = false; actions.onJoin() }, onDismiss = { confirming = false })
    }
    if (importing) {
        // The member may be the account in Amber: that needs no key here.
        val amber = when {
            withIdentity -> null
            state.amber -> stringResource(R.string.community_start_with_amber) to actions.onConnectWithAmber
            else -> actions.onSetUpAmber?.let { stringResource(R.string.account_amber_connect) to it }
        }
        ImportAccountDialog(
            edit = state.account,
            onImport = actions.onImport,
            onClearError = actions.onClearImportError,
            onDismiss = { importing = false; actions.onClearImportError() },
            amber = amber?.first,
            onAmber = { importing = false; actions.onClearImportError(); amber?.second?.invoke() },
        )
    }
}

/** Joining with the CruxCoach identity ([amber]: the account in Amber) links the public profile: asked once more. */
@Composable
private fun JoinWithIdentityDialog(amber: Boolean, onJoin: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(if (amber) R.string.community_start_join_amber_title else R.string.community_start_join_identity_title)) },
        text = { Text(stringResource(R.string.community_start_join_identity_body)) },
        confirmButton = {
            Button(onClick = onJoin, modifier = Modifier.testTag("community_join_identity")) { Text(stringResource(R.string.community_client_join)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

/**
 * The lines above the buttons: an invite link waiting and the key just brought in (as chips), the
 * relay's "not a member", a join problem.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StartLines(state: CommunityHomeState, actions: StartActions, onImport: () -> Unit, onJoin: () -> Unit) {
    val imported = state.account.importedKey
    if (state.hasInvite || imported != null) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (state.hasInvite) StateChip(Icons.Outlined.Link, stringResource(R.string.community_start_invite_chip), MaterialTheme.colorScheme.primary)
            if (imported != null) ImportedKeyChip(imported)
        }
    }
    if (state.notMember) {
        // The member may be the key from the Buzz app, or (after the app key changed) an earlier one.
        // The CruxCoach identity is the user's own choice: it joins.
        val earlier = state.earlierKeys > 0 && state.mode == CommunityAccountMode.OWN && !state.ownIsMember
        StatusLine(
            stringResource(R.string.community_start_not_member),
            if (state.mode == CommunityAccountMode.APP_IDENTITY) {
                LineFix(stringResource(R.string.community_client_join), Icons.AutoMirrored.Outlined.Login, onJoin, enabled = !state.busy && state.waitSeconds == 0)
            } else {
                LineFix(stringResource(R.string.community_account_member_import), Icons.Outlined.ContentPaste, onImport)
            },
            tag = "community_not_member",
            also = if (earlier) LineFix(stringResource(R.string.community_account_try_earlier), Icons.Outlined.Key, actions.onTryEarlier) else null,
        )
    }
    state.problem?.let { problem ->
        StatusLine(
            joinProblemText(problem),
            joinFix(problem, state.waitSeconds, actions.onRetry),
            tag = "community_join_problem",
            detail = joinProblemDetail(problem, state.waitSeconds),
        )
    }
}

/** The button that fixes a join problem; none for changed rules (the sheet's "Accept" is the fix). */
@Composable
internal fun joinFix(problem: JoinProblem, waitSeconds: Int, onRetry: () -> Unit): LineFix? = when (problem) {
    JoinProblem.POLICY_CHANGED -> null
    JoinProblem.INVALID -> LineFix(stringResource(R.string.community_client_join), Icons.AutoMirrored.Outlined.Login, onRetry)
    else -> LineFix(stringResource(R.string.community_list_retry), Icons.Outlined.Refresh, onRetry, enabled = waitSeconds == 0)
}

/**
 * The key the user just brought in ("Already a member?"), as the short npub the account screen
 * shows: which key the "not a member" line below is about. Label and key side by side; at a large
 * font the key goes below the label, and where it is still too wide it takes a second line
 * rather than being cut: its start and its end, which people compare with the Buzz app, stay.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ImportedKeyChip(pubkey: String) {
    Row(
        Modifier.background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(16.dp)).padding(horizontal = 10.dp, vertical = 4.dp)
            .semantics(mergeDescendants = true) {}.testTag("community_key_imported"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(Icons.Outlined.CheckCircle, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(16.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            val style = MaterialTheme.typography.labelLarge
            val color = MaterialTheme.colorScheme.onSurfaceVariant
            Text(stringResource(R.string.community_start_key_imported), style = style, color = color)
            Text(shortNpubOf(pubkey), style = style, color = color, maxLines = 2)
        }
    }
}

/**
 * The bar at the bottom, above the navigation bar: the consent line right at the buttons, the
 * account they use where there is a choice, then "Join" and "Already a member?" side by side (one below the other where they do not fit). After
 * "Already a member" in the bug-report hint the second comes first.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun JoinBottomBar(
    state: CommunityHomeState,
    onJoin: () -> Unit,
    onAlreadyMember: () -> Unit,
    onUseAccount: (CommunityAccountMode) -> Unit,
) {
    Surface(tonalElevation = 2.dp) {
        Column(
            Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 16.dp, vertical = 12.dp).testTag("community_start_bar"),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FactLine(Icons.Outlined.Visibility, stringResource(R.string.community_start_visible))
            if (state.choosesAccount) AccountChoice(state, onUseAccount)
            val joinLabel = stringResource(R.string.community_client_join)
            val memberLabel = stringResource(R.string.community_client_already_member)
            val waiting = state.busy || state.waitSeconds > 0
            FlowRow(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                if (state.memberFirst) {
                    Button(onClick = onAlreadyMember, modifier = Modifier.testTag("community_already_member")) { Text(memberLabel) }
                    TextButton(onClick = onJoin, enabled = !waiting, modifier = Modifier.testTag("community_join")) { Text(joinLabel) }
                } else {
                    Button(onClick = onJoin, enabled = !waiting, modifier = Modifier.testTag("community_join")) {
                        if (state.busy) {
                            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = LocalContentColor.current)
                        }
                        Text(joinLabel, modifier = Modifier.padding(start = if (state.busy) 8.dp else 0.dp))
                    }
                    TextButton(onClick = onAlreadyMember, modifier = Modifier.testTag("community_already_member")) { Text(memberLabel) }
                }
            }
        }
    }
}

/** The account to join with: the community's own one, or the CruxCoach identity (named after Amber where that signs). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AccountChoice(state: CommunityHomeState, onUse: (CommunityAccountMode) -> Unit) {
    val identity = if (state.amber) R.string.community_start_with_amber else R.string.community_start_account_identity
    FlowRow(Modifier.selectableGroup().testTag("community_start_account"), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for ((mode, label) in listOf(CommunityAccountMode.OWN to R.string.community_start_account_own, CommunityAccountMode.APP_IDENTITY to identity)) {
            val selected = state.mode == mode
            FilterChip(
                selected = selected,
                onClick = { onUse(mode) },
                enabled = !state.busy,
                label = { Text(stringResource(label)) },
                leadingIcon = if (selected) { { Icon(Icons.Outlined.Check, null, Modifier.size(18.dp)) } } else null,
                modifier = Modifier.testTag("community_start_account_${mode.name}"),
            )
        }
    }
}

/** A symbol and a line of plain text, for a fact that must stay visible. */
@Composable
private fun FactLine(icon: ImageVector, text: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 2.dp).size(18.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.testTag("community_start_visible"))
    }
}
