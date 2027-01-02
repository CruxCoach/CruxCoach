package com.cruxcoach.android.communityclient

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.cruxcoach.communityclient.ChannelType
import com.cruxcoach.communityclient.CommunityChannel
import com.cruxcoach.communityclient.CommunityMessage
import com.cruxcoach.communityclient.RoomListItem
import com.cruxcoach.communityclient.ThreadRef
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The thread's connection line, as the room has it: "Offline" with "Retry" under the app bar, also
 * while the replies have not come (a thread opened offline without a cache showed only a spinner),
 * "Connecting…" without a button, nothing once connected. Plain texts, invented content.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "en-w320dp-h640dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CommunityThreadConnectionTest {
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
    private val head = CommunityMessage("1".repeat(64), room.channel.id, mira, t0, 9, "Wer kommt Samstag?", thread = null, isBroadcast = false, mentions = emptyList())
    private val reply = CommunityMessage(
        "2".repeat(64), room.channel.id, me, t0 + 60, 9, "Ich, ab 14 Uhr.", thread = ThreadRef(head.id, head.id), isBroadcast = false, mentions = emptyList(),
    )

    /** Replies from the offline cache, or none yet ([opening]: the app bar and a spinner). */
    private fun thread(problem: ConnectionProblem?, opening: Boolean = false): ThreadScreenState {
        if (opening) return ThreadScreenState(RoomScreenState(channelId = room.channel.id, me = me, connection = problem), head.id)
        val items = buildThreadTimeline(head, listOf(reply), emptyList(), me, t0 + 60, emptySet()) { it / 86_400 }
        return ThreadScreenState(
            RoomScreenState(channelId = room.channel.id, room = room, items = items, loading = true, me = me, today = t0 / 86_400, connection = problem),
            head.id,
        )
    }

    @Test
    fun offline_withCachedReplies_showsTheLine_andRetryConnects() {
        var retries = 0
        compose.setContent { MaterialTheme { CommunityThreadContent(thread(ConnectionProblem.OFFLINE), RoomActions(onRetryConnection = { retries++ })) } }
        compose.onNodeWithTag("community_connection").assertIsDisplayed()
        compose.onNodeWithText("Offline").assertIsDisplayed()
        compose.onNodeWithText("Ich, ab 14 Uhr.").assertIsDisplayed()
        compose.onNodeWithTag("community_connection_retry").performClick()
        assertEquals(1, retries)
    }

    /** Opened offline without a cache: before, a spinner and nothing else (no text, no button) until the connection came back. */
    @Test
    fun offline_beforeAnyReply_showsTheLineWithRetry() {
        var retries = 0
        compose.setContent { MaterialTheme { CommunityThreadContent(thread(ConnectionProblem.OFFLINE, opening = true), RoomActions(onRetryConnection = { retries++ })) } }
        compose.onNodeWithText("Offline").assertIsDisplayed()
        compose.onNodeWithTag("community_connection_retry").assertIsDisplayed().performClick()
        assertEquals(1, retries)
    }

    @Test
    fun connecting_showsTheLineWithoutAButton_andConnectedNothing() {
        var problem by mutableStateOf<ConnectionProblem?>(ConnectionProblem.CONNECTING)
        compose.setContent { MaterialTheme { CommunityThreadContent(thread(problem), RoomActions()) } }
        compose.onNodeWithText("Connecting…").assertIsDisplayed()
        compose.onNodeWithTag("community_connection_retry").assertDoesNotExist()
        problem = null
        compose.waitForIdle()
        compose.onNodeWithTag("community_connection").assertDoesNotExist()
        compose.onNodeWithText("Ich, ab 14 Uhr.").assertIsDisplayed()
    }
}
