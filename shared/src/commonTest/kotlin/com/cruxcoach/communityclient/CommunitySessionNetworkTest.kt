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
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * When the session connects again after a loss: the waits between tries, spread at random so
 * phones that lost the relay together do not all come back in the same moment; and the phone's
 * network as Android reports it: offline at once without one, signed in again moments after one is
 * back, a new socket when another network took over, at most one try per 5 s on a network that
 * comes and goes.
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

    /** A session signed in on network 1 while Android reports it; the spread is the most it can be (750 ms). */
    private fun TestScope.readyOnNetwork(factory: FakeSocketFactory, signer: FakeSigner, spread: Long = NETWORK_SPREAD_MS): CommunitySession {
        val fixed = object : kotlin.random.Random() {
            override fun nextBits(bitCount: Int) = 0
            override fun nextLong(until: Long) = minOf(spread, until - 1)
        }
        val scope = scope().also { opened += it }
        val session = CommunitySession(endpoint, factory, signer, { true }, { 1_000 }, scope, random = fixed, timeSource = testScheduler.timeSource)
        session.network(PhoneNetwork.Up(1, validated = true))
        session.start()
        runCurrent()
        signIn(factory, signer)
        assertEquals(SessionState.Ready, session.state.value)
        return session
    }

    private val opened = mutableListOf<CoroutineScope>()

    @AfterTest
    fun closeScopes() = opened.forEach { it.cancel() }

    /** Wi-Fi goes, or Android blocks the app's traffic: offline in the same moment, the socket closed, no try until a network is back. */
    @Test
    fun noNetwork_isOfflineAtOnce_andTriesNothing() = runTest {
        val factory = FakeSocketFactory()
        val signer = FakeSigner()
        val session = readyOnNetwork(factory, signer)
        session.network(PhoneNetwork.None)
        runCurrent()
        val offline = assertIs<SessionState.Offline>(session.state.value)
        assertNull(offline.retryInSeconds, "no try planned: it waits for the network")
        assertTrue(factory.last.closed)
        advanceTimeBy(10 * 60_000L)
        runCurrent()
        assertEquals(1, factory.sockets.size, "no try without a network")
        // A tap on "Retry" still tries; it fails, and the session waits for the network again.
        session.retryNow()
        runCurrent()
        assertEquals(2, factory.sockets.size)
        factory.last.listener.onClosed(RuntimeException("unreachable"))
        runCurrent()
        assertNull(assertIs<SessionState.Offline>(session.state.value).retryInSeconds)
        advanceTimeBy(10 * 60_000L)
        runCurrent()
        assertEquals(2, factory.sockets.size)
    }

    /** The network is back (Wi-Fi again, or the app's traffic unblocked): a new socket within 750 ms, signed in. */
    @Test
    fun aNetworkThatIsBack_connectsWithinTheSpread() = runTest {
        val factory = FakeSocketFactory()
        val signer = FakeSigner()
        val session = readyOnNetwork(factory, signer)
        session.network(PhoneNetwork.None)
        runCurrent()
        advanceTimeBy(30_000)
        session.network(PhoneNetwork.Up(1, validated = true))
        runCurrent()
        advanceTimeBy(NETWORK_SPREAD_MS - 1)
        runCurrent()
        assertEquals(1, factory.sockets.size, "not before the random moment")
        advanceTimeBy(1)
        runCurrent()
        assertEquals(2, factory.sockets.size)
        assertEquals(SessionState.Connecting, session.state.value)
        signIn(factory, signer)
        assertEquals(SessionState.Ready, session.state.value)
        assertEquals(2, session.signIns)
    }

    /**
     * A network first without internet, then validated: the tries on it fail, and the session's own
     * waits grow (1 s, 2 s, then 5 s); the report that it reaches the internet now tries at once.
     */
    @Test
    fun aNetworkThatIsValidatedLater_isTriedAgain() = runTest {
        val factory = FakeSocketFactory()
        val signer = FakeSigner()
        val session = readyOnNetwork(factory, signer, spread = 0)
        session.network(PhoneNetwork.None)
        runCurrent()
        session.network(PhoneNetwork.Up(2, validated = false))
        runCurrent()
        assertEquals(2, factory.sockets.size, "tried on the network that came, validated or not")
        factory.last.listener.onClosed(RuntimeException("no route"))
        runCurrent()
        advanceTimeBy(1_000)
        runCurrent()
        assertEquals(3, factory.sockets.size)
        factory.last.listener.onClosed(RuntimeException("no route"))
        runCurrent()
        advanceTimeBy(2_000)
        runCurrent()
        assertEquals(4, factory.sockets.size)
        factory.last.listener.onClosed(RuntimeException("no route"))
        runCurrent()
        assertEquals(5L, assertIs<SessionState.Offline>(session.state.value).retryInSeconds)
        // 5.5 s after the first try, 2.5 s before the session's own next one: validated now.
        advanceTimeBy(2_500)
        runCurrent()
        assertEquals(4, factory.sockets.size)
        session.network(PhoneNetwork.Up(2, validated = true))
        runCurrent()
        assertEquals(5, factory.sockets.size, "tried when it reaches the internet, not 2.5 s later")
        signIn(factory, signer)
        assertEquals(SessionState.Ready, session.state.value)
        advanceTimeBy(10_000)
        runCurrent()
        assertEquals(5, factory.sockets.size, "signed in on this network: nothing more")
    }

    /** Another network took over (Wi-Fi to mobile): the socket on the old one may be dead without a sign, so a new one. */
    @Test
    fun anotherNetwork_whileSignedIn_opensANewSocket() = runTest {
        val factory = FakeSocketFactory()
        val signer = FakeSigner()
        val session = readyOnNetwork(factory, signer)
        // The same network reported again, now or validated: nothing happens.
        session.network(PhoneNetwork.Up(1, validated = false))
        session.network(PhoneNetwork.Up(1, validated = true))
        runCurrent()
        advanceTimeBy(10_000)
        runCurrent()
        assertEquals(1, factory.sockets.size)
        val old = factory.last
        session.network(PhoneNetwork.Up(2, validated = true))
        runCurrent()
        advanceTimeBy(NETWORK_SPREAD_MS)
        runCurrent()
        assertTrue(old.closed)
        assertEquals(2, factory.sockets.size)
        signIn(factory, signer)
        assertEquals(SessionState.Ready, session.state.value)
        // Back to the first network before the random moment: the socket stays.
        session.network(PhoneNetwork.Up(3, validated = true))
        session.network(PhoneNetwork.Up(2, validated = true))
        runCurrent()
        advanceTimeBy(10_000)
        runCurrent()
        assertEquals(2, factory.sockets.size)
    }

    /** A network that comes and goes every second for half a minute: at most one try per 5 s, and none of them while it is gone. */
    @Test
    fun aFlappingNetwork_bringsAtMostOneTryPerGap() = runTest {
        val factory = FakeSocketFactory()
        val signer = FakeSigner()
        val session = readyOnNetwork(factory, signer, spread = 0)
        repeat(15) {
            session.network(PhoneNetwork.None)
            runCurrent()
            advanceTimeBy(1_000)
            runCurrent()
            session.network(PhoneNetwork.Up(1, validated = true))
            runCurrent()
            advanceTimeBy(1_000)
            runCurrent()
        }
        val tries = factory.sockets.size - 1
        assertTrue(tries in 1..(30_000 / NETWORK_TRY_GAP_MS).toInt(), "$tries tries in 30 s")
        // Steady again: signed in.
        advanceTimeBy(NETWORK_TRY_GAP_MS)
        runCurrent()
        signIn(factory, signer)
        assertEquals(SessionState.Ready, session.state.value)
    }

    /** The app left the screen and nothing reports the network: the session's own waits again. */
    @Test
    fun noReportAnyMore_bringsBackTheOwnWaits() = runTest {
        val factory = FakeSocketFactory()
        val signer = FakeSigner()
        val session = readyOnNetwork(factory, signer)
        session.network(PhoneNetwork.None)
        runCurrent()
        session.network(PhoneNetwork.Unknown)
        runCurrent()
        assertEquals(1L, assertIs<SessionState.Offline>(session.state.value).retryInSeconds)
        advanceTimeBy(1_000)
        runCurrent()
        assertEquals(2, factory.sockets.size)
    }

    /**
     * The network came, and the app left the screen before the try on it (at most 750 ms later, or
     * 5 s after the last one): the try goes with the reports, and the session's own waits plan the
     * next one, as they would have without the reports. Before, nothing was planned at all.
     */
    @Test
    fun leavingTheScreen_beforeTheTryOnTheNetwork_bringsBackTheOwnWaits() = runTest {
        val factory = FakeSocketFactory()
        val signer = FakeSigner()
        val session = readyOnNetwork(factory, signer)
        session.network(PhoneNetwork.None)
        runCurrent()
        session.network(PhoneNetwork.Up(2, validated = true))
        runCurrent()
        advanceTimeBy(100)
        runCurrent()
        session.network(PhoneNetwork.Unknown)
        runCurrent()
        assertEquals(1L, assertIs<SessionState.Offline>(session.state.value).retryInSeconds, "a try is planned")
        // The own wait, 1 s less the spread at its most (750 ms); the try on the network does not come too.
        advanceTimeBy(750)
        runCurrent()
        assertEquals(2, factory.sockets.size)
        signIn(factory, signer)
        assertEquals(SessionState.Ready, session.state.value)
        advanceTimeBy(10_000)
        runCurrent()
        assertEquals(2, factory.sockets.size)
    }

    /** Stopped (the app in the background a minute): a network report starts nothing; started again, it connects once. */
    @Test
    fun aStoppedSession_ignoresTheNetwork() = runTest {
        val factory = FakeSocketFactory()
        val signer = FakeSigner()
        val session = readyOnNetwork(factory, signer)
        session.stop()
        runCurrent()
        session.network(PhoneNetwork.None)
        session.network(PhoneNetwork.Up(2, validated = true))
        runCurrent()
        advanceTimeBy(10_000)
        runCurrent()
        assertEquals(SessionState.Idle, session.state.value)
        assertEquals(1, factory.sockets.size)
        // Started again on the network Android reported last: no second socket for it.
        session.start()
        runCurrent()
        assertEquals(2, factory.sockets.size)
        session.network(PhoneNetwork.Up(2, validated = true))
        runCurrent()
        advanceTimeBy(10_000)
        runCurrent()
        assertEquals(2, factory.sockets.size)
    }
}
