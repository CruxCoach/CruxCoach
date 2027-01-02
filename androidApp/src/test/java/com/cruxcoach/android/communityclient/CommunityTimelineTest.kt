package com.cruxcoach.android.communityclient

import android.app.Application
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.performSemanticsAction
import com.cruxcoach.communityclient.ChannelType
import com.cruxcoach.communityclient.CommunityChannel
import com.cruxcoach.communityclient.CommunityMessage
import com.cruxcoach.communityclient.OutgoingMessage
import com.cruxcoach.communityclient.OutgoingState
import com.cruxcoach.communityclient.RoomListItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The timeline on a small phone: how far it reports the user got, the "↓" count, and which
 * scrolls release the row it holds; rows from the offline cache, held at the newest until the
 * user scrolls, also when the screen is made again. Plain texts, invented content, no network.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "en-w320dp-h640dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CommunityTimelineTest {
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

    /** Forty messages a minute apart, the authors taking turns. */
    private val messages = (0 until 40).map { n ->
        CommunityMessage(n.toString(16).padStart(64, '0'), room.channel.id, if (n % 2 == 0) mira else "c2".repeat(32), t0 + n * 60L, 9, "Nachricht $n", null, false, emptyList())
    }

    private fun state(readMark: Long, readUpTo: Long = readMark): RoomScreenState {
        val items = buildTimeline(messages, emptyMap(), emptyList(), me, readMark, emptySet(), emptySet()) { it / 86_400 }
        return RoomScreenState(channelId = room.channel.id, room = room, items = items, loading = false, me = me, today = t0 / 86_400, readUpTo = readUpTo)
    }

    /** The rows the offline cache had, before the relay answered: still loading, no read mark taken yet, offline. */
    private fun cached(readUpTo: Long): RoomScreenState {
        val items = buildTimeline(messages, emptyMap(), emptyList(), me, null, emptySet(), emptySet()) { it / 86_400 }
        return RoomScreenState(
            channelId = room.channel.id, room = room, items = items, loading = true, me = me, today = t0 / 86_400, readUpTo = readUpTo,
            connection = ConnectionProblem.OFFLINE,
        )
    }

    @Test
    fun aCachedRoom_holdsTheNewest_untilTheUserScrolls_andARestoredScreenKeepsTheirPlace() {
        val restoration = StateRestorationTester(compose)
        var scroll: TimelineScroll? = null
        restoration.setContent {
            val s = rememberTimelineScroll()
            scroll = s
            CommunityRoomContent(cached(readUpTo = messages.last().createdAt), RoomActions(), scroll = s)
        }
        compose.waitForIdle()
        assertEquals(BOTTOM, scroll?.anchor)
        compose.onNodeWithTag("community_to_newest").assertDoesNotExist()

        compose.onNodeWithTag("community_timeline").performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, -100_000f) }
        compose.waitForIdle()
        assertNull(scroll?.anchor)
        compose.onNodeWithTag("community_to_newest").assertExists()

        // Back from a thread, turned, or another font size: the screen is made again from what it saved.
        restoration.emulateSavedInstanceStateRestore()
        compose.waitForIdle()
        assertNull("the user's place stays", scroll?.anchor)
        assertFalse(scroll?.positioned ?: true)
        compose.onNodeWithTag("community_to_newest").assertExists()
    }

    @Test
    fun aCachedRoom_readToTheEndBefore_countsNothingOnTheArrow_andMovesNoMark() {
        val marks = mapOf(room.channel.id to messages.last().createdAt)
        // While only the cache shows there is no read mark yet: the stored one counts, untouched.
        val readUpTo = shownReadUpTo(readMark = null, reachedUpTo = 0, marks = marks, channelId = room.channel.id, now = t0 + 3_600)
        assertEquals(messages.last().createdAt, readUpTo)
        assertEquals(messages[30].createdAt, shownReadUpTo(messages[30].createdAt, messages[20].createdAt, marks, room.channel.id, t0 + 3_600))
        assertTrue("without the stored mark every message by others would count", newerCount(cached(0).items, 0, me, 0) > 0)
        val reached = mutableListOf<Long>()
        compose.setContent {
            CommunityRoomContent(cached(readUpTo), RoomActions(onReached = { reached += it }), scroll = rememberTimelineScroll())
        }
        compose.waitForIdle()
        compose.onNodeWithTag("community_timeline").performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, -100_000f) }
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(2 * SETTLE_MS)
        compose.waitForIdle()
        compose.onNodeWithTag("community_to_newest").assertExists()
        compose.onNodeWithTag("community_to_newest_count").assertDoesNotExist()
        assertTrue("a cached view reports nothing read", reached.isEmpty())
    }

    @Test
    fun aFailedFirstPage_underCachedRows_showsTheConnectionLine() {
        assertEquals(ConnectionProblem.OFFLINE, firstPageProblem(loading = true, error = "query: HTTP 500"))
        assertNull(firstPageProblem(loading = false, error = "query: HTTP 500"))
        assertNull(firstPageProblem(loading = true, error = null))
    }

    /**
     * A message that failed for want of a connection says "offline" while the session is down;
     * connected again, one that is still there did not go by itself (device test picture 40):
     * it says "not sent", next to "Retry".
     */
    @Test
    fun aMessageThatFailedOffline_saysNotSent_onceConnected() {
        val failed = OutgoingMessage("local-1", room.channel.id, "Wer kommt mit?", emptyList(), t0, state = OutgoingState.FAILED, error = "offline: not sent")
        val items = buildTimeline(emptyList(), emptyMap(), listOf(failed), me, null, emptySet(), emptySet()) { it / 86_400 }
        var problem by mutableStateOf<ConnectionProblem?>(ConnectionProblem.OFFLINE)
        compose.setContent {
            CommunityRoomContent(RoomScreenState(channelId = room.channel.id, room = room, items = items, loading = false, me = me, today = t0 / 86_400, connection = problem), RoomActions())
        }
        val reason = { text: String -> hasText(text) and hasAnyAncestor(hasTestTag("community_outgoing_failed")) }
        compose.onNode(reason("offline"), useUnmergedTree = true).assertIsDisplayed()
        problem = null
        compose.onNode(reason("not sent"), useUnmergedTree = true).assertIsDisplayed()
        compose.onAllNodes(reason("offline"), useUnmergedTree = true).assertCountEquals(0)
        compose.onNodeWithTag("community_outgoing_retry").assertIsDisplayed()
    }

    @Test
    fun openedAtTheNewLine_marksOnlyWhatIsFullyOnScreen_onceTheListSettled() {
        val reached = mutableListOf<Long>()
        compose.setContent { CommunityRoomContent(state(readMark = messages[2].createdAt), RoomActions(onReached = { reached += it })) }
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(2 * SETTLE_MS)
        compose.waitUntil(5_000) { reached.isNotEmpty() }
        val newest = reached.max()
        assertTrue("the rows below the screen stay unread: $newest", newest < messages[20].createdAt)
        assertTrue("the first unread rows on screen are read: $newest", newest >= messages[3].createdAt)
    }

    @Test
    fun toNewest_inARoomReadToTheEnd_showsNoCount() {
        val read = state(readMark = messages[2].createdAt, readUpTo = messages.last().createdAt)
        compose.setContent { CommunityRoomContent(read.copy(focus = read.items.first().key), RoomActions()) }
        compose.waitForIdle()
        compose.onNodeWithTag("community_to_newest").assertExists()
        compose.onNodeWithTag("community_to_newest_count").assertDoesNotExist()
    }

    @Test
    fun aScrollTheScreenDidNotStart_releasesTheHeldRow_aLinkHoldsItsMessage() {
        val scroll = TimelineScroll()
        lateinit var list: LazyListState
        lateinit var scope: CoroutineScope
        compose.setContent {
            list = androidx.compose.foundation.lazy.rememberLazyListState()
            scope = androidx.compose.runtime.rememberCoroutineScope()
            CommunityRoomContent(state(readMark = messages[2].createdAt), RoomActions(), listState = list, scroll = scroll)
        }
        compose.waitForIdle()
        assertTrue(scroll.positioned)
        assertEquals("opened at the first unread message", messages[3].id, scroll.anchor)

        // A scroll as TalkBack does it, no touch: the list no longer holds a row and stays where it went.
        compose.onNodeWithTag("community_timeline").performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, -100_000f) }
        compose.waitForIdle()
        assertNull(scroll.anchor)
        assertEquals(0, list.firstVisibleItemIndex)

        // A link to a loaded message: scrolled there by the screen, which then holds it.
        compose.runOnIdle { scope.launch { scroll.showMessage(list, 15, messages[15].id) } }
        compose.waitForIdle()
        assertEquals(messages[15].id, scroll.anchor)
        assertEquals(15, list.firstVisibleItemIndex)
    }
}
