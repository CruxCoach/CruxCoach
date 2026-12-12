package com.cruxcoach.android.communityclient

import android.app.Application
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import com.cruxcoach.communityclient.ChannelType
import com.cruxcoach.communityclient.CommunityChannel
import com.cruxcoach.communityclient.CommunityMessage
import com.cruxcoach.communityclient.RoomListItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * At the newest row, the newest row stays right above the composer in every frame: when the
 * connection line comes, changes ("Offline" with its button is taller than "Connecting…") or goes,
 * and when a reaction's chip makes the newest message taller. Before, the list kept its first row:
 * the newest rows slid under the composer for a frame or two, then the list jumped back. Frame by
 * frame, with the clock stopped. Invented content, no network.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "en-w320dp-h640dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CommunityTimelineHoldTest {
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
    private val rows = (0 until 30).map { n ->
        CommunityMessage(n.toString(16).padStart(64, '0'), room.channel.id, mira, t0 + n * 600L, 9, "Treffen $n: wer kommt morgen an die Wand?", null, false, emptyList())
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    @After
    fun end() {
        layouts.close()
        scope.cancel()
    }

    private fun state(messages: List<CommunityMessage> = rows, connection: ConnectionProblem? = null) = RoomScreenState(
        channelId = room.channel.id, room = room, loading = false, me = me, today = t0 / 86_400, readUpTo = messages.last().createdAt, connection = connection,
        items = buildTimeline(messages, emptyMap(), emptyList(), me, messages.last().createdAt, emptySet(), emptySet()) { it / 86_400 },
    )

    private var list: LazyListState? = null
    private var shown by mutableStateOf(RoomScreenState())
    private val layouts = ListLayouts { list }

    /** The room at its newest row, settled; then the clock stops. */
    private fun open(actions: RoomActions = RoomActions()) {
        shown = state()
        compose.setContent {
            list = rememberLazyListState()
            CommunityRoomContent(shown, actions, listState = list!!)
        }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        assertTrue("settled at the newest row", compose.runOnIdle { !list!!.canScrollForward })
    }

    private var frame = 0

    private fun nextFrame() {
        layouts.stage = "wait ${frame + 1}"
        compose.waitForIdle()
        layouts.stage = "frame ${++frame}"
        compose.mainClock.advanceTimeByFrame()
        layouts.stage = "after $frame"
    }

    /** After [change], every layout of the list, a few frames long, held the newest row right above the composer. */
    private fun holdsThrough(what: String, change: () -> Unit) {
        val from = layouts.mark()
        compose.runOnIdle(change)
        repeat(4) { nextFrame() }
        val made = layouts.since(from)
        assertTrue("$what: the list made a layout", made.isNotEmpty())
        made.forEachIndexed { n, layout ->
            assertTrue("$what, layout ${n + 1} of ${made.size}: the newest row right above the composer; all: ${made.joinToString { it.brief }}", layout.atNewest)
        }
    }

    private fun holdsThrough(what: String, next: RoomScreenState) = holdsThrough(what) { shown = next }

    @Test
    fun theConnectionLine_comingChangingAndGoing_leavesTheNewestRowRightAboveTheComposer() {
        open()
        holdsThrough("offline", state(connection = ConnectionProblem.OFFLINE))
        compose.onNode(hasTestTag("community_connection")).assertExists()
        holdsThrough("connecting", state(connection = ConnectionProblem.CONNECTING))
        holdsThrough("offline again", state(connection = ConnectionProblem.OFFLINE))
        holdsThrough("connected", state(connection = null))
        compose.onNode(hasTestTag("community_connection")).assertDoesNotExist()
    }

    @Test
    fun aReactionFromTheRelay_onTheNewestMessage_leavesItRightAboveTheComposer() {
        open()
        val reacted = rows.dropLast(1) + rows.last().copy(reactions = mapOf("👍" to setOf(mira)))
        holdsThrough("chip", state(reacted))
        compose.onNode(hasTestTag("community_reaction_chip")).assertExists()
        holdsThrough("chip gone", state())
    }

    /** The user's own reaction is drawn at once, before any new state: its chip makes the newest message taller in that frame. */
    @Test
    fun anOwnReactionOnItsWay_onTheNewestMessage_leavesItRightAboveTheComposer() {
        val pending = PendingReactions(scope, react = { _, _ -> awaitCancellation() }, refused = {})
        open(RoomActions(reactionsOnTheWay = pending))
        holdsThrough("own chip") { pending.add(rows.last().id, "👍") }
        compose.onNode(hasTestTag("community_reaction_chip")).assertExists()
    }
}
