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
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Answers the relay info with the relay's key, and every unread query with [messages] (the user's own query with none). */
private class DmHttp(var messages: List<CommunityEvent> = emptyList()) : CommunityHttp {
    override suspend fun get(url: String, headers: Map<String, String>) = HttpResult(200, """{"self":"$RELAY"}""")

    override suspend fun post(url: String, body: String, headers: Map<String, String>): HttpResult {
        val answer = if ("\"authors\"" in body) emptyList() else messages
        return HttpResult(200, "[" + answer.joinToString(",") { it.toJson() } + "]")
    }
}

/**
 * DMs in the client over a fake socket: they come into the list from the relay's member lists and
 * metadata, count unread and take read marks like rooms, open with kind:41010, hide with 41012
 * (and the relay's snapshot), come back when someone writes, and know a stranger's DM.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CommunityDmClientTest {
    private val me = BOB
    private val carol = "c3".repeat(32)
    private var now = 1_800_000_000L
    private val factory = FakeSocketFactory()
    private val signer = FakeSigner(me)
    private val http = DmHttp()
    private val answered = HashSet<String>()

    /** DM → its people (the user among them) and who opened it. */
    private val dms = mutableMapOf(PAIR to (listOf(ALICE, me) to ALICE), GROUP to (listOf(me, ALICE, carol) to me))
    private var hidden = emptySet<String>()
    private var snapshotAt = now - 3_600
    /** DMs the user wrote in, for the lookup of own messages. */
    private val wrote = mutableSetOf(GROUP)

    private fun dmMeta(id: String, people: List<String>, opener: String) = CommunityTestEvents.event(
        CommunityKinds.GROUP_METADATA,
        listOf(listOf("d", id), listOf("name", if (people.size == 2) "DM" else "Group DM (${people.size})"), listOf("private"), listOf("hidden")) +
            people.map { listOf("p", it) } + listOf(listOf("t", "dm"), listOf("P", opener)),
        pubkey = RELAY, id = CommunityTestEvents.id(500 + dms.keys.indexOf(id)),
    )

    private fun stored(filter: JsonObject): List<CommunityEvent> {
        val kinds = filter["kinds"]?.jsonArray?.map { it.jsonPrimitive.int }.orEmpty()
        return when {
            CommunityKinds.GROUP_MEMBERS in kinds -> dms.entries.mapIndexed { n, (id, value) ->
                CommunityTestEvents.event(
                    CommunityKinds.GROUP_MEMBERS, listOf(listOf("d", id)) + value.first.map { listOf("p", it, "", "member") },
                    pubkey = RELAY, id = CommunityTestEvents.id(700 + n),
                )
            }
            CommunityKinds.GROUP_METADATA in kinds -> dms.map { (id, value) -> dmMeta(id, value.first, value.second) }
            // The live filter asks from now on: an older snapshot is not sent again.
            CommunityKinds.DM_VISIBILITY in kinds -> if ((filter["since"]?.jsonPrimitive?.long ?: 0L) > snapshotAt) emptyList() else listOf(
                CommunityTestEvents.event(
                    CommunityKinds.DM_VISIBILITY, listOf(listOf("d", me), listOf("p", me)) + hidden.map { listOf("h", it) },
                    pubkey = RELAY, createdAt = snapshotAt, id = CommunityTestEvents.id((snapshotAt % 10_000).toInt() + 20_000),
                ),
            )
            // The lookup of the user's own message in a DM (limit 1, by the user): not the live filter.
            filter["authors"] != null && filter["limit"]?.jsonPrimitive?.int == 1 -> {
                val room = filter["#h"]!!.jsonArray.single().jsonPrimitive.content
                if (room in wrote) listOf(CommunityTestEvents.event(CommunityKinds.STREAM_MESSAGE, listOf(listOf("h", room)), "hi", pubkey = me, id = CommunityTestEvents.id(room.last().code + 900))) else emptyList()
            }
            else -> emptyList()
        }
    }

    /**
     * Answers every REQ not answered yet, filter by filter, a few rounds deep. One with more filters
     * than the relay takes gets what the Buzz relay sends: a NOTICE, no EOSE.
     */
    private fun TestScope.answerRelay() {
        repeat(4) {
            for (frame in factory.last.frames("REQ")) {
                val parts = CommunityJson.parseToJsonElement(frame).jsonArray
                val id = parts[1].jsonPrimitive.content
                if (!answered.add(id)) continue
                if (parts.size - 2 > MAX_FILTERS_PER_REQ) {
                    factory.last.listener.onMessage("""["NOTICE","invalid message: REQ contains ${parts.size - 2} filters, maximum is 10"]""")
                    continue
                }
                parts.drop(2).flatMap { stored(it.jsonObject) }.distinctBy { it.id }
                    .forEach { factory.last.listener.onMessage("""["EVENT","$id",${it.toJson()}]""") }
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

    private fun CommunityClient.dm(id: String) = rooms.value.rooms.single { it.channel.id == id }

    private fun message(n: Int, room: String, at: Long, by: String = ALICE) = CommunityTestEvents.event(
        CommunityKinds.STREAM_MESSAGE, listOf(listOf("h", room)), "m$n", pubkey = by, createdAt = at, id = CommunityTestEvents.id(n),
    )

    /** The live subscription of the unread counts (it asks for deletions too). */
    private fun liveSubscription(): String = factory.last.frames("REQ").last { "\"kinds\":[9,40002,45001,45003,5,9005]" in it }
        .let { CommunityJson.parseToJsonElement(it).jsonArray[1].jsonPrimitive.content }

    @Test
    fun dms_comeIntoTheList_withTheirPeople_andAStrangersIsMarked() = runTest {
        val (client, scope) = startedClient()
        val pair = client.dm(PAIR)
        assertEquals(ChannelType.DM, pair.channel.type)
        assertTrue(pair.isMember)
        assertEquals(listOf(ALICE, me), pair.channel.participants)
        assertTrue(pair.dmStranger, "Alice opened it and the user never wrote there")
        assertFalse(client.dm(GROUP).dmStranger, "the user opened the group")
        assertEquals(setOf(ALICE, carol), client.rooms.value.people, "whom a DM can go to: never the user")
        // The user answers: no stranger any more.
        val live = liveSubscription()
        factory.last.listener.onMessage("""["EVENT","$live",${message(1, PAIR, now, by = me).toJson()}]""")
        runCurrent()
        assertFalse(client.dm(PAIR).dmStranger)
        client.stop()
        scope.cancel()
    }

    @Test
    fun elevenDmsOthersOpened_areAllLookedUp_inRequestsTheRelayTakes() = runTest {
        (1..11).forEach { n ->
            val opener = "%02x".format(0x40 + n).repeat(32)
            dms["33333333-0000-4000-8000-0000000000%02d".format(n)] = listOf(me, opener) to opener
        }
        val (client, scope) = startedClient()
        answerRelay()
        val sizes = factory.last.frames("REQ").map { CommunityJson.parseToJsonElement(it).jsonArray.size - 2 }
        assertTrue(sizes.all { it <= MAX_FILTERS_PER_REQ }, "no REQ the relay refuses: $sizes")
        val strangers = client.rooms.value.rooms.filter { it.dmStranger }.map { it.channel.id }.toSet()
        assertEquals(dms.filterValues { it.second != me }.keys, strangers, "all twelve someone else opened, the user never wrote in")
        client.stop()
        scope.cancel()
    }

    @Test
    fun aDm_countsUnread_andTakesReadMarks_likeARoom() = runTest {
        http.messages = listOf(message(1, PAIR, now - 600), message(2, PAIR, now - 60))
        val (client, scope) = startedClient()
        assertEquals(RoomUnread(2, mentioned = false, oldestAt = now - 600), client.unreadRooms.value[PAIR])
        client.markRead(PAIR, now - 60)
        runCurrent()
        assertEquals(now - 60, client.readState.readAt.value[PAIR])
        assertEquals(0L, client.unreadRooms.value[PAIR]?.count ?: 0L)
        // A new message counts live.
        factory.last.listener.onMessage("""["EVENT","${liveSubscription()}",${message(3, PAIR, now - 10).toJson()}]""")
        runCurrent()
        assertEquals(1L, client.unreadRooms.value[PAIR]?.count)
        client.stop()
        scope.cancel()
    }

    @Test
    fun openDm_sends41010_andTakesTheIdFromTheAnswer() = runTest {
        val (client, scope) = startedClient()
        val opening = async { client.openDm(listOf(ALICE, carol, me)) }
        runCurrent()
        val open = signer.signed.last { it.kind == CommunityKinds.DM_OPEN }
        assertEquals(listOf(listOf("p", ALICE), listOf("p", carol)), open.tags, "never the user's own key")
        factory.last.listener.onMessage("""["OK","${open.id}",true,"response:{\"channel_id\":\"$NEW\",\"created\":true}"]""")
        runCurrent()
        val opened = opening.await()
        assertEquals(NEW, opened.channelId)
        assertEquals(true, opened.created)

        // Refused: no id.
        val refused = async { client.openDm(listOf(carol)) }
        runCurrent()
        val second = signer.signed.last { it.kind == CommunityKinds.DM_OPEN }
        factory.last.listener.onMessage("""["OK","${second.id}",false,"restricted: not allowed"]""")
        runCurrent()
        assertEquals(null, refused.await().channelId)
        client.stop()
        scope.cancel()
    }

    @Test
    fun anOldDmTheUserIsNoLongerIn_isNotOpened() = runTest {
        val (client, scope) = startedClient()
        val opening = async { client.openDm(listOf(carol)) }
        runCurrent()
        val open = signer.signed.last { it.kind == CommunityKinds.DM_OPEN }
        // The relay found an old DM of these people that the user left; it does not add them back.
        factory.last.listener.onMessage("""["OK","${open.id}",true,"response:{\"channel_id\":\"$NEW\",\"created\":false}"]""")
        runCurrent()
        answerRelay()
        assertEquals(null, opening.await().channelId, "not one of the user's DMs, even after the list came again")
        client.stop()
        scope.cancel()
    }

    @Test
    fun hideDm_hidesAtOnce_andTheSnapshotKeepsItHidden() = runTest {
        http.messages = listOf(message(1, PAIR, now - 600))
        val (client, scope) = startedClient()
        assertFalse(client.dm(PAIR).dmHidden)
        val hiding = async { client.hideDm(PAIR) }
        runCurrent()
        val hide = signer.signed.last { it.kind == CommunityKinds.DM_HIDE }
        assertEquals(listOf(listOf("h", PAIR)), hide.tags)
        factory.last.listener.onMessage("""["OK","${hide.id}",true,"{}"]""")
        runCurrent()
        assertTrue(hiding.await().accepted)
        assertTrue(client.dm(PAIR).dmHidden, "out of the list at once; the unread message from before does not bring it back")
        // The relay's new snapshot comes with the reload.
        hidden = setOf(PAIR)
        snapshotAt = now
        answerRelay()
        assertTrue(client.dm(PAIR).dmHidden)
        assertEquals(1L, client.unreadRooms.value[PAIR]?.count, "still counted, for when it comes back")
        client.stop()
        scope.cancel()
    }

    @Test
    fun aHiddenDm_comesBack_whenSomeoneWrites_andIsOpenedAgainEverywhere() = runTest {
        hidden = setOf(PAIR)
        http.messages = listOf(message(1, PAIR, snapshotAt - 60))
        val (client, scope) = startedClient()
        assertTrue(client.dm(PAIR).dmHidden, "hidden by the relay's snapshot; the older message does not bring it back")
        assertTrue(signer.signed.none { it.kind == CommunityKinds.DM_OPEN })
        factory.last.listener.onMessage("""["EVENT","${liveSubscription()}",${message(2, PAIR, now).toJson()}]""")
        runCurrent()
        assertFalse(client.dm(PAIR).dmHidden)
        val reopen = signer.signed.single { it.kind == CommunityKinds.DM_OPEN }
        assertEquals(listOf(listOf("p", ALICE)), reopen.tags, "the same people, so the relay finds the same DM")
        client.stop()
        scope.cancel()
    }

    @Test
    fun aDmThatCameBack_staysBack_whenAnotherIsHidden_andAFailedOpenIsTriedAgain() = runTest {
        hidden = setOf(PAIR)
        val (client, scope) = startedClient()
        factory.last.listener.onMessage("""["EVENT","${liveSubscription()}",${message(2, PAIR, now).toJson()}]""")
        runCurrent()
        assertFalse(client.dm(PAIR).dmHidden)
        val first = signer.signed.single { it.kind == CommunityKinds.DM_OPEN }
        factory.last.listener.onMessage("""["OK","${first.id}",false,"error: try again"]""")
        runCurrent()
        // The user hides the group meanwhile: the relay signs its list anew, naming both, a second on.
        val hiding = async { client.hideDm(GROUP) }
        runCurrent()
        factory.last.listener.onMessage("""["OK","${signer.signed.last { it.kind == CommunityKinds.DM_HIDE }.id}",true,"{}"]""")
        runCurrent()
        assertTrue(hiding.await().accepted)
        hidden = setOf(PAIR, GROUP)
        snapshotAt = now + 1
        answerRelay()
        assertFalse(client.dm(PAIR).dmHidden, "listed before and written in since: it stays back")
        assertTrue(client.dm(GROUP).dmHidden)
        // The relay still lists it hidden: the open goes again a little later.
        advanceTimeBy(5_001)
        runCurrent()
        val opens = signer.signed.filter { it.kind == CommunityKinds.DM_OPEN }
        assertEquals(2, opens.size, "tried again")
        assertEquals(listOf(listOf("p", ALICE)), opens.last().tags)
        client.stop()
        scope.cancel()
    }

    @Test
    fun aFailedOpen_isNotTriedAgain_onceTheUserHidesTheDmAgain() = runTest {
        hidden = setOf(PAIR)
        val (client, scope) = startedClient()
        factory.last.listener.onMessage("""["EVENT","${liveSubscription()}",${message(2, PAIR, now).toJson()}]""")
        runCurrent()
        val first = signer.signed.single { it.kind == CommunityKinds.DM_OPEN }
        factory.last.listener.onMessage("""["OK","${first.id}",false,"error: try again"]""")
        runCurrent()
        assertFalse(client.dm(PAIR).dmHidden)
        // The user hides it again: the relay still lists it, a second on.
        now += 1
        val hiding = async { client.hideDm(PAIR) }
        runCurrent()
        factory.last.listener.onMessage("""["OK","${signer.signed.last { it.kind == CommunityKinds.DM_HIDE }.id}",true,"{}"]""")
        runCurrent()
        assertTrue(hiding.await().accepted)
        snapshotAt = now
        answerRelay()
        advanceTimeBy(35_001)
        runCurrent()
        assertEquals(1, signer.signed.count { it.kind == CommunityKinds.DM_OPEN }, "a try again would undo the hide everywhere")
        assertTrue(client.dm(PAIR).dmHidden)
        client.stop()
        scope.cancel()
    }

    @Test
    fun aDmHiddenAgainElsewhere_whileThisDeviceWasAway_staysHidden_forAMessageFromBefore() = runTest {
        hidden = setOf(PAIR)
        val (client, scope) = startedClient()
        assertTrue(client.dm(PAIR).dmHidden)
        val away = now
        client.session.stop()
        runCurrent()
        // Meanwhile: someone writes, another device shows the DM again, and the user hides it there.
        now += 60
        http.messages = listOf(message(1, PAIR, away + 10))
        snapshotAt = away + 20
        client.session.start()
        runCurrent()
        factory.last.listener.onOpen()
        factory.last.listener.onMessage("""["AUTH","c2"]""")
        runCurrent()
        factory.last.listener.onMessage("""["OK","${signer.signed.last { it.kind == 22242 }.id}",true,""]""")
        runCurrent()
        answerRelay()
        assertTrue(client.dm(PAIR).dmHidden, "the message is older than the hide")
        assertTrue(signer.signed.none { it.kind == CommunityKinds.DM_OPEN })
        client.stop()
        scope.cancel()
    }

    private companion object {
        const val PAIR = "22222222-0000-4000-8000-00000000000a"
        const val GROUP = "22222222-0000-4000-8000-00000000000b"
        const val NEW = "22222222-0000-4000-8000-00000000000c"
    }
}
