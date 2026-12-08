package com.cruxcoach.communityclient

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * When the session connects again after a loss: the waits between tries, spread at random so
 * phones that lost the relay together do not all come back in the same moment.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CommunitySessionNetworkTest {
    private val endpoint = CommunityEndpoint("community.example")

    private fun TestScope.scope() = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))

    private fun TestScope.signIn(factory: FakeSocketFactory, signer: FakeSigner) {
        factory.last.listener.onOpen()
        factory.last.listener.onMessage("""["AUTH","c${factory.sockets.size}"]""")
        runCurrent()
        factory.last.listener.onMessage("""["OK","${signer.signed.last().id}",true,""]""")
        runCurrent()
    }

    /** Eight phones lose the relay in the same moment: each tries again within the second, not all at once. */
    @Test
    fun aLostConnection_isTriedAgainWithinTheWait_atSpreadMoments() = runTest {
        val scope = scope()
        val phones = List(8) { FakeSocketFactory() to FakeSigner() }
        val sessions = phones.map { (factory, signer) -> CommunitySession(endpoint, factory, signer, { true }, { 1_000 }, scope) }
        sessions.forEach { it.start() }
        runCurrent()
        phones.forEach { (factory, signer) -> signIn(factory, signer) }
        assertTrue(sessions.all { it.state.value == SessionState.Ready })

        phones.forEach { (factory, _) -> factory.last.listener.onClosed(RuntimeException("relay restarted")) }
        runCurrent()
        val triedAt = LongArray(phones.size) { -1 }
        for (ms in 1..1_000L) {
            advanceTimeBy(1)
            runCurrent()
            phones.forEachIndexed { n, (factory, _) -> if (triedAt[n] < 0 && factory.sockets.size == 2) triedAt[n] = ms }
        }
        assertTrue(triedAt.all { it in 1..1_000 }, "every phone tried again within the 1 s wait: ${triedAt.toList()}")
        assertTrue(triedAt.distinct().size > 1, "not all in the same moment: ${triedAt.toList()}")
        assertTrue(triedAt.all { it >= 750 }, "at most a quarter sooner: ${triedAt.toList()}")
        scope.cancel()
    }

    /** The spread never makes a wait longer: with the most it can take, the 1 s wait is 750 ms, the 2 s wait 1.5 s. */
    @Test
    fun theSpread_takesUpToAQuarterOffTheWait() = runTest {
        val scope = scope()
        val factory = FakeSocketFactory()
        val signer = FakeSigner()
        val most = object : kotlin.random.Random() {
            override fun nextBits(bitCount: Int) = 0
            override fun nextLong(until: Long) = until - 1
        }
        val session = CommunitySession(endpoint, factory, signer, { true }, { 1_000 }, scope, random = most)
        session.start()
        runCurrent()
        factory.last.listener.onClosed(RuntimeException("no route"))
        runCurrent()
        assertEquals(1L, (session.state.value as SessionState.Offline).retryInSeconds)
        advanceTimeBy(749)
        runCurrent()
        assertEquals(1, factory.sockets.size)
        advanceTimeBy(1)
        runCurrent()
        assertEquals(2, factory.sockets.size)
        factory.last.listener.onClosed(RuntimeException("no route"))
        runCurrent()
        advanceTimeBy(1_499)
        runCurrent()
        assertEquals(2, factory.sockets.size)
        advanceTimeBy(1)
        runCurrent()
        assertEquals(3, factory.sockets.size)
        scope.cancel()
    }
}
