package com.cruxcoach.communityclient

import com.cruxcoach.communityclient.CommunityTestEvents.ALICE
import com.cruxcoach.communityclient.CommunityTestEvents.BOB
import com.cruxcoach.communityclient.CommunityTestEvents.RELAY
import com.cruxcoach.communityclient.CommunityTestEvents.id
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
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
import kotlin.test.assertTrue

/** Relay info with the relay's key; the window page of a DM waits for [page]; other HTTP queries find nothing. */
private class PreviewHttp(private val silent: Boolean = false) : CommunityHttp {
    val page = CompletableDeferred<List<CommunityEvent>>()

    override suspend fun get(url: String, headers: Map<String, String>): HttpResult =
        if (silent) awaitCancellation() else HttpResult(200, """{"self":"$RELAY"}""")

    override suspend fun post(url: String, body: String, headers: Map<String, String>): HttpResult {
        if (silent) awaitCancellation()
        if ("top_level" !in body) return HttpResult(200, "[]")
        return HttpResult(200, page.await().joinToString(",", "[", "]") { it.toJson() })
    }
}

/**
 * The newest message of each DM in the client: from the cache before the cached list shows, live
 * as people write, from an open DM, and from one lookup after signing in (up to ten DMs, one
 * request, `limit` 1 each); what it learns goes into the encrypted cache for the next start.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CommunityDmPreviewClientTest {
    private val me = BOB
    private val now = 1_800_000_000L
    private val factory = FakeSocketFactory()
    private val signer = FakeSigner(me)
    private val answered = HashSet<String>()

    /** The DMs the relay lists for the user, each with ALICE. */
    private val dms = mutableListOf(DM_A, DM_B)

    /** Messages the relay holds. */
    private val stored = mutableListOf<CommunityEvent>()

    private fun dmMeta(n: Int, dm: String) = CommunityTestEvents.event(
        CommunityKinds.GROUP_METADATA,
        listOf(listOf("d", dm), listOf("name", "DM"), listOf("private"), listOf("hidden"), listOf("p", ALICE), listOf("p", me), listOf("t", "dm"), listOf("P", ALICE)),
        pubkey = RELAY, id = id(5_000 + n),
    )

    private fun dmMembers(n: Int, dm: String) = CommunityTestEvents.event(
        CommunityKinds.GROUP_MEMBERS, listOf(listOf("d", dm), listOf("p", ALICE, "", "member"), listOf("p", me, "", "member")),
        pubkey = RELAY, id = id(6_000 + n),
    )

    private fun roomEvents() = dms.flatMapIndexed { n, dm -> listOf(dmMeta(n, dm), dmMembers(n, dm)) }

    private fun message(n: Int, dm: String, at: Long, text: String = "m$n", by: String = ALICE) =
        CommunityTestEvents.event(CommunityKinds.STREAM_MESSAGE, listOf(listOf("h", dm)), text, pubkey = by, createdAt = at, id = id(n))

    private fun matches(filter: JsonObject, e: CommunityEvent): Boolean {
        val kinds = filter["kinds"]?.jsonArray?.map { it.jsonPrimitive.int }
        if (kinds != null && e.kind !in kinds) return false
        if (filter["authors"]?.jsonArray?.map { it.jsonPrimitive.content }?.contains(e.pubkey) == false) return false
        for ((key, values) in filter) {
            if (!key.startsWith("#")) continue
            val wanted = values.jsonArray.map { it.jsonPrimitive.content }
            if (e.tagValues(key.drop(1)).none { it in wanted }) return false
        }
        return filter["since"] == null
    }

    /** Every REQ not answered yet, filter by filter, each with its own limit, newest first. */
    private fun TestScope.answerRelay() {
        repeat(8) {
            for (frame in factory.last.frames("REQ")) {
                val parts = CommunityJson.parseToJsonElement(frame).jsonArray
                val sub = parts[1].jsonPrimitive.content
                if (!answered.add(sub)) continue
                parts.drop(2).map { it.jsonObject }.flatMap { filter ->
                    (roomEvents() + stored).filter { matches(filter, it) }
                        .sortedWith(compareByDescending<CommunityEvent> { it.createdAt }.thenBy { it.id })
                        .take(filter["limit"]?.jsonPrimitive?.int ?: Int.MAX_VALUE)
                }.distinctBy { it.id }.forEach { factory.last.listener.onMessage("""["EVENT","$sub",${it.toJson()}]""") }
                factory.last.listener.onMessage("""["EOSE","$sub"]""")
            }
            runCurrent()
        }
    }

    private fun TestScope.newClient(cache: CommunityCache?, http: CommunityHttp = PreviewHttp()): Pair<CommunityClient, CoroutineScope> {
        val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        val client = CommunityClient(CommunityEndpoint("community.example"), factory, http, signer, { true }, { now }, scope, cache = cache)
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

    private fun liveSubscription(): String = factory.last.frames("REQ").last { "\"kinds\":[9,40002,45001,45003,5,9005]" in it }
        .let { CommunityJson.parseToJsonElement(it).jsonArray[1].jsonPrimitive.content }

    /** The lookups of DMs' newest messages sent so far: each REQ's filters. */
    private fun lookups(): List<List<JsonObject>> = factory.last.frames("REQ").map { CommunityJson.parseToJsonElement(it).jsonArray }
        .map { parts -> parts.drop(2).map { it.jsonObject } }
        .filter { filters -> filters.all { it["limit"]?.jsonPrimitive?.int == 1 && it["authors"] == null && it["#h"] != null && it["kinds"].toString() == "[9,40002]" } }

    @Test
    fun theCachedLines_areThere_whenTheCachedListFirstShowsItsDms_offline() = runTest {
        val cache = MemoryCache().apply {
            put(CacheView.ROOMS, *roomEvents().toTypedArray())
            put(CacheView.dmLast(DM_A), message(1, DM_A, now - 60, "from its own entry"))
            // Never had its own entry: its view's newest message.
            put(CacheView.stream(DM_B), message(2, DM_B, now - 900), message(3, DM_B, now - 600, "newest in the view"))
        }
        val (client, scope) = newClient(cache, PreviewHttp(silent = true))
        val seen = mutableListOf<Map<String, DmPreview>>()
        // Told at the moment the list changes, not later: the lines must be set before the rows.
        val watch = scope.launch(Dispatchers.Unconfined) { client.rooms.collect { r -> if (r.rooms.isNotEmpty()) seen += client.dmLastMessages.value } }
        runCurrent()
        client.start()
        runCurrent()
        val first = seen.first()
        assertEquals("from its own entry", first[DM_A]?.text)
        assertEquals("newest in the view", first[DM_B]?.text)
        assertEquals(0, cache.replaces, "what came from the cache is not written back")
        watch.cancel()
        client.stop()
        scope.cancel()
    }

    @Test
    fun someoneWritesInATheninB_bothLinesFollowLive_andTheCacheKeepsThem() = runTest {
        val cache = MemoryCache()
        val (client, scope) = newClient(cache)
        client.start()
        runCurrent()
        signIn()
        val live = liveSubscription()
        factory.last.listener.onMessage("""["EVENT","$live",${message(10, DM_A, now + 5, "first").toJson()}]""")
        factory.last.listener.onMessage("""["EVENT","$live",${message(11, DM_B, now + 9, "**then** here").toJson()}]""")
        runCurrent()
        val lines = client.dmLastMessages.value
        assertEquals("first", lines[DM_A]?.text)
        assertEquals("then here", lines[DM_B]?.text)
        assertTrue(lines.getValue(DM_B).createdAt > lines.getValue(DM_A).createdAt)
        // The user's own answer is the line too.
        factory.last.listener.onMessage("""["EVENT","$live",${message(12, DM_A, now + 12, "mine", by = me).toJson()}]""")
        runCurrent()
        assertEquals(me, client.dmLastMessages.value[DM_A]?.author)
        assertEquals(setOf(id(12)), cache.ids(CacheView.dmLast(DM_A)))
        assertEquals(setOf(id(11)), cache.ids(CacheView.dmLast(DM_B)))
        client.stop()
        scope.cancel()
    }

    @Test
    fun aDeletionSeenLive_staysInTheCache_soTheNextStartShowsNoText() = runTest {
        val cache = MemoryCache()
        val (client, scope) = newClient(cache)
        client.start()
        runCurrent()
        signIn()
        val live = liveSubscription()
        factory.last.listener.onMessage("""["EVENT","$live",${message(20, DM_A, now + 5, "regret").toJson()}]""")
        val deletion = CommunityTestEvents.event(CommunityKinds.DELETION, listOf(listOf("h", DM_A), listOf("e", id(20))), createdAt = now + 6, id = id(21))
        factory.last.listener.onMessage("""["EVENT","$live",${deletion.toJson()}]""")
        runCurrent()
        assertTrue(client.dmLastMessages.value.getValue(DM_A).deleted)
        client.stop()
        scope.cancel()

        // The next start, offline, from what the cache kept (the room list included).
        cache.put(CacheView.ROOMS, *roomEvents().toTypedArray())
        val (again, scope2) = newClient(cache, PreviewHttp(silent = true))
        again.start()
        runCurrent()
        val line = again.dmLastMessages.value.getValue(DM_A)
        assertTrue(line.deleted)
        assertEquals("", line.text)
        again.stop()
        scope2.cancel()
    }

    @Test
    fun afterSigningIn_oneRequestAsksForTheNewestMessageOfUpToTenDms_andTheCacheKeepsTheAnswers() = runTest {
        (3..12).forEach { n -> dms += "22222222-0000-4000-8000-0000000000%02d".format(n) }
        stored += message(30, DM_A, now - 300, "older")
        stored += message(31, DM_A, now - 200, "newest in A")
        stored += message(32, DM_B, now - 100, "newest in B", by = me)
        val cache = MemoryCache()
        val (client, scope) = newClient(cache)
        client.start()
        runCurrent()
        signIn()
        val asked = lookups()
        assertEquals(1, asked.size, "one request")
        assertEquals(MAX_FILTERS_PER_REQ, asked.single().size, "ten of the twelve DMs, one filter each")
        assertEquals("newest in A", client.dmLastMessages.value[DM_A]?.text)
        assertEquals(me, client.dmLastMessages.value[DM_B]?.author)
        runCurrent()
        assertEquals(setOf(id(31)), cache.ids(CacheView.dmLast(DM_A)))

        // Loading the list again in the same sign-in asks only for the two left, not again for the ten.
        scope.launch { client.refreshRooms() }
        runCurrent()
        answerRelay()
        assertEquals(listOf(MAX_FILTERS_PER_REQ, 2), lookups().map { it.size })
        client.stop()
        scope.cancel()
    }

    @Test
    fun anOpenDm_givesTheListItsNewestMessage_withItsEdit() = runTest {
        val http = PreviewHttp()
        val (client, scope) = newClient(MemoryCache(), http)
        client.start()
        runCurrent()
        signIn()
        val job = scope.launch { client.streamTimeline(DM_A).collect {} }
        runCurrent()
        answerRelay()
        val edit = CommunityTestEvents.event(
            CommunityKinds.STREAM_MESSAGE_EDIT, listOf(listOf("h", DM_A), listOf("e", id(40))), "edited words", createdAt = now - 30, id = id(41),
        )
        val bounds = CommunityTestEvents.event(
            CommunityKinds.WINDOW_BOUNDS, listOf(listOf("d", "$DM_A:head"), listOf("h", DM_A)), """{"has_more":false,"next_cursor":null}""",
            pubkey = RELAY, id = id(42),
        )
        http.page.complete(listOf(message(40, DM_A, now - 60, "first words"), edit, bounds))
        runCurrent()
        assertEquals("edited words", client.dmLastMessages.value[DM_A]?.text)
        job.cancel()
        client.stop()
        scope.cancel()
    }

    private fun bounds(n: Int, dm: String) = CommunityTestEvents.event(
        CommunityKinds.WINDOW_BOUNDS, listOf(listOf("d", "$dm:head"), listOf("h", dm)), """{"has_more":false,"next_cursor":null}""",
        pubkey = RELAY, id = id(n),
    )

    @Test
    fun aDmsOwnEntry_winsOverItsTimelineView_whichMayHoldAMessageDeletedSince() = runTest {
        val cache = MemoryCache().apply {
            put(CacheView.ROOMS, *roomEvents().toTypedArray())
            // The view kept what it held when the DM was last open; the entry was corrected since.
            put(CacheView.stream(DM_A), message(1, DM_A, now - 900, "still there"), message(2, DM_A, now - 60, "deleted since"))
            put(CacheView.dmLast(DM_A), message(1, DM_A, now - 900, "still there"))
        }
        val (client, scope) = newClient(cache, PreviewHttp(silent = true))
        client.start()
        runCurrent()
        assertEquals("still there", client.dmLastMessages.value[DM_A]?.text)
        client.stop()
        scope.cancel()
    }

    @Test
    fun openingADm_takesItsLineFromTheRelaysPage_notFromWhatTheCacheShowedFirst() = runTest {
        val cache = MemoryCache().apply {
            put(CacheView.ROOMS, *roomEvents().toTypedArray())
            put(CacheView.stream(DM_A), message(1, DM_A, now - 900, "still there"), message(2, DM_A, now - 60, "deleted since"))
            put(CacheView.dmLast(DM_A), message(1, DM_A, now - 900, "still there"))
        }
        stored += message(1, DM_A, now - 900, "still there")
        val http = PreviewHttp()
        val (client, scope) = newClient(cache, http)
        client.start()
        runCurrent()
        signIn()
        val views = mutableListOf<StreamTimeline>()
        val job = scope.launch { client.streamTimeline(DM_A).collect { views += it } }
        runCurrent()
        answerRelay()
        runCurrent()
        // The cache's view is on screen, the deleted message in it; the list's line stays.
        assertTrue(views.isNotEmpty() && views.last().loading && views.last().messages.any { it.id == id(2) })
        assertEquals("still there", client.dmLastMessages.value[DM_A]?.text)
        assertEquals(setOf(id(1)), cache.ids(CacheView.dmLast(DM_A)))
        // The relay's page, without it: the line is its newest message.
        http.page.complete(listOf(message(1, DM_A, now - 900, "still there"), bounds(43, DM_A)))
        runCurrent()
        assertEquals("still there", client.dmLastMessages.value[DM_A]?.text)
        assertEquals(setOf(id(1)), cache.ids(CacheView.dmLast(DM_A)))
        job.cancel()
        client.stop()
        scope.cancel()
    }

    @Test
    fun aLookupWithoutAnyMessage_keepsTheLinesAndTheCache_andIsAskedAgain() = runTest {
        val cache = MemoryCache().apply {
            put(CacheView.ROOMS, *roomEvents().toTypedArray())
            put(CacheView.dmLast(DM_A), message(1, DM_A, now - 900, "kept"))
        }
        // The relay holds nothing it answers with: how a failed history query ends too (a bare EOSE).
        val (client, scope) = newClient(cache)
        client.start()
        runCurrent()
        signIn()
        assertEquals(listOf(2), lookups().map { it.size })
        runCurrent()
        assertEquals("kept", client.dmLastMessages.value[DM_A]?.text)
        assertEquals(setOf(id(1)), cache.ids(CacheView.dmLast(DM_A)), "the cache entry stays")
        // The next list load asks again for both.
        scope.launch { client.refreshRooms() }
        runCurrent()
        answerRelay()
        assertEquals(listOf(2, 2), lookups().map { it.size })
        assertEquals("kept", client.dmLastMessages.value[DM_A]?.text)
        client.stop()
        scope.cancel()
    }

    private companion object {
        const val DM_A = "22222222-0000-4000-8000-0000000000a1"
        const val DM_B = "22222222-0000-4000-8000-0000000000b2"
    }
}
