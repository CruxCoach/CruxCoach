package com.cruxcoach.communityclient

import com.cruxcoach.communityclient.CommunityTestEvents.ALICE
import com.cruxcoach.communityclient.CommunityTestEvents.BOB
import com.cruxcoach.communityclient.CommunityTestEvents.SIG
import com.cruxcoach.communityclient.CommunityTestEvents.id
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Messages the open app's session got as they came (3.1b): they notify exactly when the background
 * check would, and a message notifies once, whichever of the two sees it first. Made-up keys,
 * rooms and words.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CommunityNotifyLiveTest {
    private val endpoint = CommunityEndpoint("community.example")
    private val t0 = 1_800_000_000L
    private val room = "room-stream"
    private val loud = "room-loud"
    private val quiet = "room-muted"
    private val dm = "room-dm"
    private val carol = "c3".repeat(32)
    private val dora = "d4".repeat(32)
    private val rooms = listOf(NotifyRoom(room, "allgemein"), NotifyRoom(loud, "training"), NotifyRoom(quiet, "laut"), NotifyRoom(dm, "", "dm"))
    private var now = t0 + 100
    private val clock = UnixClock { now }

    private fun ev(n: Int, at: Long, channel: String = room, by: String = ALICE, tags: List<List<String>> = emptyList()) =
        CommunityEvent(id(n), by, at, 9, listOf(listOf("h", channel)) + tags, "text $n", SIG)

    private fun replyTo(root: CommunityEvent) = listOf("e", root.id, "", "reply")
    private val namesMe = listOf("p", BOB)

    /** As after earlier checks: from [cursor] on, the user's threads learned. */
    private fun store(cursor: Long? = t0, threads: Map<String, Long> = emptyMap()) =
        MemoryNotifyStateStore(NotifyState(cursor = cursor, seeded = true, rooms = rooms, threads = threads))

    private fun check(relay: FakeNotifyRelay) = CommunityNotifyCheck(endpoint, relay, FakeSigner(), EventVerifier { true }, clock)

    /** What the session shows for [events]: picked, then shown, as the app does. */
    private fun CommunityNotifyPoller.session(events: List<CommunityEvent>, own: Set<String> = emptySet(), names: Map<String, String> = emptyMap()) =
        live(pickLive(events, BOB, own, rooms, emptyMap(), emptySet(), emptySet()), rooms, emptyMap(), names)

    @Test
    fun aLiveMessage_notifiesExactlyWhenTheCheckWould() = runTest {
        val mine = ev(1, t0 - 5_000, by = BOB)
        val theirs = ev(2, t0 - 4_000, by = carol)
        val mention = ev(10, t0 + 10, tags = listOf(namesMe))
        val plain = ev(11, t0 + 11)
        val own = ev(12, t0 + 12, by = BOB, tags = listOf(namesMe))
        val replyInMine = ev(13, t0 + 13, by = carol, tags = listOf(replyTo(mine)))
        val replyInTheirs = ev(14, t0 + 14, tags = listOf(replyTo(theirs)))
        val inAll = ev(15, t0 + 15, channel = loud)
        val mutedPlain = ev(16, t0 + 16, channel = quiet)
        val mutedMention = ev(17, t0 + 17, channel = quiet, tags = listOf(namesMe))
        val direct = ev(18, t0 + 18, channel = dm)
        val hiddenMention = ev(19, t0 + 19, by = dora, tags = listOf(namesMe))
        val mentionInTheirs = ev(20, t0 + 20, by = carol, tags = listOf(replyTo(theirs), namesMe))
        val elsewhere = ev(21, t0 + 21, channel = "room-not-mine", tags = listOf(namesMe))
        val live = listOf(mention, plain, own, replyInMine, replyInTheirs, inAll, mutedPlain, mutedMention, direct, hiddenMention, mentionInTheirs, elsewhere)
        val muted = setOf(quiet)
        val hidden = setOf(dora)
        val threads = mapOf(mine.id to mine.createdAt)

        // Followed and quiet never name the same thread: one case each, as the user sets them.
        val cases = mapOf(
            NotifyChoices(allRooms = setOf(loud, quiet), followed = setOf(theirs.id)) to
                setOf(mention, replyInMine, replyInTheirs, inAll, mutedMention, direct, mentionInTheirs),
            NotifyChoices(quietThreads = setOf(theirs.id)) to setOf(mention, replyInMine, mutedMention, direct),
        )
        for ((choices, expected) in cases) {
            val checked = store(threads = threads)
            CommunityNotifyPoller(checked, clock).poll(check(FakeNotifyRelay(live)), muted, hidden, emptyMap(), choices)
            val picked = CommunityNotifyPoller(store(threads = threads), clock)
                .pickLive(live, BOB, ownThreads = emptySet(), rooms, emptyMap(), muted, hidden, choices)
            assertEquals(checked.load().notified.keys, picked.map { it.id }.toSet(), "$choices: the same as the check")
            assertEquals(expected.map { it.id }.toSet(), picked.map { it.id }.toSet(), "$choices")
        }
    }

    @Test
    fun whatTheSessionNotified_noCheckNotifiesAgain_andTheOtherWayRound() = runTest {
        val mention = ev(10, t0 + 10, tags = listOf(namesMe))
        val second = ev(11, t0 + 20, tags = listOf(namesMe))

        // The session first: the check after it finds the message and stays quiet.
        val poller = CommunityNotifyPoller(store(), clock)
        val shown = poller.session(listOf(mention), names = mapOf(ALICE to "Mira"))
        assertEquals(listOf(mention.id), shown.map { it.latest.id })
        assertEquals("Mira", shown.single().senderName)
        assertEquals("allgemein", shown.single().room.name)
        now += 900
        assertTrue(poller.poll(check(FakeNotifyRelay(listOf(mention))), emptySet(), emptySet(), emptyMap()).post.isEmpty(), "not twice")

        // A newer one counts with the one still unread, as after a check.
        assertEquals(2, poller.session(listOf(second)).single().count)

        // The check first: the session stays quiet, also with a message it picked before the check.
        val recent = ev(12, now - 1, tags = listOf(namesMe))
        val other = CommunityNotifyPoller(store(), clock)
        val pickedBefore = other.pickLive(listOf(recent), BOB, emptySet(), rooms, emptyMap(), emptySet(), emptySet())
        assertEquals(1, other.poll(check(FakeNotifyRelay(listOf(recent))), emptySet(), emptySet(), emptyMap()).post.size)
        assertTrue(other.pickLive(listOf(recent), BOB, emptySet(), rooms, emptyMap(), emptySet(), emptySet()).isEmpty())
        assertTrue(other.live(pickedBefore, rooms, emptyMap(), emptyMap()).isEmpty())
    }

    @Test
    fun aCheckRunningWhileTheSessionNotifies_doesNotNotifyTwice() = runTest {
        val mention = ev(10, t0 + 10, tags = listOf(namesMe))
        val state = store()
        val poller = CommunityNotifyPoller(state, clock)
        val relay = FakeNotifyRelay(listOf(mention))
        var during = emptyList<RoomNotice>()
        // The check asked with what was notified before; the session notifies while it waits for the answer.
        relay.closing = {
            if (during.isEmpty()) during = poller.session(listOf(mention))
            null
        }
        val plan = poller.poll(check(relay), emptySet(), emptySet(), emptyMap())
        assertEquals(1, during.size, "the session notified")
        assertTrue(plan.post.isEmpty(), "the check did not again")
        assertTrue(mention.id in state.load().notified)
    }

    @Test
    fun theSessionLeavesTheCursor_soTheNextCheckStillAsksFromThere() = runTest {
        val state = store()
        val poller = CommunityNotifyPoller(state, clock)
        now = t0 + 3_600
        assertEquals(1, poller.session(listOf(ev(10, now - 1, tags = listOf(namesMe)))).size)
        assertEquals(t0, state.load().cursor)

        val relay = FakeNotifyRelay()
        now += 120
        poller.poll(check(relay), emptySet(), emptySet(), emptyMap())
        val since = relay.requests.flatten().mapNotNull { it["since"]?.jsonPrimitive?.long }.min()
        assertEquals(t0 - CommunityNotifyPoller.OVERLAP_SECONDS, since, "what the session may have missed is asked for")
    }

    @Test
    fun beforeAnyCheck_theMessageThatStartsNotifications_notifiesToo() = runTest {
        val state = MemoryNotifyStateStore(NotifyState(rooms = rooms))
        val poller = CommunityNotifyPoller(state, clock)
        // Heard at once, shown a second later (the wait for the sender's name), as after joining.
        val welcome = ev(10, now - 1, tags = listOf(namesMe))
        assertEquals(listOf(welcome.id), poller.session(listOf(welcome)).map { it.latest.id })
        assertEquals(now, state.load().cursor)
        assertEquals(welcome.createdAt, state.load().startedAt, "no check asks from before it")
        assertFalse(state.load().seeded, "the next check still learns the user's threads")

        now += 30
        assertEquals(1, poller.session(listOf(ev(11, now, tags = listOf(namesMe)))).size)
        now += 900
        assertTrue(poller.poll(check(FakeNotifyRelay(listOf(welcome))), emptySet(), emptySet(), emptyMap()).post.isEmpty(), "not twice")
    }

    @Test
    fun beforeAnyCheck_notificationsStartAtMostAMinuteBack() {
        val state = MemoryNotifyStateStore(NotifyState(rooms = rooms))
        val poller = CommunityNotifyPoller(state, clock)
        // A sender's clock far behind: no backlog from before then.
        assertTrue(poller.session(listOf(ev(10, now - 600, tags = listOf(namesMe)))).isEmpty())
        assertEquals(now - CommunityNotifyPoller.LIVE_START_SLACK_SECONDS, state.load().startedAt)
    }

    @Test
    fun aThreadTheSessionKnowsAsTheUsers_notifiesItsReplies() {
        val mine = ev(1, t0 - 5_000, by = BOB)
        val reply = ev(2, t0 + 10, by = carol, tags = listOf(replyTo(mine)))
        val poller = CommunityNotifyPoller(store(), clock)
        assertTrue(poller.pickLive(listOf(reply), BOB, emptySet(), rooms, emptyMap(), emptySet(), emptySet()).isEmpty(), "unknown to both")
        assertEquals(NotifyReason.THREAD_REPLY, poller.pickLive(listOf(reply), BOB, setOf(mine.id), rooms, emptyMap(), emptySet(), emptySet()).single().reason)
    }

    @Test
    fun aMessageAlreadyRead_doesNotNotify() {
        val mention = ev(10, t0 + 10, tags = listOf(namesMe))
        val poller = CommunityNotifyPoller(store(), clock)
        assertTrue(poller.pickLive(listOf(mention), BOB, emptySet(), rooms, mapOf(room to t0 + 10), emptySet(), emptySet()).isEmpty())
    }
}
