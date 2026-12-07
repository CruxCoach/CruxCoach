package com.cruxcoach.communityclient

import com.cruxcoach.communityclient.CommunityTestEvents.ALICE
import com.cruxcoach.communityclient.CommunityTestEvents.BOB
import com.cruxcoach.communityclient.CommunityTestEvents.RELAY
import com.cruxcoach.communityclient.CommunityTestEvents.SIG
import com.cruxcoach.communityclient.CommunityTestEvents.id
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The background check for DMs: every message in a DM is for the user, so it notifies whether or
 * not it names them, also a reply in someone else's thread; never the user's own, never a hidden
 * person's, never a read one, never in a muted DM (not even when it names the user), never twice.
 * Made-up keys and words.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CommunityDmNotifyTest {
    private val endpoint = CommunityEndpoint("community.example")
    private val t0 = 1_800_000_000L
    private val room = "room-stream"
    private val dm = "room-dm"
    private val quiet = "room-dm-muted"
    private val carol = "c3".repeat(32)
    private val rooms = listOf(NotifyRoom(room, "allgemein"), NotifyRoom(dm, "", "dm"), NotifyRoom(quiet, "", "dm"))
    private var now = t0 + 100
    private val clock = UnixClock { now }

    private fun ev(n: Int, at: Long, channel: String = dm, by: String = ALICE, tags: List<List<String>> = emptyList()) =
        CommunityEvent(id(n), by, at, CommunityKinds.STREAM_MESSAGE, listOf(listOf("h", channel)) + tags, "text $n", SIG)

    private fun check(relay: FakeNotifyRelay) = CommunityNotifyCheck(endpoint, relay, FakeSigner(), EventVerifier { true }, clock)

    @Test
    fun everyDmMessage_notifies_onceAndOnlyWhenUnread() = runTest {
        val plain = ev(1, t0 + 10)
        val othersThread = ev(2, t0 + 20, tags = listOf(listOf("e", id(99), "", "reply")))
        val own = ev(3, t0 + 30, by = BOB)
        val hidden = ev(4, t0 + 40, by = carol)
        val read = ev(5, t0 + 5)
        val muted = ev(6, t0 + 50, channel = quiet)
        val roomPlain = ev(7, t0 + 60, channel = room)
        val relay = FakeNotifyRelay(listOf(plain, othersThread, own, hidden, read, muted, roomPlain))
        val store = MemoryNotifyStateStore(NotifyState(cursor = t0, rooms = rooms))
        val poller = CommunityNotifyPoller(store, clock)

        val plan = poller.poll(check(relay), muted = setOf(quiet), hidden = setOf(carol), localMarks = mapOf(dm to t0 + 5))

        assertEquals(NotifyOutcome.CHECKED, plan.outcome)
        val notice = plan.post.single()
        assertEquals(dm, notice.room.id)
        assertEquals("dm", notice.room.type)
        assertEquals(2, notice.count, "the plain message and the reply in someone else's thread")
        assertEquals(othersThread.id, notice.latest.id)
        assertEquals(NotifyReason.DIRECT, notice.latest.reason)
        assertEquals(setOf(plain.id, othersThread.id), store.load().notified.keys)
        // DMs are asked on their own, so a busy room cannot push them out; a muted DM only for mentions.
        val direct = relay.requests.first().filter { f -> f["#p"] == null && f["authors"] == null && f["#h"] != null }
            .map { f -> f.getValue("#h").let { it as kotlinx.serialization.json.JsonArray }.map { it.jsonPrimitive.content } }
        assertTrue(listOf(dm) in direct, "a filter for the loud DMs: $direct")

        // Not twice; read in the app, it goes.
        now += 900
        val again = poller.poll(check(relay), setOf(quiet), setOf(carol), mapOf(dm to t0 + 5))
        assertTrue(again.post.isEmpty())
        assertEquals(setOf(dm), poller.reconcile(mapOf(dm to t0 + 20)))
    }

    @Test
    fun aMutedDm_staysQuiet_evenWhenEveryMessageNamesTheUser() = runTest {
        // The Buzz apps tag every person of a DM in each of its messages.
        val tagged = ev(1, t0 + 10, channel = quiet, tags = listOf(listOf("p", BOB), listOf("p", ALICE)))
        val loud = ev(2, t0 + 20, tags = listOf(listOf("p", BOB)))
        val relay = FakeNotifyRelay(listOf(tagged, loud))
        val poller = CommunityNotifyPoller(MemoryNotifyStateStore(NotifyState(cursor = t0, rooms = rooms)), clock)
        val plan = poller.poll(check(relay), muted = setOf(quiet), hidden = emptySet(), localMarks = emptyMap())
        val notice = plan.post.single()
        assertEquals(dm, notice.room.id)
        assertEquals(NotifyReason.DIRECT, notice.latest.reason, "in a DM a p tag is no mention")
        val mentionRooms = relay.requests.first().single { f -> f["#p"] != null && f["#h"] != null }
            .getValue("#h").let { it as kotlinx.serialization.json.JsonArray }.map { it.jsonPrimitive.content }
        assertTrue(quiet !in mentionRooms, "a muted DM is not asked for mentions: $mentionRooms")
    }

    @Test
    fun aDmSomeoneOpened_whileTheAppWasClosed_notifiesOnce_andIsAskedAboutFromThenOn() = runTest {
        val fresh = "room-dm-new"
        // The relay's notice to each person of a DM someone opened (kind:44100, t = dm), one for a room, one not the relay's.
        fun added(n: Int, room: String, type: String, by: String = RELAY) = CommunityEvent(
            id(n), by, t0 + 5, CommunityKinds.MEMBER_ADDED, listOf(listOf("p", BOB), listOf("h", room), listOf("t", type)), "{}", SIG,
        )
        val hello = ev(52, t0 + 10, channel = fresh, by = carol)
        val forged = "room-dm-forged"
        val relay = FakeNotifyRelay(listOf(added(50, fresh, "dm"), added(51, "room-private", "stream"), added(53, forged, "dm", by = carol), hello, ev(54, t0 + 12, channel = forged, by = carol)))
        val store = MemoryNotifyStateStore(NotifyState(cursor = t0, rooms = rooms, relayKey = RELAY))
        val poller = CommunityNotifyPoller(store, clock)

        val plan = poller.poll(check(relay), emptySet(), emptySet(), emptyMap())

        val notice = plan.post.single()
        assertEquals(NotifyRoom(fresh, "", "dm"), notice.room)
        assertEquals(NotifyReason.DIRECT, notice.latest.reason)
        assertEquals(hello.id, notice.latest.id)
        val asked = store.load().rooms.orEmpty().map { it.id }
        assertTrue(fresh in asked, "asked about from now on: $asked")
        assertFalse("room-private" in asked, "only DMs")
        assertFalse(forged in asked, "only notices the relay signed")
        assertTrue(relay.requests.all { it.size <= MAX_FILTERS_PER_REQ })

        // Once.
        now += 900
        assertTrue(poller.poll(check(relay), emptySet(), emptySet(), emptyMap()).post.isEmpty())
    }

    @Test
    fun theRule_outsideADm_isTheRoomsRule() {
        val plain = ev(1, t0, channel = room)
        assertEquals(null, NotifyRules.reasonOf(plain, BOB, emptySet(), direct = setOf(dm)))
        assertEquals(NotifyReason.DIRECT, NotifyRules.reasonOf(ev(2, t0), BOB, emptySet(), direct = setOf(dm)))
        assertEquals(NotifyReason.DIRECT, NotifyRules.reasonOf(ev(4, t0, tags = listOf(listOf("p", BOB))), BOB, emptySet(), direct = setOf(dm)))
        assertEquals(NotifyReason.MENTION, NotifyRules.reasonOf(ev(5, t0, channel = room, tags = listOf(listOf("p", BOB))), BOB, emptySet(), direct = setOf(dm)))
        assertEquals(null, NotifyRules.reasonOf(ev(3, t0, by = BOB), BOB, emptySet(), direct = setOf(dm)), "never the user's own")
    }
}
