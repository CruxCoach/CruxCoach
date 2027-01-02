package com.cruxcoach.android.communityclient

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.Forum
import androidx.compose.material.icons.outlined.MailOutline
import androidx.compose.material.icons.outlined.Tag
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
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
import com.cruxcoach.communityclient.ChannelType
import kotlinx.coroutines.launch

/**
 * A thread or forum topic with its view model: navigation, the action sheet (reply is the
 * composer here; a long press on a reaction shows who reacted) and where links go.
 */
@Composable
fun CommunityThreadScreen(
    onNavigateBack: () -> Unit,
    onOpenThread: (channelId: String, type: String, rootId: String) -> Unit = { _, _, _ -> },
    onOpenRoom: (channelId: String, type: String, focus: String?) -> Unit = { _, _, _ -> },
    viewModel: CommunityThreadViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    // While it shows, the room's messages notify nothing: they show here.
    LifecycleStartEffect(viewModel) {
        viewModel.onScreen(true)
        onStopOrDispose { viewModel.onScreen(false) }
    }
    val timeline = state.timeline
    val listState = rememberLazyListState()
    val scroll = rememberTimelineScroll()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val snackbar = remember { SnackbarHostState() }
    ActionFeedbackEffect(timeline.feedback, snackbar, viewModel.actions::clearFeedback)
    DmEffects(viewModel.dm, gone = false, snackbar, onNavigateBack) { id -> onOpenRoom(id, ChannelType.DM.wire, null) }
    CommunityMediaHost(viewModel.media, privateRoom = timeline.room.keepsMediaInMemory()) {
        val sheets = rememberMessageSheets()
        val people = rememberPeopleSheets()
        // Not in a 1:1 DM: that is the DM with this person.
        val onMessage = viewModel.dm::message.takeIf { timeline.dm?.look?.group != false }
        MessageSheetsHost(
            sheets,
            { id ->
                timeline.items.firstNotNullOfOrNull { item ->
                    when (item) {
                        is TimelineItem.Message -> item.message
                        is TimelineItem.Head -> item.message
                        else -> null
                    }?.takeIf { it.id == id }
                }
            },
            timeline.me, timeline.room?.myRole, canReact = timeline.room?.canWrite == true, timeline.people, viewModel.actions,
            onReply = null, onHide = { viewModel.setHidden(it, true) }, onWording = viewModel::setWording,
            onMessage = onMessage,
        )
        PeopleSheetsHost(people, timeline, onMessage, viewModel::setHidden)
        val actions = remember(viewModel, onNavigateBack, onOpenThread, onOpenRoom, scroll, people) {
            RoomActions(
                onBack = onNavigateBack,
                onLoadOlder = viewModel::loadOlder,
                onReached = viewModel::reached,
                onRetryConnection = viewModel::retryConnection,
                onSend = viewModel::send,
                onResend = viewModel::resend,
                onRestore = viewModel::restore,
                onLink = { link ->
                    when (val target = viewModel.route(link)) {
                        is LinkTarget.ScrollTo -> scope.launch {
                            val items = viewModel.state.value.timeline.items
                            val index = indexOfMessage(items, target.messageId)
                            if (index >= 0) scroll.showMessage(listState, index, items[index].key)
                        }
                        is LinkTarget.OpenRoom -> onOpenRoom(target.channelId, target.type, target.focus)
                        is LinkTarget.OpenThread -> onOpenThread(target.channelId, target.type, target.rootId)
                        LinkTarget.Here -> Unit
                        LinkTarget.Unsupported -> Toast.makeText(context, R.string.community_room_link_unsupported, Toast.LENGTH_SHORT).show()
                    }
                },
                onOpenPerson = people::openPerson,
                onMenu = sheets::openMenu,
                onToggleReaction = { message, emoji -> viewModel.actions.toggleReaction(message, emoji) },
                onShowReactors = sheets::openReactors,
                justSent = viewModel.justSent,
                reactionsOnTheWay = viewModel.actions.reactions,
                onShowPerson = { viewModel.setHidden(it, false) },
                onOpenRoom = { onOpenRoom(viewModel.channelId, viewModel.type, null) },
                dm = dmActions(viewModel.dm),
                onFollowThread = viewModel::follow,
                onPlace = viewModel::leftAt,
            )
        }
        val draft = rememberComposerDraft(viewModel.composerDraft)
        AttachHost(viewModel.attach, note = if (timeline.dm != null) stringResource(R.string.community_dm_attach_note) else null) { attach ->
            CommunityThreadContent(state, actions, listState, snackbar, scroll, attach, draft)
        }
    }
}

/**
 * A thread on the room's timeline: the head (with its room as a chip), the replies with day
 * labels, runs, reactions and hidden runs, the "New" line, "↓" with the unread count, earlier
 * replies when scrolled to the top, and the composer (with "+" for pictures and files, [attach],
 * and its kept text, [draft]), whose replies wait in the list until the relay has them.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CommunityThreadContent(
    state: ThreadScreenState,
    actions: RoomActions,
    listState: LazyListState = rememberLazyListState(),
    snackbar: SnackbarHostState = remember { SnackbarHostState() },
    scroll: TimelineScroll = rememberTimelineScroll(),
    attach: AttachUi? = null,
    draft: ComposerDraftUi? = null,
) {
    val timeline = state.timeline
    val handler = remember(timeline.roomNames, actions.onLink) { BuzzLinkHandler(timeline.roomNames, actions.onLink) }
    CompositionLocalProvider(LocalBuzzLinks provides handler, LocalOpenPerson provides actions.onOpenPerson) {
        val room = timeline.room
        // The composer, or the read-only bar for a member who cannot write; nothing before the room is known.
        val bar = room != null && (room.canWrite || room.isMember)
        TimelineFrame(
            snackbar,
            top = {
                TopAppBar(
                    title = {
                        Text(
                            stringResource(if (state.isTopic) R.string.community_client_post_title else R.string.community_client_thread_title),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    navigationIcon = {
                        IconButton(onClick = actions.onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.action_back)) }
                    },
                    actions = { state.following?.let { FollowButton(it, actions.onFollowThread) } },
                )
                // A DM's thread is the DM too: "Server can read", always.
                timeline.dm?.let { dm -> DmChips(dm, members = null, onHonesty = { actions.dm.onHonesty(true) }) }
                // Not connected (the replies may come from the offline cache, or not yet at all): as in the room.
                timeline.connection?.let { ConnectionLine(it, actions.onRetryConnection) }
            },
            bottom = if (bar) ({ ThreadBottomBar(state, actions, attach, draft) }) else null,
            modifier = Modifier.testTag("community_thread"),
        ) {
            Timeline(timeline, actions, listState, scroll, mark = CommunityView.Surface.THREAD)
        }
        timeline.dm?.let { DmOverlays(it, actions.dm) }
    }
}

@Composable
private fun ThreadBottomBar(state: ThreadScreenState, actions: RoomActions, attach: AttachUi?, draft: ComposerDraftUi?) {
    val timeline = state.timeline
    val room = timeline.room ?: return
    when {
        room.canWrite -> Composer(
            hint = stringResource(if (state.isTopic) R.string.community_client_comment_hint else R.string.community_client_reply_hint),
            sending = false,
            error = null,
            onSend = actions.onSend,
            ready = !timeline.beforeContent,
            mentionable = mentionCandidates(timeline.members, timeline.people, timeline.me),
            restored = timeline.restored,
            attach = attach,
            draft = draft,
        )
        room.isMember -> ReadOnlyBar(onJoin = null)
        else -> Unit
    }
}

/** The head of a thread: its room as a chip that opens the room, its day, the message, a line. */
@Composable
internal fun ThreadHeadRow(item: TimelineItem.Head, state: RoomScreenState, actions: RoomActions, member: Boolean, writer: Boolean) {
    val message = item.message
    Column(Modifier.fillMaxWidth().testTag("community_thread_head")) {
        if (state.header.name.isNotEmpty() || state.dm != null) RoomChip(state.dm?.let { dmTitle(it.look) } ?: state.header.name, state.isForum, actions.onOpenRoom, dm = state.dm != null)
        item.day?.let { DayRow(it, state.today) }
        if (item.hidden) {
            HiddenRow(onShow = { actions.onShowPerson(message.author) })
        } else {
            MessageRow(
                message = actions.reactionsOnTheWay?.on(message, state.me) ?: message,
                people = state.people,
                me = state.me,
                thread = null,
                onOpenThread = null,
                onMenu = if (member) ({ actions.onMenu(message) }) else null,
                onToggleReaction = if (writer) ({ emoji: String -> actions.onToggleReaction(message, emoji) }) else null,
                onShowReactors = { emoji -> actions.onShowReactors(message, emoji) },
            )
        }
        HorizontalDivider(Modifier.padding(horizontal = 12.dp, vertical = 6.dp))
    }
}

/** "#room" (a forum: its symbol and name) as a chip; a tap goes to the room. */
@Composable
private fun RoomChip(name: String, isForum: Boolean, onClick: () -> Unit, dm: Boolean = false) {
    val description = stringResource(R.string.community_thread_open_room, name)
    Box(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 2.dp)) {
        Surface(
            onClick = onClick,
            shape = RoundedCornerShape(50),
            color = MaterialTheme.colorScheme.surfaceVariant,
            contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.heightIn(min = 32.dp).semantics { contentDescription = description }.testTag("community_thread_room"),
        ) {
            Row(Modifier.padding(horizontal = 10.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Icon(
                    when {
                        dm -> Icons.Outlined.MailOutline
                        isForum -> Icons.Outlined.Forum
                        else -> Icons.Outlined.Tag
                    },
                    null,
                    modifier = Modifier.size(16.dp),
                )
                Text(name, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}
