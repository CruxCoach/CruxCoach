package com.cruxcoach.communityclient

import com.cruxcoach.communityclient.CommunityTestEvents.ALICE
import com.cruxcoach.communityclient.CommunityTestEvents.BOB
import com.cruxcoach.communityclient.CommunityTestEvents.RELAY
import com.cruxcoach.communityclient.CommunityTestEvents.SIG
import com.cruxcoach.communityclient.CommunityTestEvents.id
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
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

    /** The relay's notice to the user of a DM someone opened (kind:44100, t = dm). */
    private fun opened(n: Int, room: String, at: Long) = CommunityEvent(
        id(n), RELAY, at, CommunityKinds.MEMBER_ADDED, listOf(listOf("p", BOB), listOf("h", room), listOf("t", "dm")), "{}", SIG,
    )

    /** The request that asks only for the messages of [room]: the follow-up for a new or not yet read DM. */
    private fun followUpFor(room: String): (List<JsonObject>) -> Boolean = { filters ->
        filters.singleOrNull()?.let { f -> f["#p"] == null && f["authors"] == null && (f["#h"] as? JsonArray)?.map { it.jsonPrimitive.content } == listOf(room) } == true
    }

    @Test
    fun aNewDm_whoseFirstMessagesCouldNotBeRead_isAskedAgain_andNotifiesOnce() = runTest {
        val fresh = "room-dm-new"
        // Opened and written in long before the next check: the next one asks only from its own time on.
        val hello = ev(61, t0 + 10, channel = fresh, by = carol)
        val relay = FakeNotifyRelay(listOf(opened(60, fresh, t0 + 5), hello))
        val store = MemoryNotifyStateStore(NotifyState(cursor = t0, rooms = rooms, relayKey = RELAY))
        val poller = CommunityNotifyPoller(store, clock)
        val isFollowUp = followUpFor(fresh)
        relay.closing = { if (isFollowUp(it)) "error: query timed out" else null }
        now = t0 + 7_200

        val failed = poller.poll(check(relay), emptySet(), emptySet(), emptyMap())

        assertEquals(NotifyOutcome.CHECKED, failed.outcome)
        assertTrue(failed.post.isEmpty())
        assertTrue(fresh in store.load().rooms.orEmpty().map { it.id }, "asked about from now on")
        assertEquals(1, store.load().catchUp.getValue(fresh).tries)

        relay.closing = { null }
        now += 900
        val caught = poller.poll(check(relay), emptySet(), emptySet(), emptyMap())

        assertEquals(hello.id, caught.post.single().latest.id)
        assertEquals(NotifyReason.DIRECT, caught.post.single().latest.reason)
        assertTrue(store.load().catchUp.isEmpty(), "read: not asked again")
        assertTrue(relay.requests.all { it.size <= MAX_FILTERS_PER_REQ })

        // Once.
        val asked = relay.requests.size
        now += 900
        assertTrue(poller.poll(check(relay), emptySet(), emptySet(), emptyMap()).post.isEmpty())
        assertTrue(relay.requests.drop(asked).none(isFollowUp), "no follow-up any more")
    }

    @Test
    fun aFollowUpThatKeepsFailing_blocksNothing_andIsGivenUpAfterAFewTries() = runTest {
        val fresh = "room-dm-new"
        val relay = FakeNotifyRelay(listOf(opened(60, fresh, t0 + 5), ev(61, t0 + 10, channel = fresh, by = carol)))
        val store = MemoryNotifyStateStore(NotifyState(cursor = t0, rooms = rooms, relayKey = RELAY))
        val poller = CommunityNotifyPoller(store, clock)
        val isFollowUp = followUpFor(fresh)
        relay.closing = { if (isFollowUp(it)) "error: database error" else null }
        now = t0 + 7_200

        var followUps = 0
        for (n in 0 until CommunityNotifyPoller.MAX_CATCH_UP_TRIES + 3) {
            // Someone writes in the DM the user knows before each check: that notifies every time.
            val word = ev(70 + n, now - 60)
            relay.events += word
            val asked = relay.requests.size
            val plan = poller.poll(check(relay), emptySet(), emptySet(), emptyMap())
            assertEquals(NotifyOutcome.CHECKED, plan.outcome)
            assertEquals(word.id, plan.post.single { it.room.id == dm }.latest.id, "check $n")
            followUps += relay.requests.drop(asked).count(isFollowUp)
            now += 900
        }

        assertEquals(1 + CommunityNotifyPoller.MAX_CATCH_UP_TRIES, followUps, "the first try and the ones after it, then no more")
        assertTrue(store.load().catchUp.isEmpty())
    }

    @Test
    fun aDmNotReadYet_isNotAskedAgain_afterNotificationsWereTurnedOffAndOn() = runTest {
        val fresh = "room-dm-new"
        val hello = ev(61, t0 + 10, channel = fresh, by = carol)
        val relay = FakeNotifyRelay(listOf(opened(60, fresh, t0 + 5), hello))
        val store = MemoryNotifyStateStore(NotifyState(cursor = t0, rooms = rooms, relayKey = RELAY))
        val poller = CommunityNotifyPoller(store, clock)
        val isFollowUp = followUpFor(fresh)
        relay.closing = { if (isFollowUp(it)) "error: query timed out" else null }
        now = t0 + 7_200
        poller.poll(check(relay), emptySet(), emptySet(), emptyMap())
        assertTrue(fresh in store.load().catchUp)
        relay.closing = { null }

        // Off, and on again days later: from then on, without what came before.
        poller.skip(onScreen = false)
        now += 9 * 86_400
        poller.skip(onScreen = true)
        now += 900
        val asked = relay.requests.size
        assertTrue(poller.poll(check(relay), emptySet(), emptySet(), emptyMap()).post.isEmpty())
        assertTrue(relay.requests.drop(asked).none(isFollowUp))

        // One kept from before the start (a check that ended after the switch went off) is not asked either.
        store.update { it.copy(catchUp = mapOf(fresh to NotifyCatchUp(t0 - 900))) }
        now += 900
        val later = relay.requests.size
        assertTrue(poller.poll(check(relay), emptySet(), emptySet(), emptyMap()).post.isEmpty())
        assertTrue(relay.requests.drop(later).none(isFollowUp))
    }

    @Test
    fun aDmReadOnlyOnALaterTry_notifiesEachMessageOnce() = runTest {
        val fresh = "room-dm-new"
        // Opened and written in just before the first check, so the next one's own request reads it.
        val hello = ev(61, t0 + 50, channel = fresh, by = carol)
        val relay = FakeNotifyRelay(listOf(opened(60, fresh, t0 + 5), hello))
        val store = MemoryNotifyStateStore(NotifyState(cursor = t0, rooms = rooms, relayKey = RELAY))
        val poller = CommunityNotifyPoller(store, clock)
        val isFollowUp = followUpFor(fresh)
        relay.closing = { if (isFollowUp(it)) "error: query timed out" else null }

        val posts = buildList {
            addAll(poller.poll(check(relay), emptySet(), emptySet(), emptyMap()).post)
            now += 900
            addAll(poller.poll(check(relay), emptySet(), emptySet(), emptyMap()).post)
            assertEquals(2, store.load().catchUp.getValue(fresh).tries, "failed twice")
            relay.closing = { null }
            now += 900
            val asked = relay.requests.size
            addAll(poller.poll(check(relay), emptySet(), emptySet(), emptyMap()).post)
            assertTrue(relay.requests.drop(asked).any(isFollowUp), "read on the third try")
        }

        assertEquals(listOf(hello.id), posts.map { it.latest.id }, "once")
        assertTrue(store.load().catchUp.isEmpty())
    }

    @Test
    fun aNewDm_theUserCannotRead_isNotAskedAbout_andBlocksNothing() = runTest {
        // Opened with the user, who has left it again since (kind:9001 from another app): the relay refuses its messages.
        val left = "room-dm-left"
        val word = ev(81, t0 + 20)
        val relay = FakeNotifyRelay(listOf(opened(80, left, t0 + 5), ev(82, t0 + 10, channel = left, by = carol), word))
        val isFollowUp = followUpFor(left)
        relay.closing = { if (isFollowUp(it)) "restricted: not a channel member" else null }
        val store = MemoryNotifyStateStore(NotifyState(cursor = t0, rooms = rooms, relayKey = RELAY))
        val poller = CommunityNotifyPoller(store, clock)

        val plan = poller.poll(check(relay), emptySet(), emptySet(), emptyMap())

        assertEquals(word.id, plan.post.single().latest.id)
        assertFalse(left in store.load().rooms.orEmpty().map { it.id })
        assertTrue(store.load().catchUp.isEmpty())
        assertEquals(t0 + 100, store.load().cursor, "the check moved on")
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
