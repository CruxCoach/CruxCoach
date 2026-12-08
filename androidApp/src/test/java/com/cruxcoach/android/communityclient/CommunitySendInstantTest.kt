package com.cruxcoach.android.communityclient

import android.app.Application
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import com.cruxcoach.communityclient.ChannelType
import com.cruxcoach.communityclient.CommunityChannel
import com.cruxcoach.communityclient.CommunityEvent
import com.cruxcoach.communityclient.CommunityMessage
import com.cruxcoach.communityclient.OutgoingMessage
import com.cruxcoach.communityclient.OutgoingState
import com.cruxcoach.communityclient.RoomListItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Sending, on a small phone: the own row and the relay's copy that comes for it. Frame by frame,
 * with the clock stopped. Invented texts, no network.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "en-w320dp-h640dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CommunitySendInstantTest {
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

    private fun hex(n: Int) = n.toString(16).padStart(64, '0')

    /** Twenty messages by Mira a minute apart: more than the screen holds. */
    private val messages = (0 until 20).map { n -> CommunityMessage(hex(n + 1), room.channel.id, mira, t0 + n * 60L, 9, "Nachricht $n", null, false, emptyList()) }

    /** Markdown, so a row made anew is empty in its first frame (the renderer parses a frame later). */
    private val markdown = "**Kilter** um 19 Uhr?\n\n- Tape\n- Chalk"

    private fun state(items: List<TimelineItem>) = RoomScreenState(
        channelId = room.channel.id, room = room, items = items, loading = false, me = me, today = t0 / 86_400, readUpTo = t0 + 3_600,
    )

    private fun rows(messages: List<CommunityMessage>, outgoing: List<OutgoingMessage>, shownAs: Map<String, String> = emptyMap()) =
        buildTimeline(messages, emptyMap(), outgoing, me, null, emptySet(), emptySet()) { it / 86_400 }.ownRows(outgoing, shownAs, me)

    /** The newest row in the list's last layout: its key and height. */
    private fun LazyListState.newest() = layoutInfo.visibleItemsInfo.last().let { it.key to it.size }

    /**
     * The relay's copy of an own message comes, while the outbox still has it and after it left:
     * in the very frame the copy shows, the row has the same key, the same height and its text.
     * Before, the copy was a new row, empty in its first frame: the row collapsed and grew again.
     */
    @Test
    fun theRelaysCopy_takesTheRow_withoutCollapsing() {
        val signed = CommunityEvent(hex(900), me, t0 + 1_500, 9, listOf(listOf("h", room.channel.id)), markdown, "5a".repeat(64))
        val sent = OutgoingMessage("local-1", room.channel.id, markdown, emptyList(), t0 + 1_500, signed, OutgoingState.SENT)
        val copy = CommunityMessage(hex(900), room.channel.id, me, t0 + 1_500, 9, markdown, null, false, emptyList())
        var step by mutableStateOf(0)
        lateinit var list: LazyListState
        compose.setContent {
            list = rememberLazyListState()
            val items = when (step) {
                0 -> rows(messages, listOf(sent))
                1 -> rows(messages + copy, listOf(sent))
                else -> rows(messages + copy, emptyList(), shownAs = mapOf(hex(900) to "local-1"))
            }
            CommunityRoomContent(state(items), RoomActions(), listState = list)
        }
        val ownRow = hasAnyDescendant(hasText("Tape")) and (hasTestTag("community_outgoing") or hasTestTag("community_message"))
        compose.waitUntil(10_000) { compose.onAllNodes(ownRow, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        compose.waitForIdle()
        val (key, height) = compose.runOnIdle { list.newest() }
        assertEquals("local-1", key)
        assertTrue(height > 0)

        compose.mainClock.autoAdvance = false
        for (next in 1..2) {
            compose.runOnIdle { step = next }
            compose.mainClock.advanceTimeByFrame()
            assertEquals("step $next", "local-1" to height, compose.runOnIdle { list.newest() })
            assertEquals("step $next", 1, compose.onAllNodes(ownRow, useUnmergedTree = true).fetchSemanticsNodes().size)
            // The relay said OK: its one tick, told by its description.
            assertEquals("step $next", 1, compose.onAllNodes(hasTestTag("community_outgoing_stored") and hasContentDescription("On the server"), useUnmergedTree = true).fetchSemanticsNodes().size)
        }
        compose.onNode(hasTestTag("community_message") and hasAnyDescendant(hasText("Tape")), useUnmergedTree = true).assertExists()
    }
}
