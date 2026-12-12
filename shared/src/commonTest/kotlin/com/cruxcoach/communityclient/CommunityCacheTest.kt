package com.cruxcoach.communityclient

import com.cruxcoach.communityclient.CommunityTestEvents.ALICE
import com.cruxcoach.communityclient.CommunityTestEvents.BOB
import com.cruxcoach.communityclient.CommunityTestEvents.CHANNEL
import com.cruxcoach.communityclient.CommunityTestEvents.RELAY
import com.cruxcoach.communityclient.CommunityTestEvents.id
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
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
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A cache in memory, with the SQL cache's rules: one row per slot, a newer one wins, rooms take their views along. */
internal class MemoryCache : CommunityCache {
    val views = LinkedHashMap<CacheView, MutableMap<String, CommunityEvent>>()
    var replaces = 0
    var adds = 0
    /** The views written with [replace], in order. */
    val replaced = mutableListOf<CacheView>()
    /** The rooms [keepMemberRooms] was told last; null while it was never told. */
    var memberRooms: Set<String>? = null
    /** Every list [keepMemberRooms] was told, in order. */
    val memberRoomsTold = mutableListOf<Set<String>>()

    fun put(view: CacheView, vararg events: CommunityEvent) {
        val rows = views.getOrPut(view) { LinkedHashMap() }
        events.forEach { rows[view.slot(it)] = it }
    }

    fun ids(view: CacheView): Set<String> = views[view].orEmpty().values.mapTo(HashSet()) { it.id }

    override suspend fun load(view: CacheView): List<CommunityEvent> = views[view].orEmpty().values.sortedByDescending { it.createdAt }

    override suspend fun replace(view: CacheView, events: List<CommunityEvent>) {
        replaces++
        replaced += view
        views[view] = events.associateByTo(LinkedHashMap()) { view.slot(it) }
    }

    override suspend fun add(view: CacheView, events: List<CommunityEvent>, keep: Int) {
        adds++
        val rows = views.getOrPut(view) { LinkedHashMap() }
        events.forEach { e -> if ((rows[view.slot(e)]?.createdAt ?: -1) <= e.createdAt) rows[view.slot(e)] = e }
    }

    override suspend fun keepRooms(rooms: Set<String>) {
        views.keys.removeAll { it.room.isNotEmpty() && it.room !in rooms }
    }

    override suspend fun keepMemberRooms(rooms: Set<String>) {
        memberRooms = rooms
        memberRoomsTold += rooms
    }
}

/** A cache whose disk is broken: every call throws. */
private object BrokenCache : CommunityCache {
    override suspend fun load(view: CacheView): List<CommunityEvent> = error("disk broken")
    override suspend fun replace(view: CacheView, events: List<CommunityEvent>) = error("disk broken")
    override suspend fun add(view: CacheView, events: List<CommunityEvent>, keep: Int) = error("disk broken")
    override suspend fun keepRooms(rooms: Set<String>) = error("disk broken")
}

/** [inner] behind a file that still opens (on the phone: 2 to 3 s on a cold start): every read waits for [opened]. */
private class OpeningCache(val inner: MemoryCache = MemoryCache()) : CommunityCache by inner {
    val opened = CompletableDeferred<Unit>()

    override suspend fun load(view: CacheView): List<CommunityEvent> {
        opened.await()
        return inner.load(view)
    }
}

/** Relay info with the relay's key; the window page waits for [page] (or fails with [fail]); other HTTP queries find nothing. */
private class GatedHttp(private val silent: Boolean = false) : CommunityHttp {
    val page = CompletableDeferred<List<CommunityEvent>>()
    var fail = false

    override suspend fun get(url: String, headers: Map<String, String>): HttpResult =
        if (silent) awaitCancellation() else HttpResult(200, """{"self":"$RELAY"}""")

    override suspend fun post(url: String, body: String, headers: Map<String, String>): HttpResult {
        if (silent) awaitCancellation()
        if ("top_level" !in body) return HttpResult(200, "[]")
        val events = page.await()
        return if (fail) HttpResult(500, "down") else HttpResult(200, events.joinToString(",", "[", "]") { it.toJson() })
    }
}

/**
 * The offline cache (#73) as the client uses it: what it shows at once, also offline; how the
 * relay's first answer replaces it (a deleted message and a taken-back reaction stay gone), and
 * the cache with it; what it keeps (200 newest of 30 days per view, with their reactions, edits
 * and deletions); that writes are batched; that a broken cache is an empty one.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CommunityCacheTest {
    private val now = 1_760_100_000L
    private val day = 86_400L
    private val factory = FakeSocketFactory()
    private val signer = FakeSigner(BOB)

    // ── A relay that answers every REQ from [stored], newest first, then EOSE ──────────────

    private val stored = mutableListOf<CommunityEvent>()
    private val answered = HashSet<String>()

    /** Requests the relay refuses with CLOSED. */
    private var refuse: (JsonObject) -> Boolean = { false }

    private fun matches(filter: JsonObject, e: CommunityEvent): Boolean {
        fun list(key: String) = filter[key]?.jsonArray?.map { it.jsonPrimitive.content }
        val kinds = filter["kinds"]?.jsonArray?.map { it.jsonPrimitive.int }
        if (kinds != null && e.kind !in kinds) return false
        if (list("ids")?.contains(e.id) == false) return false
        if (list("authors")?.contains(e.pubkey) == false) return false
        for ((key, values) in filter) {
            if (!key.startsWith("#")) continue
            val wanted = values.jsonArray.map { it.jsonPrimitive.content }
            if (e.tagValues(key.drop(1)).none { it in wanted }) return false
        }
        filter["since"]?.jsonPrimitive?.long?.let { if (e.createdAt < it) return false }
        filter["until"]?.jsonPrimitive?.long?.let { if (e.createdAt > it) return false }
        return true
    }

    private fun TestScope.answerRelay() {
        repeat(12) {
            for (frame in factory.last.frames("REQ")) {
                val parts = CommunityJson.parseToJsonElement(frame).jsonArray
                val sub = parts[1].jsonPrimitive.content
                // After a reconnect the session sends its subscriptions again, under the same ids.
                if (!answered.add("${factory.sockets.size}:$sub")) continue
                val filters = parts.drop(2).map { it.jsonObject }
                if (filters.any(refuse)) {
                    factory.last.listener.onMessage("""["CLOSED","$sub","error: database error"]""")
                    continue
                }
                val limit = filters.maxOf { it["limit"]?.jsonPrimitive?.int ?: Int.MAX_VALUE }
                stored.filter { e -> filters.any { matches(it, e) } }
                    .sortedWith(compareByDescending<CommunityEvent> { it.createdAt }.thenBy { it.id })
                    .take(limit)
                    .forEach { factory.last.listener.onMessage("""["EVENT","$sub",${it.toJson()}]""") }
                factory.last.listener.onMessage("""["EOSE","$sub"]""")
            }
            runCurrent()
        }
    }

    private fun TestScope.newClient(cache: CommunityCache?, http: CommunityHttp): Pair<CommunityClient, CoroutineScope> {
        val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        val client = CommunityClient(CommunityEndpoint("community.example"), factory, http, signer, { true }, { now }, scope, cache = cache)
        client.start()
        runCurrent()
        return client to scope
    }

    private fun TestScope.signIn() {
        factory.last.listener.onOpen()
        factory.last.listener.onMessage("""["AUTH","c"]""")
        runCurrent()
        factory.last.listener.onMessage("""["OK","${signer.signed.last { it.kind == CommunityKinds.AUTH }.id}",true,""]""")
        runCurrent()
        answerRelay()
    }

    // ── Fixtures: invented, no people ───────────────────────────────────────

    private val forumId = CommunityTestEvents.forumMetadata.tagValue("d")!!
    private val privateId = CommunityTestEvents.privateMetadata.tagValue("d")!!

    private fun message(n: Int, at: Long, room: String = CHANNEL) =
        CommunityTestEvents.event(CommunityKinds.STREAM_MESSAGE, listOf(listOf("h", room)), "m$n", createdAt = at, id = id(n))

    private fun reply(n: Int, root: Int, at: Long) = CommunityTestEvents.event(
        CommunityKinds.STREAM_MESSAGE, listOf(listOf("h", CHANNEL), listOf("e", id(root), "", "reply")), "r$n", pubkey = BOB, createdAt = at, id = id(n),
    )

    private fun reaction(n: Int, target: Int, at: Long = now - 60) =
        CommunityTestEvents.event(CommunityKinds.REACTION, listOf(listOf("h", CHANNEL), listOf("e", id(target))), "+", pubkey = BOB, createdAt = at, id = id(n))

    private fun deletion(n: Int, target: Int, at: Long = now - 30) =
        CommunityTestEvents.event(CommunityKinds.DELETION, listOf(listOf("h", CHANNEL), listOf("e", id(target))), pubkey = BOB, createdAt = at, id = id(n))

    private fun topic(n: Int, at: Long) =
        CommunityTestEvents.event(CommunityKinds.FORUM_POST, listOf(listOf("h", forumId)), "Topic $n\n\nbody", createdAt = at, id = id(n))

    private fun comment(n: Int, topic: Int, at: Long) = CommunityTestEvents.event(
        CommunityKinds.FORUM_COMMENT, listOf(listOf("h", forumId), listOf("e", id(topic), "", "reply")), "c$n", pubkey = BOB, createdAt = at, id = id(n),
    )

    private fun profile(n: Int, of: String, name: String, at: Long) =
        CommunityTestEvents.event(CommunityKinds.PROFILE, emptyList(), """{"name":"$name"}""", pubkey = of, createdAt = at, id = id(n))

    private val rooms = listOf(CommunityTestEvents.groupMetadata, CommunityTestEvents.groupMembers)

    /** The user's membership of the private room, which the relay no longer lists later. */
    private val privateMembers = CommunityTestEvents.event(
        CommunityKinds.GROUP_MEMBERS, listOf(listOf("d", privateId), listOf("p", BOB, "", "member")), pubkey = RELAY, id = id(5),
    )

    // ── What shows from the cache ─────────────────────────────────────────

    @Test
    fun cachedRoomsNamesAndRooms_showAtOnce_offline_andNothingIsWritten() = runTest {
        val cache = MemoryCache().apply {
            put(CacheView.ROOMS, *rooms.toTypedArray())
            put(CacheView.PROFILES, profile(30, ALICE, "Rotpunkt", now - day))
            put(CacheView.stream(CHANNEL), message(10, now - 600))
            put(CacheView.forum(forumId), topic(20, now - 900), comment(21, 20, now - 300))
            put(CacheView.thread(CHANNEL, id(10)), message(10, now - 600), reply(11, 10, now - 500))
        }
        // No socket opens and no HTTP answer comes: offline.
        val (client, scope) = newClient(cache, GatedHttp(silent = true))

        val room = client.rooms.value.rooms.single { it.channel.id == CHANNEL }
        assertTrue(room.isMember)
        assertEquals("member", room.myRole)
        assertNull(client.rooms.value.firstListAfterSeconds, "the relay's list has not come")
        assertEquals("Rotpunkt", client.profiles.value[ALICE]?.name)

        val stream = client.streamTimeline(CHANNEL).first()
        assertEquals(listOf(id(10)), stream.messages.map { it.id })
        assertTrue(stream.loading, "the network has not answered: no read mark moves on this")
        val forum = client.forum(forumId).first()
        assertEquals(listOf(id(20)), forum.posts.map { it.id })
        assertEquals(1, forum.commentCounts[id(20)])
        assertTrue(forum.loading)
        val thread = client.thread(CHANNEL, id(10)).first()
        assertEquals(id(10), thread.root?.id)
        assertEquals(listOf(id(11)), thread.replies.map { it.id })
        assertTrue(thread.loading)

        runCurrent()
        assertEquals(0, cache.replaces + cache.adds, "only the network's answers are written")
        client.stop()
        scope.cancel()
    }

    @Test
    fun theFirstPage_replacesTheCache_aDeletedMessageAndATakenBackReactionStayGone() = runTest {
        val stays = message(40, now - 900)
        val deleted = message(41, now - 800)
        val cache = MemoryCache().apply { put(CacheView.stream(CHANNEL), stays, deleted, reaction(42, 40)) }
        // The relay still lists the room (a room it no longer lists takes its cached messages along).
        stored += rooms
        val http = GatedHttp()
        val (client, scope) = newClient(cache, http)
        signIn()
        val views = mutableListOf<StreamTimeline>()
        val job = scope.launch { client.streamTimeline(CHANNEL).collect { views += it } }
        runCurrent()
        answerRelay()

        // First the cache, with the reaction (so its absence below is not by accident).
        val cached = views.single()
        assertTrue(cached.loading)
        assertEquals(setOf(id(40), id(41)), cached.messages.mapTo(HashSet()) { it.id })
        assertEquals(mapOf("+" to setOf(BOB)), cached.messages.single { it.id == id(40) }.reactions)
        assertTrue(CacheView.stream(CHANNEL) !in cache.replaced, "nothing is written before the network answered")

        // The relay's page: the message that stays, without the reaction.
        http.page.complete(listOf(stays, CommunityTestEvents.windowBounds(hasMore = false, next = null)))
        runCurrent()
        val shown = views.last()
        assertTrue(!shown.loading)
        assertEquals(listOf(id(40)), shown.messages.map { it.id })
        assertTrue(shown.messages.single().reactions.isEmpty(), "the reaction taken back is gone")
        assertEquals(setOf(id(40)), cache.ids(CacheView.stream(CHANNEL)), "the cache follows the page")

        // A live reaction and its deletion come in: the cache keeps both, so the reaction does not come back.
        val live = factory.last.frames("REQ").map { CommunityJson.parseToJsonElement(it).jsonArray }
            .last { parts -> "since" in parts[2].jsonObject && parts[2].jsonObject["kinds"]!!.jsonArray.any { it.jsonPrimitive.int == CommunityKinds.REACTION } }
        listOf(reaction(43, 40), deletion(44, 43)).forEach { factory.last.listener.onMessage("""["EVENT","${live[1].jsonPrimitive.content}",${it.toJson()}]""") }
        runCurrent()
        advanceTimeBy(CacheSaver.WRITE_PAUSE_MS + 1)
        runCurrent()
        assertTrue(views.last().messages.single().reactions.isEmpty())
        assertEquals(setOf(id(40), id(43), id(44)), cache.ids(CacheView.stream(CHANNEL)))
        job.cancel()
        client.stop()
        scope.cancel()
    }

    @Test
    fun noAnswer_keepsTheCachedRows_stillLoading_andTheCacheUntouched() = runTest {
        val cache = MemoryCache().apply { put(CacheView.stream(CHANNEL), message(50, now - 900)) }
        stored += rooms
        val http = GatedHttp().apply { fail = true }
        // The window page fails, and so does the fallback over the socket.
        refuse = { f -> "since" !in f && f["kinds"]?.jsonArray?.any { it.jsonPrimitive.int == CommunityKinds.STREAM_MESSAGE } == true }
        val (client, scope) = newClient(cache, http)
        signIn()
        val views = mutableListOf<StreamTimeline>()
        val job = scope.launch { client.streamTimeline(CHANNEL).collect { views += it } }
        runCurrent()
        http.page.complete(emptyList())
        runCurrent()
        answerRelay()
        val last = views.last()
        assertEquals(listOf(id(50)), last.messages.map { it.id })
        assertTrue(last.loading, "still the cache's rows: no read mark moves, no \"New\" line")
        assertTrue(last.error != null)
        assertTrue(CacheView.stream(CHANNEL) !in cache.replaced, "the cache keeps what it had")
        assertEquals(setOf(id(50)), cache.ids(CacheView.stream(CHANNEL)))
        job.cancel()
        client.stop()
        scope.cancel()
    }

    @Test
    fun aFailedFirstPage_isAskedForAgain_onceTheSessionIsBack_andThenReplacesTheCache() = runTest {
        val cache = MemoryCache().apply { put(CacheView.stream(CHANNEL), message(50, now - 900)) }
        stored += rooms
        val http = GatedHttp().apply { fail = true }
        refuse = { f -> "since" !in f && f["kinds"]?.jsonArray?.any { it.jsonPrimitive.int == CommunityKinds.STREAM_MESSAGE } == true }
        val (client, scope) = newClient(cache, http)
        signIn()
        val views = mutableListOf<StreamTimeline>()
        val job = scope.launch { client.streamTimeline(CHANNEL).collect { views += it } }
        http.page.complete(listOf(message(51, now - 60), CommunityTestEvents.windowBounds(hasMore = false, next = null)))
        runCurrent()
        answerRelay()
        assertTrue(views.last().loading && views.last().error != null, "the window and the history failed: the cached rows stay")
        assertEquals(listOf(id(50)), views.last().messages.map { it.id })

        // The connection drops and comes back; now the relay answers.
        http.fail = false
        refuse = { false }
        factory.last.listener.onClosed(null)
        runCurrent()
        client.retryNow()
        runCurrent()
        signIn()
        advanceTimeBy(CacheSaver.WRITE_PAUSE_MS + 1)
        runCurrent()
        val shown = views.last()
        assertTrue(!shown.loading)
        assertNull(shown.error)
        assertEquals(listOf(id(51)), shown.messages.map { it.id })
        assertEquals(setOf(id(51)), cache.ids(CacheView.stream(CHANNEL)), "the page replaced the cache")
        job.cancel()
        client.stop()
        scope.cancel()
    }

    @Test
    fun retry_asksForAFailedFirstPageAgain_whileConnected() = runTest {
        val cache = MemoryCache().apply { put(CacheView.stream(CHANNEL), message(50, now - 900)) }
        stored += rooms
        val http = GatedHttp().apply { fail = true }
        refuse = { f -> "since" !in f && f["kinds"]?.jsonArray?.any { it.jsonPrimitive.int == CommunityKinds.STREAM_MESSAGE } == true }
        val (client, scope) = newClient(cache, http)
        signIn()
        val retry = kotlinx.coroutines.flow.MutableSharedFlow<Unit>(extraBufferCapacity = 1)
        val views = mutableListOf<StreamTimeline>()
        val job = scope.launch { client.streamTimeline(CHANNEL, retry = retry).collect { views += it } }
        http.page.complete(listOf(message(51, now - 60), CommunityTestEvents.windowBounds(hasMore = false, next = null)))
        runCurrent()
        answerRelay()
        assertTrue(views.last().loading && views.last().error != null)

        http.fail = false
        retry.tryEmit(Unit)
        runCurrent()
        assertTrue(!views.last().loading)
        assertEquals(listOf(id(51)), views.last().messages.map { it.id })
        job.cancel()
        client.stop()
        scope.cancel()
    }

    @Test
    fun forumAndThread_fromTheCache_thenTheRelaysAnswerReplacesThem() = runTest {
        val cache = MemoryCache().apply {
            // A topic the relay no longer has, and one that stays with one comment.
            put(CacheView.forum(forumId), topic(60, now - 2 * day), topic(61, now - day), comment(62, 61, now - day + 60))
            // A reply deleted meanwhile.
            put(CacheView.thread(CHANNEL, id(70)), message(70, now - 3 * day), reply(71, 70, now - 2 * day), reply(72, 70, now - day))
        }
        stored += rooms + CommunityTestEvents.forumMetadata
        stored += listOf(topic(61, now - day), comment(62, 61, now - day + 60), comment(63, 61, now - 600), topic(64, now - 300))
        stored += listOf(message(70, now - 3 * day), reply(71, 70, now - 2 * day), reply(73, 70, now - 100))
        val (client, scope) = newClient(cache, GatedHttp())
        signIn()
        val forums = mutableListOf<ForumView>()
        val threads = mutableListOf<ThreadView>()
        val jobs = listOf(
            scope.launch { client.forum(forumId).collect { forums += it } },
            scope.launch { client.thread(CHANNEL, id(70)).collect { threads += it } },
        )
        runCurrent()
        assertEquals(setOf(id(60), id(61)), forums.first().posts.mapTo(HashSet()) { it.id })
        assertTrue(forums.first().loading)
        assertEquals(listOf(id(71), id(72)), threads.first().replies.map { it.id })
        assertTrue(threads.first().loading)

        answerRelay()
        advanceTimeBy(CacheSaver.WRITE_PAUSE_MS + 1)
        runCurrent()
        val forum = forums.last()
        assertTrue(!forum.loading)
        assertEquals(listOf(id(64), id(61)), forum.posts.map { it.id })
        assertEquals(2, forum.commentCounts[id(61)])
        assertEquals(setOf(id(61), id(62), id(63), id(64)), cache.ids(CacheView.forum(forumId)))
        val thread = threads.last()
        assertTrue(!thread.loading)
        assertEquals(listOf(id(71), id(73)), thread.replies.map { it.id })
        assertEquals(setOf(id(70), id(71), id(73)), cache.ids(CacheView.thread(CHANNEL, id(70))))
        jobs.forEach(Job::cancel)
        client.stop()
        scope.cancel()
    }

    /**
     * Device round 3b, D3-2: on a cold start the cache file took 2.2 to 2.6 s to open, and the room's
     * first page waited for it although the session was ready long before. Now the page comes as
     * soon as the session is, and what the file brings after it stays out (the relay decides).
     */
    @Test
    fun aCacheStillOpening_doesNotHoldTheFirstPageBack_andWhatItBringsLaterStaysOut() = runTest {
        val gone = message(90, now - 900)
        val stays = message(91, now - 800)
        val cache = OpeningCache().apply { inner.put(CacheView.stream(CHANNEL), gone, stays) }
        stored += rooms
        val http = GatedHttp()
        val (client, scope) = newClient(cache, http)
        signIn()
        val views = mutableListOf<StreamTimeline>()
        val job = scope.launch { client.streamTimeline(CHANNEL).collect { views += it } }
        runCurrent()
        answerRelay()
        http.page.complete(listOf(stays, CommunityTestEvents.windowBounds(hasMore = false, next = null)))
        runCurrent()
        assertFalse(cache.opened.isCompleted)
        assertFalse(views.last().loading, "the relay's page shows while the file still opens")
        assertEquals(listOf(id(91)), views.last().messages.map { it.id })

        cache.opened.complete(Unit)
        runCurrent()
        advanceTimeBy(CacheSaver.WRITE_PAUSE_MS + 1)
        runCurrent()
        assertEquals(listOf(id(91)), views.last().messages.map { it.id })
        assertFalse(views.last().loading)
        assertTrue(views.none { v -> v.messages.any { it.id == id(90) } }, "the deleted message never came back from the cache")
        assertEquals(setOf(id(91)), cache.inner.ids(CacheView.stream(CHANNEL)), "the cache follows the page")
        job.cancel()
        client.stop()
        scope.cancel()
    }

    @Test
    fun aCacheStillOpening_doesNotHoldTheForumOrTheThreadBack() = runTest {
        val cache = OpeningCache().apply {
            inner.put(CacheView.forum(forumId), topic(60, now - 2 * day), topic(61, now - day))
            inner.put(CacheView.thread(CHANNEL, id(70)), message(70, now - 3 * day), reply(71, 70, now - 2 * day), reply(72, 70, now - day))
        }
        stored += rooms + CommunityTestEvents.forumMetadata
        stored += listOf(topic(61, now - day), topic(64, now - 300))
        stored += listOf(message(70, now - 3 * day), reply(71, 70, now - 2 * day), reply(73, 70, now - 100))
        val (client, scope) = newClient(cache, GatedHttp())
        signIn()
        val forums = mutableListOf<ForumView>()
        val threads = mutableListOf<ThreadView>()
        val jobs = listOf(
            scope.launch { client.forum(forumId).collect { forums += it } },
            scope.launch { client.thread(CHANNEL, id(70)).collect { threads += it } },
        )
        runCurrent()
        answerRelay()
        advanceTimeBy(CacheSaver.WRITE_PAUSE_MS + 1)
        runCurrent()
        assertFalse(cache.opened.isCompleted)
        assertEquals(listOf(id(64), id(61)), forums.last().posts.map { it.id })
        assertFalse(forums.last().loading)
        assertEquals(listOf(id(71), id(73)), threads.last().replies.map { it.id })
        assertFalse(threads.last().loading)
        val shownForums = forums.size
        val shownThreads = threads.size

        cache.opened.complete(Unit)
        runCurrent()
        assertEquals(shownForums, forums.size, "nothing from the cache after the relay's topics")
        assertEquals(shownThreads, threads.size, "nothing from the cache after the relay's replies")
        assertTrue(forums.none { v -> v.posts.any { it.id == id(60) } })
        assertTrue(threads.none { v -> v.replies.any { it.id == id(72) } })
        jobs.forEach(Job::cancel)
        client.stop()
        scope.cancel()
    }

    @Test
    fun offline_aCacheStillOpening_showsItsRowsOnceOpen_stillLoading() = runTest {
        val cache = OpeningCache().apply {
            inner.put(CacheView.stream(CHANNEL), message(10, now - 600))
            inner.put(CacheView.forum(forumId), topic(20, now - 900))
            inner.put(CacheView.thread(CHANNEL, id(10)), message(10, now - 600), reply(11, 10, now - 500))
        }
        val (client, scope) = newClient(cache, GatedHttp(silent = true))
        val streams = mutableListOf<StreamTimeline>()
        val forums = mutableListOf<ForumView>()
        val threads = mutableListOf<ThreadView>()
        val jobs = listOf(
            scope.launch { client.streamTimeline(CHANNEL).collect { streams += it } },
            scope.launch { client.forum(forumId).collect { forums += it } },
            scope.launch { client.thread(CHANNEL, id(10)).collect { threads += it } },
        )
        runCurrent()
        assertTrue(streams.isEmpty() && forums.isEmpty() && threads.isEmpty())

        cache.opened.complete(Unit)
        runCurrent()
        assertEquals(listOf(id(10)), streams.last().messages.map { it.id })
        assertTrue(streams.last().loading, "only the cache spoke: no read mark moves")
        assertEquals(listOf(id(20)), forums.last().posts.map { it.id })
        assertTrue(forums.last().loading)
        assertEquals(listOf(id(11)), threads.last().replies.map { it.id })
        assertTrue(threads.last().loading)
        jobs.forEach(Job::cancel)
        client.stop()
        scope.cancel()
    }

    /**
     * The first page failed while the cache file still opened: still loading (the screen then moves
     * no read mark and places nothing) until the file is read, and its rows show as still loading.
     * Before, the failure said "not loading" with no rows, and the room took its read mark from it.
     */
    @Test
    fun aFirstPageThatFailed_beforeTheCacheOpened_leavesTheCachedRowsStillLoading() = runTest {
        val cache = OpeningCache().apply { inner.put(CacheView.stream(CHANNEL), message(50, now - 900)) }
        stored += rooms
        val http = GatedHttp().apply { fail = true }
        refuse = { f -> "since" !in f && f["kinds"]?.jsonArray?.any { it.jsonPrimitive.int == CommunityKinds.STREAM_MESSAGE } == true }
        val (client, scope) = newClient(cache, http)
        signIn()
        val views = mutableListOf<StreamTimeline>()
        val job = scope.launch { client.streamTimeline(CHANNEL).collect { views += it } }
        http.page.complete(emptyList())
        runCurrent()
        answerRelay()
        assertTrue(views.last().messages.isEmpty() && views.last().error != null)
        assertTrue(views.last().loading, "the cache file may still bring rows: still loading")

        cache.opened.complete(Unit)
        runCurrent()
        val last = views.last()
        assertEquals(listOf(id(50)), last.messages.map { it.id })
        assertTrue(last.loading, "the cache's rows: no read mark moves, no \"New\" line")
        assertTrue(last.error != null)
        job.cancel()
        client.stop()
        scope.cancel()
    }

    /** The same with a file that holds nothing for the room: once it is read, the failure is no longer loading. */
    @Test
    fun aFirstPageThatFailed_beforeAnEmptyCacheOpened_endsLoadingOnceTheFileIsRead() = runTest {
        val cache = OpeningCache()
        stored += rooms
        val http = GatedHttp().apply { fail = true }
        refuse = { f -> "since" !in f && f["kinds"]?.jsonArray?.any { it.jsonPrimitive.int == CommunityKinds.STREAM_MESSAGE } == true }
        val (client, scope) = newClient(cache, http)
        signIn()
        val views = mutableListOf<StreamTimeline>()
        val job = scope.launch { client.streamTimeline(CHANNEL).collect { views += it } }
        http.page.complete(emptyList())
        runCurrent()
        answerRelay()
        assertTrue(views.last().loading && views.last().error != null, "the file is still being read")

        cache.opened.complete(Unit)
        runCurrent()
        val last = views.last()
        assertTrue(last.messages.isEmpty())
        assertFalse(last.loading, "nothing to show: the failure as it is")
        assertTrue(last.error != null)
        job.cancel()
        client.stop()
        scope.cancel()
    }

    /**
     * A failed first page with nothing cached is not loading, and live messages come in after it:
     * only [StreamTimeline.answered] tells that the relay's page is not in; it is once it came.
     */
    @Test
    fun liveMessagesAfterAFailedFirstPage_areNotTheRelaysAnswer_untilThePageComes() = runTest {
        stored += rooms
        val http = GatedHttp().apply { fail = true }
        refuse = { f -> "since" !in f && f["kinds"]?.jsonArray?.any { it.jsonPrimitive.int == CommunityKinds.STREAM_MESSAGE } == true }
        val (client, scope) = newClient(MemoryCache(), http)
        signIn()
        val retry = kotlinx.coroutines.flow.MutableSharedFlow<Unit>(extraBufferCapacity = 1)
        val views = mutableListOf<StreamTimeline>()
        val job = scope.launch { client.streamTimeline(CHANNEL, retry = retry).collect { views += it } }
        http.page.complete(listOf(message(51, now - 60), CommunityTestEvents.windowBounds(hasMore = false, next = null)))
        runCurrent()
        answerRelay()
        assertTrue(views.last().messages.isEmpty() && !views.last().loading && views.last().error != null)
        assertFalse(views.last().answered)

        // Someone writes meanwhile: the live subscription brings it.
        val live = factory.last.frames("REQ").map { CommunityJson.parseToJsonElement(it).jsonArray }.last { parts ->
            val filter = parts[2].jsonObject
            "since" in filter && "limit" !in filter && filter["#h"]?.jsonArray?.any { it.jsonPrimitive.content == CHANNEL } == true
        }
        factory.last.listener.onMessage("""["EVENT","${live[1].jsonPrimitive.content}",${message(52, now - 1).toJson()}]""")
        runCurrent()
        assertEquals(listOf(id(52)), views.last().messages.map { it.id })
        assertFalse(views.last().loading, "not loading, yet not the relay's page")
        assertFalse(views.last().answered)

        http.fail = false
        retry.tryEmit(Unit)
        runCurrent()
        assertTrue(views.last().answered)
        assertEquals(setOf(id(51), id(52)), views.last().messages.map { it.id }.toSet())
        job.cancel()
        client.stop()
        scope.cancel()
    }

    @Test
    fun theRelaysRoomList_replacesTheCachedOne_roomsItNoLongerShowsLeaveTheCache_andNamesAreKept() = runTest {
        val cache = MemoryCache().apply {
            put(CacheView.ROOMS, *(rooms + CommunityTestEvents.privateMetadata + privateMembers).toTypedArray())
            put(CacheView.stream(privateId), message(80, now - 600, room = privateId))
            put(CacheView.stream(CHANNEL), message(81, now - 600))
        }
        stored += rooms
        stored += profile(31, ALICE, "Henkel", now - 100)
        val (client, scope) = newClient(cache, GatedHttp())
        assertEquals(setOf(CHANNEL, privateId), client.rooms.value.rooms.mapTo(HashSet()) { it.channel.id }, "the cached list first")
        signIn()
        assertEquals(listOf(CHANNEL), client.rooms.value.rooms.map { it.channel.id })
        assertEquals(rooms.mapTo(HashSet()) { it.id }, cache.ids(CacheView.ROOMS))
        assertTrue(CacheView.stream(privateId) !in cache.views, "the room's messages went with it")
        assertTrue(CacheView.stream(CHANNEL) in cache.views)

        client.requestProfiles(listOf(ALICE))
        runCurrent()
        answerRelay()
        assertEquals(setOf(id(31)), cache.ids(CacheView.PROFILES))
        client.stop()
        scope.cancel()
    }

    /**
     * The rooms the user is in, as the relay's list says: an open room it still shows, which the
     * user left on another device (or was removed from), is not among them. A list from the cache
     * tells nothing, so an offline start takes no draft.
     */
    @Test
    fun theRelaysRoomList_tellsTheRoomsTheUserIsIn_notAnOpenRoomLeftElsewhere_theCachedListNothing() = runTest {
        val forumWithBob = CommunityTestEvents.event(
            CommunityKinds.GROUP_MEMBERS, listOf(listOf("d", forumId), listOf("p", BOB, "", "guest")), pubkey = RELAY, id = id(6),
        )
        val cache = MemoryCache().apply {
            put(CacheView.ROOMS, *(rooms + CommunityTestEvents.forumMetadata + forumWithBob).toTypedArray())
        }
        // On the relay the user is in the room only; the forum stays open to everyone.
        stored += rooms
        stored += CommunityTestEvents.forumMetadata
        val (client, scope) = newClient(cache, GatedHttp())
        assertTrue(client.rooms.value.rooms.single { it.channel.id == forumId }.isMember, "the cached list still has the user in the forum")
        runCurrent()
        assertNull(cache.memberRooms, "a list from the cache tells nothing")

        signIn()
        assertFalse(client.rooms.value.rooms.single { it.channel.id == forumId }.isMember, "the relay lists the forum, without the user")
        assertEquals(setOf(CHANNEL), cache.memberRooms)
        client.stop()
        scope.cancel()
    }

    @Test
    fun aMembershipAnswerAsLongAsAskedFor_mayBeCutOff_andTellsNothing() = runTest {
        val cache = MemoryCache()
        // The user is in the room and in 499 more: as many memberships as the list asks for.
        stored += rooms
        val asked = CommunityFilters.myMemberships(BOB).limit!!
        repeat(asked - 1) { n ->
            stored += CommunityTestEvents.event(
                CommunityKinds.GROUP_MEMBERS, listOf(listOf("d", "room-$n"), listOf("p", BOB, "", "member")), pubkey = RELAY, id = id(20_000 + n),
            )
        }
        val (client, scope) = newClient(cache, GatedHttp())
        signIn()
        assertTrue(client.rooms.value.rooms.any { it.channel.id == CHANNEL && it.isMember })
        assertTrue(CacheView.ROOMS in cache.replaced, "the list is still kept")
        assertNull(cache.memberRooms, "a room cut off the answer is no room left")
        client.stop()
        scope.cancel()
    }

    @Test
    fun aMembershipAnswerWithNone_mayBeARelayError_andTellsNothing() = runTest {
        val cache = MemoryCache()
        // A relay whose query failed still ends its answer: no membership of the user at all.
        stored += CommunityTestEvents.groupMetadata
        val (client, scope) = newClient(cache, GatedHttp())
        signIn()
        assertFalse(client.rooms.value.rooms.any { it.isMember })
        assertTrue(CacheView.ROOMS in cache.replaced, "the list is still kept")
        assertNull(cache.memberRooms, "no membership at all is no room left")
        client.stop()
        scope.cancel()
    }

    /**
     * The connection drops while the relay sends the user's memberships; after the new sign-in the
     * query is asked again and the relay's history query fails (an empty answer). What came before
     * the drop is half the list: it tells nothing. The reload after the sign-in then tells all.
     */
    @Test
    fun aMembershipAnswerAcrossAReconnect_mayBeHalfOfIt_andTellsNothing() = runTest {
        val cache = MemoryCache()
        val otherRoom = CommunityTestEvents.event(
            CommunityKinds.GROUP_MEMBERS, listOf(listOf("d", "room-b"), listOf("p", BOB, "", "member")), pubkey = RELAY, id = id(30_001),
        )
        stored += rooms
        stored += otherRoom
        val (client, scope) = newClient(cache, GatedHttp())
        fun membershipQuery(): String = factory.last.frames("REQ").map { CommunityJson.parseToJsonElement(it).jsonArray }
            .first { req ->
                req.drop(2).any { f ->
                    f.jsonObject["kinds"]?.jsonArray?.any { it.jsonPrimitive.int == CommunityKinds.GROUP_MEMBERS } == true &&
                        "#p" in f.jsonObject && "since" !in f.jsonObject
                }
            }[1].jsonPrimitive.content
        fun authenticate() {
            factory.last.listener.onOpen()
            factory.last.listener.onMessage("""["AUTH","c"]""")
            runCurrent()
            factory.last.listener.onMessage("""["OK","${signer.signed.last { it.kind == CommunityKinds.AUTH }.id}",true,""]""")
            runCurrent()
        }

        // The first connection sends one of the two memberships, then drops.
        authenticate()
        val asked = membershipQuery()
        answered += "${factory.sockets.size}:$asked"
        factory.last.listener.onMessage("""["EVENT","$asked",${CommunityTestEvents.groupMembers.toJson()}]""")
        answerRelay()
        factory.last.listener.onClosed(null)
        runCurrent()
        client.retryNow()
        runCurrent()

        // The new connection asks again under the same id; the relay's query fails and ends empty.
        authenticate()
        assertEquals(asked, membershipQuery())
        answered += "${factory.sockets.size}:$asked"
        factory.last.listener.onMessage("""["EOSE","$asked"]""")
        runCurrent()
        answerRelay()

        assertTrue(client.rooms.value.rooms.any { it.channel.id == CHANNEL && it.isMember })
        assertEquals(listOf(setOf(CHANNEL, "room-b")), cache.memberRoomsTold, "only the reload after the sign-in, which got all")
        client.stop()
        scope.cancel()
    }

    @Test
    fun aBrokenCache_isAnEmptyOne() = runTest {
        stored += rooms
        val http = GatedHttp()
        val (client, scope) = newClient(BrokenCache, http)
        signIn()
        assertEquals(listOf(CHANNEL), client.rooms.value.rooms.map { it.channel.id })
        val views = mutableListOf<StreamTimeline>()
        val job = scope.launch { client.streamTimeline(CHANNEL).collect { views += it } }
        http.page.complete(listOf(message(90, now - 60), CommunityTestEvents.windowBounds(hasMore = false, next = null)))
        runCurrent()
        advanceTimeBy(CacheSaver.WRITE_PAUSE_MS + 1)
        runCurrent()
        assertEquals(listOf(id(90)), views.last().messages.map { it.id })
        assertTrue(!views.last().loading)
        job.cancel()
        client.stop()
        scope.cancel()
    }

    // ── Writes ───────────────────────────────────────────────────────────

    @Test
    fun saver_writesNothingBeforeTheAnswer_thenAtMostOneTransactionPerPause_withTheNewestState() = runTest {
        val cache = MemoryCache()
        val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        val view = CacheView.stream(CHANNEL)
        val saver = CacheSaver(cache, view, scope) { CachePolicy.stream(it, now) }
        val events = mutableListOf<CommunityEvent>()
        events += message(1, now - 10)
        saver.changed { events.toList() }
        runCurrent()
        assertEquals(0, cache.replaces, "the cache's own rows are not written back")

        saver.answered()
        saver.changed { events.toList() }
        runCurrent()
        assertEquals(1, cache.replaces, "the first answer at once")
        for (n in 2..30) {
            events += message(n, now - 10 + n)
            saver.changed { events.toList() }
            runCurrent()
        }
        assertEquals(1, cache.replaces, "not one write per event")
        advanceTimeBy(CacheSaver.WRITE_PAUSE_MS + 1)
        runCurrent()
        assertEquals(2, cache.replaces)
        assertEquals(30, cache.ids(view).size, "the newest state")

        // What is pending when the view closes is still written.
        events += message(31, now)
        saver.changed { events.toList() }
        saver.close()
        advanceTimeBy(CacheSaver.WRITE_PAUSE_MS + 1)
        runCurrent()
        assertEquals(31, cache.ids(view).size)
        scope.cancel()
    }

    // ── What is kept ──────────────────────────────────────────────────────

    @Test
    fun stream_keepsThe200Newest_ofTheLast30Days_withTheirReactionsEditsAndDeletions() {
        val recent = (1..250).map { message(it, now - it * 60L) }
        val old = message(300, now - 31 * day)
        val kept = reaction(400, 1)
        val takenBack = deletion(401, 400)
        val onDropped = reaction(402, 250)
        val edit = CommunityTestEvents.event(CommunityKinds.STREAM_MESSAGE_EDIT, listOf(listOf("h", CHANNEL), listOf("e", id(2))), "edited", createdAt = now, id = id(403))
        val summary = CommunityTestEvents.event(CommunityKinds.THREAD_SUMMARY, listOf(listOf("e", id(3)), listOf("d", id(3)), listOf("h", CHANNEL)), "{}", pubkey = RELAY, id = id(404))
        val result = CachePolicy.stream(recent + old + kept + takenBack + onDropped + edit + summary, now)
        val ids = result.mapTo(HashSet()) { it.id }

        assertEquals((1..200).map(::id).toSet(), result.filter { it.kind == CommunityKinds.STREAM_MESSAGE }.mapTo(HashSet()) { it.id })
        assertTrue(id(300) !in ids, "older than 30 days")
        assertTrue(listOf(id(400), id(401), id(403), id(404)).all { it in ids }, "the reaction, its deletion, the edit and the summary of kept rows")
        assertTrue(id(402) !in ids, "a reaction on a row that is not kept")
        // Fewer than 200 in 30 days: the 30 days decide.
        assertEquals(1, CachePolicy.stream(listOf(message(1, now - day), message(2, now - 40 * day)), now).size)
    }

    @Test
    fun thread_keepsItsHeadWhateverItsAge_forum_keepsTopicsWithFreshComments() {
        val root = message(1, now - 90 * day)
        val replies = (2..230).map { reply(it, 1, now - it * 60L) }
        val thread = CachePolicy.thread(listOf(root) + replies, id(1), now)
        assertTrue(thread.any { it.id == id(1) })
        assertEquals(200, thread.count { it.id != id(1) })
        assertTrue(thread.none { it.id == id(230) }, "the oldest replies go")

        val oldTopicFreshComment = topic(500, now - 60 * day)
        val oldTopicNothingNew = topic(501, now - 60 * day)
        val topics = (600..819).map { topic(it, now - (it - 590) * 60L) }
        val comments = (1000..1209).map { comment(it, 600, now - (it - 990) * 60L) }
        val forum = CachePolicy.forum(listOf(oldTopicFreshComment, comment(502, 500, now - 60), oldTopicNothingNew) + topics + comments, now)
        val posts = forum.filter { it.kind == CommunityKinds.FORUM_POST }.map { it.id }
        assertEquals(200, posts.size)
        assertTrue(id(500) in posts && id(502) in forum.map { it.id }, "an old topic with a fresh comment stays, as the forum lists it")
        assertTrue(id(501) !in posts)
        assertEquals(200, forum.count { it.kind == CommunityKinds.FORUM_COMMENT && ThreadRef.of(it)?.rootId == id(600) })
    }

    @Test
    fun onOpen_roomViewsWithNothingOfTheLast30Days_andThreadsBeyond100_go() {
        val views = listOf(
            CachedViewInfo(CacheView.ROOMS.key, now - 90 * day, now - 90 * day),
            CachedViewInfo(CacheView.PROFILES.key, now - 90 * day, now - 90 * day),
            CachedViewInfo(CacheView.stream("old").key, now - 31 * day, now - day),
            CachedViewInfo(CacheView.stream("fresh").key, now - day, now - day),
        ) + (0 until 105).map { CachedViewInfo(CacheView.thread("fresh", id(it)).key, now - day, now - it) }
        val drop = CachePolicy.viewsToDrop(views, now)
        assertEquals(setOf(CacheView.stream("old").key) + (100 until 105).map { CacheView.thread("fresh", id(it)).key }, drop)
    }
}
