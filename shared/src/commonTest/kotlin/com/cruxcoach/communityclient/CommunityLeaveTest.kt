package com.cruxcoach.communityclient

import com.cruxcoach.communityclient.CommunityTestEvents.ALICE
import com.cruxcoach.communityclient.CommunityTestEvents.BOB
import com.cruxcoach.communityclient.CommunityTestEvents.RELAY
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Leaving the community (NIP-43 kind 28936) and the user's role from the relay's member list,
 * with the relay's answers at d676c7b (`buzz-relay` `handlers/ingest.rs`, `state.rs`).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CommunityLeaveTest {
    private val me = BOB
    private val now = 1_800_000_000L
    private val factory = FakeSocketFactory()
    private val signer = FakeSigner(me)
    private val answered = HashSet<String>()

    /** Names the relay's key; every query is empty. */
    private val http = object : CommunityHttp {
        override suspend fun get(url: String, headers: Map<String, String>) = HttpResult(200, """{"self":"$RELAY"}""")
        override suspend fun post(url: String, body: String, headers: Map<String, String>) = HttpResult(200, "[]")
    }

    private fun result(accepted: Boolean, message: String) =
        PublishResult(CommunityTestEvents.event(CommunityLeave.KIND, listOf(listOf("-"))), accepted, message)

    @Test
    fun outcome_followsTheRelaysAnswers() {
        assertEquals(LeaveOutcome.LEFT, CommunityLeave.outcomeOf(result(true, "info: you have left this relay")))
        // The relay closes the member's sockets with this before its own OK can go out.
        assertEquals(LeaveOutcome.LEFT, CommunityLeave.outcomeOf(result(false, "restricted: you left this relay")))
        assertEquals(LeaveOutcome.NOT_MEMBER, CommunityLeave.outcomeOf(result(false, "invalid: you are not a relay member")))
        assertEquals(LeaveOutcome.NOT_MEMBER, CommunityLeave.outcomeOf(result(false, "restricted: not a relay member")))
        assertEquals(LeaveOutcome.OWNER, CommunityLeave.outcomeOf(result(false, "invalid: relay owner cannot leave")))
        assertEquals(LeaveOutcome.OFFLINE, CommunityLeave.outcomeOf(result(false, "offline: connection closed")))
        assertEquals(LeaveOutcome.OFFLINE, CommunityLeave.outcomeOf(result(false, "timeout: no answer from the relay")))
        assertEquals(LeaveOutcome.RATE_LIMITED, CommunityLeave.outcomeOf(result(false, "rate-limited: quota exceeded; retry in 30s")))
        assertEquals(LeaveOutcome.REFUSED, CommunityLeave.outcomeOf(result(false, "invalid: leave request timestamp out of range (delta=300s, max ±120s)")))
        assertEquals(LeaveOutcome.REFUSED, CommunityLeave.outcomeOf(result(false, "blocked: you are banned from this community")))
    }

    @Test
    fun theRequest_isWhatBuzzDesktopSends() {
        val request = CommunityLeave.request(now)
        assertEquals(28936, request.kind)
        assertEquals(listOf(listOf("-")), request.tags)
        assertEquals("", request.content)
        assertEquals(now, request.createdAt)
    }

    @Test
    fun role_comesFromTheNewestListTheRelaySigned() {
        fun list(pubkey: String, at: Long, vararg members: Pair<String, String>) = CommunityTestEvents.event(
            CommunityLeave.MEMBERSHIP_LIST_KIND,
            listOf(listOf("-")) + members.map { (key, role) -> listOf("member", key, role) },
            pubkey = pubkey, createdAt = at, id = CommunityTestEvents.id(at.toInt()),
        )
        val older = list(RELAY, 10, me to "member")
        val newer = list(RELAY, 20, ALICE to "owner", me to "admin")
        val forged = list(ALICE, 30, me to "owner")
        assertEquals("admin", CommunityLeave.roleOf(listOf(older, newer, forged), RELAY, me))
        assertEquals("owner", CommunityLeave.roleOf(listOf(newer), RELAY, ALICE))
        assertNull(CommunityLeave.roleOf(listOf(forged), RELAY, me), "only the relay's own list counts")
        assertNull(CommunityLeave.roleOf(listOf(list(RELAY, 40, ALICE to "owner")), RELAY, me), "a list without me")
    }

    private fun TestScope.startedClient(member: Boolean = true): Pair<CommunityClient, CoroutineScope> {
        val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        val client = CommunityClient(CommunityEndpoint("community.example"), factory, http, signer, { true }, { now }, scope)
        client.start()
        runCurrent()
        factory.last.listener.onOpen()
        factory.last.listener.onMessage("""["AUTH","c"]""")
        runCurrent()
        val auth = signer.signed.last { it.kind == CommunityKinds.AUTH }
        val answer = if (member) "true,\"\"" else "false,\"restricted: not a relay member\""
        factory.last.listener.onMessage("""["OK","${auth.id}",$answer]""")
        runCurrent()
        endStoredEvents()
        return client to scope
    }

    /** Ends every query not answered yet (rooms, unread) with EOSE; [except] keeps some open. */
    private fun TestScope.endStoredEvents(except: (String) -> Boolean = { false }) {
        repeat(3) {
            for (frame in factory.last.frames("REQ")) {
                val id = CommunityJson.parseToJsonElement(frame).jsonArray[1].jsonPrimitive.content
                if (except(frame) || !answered.add(id)) continue
                factory.last.listener.onMessage("""["EOSE","$id"]""")
            }
            runCurrent()
        }
    }

    @Test
    fun leave_endsWithTheRelaysClosingAnswer() = runTest {
        val (client, scope) = startedClient()
        val leaving = async { client.leaveCommunity(now) }
        runCurrent()
        val leave = signer.signed.single { it.kind == CommunityLeave.KIND }
        assertEquals(listOf(listOf("-")), leave.tags)
        assertTrue(factory.last.frames("EVENT").any { leave.id in it })
        factory.last.listener.onMessage("""["OK","${leave.id}",false,"restricted: you left this relay"]""")
        factory.last.listener.onClosed(null)
        runCurrent()
        assertEquals(LeaveOutcome.LEFT, leaving.await())
        client.stop()
        scope.cancel()
    }

    @Test
    fun leave_asTheOwner_isRefused() = runTest {
        val (client, scope) = startedClient()
        val leaving = async { client.leaveCommunity(now) }
        runCurrent()
        val leave = signer.signed.single { it.kind == CommunityLeave.KIND }
        factory.last.listener.onMessage("""["OK","${leave.id}",false,"invalid: relay owner cannot leave"]""")
        runCurrent()
        assertEquals(LeaveOutcome.OWNER, leaving.await())
        client.stop()
        scope.cancel()
    }

    @Test
    fun leave_whenTheRelayAlreadySaidNoMember_sendsNothing() = runTest {
        val (client, scope) = startedClient(member = false)
        assertEquals(LeaveOutcome.NOT_MEMBER, client.leaveCommunity(now))
        assertTrue(signer.signed.none { it.kind == CommunityLeave.KIND })
        client.stop()
        scope.cancel()
    }

    @Test
    fun role_isReadFromTheRelaysMemberList() = runTest {
        val (client, scope) = startedClient()
        val role = async { client.relayRole() }
        runCurrent()
        val frame = factory.last.frames("REQ").last { "${CommunityLeave.MEMBERSHIP_LIST_KIND}" in it }
        val id = CommunityJson.parseToJsonElement(frame).jsonArray[1].jsonPrimitive.content
        val list = CommunityTestEvents.event(
            CommunityLeave.MEMBERSHIP_LIST_KIND,
            listOf(listOf("-"), listOf("member", ALICE, "owner"), listOf("member", me, "admin")),
            pubkey = RELAY, createdAt = now - 60, id = CommunityTestEvents.id(77),
        )
        factory.last.listener.onMessage("""["EVENT","$id",${list.toJson()}]""")
        factory.last.listener.onMessage("""["EOSE","$id"]""")
        runCurrent()
        assertEquals("admin", role.await())
        client.stop()
        scope.cancel()
    }
}
