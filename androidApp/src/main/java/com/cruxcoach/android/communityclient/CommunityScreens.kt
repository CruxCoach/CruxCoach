package com.cruxcoach.android.communityclient

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.cruxcoach.android.R
import com.cruxcoach.android.ui.common.InfoButton
import com.cruxcoach.android.ui.theme.OrangeAccent
import com.cruxcoach.communityclient.CommunityMessage
import com.cruxcoach.communityclient.CommunityProfile
import com.cruxcoach.communityclient.ForumView
import com.cruxcoach.communityclient.MAX_DISPLAY_NAME_LENGTH
import com.cruxcoach.communityclient.SessionState
import com.halilibo.richtext.ui.material3.RichText
import kotlinx.coroutines.delay

// ── Home: turn on, join, room list ──────────────────────────────────────────

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CommunityHomeScreen(
    onNavigateBack: () -> Unit,
    onOpenRoom: (channelId: String, type: String) -> Unit,
    initialInvite: String? = null,
    viewModel: CommunityHomeViewModel = hiltViewModel(),
    listViewModel: CommunityListViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    ClearCopiedKeyOnFocus()
    LaunchedEffect(initialInvite, state.enabled, state.joined) {
        if (initialInvite != null && state.enabled && !state.joined) viewModel.useInvite(initialInvite)
    }
    val showList = state.enabled && state.joined && state.session !is SessionState.NotMember && !state.askName
    // The account (name, key, switch) opens from the end of the list, in place of the list.
    var accountOpen by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(showList) { if (!showList) accountOpen = false }
    BackHandler(enabled = accountOpen) { accountOpen = false }
    if (showList && !accountOpen) {
        val list by listViewModel.state.collectAsStateWithLifecycle()
        CommunityListScreen(
            state = list,
            actions = rememberListActions(listViewModel, onOpenRoom, onOpenAccount = { accountOpen = true }),
            onNavigateBack = onNavigateBack,
        )
        return
    }
    val inAccount = showList && accountOpen
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(if (inAccount) R.string.community_account_section else R.string.community_client_title)) },
                navigationIcon = {
                    IconButton(onClick = { if (inAccount) accountOpen = false else onNavigateBack() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.action_back))
                    }
                },
            )
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            when {
                !state.enabled -> IntroPane(state, onTurnOn = { viewModel.setEnabled(true) })
                !state.joined -> JoinPane(state, viewModel)
                state.session is SessionState.NotMember -> NotMemberPane(
                    onUseInvite = viewModel::forgetCommunity,
                    onTryEarlier = viewModel::useEarlierAccount.takeIf {
                        state.earlierKeys > 0 && state.mode == CommunityAccountMode.OWN && !state.ownIsMember
                    },
                )
                state.askName -> NamePane(
                    state.myName,
                    state.name,
                    onShown = viewModel::loadSuggestion,
                    onSave = viewModel::saveName,
                    onSkip = viewModel::skipName,
                )
                else -> AccountPane(state, viewModel)
            }
        }
    }
}

@Composable
private fun IntroPane(state: CommunityHomeState, onTurnOn: () -> Unit) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(stringResource(R.string.community_client_intro_title), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, modifier = Modifier.semantics { heading() })
        Text(stringResource(R.string.community_client_intro_body), style = MaterialTheme.typography.bodyMedium)
        InfoCard {
            Text(stringResource(R.string.community_client_intro_preview), style = MaterialTheme.typography.bodyMedium)
            IdentityRow(state)
        }
        Button(onClick = onTurnOn, modifier = Modifier.fillMaxWidth().testTag("community_turn_on")) {
            Text(stringResource(R.string.community_client_turn_on))
        }
    }
}

@Composable
private fun JoinPane(state: CommunityHomeState, viewModel: CommunityHomeViewModel) {
    when (val step = state.join) {
        is JoinStep.EnterInvite -> EnterInvitePane(step, state, viewModel)
        JoinStep.LoadingRules, JoinStep.Joining -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        is JoinStep.Rules -> RulesPane(step, onAccept = viewModel::acceptAndJoin, onCancel = viewModel::backToInvite)
    }
}

@Composable
private fun EnterInvitePane(step: JoinStep.EnterInvite, identity: CommunityHomeState, viewModel: CommunityHomeViewModel) {
    val onUse: (String) -> Unit = viewModel::useInvite
    var link by rememberSaveable { mutableStateOf("") }
    val clipboard = LocalClipboardManager.current
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(stringResource(R.string.community_client_join_title), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, modifier = Modifier.semantics { heading() })
        Text(stringResource(R.string.community_client_join_body), style = MaterialTheme.typography.bodyMedium)
        IdentityRow(identity)
        OutlinedTextField(
            value = link,
            onValueChange = { link = it },
            label = { Text(stringResource(R.string.community_client_invite_link)) },
            isError = step.error != null,
            supportingText = step.error?.let { { Text(joinErrorText(it)) } },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().testTag("community_invite_field"),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { clipboard.getText()?.text?.let { link = it.trim() } }) {
                Text(stringResource(R.string.community_client_paste))
            }
            Button(onClick = { onUse(link) }, enabled = link.isNotBlank(), modifier = Modifier.testTag("community_invite_continue")) {
                Text(stringResource(R.string.community_client_continue))
            }
        }
        HorizontalDivider(Modifier.padding(vertical = 8.dp))
        AlreadyMemberRow(identity, viewModel)
        AccountSection(identity, viewModel)
    }
}

@Composable
private fun RulesPane(step: JoinStep.Rules, onAccept: (Boolean) -> Unit, onCancel: () -> Unit) {
    var ageConfirmed by rememberSaveable { mutableStateOf(false) }
    val policy = step.policy
    // Accepting needs the rules on screen: the text appears a moment after its card.
    // A text that renders to nothing must not block joining, hence the fallback.
    val texts = listOfNotNull(policy?.termsMarkdown, policy?.privacyMarkdown).filter { it.isNotBlank() }
    var shown by remember(step) { mutableStateOf(emptySet<String>()) }
    var waitedLongEnough by remember(step) { mutableStateOf(false) }
    LaunchedEffect(step) { delay(RULES_RENDER_FALLBACK_MS); waitedLongEnough = true }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(stringResource(R.string.community_client_rules_title, step.invite.endpoint.host), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, modifier = Modifier.semantics { heading() })
        if (policy == null) {
            Text(stringResource(R.string.community_client_rules_none), style = MaterialTheme.typography.bodyMedium)
        } else {
            policy.termsMarkdown?.let { terms -> MarkdownCard(stringResource(R.string.community_client_rules_terms), terms) { shown = shown + terms } }
            policy.privacyMarkdown?.let { privacy -> MarkdownCard(stringResource(R.string.community_client_rules_privacy), privacy) { shown = shown + privacy } }
            if (policy.ageAttestationRequired) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clickable { ageConfirmed = !ageConfirmed }) {
                    Checkbox(checked = ageConfirmed, onCheckedChange = { ageConfirmed = it })
                    Text(stringResource(R.string.community_client_rules_age), style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
        step.error?.let { Text(joinErrorText(it), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
        Button(
            onClick = { onAccept(ageConfirmed) },
            enabled = (policy?.ageAttestationRequired != true || ageConfirmed) && (shown.containsAll(texts) || waitedLongEnough),
            modifier = Modifier.fillMaxWidth().testTag("community_accept_join"),
        ) { Text(stringResource(if (policy == null) R.string.community_client_join else R.string.community_client_accept_join)) }
        TextButton(onClick = onCancel, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.action_cancel)) }
    }
}

/**
 * Right after joining: the name people see. Prefilled from the name the user already has
 * here, else from their public profile, never from fields saved only on this device.
 */
@Composable
private fun NamePane(myName: String?, name: NameEdit, onShown: () -> Unit, onSave: (String) -> Unit, onSkip: () -> Unit) {
    var text by rememberSaveable { mutableStateOf("") }
    // The prefill last put into the field; while the text still equals it, the user has not typed.
    var applied by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(Unit) { onShown() }
    // Both arrive in the background, the public name often first; the name here wins when it comes.
    val prefill = (myName?.takeIf { it.isNotBlank() } ?: name.suggested).take(MAX_DISPLAY_NAME_LENGTH)
    LaunchedEffect(prefill) {
        if (prefill.isNotBlank() && text == applied) {
            text = prefill
            applied = prefill
        }
    }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(stringResource(R.string.community_client_name_title), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, modifier = Modifier.semantics { heading() })
        Text(stringResource(R.string.community_client_name_body), style = MaterialTheme.typography.bodyMedium)
        NameField(text, onChange = { text = it }, error = name.error, fromProfile = myName == null && name.suggested.isNotBlank() && text == name.suggested)
        Button(
            onClick = { onSave(text) },
            enabled = text.isNotBlank() && !name.saving,
            modifier = Modifier.fillMaxWidth().testTag("community_name_save"),
        ) { Text(stringResource(R.string.community_client_name_save)) }
        TextButton(onClick = onSkip, enabled = !name.saving, modifier = Modifier.fillMaxWidth().testTag("community_name_skip")) {
            Text(stringResource(R.string.community_client_name_skip))
        }
    }
}

@Composable
private fun NameField(text: String, onChange: (String) -> Unit, error: PublishError?, fromProfile: Boolean) {
    OutlinedTextField(
        value = text,
        onValueChange = { if (it.length <= MAX_DISPLAY_NAME_LENGTH) onChange(it) },
        label = { Text(stringResource(R.string.community_client_name_label)) },
        singleLine = true,
        isError = error != null,
        supportingText = when {
            error != null -> { { Text(stringResource(R.string.community_client_name_failed, publishErrorText(error))) } }
            fromProfile -> { { Text(stringResource(R.string.community_client_name_from_profile)) } }
            else -> null
        },
        modifier = Modifier.fillMaxWidth().testTag("community_name_field"),
    )
}

/** The user's name on the community, with a dialog to change it. */
@Composable
private fun NameRow(
    myName: String?,
    name: NameEdit,
    onLoadSuggestion: () -> Unit,
    onSave: (String) -> Unit,
    onClearError: () -> Unit,
) {
    var editing by rememberSaveable { mutableStateOf(false) }
    var openedAt by rememberSaveable { mutableStateOf(0) }
    var text by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(name.savedCount) { if (editing && name.savedCount != openedAt) editing = false }
    // Without a name here the dialog suggests the public one, which may arrive after it opened.
    LaunchedEffect(name.suggested) { if (editing && myName == null && text.isEmpty()) text = name.suggested }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            myName?.let { stringResource(R.string.community_client_name_row, it) } ?: stringResource(R.string.community_client_name_none),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        TextButton(
            onClick = {
                // A longer name set in a Buzz app would not be editable in the capped field.
                text = (myName ?: name.suggested).take(MAX_DISPLAY_NAME_LENGTH)
                openedAt = name.savedCount
                onClearError()
                if (myName == null) onLoadSuggestion()
                editing = true
            },
            modifier = Modifier.testTag("community_name_change"),
        ) { Text(stringResource(R.string.community_client_name_change)) }
    }
    if (editing) {
        AlertDialog(
            onDismissRequest = { if (!name.saving) editing = false },
            title = { Text(stringResource(R.string.community_client_name_title)) },
            text = { NameField(text, onChange = { text = it }, error = name.error, fromProfile = false) },
            confirmButton = {
                TextButton(onClick = { onSave(text) }, enabled = text.isNotBlank() && !name.saving && text.trim() != myName) {
                    Text(stringResource(R.string.action_save))
                }
            },
            dismissButton = {
                TextButton(onClick = { editing = false }, enabled = !name.saving) { Text(stringResource(R.string.action_cancel)) }
            },
        )
    }
}

/** How long the accept button waits at most for the rules text to render. */
private const val RULES_RENDER_FALLBACK_MS = 3_000L

@Composable
private fun NotMemberPane(onUseInvite: () -> Unit, onTryEarlier: (() -> Unit)?) {
    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(stringResource(R.string.community_client_not_member), style = MaterialTheme.typography.bodyLarge)
        Button(onClick = onUseInvite) { Text(stringResource(R.string.community_client_use_invite)) }
        // The key may have changed with the app key; an earlier one may be the member.
        onTryEarlier?.let { OutlinedButton(onClick = it) { Text(stringResource(R.string.community_account_try_earlier)) } }
    }
}

/** The account, opened from the end of the list: the name here, the key, its backup, and turning the community off. */
@Composable
private fun AccountPane(state: CommunityHomeState, viewModel: CommunityHomeViewModel) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp).testTag("community_account_pane"),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        NameRow(state.myName, state.name, viewModel::loadSuggestion, viewModel::saveName, viewModel::clearNameError)
        IdentityRow(state)
        HorizontalDivider()
        AccountSection(state, viewModel, foldable = false)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.community_client_enabled_switch), modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            Switch(checked = true, onCheckedChange = { if (!it) viewModel.setEnabled(false) })
        }
    }
}

// ── Forum: the topic list (slice 7 replaces it) ─────────────────────────────

@Composable
internal fun ForumList(forum: ForumView, profiles: Map<String, CommunityProfile>, me: String, onOpen: (String) -> Unit) {
    if (forum.posts.isEmpty()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            if (forum.loading) CircularProgressIndicator()
            else Text(forum.error ?: stringResource(R.string.community_client_no_posts), modifier = Modifier.padding(32.dp))
        }
        return
    }
    val time = rememberTimeFormat(withDate = true)
    LazyColumn(Modifier.fillMaxSize().testTag("community_forum"), contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items(forum.posts, key = { it.id }) { post ->
            Card(
                Modifier.fillMaxWidth().clickable { onOpen(post.id) },
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            ) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(post.displayContent.lineSequence().firstOrNull { it.isNotBlank() }.orEmpty().trimStart('#', ' ').take(140), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(
                        "${authorName(post.author, profiles, me)} · ${time.ofSeconds(post.createdAt)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    val count = forum.commentCounts[post.id] ?: 0
                    Text(pluralStringResource(R.plurals.community_client_comments, count, count), style = MaterialTheme.typography.labelMedium, color = OrangeAccent)
                }
            }
        }
    }
}

// ── Thread ──────────────────────────────────────────────────────────────────

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CommunityThreadScreen(
    onNavigateBack: () -> Unit,
    viewModel: CommunityThreadViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val room = state.room
    val snackbar = remember { SnackbarHostState() }
    ActionFeedbackEffect(state.feedback, snackbar, viewModel.actions::clearFeedback)
    var menuFor by rememberSaveable { mutableStateOf<String?>(null) }
    menuFor?.let { id -> (listOfNotNull(state.thread.root) + state.thread.replies).firstOrNull { it.id == id } }?.let { message ->
        MessageMenu(
            message, state.me, canModerate(room?.myRole), viewModel.actions,
            onDismiss = { menuFor = null },
        )
    }
    val onMenu: ((CommunityMessage) -> Unit)? = { message: CommunityMessage -> menuFor = message.id }.takeIf { room?.isMember == true }
    val onToggle: ((CommunityMessage, String) -> Unit)? =
        { message: CommunityMessage, emoji: String -> viewModel.actions.toggleReaction(message, emoji) }.takeIf { room?.canWrite == true }
    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = { Text(stringResource(if (state.isForum) R.string.community_client_post_title else R.string.community_client_thread_title)) },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.action_back)) }
                },
            )
        },
        bottomBar = {
            if (room?.canWrite == true) {
                Composer(
                    hint = stringResource(if (state.isForum) R.string.community_client_comment_hint else R.string.community_client_reply_hint),
                    sending = state.sending,
                    error = state.sendError,
                    sentCount = state.sentCount,
                    onSend = viewModel::reply,
                    mentionable = mentionCandidates(state.members, state.profiles, state.me),
                )
            }
        },
    ) { padding ->
        val thread = state.thread
        LazyColumn(Modifier.fillMaxSize().padding(padding).testTag("community_thread"), contentPadding = PaddingValues(vertical = 8.dp)) {
            thread.root?.let { root ->
                item(key = root.id) {
                    MessageRow(
                        root, state.profiles, state.me, thread = null, onOpenThread = null, withDate = true,
                        onMenu = onMenu?.let { { it(root) } },
                        onToggleReaction = onToggle?.let { toggle -> { emoji: String -> toggle(root, emoji) } },
                    )
                }
                item { HorizontalDivider(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) }
            }
            if (thread.hasOlder || thread.loadingOlder) {
                item(key = "older") {
                    Box(Modifier.fillMaxWidth().padding(8.dp), contentAlignment = Alignment.Center) {
                        if (thread.loadingOlder) {
                            CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                        } else {
                            TextButton(onClick = viewModel::loadOlder, modifier = Modifier.testTag("community_older_replies")) {
                                Text(stringResource(R.string.community_client_older_replies))
                            }
                        }
                    }
                }
            }
            if (thread.loading && thread.replies.isEmpty()) {
                item { Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(Modifier.size(24.dp)) } }
            }
            items(thread.replies, key = { it.id }) { reply ->
                MessageRow(
                    reply, state.profiles, state.me, thread = null, onOpenThread = null, indent = true, withDate = true,
                    onMenu = onMenu?.let { { it(reply) } },
                    onToggleReaction = onToggle?.let { toggle -> { emoji: String -> toggle(reply, emoji) } },
                )
            }
            thread.error?.let { item { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(16.dp)) } }
        }
    }
}

// ── Shared pieces ───────────────────────────────────────────────────────────

/** Who signs, as an npub the user can copy and give to a community admin. */
@Composable
private fun IdentityRow(state: CommunityHomeState) {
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
        // Which signatures to allow for good in Amber, and which not.
        if (state.usesAmber) {
            InfoButton(stringResource(R.string.community_client_amber_title), stringResource(R.string.community_client_amber_body))
        }
        if (state.npub.isNotEmpty()) {
            TextButton(onClick = { clipboard.setText(androidx.compose.ui.text.AnnotatedString(state.npub)) }, modifier = Modifier.testTag("community_copy_npub")) {
                Text(stringResource(R.string.community_client_copy_key))
            }
        }
    }
}


@Composable
private fun InfoCard(content: @Composable () -> Unit) {
    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { content() }
    }
}

@Composable
private fun MarkdownCard(title: String, markdown: String, onShown: () -> Unit = {}) {
    InfoCard {
        Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        // The library parses in the background, so the text has no height until it is there.
        RichText(style = linkStyle(), modifier = Modifier.onSizeChanged { if (it.height > 0) onShown() }) {
            CommunityMarkdown(markdown)
        }
    }
}

@Composable
private fun joinErrorText(error: JoinError): String = stringResource(
    when (error) {
        JoinError.BAD_LINK -> R.string.community_client_error_bad_link
        JoinError.EXPIRED -> R.string.community_client_error_expired
        JoinError.USED_UP -> R.string.community_client_error_used_up
        JoinError.INVALID -> R.string.community_client_error_invalid
        JoinError.RATE_LIMITED -> R.string.community_client_error_rate_limited
        JoinError.SIGN_REFUSED -> R.string.community_client_error_sign_refused
        JoinError.NETWORK -> R.string.community_client_error_network
        JoinError.SERVER -> R.string.community_client_error_server
        JoinError.NOT_MEMBER -> R.string.community_client_not_member
    },
)
