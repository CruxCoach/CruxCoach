package com.cruxcoach.android.communityclient

import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListLayoutInfo
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowDownward
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.cruxcoach.android.R
import com.cruxcoach.android.ui.theme.CruxCoachDesign
import com.cruxcoach.android.ui.theme.OrangeAccent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Where the timeline holds, and which scrolls are the screen's own. [anchor] is a row kept at the
 * top, [BOTTOM] for the newest row in view, or null once the user scrolled away. Scrolls the
 * screen runs itself (opening, holding, "↓", a link to a message) count in [ownScrolls]; any
 * other scroll (a drag, TalkBack, Switch Access, a mouse wheel, the keyboard) releases the anchor.
 */
@Stable
class TimelineScroll(positioned: Boolean = false, anchor: String? = null) {
    /** The timeline opened at its first row (a link's message, the first unread one or the newest). */
    var positioned by mutableStateOf(positioned)
    var anchor by mutableStateOf(anchor)

    /**
     * The user moved the list (a scroll, "↓", an own message), and whether they [wrote]. Before
     * the list is placed (only the cache's rows show), the relay's answer then places it by what
     * they did ([Timeline]). Not saved: it belongs to this opening of the screen only.
     */
    var touched by mutableStateOf(false)
        private set
    var wrote by mutableStateOf(false)
        private set

    /**
     * Messages from this time on (the "New" line's) count as read only once the list settled with
     * a row from that time or before on screen: set when the relay's answer took the list past the
     * line unseen ([Timeline]). Saved, so a return from another screen or a recreated activity
     * keeps it.
     */
    var readHold by mutableStateOf<Long?>(null)

    /** The cache's rows were placed once (at the place or the newest row): shown again, they stay where they are. Saved. */
    var cachedPlaced by mutableStateOf(false)
    var ownScrolls by mutableIntStateOf(0)
        private set

    /** Reopened places waiting for their row to reach the place ([restoreOffset]); not scrolls of the screen's own. */
    var restoring by mutableIntStateOf(0)
        private set

    /** Runs a scroll of the screen's own; a scroll that starts while none runs is the user's. */
    suspend fun own(block: suspend () -> Unit) {
        ownScrolls++
        try {
            block()
        } finally {
            ownScrolls--
        }
    }

    /** Waits for a place to come back, counted in [restoring]; only its scrolls go through [own]. */
    suspend fun restore(block: suspend () -> Unit) {
        restoring++
        try {
            block()
        } finally {
            restoring--
        }
    }

    /** The user scrolled: the list lets go of the row it held. */
    fun release() {
        anchor = null
        touched = true
    }

    /** The user went to the newest row ("↓", an own message): the list holds it. */
    fun toNewest() {
        anchor = BOTTOM
        touched = true
    }

    /** The user wrote: the list follows their message to the newest row. */
    fun sent() {
        toNewest()
        wrote = true
    }

    /** A link to a loaded message: scrolls there and keeps it at the top while rows grow. */
    suspend fun showMessage(listState: LazyListState, index: Int, key: String) {
        anchor = key
        own { listState.animateScrollToItem(index) }
    }

    companion object {
        val Saver: Saver<TimelineScroll, Any> = listSaver<TimelineScroll, Any>(
            save = { listOf(it.positioned, it.anchor.orEmpty(), it.readHold ?: NO_HOLD, it.cachedPlaced) },
            restore = { saved ->
                TimelineScroll(saved[0] as Boolean, (saved[1] as String).ifEmpty { null }).apply {
                    readHold = (saved.getOrNull(2) as? Long)?.takeIf { it != NO_HOLD }
                    cachedPlaced = saved.getOrNull(3) as? Boolean ?: false
                }
            },
        )
    }
}

@Composable
fun rememberTimelineScroll(): TimelineScroll =
    // Rows from the cache, before the list is positioned, hold the newest row; a restored scroll keeps the user's place.
    rememberSaveable(saver = TimelineScroll.Saver) { TimelineScroll(anchor = BOTTOM) }

/**
 * The timeline, oldest at the top. It opens once at the message from a link, the first unread
 * message, the place the user left it at or the newest row ([initialPlacement]); follows new rows
 * while the user is at the bottom; loads older pages near the top; tells the view model how far
 * the user got and where they are ([RoomActions.onPlace]); and shows "↓" while the newest is out
 * of sight, with the number of unread messages below.
 *
 * Rows with Markdown grow after their first frame (the renderer parses it one frame later, on the
 * main thread; a line of plain words is drawn at once, see [CommunityMarkdown]), and a lazy list
 * keeps its first row in place, so the start would slide away. The list therefore holds the
 * anchor of [scroll] until the user scrolls.
 *
 * [mark]: the screen whose first frame with its rows placed and their Markdown shown (or the reason
 * there are none) the timing marks wait for ([CommunityShownMark]).
 */
@Composable
internal fun Timeline(state: RoomScreenState, actions: RoomActions, listState: LazyListState, scroll: TimelineScroll, mark: CommunityView.Surface? = null) {
    val sends = actions.justSent
    // A message just sent is drawn in the frame after the tap, before the state has it; the list goes down to it in that frame.
    val items = sends?.rows(state.items) ?: state.items
    sends?.Drawn(state.items) {
        if (!scroll.positioned) {
            // Sent before the list was placed (its spinner, or only the cache's rows): the user's own
            // move, as an own row on the cache's rows is; the rows open at the newest row, at it.
            scroll.sent()
        } else if (items.isNotEmpty()) {
            scroll.anchor = BOTTOM
            listState.requestScrollToItem(items.lastIndex, PAST_LAST_ROW)
        }
    }
    if (items.isEmpty()) {
        // No rows to place: once the spinner gives way to the reason, that is the content.
        if (mark != null && !state.loading) CommunityShownMark(mark, ready = true)
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            if (state.loading) CircularProgressIndicator()
            else Text(state.error ?: stringResource(R.string.community_client_no_messages), textAlign = TextAlign.Center, modifier = Modifier.padding(32.dp))
        }
        return
    }
    val rows by rememberUpdatedState(items)
    val onReached by rememberUpdatedState(actions.onReached)
    val onPlace by rememberUpdatedState(actions.onPlace)
    // Only cached rows so far (offline, or the network has not answered): the anchor holds them
    // (from the start the newest, see rememberTimelineScroll, or the place the user left) until
    // the user scrolls; nothing counts as read yet.
    val cachedOnly by rememberUpdatedState(state.loading && !scroll.positioned)
    // Whether the list first showed the cache's rows (not a spinner): when the relay answers, a
    // place they did not show must not move it.
    val openedOnCache = remember { cachedOnly }
    // The frame the rows first come in already shows them where the effects below place them, or
    // at the newest row: a lazy list starts at its first row, and the effects run after that frame.
    // [1]: that frame showed a link's or a search's message, which the effects take as not seen yet.
    val opened = remember(listState) { booleanArrayOf(false, false) }
    // Where that frame shows them, until it was drawn: measured again with another height before
    // (a bar above or below the list changed in that frame), the list takes it again.
    val opening = remember(listState) { arrayOfNulls<Opening>(1) }
    // Reactions on their way are drawn at once, without a new state (PendingReactions): read here,
    // so the hold below runs for a chip they add or take away as for a new state.
    actions.reactionsOnTheWay?.count()
    SideEffect {
        if (!opened[0]) {
            opened[0] = true
            openingPlace(items, state, scroll, cachedOnly)?.let { start ->
                opened[1] = start.atFocus
                opening[0] = start
                listState.requestScrollToItem(start.index, start.offset)
            }
        } else if (holdsNewest(scroll, listState, cachedOnly)) {
            // At the newest row, a change (new rows, a reaction's chip, a line above the list) keeps it
            // right above the composer in this very frame: a lazy list keeps its first row instead.
            listState.requestScrollToItem(items.lastIndex, PAST_LAST_ROW)
        }
    }
    // The timing marks (switched on for measuring): this frame draws the rows where the opening above
    // placed them, the next one their Markdown (with rows of plain words only, the line comes a frame late).
    if (mark != null) CommunityShownMark(mark, ready = true, markdown = true)
    // The list's height changes (a line above it comes or goes, the composer grows, the keyboard):
    // at the newest row, that row stays right above the composer in the frame it changes. So does
    // the place the rows first come in, measured again in their first frame (a window measure takes
    // the list before the composer: then once more after it, with the composer's height).
    val resized = remember(listState, scroll) {
        var height = -1
        Modifier.layout { measurable, constraints ->
            val before = height
            height = constraints.maxHeight
            // Before the list measures: its layout in this frame starts from the newest row.
            if (before >= 0 && before != height) {
                val first = opening[0]
                if (first != null && !Snapshot.withoutReadObservation { listState.isScrollInProgress }) {
                    listState.requestScrollToItem(if (first.offset == PAST_LAST_ROW) Snapshot.withoutReadObservation { rows.lastIndex } else first.index, first.offset)
                } else if (Snapshot.withoutReadObservation { holdsNewest(scroll, listState, cachedOnly) }) {
                    listState.requestScrollToItem(Snapshot.withoutReadObservation { rows.lastIndex }, PAST_LAST_ROW)
                }
            }
            val placeable = measurable.measure(constraints)
            layout(placeable.width, placeable.height) { placeable.place(0, 0) }
        }.drawWithContent {
            opening[0] = null
            drawContent()
        }
    }
    // A message's Markdown shows a frame after its row came, and the row grows ([LocalMarkdownGrows]):
    // at the newest row, that frame's layout starts from it, so rows grow upwards and the newest row
    // stays right above the composer. Too late after the frame: rows pushed off screen come back
    // empty and grow again, frame after frame.
    val grows = remember(listState, scroll) {
        { if (holdsNewest(scroll, listState, cachedOnly)) listState.requestScrollToItem(rows.lastIndex, PAST_LAST_ROW) }
    }
    // Where the cache's rows were while only they showed: the relay's first page replaces them.
    var cachedView by remember { mutableStateOf<CachedView?>(null) }
    LaunchedEffect(listState) {
        snapshotFlow { if (!cachedOnly) null else viewOf(listState) }.collect { view -> if (view != null) cachedView = view }
    }
    val lastKey = items.last().key
    var shownLast by remember { mutableStateOf(lastKey) }
    // The cache's rows open at the place the user left, if they have its row and the relay's first
    // page will have it too ([cachedPlacement]): offline the list is never placed, and online it
    // then need not move when the relay answers. The anchor, which holds the cache's rows, brings
    // the row to the top; then the offset goes back.
    // Once per screen: shown again (back from a thread, a recreated activity), they stay where
    // they are, also after "↓" or an own message there.
    LaunchedEffect(Unit) {
        if (!cachedOnly || scroll.cachedPlaced) return@LaunchedEffect
        scroll.cachedPlaced = true
        if (scroll.touched || scroll.anchor != BOTTOM) return@LaunchedEffect
        val start = cachedPlacement(items, state.place, state.firstPage) ?: return@LaunchedEffect
        scroll.anchor = start.anchor
        if (start.offset > 0) restoreOffset(listState, scroll, start.anchor, start.offset) { rows }
    }
    LaunchedEffect(state.loading) {
        if (scroll.positioned || state.loading) return@LaunchedEffect
        // A scroll still running (a finger on the list, a fling) ends first: a placement under it
        // would be cut short, and where the user's ends is theirs.
        val userMoving = listState.isScrollInProgress && scroll.ownScrolls == 0
        if (listState.isScrollInProgress) snapshotFlow { listState.isScrollInProgress }.first { scrolling -> !scrolling }
        val now = rows
        // The rows the relay brought are not new rows for the list to follow.
        shownLast = now.last().key
        val anchor = scroll.anchor
        // A link's or a search's message the user has not seen yet comes first, whatever they did;
        // one the rows' first frame showed counts as not seen (the list showed it, not the user).
        // By the message's id: an own message sent from here has its local id as its row's key (ownRows).
        val unseenFocus = state.focus?.takeIf { focus ->
            val at = indexOfMessage(now, focus)
            at >= 0 && (opened[1] || listState.layoutInfo.visibleItemsInfo.none { it.key == now[at].key })
        }
        if (unseenFocus == null && scroll.touched) {
            // Where the cache's rows were; after a scroll of the user's across the answer, where it ended.
            val view = if (userMoving) viewOf(listState) else cachedView
            val atNewest = anchor == BOTTOM || (anchor == null && view?.atNewest == true)
            if (atNewest && scroll.wrote) {
                // An own message on the cache's rows: the list follows it to the newest row, as a send
                // does. Messages from the "New" line on count as read only once the list settled with
                // that line, or a row before it, on screen.
                scroll.anchor = BOTTOM
                scroll.positioned = true
                scroll.readHold = (now.firstOrNull { it is TimelineItem.Message && it.newLine } as TimelineItem.Message?)?.message?.createdAt
                return@LaunchedEffect
            }
            if (!atNewest && anchor == null && view != null && now.any { it.key == view.top }) {
                // The user moved into the middle of the cache's rows: their row stays on top.
                scroll.positioned = true
                return@LaunchedEffect
            }
        }
        // Else the usual rule: at the newest cached row ("↓", a swipe there) the "New" line or the
        // newest row; the place only where the cache's rows showed it and the user did nothing.
        val place = state.place?.takeIf { !scroll.touched && (!openedOnCache || anchor == it.key) }
        val start = initialPlacement(now, unseenFocus ?: state.focus.takeIf { !scroll.touched }, place, state.me)
        // The cache's rows show the row on top already (the place): the relay's page keeps it there.
        val onTop = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == listState.firstVisibleItemIndex }?.key == start.anchor
        scroll.anchor = start.anchor
        // A scroll of the user's that starts meanwhile cuts this one short: where it goes is theirs.
        var cut = false
        if (!onTop) scroll.own { cut = !listState.snapTo(start.index, 0) }
        if (cut) scroll.anchor = null
        scroll.positioned = true
        // Left inside a row: its top goes back above the screen's, once the row reaches that far.
        if (!cut && start.offset > 0 && !(onTop && listState.firstVisibleItemScrollOffset == start.offset)) restoreOffset(listState, scroll, start.anchor, start.offset) { rows }
    }
    LaunchedEffect(listState, scroll) {
        listState.interactionSource.interactions.collect { if (it is DragInteraction.Start) scroll.release() }
    }
    // A scroll the screen did not start is the user's: it releases the anchor. One that stops at
    // the bottom follows new rows again.
    LaunchedEffect(listState, scroll) {
        snapshotFlow { listState.isScrollInProgress to (scroll.ownScrolls == 0) }.collect { (scrolling, notOwn) ->
            if (scrolling && notOwn) scroll.release()
            else if (!scrolling && (scroll.positioned || scroll.touched) && scroll.anchor == null && !listState.canScrollForward) scroll.anchor = BOTTOM
        }
    }
    LaunchedEffect(listState, scroll) {
        // Again whenever rows come, go or change their height, or a scroll stops.
        snapshotFlow {
            if (!scroll.positioned && !cachedOnly) null
            else ListShape(scroll.anchor, listState.layoutInfo.totalItemsCount, listState.layoutInfo.visibleItemsInfo.sumOf { it.size }, listState.isScrollInProgress)
        }.collect { shape -> shape?.let { holdAnchor(listState, scroll, rows, it.anchor) } }
    }
    // How far the user got, once the list has settled: no scroll runs and no row changed for a
    // moment (rows with Markdown are empty in their first frame, until it is parsed), and a row
    // counts only once its lower edge is on screen.
    LaunchedEffect(listState, scroll) {
        snapshotFlow {
            if (!scroll.positioned || listState.isScrollInProgress || scroll.ownScrolls > 0 || scroll.restoring > 0) null
            else listState.layoutInfo.let { Reach(lastFullyShown(it), it.visibleItemsInfo.sumOf { row -> row.size }, it.totalItemsCount) }
        }.collectLatest { reach ->
            if (reach == null || reach.index < 0) return@collectLatest
            delay(SETTLE_MS)
            // Only settled: right after the relay's answer the line may show for a frame, below the
            // cache's rows, before the list follows an own message down.
            scroll.readHold?.let { hold ->
                if (!showsUpTo(listState, rows, hold)) return@collectLatest
                scroll.readHold = null
            }
            newestReached(rows, reach.index)?.let { onReached(it) }
        }
    }
    // Where the user is, once the list settled and when the screen goes: where it opens next time
    // (nothing at the newest row). Only once the list was placed or the user scrolled the cache's
    // rows: before, the place kept from the last visit stays. Again with each new newest row, the
    // same place too: after an own message the view model keeps a place only once the newest row
    // was told again (PlaceKeeper), also where the list was at the newest row before it.
    LaunchedEffect(listState, scroll) {
        snapshotFlow {
            if (!scroll.chosen || listState.isScrollInProgress || scroll.ownScrolls > 0 || scroll.restoring > 0) null
            else Settled(placeOf(listState, scroll, rows), rows.lastOrNull()?.key)
        }.collectLatest { settled ->
            if (settled == null) return@collectLatest
            delay(SETTLE_MS)
            onPlace(settled.place)
        }
    }
    DisposableEffect(listState, scroll) {
        onDispose {
            // Halfway through a scroll of the screen's own (to the place, to a link's message) or
            // while a place waits for its row, the place kept stays; a scroll to the newest row
            // ("↓", an own message) forgets it.
            if (scroll.chosen && scroll.restoring == 0 && (scroll.ownScrolls == 0 || scroll.anchor == BOTTOM)) onPlace(placeOf(listState, scroll, rows))
        }
    }
    LaunchedEffect(lastKey) {
        val before = shownLast
        shownLast = lastKey
        if (before == lastKey) return@LaunchedEffect
        // An own message on the cache's rows: the list follows it down, the user's own move.
        if (!scroll.positioned) {
            if (items.last() is TimelineItem.Outgoing) scroll.sent()
            return@LaunchedEffect
        }
        if (scroll.anchor == BOTTOM) return@LaunchedEffect
        val beforeIndex = items.indexOfFirst { it.key == before }
        val lastVisible = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1
        // Follow new rows only for a user at the bottom (or who just wrote); others get the "↓".
        val follow = items.last() is TimelineItem.Outgoing || lastVisible >= items.lastIndex - 1 ||
            (beforeIndex >= 0 && lastVisible >= beforeIndex)
        if (follow) scroll.anchor = BOTTOM
    }
    val lastVisible by remember { derivedStateOf { listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1 } }
    val nearTop by remember { derivedStateOf { listState.firstVisibleItemIndex <= 2 } }
    // Not after a failed page: only "Retry" asks again, so a refusing relay is not asked in a loop.
    LaunchedEffect(scroll.positioned, nearTop, state.hasMore, state.loadingOlder, state.olderError, items.size) {
        if (scroll.positioned && nearTop && state.hasMore && !state.loadingOlder && state.olderError == null) actions.onLoadOlder()
    }
    val canScrollDown by remember { derivedStateOf { listState.canScrollForward } }
    val coroutines = rememberCoroutineScope()
    val member = state.room?.isMember == true
    val writer = state.room?.canWrite == true
    Box(Modifier.fillMaxSize()) {
        CompositionLocalProvider(LocalMarkdownGrows provides grows) {
            LazyColumn(
                Modifier.fillMaxSize().then(resized).testTag("community_timeline"),
                state = listState,
                contentPadding = PaddingValues(vertical = 8.dp),
                // Few rows sit at the bottom, above the composer, as in every chat.
                verticalArrangement = Arrangement.Bottom,
            ) {
                items(items, key = { it.key }, contentType = ::rowType) { item ->
                    Column(Modifier.fillMaxWidth()) {
                        // A thread's head draws its day below its room chip.
                        if (item !is TimelineItem.Head) item.day?.let { DayRow(it, state.today) }
                        if (item is TimelineItem.Message && item.newLine) NewLineRow()
                        TimelineRow(item, state, actions, member, writer)
                    }
                }
            }
        }
        if (state.loadingOlder) {
            CircularProgressIndicator(Modifier.align(Alignment.TopCenter).padding(8.dp).size(24.dp), strokeWidth = 2.dp)
        } else if (state.olderError != null && state.hasMore && nearTop) {
            Surface(Modifier.align(Alignment.TopCenter).padding(8.dp), shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerHigh, shadowElevation = 2.dp) {
                OlderFailedLine(actions.onLoadOlder, Modifier.padding(start = 12.dp))
            }
        }
        if (canScrollDown) {
            val newer = newerCount(items, lastVisible, state.me, state.readUpTo)
            ToNewest(newer, Modifier.align(Alignment.BottomEnd).padding(16.dp)) {
                scroll.toNewest()
                coroutines.launch { scroll.own { listState.animateScrollToItem(items.lastIndex) } }
            }
        }
    }
}

@Composable
private fun TimelineRow(item: TimelineItem, state: RoomScreenState, actions: RoomActions, member: Boolean, writer: Boolean) {
    when (item) {
        // One branch for both: the relay's copy of an own message takes the row of the message on its way.
        is TimelineItem.Message, is TimelineItem.Outgoing -> TimelineMessage(item, state, actions, member, writer)
        is TimelineItem.Head -> ThreadHeadRow(item, state, actions, member, writer)
        is TimelineItem.Hidden -> HiddenRow(
            onShow = { actions.onShowPerson(item.author) },
            thread = item.thread,
            onOpenThread = item.thread?.let { thread -> { actions.onOpenThread(thread.rootId) } },
        )
        is TimelineItem.Notice -> NoticeRow(item.message.notice!!, item.message.createdAt, state.people, state.me)
        is TimelineItem.Joins -> JoinsRow(item.count, item.expanded) { actions.onToggleJoins(item.id) }
    }
}

/** The last row whose lower edge is on screen, or -1. */
private fun lastFullyShown(info: LazyListLayoutInfo): Int =
    info.visibleItemsInfo.lastOrNull { it.offset + it.size <= info.viewportEndOffset }?.index ?: -1

/** What "how far the user got" waits on to settle. */
private data class Reach(val index: Int, val height: Int, val rows: Int)

/** What the anchor is checked again on. */
private data class ListShape(val anchor: String?, val rows: Int, val height: Int, val scrolling: Boolean)

/** The cache's rows as the user left them: the row on top, and whether the newest row was in view. */
private data class CachedView(val top: Any?, val atNewest: Boolean)

/** Where the frame the rows first come in shows them ([openingPlace]): row [index], [offset] px past its top; [atFocus]: at a link's or a search's message. */
private data class Opening(val index: Int, val offset: Int, val atFocus: Boolean = false)

/**
 * Where the list shows its rows in the frame they first come in, the way the effects of [Timeline]
 * will place them right after: shown again, at the newest row if it holds that, else where it was;
 * the cache's rows at the place left ([cachedPlacement]) or the newest row; the relay's rows at a
 * link's or a search's message, whatever the user did on the cache's rows; after an own message
 * there at the newest row (the list comes back new after a catch-up); else at the "New" line, the
 * place left (untouched) or the newest row ([initialPlacement]). Null: where the list state
 * already is (a place kept for it).
 */
private fun openingPlace(items: List<TimelineItem>, state: RoomScreenState, scroll: TimelineScroll, cachedOnly: Boolean): Opening? {
    if (scroll.positioned) return if (scroll.anchor == BOTTOM) Opening(items.lastIndex, PAST_LAST_ROW) else null
    if (!cachedOnly) {
        val focus = state.focus?.takeIf { indexOfMessage(items, it) >= 0 }
        if (focus == null && scroll.touched && scroll.wrote && scroll.anchor == BOTTOM) return Opening(items.lastIndex, PAST_LAST_ROW)
        val start = initialPlacement(items, focus, state.place.takeIf { !scroll.touched }, state.me)
        return if (start.anchor == BOTTOM) Opening(items.lastIndex, PAST_LAST_ROW, focus != null) else Opening(start.index, start.offset, focus != null)
    }
    val start = if (!scroll.cachedPlaced && !scroll.touched && scroll.anchor == BOTTOM) cachedPlacement(items, state.place, state.firstPage) else null
    return when {
        start != null -> Opening(start.index, start.offset)
        scroll.anchor == BOTTOM -> Opening(items.lastIndex, PAST_LAST_ROW)
        else -> null
    }
}

/** The list holds the newest row now, and nothing scrolls it: whatever changes, that row stays at the bottom. */
private fun holdsNewest(scroll: TimelineScroll, listState: LazyListState, cachedOnly: Boolean): Boolean =
    scroll.anchor == BOTTOM && (scroll.positioned || cachedOnly) && !listState.isScrollInProgress

/** Where the list is now ([CachedView]). */
private fun viewOf(listState: LazyListState): CachedView =
    CachedView(listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == listState.firstVisibleItemIndex }?.key, atNewest = !listState.canScrollForward)

/**
 * Whether the list shows the first row from [time] on, or a row above it. Found by time, not by
 * key: the "New" line's message may since have become a hidden person's row or gone, and the row
 * after it counts then. Then by its place, not by the times on screen: several rows can share the
 * line's second (a burst from a bot or a bridge), and those below the line do not end the hold.
 * Without such a row nothing skipped is left.
 */
private fun showsUpTo(listState: LazyListState, rows: List<TimelineItem>, time: Long): Boolean {
    val first = rows.indexOfFirst { row -> newestReached(listOf(row), 0)?.let { it >= time } == true }
    return first < 0 || listState.layoutInfo.visibleItemsInfo.any { it.index <= first }
}

/** [TimelineScroll.readHold] saved as none. */
private const val NO_HOLD = -1L

/** The place of a list that settled, with its newest row's key; null as a whole while it moves. */
private data class Settled(val place: TimelinePlace?, val newest: String?)

/** Where the list is now is the user's: it was placed, or the user moved the cache's rows (a scroll, "↓", an own message). */
private val TimelineScroll.chosen: Boolean get() = positioned || touched

/** Where the user is ([timelinePlace]): the first row on screen and how far past its top; nothing at the newest row. */
private fun placeOf(listState: LazyListState, scroll: TimelineScroll, rows: List<TimelineItem>): TimelinePlace? =
    timelinePlace(rows, listState.firstVisibleItemIndex, listState.firstVisibleItemScrollOffset, atNewest = scroll.anchor == BOTTOM || !listState.canScrollForward)

/**
 * Scrolls row [key] [offset] px past its top, where the user left it. A row with Markdown is short
 * in its first frame (the renderer parses it a frame later), and a list scrolled past a row's end
 * goes on to the next row, which the anchor would then snap back to the row's top. So this waits
 * until the row reaches below [offset]: its top then stays where the user saw it, however the row
 * grows. A hold of the anchor decided on an older layout may still put the row's top back: then
 * once more, [RESTORE_TRIES] times at most. If the row does not get there within [RESTORE_MS], it
 * stays with its top at the list's top. Only the snaps are scrolls of the screen's own: any scroll
 * by the user while it waits (a drag, TalkBack, a keyboard, a mouse wheel) lets go of the row and
 * ends the wait.
 */
private suspend fun restoreOffset(listState: LazyListState, scroll: TimelineScroll, key: String, offset: Int, rows: () -> List<TimelineItem>) = scroll.restore {
    var tries = 0
    withTimeoutOrNull(RESTORE_MS) {
        // Again on every layout and when the anchor changes, until the list shows the place or there is nothing to put back.
        snapshotFlow { listState.layoutInfo to scroll.anchor }.first { (layout, anchor) ->
            val index = rows().indexOfFirst { it.key == key }
            val size = layout.visibleItemsInfo.firstOrNull { it.key == key }?.size ?: 0
            when {
                index < 0 || anchor != key || tries >= RESTORE_TRIES -> true
                listState.firstVisibleItemIndex == index && listState.firstVisibleItemScrollOffset == offset -> true
                size > offset -> {
                    tries++
                    scroll.own { listState.snapTo(index, offset) }
                    false
                }
                else -> false
            }
        }
    }
}

/**
 * Scrolls to row [index], [offset] px past its top. Another scroll (the anchor's hold) may cut it
 * short: false then, and the caller tries again on the next layout. The caller's own end still
 * ends it.
 */
private suspend fun LazyListState.snapTo(index: Int, offset: Int): Boolean = try {
    scrollToItem(index, offset)
    true
} catch (e: CancellationException) {
    currentCoroutineContext().ensureActive()
    false
}

/** How often [restoreOffset] puts the place back at most. */
private const val RESTORE_TRIES = 3

/** How long a reopened timeline waits for the row it was left in to reach the place ([restoreOffset]). */
internal const val RESTORE_MS = 1_000L

/** The anchor that keeps the newest row of the timeline in view. */
internal const val BOTTOM = "timeline-bottom"

/** How long the list must stay still before the rows on screen count as read. */
internal const val SETTLE_MS = 300L

/** Puts the list back at [key]: that row at the top (if the rows below fill the screen), or the newest row for [BOTTOM]. */
private suspend fun holdAnchor(listState: LazyListState, scroll: TimelineScroll, rows: List<TimelineItem>, key: String?) {
    // Never against a scroll that runs; the next change in the rows comes back here.
    if (key == null || rows.isEmpty() || listState.isScrollInProgress) return
    if (key == BOTTOM) {
        // Past the last row: the list stops with that row's lower edge at the screen's.
        if (listState.canScrollForward) scroll.own { listState.scrollToItem(rows.lastIndex, PAST_LAST_ROW) }
        return
    }
    val index = rows.indexOfFirst { it.key == key }.takeIf { it >= 0 } ?: return
    val shown = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == index }
    if (shown == null || (shown.offset > 0 && listState.canScrollForward)) scroll.own { listState.scrollToItem(index) }
}

private const val PAST_LAST_ROW = 100_000

/** "↓" to the newest message, with how many unread messages by others are below; none: a plain arrow. */
@Composable
private fun ToNewest(newer: Int, modifier: Modifier, onClick: () -> Unit) {
    BadgedBox(
        modifier = modifier.testTag("community_to_newest"),
        badge = {
            if (newer > 0) {
                Badge(containerColor = OrangeAccent, contentColor = CruxCoachDesign.colors.onBrandAccent, modifier = Modifier.testTag("community_to_newest_count")) {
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
