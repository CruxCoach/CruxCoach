package com.cruxcoach.android.communityclient

import androidx.lifecycle.SavedStateHandle
import com.cruxcoach.communityclient.CacheView
import com.cruxcoach.communityclient.ChannelType
import com.cruxcoach.communityclient.CommunityCache
import com.cruxcoach.communityclient.CommunityClient
import com.cruxcoach.communityclient.CommunityEndpoint
import com.cruxcoach.communityclient.CommunityEvent
import com.cruxcoach.communityclient.CommunityHttp
import com.cruxcoach.communityclient.CommunitySocket
import com.cruxcoach.communityclient.CommunitySocketFactory
import com.cruxcoach.communityclient.CommunitySocketListener
import com.cruxcoach.communityclient.EventVerifier
import com.cruxcoach.communityclient.HttpResult
import com.cruxcoach.communityclient.NotifyRoom
import com.cruxcoach.communityclient.NotifyState
import com.cruxcoach.communityclient.PhoneNetwork
import com.cruxcoach.communityclient.SessionState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Rule
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The room, forum and thread view models as a room opens, each with a real client whose cache
 * file still opens (on the phone 2 to 3 s on a cold start): the first state has the room's title,
 * chips and composer, no rows and the spinner, before anything of the timeline came; a room list
 * that comes only later fills them in, still before the rows. The view models build their states
 * partly on background threads, so the tests wait for them, and for their end ([ViewModelMainRule]).
 * Invented rooms and words, no network.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CommunityRoomOpeningViewModelTest {
    private val main = StandardTestDispatcher()

    /** Main is [main] until the view models made here have ended, their steps on other threads too. */
    @get:Rule
    val viewModels = ViewModelMainRule(main)

    private val endpoint = CommunityEndpoint("community.example.org")
    private val signer = JvmTestSigner.fromHex("3a1f5c7e9b2d4f6a8c0e1b3d5f7a9c2e4b6d8f0a1c3e5b7d9f2a4c6e8b0d1f3a")
    private val me = signer.pubkey
    private val other = "c2".repeat(32)
    private val relayKey = "aa".repeat(32)
    private val stream = "6d0f3a52-1c7e-4b9a-9f20-3e5a7c1b2d40"
    private val forum = "8f2a5c74-3e9a-4dbc-9a42-5a7c9e3d4f62"

    // The view models count unread messages by the phone's clock: the rows are from minutes ago.
    private val now = System.currentTimeMillis() / 1000

    private fun id(n: Int) = n.toString(16).padStart(64, '0')

    private fun metadata(n: Int, room: String, name: String, type: String) = CommunityEvent(
        id(n), relayKey, now - 86_400, 39000,
        listOf(listOf("d", room), listOf("name", name), listOf("t", type), listOf("public"), listOf("join_role", "member")),
        "", "5a".repeat(64),
    )

    private fun members(n: Int, room: String, type: String) = CommunityEvent(
        id(n), relayKey, now - 86_400, 39002,
        listOf(listOf("d", room), listOf("t", type), listOf("p", me, "", "member"), listOf("p", other, "", "member")),
        "", "5a".repeat(64),
    )

    /** The room list: a stream room and a forum, both with the user in them. */
    private val roomEvents = listOf(
        metadata(1, stream, "Kraftraum", "stream"), members(2, stream, "stream"),
        metadata(3, forum, "Ideen", "forum"), members(4, forum, "forum"),
    )

    private fun message(n: Int, at: Long) =
        CommunityEvent(id(n), other, at, 9, listOf(listOf("h", stream)), "Treffen $n am Fels", "5a".repeat(64))

    /**
     * A cache file that still opens: the room list and the names come once [list] completes, a
     * room's rows once [rows] does. Writes go nowhere.
     */
    private class OpeningCache(private val held: Map<CacheView, List<CommunityEvent>>) : CommunityCache {
        val list = CompletableDeferred<Unit>()
        val rows = CompletableDeferred<Unit>()

        override suspend fun load(view: CacheView): List<CommunityEvent> {
            if (view == CacheView.ROOMS || view == CacheView.PROFILES) list.await() else rows.await()
            return held[view].orEmpty()
        }

        override suspend fun replace(view: CacheView, events: List<CommunityEvent>) = Unit
        override suspend fun add(view: CacheView, events: List<CommunityEvent>, keep: Int) = Unit
        override suspend fun keepRooms(rooms: Set<String>) = Unit
    }

    /** A connection that never opens. */
    private val noSocket = CommunitySocketFactory { _, _ ->
        object : CommunitySocket {
            override fun send(text: String) = false
            override fun close() = Unit
        }
    }

    /** HTTP that never answers. */
    private val noHttp = object : CommunityHttp {
        override suspend fun get(url: String, headers: Map<String, String>): HttpResult = awaitCancellation()
        override suspend fun post(url: String, body: String, headers: Map<String, String>): HttpResult = awaitCancellation()
    }

    private fun TestScope.client(cache: CommunityCache, sockets: CommunitySocketFactory = noSocket, http: CommunityHttp = noHttp) = CommunityClient(
        endpoint = endpoint,
        socketFactory = sockets,
        http = http,
        signer = signer,
        verifier = EventVerifier { true },
        clock = { now },
        scope = backgroundScope,
        cache = cache,
    ).also {
        it.start()
        runCurrent()
    }

    /** The holder as the view models use it: this client, no media, places or drafts, the choices in [prefs]; [known]: the names the background check keeps. */
    private fun holder(
        client: CommunityClient,
        known: Map<String, String> = emptyMap(),
        prefs: MutableStateFlow<RoomPrefs> = MutableStateFlow(RoomPrefs()),
    ): CommunityRoomHost = object : CommunityRoomHost {
        override fun client() = client
        override fun knownRoomName(channelId: String) = known[channelId]
        override fun media(): CommunityMediaStore? = null
        override fun placesOf(running: CommunityClient?): TimelinePlaces? = null
        override fun draftsOf(running: CommunityClient?): CommunityDrafts? = null
        override val setup = MutableStateFlow(CommunitySetup(enabled = true, joined = endpoint, pubkey = me))
        override val roomPrefs = prefs
        override fun roomPrefsFor(setup: CommunitySetup) = RoomPrefs()
        override fun roomOpened(channelId: String) = Unit
        override fun roomOnScreen(channelId: String, shown: Boolean) = Unit
        override fun setNotifyLevel(channelId: String, level: RoomNotifyLevel) = Unit
        override fun setThreadFollowed(rootId: String, follow: Boolean, mine: Boolean) = Unit
        override fun setHidden(pubkey: String, on: Boolean) = Unit
        override fun handTopicMark(rootId: String, mark: Long) = Unit
        override fun takeTopicMark(rootId: String): Long? = null
    }

    private fun roomRoute(channelId: String, type: String) = SavedStateHandle(mapOf("channelId" to channelId, "type" to type))

    private fun threadRoute(root: String) = SavedStateHandle(mapOf("channelId" to stream, "type" to "stream", "rootId" to root))

    /** Runs the test's dispatcher until [done], while the view model's background steps (other threads) work; at most 5 s. */
    private fun TestScope.until(what: String, done: () -> Boolean) {
        val end = System.nanoTime() + 5_000_000_000L
        while (true) {
            runCurrent()
            if (done()) return
            assertTrue(System.nanoTime() < end, "not reached: $what")
            Thread.sleep(2)
        }
    }

    /** Lets the view model's background steps run for a while, as when nothing more comes. */
    private fun TestScope.settle() {
        repeat(50) {
            runCurrent()
            Thread.sleep(2)
        }
        runCurrent()
    }

    private fun TestScope.shown(vm: CommunityRoomViewModel) = backgroundScope.launch { vm.state.collect {} }

    @Test
    fun aRoomWhoseListIsKnown_opensWithItsTitleAndChips_andTheSpinner_beforeAnyRowCame() = runTest(main) {
        val cache = OpeningCache(mapOf(CacheView.ROOMS to roomEvents, CacheView.stream(stream) to listOf(message(10, now - 600))))
        val c = client(cache)
        cache.list.complete(Unit)
        runCurrent()
        val vm = viewModels.made(CommunityRoomViewModel(holder(c), roomRoute(stream, "stream")))

        // The first state, before the screen even collects: the room from the list, no rows yet.
        val first = vm.state.value
        assertEquals("Kraftraum", first.header.name)
        assertEquals(stream, first.room?.channel?.id)
        assertNotNull(first.notifyLevel, "the bell chip of a member")
        assertTrue(first.loading)
        assertTrue(first.items.isEmpty())

        // While the cache file still opens: the same, also from the background.
        shown(vm)
        settle()
        assertEquals("Kraftraum", vm.state.value.header.name)
        assertNotNull(vm.state.value.room)
        assertTrue(vm.state.value.loading && vm.state.value.items.isEmpty())

        // The file opened: the cache's rows, still as loading (the relay has not answered).
        cache.rows.complete(Unit)
        until("the cache's rows") { vm.state.value.items.isNotEmpty() }
        assertTrue(vm.state.value.loading)
        viewModels.end()
    }

    /** Cold, before the client has its room list: the room comes with the list, still before its rows. */
    @Test
    fun aRoomOpenedBeforeTheRoomList_getsItsTitle_whenTheListComes_beforeItsRows() = runTest(main) {
        val cache = OpeningCache(mapOf(CacheView.ROOMS to roomEvents))
        val c = client(cache)
        val vm = viewModels.made(CommunityRoomViewModel(holder(c), roomRoute(stream, "stream")))
        assertNull(vm.state.value.room)
        shown(vm)
        settle()

        cache.list.complete(Unit)
        until("the room from the list") { vm.state.value.room != null }
        val state = vm.state.value
        assertEquals("Kraftraum", state.header.name)
        assertTrue(state.loading, "the spinner: no rows came")
        assertTrue(state.items.isEmpty())
        viewModels.end()
    }

    @Test
    fun aForum_opensWithItsTitle_andTheSpinner_beforeAnyTopicCame() = runTest(main) {
        val cache = OpeningCache(mapOf(CacheView.ROOMS to roomEvents))
        val c = client(cache)
        val vm = viewModels.made(CommunityRoomViewModel(holder(c), roomRoute(forum, "forum")))
        shown(vm)
        settle()
        cache.list.complete(Unit)
        until("the forum from the list") { vm.state.value.room != null }
        val state = vm.state.value
        assertEquals("Ideen", state.header.name)
        assertTrue(state.isForum)
        assertTrue(state.loading)
        assertTrue(state.topics.isEmpty() && state.pendingTopics.isEmpty())
        viewModels.end()
    }

    @Test
    fun aThread_opensWithItsRoom_andTheSpinner_beforeAnyReplyCame() = runTest(main) {
        val cache = OpeningCache(mapOf(CacheView.ROOMS to roomEvents))
        val c = client(cache)
        cache.list.complete(Unit)
        runCurrent()
        val vm = viewModels.made(CommunityThreadViewModel(holder(c), threadRoute(id(50))))

        val first = vm.state.value.timeline
        assertEquals(stream, first.room?.channel?.id, "the composer's room at once")
        assertTrue(first.loading)
        assertTrue(first.items.isEmpty())

        backgroundScope.launch { vm.state.collect {} }
        settle()
        assertNotNull(vm.state.value.timeline.room)
        assertTrue(vm.state.value.timeline.loading && vm.state.value.timeline.items.isEmpty())
        viewModels.end()
    }

    @Test
    fun aThreadOpenedBeforeTheRoomList_getsItsRoom_whenTheListComes_beforeItsReplies() = runTest(main) {
        val cache = OpeningCache(mapOf(CacheView.ROOMS to roomEvents))
        val c = client(cache)
        val vm = viewModels.made(CommunityThreadViewModel(holder(c), threadRoute(id(50))))
        assertNull(vm.state.value.timeline.room)
        backgroundScope.launch { vm.state.collect {} }
        settle()

        cache.list.complete(Unit)
        until("the room from the list") { vm.state.value.timeline.room != null }
        assertTrue(vm.state.value.timeline.loading)
        assertTrue(vm.state.value.timeline.items.isEmpty())
        viewModels.end()
    }

    /**
     * Device round 3b review, D3-1: cold from a notification, before the client has its room list,
     * the room had no title. Now its title is the name the background check keeps; the chips and
     * the composer still wait for the room list.
     */
    @Test
    fun aRoomOpenedBeforeTheRoomList_showsTheNameTheNotificationStateKeeps() = runTest(main) {
        val cache = OpeningCache(mapOf(CacheView.ROOMS to roomEvents))
        val c = client(cache)
        val vm = viewModels.made(CommunityRoomViewModel(holder(c, known = mapOf(stream to "Kraftraum")), roomRoute(stream, "stream")))
        assertEquals("Kraftraum", vm.state.value.header.name)
        assertNull(vm.state.value.room, "chips and composer wait for the room list")
        shown(vm)
        settle()
        assertEquals("Kraftraum", vm.state.value.header.name)
        cache.list.complete(Unit)
        until("the room from the list") { vm.state.value.room != null }
        assertEquals("Kraftraum", vm.state.value.header.name)
        viewModels.end()
    }

    /**
     * Device round 3c, G3c-1: cold from a notification, the rows came one or two frames before the
     * room list, so before the composer and the chips; when those came, the rows moved up by their
     * height. Now the rows wait for the room: the first state with rows has the room as well.
     */
    @Test
    fun rowsThatComeBeforeTheRoomList_waitForTheRoom() = runTest(main) {
        val cache = OpeningCache(mapOf(CacheView.ROOMS to roomEvents, CacheView.stream(stream) to listOf(message(10, now - 600))))
        val c = client(cache)
        val vm = viewModels.made(CommunityRoomViewModel(holder(c, known = mapOf(stream to "Kraftraum")), roomRoute(stream, "stream")))
        shown(vm)
        cache.rows.complete(Unit)
        until("the room's rows came") { !vm.state.value.beforeContent }
        val before = vm.state.value
        assertNull(before.room)
        assertTrue(before.items.isEmpty(), "no rows without the composer")
        assertTrue(before.loading, "the spinner")
        assertEquals("Kraftraum", before.header.name)

        cache.list.complete(Unit)
        until("the room from the list") { vm.state.value.room != null }
        assertTrue(vm.state.value.items.isNotEmpty(), "the rows come with the room")
        viewModels.end()
    }

    /**
     * Review of the device round 3c fix (R-compose-1): a room the cached list lacks (a DM, or a room
     * joined since the list was saved) is in the relay's list only. Its rows wait for that list, so
     * its composer and chips come with them; offline, where no list comes, they show with the cache's.
     */
    @Test
    fun aRoomTheCachedListLacks_waitsForTheRelaysList_andShowsItsRowsOffline() = runTest(main) {
        val cache = OpeningCache(mapOf(CacheView.ROOMS to roomEvents.drop(2), CacheView.stream(stream) to listOf(message(10, now - 600))))
        val c = client(cache)
        val vm = viewModels.made(CommunityRoomViewModel(holder(c), roomRoute(stream, "stream")))
        shown(vm)
        cache.rows.complete(Unit)
        cache.list.complete(Unit)
        until("the room's rows came") { !vm.state.value.beforeContent }
        settle()
        assertTrue(c.rooms.value.rooms.isNotEmpty(), "the cached list came")
        assertTrue(vm.state.value.items.isEmpty(), "no rows while the relay's list may still bring the room")
        assertTrue(vm.state.value.loading, "the spinner")

        c.session.network(PhoneNetwork.None)
        until("the rows, without the room") { vm.state.value.items.isNotEmpty() }
        assertNull(vm.state.value.room)
        viewModels.end()
    }

    /** The same in a thread opened before the room list: no rows without the composer's room. */
    @Test
    fun aThreadsRowsThatComeBeforeTheRoomList_waitForTheRoom() = runTest(main) {
        val root = message(50, now - 600)
        val cache = OpeningCache(mapOf(CacheView.ROOMS to roomEvents, CacheView.thread(stream, root.id) to listOf(root)))
        val c = client(cache)
        val vm = viewModels.made(CommunityThreadViewModel(holder(c), threadRoute(root.id)))
        backgroundScope.launch { vm.state.collect {} }
        cache.rows.complete(Unit)
        until("the thread came") { !vm.state.value.timeline.beforeContent }
        val before = vm.state.value.timeline
        assertNull(before.room)
        assertTrue(before.items.isEmpty(), "no rows without the composer")
        assertTrue(before.loading, "the spinner")

        cache.list.complete(Unit)
        until("the room from the list") { vm.state.value.timeline.room != null }
        assertTrue(vm.state.value.timeline.items.isNotEmpty(), "the rows come with the room")
        viewModels.end()
    }

    @Test
    fun theNotificationState_namesItsRooms_butNoDm() {
        val state = NotifyState(rooms = listOf(NotifyRoom(stream, "Kraftraum"), NotifyRoom("dm-1", "", ChannelType.DM.wire)))
        assertEquals("Kraftraum", roomNameIn(state, stream))
        assertNull(roomNameIn(state, "dm-1"))
        assertNull(roomNameIn(state, forum))
        assertNull(roomNameIn(NotifyState(), stream))
    }

    /**
     * Device round 3b review: the composer stood before anything of the room came, and a message
     * sent then went to the outbox without a row (offline, a room never opened here, for as long as
     * the connection stayed away). Now nothing goes before the room's first content; after it, the
     * message shows at once.
     */
    @Test
    fun beforeTheRoomsFirstContent_nothingIsSent_afterIt_theMessageShows() = runTest(main) {
        val cache = OpeningCache(mapOf(CacheView.ROOMS to roomEvents, CacheView.stream(stream) to listOf(message(10, now - 600))))
        val c = client(cache)
        cache.list.complete(Unit)
        runCurrent()
        val vm = viewModels.made(CommunityRoomViewModel(holder(c), roomRoute(stream, "stream")))
        assertTrue(vm.state.value.beforeContent)
        shown(vm)
        settle()
        assertTrue(vm.state.value.beforeContent)
        assertFalse(vm.send("Ich komme um acht", emptyList()), "the text stays in the composer")
        assertTrue(c.outbox.items.value.isEmpty())

        cache.rows.complete(Unit)
        until("the cache's rows") { !vm.state.value.beforeContent }
        assertTrue(vm.send("Ich komme um acht", emptyList()))
        until("the own message as a row") { vm.state.value.items.any { it is TimelineItem.Outgoing } }
        viewModels.end()
    }

    /**
     * Device round 3d, G3d-2: warm from the list into a room with a draft, Send stayed grey for the
     * first frames, until the cache's rows were in. Signed in, the room takes a send from its first
     * state: its content comes with the relay's answer, and the message with it.
     */
    @Test
    fun aRoomOpenedWhileSignedIn_takesASendFromItsFirstState() = runTest(main) {
        val cache = OpeningCache(mapOf(CacheView.ROOMS to roomEvents, CacheView.stream(stream) to listOf(message(10, now - 600))))
        cache.list.complete(Unit)
        val c = client(cache, Relay(roomEvents), Http())
        until("signed in") { c.session.state.value == SessionState.Ready }
        val vm = viewModels.made(CommunityRoomViewModel(holder(c), roomRoute(stream, "stream")))

        val first = vm.state.value
        assertTrue(first.items.isEmpty(), "nothing of the timeline yet")
        assertFalse(first.beforeContent, "Send takes the draft from the first frame")
        assertTrue(vm.send("Bin gleich da", emptyList()))
        shown(vm)
        cache.rows.complete(Unit)
        until("the own message as a row") { vm.state.value.items.any { it is TimelineItem.Outgoing } }
        viewModels.end()
    }

    @Test
    fun beforeTheThreadsFirstContent_noReplyIsSent() = runTest(main) {
        val cache = OpeningCache(mapOf(CacheView.ROOMS to roomEvents))
        val c = client(cache)
        cache.list.complete(Unit)
        runCurrent()
        val vm = viewModels.made(CommunityThreadViewModel(holder(c), threadRoute(id(50))))
        backgroundScope.launch { vm.state.collect {} }
        settle()
        assertNotNull(vm.state.value.timeline.room)
        assertTrue(vm.state.value.timeline.beforeContent)
        assertFalse(vm.send("Ich auch", emptyList()))
        assertTrue(c.outbox.items.value.isEmpty())
        viewModels.end()
    }

    /**
     * A relay that lets the key in and answers each REQ from [events] (by kinds, authors, `#` tags
     * and since), then EOSE. While [refuseHistory], the room's plain history (no `since`) gets
     * CLOSED, as a relay that cannot read it answers.
     */
    private inner class Relay(private val events: List<CommunityEvent>) : CommunitySocketFactory {
        @Volatile var refuseHistory = true

        /** The room's live subscription (its messages since a moment ago), once asked for. */
        @Volatile var liveSub: String? = null
        @Volatile private var socket: CommunitySocketListener? = null

        /** Someone writes in the room now: the live subscription brings [event]. */
        fun live(event: CommunityEvent) = socket!!.onMessage("""["EVENT","${liveSub!!}",${event.toJson()}]""")

        override fun open(url: String, listener: CommunitySocketListener): CommunitySocket {
            socket = listener
            listener.onOpen()
            listener.onMessage("""["AUTH","challenge-1"]""")
            return object : CommunitySocket {
                override fun send(text: String): Boolean {
                    val frame = Json.parseToJsonElement(text).jsonArray
                    when (frame[0].jsonPrimitive.content) {
                        "AUTH" -> listener.onMessage("""["OK","${frame[1].jsonObject.getValue("id").jsonPrimitive.content}",true,""]""")
                        "REQ" -> {
                            val sub = frame[1].jsonPrimitive.content
                            val filters = frame.drop(2).map { it.jsonObject }
                            if (filters.any(::isLive)) liveSub = sub
                            if (refuseHistory && filters.any(::isHistory)) {
                                listener.onMessage("""["CLOSED","$sub","error: database error"]""")
                            } else {
                                events.filter { e -> filters.any { matches(it, e) } }.forEach { listener.onMessage("""["EVENT","$sub",${it.toJson()}]""") }
                                listener.onMessage("""["EOSE","$sub"]""")
                            }
                        }
                    }
                    return true
                }

                override fun close() = Unit
            }
        }
    }

    private fun values(filter: JsonObject, key: String) = (filter[key] as? JsonArray)?.map { it.jsonPrimitive.content }

    /** The stream room's live subscription: its messages by its `h` tag, from a moment ago. */
    private fun isLive(filter: JsonObject) = "since" in filter && "limit" !in filter && "authors" !in filter && "ids" !in filter && "#e" !in filter &&
        values(filter, "#h")?.contains(stream) == true && (filter["kinds"] as? JsonArray)?.any { it.jsonPrimitive.int == 9 } == true

    /** The stream room's plain history: its messages, by its `h` tag, without `since`. */
    private fun isHistory(filter: JsonObject) = "since" !in filter && "ids" !in filter &&
        values(filter, "#h")?.contains(stream) == true && (filter["kinds"] as? JsonArray)?.any { it.jsonPrimitive.int == 9 } == true

    private fun matches(filter: JsonObject, e: CommunityEvent): Boolean {
        val kinds = (filter["kinds"] as? JsonArray)?.map { it.jsonPrimitive.int }
        if (kinds != null && e.kind !in kinds) return false
        if (values(filter, "ids")?.contains(e.id) == false) return false
        if (values(filter, "authors")?.contains(e.pubkey) == false) return false
        filter["since"]?.jsonPrimitive?.long?.let { if (e.createdAt < it) return false }
        return filter.keys.filter { it.startsWith("#") }.all { key ->
            val wanted = values(filter, key).orEmpty()
            e.tags.any { it.size >= 2 && it[0] == key.drop(1) && it[1] in wanted }
        }
    }

    /**
     * The relay's info with its key. The room's first window page fails (HTTP 500) until [page] is
     * set; an older page ([windows] with a cursor) is asked for and never answers. Other queries
     * find nothing.
     */
    private inner class Http : CommunityHttp {
        @Volatile var page: List<CommunityEvent>? = null
        val windows = CopyOnWriteArrayList<String>()

        override suspend fun get(url: String, headers: Map<String, String>) = HttpResult(200, """{"self":"$relayKey"}""")

        override suspend fun post(url: String, body: String, headers: Map<String, String>): HttpResult {
            if ("top_level" !in body) return HttpResult(200, "[]")
            windows += body
            if ("before_id" in body) awaitCancellation()
            val events = page ?: return HttpResult(500, "down")
            return HttpResult(200, events.joinToString(",", "[", "]") { it.toJson() })
        }
    }

    /** The window page's bounds: more before it, from [oldest] on. */
    private fun bounds(oldest: CommunityEvent) = CommunityEvent(
        id(99), relayKey, now, 39006, listOf(listOf("d", "$stream:head"), listOf("h", stream)),
        """{"has_more":true,"next_cursor":{"created_at":${oldest.createdAt},"id":"${oldest.id}"}}""", "5a".repeat(64),
    )

    /** "Retry" with the relay's page: three unread rows and more before them, so the room loads an older one before placing its list. */
    private fun TestScope.retryWithAPageThatNeedsOlderOnes(vm: CommunityRoomViewModel, relay: Relay, http: Http) {
        val page = listOf(message(20, now - 300), message(21, now - 200), message(22, now - 100))
        http.page = page + bounds(page.first())
        relay.refuseHistory = false
        vm.retryConnection()
        until("an older page asked for before the list is placed") { http.windows.any { "before_id" in it } }
        // The state is built on other threads and may still be the one from before "Retry", which
        // without cached rows has no rows either: wait for the one with the older page on its way.
        until("the spinner while the older page loads") { vm.state.value.let { it.loadingOlder && it.loading && it.items.isEmpty() } }
    }

    /**
     * Device round 3b review: the first page failed while the cache file still opened (a relay
     * that refused the history, its window down). The room took that for the relay's answer: it
     * took its read mark, showed the cache's rows with a "New" line, had no "Retry", and the page
     * that came after "Retry" placed the list without the older pages before the first unread row.
     */
    @Test
    fun aFirstPageThatFailedBeforeTheCacheOpened_movesNoReadMark_andTheRelaysPageStillCatchesUp() = runTest(main) {
        val cache = OpeningCache(mapOf(CacheView.ROOMS to roomEvents, CacheView.stream(stream) to listOf(message(10, now - 900), message(11, now - 800))))
        cache.list.complete(Unit)
        val relay = Relay(roomEvents)
        val http = Http()
        val c = client(cache, relay, http)
        val vm = viewModels.made(CommunityRoomViewModel(holder(c), roomRoute(stream, "stream")))
        shown(vm)

        until("the first page failed") { vm.state.value.error != null }
        val failed = vm.state.value
        assertTrue(failed.loading, "the cache file may still bring rows: still loading")
        assertEquals(ConnectionProblem.OFFLINE, failed.connection, "the line with \"Retry\"")
        assertTrue(failed.items.isEmpty())

        cache.rows.complete(Unit)
        until("the cache's rows") { vm.state.value.items.isNotEmpty() }
        assertTrue(vm.state.value.loading)
        assertTrue(vm.state.value.items.none { it is TimelineItem.Message && it.newLine }, "no \"New\" line: only the cache spoke")

        retryWithAPageThatNeedsOlderOnes(vm, relay, http)
        viewModels.end()
    }

    /** The same with a file that holds nothing for the room: the failure shows, and no read mark moves on it. */
    @Test
    fun aFirstPageThatFailed_withNothingCached_movesNoReadMark_andTheRelaysPageStillCatchesUp() = runTest(main) {
        val cache = OpeningCache(mapOf(CacheView.ROOMS to roomEvents))
        cache.list.complete(Unit)
        val relay = Relay(roomEvents)
        val http = Http()
        val c = client(cache, relay, http)
        val vm = viewModels.made(CommunityRoomViewModel(holder(c), roomRoute(stream, "stream")))
        shown(vm)
        until("the first page failed") { vm.state.value.error != null }

        cache.rows.complete(Unit)
        until("the file was read: nothing in it") { !vm.state.value.loading }
        assertTrue(vm.state.value.items.isEmpty())
        assertFalse(vm.state.value.error.isNullOrEmpty())

        retryWithAPageThatNeedsOlderOnes(vm, relay, http)
        viewModels.end()
    }

    /**
     * Device round 3c, G3c-3: back from a thread whose root is the room's newest row, after a reply
     * there, the room's first frame lacked the root's new reply chip; it came two frames later and
     * the rows moved up by its height. The room's state was no longer made while its screen was
     * away for more than five seconds, so the screen back showed the state from before first. Now
     * it is made for as long as the room's screen is open, also under another screen: whatever
     * changed meanwhile (here a person hidden) is in the state the screen reads first.
     */
    @Test
    fun aRoomBackOnTop_afterLongerAway_hasWhatChangedMeanwhile_inItsFirstState() = runTest(main) {
        val cache = OpeningCache(mapOf(CacheView.ROOMS to roomEvents, CacheView.stream(stream) to listOf(message(10, now - 600))))
        val c = client(cache)
        cache.list.complete(Unit)
        cache.rows.complete(Unit)
        runCurrent()
        val prefs = MutableStateFlow(RoomPrefs())
        val vm = viewModels.made(CommunityRoomViewModel(holder(c, prefs = prefs), roomRoute(stream, "stream")))
        val screen = shown(vm)
        until("the room's rows") { vm.state.value.items.any { it is TimelineItem.Message } }
        // Another screen on top, for a while.
        screen.cancel()
        advanceTimeBy(30_000)
        runCurrent()
        prefs.value = RoomPrefs(hidden = setOf(other))
        settle()
        val first = vm.state.value
        assertTrue(first.items.none { it is TimelineItem.Message }, "the hidden person's message, as the screen back shows it first: ${first.items.map { it::class.simpleName }}")
        viewModels.end()
    }

    /**
     * The same, and then someone writes: the live message came without the history. The room took
     * it for the relay's answer: it took its read mark (a "New" line on the live row), placed its
     * list, marked read on it, and the page after "Retry" no longer caught up.
     */
    @Test
    fun aFirstPageThatFailed_thenALiveMessage_movesNoReadMark_andTheRelaysPageStillCatchesUp() = runTest(main) {
        val cache = OpeningCache(mapOf(CacheView.ROOMS to roomEvents))
        cache.list.complete(Unit)
        val relay = Relay(roomEvents)
        val http = Http()
        val c = client(cache, relay, http)
        val vm = viewModels.made(CommunityRoomViewModel(holder(c), roomRoute(stream, "stream")))
        shown(vm)
        until("the first page failed") { vm.state.value.error != null }
        cache.rows.complete(Unit)
        until("the file was read: nothing in it") { !vm.state.value.loading }
        until("the live subscription") { relay.liveSub != null }

        relay.live(message(30, now - 1))
        until("the live row") { vm.state.value.items.isNotEmpty() }
        val live = vm.state.value
        assertTrue(live.loading, "a live row is not the history: the list is not placed on it")
        assertTrue(live.items.none { it is TimelineItem.Message && it.newLine }, "no read mark taken")
        assertEquals(ConnectionProblem.OFFLINE, live.connection, "the line with \"Retry\"")
        vm.reached(now - 1)
        settle()
        assertNull(c.readState.readAt.value[stream], "nothing marked read on it")

        retryWithAPageThatNeedsOlderOnes(vm, relay, http)
        viewModels.end()
    }

    /**
     * Review (D-regress-2, own rows): the same, and the user sends. The own row came without the
     * history and counted as the relay's answer: the list was placed at it, and once the page
     * after "Retry" brought unread messages, their "New" line was out of sight and reaching the
     * newest row read them. Own rows without the page load as live ones do.
     */
    @Test
    fun aFirstPageThatFailed_thenAnOwnMessage_stillLoads_andTheRelaysPageStillCatchesUp() = runTest(main) {
        val cache = OpeningCache(mapOf(CacheView.ROOMS to roomEvents))
        cache.list.complete(Unit)
        val relay = Relay(roomEvents)
        val http = Http()
        val c = client(cache, relay, http)
        val vm = viewModels.made(CommunityRoomViewModel(holder(c), roomRoute(stream, "stream")))
        shown(vm)
        until("the first page failed") { vm.state.value.error != null }
        cache.rows.complete(Unit)
        until("the file was read: nothing in it") { !vm.state.value.loading }

        assertTrue(vm.send("Bin gleich da", emptyList()))
        until("the own row") { vm.state.value.items.any { it is TimelineItem.Outgoing } }
        val own = vm.state.value
        assertTrue(own.loading, "an own row is not the history: the list is not placed on it")
        assertEquals(ConnectionProblem.OFFLINE, own.connection, "the line with \"Retry\"")

        retryWithAPageThatNeedsOlderOnes(vm, relay, http)
        viewModels.end()
    }
}
