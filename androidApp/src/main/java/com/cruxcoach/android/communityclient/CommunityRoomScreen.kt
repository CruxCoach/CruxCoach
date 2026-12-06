package com.cruxcoach.android.communityclient

import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.ArrowDownward
import androidx.compose.material.icons.outlined.Group
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Timer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.cruxcoach.android.R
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
    val onSend: (String, List<MentionCandidate>) -> Unit = { _, _ -> },
    val onResend: (String) -> Unit = {},
    val onDiscard: (String) -> Unit = {},
    val onJoin: () -> Unit = {},
    val onToggleJoins: (String) -> Unit = {},
    val onOpenInfo: () -> Unit = {},
    val onCloseInfo: () -> Unit = {},
    val onLink: (BuzzLink) -> Unit = {},
    val onMenu: (CommunityMessage) -> Unit = {},
    val onToggleReaction: (CommunityMessage, String) -> Unit = { _, _ -> },
)

/** The room screen with its view model: navigation, the message menu and where links go. */
@Composable
fun CommunityRoomScreen(
    onNavigateBack: () -> Unit,
    onOpenThread: (channelId: String, type: String, rootId: String) -> Unit,
    onOpenRoom: (channelId: String, type: String, focus: String?) -> Unit = { _, _, _ -> },
    viewModel: CommunityRoomViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val type = if (state.isForum) ChannelType.FORUM.wire else ChannelType.STREAM.wire
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val snackbar = remember { SnackbarHostState() }
    ActionFeedbackEffect(state.feedback, snackbar, viewModel.actions::clearFeedback)
    // The id survives rotation, so a half-written edit or report stays open.
    var menuFor by rememberSaveable { mutableStateOf<String?>(null) }
    menuFor?.let { id -> state.items.firstNotNullOfOrNull { (it as? TimelineItem.Message)?.message?.takeIf { m -> m.id == id } } }?.let { message ->
        MessageMenu(message, state.me, canModerate(state.room?.myRole), viewModel.actions, onDismiss = { menuFor = null })
    }
    val actions = remember(viewModel, onNavigateBack, onOpenThread, onOpenRoom, type) {
        RoomActions(
            onBack = onNavigateBack,
            onOpenThread = { root -> onOpenThread(viewModel.channelId, type, root) },
            onLoadOlder = viewModel::loadOlder,
            onReached = viewModel::reached,
            onSend = viewModel::send,
            onResend = viewModel::resend,
            onDiscard = viewModel::discard,
            onJoin = viewModel::join,
            onToggleJoins = viewModel::toggleJoins,
            onOpenInfo = viewModel::openInfo,
            onCloseInfo = viewModel::closeInfo,
            onLink = { link ->
                viewModel.closeInfo()
                when (val target = viewModel.route(link)) {
                    is LinkTarget.ScrollTo -> scope.launch {
                        val index = viewModel.state.value.items.indexOfFirst { it.key == target.messageId }
                        if (index >= 0) listState.animateScrollToItem(index)
                    }
                    is LinkTarget.OpenRoom -> onOpenRoom(target.channelId, target.type, target.focus)
                    is LinkTarget.OpenThread -> onOpenThread(target.channelId, target.type, target.rootId)
                    LinkTarget.Here -> Unit
                    LinkTarget.Unsupported -> Toast.makeText(context, R.string.community_room_link_unsupported, Toast.LENGTH_SHORT).show()
                }
            },
            onMenu = { message -> menuFor = message.id },
            onToggleReaction = { message, emoji -> viewModel.actions.toggleReaction(message, emoji) },
        )
    }
    CommunityRoomContent(state, actions, listState, snackbar)
}

/**
 * A room: the header with the room's chips (a tap opens the canvas or description), the
 * timeline or the forum's topics, and the composer, join bar or read-only bar.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CommunityRoomContent(
    state: RoomScreenState,
    actions: RoomActions,
    listState: LazyListState = rememberLazyListState(),
    snackbar: SnackbarHostState = remember { SnackbarHostState() },
) {
    val handler = remember(state.roomNames, actions.onLink) { BuzzLinkHandler(state.roomNames, actions.onLink) }
    CompositionLocalProvider(LocalBuzzLinks provides handler) {
        Scaffold(
            snackbarHost = { SnackbarHost(snackbar) },
            topBar = {
                Column {
                    TopAppBar(
                        title = {
                            Text(
                                if (state.header.name.isEmpty()) "" else "#" + state.header.name,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.clickable(onClick = actions.onOpenInfo).testTag("community_room_title"),
                            )
                        },
                        navigationIcon = {
                            IconButton(onClick = actions.onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.action_back)) }
                        },
                        actions = {
                            IconButton(onClick = actions.onOpenInfo, modifier = Modifier.testTag("community_room_info_button")) {
                                Icon(Icons.Outlined.Info, stringResource(R.string.community_room_info), modifier = Modifier.size(20.dp))
                            }
                        },
                    )
                    RoomChips(state.header, actions.onOpenInfo)
                }
            },
            bottomBar = { BottomBar(state, actions) },
        ) { padding ->
            Box(Modifier.fillMaxSize().padding(padding)) {
                if (state.isForum) ForumList(state.forum, state.profiles, state.me, onOpen = actions.onOpenThread)
                else Timeline(state, actions, listState)
            }
        }
        if (state.infoOpen) RoomInfoCard(state.header, actions.onCloseInfo)
    }
}

@Composable
private fun BottomBar(state: RoomScreenState, actions: RoomActions) {
    val room = state.room ?: return
    when {
        !room.isMember && room.channel.isReadOnlyOnJoin -> ReadOnlyBar(onJoin = actions.onJoin, joining = state.joining, error = state.sendError)
        !room.isMember -> JoinBar(onJoin = actions.onJoin, joining = state.joining, error = state.sendError)
        !room.canWrite -> ReadOnlyBar(onJoin = null)
        else -> Composer(
            hint = stringResource(if (state.isForum) R.string.community_client_new_post_hint else R.string.community_client_message_hint, room.channel.name),
            sending = state.sending,
            error = state.sendError,
            sentCount = state.sentCount,
            onSend = actions.onSend,
            mentionable = mentionCandidates(state.members, state.profiles, state.me),
        )
    }
}

/** Members, "Read only" and the cleanup timer, as chips under the title; a tap opens the room's info. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RoomChips(header: RoomHeader, onOpen: () -> Unit) {
    if (header.members == null && !header.readOnly && header.timer == null) return
    FlowRow(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 6.dp).testTag("community_room_chips"),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        header.members?.let { count ->
            HeaderChip(Icons.Outlined.Group, count.toString(), pluralStringResource(R.plurals.community_room_members, count, count), onOpen, "community_chip_members")
        }
        if (header.readOnly) {
            val text = stringResource(R.string.community_room_read_only)
            HeaderChip(Icons.Outlined.Lock, text, text, onOpen, "community_chip_read_only", caution = true)
        }
        header.timer?.let { timer ->
            HeaderChip(Icons.Outlined.Timer, durationText(timer.seconds), timerText(timer), onOpen, "community_chip_timer")
        }
    }
}

@Composable
private fun HeaderChip(icon: ImageVector, text: String, description: String, onClick: () -> Unit, tag: String, caution: Boolean = false) {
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

/** "45 min", "3 h", "2 d": the largest whole unit. */
@Composable
private fun durationText(seconds: Long): String = when {
    seconds >= 86_400 -> stringResource(R.string.community_room_timer_days, seconds / 86_400)
    seconds >= 3_600 -> stringResource(R.string.community_room_timer_hours, seconds / 3_600)
    else -> stringResource(R.string.community_room_timer_minutes, maxOf(1L, seconds / 60))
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

/**
 * The timeline, oldest at the top. It opens once at the message from a link, the "New" line or
 * the newest row; follows new rows while the user is at the bottom; loads older pages near the
 * top; tells the view model how far the user got; and shows "↓" with the number of newer
 * messages while the newest is out of sight.
 *
 * Rows grow after their first frame (Markdown is laid out in the background), and a lazy list
 * keeps its first row in place, so the start would slide away. The list therefore holds an
 * anchor until the user drags it: a row kept at the top, or [BOTTOM], the newest row in view.
 */
@Composable
private fun Timeline(state: RoomScreenState, actions: RoomActions, listState: LazyListState) {
    val items = state.items
    if (items.isEmpty()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            if (state.loading) CircularProgressIndicator()
            else Text(state.error ?: stringResource(R.string.community_client_no_messages), textAlign = TextAlign.Center, modifier = Modifier.padding(32.dp))
        }
        return
    }
    var positioned by rememberSaveable { mutableStateOf(false) }
    var anchor by rememberSaveable { mutableStateOf<String?>(null) }
    val rows by rememberUpdatedState(items)
    LaunchedEffect(state.loading) {
        if (!positioned && !state.loading) {
            val start = initialIndex(items, state.focus)
            anchor = if (start == items.lastIndex) BOTTOM else items[start].key
            listState.scrollToItem(start)
            positioned = true
        }
    }
    LaunchedEffect(listState) {
        listState.interactionSource.interactions.collect { if (it is DragInteraction.Start) anchor = null }
    }
    // A scroll that stops at the bottom follows new rows again.
    LaunchedEffect(listState) {
        snapshotFlow { listState.isScrollInProgress }.collect { scrolling ->
            if (!scrolling && positioned && anchor == null && !listState.canScrollForward) anchor = BOTTOM
        }
    }
    LaunchedEffect(listState) {
        // Again whenever rows come, go or change their height, or a scroll stops, until the user drags.
        snapshotFlow {
            if (!positioned) null
            else ListShape(anchor, listState.layoutInfo.totalItemsCount, listState.layoutInfo.visibleItemsInfo.sumOf { it.size }, listState.isScrollInProgress)
        }.collect { shape -> shape?.let { holdAnchor(listState, rows, it.anchor) } }
    }
    val lastKey = items.last().key
    var shownLast by remember { mutableStateOf(lastKey) }
    LaunchedEffect(lastKey) {
        val before = shownLast
        shownLast = lastKey
        if (!positioned || before == lastKey || anchor == BOTTOM) return@LaunchedEffect
        val beforeIndex = items.indexOfFirst { it.key == before }
        val lastVisible = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1
        // Follow new rows only for a user at the bottom (or who just wrote); others get the "↓" count.
        val follow = items.last() is TimelineItem.Outgoing || lastVisible >= items.lastIndex - 1 ||
            (beforeIndex >= 0 && lastVisible >= beforeIndex)
        if (follow) anchor = BOTTOM
    }
    val lastVisible by remember { derivedStateOf { listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1 } }
    LaunchedEffect(positioned, lastVisible, items) {
        if (positioned) newestReached(items, lastVisible)?.let(actions.onReached)
    }
    val nearTop by remember { derivedStateOf { listState.firstVisibleItemIndex <= 2 } }
    LaunchedEffect(positioned, nearTop, state.hasMore, state.loadingOlder, items.size) {
        if (positioned && nearTop && state.hasMore && !state.loadingOlder) actions.onLoadOlder()
    }
    val canScrollDown by remember { derivedStateOf { listState.canScrollForward } }
    val scope = rememberCoroutineScope()
    val member = state.room?.isMember == true
    val writer = state.room?.canWrite == true
    Box(Modifier.fillMaxSize()) {
        LazyColumn(
            Modifier.fillMaxSize().testTag("community_timeline"),
            state = listState,
            contentPadding = PaddingValues(vertical = 8.dp),
            // Few rows sit at the bottom, above the composer, as in every chat.
            verticalArrangement = Arrangement.Bottom,
        ) {
            items(items, key = { it.key }, contentType = { it.javaClass }) { item ->
                when (item) {
                    is TimelineItem.Day -> DayRow(item.epochDay, state.today)
                    TimelineItem.NewLine -> NewLineRow()
                    is TimelineItem.Message -> {
                        val message = item.message
                        MessageRow(
                            message = message,
                            profiles = state.profiles,
                            me = state.me,
                            thread = item.thread,
                            // A reply also sent to the room belongs to its thread: open that thread.
                            onOpenThread = { actions.onOpenThread(message.thread?.rootId ?: message.id) },
                            showHeader = item.showHeader,
                            mentionsMe = item.mentionsMe,
                            onMenu = if (member) ({ actions.onMenu(message) }) else null,
                            onToggleReaction = if (writer) ({ emoji: String -> actions.onToggleReaction(message, emoji) }) else null,
                        )
                    }
                    is TimelineItem.Notice -> NoticeRow(item.message.notice!!, item.message.createdAt, state.profiles, state.me)
                    is TimelineItem.Joins -> JoinsRow(item.count, item.expanded) { actions.onToggleJoins(item.id) }
                    is TimelineItem.Outgoing -> OutgoingRow(
                        item.outgoing, item.showHeader, state.profiles, state.me,
                        onResend = { actions.onResend(item.outgoing.localId) },
                        onDiscard = { actions.onDiscard(item.outgoing.localId) },
                    )
                }
            }
        }
        if (state.loadingOlder) {
            CircularProgressIndicator(Modifier.align(Alignment.TopCenter).padding(8.dp).size(24.dp), strokeWidth = 2.dp)
        }
        if (canScrollDown) {
            val newer = newerCount(items, lastVisible, state.me)
            ToNewest(newer, Modifier.align(Alignment.BottomEnd).padding(16.dp)) {
                anchor = BOTTOM
                scope.launch { listState.animateScrollToItem(items.lastIndex) }
            }
        }
    }
}

/** What the anchor is checked again on. */
private data class ListShape(val anchor: String?, val rows: Int, val height: Int, val scrolling: Boolean)

/** The anchor that keeps the newest row of the timeline in view. */
private const val BOTTOM = "timeline-bottom"

/** Puts the list back at [key]: that row at the top (if the rows below fill the screen), or the newest row for [BOTTOM]. */
private suspend fun holdAnchor(listState: LazyListState, rows: List<TimelineItem>, key: String?) {
    // Never against a scroll that runs (the "↓" animation); the next change in the rows comes back here.
    if (key == null || rows.isEmpty() || listState.isScrollInProgress) return
    if (key == BOTTOM) {
        // Past the last row: the list stops with that row's lower edge at the screen's.
        if (listState.canScrollForward) listState.scrollToItem(rows.lastIndex, PAST_LAST_ROW)
        return
    }
    val index = rows.indexOfFirst { it.key == key }.takeIf { it >= 0 } ?: return
    val shown = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == index }
    if (shown == null || (shown.offset > 0 && listState.canScrollForward)) listState.scrollToItem(index)
}

private const val PAST_LAST_ROW = 100_000

/** "↓" to the newest message, with how many newer messages by others are below. */
@Composable
private fun ToNewest(newer: Int, modifier: Modifier, onClick: () -> Unit) {
    BadgedBox(
        modifier = modifier.testTag("community_to_newest"),
        badge = {
            if (newer > 0) {
                Badge(containerColor = OrangeAccent, contentColor = CruxCoachDesign.colors.onBrandAccent) {
                    Text(if (newer > 99) "99+" else newer.toString(), maxLines = 1)
                }
            }
        },
    ) {
        val description = if (newer > 0) pluralStringResource(R.plurals.community_client_unread, newer, newer.toString()) else stringResource(R.string.community_room_to_newest)
        SmallFloatingActionButton(onClick = onClick, containerColor = MaterialTheme.colorScheme.surfaceVariant) {
            Icon(Icons.Outlined.ArrowDownward, description)
        }
    }
}
