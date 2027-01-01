package com.cruxcoach.android.communityclient

import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Group
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Timer
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.cruxcoach.android.R
import com.cruxcoach.android.ui.common.AlertDialog
import com.cruxcoach.android.ui.theme.CruxCoachDesign
import com.cruxcoach.android.ui.theme.OrangeAccent
import com.cruxcoach.communityclient.BuzzLink
import com.cruxcoach.communityclient.ChannelType
import com.cruxcoach.communityclient.CommunityMessage
import com.cruxcoach.communityclient.MentionCandidate
import com.halilibo.richtext.ui.material3.RichText
import kotlinx.coroutines.launch

/** Everything the room screen can ask for. Each does nothing by default (design previews, tests). */
data class RoomActions(
    val onBack: () -> Unit = {},
    val onOpenThread: (rootId: String) -> Unit = {},
    val onLoadOlder: () -> Unit = {},
    /** The newest row on screen has this time: the room is read up to there. */
    val onReached: (Long) -> Unit = {},
    /** Sends a message (a forum: a topic); true if it was taken, and the composer empties. */
    val onSend: (String, List<MentionCandidate>) -> Boolean = { _, _ -> false },
    val onResend: (String) -> Unit = {},
    /** A failed message goes back into the composer, text and mentions, and leaves the timeline. */
    val onRestore: (String) -> Unit = {},
    val onJoin: () -> Unit = {},
    val onToggleJoins: (String) -> Unit = {},
    val onOpenInfo: () -> Unit = {},
    val onCloseInfo: () -> Unit = {},
    /** The member chip under the title: who is in the room. */
    val onOpenMembers: () -> Unit = {},
    /** A tap on someone's name in a message. */
    val onOpenPerson: (String) -> Unit = {},
    val onLink: (BuzzLink) -> Unit = {},
    val onMenu: (CommunityMessage) -> Unit = {},
    val onToggleReaction: (CommunityMessage, String) -> Unit = { _, _ -> },
    /** Long press on a reaction: who reacted with it. */
    val onShowReactors: (CommunityMessage, String) -> Unit = { _, _ -> },
    /** The user's messages sent since the state was built, drawn at once; null: only the state's rows. */
    val justSent: InstantSends? = null,
    /** The user's reactions on their way, drawn at once; null: only the state's. */
    val reactionsOnTheWay: PendingReactions? = null,
    /** "Show" on a hidden person's line: shows the person again everywhere. */
    val onShowPerson: (String) -> Unit = {},
    /** The room chip on a thread's head: back to its room. */
    val onOpenRoom: () -> Unit = {},
    /** A forum: the order of its topics. */
    val onSort: (ForumSort) -> Unit = {},
    /** A forum: these topic cards were on screen for a moment, each with the newest activity it showed. */
    val onSeenTopics: (Map<String, Long>) -> Unit = {},
    /** Offline: "Retry" on the connection chip. */
    val onRetryConnection: () -> Unit = {},
    /** A DM's menu, sheets and stranger line. */
    val dm: DmActions = DmActions(),
    /** The magnifier: search in this room. */
    val onSearch: () -> Unit = {},
    /** The bell chip under a room's title: what the room notifies for. */
    val onNotifyLevel: (RoomNotifyLevel) -> Unit = {},
    /** The bell in a thread's app bar: follow it, or stop. */
    val onFollowThread: (Boolean) -> Unit = {},
    /** Where the user is in the timeline, once it settled and when the screen goes; null at the newest row. */
    val onPlace: (TimelinePlace?) -> Unit = {},
)

/** The room screen with its view model: navigation, the message menu and where links go. */
@Composable
fun CommunityRoomScreen(
    onNavigateBack: () -> Unit,
    onOpenThread: (channelId: String, type: String, rootId: String) -> Unit,
    onOpenRoom: (channelId: String, type: String, focus: String?) -> Unit = { _, _, _ -> },
    onOpenSearch: (channelId: String) -> Unit = {},
    viewModel: CommunityRoomViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    // While it shows, the room's messages notify nothing: they show here.
    LifecycleStartEffect(viewModel) {
        viewModel.onScreen(true)
        onStopOrDispose { viewModel.onScreen(false) }
    }
    val type = when {
        state.isForum -> ChannelType.FORUM.wire
        state.dm != null -> ChannelType.DM.wire
        else -> ChannelType.STREAM.wire
    }
    val listState = rememberLazyListState()
    val scroll = rememberTimelineScroll()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val snackbar = remember { SnackbarHostState() }
    ActionFeedbackEffect(state.feedback, snackbar, viewModel.actions::clearFeedback)
    DmEffects(viewModel.dm, state.dm?.gone == true, snackbar, onNavigateBack) { id -> onOpenRoom(id, ChannelType.DM.wire, null) }
    // Images, videos, voice notes and files of this community; a private room's stay in memory.
    CommunityMediaHost(viewModel.media, privateRoom = state.room.keepsMediaInMemory()) {
        val sheets = rememberMessageSheets()
        val people = rememberPeopleSheets()
        // Not in a 1:1 DM: that is the DM with this person.
        val onMessage = viewModel.dm::message.takeIf { state.dm?.look?.group != false }
        MessageSheetsHost(
            sheets, { id -> state.items.firstNotNullOfOrNull { (it as? TimelineItem.Message)?.message?.takeIf { m -> m.id == id } } },
            state.me, state.room?.myRole, canReact = state.room?.canWrite == true, state.people, viewModel.actions,
            onReply = { m: CommunityMessage -> onOpenThread(viewModel.channelId, type, m.thread?.rootId ?: m.id) }.takeIf { !state.isForum },
            onHide = { viewModel.setHidden(it, true) }, onWording = viewModel::setWording,
            onMessage = onMessage,
        )
        PeopleSheetsHost(people, state, onMessage, viewModel::setHidden)
        val actions = remember(viewModel, onNavigateBack, onOpenThread, onOpenRoom, onOpenSearch, type, scroll, people) {
            RoomActions(
                onBack = onNavigateBack,
                onOpenThread = { root ->
                    viewModel.openedTopic(root)
                    onOpenThread(viewModel.channelId, type, root)
                },
                onLoadOlder = viewModel::loadOlder,
                onReached = viewModel::reached,
                onSend = viewModel::send,
                onResend = viewModel::resend,
                onRestore = viewModel::restore,
                onJoin = viewModel::join,
                onToggleJoins = viewModel::toggleJoins,
                onOpenInfo = viewModel::openInfo,
                onCloseInfo = viewModel::closeInfo,
                onOpenMembers = people::openMembers,
                onOpenPerson = people::openPerson,
                onNotifyLevel = viewModel::setNotifyLevel,
                onLink = { link ->
                    viewModel.closeInfo()
                    when (val target = viewModel.route(link)) {
                        is LinkTarget.ScrollTo -> scope.launch {
                            val items = viewModel.state.value.items
                            val index = indexOfMessage(items, target.messageId)
                            if (index >= 0) scroll.showMessage(listState, index, items[index].key)
                        }
                        is LinkTarget.OpenRoom -> onOpenRoom(target.channelId, target.type, target.focus)
                        is LinkTarget.OpenThread -> onOpenThread(target.channelId, target.type, target.rootId)
                        LinkTarget.Here -> Unit
                        LinkTarget.Unsupported -> Toast.makeText(context, R.string.community_room_link_unsupported, Toast.LENGTH_SHORT).show()
                    }
                },
                onMenu = sheets::openMenu,
                onToggleReaction = { message, emoji -> viewModel.actions.toggleReaction(message, emoji) },
                onShowReactors = sheets::openReactors,
                justSent = viewModel.justSent,
                reactionsOnTheWay = viewModel.actions.reactions,
                onShowPerson = { viewModel.setHidden(it, false) },
                onSort = viewModel::setSort,
                onSeenTopics = viewModel::seenTopics,
                onRetryConnection = viewModel::retryConnection,
                dm = dmActions(viewModel.dm),
                onSearch = { onOpenSearch(viewModel.channelId) },
                onPlace = viewModel::leftAt,
            )
        }
        // "+" for pictures and files: in the composer, in a forum in the new-topic sheet.
        // In a DM, "+" says first who can open what is attached.
        val draft = rememberComposerDraft(viewModel.composerDraft)
        AttachHost(viewModel.attach, note = if (state.dm != null) stringResource(R.string.community_dm_attach_note) else null) { attach ->
            CommunityRoomContent(state, actions, listState, snackbar, scroll, attach = attach, draft = draft)
        }
    }
}

/**
 * A room: the header with the room's chips (a tap opens the canvas or description), the
 * timeline and the composer, or the forum's topics with "+" for a new topic (in a sheet whose
 * text [topicDraft] keeps); the join bar or read-only bar where the user cannot write. [attach]:
 * pictures and files for the composer or the new-topic sheet; [draft]: the composer's kept text.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CommunityRoomContent(
    state: RoomScreenState,
    actions: RoomActions,
    listState: LazyListState = rememberLazyListState(),
    snackbar: SnackbarHostState = remember { SnackbarHostState() },
    scroll: TimelineScroll = rememberTimelineScroll(),
    forumState: LazyListState = rememberLazyListState(),
    topicDraft: TopicDraft = rememberTopicDraft(),
    attach: AttachUi? = null,
    draft: ComposerDraftUi? = null,
) {
    val handler = remember(state.roomNames, actions.onLink) { BuzzLinkHandler(state.roomNames, actions.onLink) }
    // Not before the forum's first content: a new topic would not show until then.
    val canPost = state.isForum && state.room?.canWrite == true && !state.beforeContent
    // An empty forum offers "New topic" in its middle: no second button then.
    val emptyForum = state.topics.isEmpty() && state.pendingTopics.isEmpty() && !state.loading
    if (state.isForum) TopicDraftEffects(topicDraft, state.restored, state.sentCount, limitReached = attach?.state?.notice == AttachNotice.LIMIT)
    CompositionLocalProvider(LocalBuzzLinks provides handler, LocalOpenPerson provides actions.onOpenPerson) {
        if (state.isForum) {
            Scaffold(
                snackbarHost = { SnackbarHost(snackbar) },
                floatingActionButton = {
                    if (canPost && !emptyForum) {
                        FloatingActionButton(
                            onClick = { topicDraft.open = true },
                            containerColor = OrangeAccent,
                            contentColor = CruxCoachDesign.colors.onBrandAccent,
                            modifier = Modifier.testTag("community_new_topic"),
                        ) {
                            Icon(Icons.Outlined.Add, stringResource(R.string.community_forum_new_topic))
                        }
                    }
                },
                topBar = { Column { RoomTop(state, actions) } },
                bottomBar = { BottomBar(state, actions, attach, draft) },
            ) { padding ->
                Box(Modifier.fillMaxSize().padding(padding)) {
                    // The timing marks (switched on for measuring): the forum's first frame with its topics, or why there are none.
                    CommunityShownMark(CommunityView.Surface.ROOM, ready = !state.loading || state.topics.isNotEmpty())
                    ForumList(state, actions, forumState, onNewTopic = if (canPost) ({ topicDraft.open = true }) else null)
                }
            }
        } else {
            // A room's timeline has a bar at the bottom once the room is known (the composer, the join or read-only bar).
            TimelineFrame(snackbar, top = { RoomTop(state, actions) }, bottom = if (state.room != null) ({ BottomBar(state, actions, attach, draft) }) else null) {
                Timeline(state, actions, listState, scroll, mark = CommunityView.Surface.ROOM)
            }
        }
        if (state.infoOpen) RoomInfoCard(state.header, actions.onCloseInfo)
        state.dm?.let { DmOverlays(it, actions.dm) }
        if (canPost) TopicSheet(topicDraft, mentionCandidates(state.members, state.people, state.me), { text, chosen -> actions.onSend(text, chosen) }, attach)
    }
}

/** The title with search and the room's or DM's menu, the chips under it, the connection line and a DM's stranger line. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ColumnScope.RoomTop(state: RoomScreenState, actions: RoomActions) {
    val dm = state.dm
    TopAppBar(
        title = {
            Text(
                when {
                    dm != null -> dmTitle(dm.look)
                    state.header.name.isEmpty() -> ""
                    else -> "#" + state.header.name
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.clickable(onClick = if (dm != null) ({ actions.dm.onHonesty(true) }) else actions.onOpenInfo)
                    .testTag("community_room_title"),
            )
        },
        navigationIcon = {
            IconButton(onClick = actions.onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.action_back)) }
        },
        actions = {
            SearchButton(actions.onSearch)
            if (dm != null) {
                DmMenuButton(dm, actions.dm)
            } else {
                IconButton(onClick = actions.onOpenInfo, modifier = Modifier.testTag("community_room_info_button")) {
                    Icon(Icons.Outlined.Info, stringResource(R.string.community_room_info), modifier = Modifier.size(20.dp))
                }
            }
        },
    )
    if (dm != null) DmChips(dm, state.header.members, onHonesty = { actions.dm.onHonesty(true) }, onMembers = actions.onOpenMembers)
    else RoomChips(state.header, state.notifyLevel, actions.onOpenInfo, actions.onOpenMembers, actions.onNotifyLevel)
    // Not connected (the rows may come from the offline cache): the list's chip, nothing more.
    state.connection?.let { ConnectionLine(it, actions.onRetryConnection) }
    dm?.stranger?.let { StrangerLine(it, state.people, state.me, dm.busy, actions.dm) }
}

@Composable
private fun BottomBar(state: RoomScreenState, actions: RoomActions, attach: AttachUi?, draft: ComposerDraftUi?) {
    val room = state.room ?: return
    when {
        !room.isMember && room.channel.isReadOnlyOnJoin -> ReadOnlyBar(onJoin = actions.onJoin, joining = state.joining, error = state.sendError)
        !room.isMember -> JoinBar(onJoin = actions.onJoin, joining = state.joining, error = state.sendError)
        !room.canWrite -> ReadOnlyBar(onJoin = null)
        // A forum's new topics go through "+" and the sheet.
        state.isForum -> Unit
        else -> Composer(
            hint = state.dm?.let { stringResource(R.string.community_dm_hint, dmTitle(it.look)) }
                ?: stringResource(R.string.community_client_message_hint, room.channel.name),
            sending = false,
            error = state.sendError,
            onSend = actions.onSend,
            ready = !state.beforeContent,
            mentionable = mentionCandidates(state.members, state.people, state.me),
            restored = state.restored,
            attach = attach,
            draft = draft,
        )
    }
}

/**
 * Members, "Read only" and the cleanup timer, as chips under the title; a tap opens the member
 * list, or the room's info. Last the bell with what the room notifies for ([level], for a member); a tap opens its levels.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RoomChips(header: RoomHeader, level: RoomNotifyLevel?, onOpen: () -> Unit, onMembers: () -> Unit, onLevel: (RoomNotifyLevel) -> Unit) {
    if (header.members == null && !header.readOnly && header.timer == null && level == null) return
    FlowRow(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 6.dp).testTag("community_room_chips"),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        header.members?.let { count ->
            HeaderChip(Icons.Outlined.Group, count.toString(), pluralStringResource(R.plurals.community_room_members, count, count), onMembers, "community_chip_members")
        }
        if (header.readOnly) {
            val text = stringResource(R.string.community_room_read_only)
            HeaderChip(Icons.Outlined.Lock, text, text, onOpen, "community_chip_read_only", caution = true)
        }
        header.timer?.let { timer ->
            HeaderChip(Icons.Outlined.Timer, durationText(timer.seconds), timerText(timer), onOpen, "community_chip_timer")
        }
        level?.let { NotifyLevelChip(it, onLevel) }
    }
}

@Composable
internal fun HeaderChip(icon: ImageVector, text: String, description: String, onClick: () -> Unit, tag: String, caution: Boolean = false) {
    val colors = CruxCoachDesign.colors
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(50),
        color = if (caution) colors.cautionContainer else MaterialTheme.colorScheme.surfaceVariant,
        contentColor = if (caution) colors.onCautionContainer else MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.heightIn(min = 32.dp).semantics { contentDescription = description }.testTag(tag),
    ) {
        Row(Modifier.padding(horizontal = 10.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Icon(icon, null, modifier = Modifier.size(16.dp))
            Text(text, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, maxLines = 1)
        }
    }
}

/**
 * "45 min", "3 h", "2 d": the largest whole unit. Minutes round up, so the last minute shows as
 * "1 min"; a timer never gets here at 0 (a passed deadline shows the room's TTL, [roomTimer]).
 */
@Composable
private fun durationText(seconds: Long): String = when {
    seconds >= 86_400 -> stringResource(R.string.community_room_timer_days, seconds / 86_400)
    seconds >= 3_600 -> stringResource(R.string.community_room_timer_hours, seconds / 3_600)
    else -> stringResource(R.string.community_room_timer_minutes, (seconds + 59) / 60)
}

@Composable
private fun timerText(timer: RoomTimer): String =
    stringResource(if (timer.untilDeadline) R.string.community_room_timer_left else R.string.community_room_timer_ttl, durationText(timer.seconds))

/** The room's canvas, else its description, in the safe Markdown renderer; links inside work. */
@Composable
private fun RoomInfoCard(header: RoomHeader, onClose: () -> Unit) {
    val scroll = rememberScrollState()
    AlertDialog(
        modifier = Modifier.testTag("community_room_info"),
        onDismissRequest = onClose,
        title = { Text("#" + header.name, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        textScrolls = false,
        text = {
            Column(Modifier.fillMaxWidth().verticalScroll(scroll), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                header.timer?.let { timer ->
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Icon(Icons.Outlined.Timer, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(16.dp))
                        Text(timerText(timer), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                val text = header.canvas ?: header.about
                if (text.isBlank()) {
                    Text(stringResource(R.string.community_room_no_info), color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    RichText(style = linkStyle(), modifier = Modifier.testTag("community_room_info_text")) { CommunityMarkdown(text) }
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text(stringResource(R.string.action_close)) } },
    )
}
