package com.cruxcoach.communityclient

import com.cruxcoach.communityclient.CommunityTestEvents.ALICE
import com.cruxcoach.communityclient.CommunityTestEvents.BOB
import com.cruxcoach.communityclient.CommunityTestEvents.SIG
import com.cruxcoach.communityclient.CommunityTestEvents.id
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * What the user chose for notifications on this device: a room set to "all", a thread followed
 * without having written there, a thread kept quiet. Made-up keys, rooms and words.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CommunityNotifyChoicesTest {
    private val endpoint = CommunityEndpoint("community.example")
    private val t0 = 1_800_000_000L
    private val room = "room-stream"
    private val loud = "room-loud"
    private val forum = "room-forum"
    private val carol = "c3".repeat(32)
    private val rooms = listOf(NotifyRoom(room, "allgemein"), NotifyRoom(loud, "training"), NotifyRoom(forum, "ideen", "forum"))
    private val clock = UnixClock { t0 + 100 }

    private fun ev(n: Int, at: Long, kind: Int = 9, channel: String = room, by: String = ALICE, tags: List<List<String>> = emptyList()) =
        CommunityEvent(id(n), by, at, kind, listOf(listOf("h", channel)) + tags, "text $n", SIG)

    private fun replyTo(root: CommunityEvent) = listOf("e", root.id, "", "reply")
    private val namesMe = listOf("p", BOB)

    private fun check(relay: FakeNotifyRelay) = CommunityNotifyCheck(endpoint, relay, FakeSigner(), EventVerifier { true }, clock)
    private fun poller() = CommunityNotifyPoller(MemoryNotifyStateStore(NotifyState(cursor = t0, rooms = rooms)), clock)

    private suspend fun notified(events: List<CommunityEvent>, muted: Set<String> = emptySet(), choices: NotifyChoices): NotifyPlan =
        poller().poll(check(FakeNotifyRelay(events)), muted, emptySet(), emptyMap(), choices)

    @Test
    fun aRoomSetToAll_notifiesForWhatShowsInItsTimeline_andOtherRoomsStayAsTheyAre() = runTest {
        val plain = ev(1, t0 + 10, channel = loud)
        val inOthersThread = ev(2, t0 + 20, channel = loud, by = carol, tags = listOf(replyTo(plain)))
        val elsewhere = ev(3, t0 + 30)
        val topic = ev(4, t0 + 40, kind = CommunityKinds.FORUM_POST, channel = forum)
        val comment = ev(5, t0 + 50, kind = CommunityKinds.FORUM_COMMENT, channel = forum, by = carol, tags = listOf(replyTo(topic)))
        val own = ev(6, t0 + 60, channel = loud, by = BOB)
        val mention = ev(7, t0 + 70, channel = loud, tags = listOf(namesMe))

        val plan = notified(listOf(plain, inOthersThread, elsewhere, topic, comment, own, mention), choices = NotifyChoices(allRooms = setOf(loud, forum)))

        assertEquals(setOf(loud, forum), plan.post.map { it.room.id }.toSet(), "the room on the default level stays quiet")
        val training = plan.post.single { it.room.id == loud }
        assertEquals(2, training.count, "the plain message and the mention; not the reply in someone's thread, not the user's own")
        assertEquals(NotifyReason.MENTION, training.latest.reason, "a mention keeps its reason in a room set to all")
        val ideas = plan.post.single { it.room.id == forum }
        assertEquals(1, ideas.count, "the topic; not the comment on it")
        assertEquals(NotifyReason.ROOM, ideas.latest.reason)
    }

    @Test
    fun withoutAChoice_nothingOfThatNotifies() = runTest {
        val plain = ev(1, t0 + 10, channel = loud)
        val topic = ev(4, t0 + 40, kind = CommunityKinds.FORUM_POST, channel = forum)
        assertTrue(notified(listOf(plain, topic), choices = NotifyChoices()).post.isEmpty())
    }

    @Test
    fun muteWins_overAll() = runTest {
        val plain = ev(1, t0 + 10, channel = loud)
        val mention = ev(2, t0 + 20, channel = loud, tags = listOf(namesMe))

        val plan = notified(listOf(plain, mention), muted = setOf(loud), choices = NotifyChoices(allRooms = setOf(loud)))

        assertEquals(listOf(mention.id), plan.post.map { it.latest.id })
        assertEquals(1, plan.post.single().count, "only the mention gets past mute")
    }

    @Test
    fun aFollowedThread_notifiesForItsReplies_likeOneOfTheUsers() = runTest {
        val head = ev(1, t0 - 5_000)
        val reply = ev(2, t0 + 10, by = carol, tags = listOf(replyTo(head)))
        val topic = ev(3, t0 - 6_000, kind = CommunityKinds.FORUM_POST, channel = forum)
        val comment = ev(4, t0 + 20, kind = CommunityKinds.FORUM_COMMENT, channel = forum, by = carol, tags = listOf(replyTo(topic)))
        val events = listOf(head, reply, topic, comment)

        assertTrue(notified(events, choices = NotifyChoices()).post.isEmpty(), "threads of others say nothing by themselves")

        val plan = notified(events, choices = NotifyChoices(followed = setOf(head.id, topic.id)))
        assertEquals(NotifyReason.THREAD_REPLY, plan.post.single { it.room.id == room }.latest.reason)
        assertEquals(head.id, plan.post.single { it.room.id == room }.threadRoot, "a tap opens the thread")
        assertEquals(NotifyReason.TOPIC_COMMENT, plan.post.single { it.room.id == forum }.latest.reason)
    }

    @Test
    fun aQuietThread_notifiesForNothing_alsoNotForAMention() = runTest {
        val mine = ev(1, t0 - 5_000, by = BOB)
        val reply = ev(2, t0 + 10, tags = listOf(replyTo(mine)))
        val mentionInThread = ev(3, t0 + 20, tags = listOf(replyTo(mine), namesMe))
        val mentionElsewhere = ev(4, t0 + 30, tags = listOf(namesMe))
        val events = listOf(mine, reply, mentionInThread, mentionElsewhere)

        assertEquals(3, notified(events, choices = NotifyChoices()).post.single().count, "without the choice all three notify")

        val plan = notified(events, choices = NotifyChoices(quietThreads = setOf(mine.id)))
        assertEquals(1, plan.post.single().count)
        assertEquals(mentionElsewhere.id, plan.post.single().latest.id, "only the thread is quiet, not its room")
    }

    @Test
    fun quietWins_overFollowed_andOverARoomSetToAll() = runTest {
        val head = ev(1, t0 - 5_000, channel = loud)
        val reply = ev(2, t0 + 10, channel = loud, by = carol, tags = listOf(replyTo(head)))
        val shownInRoom = ev(3, t0 + 20, channel = loud, by = carol, tags = listOf(replyTo(head), listOf("broadcast", "1")))

        val plan = notified(listOf(head, reply, shownInRoom), choices = NotifyChoices(allRooms = setOf(loud), followed = setOf(head.id), quietThreads = setOf(head.id)))

        assertTrue(plan.post.isEmpty(), "neither the reply nor the one that also shows in the room")
    }

    @Test
    fun reasons_inARoomSetToAll() {
        val all = setOf(loud)
        val plain = ev(1, t0, channel = loud)
        assertEquals(NotifyReason.ROOM, NotifyRules.reasonOf(plain, BOB, emptySet(), all = all))
        assertNull(NotifyRules.reasonOf(plain, BOB, emptySet()), "not without the choice")
        assertNull(NotifyRules.reasonOf(ev(2, t0, channel = loud, by = BOB), BOB, emptySet(), all = all), "never the user's own")
        val reply = ev(3, t0, channel = loud, tags = listOf(replyTo(plain)))
        assertNull(NotifyRules.reasonOf(reply, BOB, emptySet(), all = all), "a reply that shows only in a thread of others")
        assertEquals(NotifyReason.THREAD_REPLY, NotifyRules.reasonOf(reply, BOB, setOf(plain.id), all = all), "in the user's thread it keeps its reason")
        val shownInRoom = ev(4, t0, channel = loud, tags = listOf(replyTo(plain), listOf("broadcast", "1")))
        assertEquals(NotifyReason.ROOM, NotifyRules.reasonOf(shownInRoom, BOB, emptySet(), all = all), "a reply that also shows in the room")
        // Buzz never pushes a mass mention as a mention; in a room set to all it is still a message of that room.
        val mass = ev(5, t0, channel = loud, tags = (0..NotifyRules.MAX_P_TAGS).map { listOf("p", (it + 1).toString().padStart(64, '0')) } + listOf(namesMe))
        assertEquals(NotifyReason.ROOM, NotifyRules.reasonOf(mass, BOB, emptySet(), all = all))
        assertNull(NotifyRules.reasonOf(mass, BOB, emptySet()))
    }

    @Test
    fun quietThreads_leaveTheUnreadCount_exceptWhereTheyNameTheUser() {
        val reply = UnreadRules.Item("a", t0, rootId = "root-1", channelCatchUp = false, inThread = true)
        val mention = UnreadRules.Item("b", t0, rootId = "root-1", channelCatchUp = false, inThread = true, mentionsMe = true)
        val other = UnreadRules.Item("c", t0, rootId = "root-2", channelCatchUp = false, inThread = true)
        val top = UnreadRules.Item("d", t0, rootId = null, channelCatchUp = true, inThread = false)
        val items = listOf(reply, mention, other, top)
        assertEquals(listOf(mention, other, top), UnreadRules.withoutQuiet(items, setOf("root-1")).toList())
        assertEquals(items, UnreadRules.withoutQuiet(items, emptySet()).toList())
    }
}
