package com.cruxcoach.android.communityclient

import android.app.Application
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTextInput
import com.cruxcoach.communityclient.ChannelType
import com.cruxcoach.communityclient.CommunityChannel
import com.cruxcoach.communityclient.CommunityMessage
import com.cruxcoach.communityclient.OutgoingMessage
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
 * A room opens: its title, chips and composer stand while nothing came yet, and the frame its rows
 * come in shows them where the list opens (the newest row, the place left, a search's message, the
 * "New" line), never its first row; rows that grow after their first frame (Markdown) grow upwards
 * while the newest row holds. Frame by frame, with the clock stopped. Invented content, no network.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "en-w320dp-h640dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CommunityTimelineOpeningTest {
    @get:Rule
    val compose = createComposeRule()

    private val me = "b0".repeat(32)
    private val mira = "a1".repeat(32)
    private val jonas = "c2".repeat(32)
    private val t0 = 1_780_000_000L
    private val room = RoomListItem(
        CommunityChannel(
            id = "room-1", name = "boulder-treff", type = ChannelType.STREAM, about = "", topic = null, isPrivate = false,
            isHidden = false, isArchived = false, joinRole = "member", labels = emptyList(), creator = null, createdAt = null, revisionAt = 1,
        ),
        isMember = true, lastActivityAt = null, myRole = "member",
    )
    private val words = "Wer kommt morgen an die Wand, und wer bringt das lange Seil mit?"

    /** [count] messages a minute apart, several lines each; with [markdown], each is empty in its first frame. */
    private fun messages(markdown: Boolean, count: Int = 40) = (0 until count).map { n ->
        val text = if (markdown) "**Treffen $n** $words $words" else "Treffen $n: $words $words"
        CommunityMessage(n.toString(16).padStart(64, '0'), room.channel.id, if (n % 2 == 0) mira else jonas, t0 + n * 60L, 9, text, null, false, emptyList())
    }

    /** As the view model hands it: [loading] with rows is the cache's; read up to [readMark]. */
    private fun state(
        rows: List<CommunityMessage>,
        loading: Boolean = false,
        place: TimelinePlace? = null,
        readMark: Long = rows.lastOrNull()?.createdAt ?: t0,
        focus: String? = null,
        outgoing: List<OutgoingMessage> = emptyList(),
    ) = RoomScreenState(
        channelId = room.channel.id, room = room, header = roomHeader(room, null, null, t0), loading = loading, me = me, today = t0 / 86_400, readUpTo = readMark, place = place, focus = focus,
        items = buildTimeline(rows, emptyMap(), outgoing, me, readMark.takeIf { !loading }, emptySet(), emptySet()) { it / 86_400 },
    )

    private var list: LazyListState? = null
    private var shown by mutableStateOf(RoomScreenState())

    /** The screen shown again with its list state and scroll as saved (back from a thread, a recreated activity, after process death). */
    private var again by mutableStateOf<Pair<LazyListState, TimelineScroll>?>(null)

    private val layouts = ListLayouts { list }

    @After
    fun end() = layouts.close()

    /** The room as it opens: nothing came yet (title, chips, composer and a spinner), then the clock stops. */
    private fun open() {
        shown = state(emptyList(), loading = true)
        compose.setContent {
            val back = again
            if (back == null) {
                list = rememberLazyListState()
                CommunityRoomContent(shown, RoomActions(), listState = list!!)
            } else {
                key(back) { CommunityRoomContent(shown, RoomActions(), listState = back.first, scroll = back.second) }
            }
        }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
    }

    /** One frame, after the changes so far reached the composition (on the phone the snapshot's apply runs before the next frame). */
    private var frame = 0

    private fun nextFrame() {
        layouts.stage = "wait ${frame + 1}"
        compose.waitForIdle()
        layouts.stage = "frame ${++frame}"
        compose.mainClock.advanceTimeByFrame()
        layouts.stage = "after $frame"
    }

    /** [next] comes; the list's layouts from then on, a few frames long, the first with the rows first. */
    private fun comes(next: RoomScreenState, frames: Int = 6): List<ListLayouts.Layout> {
        val from = layouts.mark()
        compose.runOnIdle { shown = next }
        repeat(frames) { nextFrame() }
        return layouts.since(from).also { assertTrue("the rows came", it.isNotEmpty()) }
    }

    /** Where the list is now, settled. */
    private val place get() = compose.runOnIdle { list!!.firstVisibleItemIndex to list!!.firstVisibleItemScrollOffset }

    /** Every layout with rows held the newest row at the bottom, the first one too: never the first rows, never a jump. */
    private fun assertAtNewest(made: List<ListLayouts.Layout>) {
        made.forEachIndexed { n, layout ->
            assertTrue("layout ${n + 1} of ${made.size} holds the newest row (rows ${layout.rows.map { it.first }}); all: ${made.joinToString { it.brief }}", layout.atNewest)
        }
    }

    /** The first layout with rows showed row [index] where the list settled with it: no other place first, no jump after. */
    private fun assertOpenedWhereItSettled(made: List<ListLayouts.Layout>, index: Int) {
        val settled = made.last().topOf(index)
        assertTrue("row $index on screen", settled != null)
        made.forEachIndexed { n, layout -> assertEquals("layout ${n + 1} of ${made.size}: row $index; all: ${made.joinToString { it.brief }}", settled, layout.topOf(index)) }
    }

    @Test
    fun beforeAnything_came_theTitleAndTheComposerStand() {
        open()
        // As the view model gives it before anything came: the room from the list, no rows yet.
        compose.runOnIdle { shown = state(emptyList(), loading = true).copy(notifyLevel = RoomNotifyLevel.MENTIONS) }
        nextFrame()
        compose.onNodeWithTag("community_room_title").assertExists()
        assertTrue(compose.onAllNodes(hasText("#boulder-treff")).fetchSemanticsNodes().isNotEmpty())
        compose.onNodeWithTag("community_composer").assertExists()
        compose.onNodeWithTag("community_room_chips").assertExists()
    }

    /** Before anything of the room came, the field takes text but the send button waits: a message sent then would not show. */
    @Test
    fun beforeAnything_came_theComposerTakesText_butDoesNotSendYet() {
        open()
        compose.runOnIdle { shown = state(emptyList(), loading = true).copy(beforeContent = true) }
        nextFrame()
        compose.onNodeWithTag("community_composer").performTextInput("Ich komme um acht")
        nextFrame()
        compose.onNodeWithTag("community_send").assertIsNotEnabled()
        // The cache's rows came: it sends.
        compose.runOnIdle { shown = state(messages(markdown = false), loading = true) }
        nextFrame()
        compose.onNodeWithTag("community_send").assertIsEnabled()
    }

    /** A forum offers no new topic before its first content (it would not show), and does once that came. */
    @Test
    fun aForum_beforeAnything_came_offersNoNewTopic() {
        val ideas = room.copy(channel = room.channel.copy(id = "forum-1", name = "ideen", type = ChannelType.FORUM))
        open()
        compose.runOnIdle { shown = RoomScreenState(channelId = "forum-1", room = ideas, isForum = true, header = roomHeader(ideas, null, null, t0), me = me, beforeContent = true) }
        nextFrame()
        compose.onNodeWithTag("community_new_topic").assertDoesNotExist()
        compose.runOnIdle { shown = shown.copy(beforeContent = false) }
        nextFrame()
        compose.onNodeWithTag("community_new_topic").assertExists()
    }

    /** Before, the first frame with rows showed the room's first rows (its first day, the bot's welcome), and the newest a frame or more later. */
    @Test
    fun theRelaysRows_comeInAtTheNewestRow_inTheirFirstFrame() {
        open()
        assertAtNewest(comes(state(messages(markdown = false))))
    }

    @Test
    fun theCachesRows_comeInAtTheNewestRow_inTheirFirstFrame() {
        open()
        assertAtNewest(comes(state(messages(markdown = false), loading = true)))
        // The relay's answer, the same rows: nothing moves.
        assertAtNewest(comes(state(messages(markdown = false))))
    }

    /** #255: the cache's rows at the place left, to the pixel, in their first frame; the relay's answer moves nothing. */
    @Test
    fun theCachesRows_comeInAtThePlaceLeft_inTheirFirstFrame() {
        val rows = messages(markdown = false)
        val kept = TimelinePlace(rows[30].id, 5, rows.last().createdAt)
        open()
        val cached = comes(state(rows, loading = true, place = kept))
        assertEquals(30 to 5, place)
        assertOpenedWhereItSettled(cached, 30)
        val answered = comes(state(rows, place = kept))
        assertEquals(30 to 5, place)
        assertOpenedWhereItSettled(cached + answered, 30)
    }

    @Test
    fun theRelaysRows_comeInAtThePlaceLeft_inTheirFirstFrame() {
        val rows = messages(markdown = false)
        open()
        val made = comes(state(rows, place = TimelinePlace(rows[12].id, 7, rows.last().createdAt)))
        assertEquals(12 to 7, place)
        assertOpenedWhereItSettled(made, 12)
    }

    @Test
    fun aSearchResult_comesInAtItsMessage_inTheFirstFrame() {
        val rows = messages(markdown = false)
        open()
        val made = comes(state(rows, focus = rows[5].id))
        assertEquals(5 to 0, place)
        assertOpenedWhereItSettled(made, 5)
    }

    @Test
    fun unreadMessages_comeInAtTheNewLine_inTheFirstFrame() {
        val rows = messages(markdown = false)
        open()
        val made = comes(state(rows, readMark = rows[20].createdAt))
        assertEquals("the first unread message on top", 21 to 0, place)
        assertOpenedWhereItSettled(made, 21)
    }

    /**
     * Rows with Markdown are empty in their first frame and grow in a later one: the newest row stays
     * at the bottom in every frame. Before, the rows pushed it under the composer for a frame, then
     * the list jumped back down.
     */
    @Test
    fun markdownRowsGrowing_leaveTheNewestRowAtTheBottom_inEveryFrame() {
        val rows = messages(markdown = true)
        open()
        val made = comes(state(rows), frames = 8)
        assertAtNewest(made)
        assertTrue("they grew", made.first().rows.size > made.last().rows.size)
        assertTrue("grown", compose.onAllNodes(hasText("Treffen 39", substring = true), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty())
    }

    /**
     * Review of the device round 3b fixes (D-regress-1): a room shown again (back from a thread, a
     * recreated activity, after process death) whose list held the newest row opens there in its
     * first frame, also when its saved place no longer reaches that row because a message came
     * meanwhile. Before, that frame showed the saved place with the newest row under the composer,
     * and the anchor pulled it up a frame or two later.
     */
    @Test
    fun shownAgainAtTheNewestRow_comesInThere_inTheFirstFrame_afterARowCameMeanwhile() {
        val rows = messages(markdown = false, count = 41)
        open()
        assertAtNewest(comes(state(rows.dropLast(1))))
        val (index, offset) = place
        val from = layouts.mark()
        compose.runOnIdle {
            // The list state and scroll as saved (placed, holding the newest row); one row more now.
            val saved = LazyListState(index, offset)
            list = saved
            again = saved to TimelineScroll(positioned = true, anchor = BOTTOM)
            shown = state(rows)
        }
        repeat(6) { nextFrame() }
        val made = layouts.since(from)
        assertEquals("the first layout has the new row; all: ${made.joinToString { it.brief }}", rows.size, made.firstOrNull()?.total)
        assertAtNewest(made)
    }

    /** The relay's page needs older pages first ([needsOlderBeforePlacing]): the spinner, and the list comes back new. */
    private fun catchingUp() {
        compose.runOnIdle { shown = state(emptyList(), loading = true) }
        repeat(2) { nextFrame() }
    }

    /** The user's message, written while only the cache's rows showed. */
    private val mine = OutgoingMessage("local-1", room.channel.id, "Ich bringe das lange Seil mit.", emptyList(), t0 + 45 * 60L)

    /**
     * Device round 3b review: the user wrote on the cache's rows, and the relay's page then needed
     * older pages first, so the list came back new. Its first frame showed the "New" line, and the
     * list jumped to the own message a frame or two later; now it comes back there at once.
     */
    @Test
    fun anOwnMessageOnTheCachesRows_comesBackAtTheNewestRow_afterACatchUp() {
        val rows = messages(markdown = false)
        open()
        comes(state(rows.take(30), loading = true))
        comes(state(rows.take(30), loading = true, outgoing = listOf(mine)))
        catchingUp()
        // Every row is unread since a mark before the page: the "New" line on its first row.
        assertAtNewest(comes(state(rows, readMark = t0 - 60, outgoing = listOf(mine))))
    }

    /** As above, opened from a search: its message comes first, in the first frame, and stays there. */
    @Test
    fun aSearchResult_comesBackAtItsMessage_afterTheUserWroteAndACatchUp() {
        val rows = messages(markdown = false)
        open()
        comes(state(rows.take(30), loading = true, focus = rows[5].id))
        comes(state(rows.take(30), loading = true, focus = rows[5].id, outgoing = listOf(mine)))
        catchingUp()
        val made = comes(state(rows, readMark = t0 - 60, focus = rows[5].id, outgoing = listOf(mine)))
        assertEquals(5 to 0, place)
        assertOpenedWhereItSettled(made, 5)
    }

    /**
     * Device round 3b review: an edit makes the newest message's Markdown taller. The row grows a
     * frame after the new text came, when the renderer has parsed it; the newest row stays at the
     * bottom in every frame. Before, the timeline was told in the frame the text came, while the
     * old Markdown still showed, and the newest row slid under the composer for a frame.
     */
    @Test
    fun anEditMakingTheNewestMarkdownTaller_leavesItAtTheBottom_inEveryFrame() {
        val rows = messages(markdown = true)
        open()
        comes(state(rows), frames = 10)
        val longer = rows.last().copy(content = "**Treffen 39** " + List(4) { words }.joinToString(" "))
        val made = comes(state(rows.dropLast(1) + longer), frames = 6)
        assertAtNewest(made)
        assertTrue("it grew: ${made.joinToString { it.brief }}", made.last().rows.last().third > made.first().rows.last().third)
    }
}
