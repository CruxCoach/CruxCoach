package com.cruxcoach.android.communityclient

import com.cruxcoach.communityclient.CommunityMessage
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The thread's state before its first rows: they wait for the sign-in, and offline without a cache
 * they never come. The screen has the connection line from the start, and keeps following it; once
 * the rows came, it never goes back to the empty opening.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CommunityThreadOpeningTest {
    private val opening = ThreadScreenState(RoomScreenState(channelId = "room-1", me = "b0".repeat(32)), "root")
    private val head = CommunityMessage("1".repeat(64), "room-1", "a1".repeat(32), 1_780_000_000L, 9, "Wer kommt?", thread = null, isBroadcast = false, mentions = emptyList())
    private val loaded = opening.copy(timeline = opening.timeline.copy(items = listOf(TimelineItem.Head(head, hidden = false, day = 0)), loading = false))

    @Test
    fun beforeTheFirstRows_theConnectionLineShows_andFollowsTheSession() = runTest {
        val connection = MutableStateFlow<ConnectionProblem?>(ConnectionProblem.CONNECTING)
        val rows = MutableSharedFlow<BuiltState<ThreadScreenState>>()
        val seen = mutableListOf<ThreadScreenState>()
        val job = launch { rows.withConnection(opening, connection).collect { seen += it.state } }
        runCurrent()
        assertEquals(ConnectionProblem.CONNECTING, seen.last().timeline.connection)
        assertTrue(seen.last().timeline.loading)

        // The connection fails: the line says so at once, still without rows.
        connection.value = ConnectionProblem.OFFLINE
        runCurrent()
        assertEquals(ConnectionProblem.OFFLINE, seen.last().timeline.connection)
        assertTrue(seen.last().timeline.items.isEmpty())

        // Signed in again: the line goes, the rows come and keep what the session says.
        connection.value = null
        rows.emit(BuiltState(loaded, emptyList()))
        runCurrent()
        assertNull(seen.last().timeline.connection)
        assertEquals(1, seen.last().timeline.items.size)
        connection.value = ConnectionProblem.OFFLINE
        runCurrent()
        assertEquals(ConnectionProblem.OFFLINE, seen.last().timeline.connection)
        assertEquals("the rows stay under the line", 1, seen.last().timeline.items.size)
        job.cancel()
    }

    /**
     * As the view model has it: the rows take a moment to build, and the state stops 5 s after the
     * screen left (a file picker, another app, the screen off). Back, the screen keeps the thread's
     * rows until they are built again; the empty opening state would drop the composer and its text.
     */
    @Test
    fun backAfterMoreThanFiveSeconds_theRowsStay_neverTheEmptyOpening() = runTest {
        val connection = MutableStateFlow<ConnectionProblem?>(null)
        val rows = MutableStateFlow<BuiltState<ThreadScreenState>?>(null)
        val made = mutableListOf<ThreadScreenState>()
        val screen = rows.filterNotNull()
            .onEach { delay(50) }
            .withConnection(opening, connection)
            .map { it.state }
            .onEach { made += it }
            .stateIn(backgroundScope, SharingStarted.WhileSubscribed(5_000), opening)
        val first = launch { screen.collect {} }
        runCurrent()
        rows.value = BuiltState(loaded, emptyList())
        advanceTimeBy(100)
        runCurrent()
        assertEquals(1, screen.value.timeline.items.size)
        first.cancel()
        advanceTimeBy(6_000)
        runCurrent()

        made.clear()
        val again = launch { screen.collect {} }
        runCurrent()
        advanceTimeBy(100)
        runCurrent()
        assertTrue("built again: ${made.size}", made.isNotEmpty())
        assertTrue("never the empty opening: ${made.map { it.timeline.items.size }}", made.all { it.timeline.items.size == 1 })
        assertEquals(1, screen.value.timeline.items.size)
        again.cancel()
    }
}
