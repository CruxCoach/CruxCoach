package com.cruxcoach.communityclient

import com.cruxcoach.communityclient.CommunityTestEvents.BOB
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** "Encrypts" by marking the text, so the tests can read what was published. */
private object MarkingCipher : SelfCipher {
    override suspend fun encryptToSelf(plaintext: String): String = "enc:$plaintext"
    override suspend fun decryptFromSelf(ciphertext: String): String = ciphertext.removePrefix("enc:")
}

@OptIn(ExperimentalCoroutinesApi::class)
class ReadStateTest {

    // Plaintexts of the NIP-RS test vectors (docs/nips/NIP-RS.md at the pinned version).
    private val deviceA = """{"v":1,"client_id":"client-aabbccdd","contexts":{"group:general":1700001000,"group:dev":1700000500}}"""
    private val deviceB = """{"v":1,"client_id":"client-11223344","contexts":{"group:general":1700001200,"group:random":1700000800}}"""

    @Test
    fun parse_andMerge_matchTheNipRsVectors() {
        val a = assertNotNull(ReadStateBlob.parse(deviceA))
        val b = assertNotNull(ReadStateBlob.parse(deviceB))
        assertEquals("client-aabbccdd", a.clientId)
        assertEquals(
            mapOf("group:general" to 1_700_001_200L, "group:dev" to 1_700_000_500L, "group:random" to 1_700_000_800L),
            mergeReadState(a.contexts, b.contexts),
        )
        // Round trip, with the reserved prefixes escaped on the wire and unescaped once on receive.
        val blob = ReadStateBlob("me", mapOf("room" to 5L, "ov_s:x" to 6L, "esc:y" to 7L))
        assertTrue(blob.toJson().contains("\"esc:ov_s:x\":6"))
        assertEquals(blob, ReadStateBlob.parse(blob.toJson()))
    }

    @Test
    fun parse_rejectsWhatNipRsRejects() {
        assertNull(ReadStateBlob.parse("not json"))
        assertNull(ReadStateBlob.parse("""{"v":2,"client_id":"c","contexts":{}}"""))
        assertNull(ReadStateBlob.parse("""{"v":"1","client_id":"c","contexts":{}}"""))
        assertNull(ReadStateBlob.parse("""{"v":1,"contexts":{}}"""))
        assertNull(ReadStateBlob.parse("""{"v":1,"client_id":"","contexts":{}}"""))
        assertNull(ReadStateBlob.parse("""{"v":1,"client_id":"${"x".repeat(65)}","contexts":{}}"""))
        assertNull(ReadStateBlob.parse("""{"v":1,"client_id":"c","contexts":[]}"""))
        val many = (0..10_000).joinToString(",") { "\"c$it\":1" }
        assertNull(ReadStateBlob.parse("""{"v":1,"client_id":"c","contexts":{$many}}"""))
        // Bad entries are dropped one by one; override entries are not this client's business.
        val mixed = assertNotNull(
            ReadStateBlob.parse(
                """{"v":1,"client_id":"c","extra":true,"contexts":{"ok":10,"ctx:AAA":"yesterday","neg":-1,"big":4294967296,""" +
                    """"${"k".repeat(257)}":1,"ov_c:ok":3}}""",
            ),
        )
        assertEquals(mapOf("ok" to 10L), mixed.contexts)
    }

    @Test
    fun slotOf_followsTheDAndTTagRules() {
        fun ev(tags: List<List<String>>) = CommunityTestEvents.event(CommunityKinds.APP_DATA, tags, "x", pubkey = BOB)
        val good = listOf(listOf("d", "read-state:1a2b3c4d5e6f7a8b9c0d1e2f3a4b5c6d"), listOf("t", "read-state"))
        assertEquals("1a2b3c4d5e6f7a8b9c0d1e2f3a4b5c6d", ReadStateBlob.slotOf(ev(good)))
        assertNull(ReadStateBlob.slotOf(ev(listOf(listOf("t", "read-state")))))
        assertNull(ReadStateBlob.slotOf(ev(listOf(listOf("d", "backup:1a2b3c4d5e6f7a8b9c0d1e2f3a4b5c6d"), listOf("t", "read-state")))))
        assertNull(ReadStateBlob.slotOf(ev(listOf(listOf("d", "read-state:ABC"), listOf("t", "read-state")))))
        assertNull(ReadStateBlob.slotOf(ev(good + listOf(listOf("t", "read-state")))))
        assertNull(ReadStateBlob.slotOf(ev(good + listOf(listOf("d", "read-state:1a2b3c4d5e6f7a8b9c0d1e2f3a4b5c6d")))))
        assertTrue(ReadStateBlob.isSlotId(ReadStateBlob.newSlotId()))
    }

    private fun TestScope.readySession(factory: FakeSocketFactory, signer: FakeSigner): Pair<CommunitySession, CoroutineScope> {
        val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        val session = CommunitySession(CommunityEndpoint("community.example"), factory, signer, { true }, { 1_700_001_200 }, scope)
        session.start()
        runCurrent()
        factory.last.listener.onOpen()
        factory.last.listener.onMessage("""["AUTH","c"]""")
        runCurrent()
        factory.last.listener.onMessage("""["OK","${signer.signed.last().id}",true,""]""")
        runCurrent()
        return session to scope
    }

    @Test
    fun publish_readsBeforeWriting_andStaysAheadOfTheNewestOwnBlob() = runTest {
        val factory = FakeSocketFactory()
        val signer = FakeSigner(BOB)
        val (session, scope) = readySession(factory, signer)
        val slot = "aaa111aaa111aaa111aaa111aaa111aa"
        val store = MemoryReadStateStore(StoredReadState("client-A", slot, mapOf("room-1" to 1_700_000_100L)))
        val sync = ReadStateSync(session, BOB, MarkingCipher, store, { 1_700_001_200 }, scope)

        val result = async { sync.publish() }
        runCurrent()
        val subId = factory.last.frames("REQ").last().substringAfter("[\"REQ\",\"").substringBefore('"')
        // Clock skew vector: the newest own blob is ahead of the local clock.
        val own = CommunityTestEvents.event(
            CommunityKinds.APP_DATA,
            listOf(listOf("d", "read-state:$slot"), listOf("t", "read-state")),
            "enc:" + """{"v":1,"client_id":"client-A","contexts":{"room-2":1700000900}}""",
            pubkey = BOB,
            createdAt = 1_700_001_500,
        )
        factory.last.listener.onMessage("""["EVENT","$subId",${own.toJson()}]""")
        factory.last.listener.onMessage("""["EOSE","$subId"]""")
        runCurrent()
        val published = signer.signed.last()
        assertEquals(CommunityKinds.APP_DATA, published.kind)
        assertEquals(1_700_001_501, published.createdAt)
        assertEquals(listOf(listOf("d", "read-state:$slot"), listOf("t", "read-state")), published.tags)
        val blob = assertNotNull(ReadStateBlob.parse(published.content.removePrefix("enc:")))
        assertEquals("client-A", blob.clientId)
        assertEquals(mapOf("room-1" to 1_700_000_100L, "room-2" to 1_700_000_900L), blob.contexts)
        factory.last.listener.onMessage("""["OK","${published.id}",true,""]""")
        runCurrent()
        assertTrue(assertNotNull(result.await()).accepted)
        scope.cancel()
    }

    @Test
    fun publish_movesToANewSlot_whenAnotherInstallationOwnsOurs() = runTest {
        val factory = FakeSocketFactory()
        val signer = FakeSigner(BOB)
        val (session, scope) = readySession(factory, signer)
        val slot = "aaa111aaa111aaa111aaa111aaa111aa"
        // Read times near the clock: anything older than the 30-day floor is dropped as read anyway.
        val store = MemoryReadStateStore(StoredReadState("client-A", slot, mapOf("room-1" to 1_700_000_005L)))
        val sync = ReadStateSync(session, BOB, MarkingCipher, store, { 1_700_001_200 }, scope)

        val result = async { sync.publish() }
        runCurrent()
        val subId = factory.last.frames("REQ").last().substringAfter("[\"REQ\",\"").substringBefore('"')
        val foreign = CommunityTestEvents.event(
            CommunityKinds.APP_DATA,
            listOf(listOf("d", "read-state:$slot"), listOf("t", "read-state")),
            "enc:" + """{"v":1,"client_id":"client-B","contexts":{"room-2":1700000009}}""",
            pubkey = BOB,
            createdAt = 1_700_009_999,
        )
        factory.last.listener.onMessage("""["EVENT","$subId",${foreign.toJson()}]""")
        factory.last.listener.onMessage("""["EOSE","$subId"]""")
        runCurrent()
        val published = signer.signed.last()
        val newSlot = published.tags.first { it[0] == "d" }[1].removePrefix("read-state:")
        assertNotEquals(slot, newSlot, "conflict vector: never publish to a coordinate another client owns")
        assertEquals(newSlot, store.load().slotId)
        assertEquals(1_700_001_200, published.createdAt, "a fresh coordinate has nothing to be newer than")
        // client-B's read times are still merged in.
        assertEquals(mapOf("room-1" to 1_700_000_005L, "room-2" to 1_700_000_009L), sync.readAt.value)
        factory.last.listener.onMessage("""["OK","${published.id}",true,""]""")
        runCurrent()
        result.await()
        scope.cancel()
    }

    /**
     * The relay refused and the connection dropped: the marks go out as soon as the session is
     * ready again, not at the next retry a minute later (and, after the last retry, not only at
     * the next start of the app).
     */
    @Test
    fun ownMarks_areSentAgain_whenTheSessionIsReadyAgain() = runTest {
        val factory = FakeSocketFactory()
        val signer = FakeSigner(BOB)
        val (session, scope) = readySession(factory, signer)
        val t0 = 1_700_001_000L
        val store = MemoryReadStateStore(StoredReadState("client-A", "aaa111aaa111aaa111aaa111aaa111aa", emptyMap()))
        fun answerOwnQuery() {
            val req = factory.last.frames("REQ").last { it.contains("\"#d\"") }
            factory.last.listener.onMessage("""["EOSE","${req.substringAfter("[\"REQ\",\"").substringBefore('"')}"]""")
        }
        val sync = ReadStateSync(session, BOB, MarkingCipher, store, { t0 + 200 }, scope, debounceMs = 1_000)
        scope.launch { sync.follow() }
        runCurrent()
        sync.markRead(listOf("room-1"), t0 + 100)
        advanceTimeBy(1_001)
        runCurrent()
        answerOwnQuery()
        runCurrent()
        factory.last.listener.onMessage("""["OK","${signer.signed.last().id}",false,"error: try again later"]""")
        runCurrent()
        assertTrue(store.load().unpublished)
        val signedBefore = signer.signed.size

        // The connection drops and comes back within seconds; the next retry would only be a minute later.
        factory.last.listener.onClosed(RuntimeException("network down"))
        runCurrent()
        advanceTimeBy(1_001)
        runCurrent()
        factory.last.listener.onOpen()
        factory.last.listener.onMessage("""["AUTH","c2"]""")
        runCurrent()
        factory.last.listener.onMessage("""["OK","${signer.signed.last().id}",true,""]""")
        runCurrent()
        assertEquals(SessionState.Ready, session.state.value)
        advanceTimeBy(1_001)
        runCurrent()
        assertNotNull(factory.last.frames("REQ").lastOrNull { it.contains("\"#d\"") }, "read-before-write after the reconnect")
        answerOwnQuery()
        runCurrent()
        val published = signer.signed.last()
        assertTrue(signer.signed.size > signedBefore + 1, "the sign-in, then the read state")
        assertEquals(CommunityKinds.APP_DATA, published.kind)
        factory.last.listener.onMessage("""["OK","${published.id}",true,""]""")
        runCurrent()
        assertFalse(store.load().unpublished)
        scope.cancel()
    }

    /** A mark the relay did not take stays unpublished, and the next start publishes it. */
    @Test
    fun ownMarks_thatNeverReachedTheRelay_arePublishedAtTheNextStart() = runTest {
        val factory = FakeSocketFactory()
        val signer = FakeSigner(BOB)
        val (session, scope) = readySession(factory, signer)
        val slot = "aaa111aaa111aaa111aaa111aaa111aa"
        val t0 = 1_700_001_000L
        val store = MemoryReadStateStore(StoredReadState("client-A", slot, mapOf("room-1" to t0), own = mapOf("room-1" to t0)))
        fun answerOwnQuery() {
            val req = factory.last.frames("REQ").last { it.contains("\"#d\"") }
            factory.last.listener.onMessage("""["EOSE","${req.substringAfter("[\"REQ\",\"").substringBefore('"')}"]""")
        }

        val firstRun = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        val first = ReadStateSync(session, BOB, MarkingCipher, store, { t0 + 200 }, firstRun, debounceMs = 1_000)
        first.markRead(listOf("room-1"), t0 + 100)
        runCurrent()
        assertTrue(store.load().unpublished)
        advanceTimeBy(1_001)
        runCurrent()
        answerOwnQuery()
        runCurrent()
        factory.last.listener.onMessage("""["OK","${signer.signed.last().id}",false,"error: try again later"]""")
        runCurrent()
        assertTrue(store.load().unpublished, "refused: still to publish")
        firstRun.cancel() // the app ends before its retry

        val secondRun = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        val second = ReadStateSync(session, BOB, MarkingCipher, store, { t0 + 300 }, secondRun, debounceMs = 1_000)
        secondRun.launch { second.follow() }
        runCurrent()
        advanceTimeBy(1_001)
        runCurrent()
        answerOwnQuery()
        runCurrent()
        val published = signer.signed.last()
        assertEquals(CommunityKinds.APP_DATA, published.kind)
        assertEquals(mapOf("room-1" to t0 + 100), assertNotNull(ReadStateBlob.parse(published.content.removePrefix("enc:"))).contexts)
        factory.last.listener.onMessage("""["OK","${published.id}",true,""]""")
        runCurrent()
        assertFalse(store.load().unpublished)
        // The follow request asks for blobs of any age.
        assertFalse(factory.last.frames("REQ").first { it.contains("\"#t\"") }.contains("since"))
        secondRun.cancel()
        scope.cancel()
    }

    @Test
    fun markRead_onlyMovesForward() = runTest {
        val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        val session = CommunitySession(CommunityEndpoint("community.example"), FakeSocketFactory(), FakeSigner(BOB), { true }, { 1 }, scope)
        val store = MemoryReadStateStore()
        val sync = ReadStateSync(session, BOB, cipher = null, store = store, clock = { 1 }, scope = scope)
        sync.markRead(listOf("room"), 100)
        sync.markRead(listOf("room"), 50)
        runCurrent()
        assertEquals(mapOf("room" to 100L), sync.readAt.value)
        assertEquals(mapOf("room" to 100L), store.load().contexts)
        scope.cancel()
    }

    @Test
    fun contexts_areKeptAndPublishedAsTheBuzzFrontierOnlyProfileSays() {
        val root = CommunityTestEvents.id(1)
        val message = CommunityTestEvents.id(2)
        val thread3 = "thread:${CommunityTestEvents.id(3)}"
        assertTrue(ReadStateBlob.isUsedContext("thread:$root") && ReadStateBlob.isUsedContext("msg:$message"))
        // NIP-RS: thread: and msg: without a 64-hex id are opaque, and this client does not read them.
        assertTrue(!ReadStateBlob.isUsedContext("thread:general") && !ReadStateBlob.isUsedContext("group:dev"))

        // Kept: every mark above the 30-day floor (at the floor, the floor itself reads the same); message marks capped.
        val now = 1_700_000_000L
        val floor = ReadStateBlob.floor(now)
        assertEquals(now - 30L * 24 * 60 * 60, floor)
        val marks = mapOf("msg:$message" to now - 5, "activity:old" to floor, "thread:$root" to floor - 1, "room" to now - 10, thread3 to now - 9, "activity:room" to now - 3)
        assertEquals(setOf("msg:$message", "room", thread3, "activity:room"), ReadStateBlob.prune(marks, now).keys)
        assertEquals(setOf("room", thread3, "activity:room"), ReadStateBlob.prune(marks, now, maxMessageMarks = 0).keys)

        // Published: never message marks; room marks first, then the most recent, within the byte budget.
        assertEquals(setOf("room", thread3, "activity:room", "activity:old", "thread:$root"), ReadStateBlob.forPublishing(marks).keys)
        val roomOnly = "\"room\":${now - 10},".length
        assertEquals(setOf("room"), ReadStateBlob.forPublishing(marks, maxEntryBytes = roomOnly).keys)
        assertEquals(emptyMap(), ReadStateBlob.forPublishing(marks, maxEntryBytes = roomOnly - 1))
        // A full blob stays inside the profile's 40 KiB per plaintext.
        val many = (0 until 2_000).associate { "thread:${CommunityTestEvents.id(10_000 + it)}" to now - it }
        val published = ReadStateBlob("c".repeat(64), ReadStateBlob.forPublishing(many))
        assertTrue(published.contexts.size in 1 until many.size)
        assertTrue(published.toJson().encodeToByteArray().size <= 40 * 1024)
    }

    @Test
    fun publish_sendsOwnReadsOnly_notWhatOtherDevicesRead() = runTest {
        // The profile's vector: own 5, a peer 50, a local read to 10 -> the merged view says 50, the blob 10 (offsets to t0).
        val factory = FakeSocketFactory()
        val signer = FakeSigner(BOB)
        val (session, scope) = readySession(factory, signer)
        val slot = "aaa111aaa111aaa111aaa111aaa111aa"
        val t0 = 1_700_000_000L
        val store = MemoryReadStateStore(StoredReadState("client-A", slot, mapOf("room" to t0 + 5), own = mapOf("room" to t0 + 5)))
        val sync = ReadStateSync(session, BOB, MarkingCipher, store, { 1_700_001_200 }, scope, debounceMs = Long.MAX_VALUE)
        val following = scope.async { sync.follow() }
        runCurrent()
        val followId = factory.last.frames("REQ").last().substringAfter("[\"REQ\",\"").substringBefore('"')
        val peer = CommunityTestEvents.event(
            CommunityKinds.APP_DATA,
            listOf(listOf("d", "read-state:bbb222bbb222bbb222bbb222bbb222bb"), listOf("t", "read-state")),
            "enc:" + """{"v":1,"client_id":"client-B","contexts":{"room":${t0 + 50},"other":${t0 + 7}}}""",
            pubkey = BOB,
            createdAt = 1_700_001_100,
        )
        factory.last.listener.onMessage("""["EVENT","$followId",${peer.toJson()}]""")
        factory.last.listener.onMessage("""["EOSE","$followId"]""")
        runCurrent()
        sync.markRead(listOf("room"), t0 + 10)
        runCurrent()
        assertEquals(mapOf("room" to t0 + 50, "other" to t0 + 7), sync.readAt.value)
        assertEquals(mapOf("room" to t0 + 10), store.load().own)

        val result = async { sync.publish() }
        runCurrent()
        val ownId = factory.last.frames("REQ").last().substringAfter("[\"REQ\",\"").substringBefore('"')
        factory.last.listener.onMessage("""["EOSE","$ownId"]""")
        runCurrent()
        val blob = assertNotNull(ReadStateBlob.parse(signer.signed.last().content.removePrefix("enc:")))
        assertEquals(mapOf("room" to t0 + 10), blob.contexts)
        factory.last.listener.onMessage("""["OK","${signer.signed.last().id}",true,""]""")
        runCurrent()
        result.await()
        following.cancel()
        scope.cancel()
    }

    @Test
    fun unread_countsWhatTheBuzzPhoneAppCounts() {
        val room = CommunityTestEvents.CHANNEL
        val me = BOB
        val other = CommunityTestEvents.ALICE
        val myRoot = CommunityTestEvents.id(100)
        val foreignRoot = CommunityTestEvents.id(101)
        fun message(n: Int, vararg tags: List<String>, pubkey: String = other) =
            CommunityTestEvents.event(CommunityKinds.STREAM_MESSAGE, listOf(listOf("h", room)) + tags, "m$n", pubkey = pubkey, createdAt = 1_000L + n, id = CommunityTestEvents.id(n))
        fun reply(root: String) = listOf("e", root, "", "reply")

        val topLevel = message(1)
        val mine = message(2, pubkey = me)
        val inForeignThread = message(3, reply(foreignRoot))
        val inMyThread = message(4, reply(myRoot))
        val namingMe = message(5, reply(foreignRoot), listOf("p", me))
        val broadcast = message(6, reply(foreignRoot), listOf("broadcast", "1"))

        val myThreads = UnreadRules.threadsOf(listOf(message(7, reply(myRoot), pubkey = me), mine), me)
        assertEquals(setOf(myRoot, mine.id), myThreads)
        val items = listOf(topLevel, mine, inForeignThread, inMyThread, namingMe, broadcast).mapNotNull { UnreadRules.item(it, me, myThreads) }
        assertEquals(listOf(topLevel.id, inMyThread.id, namingMe.id, broadcast.id), items.map { it.id })

        fun unread(marks: Map<String, Long>) = items.filter { UnreadRules.isUnread(it, room, marks) }.map { it.id }
        assertEquals(items.map { it.id }, unread(emptyMap()))
        // The legacy catch-up mark of older phone apps reads ordinary top-level messages only.
        assertEquals(listOf(inMyThread.id, namingMe.id, broadcast.id), unread(mapOf(ReadStateBlob.legacyActivityKey(room) to 2_000L)))
        // The room mark reads everything up to it; thread and message marks read their own.
        assertEquals(listOf(namingMe.id, broadcast.id), unread(mapOf(room to 1_004L)))
        assertEquals(listOf(topLevel.id, namingMe.id, broadcast.id), unread(mapOf(ReadStateBlob.threadKey(myRoot) to 2_000L)))
        assertEquals(listOf(topLevel.id, inMyThread.id, broadcast.id), unread(mapOf(ReadStateBlob.msgKey(namingMe.id) to namingMe.createdAt)))
        // A broadcast reply shows in the room, so like the phone app its thread's marks do not read it.
        assertEquals(listOf(topLevel.id, broadcast.id), unread(mapOf(ReadStateBlob.legacyThreadActivityKey(myRoot) to 2_000L, ReadStateBlob.legacyThreadActivityKey(foreignRoot) to 2_000L)))
        // The retention floor reads everything at or before it, with no mark at all.
        assertEquals(listOf(namingMe.id, broadcast.id), items.filter { UnreadRules.isUnread(it, room, emptyMap(), floor = 1_004L) }.map { it.id })
        // Only replies that the room's timeline does not show are "in a thread".
        assertEquals(listOf(inMyThread.id, namingMe.id), items.filter { it.inThread }.map { it.id })
        // Only a p tag for the user is a mention: a broadcast or a reply in the user's thread is not.
        assertEquals(listOf(namingMe.id), items.filter { it.mentionsMe }.map { it.id })
    }

    @Test
    fun unreadSummary_countsAndMarksMentionsOfTheUser() {
        val room = CommunityTestEvents.CHANNEL
        val me = BOB
        fun message(n: Int, vararg tags: List<String>) = CommunityTestEvents.event(
            CommunityKinds.STREAM_MESSAGE, listOf(listOf("h", room)) + tags, "m$n",
            pubkey = CommunityTestEvents.ALICE, createdAt = 1_000L + n, id = CommunityTestEvents.id(n),
        )
        val plain = listOf(message(1), message(2, listOf("p", CommunityTestEvents.ALICE)), message(3, listOf("broadcast", "1")))
            .mapNotNull { UnreadRules.item(it, me, emptySet()) }
        assertEquals(RoomUnread(3, mentioned = false, oldestAt = 1_001), UnreadRules.summary(plain))
        val namingMe = UnreadRules.item(message(4, listOf("p", me)), me, emptySet())
        assertNotNull(namingMe)
        assertTrue(namingMe.mentionsMe)
        assertEquals(RoomUnread(4, mentioned = true, oldestAt = 1_001), UnreadRules.summary(plain + namingMe))
        assertEquals(RoomUnread(0, mentioned = false), UnreadRules.summary(emptyList()))
    }

    /** A person the user hid counts nowhere: not in the number, not as `@`; shown again, they count again. */
    @Test
    fun hiddenPeople_doNotCount_mentionsIncluded() {
        val room = CommunityTestEvents.CHANNEL
        val me = BOB
        val carol = "c3".repeat(32)
        fun message(n: Int, by: String, vararg tags: List<String>) = CommunityTestEvents.event(
            CommunityKinds.STREAM_MESSAGE, listOf(listOf("h", room)) + tags, "m$n", pubkey = by, createdAt = 1_000L + n, id = CommunityTestEvents.id(n),
        )
        val items = listOf(message(1, CommunityTestEvents.ALICE), message(2, carol), message(3, carol, listOf("p", me)))
            .mapNotNull { UnreadRules.item(it, me, emptySet()) }
        assertEquals(listOf(CommunityTestEvents.ALICE, carol, carol), items.map { it.author })
        assertEquals(RoomUnread(3, mentioned = true, oldestAt = 1_001), UnreadRules.summary(UnreadRules.visible(items, emptySet())))
        assertEquals(RoomUnread(1, mentioned = false, oldestAt = 1_001), UnreadRules.summary(UnreadRules.visible(items, setOf(carol))))
        assertEquals(RoomUnread(0, mentioned = false), UnreadRules.summary(UnreadRules.visible(items, setOf(carol, CommunityTestEvents.ALICE))))
    }

    /**
     * "Mark all read" marks each room at its newest unread message, a message time: with this
     * phone's clock ahead of the messages, not at the clock. A message dated after now stays
     * unread, and a room with only such messages gets no mark.
     */
    @Test
    fun markAllTargets_areMessageTimes_neverPastNow() {
        fun item(n: Int, at: Long) = UnreadRules.Item(CommunityTestEvents.id(n), at, rootId = null, channelCatchUp = true, inThread = false)
        val now = 1_800_000_000L
        val unread = mapOf(
            // The phone's clock runs four minutes ahead of these messages.
            "room-a" to listOf(item(1, now - 600), item(2, now - 240)),
            // One message from a sender whose clock is ahead of this phone's.
            "room-b" to listOf(item(3, now - 30), item(4, now + 120)),
            "room-c" to listOf(item(5, now + 60)),
            "room-d" to emptyList(),
        )
        assertEquals(mapOf("room-a" to now - 240, "room-b" to now - 30), UnreadRules.markAllTargets(unread, now))
        // Once the clock passed it, the message ahead is read with the rest.
        assertEquals(now + 120, UnreadRules.markAllTargets(unread, now + 120)["room-b"])
    }
}
