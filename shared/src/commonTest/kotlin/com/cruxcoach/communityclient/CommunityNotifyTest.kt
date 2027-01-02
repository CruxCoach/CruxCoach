package com.cruxcoach.communityclient

import com.cruxcoach.communityclient.CommunityTestEvents.ALICE
import com.cruxcoach.communityclient.CommunityTestEvents.BOB
import com.cruxcoach.communityclient.CommunityTestEvents.SIG
import com.cruxcoach.communityclient.CommunityTestEvents.id
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A relay that signs the key in and answers every REQ from [events] by the filters' kinds, authors,
 * ids, tags, since and limit, then EOSE; a REQ with more filters than the relay takes only with a
 * NOTICE, as the Buzz relay does. [silent]: the connection never opens. [refuse]: the key is no member.
 */
internal class FakeNotifyRelay(
    var events: List<CommunityEvent> = emptyList(),
    private val silent: Boolean = false,
    private val refuse: Boolean = false,
) : CommunitySocketFactory {
    var opened = 0
    val requests = mutableListOf<List<JsonObject>>()
    val sockets = mutableListOf<Socket>()

    /** The reason the relay closes a request with instead of answering it; null answers it. */
    var closing: (List<JsonObject>) -> String? = { null }

    override fun open(url: String, listener: CommunitySocketListener): CommunitySocket {
        opened++
        return Socket(listener).also { socket ->
            sockets += socket
            if (!silent) {
                listener.onOpen()
                listener.onMessage("""["AUTH","challenge-1"]""")
            }
        }
    }

    inner class Socket(private val listener: CommunitySocketListener) : CommunitySocket {
        var closed = false

        override fun send(text: String): Boolean {
            if (closed) return false
            val frame = CommunityJson.parseToJsonElement(text).jsonArray
            when (frame[0].jsonPrimitive.content) {
                "AUTH" -> {
                    val eventId = frame[1].jsonObject.getValue("id").jsonPrimitive.content
                    listener.onMessage(if (refuse) """["OK","$eventId",false,"restricted: not a relay member"]""" else """["OK","$eventId",true,""]""")
                }
                "REQ" -> {
                    val sub = frame[1].jsonPrimitive.content
                    val filters = frame.drop(2).map { it.jsonObject }
                    requests += filters
                    if (filters.size > MAX_FILTERS_PER_REQ) {
                        listener.onMessage("""["NOTICE","invalid message: REQ contains ${filters.size} filters, maximum is 10"]""")
                        return true
                    }
                    closing(filters)?.let { reason ->
                        listener.onMessage("""["CLOSED","$sub","$reason"]""")
                        return true
                    }
                    filters.flatMap(::matching).distinctBy { it.id }.forEach { listener.onMessage("""["EVENT","$sub",${it.toJson()}]""") }
                    listener.onMessage("""["EOSE","$sub"]""")
                }
            }
            return true
        }

        override fun close() {
            closed = true
        }
    }

    private fun matching(filter: JsonObject): List<CommunityEvent> {
        fun values(key: String) = (filter[key] as? JsonArray)?.map { it.jsonPrimitive.content }
        val kinds = (filter["kinds"] as? JsonArray)?.map { it.jsonPrimitive.int }
        val since = filter["since"]?.jsonPrimitive?.long
        val limit = filter["limit"]?.jsonPrimitive?.int
        val tags = filter.keys.filter { it.startsWith("#") }.associate { it.drop(1) to values(it).orEmpty() }
        return events.filter { e ->
            (kinds == null || e.kind in kinds) && (values("authors")?.contains(e.pubkey) ?: true) &&
                (values("ids")?.contains(e.id) ?: true) && (since == null || e.createdAt >= since) &&
                tags.all { (name, wanted) -> e.tags.any { it.size >= 2 && it[0] == name && it[1] in wanted } }
        }.sortedByDescending { it.createdAt }.let { if (limit != null) it.take(limit) else it }
    }
}

/** Decrypts by handing the text back: the read-state blobs in these tests are plain JSON. */
private object PlainCipher : SelfCipher {
    override suspend fun encryptToSelf(plaintext: String): String = plaintext
    override suspend fun decryptFromSelf(ciphertext: String): String = ciphertext
}

/**
 * The background check for notifications (slice 11): what notifies (mentions, replies in the user's
 * threads, comments on the user's topics), what never does, from where each run asks, and that it
 * ends in time. Made-up keys, rooms and words.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CommunityNotifyTest {
    private val endpoint = CommunityEndpoint("community.example")
    private val t0 = 1_800_000_000L
    private val room = "room-stream"
    private val forum = "room-forum"
    private val muted = "room-muted"
    private val carol = "c3".repeat(32)
    private val rooms = listOf(NotifyRoom(room, "allgemein"), NotifyRoom(forum, "ideen", "forum"), NotifyRoom(muted, "laut"))
    private var now = t0 + 100
    private val clock = UnixClock { now }

    private fun ev(n: Int, at: Long, kind: Int = 9, channel: String = room, by: String = ALICE, tags: List<List<String>> = emptyList(), content: String = "text $n") =
        CommunityEvent(id(n), by, at, kind, listOf(listOf("h", channel)) + tags, content, SIG)

    private fun replyTo(root: CommunityEvent) = listOf("e", root.id, "", "reply")
    private val namesMe = listOf("p", BOB)

    private fun profile(pubkey: String, name: String) = CommunityEvent(id(900), pubkey, t0, 0, emptyList(), """{"display_name":"$name"}""", SIG)

    private fun check(relay: FakeNotifyRelay, signer: FakeSigner = FakeSigner(), cipher: SelfCipher? = null) =
        CommunityNotifyCheck(endpoint, relay, signer, EventVerifier { true }, clock, cipher)

    private fun store(cursor: Long? = t0) = MemoryNotifyStateStore(NotifyState(cursor = cursor, rooms = rooms))

    @Test
    fun aMention_aReplyInMyThread_andACommentOnMyTopic_eachNotifyOnce() = runTest {
        val mine = ev(1, t0 - 5_000, by = BOB)
        val topic = ev(2, t0 - 6_000, kind = CommunityKinds.FORUM_POST, channel = forum, by = BOB)
        val mention = ev(3, t0 + 10, tags = listOf(namesMe))
        val reply = ev(4, t0 + 20, tags = listOf(replyTo(mine)))
        val comment = ev(5, t0 + 30, kind = CommunityKinds.FORUM_COMMENT, channel = forum, tags = listOf(replyTo(topic)))
        val plain = ev(6, t0 + 40)
        val othersThread = ev(7, t0 + 50, tags = listOf(replyTo(plain)))
        val relay = FakeNotifyRelay(listOf(mine, topic, mention, reply, comment, plain, othersThread, profile(ALICE, "Mira Stein")))
        val poller = CommunityNotifyPoller(store(), clock)

        val plan = poller.poll(check(relay), emptySet(), emptySet(), emptyMap())

        assertEquals(NotifyOutcome.CHECKED, plan.outcome)
        val byRoom = plan.post.associateBy { it.room.id }
        assertEquals(setOf(room, forum), byRoom.keys)
        val stream = byRoom.getValue(room)
        assertEquals(2, stream.count, "the mention and the reply in my thread, not the plain message or a reply elsewhere")
        assertEquals(reply.id, stream.latest.id)
        assertEquals(NotifyReason.THREAD_REPLY, stream.latest.reason)
        assertNull(stream.threadRoot, "a top-level mention and a thread reply: the tap opens the room")
        assertEquals("allgemein", stream.room.name)
        assertEquals("Mira Stein", stream.senderName)
        val topicNotice = byRoom.getValue(forum)
        assertEquals(1, topicNotice.count)
        assertEquals(NotifyReason.TOPIC_COMMENT, topicNotice.latest.reason)
        assertEquals(topic.id, topicNotice.threadRoot, "only the comment on my topic: the tap opens the topic")

        // The next run sees the same messages again (the overlap) and notifies nothing twice.
        now += 900
        val again = poller.poll(check(relay), emptySet(), emptySet(), emptyMap())
        assertEquals(NotifyOutcome.CHECKED, again.outcome)
        assertTrue(again.post.isEmpty(), "nothing twice: ${again.post}")
        assertTrue(again.cancel.isEmpty(), "still unread: the notifications stay")
        assertEquals(2, relay.opened, "one connection per run")
    }

    @Test
    fun ownMessages_hiddenPeople_mutedRooms_massMentions_andReadOnes_doNotNotify() = runTest {
        val mine = ev(1, t0 - 5_000, by = BOB)
        val mineMuted = ev(2, t0 - 5_000, channel = muted, by = BOB)
        val own = ev(3, t0 + 10, by = BOB, tags = listOf(replyTo(mine), namesMe))
        val hidden = ev(4, t0 + 20, by = carol, tags = listOf(namesMe))
        val mutedReply = ev(5, t0 + 30, channel = muted, tags = listOf(replyTo(mineMuted)))
        val mutedMention = ev(6, t0 + 40, channel = muted, tags = listOf(namesMe))
        val readMention = ev(7, t0 + 50, tags = listOf(namesMe))
        val readReply = ev(8, t0 + 55, tags = listOf(replyTo(mine)))
        val mass = ev(9, t0 + 70, tags = listOf(namesMe) + (1..20).map { listOf("p", id(1_000 + it)) })
        val readOnAnotherDevice = ev(10, t0 + 85, tags = listOf(replyTo(mine)))
        val fresh = ev(11, t0 + 88, tags = listOf(namesMe))
        // The user's read state from another device, as the relay holds it (plain here: see PlainCipher).
        val blob = CommunityEvent(
            id(800), BOB, t0 + 95, CommunityKinds.APP_DATA,
            listOf(listOf("d", ReadStateBlob.D_PREFIX + "0".repeat(32)), listOf("t", ReadStateBlob.T_TAG)),
            ReadStateBlob("phone-2", mapOf(ReadStateBlob.threadKey(mine.id) to t0 + 86)).toJson(), SIG,
        )
        val relay = FakeNotifyRelay(listOf(mine, mineMuted, own, hidden, mutedReply, mutedMention, readMention, readReply, mass, readOnAnotherDevice, fresh, blob))
        val poller = CommunityNotifyPoller(store(), clock)

        val plan = poller.poll(check(relay, cipher = PlainCipher), muted = setOf(muted), hidden = setOf(carol), localMarks = mapOf(room to t0 + 60))

        val notified = plan.post.flatMap { listOf(it.latest.id) }.toSet()
        assertEquals(setOf(mutedMention.id, fresh.id), notified, "only a mention in the muted room and the fresh mention")
        assertEquals(1, plan.post.single { it.room.id == room }.count, "the reply read on another device does not count")
        assertEquals(2, relay.requests.size, "the check and one request for sender names")
        val asked = relay.requests.first()
        val streamFilter = asked.first { it["#h"] != null && it["#p"] == null && it["authors"] == null }
        assertEquals(listOf(room, forum), streamFilter.getValue("#h").jsonArray.map { it.jsonPrimitive.content }, "a muted room is asked for mentions only")
    }

    @Test
    fun theFirstRun_startsFromNow_withoutAConnection() = runTest {
        val old = ev(1, t0 - 400, tags = listOf(namesMe))
        val relay = FakeNotifyRelay(listOf(old))
        val signer = FakeSigner()
        val state = store(cursor = null)
        val poller = CommunityNotifyPoller(state, clock)

        val first = poller.poll(check(relay, signer), emptySet(), emptySet(), emptyMap())

        assertEquals(NotifyOutcome.FIRST_RUN, first.outcome)
        assertEquals(0, relay.opened)
        assertEquals(0, signer.count)
        assertEquals(t0 + 100, state.load().cursor)

        now = t0 + 1_000
        val later = ev(2, t0 + 500, tags = listOf(namesMe))
        relay.events = listOf(old, later)
        val second = poller.poll(check(relay, signer), emptySet(), emptySet(), emptyMap())
        assertEquals(listOf(later.id), second.post.map { it.latest.id }, "no backlog from before the first run")
        val since = relay.requests.first().first { it["#p"] != null }.getValue("since").jsonPrimitive.long
        assertEquals(t0 + 100, since, "the first check asks from the first run itself, without the overlap")
    }

    @Test
    fun afterAFreshStart_theOverlapNeverReachesBackBeforeIt() = runTest {
        // From before the user turned notifications on: never notified, also not by a later check.
        val before = ev(1, t0 + 50, tags = listOf(namesMe))
        val relay = FakeNotifyRelay(listOf(before))
        val state = store(cursor = null)
        val poller = CommunityNotifyPoller(state, clock)
        assertEquals(NotifyOutcome.FIRST_RUN, poller.poll(check(relay), emptySet(), emptySet(), emptyMap()).outcome)
        assertEquals(t0 + 100, state.load().startedAt)

        now = t0 + 500
        assertTrue(poller.poll(check(relay), emptySet(), emptySet(), emptyMap()).post.isEmpty())
        now = t0 + 1_400
        assertTrue(poller.poll(check(relay), emptySet(), emptySet(), emptyMap()).post.isEmpty())
        val sinces = relay.requests.map { request -> request.first { it["#p"] != null }.getValue("since").jsonPrimitive.long }
        assertEquals(listOf(t0 + 100, t0 + 100), sinces, "cursor - overlap would be ${t0 + 500 - CommunityNotifyPoller.OVERLAP_SECONDS}")

        // Once the window has moved past the start, the overlap counts in full.
        now = t0 + 2_300
        poller.poll(check(relay), emptySet(), emptySet(), emptyMap())
        assertEquals(t0 + 1_400 - CommunityNotifyPoller.OVERLAP_SECONDS, relay.requests.last().first { it["#p"] != null }.getValue("since").jsonPrimitive.long)

        // The switch going on again is a fresh start too.
        poller.skip(onScreen = false)
        now = t0 + 5_000
        poller.skip(onScreen = true)
        assertEquals(t0 + 5_000, state.load().startedAt)
    }

    @Test
    fun aRelayThatNeverAnswers_endsWithinTheTimeout_andClosesTheConnection() = runTest {
        val relay = FakeNotifyRelay(silent = true)
        val signer = FakeSigner()
        val state = store()
        val started = currentTime

        val plan = CommunityNotifyPoller(state, clock).poll(check(relay, signer), emptySet(), emptySet(), emptyMap())

        assertEquals(NotifyOutcome.NO_ANSWER, plan.outcome)
        assertTrue(currentTime - started <= CommunityNotifyCheck.TIMEOUT_MS, "ended after ${currentTime - started} ms")
        assertTrue(relay.sockets.single().closed)
        assertEquals(0, signer.count)
        assertEquals(t0, state.load().cursor, "the next run asks from the same point again")
    }

    @Test
    fun aKeyTheRelayRefuses_isNotAskedForAgain_untilTheAppLoadsTheRoomsAgain() = runTest {
        val relay = FakeNotifyRelay(listOf(ev(1, t0 + 10, tags = listOf(namesMe))), refuse = true)
        val signer = FakeSigner()
        val state = MemoryNotifyStateStore(NotifyState(cursor = t0, rooms = rooms, posted = mapOf(room to listOf(NotifyPosted(id(5), t0 - 10)))))
        val poller = CommunityNotifyPoller(state, clock)

        val plan = poller.poll(check(relay, signer), emptySet(), emptySet(), emptyMap())
        assertEquals(NotifyOutcome.NOT_MEMBER, plan.outcome)
        assertEquals(setOf(room), plan.cancel, "what showed goes")
        assertTrue(relay.sockets.single().closed)
        assertTrue(relay.requests.isEmpty())
        assertEquals(1, signer.count, "one sign-in, refused")
        assertNull(state.load().rooms)

        // The next runs connect to nothing and sign nothing.
        now += 900
        assertEquals(NotifyOutcome.NO_ROOMS, poller.poll(check(relay, signer), emptySet(), emptySet(), emptyMap()).outcome)
        assertEquals(1, relay.opened)
        assertEquals(1, signer.count)

        // A room list from the app (a new membership) starts again from then, without a backlog.
        poller.rememberRooms(rooms)
        assertEquals(NotifyOutcome.FIRST_RUN, poller.poll(check(relay, signer), emptySet(), emptySet(), emptyMap()).outcome)
        assertEquals(1, relay.opened)
    }

    @Test
    fun afterTheSwitchWasOff_aThreadStartedMeanwhile_stillNotifiesItsReplies() = runTest {
        val relay = FakeNotifyRelay()
        val state = store()
        val poller = CommunityNotifyPoller(state, clock)
        poller.poll(check(relay), emptySet(), emptySet(), emptyMap())
        assertTrue(state.load().seeded)

        // Off for the evening; meanwhile the user starts a thread.
        now = t0 + 3_000
        poller.skip(onScreen = false)
        val mine = ev(1, t0 + 4_000, by = BOB)
        // On again the next morning, as the switch does it: the next check starts from then.
        now = t0 + 40_000
        poller.skip(onScreen = false)
        poller.skip(onScreen = true)
        val reply = ev(2, t0 + 40_500, tags = listOf(replyTo(mine)))
        relay.events = listOf(mine, reply)
        now = t0 + 41_000

        val plan = poller.poll(check(relay), emptySet(), emptySet(), emptyMap())

        assertEquals(listOf(reply.id), plan.post.map { it.latest.id })
        assertEquals(NotifyReason.THREAD_REPLY, plan.post.single().latest.reason)
    }

    @Test
    fun withoutTheRoomList_nothingIsAsked() = runTest {
        val relay = FakeNotifyRelay()
        val plan = CommunityNotifyPoller(MemoryNotifyStateStore(NotifyState(cursor = t0)), clock).poll(check(relay), emptySet(), emptySet(), emptyMap())
        assertEquals(NotifyOutcome.NO_ROOMS, plan.outcome)
        assertEquals(0, relay.opened)
    }

    @Test
    fun aNotification_goesWhenTheReadMarkPassesIt_orTheRoomIsOpened() = runTest {
        val mention = ev(1, t0 + 10, tags = listOf(namesMe))
        val comment = ev(2, t0 + 20, kind = CommunityKinds.FORUM_COMMENT, channel = forum, tags = listOf(namesMe))
        val relay = FakeNotifyRelay(listOf(mention, comment))
        val state = store()
        val poller = CommunityNotifyPoller(state, clock)
        assertEquals(setOf(room, forum), poller.poll(check(relay), emptySet(), emptySet(), emptyMap()).post.map { it.room.id }.toSet())

        // Read in the app (or on another device): the room's mark passed the mention.
        assertEquals(setOf(room), poller.reconcile(mapOf(room to t0 + 10)))
        assertEquals(setOf(forum), state.load().posted.keys)
        poller.opened(forum)
        assertTrue(state.load().posted.isEmpty())

        // A run that finds a posted room read cancels it as well.
        now += 900
        val relay2 = FakeNotifyRelay(listOf(ev(3, t0 + 900, tags = listOf(namesMe))))
        poller.poll(check(relay2), emptySet(), emptySet(), emptyMap())
        val read = poller.poll(check(relay2), emptySet(), emptySet(), mapOf(room to t0 + 900))
        assertEquals(setOf(room), read.cancel)
    }

    @Test
    fun skipping_onScreenKeepsWhereItWas_otherwiseTheNextRunStartsFresh() = runTest {
        val state = MemoryNotifyStateStore(NotifyState(cursor = t0, rooms = rooms, seeded = true))
        val poller = CommunityNotifyPoller(state, clock)
        poller.skip(onScreen = true)
        assertEquals(t0, state.load().cursor, "unread from while the app was open still notifies once it is not")
        poller.skip(onScreen = false)
        assertNull(state.load().cursor)
        assertFalse(state.load().seeded)
        poller.skip(onScreen = true)
        assertEquals(t0 + 100, state.load().cursor, "a first run on screen starts from now")

        // A check connects at most once in the gap, answered or not.
        assertTrue(poller.mayAsk(600))
        poller.poll(check(FakeNotifyRelay(silent = true)), emptySet(), emptySet(), emptyMap())
        assertFalse(poller.mayAsk(600))
        now += 600
        assertTrue(poller.mayAsk(600))
    }

    @Test
    fun theStateKeepsNoTextAndNoName() = runTest {
        val mention = ev(1, t0 + 10, tags = listOf(namesMe), content = "Geheimer Treffpunkt am Fels")
        val relay = FakeNotifyRelay(listOf(mention, profile(ALICE, "Mira Stein")))
        val state = store()
        CommunityNotifyPoller(state, clock).poll(check(relay), emptySet(), emptySet(), emptyMap())
        val saved = state.load().encode()
        assertTrue("Geheimer" !in saved && "Mira" !in saved, saved)
        assertEquals(state.load(), NotifyState.decode(saved))
    }

    @Test
    fun theExcerpt_isPlainText_ofAtMost100Characters_withAttachmentsAsAWord() {
        assertEquals(
            NotifyExcerpt("Bold and it link code quote item"),
            NotifyText.excerpt("**Bold** and _it_ [link](https://x.example) `code`\n> quote\n- item", emptyList(), endpoint),
        )
        val long = NotifyText.excerpt("a".repeat(150), emptyList(), endpoint)
        assertEquals(100, long.text.length)
        assertTrue(long.text.endsWith("…"))
        assertEquals("Achtung …", NotifyText.excerpt("Achtung ||das Ende||", emptyList(), endpoint).text, "a spoiler stays hidden")
        val hash = "ab".repeat(32)
        val url = "https://community.example/media/$hash.jpg"
        val picture = NotifyText.excerpt("![image]($url)", listOf(listOf("imeta", "url $url", "m image/jpeg", "x $hash")), endpoint)
        assertEquals(NotifyExcerpt("", MediaKind.IMAGE), picture)
        val file = NotifyText.excerpt("Plan\n[plan.pdf]($url)", listOf(listOf("imeta", "url $url", "m application/pdf")), endpoint)
        assertEquals(NotifyExcerpt("Plan", MediaKind.FILE), file)
    }
}
