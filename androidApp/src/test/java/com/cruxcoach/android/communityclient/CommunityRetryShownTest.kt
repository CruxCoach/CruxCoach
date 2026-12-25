package com.cruxcoach.android.communityclient

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * "Retry" on the connection line without a network: the session's attempt fails within
 * milliseconds, so its "Connecting" never reached a frame. The line says "Connecting…" for a
 * moment after the tap, then "Offline" again; connected meanwhile, it goes at once.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CommunityRetryShownTest {
    @Test
    fun onlyOfflineReadsAsConnecting_andOnlyWhileRetrying() {
        assertEquals(ConnectionProblem.CONNECTING, shownProblem(ConnectionProblem.OFFLINE, retrying = true))
        assertEquals(ConnectionProblem.CONNECTING, shownProblem(ConnectionProblem.CONNECTING, retrying = true))
        assertNull("connected: the line goes at once", shownProblem(null, retrying = true))
        assertEquals(ConnectionProblem.OFFLINE, shownProblem(ConnectionProblem.OFFLINE, retrying = false))
    }

    @Test
    fun aTapWithoutNetwork_showsConnecting_forTheMinimum_thenOfflineAgain() = runTest {
        val session = MutableStateFlow<ConnectionProblem?>(ConnectionProblem.OFFLINE)
        val retry = RetryShown(backgroundScope)
        val seen = mutableListOf<ConnectionProblem?>()
        val job = launch { retry.over(session).collect { seen += it } }
        runCurrent()
        assertEquals(listOf(ConnectionProblem.OFFLINE), seen)

        // The tap: the session goes to Connecting and fails 8 ms later.
        retry.tapped()
        session.value = ConnectionProblem.CONNECTING
        runCurrent()
        advanceTimeBy(8)
        session.value = ConnectionProblem.OFFLINE
        runCurrent()
        advanceTimeBy(RETRY_SHOWN_MS - 100)
        runCurrent()
        assertEquals("still Connecting a moment after the attempt failed", ConnectionProblem.CONNECTING, seen.last())

        advanceTimeBy(200)
        runCurrent()
        assertEquals(listOf(ConnectionProblem.OFFLINE, ConnectionProblem.CONNECTING, ConnectionProblem.OFFLINE), seen)
        job.cancel()
    }

    @Test
    fun connectedDuringTheMinimum_theLineGoesAtOnce() = runTest {
        val session = MutableStateFlow<ConnectionProblem?>(ConnectionProblem.OFFLINE)
        val retry = RetryShown(backgroundScope)
        val seen = mutableListOf<ConnectionProblem?>()
        val job = launch { retry.over(session).collect { seen += it } }
        runCurrent()
        retry.tapped()
        runCurrent()
        advanceTimeBy(50)
        session.value = null
        runCurrent()
        assertNull(seen.last())
        advanceTimeBy(RETRY_SHOWN_MS)
        runCurrent()
        assertEquals(listOf(ConnectionProblem.OFFLINE, ConnectionProblem.CONNECTING, null), seen)
        job.cancel()
    }

    /** A second tap while the first one's minimum lasts: counted from the second. */
    @Test
    fun aSecondTap_countsFromItself() = runTest {
        val session = MutableStateFlow<ConnectionProblem?>(ConnectionProblem.OFFLINE)
        val retry = RetryShown(backgroundScope)
        val seen = mutableListOf<ConnectionProblem?>()
        val job = launch { retry.over(session).collect { seen += it } }
        runCurrent()
        retry.tapped()
        advanceTimeBy(RETRY_SHOWN_MS - 100)
        retry.tapped()
        advanceTimeBy(RETRY_SHOWN_MS - 100)
        runCurrent()
        assertEquals(ConnectionProblem.CONNECTING, seen.last())
        advanceTimeBy(200)
        runCurrent()
        assertEquals(ConnectionProblem.OFFLINE, seen.last())
        job.cancel()
    }
}
