package com.cruxcoach.android.communityclient

import com.cruxcoach.communityclient.CommunityMessage
import com.cruxcoach.communityclient.OutgoingMessage
import com.cruxcoach.communityclient.RoomOutbox
import com.cruxcoach.communityclient.UnixClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The relay's copy of an own message comes: the room screen's states keep showing it, first on
 * its way, then as a row. Built as the view models build them: the relay's content kept in a
 * state flow, combined (one step further on) with the outbox, in the background.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CommunityShownThenTest {
    private val room = "1f2e3d4c-0000-4000-8000-000000000001"
    private val me = "b0".repeat(32)
    private val mine = CommunityMessage("%064x".format(7), room, me, 1_800_000_000L, 9, "Hallo", null, false, emptyList())

    /** What a state shows of [mine]: as a [row], or [anywhere] (a row, or on its way). */
    private data class Shown(val row: Boolean, val anywhere: Boolean)

    private fun shown(messages: List<CommunityMessage>, outbox: List<OutgoingMessage>): Shown {
        val ids = messages.mapTo(HashSet()) { it.id }
        val row = mine.id in ids
        return Shown(row, row || outbox.any { it.channelId == room && !it.shownIn(ids) })
    }

    /**
     * What each state showed of the message while its copy came; [early]: taken out of the outbox
     * as the content came, as before. Each state's work runs right away (the work of these scopes
     * is background work, which advanceUntilIdle would leave waiting).
     */
    private fun TestScope.statesWhileTheCopyComes(early: Boolean): List<Shown> {
        val outbox = RoomOutbox(backgroundScope, { error("not signed here") }, { error("not sent here") }, UnixClock { 1_800_000_000L })
        outbox.restore(listOf(OutgoingMessage("local-1", room, "Hallo", emptyList(), 1_800_000_000L, priorIds = listOf(mine.id))))
        val main = CoroutineScope(backgroundScope.coroutineContext + StandardTestDispatcher(testScheduler))
        val building = StandardTestDispatcher(testScheduler)
        val relay = MutableStateFlow(emptyList<CommunityMessage>())
        val seen = mutableListOf<Shown>()
        val delivered = { own: List<CommunityMessage> ->
            // Never before a state that shows the message as a row was handed on.
            if (!early && own.isNotEmpty()) assertTrue(seen.lastOrNull()?.row == true, "taken out before it was shown: $seen")
            outbox.delivered(room, own.mapTo(HashSet()) { it.id })
        }
        val source = if (early) relay.onEach { delivered(it) } else relay
        val content = source.stateIn(main, SharingStarted.Eagerly, emptyList())
        val loaded = combine(content, flowOf(Unit)) { messages, _ -> messages }
        val built = combine(loaded, outbox.items) { messages, items -> BuiltState(shown(messages, items), messages.filter { it.author == me }) }
        val states = if (early) built.flowOn(building).map { it.state } else built.shownThen(building, delivered)
        main.launch { states.collect { seen += it } }
        runCurrent()
        assertTrue(seen.isNotEmpty() && seen.all { it == Shown(row = false, anywhere = true) }, "on its way: $seen")
        relay.value = listOf(mine)
        runCurrent()
        assertTrue(outbox.items.value.isEmpty(), "done once shown")
        assertEquals(Shown(row = true, anywhere = true), seen.last())
        return seen
    }

    @Test
    fun anOwnMessage_staysOnScreen_whenTheRelaysCopyComes() = runTest {
        val states = statesWhileTheCopyComes(early = false)
        assertTrue(states.all { it.anywhere }, "$states")
    }

    /** Why the outbox waits for the state: taken out as the content came, one state showed the message nowhere (a frame on the phone). */
    @Test
    fun takenOutAsTheContentCame_aStateShowedItNowhere() = runTest {
        val states = statesWhileTheCopyComes(early = true)
        assertTrue(states.any { !it.anywhere }, "$states")
    }
}
