package com.cruxcoach.communityclient

import com.cruxcoach.communityclient.CommunityTestEvents.ALICE
import com.cruxcoach.communityclient.CommunityTestEvents.BOB
import com.cruxcoach.communityclient.CommunityTestEvents.RELAY
import com.cruxcoach.communityclient.CommunityTestEvents.id
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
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

/** Answers the relay info with the relay's key and every HTTP query with nothing. */
private class QuietHttp : CommunityHttp {
    override suspend fun get(url: String, headers: Map<String, String>) = HttpResult(200, """{"self":"$RELAY"}""")
    override suspend fun post(url: String, body: String, headers: Map<String, String>) = HttpResult(200, "[]")
}

/**
 * The forum's topic pages and a thread's older replies over a fake relay that pages like Buzz
 * (newest first, then the lower id; `until` + `before_id` for the next page): no topic or reply is
 * skipped or doubled at a page edge inside one second, the end of the list is seen, and a forum
 * brings the comments of its topics and the topics its fresh comments answer.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ForumAndThreadPagingTest {
    private val now = 1_800_000_000L
    private val factory = FakeSocketFactory()
    private val signer = FakeSigner(BOB)
    private val answered = HashSet<String>()
    private val events = mutableListOf<CommunityEvent>()
    private val filters = mutableListOf<JsonObject>()

    /** Requests the fake relay refuses with CLOSED, as it would on a database error. */
    private var refuse: (JsonObject) -> Boolean = { false }

    private fun topic(n: Int, at: Long) = CommunityTestEvents.event(
        CommunityKinds.FORUM_POST, listOf(listOf("h", FORUM)), "Topic $n\n\nbody", pubkey = ALICE, createdAt = at, id = id(n),
    )

    private fun comment(n: Int, topic: Int, at: Long, author: String = ALICE) = CommunityTestEvents.event(
        CommunityKinds.FORUM_COMMENT, listOf(listOf("h", FORUM), listOf("e", id(topic), "", "reply")), "c$n", pubkey = author, createdAt = at, id = id(n),
    )

    private fun reply(n: Int, at: Long) = CommunityTestEvents.event(
        CommunityKinds.STREAM_MESSAGE, listOf(listOf("h", ROOM), listOf("e", id(ROOT), "", "reply")), "r$n", pubkey = ALICE, createdAt = at, id = id(n),
    )

    private fun deletion(n: Int, target: Int) = CommunityTestEvents.event(
        CommunityKinds.DELETION, listOf(listOf("h", FORUM), listOf("e", id(target))), pubkey = ALICE, createdAt = now, id = id(n),
    )

    /** What the fake relay holds for [filter], in Buzz's order and with its composite cursor. */
    private fun stored(filter: JsonObject): List<CommunityEvent> {
        fun list(key: String) = filter[key]?.jsonArray?.map { it.jsonPrimitive.content }
        val kinds = filter["kinds"]?.jsonArray?.map { it.jsonPrimitive.int }.orEmpty().toSet()
        val ids = list("ids")
        val h = list("#h")
        val e = list("#e")
        val until = filter["until"]?.jsonPrimitive?.long
        val beforeId = filter["before_id"]?.jsonPrimitive?.content
        val since = filter["since"]?.jsonPrimitive?.long
        val limit = filter["limit"]?.jsonPrimitive?.int ?: Int.MAX_VALUE
        return events.asSequence()
            .filter { it.kind in kinds && (ids == null || it.id in ids) && (h == null || it.channelId in h) }
            .filter { ev -> e == null || ev.tagValues("e").any { it in e } }
            .filter { since == null || it.createdAt >= since }
            .filter { until == null || it.createdAt < until || (it.createdAt == until && (beforeId == null || it.id > beforeId)) }
            .sortedWith(compareByDescending<CommunityEvent> { it.createdAt }.thenBy { it.id })
            .take(limit)
            .toList()
    }

    /** Answers every request not answered yet, until no new one comes. */
    private fun TestScope.answerRelay() {
        repeat(12) {
            for (frame in factory.last.frames("REQ")) {
                val parts = CommunityJson.parseToJsonElement(frame).jsonArray
                val sub = parts[1].jsonPrimitive.content
                if (!answered.add(sub)) continue
                val filter = parts[2].jsonObject
                filters += filter
                if (refuse(filter)) {
                    factory.last.listener.onMessage("""["CLOSED","$sub","error: database error"]""")
                    continue
                }
                stored(filter).forEach { factory.last.listener.onMessage("""["EVENT","$sub",${it.toJson()}]""") }
                factory.last.listener.onMessage("""["EOSE","$sub"]""")
            }
            runCurrent()
        }
    }

    /** Sends [event] live on the open subscription whose filter has [kind] and no `#e`. */
    private fun TestScope.live(kind: Int, event: CommunityEvent) {
        events += event
        val sub = factory.last.frames("REQ").map { CommunityJson.parseToJsonElement(it).jsonArray }.last { parts ->
            val filter = parts[2].jsonObject
            filter["kinds"]?.jsonArray?.map { it.jsonPrimitive.int }?.contains(kind) == true && "#e" !in filter && "ids" !in filter && "until" !in filter
        }[1].jsonPrimitive.content
        factory.last.listener.onMessage("""["EVENT","$sub",${event.toJson()}]""")
        runCurrent()
        answerRelay()
    }

    private fun TestScope.startedClient(): Pair<CommunityClient, CoroutineScope> {
        val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        val client = CommunityClient(CommunityEndpoint("community.example"), factory, QuietHttp(), signer, { true }, { now }, scope)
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

    private fun topicPages() = filters.filter { f -> f["kinds"]?.jsonArray?.map { it.jsonPrimitive.int } == listOf(CommunityKinds.FORUM_POST) && "ids" !in f }

    @Test
    fun forum_pagesOlderTopics_acrossOneSecond_untilTheEnd() = runTest {
        // Seven topics; 4, 5 and 6 share one second, so a page edge falls inside it.
        events += listOf(topic(1, now - 700), topic(2, now - 600), topic(3, now - 500), topic(4, now - 400), topic(5, now - 400), topic(6, now - 400), topic(7, now - 100))
        val (client, scope) = startedClient()
        val older = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
        var view = ForumView()
        val job = scope.launch { client.forum(FORUM, pageSize = 3, older = older).collect { view = it } }
        runCurrent()
        answerRelay()
        assertEquals(listOf(id(7), id(4), id(5)), view.posts.map { it.id })
        assertTrue(view.hasMore)
        assertFalse(view.loading)
        assertEquals(now - 400, view.pagedThrough)

        older.tryEmit(Unit)
        runCurrent()
        answerRelay()
        // The cursor is the oldest topic with the highest id in that second.
        val second = topicPages().last()
        assertEquals(now - 400, second["until"]?.jsonPrimitive?.long)
        assertEquals(id(5), second["before_id"]?.jsonPrimitive?.content)
        assertEquals(listOf(7, 4, 5, 6, 3, 2).map(::id), view.posts.map { it.id })
        assertTrue(view.hasMore, "a full page may have more behind it")
        assertEquals(now - 600, view.pagedThrough)

        older.tryEmit(Unit)
        runCurrent()
        answerRelay()
        assertEquals(listOf(7, 4, 5, 6, 3, 2, 1).map(::id), view.posts.map { it.id })
        assertFalse(view.hasMore, "a short page is the end")
        assertNull(view.pagedThrough, "every topic paged")

        // At the end, another request asks the relay nothing.
        val pages = topicPages().size
        older.tryEmit(Unit)
        runCurrent()
        answerRelay()
        assertEquals(pages, topicPages().size)
        job.cancel()
        client.stop()
        scope.cancel()
    }

    @Test
    fun aForumTheRelayEnded_opensAgainByItself_andTheErrorGoes() = runTest {
        events += listOf(topic(1, now - 700), topic(2, now - 600))
        val (client, scope) = startedClient()
        refuse = { f -> f["kinds"]?.jsonArray?.map { it.jsonPrimitive.int } == listOf(CommunityKinds.FORUM_POST) }
        var view = ForumView()
        val job = scope.launch { client.forum(FORUM, pageSize = 3).collect { view = it } }
        runCurrent()
        answerRelay()
        assertTrue(view.error.orEmpty().contains("database error"), "${view.error}")
        assertTrue(view.posts.isEmpty())

        refuse = { false }
        advanceTimeBy(6_251)
        runCurrent()
        answerRelay()
        assertEquals(listOf(id(2), id(1)), view.posts.map { it.id })
        assertNull(view.error)
        // Live again too.
        live(CommunityKinds.FORUM_POST, topic(3, now))
        assertEquals(id(3), view.posts.first().id)
        job.cancel()
        client.stop()
        scope.cancel()
    }

    @Test
    fun forum_bringsComments_ofOlderPages_andTopicsTheirFreshCommentsAnswer() = runTest {
        events += listOf(topic(1, now - 900), topic(2, now - 800), topic(3, now - 700), topic(4, now - 600))
        // A fresh comment on topic 1, which is not on the first page, and one on topic 4.
        events += listOf(comment(101, 1, now - 50, BOB), comment(102, 4, now - 300))
        val (client, scope) = startedClient()
        val older = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
        var view = ForumView()
        val job = scope.launch { client.forum(FORUM, pageSize = 2, older = older).collect { view = it } }
        runCurrent()
        answerRelay()
        // Topic 1 was looked up by id: its comment is the newest activity.
        assertEquals(setOf(id(4), id(3), id(1)), view.posts.map { it.id }.toSet())
        assertEquals(now - 700, view.pagedThrough, "topic 1 lies past the pages")
        assertEquals(listOf(ForumComment(id(101), BOB, now - 50)), view.comments[id(1)])
        assertEquals(1, view.commentCounts[id(4)])
        assertEquals(now - 50, view.newestAt)

        // Topic 2's comment is older than what the forum loaded first: its page brings it.
        events += comment(103, 2, now - 790)
        older.tryEmit(Unit)
        runCurrent()
        answerRelay()
        assertEquals(listOf(id(4), id(3), id(2), id(1)), view.posts.map { it.id })
        assertEquals(1, view.commentCounts[id(2)])
        assertTrue(filters.any { f -> f["#e"]?.jsonArray?.map { it.jsonPrimitive.content }?.toSet() == setOf(id(2), id(1)) })

        // A live comment counts at once; a deleted topic and a deleted comment leave the list.
        live(CommunityKinds.FORUM_COMMENT, comment(104, 3, now - 10))
        assertEquals(listOf(ForumComment(id(104), ALICE, now - 10)), view.comments[id(3)])
        live(CommunityKinds.DELETION, deletion(201, 4))
        live(CommunityKinds.DELETION, deletion(202, 104))
        assertFalse(view.posts.any { it.id == id(4) })
        assertNull(view.comments[id(3)])
        job.cancel()
        client.stop()
        scope.cancel()
    }

    @Test
    fun forum_aFailedOlderPage_waitsForTheNextRequest_andAFailedLookupIsAskedAgain() = runTest {
        events += (1..6).map { topic(it, now - 1_000 + it * 100L) }
        events += comment(101, 1, now - 50, BOB)
        // The relay refuses the lookup of topic 1 by id and the next page of topics.
        refuse = { f -> "ids" in f || "until" in f }
        val (client, scope) = startedClient()
        val older = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
        var view = ForumView()
        val job = scope.launch { client.forum(FORUM, pageSize = 2, older = older).collect { view = it } }
        runCurrent()
        answerRelay()
        assertEquals(listOf(id(6), id(5)), view.posts.map { it.id })

        older.tryEmit(Unit)
        runCurrent()
        answerRelay()
        assertFalse(view.loadingOlder)
        assertTrue(view.olderError.orEmpty().contains("database error"), "the page failed: ${view.olderError}")
        assertNull(view.error, "the list itself is fine")
        assertTrue(view.hasMore)

        // The next request (the user's "Retry") clears the failure and loads the page.
        refuse = { false }
        older.tryEmit(Unit)
        runCurrent()
        answerRelay()
        assertNull(view.olderError)
        assertEquals(listOf(6, 5, 4, 3).map(::id), view.posts.map { it.id })
        // Topic 1's lookup failed, but was not given up: the next comment asks for it again.
        live(CommunityKinds.FORUM_COMMENT, comment(102, 1, now - 20))
        assertEquals(listOf(6, 5, 4, 3, 1).map(::id), view.posts.map { it.id })
        assertEquals(2, view.commentCounts[id(1)])
        job.cancel()
        client.stop()
        scope.cancel()
    }

    @Test
    fun thread_pagesOlderReplies_untilTheEnd() = runTest {
        val root = CommunityTestEvents.event(CommunityKinds.STREAM_MESSAGE, listOf(listOf("h", ROOM)), "head", pubkey = ALICE, createdAt = now - 1_000, id = id(ROOT))
        events += root
        events += listOf(reply(1, now - 600), reply(2, now - 500), reply(3, now - 500), reply(4, now - 400), reply(5, now - 300), reply(6, now - 200))
        val (client, scope) = startedClient()
        val older = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
        var view = ThreadView()
        val job = scope.launch { client.thread(ROOM, id(ROOT), older, pageSize = 3, olderPageSize = 2).collect { view = it } }
        runCurrent()
        answerRelay()
        assertEquals(id(ROOT), view.root?.id)
        assertEquals(listOf(4, 5, 6).map(::id), view.replies.map { it.id })
        assertTrue(view.hasOlder)

        older.tryEmit(Unit)
        runCurrent()
        answerRelay()
        assertEquals(listOf(2, 3, 4, 5, 6).map(::id), view.replies.map { it.id })
        assertTrue(view.hasOlder)

        older.tryEmit(Unit)
        runCurrent()
        answerRelay()
        assertEquals((1..6).map(::id), view.replies.map { it.id })
        assertFalse(view.hasOlder, "a short page is the end")
        job.cancel()
        client.stop()
        scope.cancel()
    }

    private companion object {
        const val FORUM = "1f2e3d4c-0000-4000-8000-000000000001"
        const val ROOM = "11111111-0000-4000-8000-000000000003"
        const val ROOT = 900
    }
}
