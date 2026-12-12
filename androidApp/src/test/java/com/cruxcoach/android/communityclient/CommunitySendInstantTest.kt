package com.cruxcoach.android.communityclient

import android.app.Application
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isOff
import androidx.compose.ui.test.isOn
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.text.AnnotatedString
import com.cruxcoach.communityclient.ChannelType
import com.cruxcoach.communityclient.CommunityChannel
import com.cruxcoach.communityclient.CommunityEvent
import com.cruxcoach.communityclient.CommunityMessage
import com.cruxcoach.communityclient.DeliveredAs
import com.cruxcoach.communityclient.OutgoingMessage
import com.cruxcoach.communityclient.OutgoingState
import com.cruxcoach.communityclient.PublishResult
import com.cruxcoach.communityclient.RoomListItem
import com.cruxcoach.communityclient.RoomOutbox
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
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

    private fun rows(messages: List<CommunityMessage>, outgoing: List<OutgoingMessage>, shownAs: Map<String, DeliveredAs> = emptyMap()) =
        buildTimeline(messages, emptyMap(), outgoing, me, null, emptySet(), emptySet()) { it / 86_400 }.ownRows(outgoing, shownAs, me)

    /**
     * One frame, with the clock stopped, after the changes made so far reached the composition
     * (on the phone the snapshot's apply runs before the next frame; here the looper runs it).
     */
    private fun nextFrame() {
        compose.waitForIdle()
        compose.mainClock.advanceTimeByFrame()
    }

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
                else -> rows(messages + copy, emptyList(), shownAs = mapOf(hex(900) to DeliveredAs("local-1", hex(900))))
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
            nextFrame()
            // Drawn in this very frame: the row is the relay's copy now, not the message on its way.
            val copyRow = hasTestTag("community_message") and hasAnyDescendant(hasText("Tape"))
            assertEquals("step $next", 1, compose.onAllNodes(copyRow, useUnmergedTree = true).fetchSemanticsNodes().size)
            assertEquals("step $next", "local-1" to height, compose.runOnIdle { list.newest() })
            assertEquals("step $next", 1, compose.onAllNodes(ownRow, useUnmergedTree = true).fetchSemanticsNodes().size)
            // The relay said OK: its one tick, told by its description.
            assertEquals("step $next", 1, compose.onAllNodes(hasTestTag("community_outgoing_stored") and hasContentDescription("On the server"), useUnmergedTree = true).fetchSemanticsNodes().size)
        }
    }

    /**
     * Signed again after the window, and the relay stored both tries: both copies come, side by
     * side, while the outbox has the message and after it let it go. The list draws two rows, the
     * newest try in the row the message had on its way. Before, both rows had one key and the
     * list ended the app ("Key ... was already used").
     */
    @Test
    fun bothTriesOfAMessage_areTwoRows_andTheAppGoesOn() {
        val line = "Bin um 19 Uhr da."
        val first = CommunityMessage(hex(800), room.channel.id, me, t0 + 1_500, 9, line, null, false, emptyList())
        val second = first.copy(id = hex(900), createdAt = t0 + 1_501)
        val signed = CommunityEvent(hex(900), me, t0 + 1_501, 9, listOf(listOf("h", room.channel.id)), line, "5a".repeat(64))
        val again = OutgoingMessage("local-1", room.channel.id, line, emptyList(), t0 + 1_500, signed, OutgoingState.SENT, priorIds = listOf(hex(800)))
        val kept = DeliveredAs("local-1", hex(900))
        var step by mutableStateOf(0)
        lateinit var list: LazyListState
        compose.setContent {
            list = rememberLazyListState()
            val items = when (step) {
                0 -> rows(messages, listOf(again))
                1 -> rows(messages + first + second, listOf(again))
                else -> rows(messages + first + second, emptyList(), shownAs = mapOf(hex(900) to kept, hex(800) to kept))
            }
            CommunityRoomContent(state(items), RoomActions(), listState = list)
        }
        compose.waitForIdle()
        assertEquals("local-1", compose.runOnIdle { list.newest().first })
        for (next in 1..2) {
            compose.runOnIdle { step = next }
            compose.waitForIdle()
            assertEquals("step $next", listOf(hex(800), "local-1"), compose.runOnIdle { list.layoutInfo.visibleItemsInfo.takeLast(2).map { it.key } })
            val copies = hasTestTag("community_message") and hasAnyDescendant(hasText(line))
            assertEquals("step $next", 2, compose.onAllNodes(copies, useUnmergedTree = true).fetchSemanticsNodes().size)
        }
    }

    /**
     * The tap on "Send": in the first frame after it the field is empty and the new row is there
     * with its text, at the bottom of the list in full, with the clock, while the state (built in
     * the background) does not have it yet. The state comes with the row: still one row, same key,
     * same height. Before, the row came only with the state, frames after the tap.
     */
    @Test
    fun aTapOnSend_showsItsRowInTheFirstFrame_andTheStateKeepsIt() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val outbox = RoomOutbox(
            scope,
            { u -> CommunityEvent(hex(900), me, u.createdAt, u.kind, u.tags, u.content, "5a".repeat(64)) },
            { awaitCancellation() },
            { t0 + 1_500 },
        )
        val sends = InstantSends(me, { it / 86_400 })
        sends.follow(outbox.items, scope) { it.channelId == room.channel.id && it.inRoomTimeline }
        var built by mutableStateOf(rows(messages, emptyList()))
        lateinit var list: LazyListState
        compose.setContent {
            list = rememberLazyListState()
            val actions = remember {
                RoomActions(onSend = { text, _ -> outbox.send(room.channel.id, text, emptyList()); true }, justSent = sends)
            }
            CommunityRoomContent(state(built), actions, listState = list)
        }
        // A line of plain words: drawn at once (Markdown is parsed a frame later, see CommunityMarkdown).
        val line = "Bin um 19 Uhr da."
        compose.onNodeWithTag("community_composer").performTextInput(line)
        compose.waitForIdle()
        val field = hasTestTag("community_composer")
        val newRow = hasTestTag("community_outgoing") and hasAnyDescendant(hasText(line))

        compose.mainClock.autoAdvance = false
        compose.onNodeWithTag("community_send").performClick()
        nextFrame()
        val localId = outbox.items.value.single().localId
        compose.onNode(field).assert(SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString("")))
        assertEquals(1, compose.onAllNodes(newRow, useUnmergedTree = true).fetchSemanticsNodes().size)
        assertEquals(1, compose.onAllNodes(hasTestTag("community_outgoing_pending") and hasContentDescription("Sending"), useUnmergedTree = true).fetchSemanticsNodes().size)
        val (key, height) = compose.runOnIdle { list.newest() }
        assertEquals(localId, key)
        compose.runOnIdle {
            val last = list.layoutInfo.visibleItemsInfo.last()
            assertTrue("the row is drawn in full", last.offset + last.size <= list.layoutInfo.viewportEndOffset)
        }

        // The background build: the state with the row on its way, as the outbox has it now.
        compose.runOnIdle { built = rows(messages, outbox.items.value) }
        nextFrame()
        assertEquals(localId to height, compose.runOnIdle { list.newest() })
        assertEquals(1, compose.onAllNodes(newRow, useUnmergedTree = true).fetchSemanticsNodes().size)
        scope.cancel()
    }

    /**
     * Device round 3d review (G3d-2): warm into a room the user had left further up, Send works
     * from the first frame, while the spinner still shows. Sent then, the rows came with the own
     * message at their end, but the list opened at the place left (with unread messages, at the
     * "New" line) and the message was below the screen's edge. Sent before the rows, it is the
     * user's own move, as on the cache's rows: the list opens at the newest row, at the message.
     */
    @Test
    fun aSendBeforeTheRows_opensTheListAtTheOwnMessage_notAtThePlaceLeft() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val outbox = RoomOutbox(
            scope,
            { u -> CommunityEvent(hex(900), me, u.createdAt, u.kind, u.tags, u.content, "5a".repeat(64)) },
            { awaitCancellation() },
            { t0 + 3_000 },
        )
        val sends = InstantSends(me, { it / 86_400 })
        sends.follow(outbox.items, scope) { it.channelId == room.channel.id && it.inRoomTimeline }
        // Far more rows than the screen holds; the place is 35 rows above the newest: the cache's rows and the relay's page have it.
        val many = (0 until 120).map { n -> CommunityMessage(hex(n + 1), room.channel.id, mira, t0 + n * 60L, 9, "Nachricht $n", null, false, emptyList()) }
        val place = TimelinePlace(hex(86), 0, t0 + 119 * 60L)
        var built by mutableStateOf(state(emptyList()).copy(loading = true, place = place))
        val list = LazyListState()
        val scroll = TimelineScroll(anchor = BOTTOM)
        compose.setContent {
            val actions = remember {
                RoomActions(onSend = { text, _ -> outbox.send(room.channel.id, text, emptyList()); true }, justSent = sends)
            }
            CommunityRoomContent(built, actions, listState = list, scroll = scroll)
        }
        compose.onNodeWithTag("community_composer").performTextInput("Bin gleich da.")
        compose.waitForIdle()
        compose.onNodeWithTag("community_send").performClick()
        compose.waitForIdle()
        val localId = outbox.items.value.single().localId
        // The newest row in the list's layout, whether it is drawn in full, and whether the list ends there.
        fun newest() = compose.runOnIdle {
            val last = list.layoutInfo.visibleItemsInfo.last()
            Triple(last.key, last.offset + last.size <= list.layoutInfo.viewportEndOffset, !list.canScrollForward)
        }

        // The cache's rows, with the message on its way: at the newest row, not at the place.
        compose.runOnIdle { built = state(rows(many, outbox.items.value)).copy(loading = true, place = place) }
        compose.waitForIdle()
        assertEquals("the cache's rows", Triple<Any, Boolean, Boolean>(localId, true, true), newest())
        // The relay's page: still there, placed.
        compose.runOnIdle { built = state(rows(many, outbox.items.value)).copy(place = place) }
        compose.waitForIdle()
        assertEquals("the relay's rows", Triple<Any, Boolean, Boolean>(localId, true, true), newest())
        assertTrue(scroll.positioned)
        assertEquals(BOTTOM, scroll.anchor)
        scope.cancel()
    }

    /**
     * Another screen of the room on top (a link or a search result opened it), where the user
     * sends: back on the first screen, with its state from before, the list stays where the user
     * was reading and draws no row for that message (its state brings it, like any other row).
     * Before, the screen below took the message while off the screen, drew it from its old state
     * and went down to it.
     */
    @Test
    fun aMessageSentOnAnotherScreenOfTheRoom_leavesThisOneWhereItWas() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val outbox = RoomOutbox(
            scope,
            { u -> CommunityEvent(hex(900), me, u.createdAt, u.kind, u.tags, u.content, "5a".repeat(64)) },
            { awaitCancellation() },
            { t0 + 3_000 },
        )
        val sends = InstantSends(me, { it / 86_400 })
        sends.follow(outbox.items, scope) { it.channelId == room.channel.id && it.inRoomTimeline }
        // Far more rows than the screen holds: row 5 on top is far from the newest.
        val many = (0 until 120).map { n -> CommunityMessage(hex(n + 1), room.channel.id, mira, t0 + n * 60L, 9, "Nachricht $n", null, false, emptyList()) }
        val built = rows(many, emptyList())
        val list = LazyListState()
        val scroll = TimelineScroll(anchor = BOTTOM)
        var onTop by mutableStateOf(true)
        compose.setContent {
            val actions = remember { RoomActions(justSent = sends) }
            if (onTop) CommunityRoomContent(state(built), actions, listState = list, scroll = scroll)
        }
        compose.waitForIdle()
        // The user reads further up: the list holds no row.
        compose.runOnIdle {
            scroll.anchor = null
            list.requestScrollToItem(5)
        }
        compose.waitForIdle()
        val place = compose.runOnIdle { list.firstVisibleItemIndex to list.firstVisibleItemScrollOffset }
        assertEquals(5, place.first)

        compose.runOnIdle { onTop = false }
        compose.waitForIdle()
        compose.runOnIdle { outbox.send(room.channel.id, "Bin um 19 Uhr da.", emptyList()) }
        compose.waitForIdle()
        compose.runOnIdle { onTop = true }
        compose.waitForIdle()
        assertEquals(0, compose.onAllNodes(hasTestTag("community_outgoing"), useUnmergedTree = true).fetchSemanticsNodes().size)
        assertEquals(place, compose.runOnIdle { list.firstVisibleItemIndex to list.firstVisibleItemScrollOffset })
        assertEquals(null, scroll.anchor)
        scope.cancel()
    }

    /**
     * A tap on a reaction chip: in the next frame it counts the user and is theirs, before the
     * relay answered. Refused, the chip is as before again and a short note says why. Before,
     * the chip changed only with the relay's copy.
     */
    @Test
    fun aReaction_isDrawnInTheNextFrame_andTakenBackWithANote() {
        val answer = CompletableDeferred<PublishResult>()
        var feedback by mutableStateOf<ActionFeedback?>(null)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val pending = PendingReactions(scope, react = { _, _ -> answer.await() }, refused = { feedback = ActionFeedback.ReactionNotSent(it) })
        val target = messages.last().copy(reactions = mapOf("👍" to setOf(mira)))
        val items = rows(messages.dropLast(1) + target, emptyList())
        compose.setContent {
            val snackbar = remember { SnackbarHostState() }
            val actions = remember { RoomActions(onToggleReaction = { m, emoji -> pending.add(m.id, emoji) }, reactionsOnTheWay = pending) }
            ActionFeedbackEffect(feedback, snackbar) { feedback = null }
            CommunityRoomContent(state(items), actions, snackbar = snackbar)
        }
        val chip = { text: String, mine: Boolean -> hasTestTag("community_reaction_chip") and hasText(text) and if (mine) isOn() else isOff() }
        compose.onNode(chip("👍 1", false)).assertExists()

        compose.mainClock.autoAdvance = false
        compose.onNode(hasTestTag("community_reaction_chip")).performClick()
        nextFrame()
        compose.onNode(chip("👍 2", true)).assertExists()

        compose.mainClock.autoAdvance = true
        val signed = CommunityEvent(hex(901), me, t0 + 1_500, 7, emptyList(), "👍", "5a".repeat(64))
        compose.runOnIdle { answer.complete(PublishResult(signed, false, "invalid: refused")) }
        compose.waitUntil(5_000) { compose.onAllNodes(hasText("Reaction not sent: refused")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(chip("👍 1", false)).assertExists()
        scope.cancel()
    }
}
