package com.cruxcoach.communityclient

import com.cruxcoach.communityclient.CommunityTestEvents.ALICE
import com.cruxcoach.communityclient.CommunityTestEvents.BOB
import com.cruxcoach.communityclient.CommunityTestEvents.RELAY
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Answers the relay info with the relay's key, and every query with [messages] (the user's own query with none). */
private class FakeHttp(var messages: List<CommunityEvent> = emptyList()) : CommunityHttp {
    override suspend fun get(url: String, headers: Map<String, String>) = HttpResult(200, """{"self":"$RELAY"}""")

    override suspend fun post(url: String, body: String, headers: Map<String, String>): HttpResult {
        val answer = if ("\"authors\"" in body) emptyList() else messages
        return HttpResult(200, "[" + answer.joinToString(",") { it.toJson() } + "]")
    }
}

/**
 * The client over a fake socket and fake HTTP, with a clock the test sets: the room list with its
 * owners, joining and leaving, and "Mark all read".
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CommunityClientTest {
    private val me = BOB
    private var now = 1_800_000_000L
    private val factory = FakeSocketFactory()
    private val signer = FakeSigner(me)
    private val http = FakeHttp()
    private val answered = HashSet<String>()

    /** Room → its member list as (key, role); the relay names only lists with the user to them. */
    private val members = mutableMapOf(
        OWNED to listOf(me to "owner", ALICE to "member"),
        SHARED to listOf(me to "owner", ALICE to "owner"),
        JOINED to listOf(ALICE to "owner", me to "member"),
        OPEN to listOf(ALICE to "owner"),
    )
    private var revision = 1_700_000_000L

    private fun meta(id: String, n: Int) = CommunityTestEvents.event(
        CommunityKinds.GROUP_METADATA,
        listOf(listOf("d", id), listOf("name", "room $n"), listOf("t", "stream"), listOf("public")),
        pubkey = RELAY, id = CommunityTestEvents.id(100 + n),
    )

    private fun stored(filter: JsonObject): List<CommunityEvent> {
        val kinds = filter["kinds"]?.jsonArray?.map { it.jsonPrimitive.int }.orEmpty()
        return when {
            CommunityKinds.GROUP_MEMBERS in kinds -> members.entries.mapIndexedNotNull { n, (room, list) ->
                if (list.none { it.first == me }) return@mapIndexedNotNull null
                CommunityTestEvents.event(
                    CommunityKinds.GROUP_MEMBERS,
                    listOf(listOf("d", room)) + list.map { (key, role) -> listOf("p", key, "", role) },
                    pubkey = RELAY, createdAt = revision, id = CommunityTestEvents.id((revision % 1_000).toInt() * 10 + n + 1_000),
                )
            }
            CommunityKinds.GROUP_METADATA in kinds -> {
                val wanted = filter["#d"]?.jsonArray?.map { it.jsonPrimitive.content }
                ROOMS.mapIndexedNotNull { n, id -> meta(id, n).takeIf { wanted == null || id in wanted } }
            }
            else -> emptyList()
        }
    }

    /** Answers every REQ not answered yet with what the relay holds now, a few rounds deep. */
    private fun TestScope.answerRelay() {
        repeat(4) {
            for (frame in factory.last.frames("REQ")) {
                val parts = CommunityJson.parseToJsonElement(frame).jsonArray
                val id = parts[1].jsonPrimitive.content
                if (!answered.add(id)) continue
                stored(parts[2].jsonObject).forEach { factory.last.listener.onMessage("""["EVENT","$id",${it.toJson()}]""") }
                factory.last.listener.onMessage("""["EOSE","$id"]""")
            }
            runCurrent()
        }
    }

    private fun TestScope.startedClient(): Pair<CommunityClient, CoroutineScope> {
        val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        val client = CommunityClient(CommunityEndpoint("community.example"), factory, http, signer, { true }, { now }, scope)
        client.start()
        runCurrent()
        factory.last.listener.onOpen()
        factory.last.listener.onMessage("""["AUTH","c"]""")
        runCurrent()
        factory.last.listener.onMessage("""["OK","${signer.signed.last { it.kind == 22242 }.id}",true,""]""")
        runCurrent()
        answerRelay()
        return client to scope
    }

    private fun message(n: Int, room: String, at: Long) = CommunityTestEvents.event(
        CommunityKinds.STREAM_MESSAGE, listOf(listOf("h", room)), "m$n", pubkey = ALICE, createdAt = at, id = CommunityTestEvents.id(n),
    )

    private fun CommunityClient.item(id: String) = rooms.value.rooms.single { it.channel.id == id }

    /** After the line dropped: the session's next try connects and signs in. */
    private fun TestScope.signInAgain() {
        testScheduler.advanceTimeBy(1_000)
        runCurrent()
        factory.last.listener.onOpen()
        factory.last.listener.onMessage("""["AUTH","c${factory.sockets.size}"]""")
        runCurrent()
        factory.last.listener.onMessage("""["OK","${signer.signed.last { it.kind == 22242 }.id}",true,""]""")
        runCurrent()
    }

    /** How often a message with [text] went out to the relay, over every connection. */
    private fun published(text: String) = factory.sockets.sumOf { socket -> socket.frames("EVENT").count { "\"content\":\"$text\"" in it } }

    private fun answer(text: String, ok: Boolean, reason: String = "") =
        factory.last.listener.onMessage("""["OK","${signer.signed.last { it.content == text }.id}",$ok,"$reason"]""")

    /**
     * A message written while the line was down goes out by itself once the session is back:
     * exactly once, also over a further reconnect. One the relay refused keeps "Nochmal".
     */
    @Test
    fun aMessageWrittenOffline_goesOutOnce_whenTheSessionIsBack() = runTest {
        val (client, scope) = startedClient()
        client.outbox.send(JOINED, "refused", emptyList())
        runCurrent()
        answer("refused", ok = false, reason = "blocked: not allowed")
        runCurrent()
        factory.last.listener.onClosed(null)
        runCurrent()
        val offline = client.outbox.send(JOINED, "written offline", emptyList())
        runCurrent()
        val failed = client.outbox.items.value.single { it.localId == offline }
        assertEquals(OutgoingState.FAILED, failed.state)
        assertTrue(failed.error.orEmpty().startsWith(PUBLISH_NOT_SENT))
        assertEquals(0, published("written offline"))

        signInAgain()
        assertEquals(1, published("written offline"))
        answer("written offline", ok = true)
        runCurrent()
        assertEquals(OutgoingState.SENT, client.outbox.items.value.single { it.localId == offline }.state)

        factory.last.listener.onClosed(null)
        runCurrent()
        signInAgain()
        assertEquals(1, published("written offline"), "never twice")
        assertEquals(1, published("refused"))
        assertEquals(OutgoingState.FAILED, client.outbox.items.value.single { it.text == "refused" }.state)
        client.stop()
        scope.cancel()
    }

    /** The member list tells where the user is the only owner: there the relay refuses a leave. */
    @Test
    fun loadRooms_marksTheRoomsWhereTheUserIsTheOnlyOwner() = runTest {
        val (client, scope) = startedClient()
        assertTrue(client.item(OWNED).onlyOwner)
        assertFalse(client.item(SHARED).onlyOwner, "another owner is left")
        assertFalse(client.item(JOINED).onlyOwner, "a plain member")
        assertFalse(client.item(OPEN).isMember)
        assertFalse(client.item(OPEN).onlyOwner)
        client.stop()
        scope.cancel()
    }

    /** A leave returns with the relay's answer; the list follows in the background. */
    @Test
    fun leaveRoom_returnsWithTheAnswer_andTheListFollows() = runTest {
        val (client, scope) = startedClient()
        val leaving = async { client.leaveRoom(JOINED) }
        runCurrent()
        val leave = signer.signed.last { it.kind == CommunityKinds.GROUP_LEAVE_REQUEST }
        factory.last.listener.onMessage("""["OK","${leave.id}",true,""]""")
        runCurrent()
        // Answered: done, although the reload has not come back yet.
        assertTrue(leaving.isCompleted)
        assertTrue(leaving.await().accepted)
        assertTrue(client.item(JOINED).isMember, "the reload is still on its way")
        // The relay took the user out of the room; the reload's answer shows it.
        members[JOINED] = listOf(ALICE to "owner")
        revision++
        answerRelay()
        assertFalse(client.item(JOINED).isMember)

        // A refused leave reloads nothing.
        val requests = factory.last.frames("REQ").size
        val refused = async { client.leaveRoom(OWNED) }
        runCurrent()
        val second = signer.signed.last { it.kind == CommunityKinds.GROUP_LEAVE_REQUEST }
        factory.last.listener.onMessage("""["OK","${second.id}",false,"invalid: cannot remove the last owner"]""")
        runCurrent()
        assertFalse(refused.await().accepted)
        assertEquals(requests, factory.last.frames("REQ").size)
        client.stop()
        scope.cancel()
    }

    /** The phone's clock runs ahead of the messages: the mark is the newest message's time, not the clock. */
    @Test
    fun markAllRead_marksAtTheNewestMessage_whenTheClockIsAhead() = runTest {
        http.messages = listOf(message(1, JOINED, now - 600), message(2, JOINED, now - 240))
        val (client, scope) = startedClient()
        assertEquals(RoomUnread(2, mentioned = false, oldestAt = now - 600), client.unreadRooms.value[JOINED])
        assertEquals(listOf(JOINED), client.markAllRead())
        runCurrent()
        assertEquals(now - 240, client.readState.readAt.value[JOINED])
        assertEquals(0L, client.unreadRooms.value[JOINED]?.count ?: 0L)
        client.stop()
        scope.cancel()
    }

    /** A message dated after now stays unread until the clock passed it; the rest is read. */
    @Test
    fun markAllRead_leavesAMessageDatedAfterNowUnread() = runTest {
        http.messages = listOf(message(1, JOINED, now - 30), message(2, JOINED, now + 120))
        val (client, scope) = startedClient()
        assertEquals(listOf(JOINED), client.markAllRead())
        runCurrent()
        assertEquals(now - 30, client.readState.readAt.value[JOINED])
        assertEquals(RoomUnread(1, mentioned = false, oldestAt = now + 120), client.unreadRooms.value[JOINED])
        // Nothing it may read yet: no mark moves.
        assertEquals(emptyList(), client.markAllRead())
        runCurrent()
        assertEquals(now - 30, client.readState.readAt.value[JOINED])
        now += 120
        assertEquals(listOf(JOINED), client.markAllRead())
        runCurrent()
        assertEquals(now, client.readState.readAt.value[JOINED])
        assertEquals(0L, client.unreadRooms.value[JOINED]?.count ?: 0L)
        client.stop()
        scope.cancel()
    }

    /**
     * The room screen marks a room only as far as the user read. A recount meanwhile (a reconnect
     * while the room is on screen) keeps the messages above that mark.
     */
    @Test
    fun recount_afterAPartialRead_keepsWhatTheUserDidNotReach() = runTest {
        http.messages = listOf(message(1, JOINED, now - 600), message(2, JOINED, now - 300), message(3, JOINED, now - 60))
        val (client, scope) = startedClient()
        assertEquals(3L, client.unreadRooms.value[JOINED]?.count)
        client.markRead(JOINED, now - 600)
        runCurrent()
        assertEquals(2L, client.unreadRooms.value[JOINED]?.count)
        client.refreshUnread()
        runCurrent()
        assertEquals(RoomUnread(2, mentioned = false, oldestAt = now - 300), client.unreadRooms.value[JOINED])
        client.stop()
        scope.cancel()
    }

    /** A message dated a little ahead of this phone's clock is read once the clock got there, also with no screen left. */
    @Test
    fun markRead_aheadOfTheClock_marksNow_andTheRestOnceTheClockGotThere() = runTest {
        http.messages = listOf(message(1, JOINED, now - 60), message(2, JOINED, now + 2))
        val (client, scope) = startedClient()
        client.markRead(JOINED, now + 2)
        runCurrent()
        assertEquals(now, client.readState.readAt.value[JOINED], "never past now")
        assertEquals(RoomUnread(1, mentioned = false, oldestAt = now + 2), client.unreadRooms.value[JOINED])
        now += 3
        testScheduler.advanceTimeBy(3_000)
        runCurrent()
        assertEquals(now - 1, client.readState.readAt.value[JOINED])
        assertEquals(0L, client.unreadRooms.value[JOINED]?.count ?: 0L)
        client.stop()
        scope.cancel()
    }

    /** Hiding a person on this device takes their messages out of the counts at once; showing them brings them back. */
    @Test
    fun hiddenAuthors_leaveTheUnreadCount_untilShownAgain() = runTest {
        val carol = "c3".repeat(32)
        http.messages = listOf(
            message(1, JOINED, now - 600),
            CommunityTestEvents.event(CommunityKinds.STREAM_MESSAGE, listOf(listOf("h", JOINED), listOf("p", me)), "hi", pubkey = carol, createdAt = now - 300, id = CommunityTestEvents.id(2)),
        )
        val (client, scope) = startedClient()
        assertEquals(RoomUnread(2, mentioned = true, oldestAt = now - 600), client.unreadRooms.value[JOINED])
        client.setHiddenAuthors(setOf(carol))
        runCurrent()
        assertEquals(RoomUnread(1, mentioned = false, oldestAt = now - 600), client.unreadRooms.value[JOINED])
        assertEquals(1L, client.unread.value[JOINED])
        client.setHiddenAuthors(emptySet())
        runCurrent()
        assertEquals(2L, client.unread.value[JOINED])
        client.stop()
        scope.cancel()
    }

    /**
     * A thread of others the user follows counts its replies like one the user wrote in, from the
     * next count on, and takes them along when it is no longer followed. A thread the user wrote in
     * and keeps quiet leaves the counts at once, except for a reply that names the user, and comes
     * back as it was.
     */
    @Test
    fun followedAndQuietThreads_countAsTheUserChose() = runTest {
        val carol = "c3".repeat(32)
        val theirs = message(1, JOINED, now - 900)
        val joinedIn = message(2, JOINED, now - 800)
        fun reply(n: Int, to: CommunityEvent, at: Long, by: String = carol, more: List<List<String>> = emptyList()) = CommunityTestEvents.event(
            CommunityKinds.STREAM_MESSAGE, listOf(listOf("h", JOINED), listOf("e", to.id, "", "reply")) + more, "r$n",
            pubkey = by, createdAt = at, id = CommunityTestEvents.id(n),
        )
        val namesMe = listOf(listOf("p", me))
        http.messages = listOf(
            theirs, reply(3, theirs, now - 300), reply(4, theirs, now - 200, more = namesMe),
            joinedIn, reply(5, joinedIn, now - 700, by = me), reply(6, joinedIn, now - 100), reply(7, joinedIn, now - 50, more = namesMe),
        )
        val (client, scope) = startedClient()
        // Both heads, the two replies in the thread the user wrote in, and the mention in the thread of others.
        assertEquals(RoomUnread(5, mentioned = true, oldestAt = now - 900), client.unreadRooms.value[JOINED])
        assertTrue(joinedIn.id in client.ownThreads.value && theirs.id !in client.ownThreads.value)

        client.setThreadChoices(followed = setOf(theirs.id), quiet = emptySet())
        client.refreshUnread()
        runCurrent()
        assertEquals(6L, client.unread.value[JOINED], "followed: its plain reply counts too")

        client.setThreadChoices(followed = setOf(theirs.id), quiet = setOf(joinedIn.id))
        runCurrent()
        assertEquals(5L, client.unread.value[JOINED], "quiet: the plain reply goes, the one that names the user stays")
        assertEquals(true, client.unreadRooms.value[JOINED]?.mentioned)
        client.setThreadChoices(followed = setOf(theirs.id), quiet = emptySet())
        runCurrent()
        assertEquals(6L, client.unread.value[JOINED], "no longer quiet: its unread reply is back")

        // No longer followed, as the app keeps it for a thread of others: no quiet mark.
        client.setThreadChoices(followed = emptySet(), quiet = emptySet())
        runCurrent()
        assertEquals(RoomUnread(5, mentioned = true, oldestAt = now - 900), client.unreadRooms.value[JOINED], "the reply counted for the follow goes with it")
        client.setThreadChoices(followed = setOf(theirs.id), quiet = emptySet())
        client.refreshUnread()
        runCurrent()
        assertEquals(6L, client.unread.value[JOINED], "followed again: the next count brings it back")
        client.stop()
        scope.cancel()
    }

    /** What the live subscription brings goes to the notifications as it comes (3.1b), also what does not count. */
    @Test
    fun liveMessages_carryWhatTheLiveSubscriptionBrings() = runTest {
        val (client, scope) = startedClient()
        val got = mutableListOf<CommunityEvent>()
        val collecting = scope.launch { client.liveMessages.collect { got += it } }
        runCurrent()
        val liveReq = factory.last.frames("REQ").map { CommunityJson.parseToJsonElement(it).jsonArray }
            .last { frame -> frame.drop(2).any { "\"limit\":0" in it.toString() } }
        val sub = liveReq[1].jsonPrimitive.content
        val message = message(7, JOINED, now)
        val inOthersThread = CommunityTestEvents.event(
            CommunityKinds.STREAM_MESSAGE, listOf(listOf("h", JOINED), listOf("e", message.id, "", "reply")), "r8",
            pubkey = "c3".repeat(32), createdAt = now, id = CommunityTestEvents.id(8),
        )
        factory.last.listener.onMessage("""["EVENT","$sub",${message.toJson()}]""")
        factory.last.listener.onMessage("""["EVENT","$sub",${inOthersThread.toJson()}]""")
        runCurrent()
        assertEquals(listOf(message.id, inOthersThread.id), got.map { it.id })
        collecting.cancel()
        client.stop()
        scope.cancel()
    }

    private companion object {
        const val OWNED = "11111111-0000-4000-8000-000000000001"
        const val SHARED = "11111111-0000-4000-8000-000000000002"
        const val JOINED = "11111111-0000-4000-8000-000000000003"
        const val OPEN = "11111111-0000-4000-8000-000000000004"
        val ROOMS = listOf(OWNED, SHARED, JOINED, OPEN)
    }
}
