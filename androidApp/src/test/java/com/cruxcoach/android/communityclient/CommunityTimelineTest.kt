package com.cruxcoach.android.communityclient

import android.app.Application
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.performSemanticsAction
import com.cruxcoach.communityclient.ChannelType
import com.cruxcoach.communityclient.CommunityChannel
import com.cruxcoach.communityclient.CommunityMessage
import com.cruxcoach.communityclient.RoomListItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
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
 * scrolls release the row it holds. Plain texts, invented content, no network.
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
