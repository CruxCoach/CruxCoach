package com.cruxcoach.communityclient

import com.cruxcoach.communityclient.CommunityTestEvents.CHANNEL
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** Signs by stamping a deterministic id; the verifier in these tests trusts every event. */
internal class FakeSigner(override val pubkey: String = CommunityTestEvents.BOB) : CommunitySigner {
    var count = 0
    val signed = mutableListOf<CommunityEvent>()
    override suspend fun sign(event: UnsignedEvent): CommunityEvent {
        count++
        return CommunityEvent(
            id = sha256Hex("${event.kind}:${event.createdAt}:${event.tags}:${event.content}:$count".encodeToByteArray()),
            pubkey = pubkey, createdAt = event.createdAt, kind = event.kind, tags = event.tags, content = event.content,
            sig = CommunityTestEvents.SIG,
        ).also { signed += it }
    }
}

/** A socket the test drives by hand. */
internal class FakeSocketFactory : CommunitySocketFactory {
    val sockets = mutableListOf<FakeSocket>()
    val last: FakeSocket get() = sockets.last()

    override fun open(url: String, listener: CommunitySocketListener): CommunitySocket =
        FakeSocket(url, listener).also { sockets += it }

    class FakeSocket(val url: String, val listener: CommunitySocketListener) : CommunitySocket {
        val sent = mutableListOf<String>()
        var closed = false
        override fun send(text: String): Boolean = !closed && sent.add(text)
        override fun close() { closed = true }
        fun frames(prefix: String) = sent.filter { it.startsWith("[\"$prefix\"") }
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class CommunitySessionTest {
    private val endpoint = CommunityEndpoint("community.example")

    private fun TestScope.newSession(
        factory: FakeSocketFactory,
        signer: FakeSigner = FakeSigner(),
        verifier: EventVerifier = EventVerifier { true },
    ): Pair<CommunitySession, CoroutineScope> {
        val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        return CommunitySession(endpoint, factory, signer, verifier, { 1_000 }, scope) to scope
    }

    @Test
    fun answersTheChallenge_thenSendsQueuedSubscriptions() = runTest {
        val factory = FakeSocketFactory()
        val signer = FakeSigner()
        val (session, scope) = newSession(factory, signer)
        session.relayPubkey = CommunityTestEvents.RELAY
        val items = async { session.subscribe(listOf(CommunityFilters.channelDirectory())).take(2).toList() }
        session.start()
        runCurrent()
        val socket = factory.last
        assertEquals("wss://community.example", socket.url)
        assertEquals(SessionState.Connecting, session.state.value)
        socket.listener.onOpen()
        runCurrent()
        assertEquals(SessionState.Authenticating, session.state.value)
        assertTrue(socket.frames("REQ").isEmpty(), "no REQ before the relay accepted the sign-in")

        socket.listener.onMessage("""["AUTH","challenge-1"]""")
        runCurrent()
        val auth = signer.signed.single()
        assertEquals(22242, auth.kind)
        assertEquals(listOf(listOf("relay", "wss://community.example"), listOf("challenge", "challenge-1")), auth.tags)
        assertEquals(listOf(ClientFrames.auth(auth)), socket.frames("AUTH"))

        socket.listener.onMessage("""["OK","${auth.id}",true,""]""")
        runCurrent()
        assertEquals(SessionState.Ready, session.state.value)
        val req = socket.frames("REQ").single()
        val subId = req.substringAfter("[\"REQ\",\"").substringBefore('"')

        socket.listener.onMessage("""["EVENT","$subId",${CommunityTestEvents.groupMetadata.toJson()}]""")
        socket.listener.onMessage("""["EOSE","$subId"]""")
        runCurrent()
        assertEquals(listOf(SubscriptionItem.Event(CommunityTestEvents.groupMetadata), SubscriptionItem.Eose), items.await())
        runCurrent()
        assertEquals(listOf(ClientFrames.close(subId)), socket.frames("CLOSE"))
        scope.cancel()
    }

    @Test
    fun notAMember_stopsWithoutRetrying() = runTest {
        val factory = FakeSocketFactory()
        val signer = FakeSigner()
        val (session, scope) = newSession(factory, signer)
        session.start()
        runCurrent()
        factory.last.listener.onOpen()
        factory.last.listener.onMessage("""["AUTH","c"]""")
        runCurrent()
        factory.last.listener.onMessage("""["OK","${signer.signed.single().id}",false,"restricted: not a relay member"]""")
        runCurrent()
        assertIs<SessionState.NotMember>(session.state.value)
        advanceTimeBy(120_000)
        runCurrent()
        assertEquals(1, factory.sockets.size)
        scope.cancel()
    }

    @Test
    fun lostConnection_reconnectsAndResubscribes() = runTest {
        val factory = FakeSocketFactory()
        val signer = FakeSigner()
        val (session, scope) = newSession(factory, signer)
        val collector = async { session.subscribe(listOf(CommunityFilters.channelDirectory())).first() }
        session.start()
        runCurrent()
        suspend fun signIn() {
            factory.last.listener.onOpen()
            factory.last.listener.onMessage("""["AUTH","c${factory.sockets.size}"]""")
            runCurrent()
            factory.last.listener.onMessage("""["OK","${signer.signed.last().id}",true,""]""")
            runCurrent()
        }
        signIn()
        assertEquals(1, factory.last.frames("REQ").size)
        factory.last.listener.onClosed(RuntimeException("network down"))
        runCurrent()
        val offline = assertIs<SessionState.Offline>(session.state.value)
        assertEquals(1L, offline.retryInSeconds)
        advanceTimeBy(1_001)
        runCurrent()
        assertEquals(2, factory.sockets.size)
        signIn()
        assertEquals(SessionState.Ready, session.state.value)
        assertEquals(1, factory.last.frames("REQ").size, "the open subscription is sent again")
        collector.cancel()
        scope.cancel()
    }

    @Test
    fun retryNow_connectsAtOnceWhileOffline_andDoesNothingWhileConnected() = runTest {
        val factory = FakeSocketFactory()
        val signer = FakeSigner()
        val (session, scope) = newSession(factory, signer)
        session.start()
        runCurrent()
        // Connecting: nothing to retry.
        session.retryNow()
        runCurrent()
        assertEquals(1, factory.sockets.size)
        factory.last.listener.onClosed(RuntimeException("network down"))
        runCurrent()
        assertIs<SessionState.Offline>(session.state.value)
        // Waiting for the next try; the user taps "Retry".
        session.retryNow()
        runCurrent()
        assertEquals(2, factory.sockets.size)
        assertEquals(SessionState.Connecting, session.state.value)
        // The timer of the try before must not open a third socket.
        advanceTimeBy(5_000)
        runCurrent()
        assertEquals(2, factory.sockets.size)
        factory.last.listener.onOpen()
        factory.last.listener.onMessage("""["AUTH","c"]""")
        runCurrent()
        factory.last.listener.onMessage("""["OK","${signer.signed.last().id}",true,""]""")
        runCurrent()
        assertEquals(SessionState.Ready, session.state.value)
        session.retryNow()
        runCurrent()
        assertEquals(2, factory.sockets.size, "connected: nothing to retry")
        scope.cancel()
    }

    @Test
    fun rateLimited_eventsAndRequests_areSentAgainAfterTheWait() = runTest {
        val factory = FakeSocketFactory()
        val signer = FakeSigner()
        val (session, scope) = newSession(factory, signer)
        session.start()
        runCurrent()
        factory.last.listener.onOpen()
        factory.last.listener.onMessage("""["AUTH","c"]""")
        runCurrent()
        factory.last.listener.onMessage("""["OK","${signer.signed.last().id}",true,""]""")
        runCurrent()

        val sending = async { session.publish(CommunityEventTemplates.streamMessage(CHANNEL, "hello", 1_000)) }
        runCurrent()
        val sent = signer.signed.last()
        factory.last.listener.onMessage("""["OK","${sent.id}",false,"rate-limited: quota exceeded; retry in 2s"]""")
        runCurrent()
        assertEquals(1, factory.last.frames("EVENT").size, "not before the wait")
        advanceTimeBy(3_001) // the wait plus up to a second of spread
        runCurrent()
        assertEquals(2, factory.last.frames("EVENT").size, "sent again after the wait")
        factory.last.listener.onMessage("""["OK","${sent.id}",true,""]""")
        runCurrent()
        assertTrue(sending.await().accepted)

        // A wait longer than the sender waits is no retry: the sender learns why at once.
        val later = async { session.publish(CommunityEventTemplates.streamMessage(CHANNEL, "later", 1_000)) }
        runCurrent()
        factory.last.listener.onMessage("""["OK","${signer.signed.last().id}",false,"rate-limited: quota exceeded; retry in 40s"]""")
        runCurrent()
        assertEquals("rate-limited: quota exceeded; retry in 40s", later.await().message)

        // Nor is a wait the resend and its answer would not fit in: the sender here waits 3 s.
        val sendsBefore = factory.last.frames("EVENT").size
        val short = async { session.publish(CommunityEventTemplates.streamMessage(CHANNEL, "short", 1_000), timeoutMs = 3_000) }
        runCurrent()
        factory.last.listener.onMessage("""["OK","${signer.signed.last().id}",false,"rate-limited: quota exceeded; retry in 2s"]""")
        runCurrent()
        assertEquals("rate-limited: quota exceeded; retry in 2s", short.await().message)
        advanceTimeBy(5_000)
        runCurrent()
        assertEquals(sendsBefore + 1, factory.last.frames("EVENT").size, "never sent again")

        val querying = async { session.query(listOf(CommunityFilters.channelDirectory())) }
        runCurrent()
        val subId = factory.last.frames("REQ").last().substringAfter("[\"REQ\",\"").substringBefore('"')
        factory.last.listener.onMessage("""["CLOSED","$subId","rate-limited: too many concurrent requests"]""")
        advanceTimeBy(2_001)
        runCurrent()
        assertEquals(2, factory.last.frames("REQ").count { it.contains(subId) }, "the request is sent again")
        factory.last.listener.onMessage("""["EOSE","$subId"]""")
        runCurrent()
        assertTrue(querying.await().isEmpty())
        scope.cancel()
    }

    @Test
    fun aFollowedSubscription_theRelayEnds_isAskedForAgain_butNotARefusedOne() = runTest {
        val factory = FakeSocketFactory()
        val signer = FakeSigner()
        val (session, scope) = newSession(factory, signer)
        session.start()
        runCurrent()
        factory.last.listener.onOpen()
        factory.last.listener.onMessage("""["AUTH","c"]""")
        runCurrent()
        factory.last.listener.onMessage("""["OK","${signer.signed.last().id}",true,""]""")
        runCurrent()
        val items = mutableListOf<SubscriptionItem>()
        scope.launch { session.follow(listOf(CommunityFilters.channelDirectory())).collect { items += it } }
        runCurrent()
        fun newest() = factory.last.frames("REQ").last().substringAfter("[\"REQ\",\"").substringBefore('"')
        val first = newest()
        factory.last.listener.onMessage("""["EOSE","$first"]""")
        factory.last.listener.onMessage("""["CLOSED","$first","error: shutting down"]""")
        runCurrent()
        assertEquals(listOf(SubscriptionItem.Eose, SubscriptionItem.Closed("error: shutting down")), items)
        assertEquals(1, factory.last.frames("REQ").size, "not at once")
        advanceTimeBy(6_251) // the first wait and up to a quarter of it
        runCurrent()
        assertEquals(2, factory.last.frames("REQ").size, "asked for again")

        // It ends again: the next wait is longer.
        factory.last.listener.onMessage("""["CLOSED","${newest()}","error: shutting down"]""")
        advanceTimeBy(6_251)
        runCurrent()
        assertEquals(2, factory.last.frames("REQ").size)
        advanceTimeBy(12_500)
        runCurrent()
        assertEquals(3, factory.last.frames("REQ").size)

        // No longer a member of the room: that answer stands.
        factory.last.listener.onMessage("""["CLOSED","${newest()}","restricted: not a member"]""")
        advanceTimeBy(600_000)
        runCurrent()
        assertEquals(3, factory.last.frames("REQ").size)
        assertEquals(SubscriptionItem.Closed("restricted: not a member"), items.last())
        scope.cancel()
    }

    @Test
    fun publish_waitsForOk_andDropsBadSignatures() = runTest {
        val factory = FakeSocketFactory()
        val signer = FakeSigner()
        val (session, scope) = newSession(factory, signer, verifier = { it.content != "forged" })
        session.start()
        runCurrent()
        factory.last.listener.onOpen()
        factory.last.listener.onMessage("""["AUTH","c"]""")
        runCurrent()
        factory.last.listener.onMessage("""["OK","${signer.signed.last().id}",true,""]""")
        runCurrent()

        val sending = async { session.publish(CommunityEventTemplates.streamMessage(CHANNEL, "hello", 1_000)) }
        runCurrent()
        val sent = signer.signed.last()
        assertEquals(listOf(ClientFrames.event(sent)), factory.last.frames("EVENT"))
        factory.last.listener.onMessage("""["OK","${sent.id}",true,""]""")
        runCurrent()
        assertTrue(sending.await().accepted)

        val refused = async { session.publish(CommunityEventTemplates.streamMessage(CHANNEL, "x", 1_000)) }
        runCurrent()
        factory.last.listener.onMessage("""["OK","${signer.signed.last().id}",false,"restricted: only members can post in this channel"]""")
        runCurrent()
        assertEquals("restricted: only members can post in this channel", refused.await().message)

        // Relay-only kinds signed by someone else, and bad signatures, never reach a subscriber.
        session.relayPubkey = CommunityTestEvents.RELAY
        val got = async { session.subscribe(listOf(CommunityFilters.channelDirectory())).take(2).toList() }
        runCurrent()
        val subId = factory.last.frames("REQ").last().substringAfter("[\"REQ\",\"").substringBefore('"')
        val fakeMeta = CommunityTestEvents.groupMetadata.copy(pubkey = CommunityTestEvents.ALICE)
        val fakeNotice = CommunityTestEvents.memberJoined.copy(pubkey = CommunityTestEvents.ALICE)
        val forged = CommunityTestEvents.message.copy(content = "forged")
        for (e in listOf(fakeMeta, fakeNotice, forged, CommunityTestEvents.groupMetadata)) {
            factory.last.listener.onMessage("""["EVENT","$subId",${e.toJson()}]""")
        }
        factory.last.listener.onMessage("""["EOSE","$subId"]""")
        runCurrent()
        assertEquals(listOf(SubscriptionItem.Event(CommunityTestEvents.groupMetadata), SubscriptionItem.Eose), got.await())
        scope.cancel()
    }

    @Test
    fun relaySignedKinds_areDroppedWhileTheRelayKeyIsUnknown() = runTest {
        val factory = FakeSocketFactory()
        val signer = FakeSigner()
        val (session, scope) = newSession(factory, signer)
        session.start()
        runCurrent()
        factory.last.listener.onOpen()
        factory.last.listener.onMessage("""["AUTH","c"]""")
        runCurrent()
        factory.last.listener.onMessage("""["OK","${signer.signed.last().id}",true,""]""")
        runCurrent()
        val got = async { session.subscribe(listOf(CommunityFilters.channelDirectory())).take(2).toList() }
        runCurrent()
        val subId = factory.last.frames("REQ").last().substringAfter("[\"REQ\",\"").substringBefore('"')
        // Without NIP-11 `self` nobody can prove a room list is the relay's: fail closed.
        factory.last.listener.onMessage("""["EVENT","$subId",${CommunityTestEvents.groupMetadata.toJson()}]""")
        factory.last.listener.onMessage("""["EVENT","$subId",${CommunityTestEvents.message.toJson()}]""")
        factory.last.listener.onMessage("""["EOSE","$subId"]""")
        runCurrent()
        assertEquals(listOf(SubscriptionItem.Event(CommunityTestEvents.message), SubscriptionItem.Eose), got.await())
        scope.cancel()
    }

    @Test
    fun refusedSignIn_closesTheSocket_andRetriesOnce() = runTest {
        val factory = FakeSocketFactory()
        val refusing = object : CommunitySigner {
            override val pubkey = CommunityTestEvents.BOB
            override suspend fun sign(event: UnsignedEvent): CommunityEvent = throw IllegalStateException("refused")
        }
        val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        val session = CommunitySession(endpoint, factory, refusing, { true }, { 1_000 }, scope)
        session.start()
        runCurrent()
        val first = factory.last
        first.listener.onOpen()
        first.listener.onMessage("""["AUTH","c"]""")
        runCurrent()
        assertTrue(first.closed, "the socket of a refused sign-in is closed right away")
        assertEquals(1L, assertIs<SessionState.Offline>(session.state.value).retryInSeconds)
        // The relay's own close of that socket arrives later and must not count as a second loss.
        first.listener.onClosed(RuntimeException("auth timeout"))
        runCurrent()
        assertEquals(1L, assertIs<SessionState.Offline>(session.state.value).retryInSeconds)
        advanceTimeBy(1_001)
        runCurrent()
        assertEquals(2, factory.sockets.size)
        scope.cancel()
    }

    @Test
    fun query_withoutEose_failsWithCommunityException_andCloses() = runTest {
        val factory = FakeSocketFactory()
        val signer = FakeSigner()
        val (session, scope) = newSession(factory, signer)
        session.start()
        runCurrent()
        factory.last.listener.onOpen()
        factory.last.listener.onMessage("""["AUTH","c"]""")
        runCurrent()
        factory.last.listener.onMessage("""["OK","${signer.signed.last().id}",true,""]""")
        runCurrent()

        // A plain exception, not a cancellation: a query running next to another one must fail the pair.
        val result = async { runCatching { session.query(listOf(CommunityFilters.channelDirectory()), timeoutMs = 5_000) } }
        runCurrent()
        assertEquals(1, factory.last.frames("REQ").size)
        advanceTimeBy(5_001)
        runCurrent()
        assertIs<CommunityException>(result.await().exceptionOrNull())
        assertEquals(1, factory.last.frames("CLOSE").size)
        scope.cancel()
    }

    @Test
    fun publish_whileOffline_failsFast() = runTest {
        val (session, scope) = newSession(FakeSocketFactory())
        val result = async { session.publish(CommunityEventTemplates.streamMessage(CHANNEL, "x", 1)) }
        runCurrent()
        assertTrue(!result.await().accepted)
        assertTrue(result.await().message.startsWith("offline"))
        scope.cancel()
    }

    /** A signer that asks its user first, as Amber does: the test answers. */
    private class AskingSigner(private val fake: FakeSigner = FakeSigner()) : CommunitySigner {
        val asked = mutableListOf<kotlinx.coroutines.CompletableDeferred<Exception?>>()
        override val pubkey: String get() = fake.pubkey
        override suspend fun sign(event: UnsignedEvent): CommunityEvent {
            val answer = kotlinx.coroutines.CompletableDeferred<Exception?>().also { asked += it }
            answer.await()?.let { throw it }
            return fake.sign(event)
        }
    }

    private fun TestScope.askedToSignIn(factory: FakeSocketFactory, signer: AskingSigner): Pair<CommunitySession, CoroutineScope> {
        val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        val session = CommunitySession(endpoint, factory, signer, { true }, { 1_000 }, scope)
        session.start()
        runCurrent()
        factory.last.listener.onOpen()
        factory.last.listener.onMessage("""["AUTH","c"]""")
        runCurrent()
        assertEquals(1, signer.asked.size)
        return session to scope
    }

    /** Approving the sign-in in Amber takes its time: the same connection waits, and Amber is asked once. */
    @Test
    fun theSignIn_waitsForTheUsersApproval_onTheSameConnection() = runTest {
        val factory = FakeSocketFactory()
        val signer = AskingSigner()
        val (session, scope) = askedToSignIn(factory, signer)
        advanceTimeBy(119_000)
        runCurrent()
        assertEquals(SessionState.Authenticating, session.state.value)
        assertEquals(1, factory.sockets.size)
        signer.asked.single().complete(null)
        runCurrent()
        assertEquals(1, factory.last.frames("AUTH").size)
        // Signed: from now on the relay has its usual ten seconds.
        advanceTimeBy(10_001)
        runCurrent()
        assertIs<SessionState.Offline>(session.state.value)
        assertEquals(1, signer.asked.size)
        scope.cancel()
    }

    /** Refused or unanswered, the sign-in is not asked for again until the user wants it, whatever the network does. */
    @Test
    fun aDeclinedSignIn_waitsForTheUser() = runTest {
        for ((answer, problem) in listOf(SignerNoAnswerException() to SignerProblem.NO_ANSWER, SignerRefusedException() to SignerProblem.REFUSED)) {
            val factory = FakeSocketFactory()
            val signer = AskingSigner()
            val (session, scope) = askedToSignIn(factory, signer)
            signer.asked.single().complete(answer)
            runCurrent()
            val offline = assertIs<SessionState.Offline>(session.state.value)
            assertEquals(problem, offline.signer)
            assertEquals(null, offline.retryInSeconds)
            session.network(PhoneNetwork.Unknown)
            session.network(PhoneNetwork.Up(2, validated = true))
            advanceTimeBy(300_000)
            runCurrent()
            assertEquals(1, factory.sockets.size)

            session.retryNow()
            runCurrent()
            assertEquals(2, factory.sockets.size)
            factory.last.listener.onOpen()
            factory.last.listener.onMessage("""["AUTH","d"]""")
            runCurrent()
            assertEquals(2, signer.asked.size)
            scope.cancel()
        }
    }

    /** Not the user's answer (Amber cannot be asked while the app is off screen): the session tries again as before. */
    @Test
    fun aSignInThatCouldNotBeSigned_isTriedAgain() = runTest {
        val factory = FakeSocketFactory()
        val signer = AskingSigner()
        val (session, scope) = askedToSignIn(factory, signer)
        signer.asked.single().complete(IllegalStateException("no activity to launch from"))
        runCurrent()
        assertEquals(1L, assertIs<SessionState.Offline>(session.state.value).retryInSeconds)
        advanceTimeBy(1_001)
        runCurrent()
        assertEquals(2, factory.sockets.size)
        scope.cancel()
    }
}
