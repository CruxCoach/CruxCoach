package com.cruxcoach.communityclient

import com.cruxcoach.communityclient.CommunityTestEvents.CHANNEL
import com.cruxcoach.communityclient.CommunityTestEvents.RELAY
import com.cruxcoach.communityclient.CommunityTestEvents.id
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.Collections
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Where the community's work runs (device test: screens froze when a room opened). A query's
 * answer is read and its signatures checked on the API's work dispatcher, not on the thread that
 * asked; a client's API uses its scope's dispatcher; a room's rows made [offMainThread] reach a
 * collector on a stand-in main thread in order, and nothing of their making runs there. Real
 * threads, invented events, no network.
 */
class CommunityWorkThreadTest {
    private val now = 1_760_100_000L
    private val endpoint = CommunityEndpoint("community.example")
    private val main = Executors.newSingleThreadExecutor { Thread(it, MAIN).apply { isDaemon = true } }.asCoroutineDispatcher()

    /** Every event counts as signed; the thread that checked it is noted. */
    private val checkedOn = ConcurrentLinkedQueue<String>()
    private val verifier = EventVerifier { checkedOn += thread(); true }

    private val page = (1..5).map { message(it, now - 100 + it) } + CommunityTestEvents.windowBounds(hasMore = false, next = null)

    @AfterTest
    fun closeMain() = main.close()

    @Test
    fun aQuerysAnswer_isCheckedOnTheWorkThread_notWhereItWasAskedFor() = runBlocking {
        val http = PageHttp(page)
        val api = CommunityApi(endpoint, http, FakeSigner(), verifier, { now })
        val (events, window) = withContext(main) {
            api.query(listOf(CommunityFilters.streamHistory(CHANNEL))) to api.channelWindow(CHANNEL, null, 50, RELAY)
        }
        assertEquals(6, events.size)
        assertEquals((1..5).map { id(it) }, window.rows.map { it.id })
        assertFalse(window.bounds.hasMore)
        assertTrue(checkedOn.isNotEmpty())
        assertFalse(MAIN in checkedOn, "signatures were checked on the asking thread")
        // The request itself is the transport's (the app's moves it to IO): here it ran where it was asked for.
        assertEquals(setOf(MAIN), http.postedOn.toSet())
    }

    @Test
    fun aClientsApi_checksOnTheClientsOwnThreads() = runBlocking {
        val own = Executors.newSingleThreadExecutor { Thread(it, "client-scope").apply { isDaemon = true } }.asCoroutineDispatcher()
        val scope = CoroutineScope(SupervisorJob() + own)
        try {
            val client = CommunityClient(endpoint, ThreadedRelay(), PageHttp(page), FakeSigner(), verifier, { now }, scope)
            withContext(main) { client.api.query(listOf(CommunityFilters.streamHistory(CHANNEL))) }
            assertEquals(setOf("client-scope"), checkedOn.toSet())
        } finally {
            scope.cancel()
            own.close()
        }
    }

    @Test
    fun aRoomsRows_madeOffMain_reachTheMainThreadInOrder() = runBlocking {
        val relay = ThreadedRelay()
        val http = PageHttp(page)
        // As in the app: the client on its own background scope, the screen collecting on main.
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val seen = Collections.synchronizedList(mutableListOf<List<String>>())
        val collectedOn = ConcurrentLinkedQueue<String>()
        try {
            val client = CommunityClient(endpoint, relay, http, FakeSigner(), verifier, { now }, scope)
            client.start()
            val screen = launch(main) {
                client.streamTimeline(CHANNEL).offMainThread().collect { state ->
                    collectedOn += thread()
                    seen += state.messages.map { it.id }
                }
            }
            withTimeout(30_000) { while (seen.lastOrNull()?.size != 5) delay(10) }
            val live = withTimeout(30_000) { relay.live.await() }
            (6..30).forEach { relay.push(live, message(it, now + it)) }
            withTimeout(30_000) { while (seen.lastOrNull()?.size != 30) delay(10) }
            screen.cancelAndJoin()

            assertEquals((1..30).map { id(it) }, seen.last())
            seen.zipWithNext().forEach { (before, after) -> assertEquals(before, after.take(before.size), "a later state keeps an earlier one's rows, in order") }
            assertEquals(setOf(MAIN), collectedOn.toSet())
            assertTrue(http.postedOn.isNotEmpty())
            assertFalse(MAIN in http.postedOn, "the first page was asked for on the main thread")
            assertFalse(MAIN in checkedOn, "signatures were checked on the main thread")
        } finally {
            scope.cancel()
        }
    }

    private fun message(n: Int, at: Long) =
        CommunityTestEvents.event(CommunityKinds.STREAM_MESSAGE, listOf(listOf("h", CHANNEL)), "m$n", createdAt = at, id = id(n))

    /** The relay's info and, for every query about the room, [page]; the thread of each such query is noted. */
    private class PageHttp(private val page: List<CommunityEvent>) : CommunityHttp {
        val postedOn = ConcurrentLinkedQueue<String>()

        override suspend fun get(url: String, headers: Map<String, String>): HttpResult = HttpResult(200, """{"self":"$RELAY"}""")

        override suspend fun post(url: String, body: String, headers: Map<String, String>): HttpResult {
            if (CHANNEL !in body) return HttpResult(200, "[]")
            postedOn += thread()
            return HttpResult(200, page.joinToString(",", "[", "]") { it.toJson() })
        }
    }

    /**
     * A relay safe to use from any thread: lets the key in, ends every REQ at once (EOSE) and
     * hands out the id of the room's live subscription, to [push] events into.
     */
    private class ThreadedRelay : CommunitySocketFactory {
        val live = CompletableDeferred<String>()

        @Volatile
        private var listener: CommunitySocketListener? = null

        override fun open(url: String, listener: CommunitySocketListener): CommunitySocket {
            this.listener = listener
            listener.onOpen()
            listener.onMessage("""["AUTH","challenge"]""")
            return object : CommunitySocket {
                override fun send(text: String): Boolean {
                    val frame = CommunityJson.parseToJsonElement(text).jsonArray
                    when (frame[0].jsonPrimitive.content) {
                        "AUTH" -> listener.onMessage("""["OK","${frame[1].jsonObject.getValue("id").jsonPrimitive.content}",true,""]""")
                        "REQ" -> {
                            val sub = frame[1].jsonPrimitive.content
                            if (frame.drop(2).any { roomLive(it.jsonObject) }) live.complete(sub)
                            listener.onMessage("""["EOSE","$sub"]""")
                        }
                    }
                    return true
                }

                override fun close() = Unit
            }
        }

        fun push(sub: String, event: CommunityEvent) = checkNotNull(listener).onMessage("""["EVENT","$sub",${event.toJson()}]""")

        private fun roomLive(filter: JsonObject) = "since" in filter &&
            filter["#h"]?.jsonArray?.any { it.jsonPrimitive.content == CHANNEL } == true &&
            filter["kinds"]?.jsonArray?.any { it.jsonPrimitive.int == CommunityKinds.STREAM_MESSAGE } == true
    }

    private companion object {
        const val MAIN = "stand-in-main"

        /** The current thread's name, without the coroutine the debug mode of the tests appends (" @coroutine#12"). */
        fun thread(): String = Thread.currentThread().name.substringBefore(" @")
    }
}
