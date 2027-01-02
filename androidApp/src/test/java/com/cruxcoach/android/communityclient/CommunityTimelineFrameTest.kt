package com.cruxcoach.android.communityclient

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import com.cruxcoach.communityclient.ChannelType
import com.cruxcoach.communityclient.CommunityChannel
import com.cruxcoach.communityclient.CommunityMessage
import com.cruxcoach.communityclient.RoomListItem
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Device round 3d, G3d-1: a room or thread opened cold shows its title and a spinner until the
 * room is known; then its chips, its composer and its rows come in one frame. When the window was
 * measured again in that frame (on the phone, during a cold start), the list was measured as if
 * the composer were not there: its newest row stood under the composer, and a frame later all rows
 * moved up by the composer's height. Every layout of the list here is checked: from the first with
 * rows on, the list has its final height and holds the newest row (or the search's message) where
 * it stays. Frame by frame, with the clock stopped. Invented content, no network.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "en-w320dp-h640dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CommunityTimelineFrameTest {
    @get:Rule
    val compose = createComposeRule()

    private val me = "b0".repeat(32)
    private val mira = "a1".repeat(32)
    private val t0 = 1_780_000_000L
    private val room = RoomListItem(
        CommunityChannel(
            id = "room-1", name = "boulder-treff", type = ChannelType.STREAM, about = "", topic = null, isPrivate = false,
            isHidden = false, isArchived = false, joinRole = "member", labels = emptyList(), creator = null, createdAt = null, revisionAt = 1,
        ),
        isMember = true, lastActivityAt = null, myRole = "member",
    )
    private val words = "Wer kommt morgen an die Wand, und wer bringt das lange Seil mit?"

    private fun messages(count: Int = 40) = (0 until count).map { n ->
        CommunityMessage(n.toString(16).padStart(64, '0'), room.channel.id, mira, t0 + n * 60L, 9, "Treffen $n: $words", null, false, emptyList())
    }

    /** Cold, before the room list: the title from the notification's state, "Connecting", a spinner; no chips, no composer. */
    private val cold = RoomScreenState(
        channelId = room.channel.id, header = RoomHeader(name = room.channel.name), loading = true, me = me, today = t0 / 86_400,
        connection = ConnectionProblem.CONNECTING, beforeContent = true,
    )

    /** The room came with the relay's rows: its chips (members, the bell) and the composer too. */
    private fun withRoom(rows: List<CommunityMessage>, focus: String? = null) = RoomScreenState(
        channelId = room.channel.id, room = room, header = roomHeader(room, null, null, t0).copy(members = 5), loading = false, me = me,
        today = t0 / 86_400, readUpTo = rows.last().createdAt, focus = focus, notifyLevel = RoomNotifyLevel.MENTIONS,
        items = buildTimeline(rows, emptyMap(), emptyList(), me, rows.last().createdAt, emptySet(), emptySet()) { it / 86_400 },
    )

    private var list: LazyListState? = null
    private var shown by mutableStateOf(RoomScreenState())
    private var thread by mutableStateOf<ThreadScreenState?>(null)

    /** Each change adds or takes away a node around the screen: the window is measured again in that frame, as Android does now and then. */
    private var window by mutableIntStateOf(0)

    private val layouts = ListLayouts { list }

    /** The number of the list's layouts each time the screen was placed: at the end of each pass that measured it from outside. */
    private val placed = mutableListOf<Int>()

    @After
    fun end() = layouts.close()

    private fun open(threadToo: Boolean = false) {
        shown = cold
        if (threadToo) thread = ThreadScreenState(cold, rootId = "0".repeat(64))
        compose.setContent {
            list = rememberLazyListState()
            Box(
                Modifier.layout { measurable, constraints ->
                    val placeable = measurable.measure(constraints)
                    layout(placeable.width, placeable.height) {
                        placed += layouts.mark()
                        placeable.place(0, 0)
                    }
                },
            ) {
                val t = thread
                if (t == null) CommunityRoomContent(shown, RoomActions(), listState = list!!)
                else CommunityThreadContent(t, RoomActions(), listState = list!!)
                // A node added around the screen in the frame the change comes: the screen is
                // measured from outside in that frame, child after child, as a window measure does.
                if (window % 2 == 1) Spacer(Modifier)
            }
        }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
    }

    private var frame = 0

    private fun nextFrame() {
        layouts.stage = "wait ${frame + 1}"
        compose.waitForIdle()
        layouts.stage = "frame ${++frame}"
        compose.mainClock.advanceTimeByFrame()
        layouts.stage = "after $frame"
    }

    /** [change] in one frame, with the window measured again in it; the list's layouts from then on. */
    private fun comes(change: () -> Unit): List<ListLayouts.Layout> {
        val from = layouts.mark()
        compose.runOnIdle {
            change()
            window++
        }
        repeat(6) { nextFrame() }
        return layouts.since(from).also { assertTrue("the rows came", it.isNotEmpty()) }
    }

    /** Every layout has the list's final height: none measured against the bars of an earlier frame. */
    private fun assertFinalHeight(made: List<ListLayouts.Layout>) {
        val settled = made.last().height
        made.forEachIndexed { n, layout -> assertEquals("layout ${n + 1} of ${made.size}; all: ${made.joinToString { it.brief }}", settled, layout.height) }
    }

    /** The list ends where the composer starts: nothing of the newest row under it. */
    private fun assertListEndsAtTheComposer() {
        val listBottom = compose.onNodeWithTag("community_timeline").getBoundsInRoot().bottom
        val fieldTop = compose.onNodeWithTag("community_composer").getBoundsInRoot().top
        assertTrue("list bottom $listBottom, field top $fieldTop", listBottom <= fieldTop)
    }

    @Test
    fun aRoomOpenedCold_itsRowsComeWithTheComposer_atTheNewestRow_inEveryLayout() {
        open()
        val made = comes { shown = withRoom(messages()) }
        assertFinalHeight(made)
        made.forEachIndexed { n, layout -> assertTrue("layout ${n + 1} holds the newest row; all: ${made.joinToString { it.brief }}", layout.atNewest) }
        assertListEndsAtTheComposer()
    }

    /**
     * The room was known, the rows not yet; they come in the frame the composer grows (here a line
     * under it). The window measure takes the list before the composer, with the height of the
     * frame before, and once more after it: the layout that frame ends with, the one drawn, has
     * the list's final height and the newest row right above the composer.
     */
    @Test
    fun theComposerGrowingInTheFrameTheRowsCome_theDrawnLayoutHoldsTheNewestRowAboveIt() {
        val rows = messages()
        open()
        compose.runOnIdle { shown = withRoom(rows).copy(items = emptyList(), loading = true) }
        repeat(3) { nextFrame() }
        val from = layouts.mark()
        val passes = placed.size
        val made = comes { shown = withRoom(rows).copy(sendError = PublishError.NETWORK) }
        // The window measure's pass in the frame the rows come: its last layout is what that frame
        // draws (whatever the effects after it do). Then the last layout of each step of the test.
        val firstFrame = layouts.between(from, placed[passes]).last()
        val drawn = listOf(firstFrame) + made.groupBy { it.stage }.values.map { it.last() }
        assertFinalHeight(drawn)
        drawn.forEachIndexed { n, layout -> assertTrue("drawn layout ${n + 1} holds the newest row; all: ${made.joinToString { it.brief }}", layout.atNewest) }
        assertListEndsAtTheComposer()
    }

    @Test
    fun aSearchResult_inARoomOpenedCold_comesAtItsMessage_inEveryLayout() {
        val rows = messages()
        open()
        val made = comes { shown = withRoom(rows, focus = rows[12].id) }
        assertFinalHeight(made)
        val settled = made.last().topOf(12)
        assertEquals("the message on top", 12, compose.runOnIdle { list!!.firstVisibleItemIndex })
        made.forEachIndexed { n, layout -> assertEquals("layout ${n + 1}; all: ${made.joinToString { it.brief }}", settled, layout.topOf(12)) }
    }

    @Test
    fun aThreadOpenedCold_itsRowsComeWithTheComposer_atTheNewestRow_inEveryLayout() {
        val rows = messages(count = 30)
        open(threadToo = true)
        val replies = withRoom(rows).let { it.copy(items = buildThreadTimeline(rows.first(), rows.drop(1), emptyList(), me, rows.last().createdAt, emptySet()) { d -> d / 86_400 }) }
        val made = comes { thread = ThreadScreenState(replies, rootId = rows.first().id) }
        assertFinalHeight(made)
        made.forEachIndexed { n, layout -> assertTrue("layout ${n + 1} holds the newest row; all: ${made.joinToString { it.brief }}", layout.atNewest) }
        assertListEndsAtTheComposer()
    }
}
