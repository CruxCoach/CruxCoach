package com.cruxcoach.android.nostr

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Waiting for an answer in Amber's window, and what ends it when the window closed without one. */
@OptIn(ExperimentalCoroutinesApi::class)
class AmberRequestsTest {
    @Test
    fun anAnswer_comesThrough_howeverLongItTakes() = runTest {
        val requests = AmberRequests(backgroundScope)
        val answer = CompletableDeferred<String>()
        val result = async { requests.untilLeft { answer.await() } }
        advanceTimeBy(119_000)
        assertFalse(result.isCompleted)
        answer.complete("signed")
        assertEquals("signed", result.await())
    }

    @Test
    fun leavingAmber_endsWhatWaited_aMomentLater_andNotWhatIsAskedNext() = runTest {
        val requests = AmberRequests(backgroundScope)
        var cancelled = 0
        val waiting = List(2) {
            async { requests.untilLeft<String> { try { awaitCancellation() } finally { cancelled++ } } }
        }
        runCurrent()
        requests.leftWithoutAnswer { true }
        advanceTimeBy(500)
        val next = CompletableDeferred<String>()
        val later = async { requests.untilLeft { next.await() } }
        runCurrent()
        assertTrue(waiting.none { it.isCompleted }, "an answer on its way comes first")
        advanceTimeBy(501)
        runCurrent()
        assertEquals(listOf<String?>(null, null), waiting.map { it.await() })
        assertEquals(2, cancelled, "nothing keeps waiting for them")

        advanceUntilIdle()
        assertFalse(later.isCompleted)
        next.complete("signed")
        assertEquals("signed", later.await())
    }

    /** Amber 6 answers a refusal without the request it belongs to. */
    @Test
    fun aRefusalThatNamesNoRequest_isARefusal_notALeftWindow() = runTest {
        val requests = AmberRequests(backgroundScope)
        val refused = async { requests.untilLeft({ "refused" }) { awaitCancellation() } }
        runCurrent()
        requests.leftWithoutAnswer(refused = true) { true }
        advanceTimeBy(1_001)
        assertEquals("refused", refused.await())

        val left = async { requests.untilLeft({ "refused" }) { awaitCancellation() } }
        runCurrent()
        assertFalse(left.isCompleted, "the refusal was for the request before")
        requests.leftWithoutAnswer { true }
        advanceTimeBy(1_001)
        assertNull(left.await())
    }

    /** One of two Amber windows closed: the other is still there to answer in. */
    @Test
    fun whileAmberStillShows_theRequestsKeepTheirTime() = runTest {
        val requests = AmberRequests(backgroundScope)
        val answer = CompletableDeferred<String>()
        val result = async { requests.untilLeft { answer.await() } }
        runCurrent()
        requests.leftWithoutAnswer { false }
        advanceTimeBy(5_000)
        runCurrent()
        assertFalse(result.isCompleted)
        requests.leftWithoutAnswer { true }
        advanceTimeBy(1_001)
        assertNull(result.await())
    }

    @Test
    fun aFailure_andACancellation_reachTheCaller() = runTest {
        val requests = AmberRequests(backgroundScope)
        assertFailsWith<IllegalStateException> { requests.untilLeft<String> { error("no Amber") } }
        val result = async { requests.untilLeft<String> { awaitCancellation() } }
        runCurrent()
        result.cancelAndJoin()
        assertTrue(result.isCancelled)
    }
}
