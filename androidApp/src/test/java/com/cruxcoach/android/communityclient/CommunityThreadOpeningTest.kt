package com.cruxcoach.android.communityclient

import com.cruxcoach.communityclient.CommunityMessage
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The thread's state before its first rows: they wait for the sign-in, and offline without a cache
 * they never come. The screen has the connection line from the start, and keeps following it.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CommunityThreadOpeningTest {
    private val opening = ThreadScreenState(RoomScreenState(channelId = "room-1", me = "b0".repeat(32)), "root")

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
        val head = CommunityMessage("1".repeat(64), "room-1", "a1".repeat(32), 1_780_000_000L, 9, "Wer kommt?", thread = null, isBroadcast = false, mentions = emptyList())
        val loaded = opening.copy(timeline = opening.timeline.copy(items = listOf(TimelineItem.Head(head, hidden = false, day = 0)), loading = false))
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
}
