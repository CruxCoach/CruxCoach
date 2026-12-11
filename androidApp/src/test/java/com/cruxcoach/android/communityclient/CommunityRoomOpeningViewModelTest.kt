package com.cruxcoach.android.communityclient

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The room, forum and thread view models as a room opens, each with a real client whose cache
 * file still opens (on the phone 2 to 3 s on a cold start): the first state has the room's title,
 * chips and composer, no rows and the spinner, before anything of the timeline came; a room list
 * that comes only later fills them in, still before the rows. The view models build their states
 * partly on background threads, so the tests wait for them. Invented rooms and words, no network.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CommunityRoomOpeningViewModelTest {
    private val main = StandardTestDispatcher()

    @Before
    fun setUp() = Dispatchers.setMain(main)

    @After
    fun tearDown() = Dispatchers.resetMain()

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

    /** The holder as the view models use it: this client, no media, places or drafts, no choices made; [known]: the names the background check keeps. */
    private fun holder(client: CommunityClient, known: Map<String, String> = emptyMap()): CommunityRoomHost = object : CommunityRoomHost {
        override fun client() = client
        override fun knownRoomName(channelId: String) = known[channelId]
        override fun media(): CommunityMediaStore? = null
        override fun placesOf(running: CommunityClient?): TimelinePlaces? = null
        override fun draftsOf(running: CommunityClient?): CommunityDrafts? = null
        override val setup = MutableStateFlow(CommunitySetup(enabled = true, joined = endpoint, pubkey = me))
        override val roomPrefs = MutableStateFlow(RoomPrefs())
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
        val vm = CommunityRoomViewModel(holder(c), roomRoute(stream, "stream"))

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
        vm.viewModelScope.cancel()
    }

    /** Cold, before the client has its room list: the room comes with the list, still before its rows. */
    @Test
    fun aRoomOpenedBeforeTheRoomList_getsItsTitle_whenTheListComes_beforeItsRows() = runTest(main) {
        val cache = OpeningCache(mapOf(CacheView.ROOMS to roomEvents))
        val c = client(cache)
        val vm = CommunityRoomViewModel(holder(c), roomRoute(stream, "stream"))
        assertNull(vm.state.value.room)
        shown(vm)
        settle()

        cache.list.complete(Unit)
        until("the room from the list") { vm.state.value.room != null }
        val state = vm.state.value
        assertEquals("Kraftraum", state.header.name)
        assertTrue(state.loading, "the spinner: no rows came")
        assertTrue(state.items.isEmpty())
        vm.viewModelScope.cancel()
    }

    @Test
    fun aForum_opensWithItsTitle_andTheSpinner_beforeAnyTopicCame() = runTest(main) {
        val cache = OpeningCache(mapOf(CacheView.ROOMS to roomEvents))
        val c = client(cache)
        val vm = CommunityRoomViewModel(holder(c), roomRoute(forum, "forum"))
        shown(vm)
        settle()
        cache.list.complete(Unit)
        until("the forum from the list") { vm.state.value.room != null }
        val state = vm.state.value
        assertEquals("Ideen", state.header.name)
        assertTrue(state.isForum)
        assertTrue(state.loading)
        assertTrue(state.topics.isEmpty() && state.pendingTopics.isEmpty())
        vm.viewModelScope.cancel()
    }

    @Test
    fun aThread_opensWithItsRoom_andTheSpinner_beforeAnyReplyCame() = runTest(main) {
        val cache = OpeningCache(mapOf(CacheView.ROOMS to roomEvents))
        val c = client(cache)
        cache.list.complete(Unit)
        runCurrent()
        val vm = CommunityThreadViewModel(holder(c), threadRoute(id(50)))

        val first = vm.state.value.timeline
        assertEquals(stream, first.room?.channel?.id, "the composer's room at once")
        assertTrue(first.loading)
        assertTrue(first.items.isEmpty())

        backgroundScope.launch { vm.state.collect {} }
        settle()
        assertNotNull(vm.state.value.timeline.room)
        assertTrue(vm.state.value.timeline.loading && vm.state.value.timeline.items.isEmpty())
        vm.viewModelScope.cancel()
    }

    @Test
    fun aThreadOpenedBeforeTheRoomList_getsItsRoom_whenTheListComes_beforeItsReplies() = runTest(main) {
        val cache = OpeningCache(mapOf(CacheView.ROOMS to roomEvents))
        val c = client(cache)
        val vm = CommunityThreadViewModel(holder(c), threadRoute(id(50)))
        assertNull(vm.state.value.timeline.room)
        backgroundScope.launch { vm.state.collect {} }
        settle()

        cache.list.complete(Unit)
        until("the room from the list") { vm.state.value.timeline.room != null }
        assertTrue(vm.state.value.timeline.loading)
        assertTrue(vm.state.value.timeline.items.isEmpty())
        vm.viewModelScope.cancel()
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
        val vm = CommunityRoomViewModel(holder(c, known = mapOf(stream to "Kraftraum")), roomRoute(stream, "stream"))
        assertEquals("Kraftraum", vm.state.value.header.name)
        assertNull(vm.state.value.room, "chips and composer wait for the room list")
        shown(vm)
        settle()
        assertEquals("Kraftraum", vm.state.value.header.name)
        cache.list.complete(Unit)
        until("the room from the list") { vm.state.value.room != null }
        assertEquals("Kraftraum", vm.state.value.header.name)
        vm.viewModelScope.cancel()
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
        val vm = CommunityRoomViewModel(holder(c), roomRoute(stream, "stream"))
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
        vm.viewModelScope.cancel()
    }

    @Test
    fun beforeTheThreadsFirstContent_noReplyIsSent() = runTest(main) {
        val cache = OpeningCache(mapOf(CacheView.ROOMS to roomEvents))
        val c = client(cache)
        cache.list.complete(Unit)
        runCurrent()
        val vm = CommunityThreadViewModel(holder(c), threadRoute(id(50)))
        backgroundScope.launch { vm.state.collect {} }
        settle()
        assertNotNull(vm.state.value.timeline.room)
        assertTrue(vm.state.value.timeline.beforeContent)
        assertFalse(vm.send("Ich auch", emptyList()))
        assertTrue(c.outbox.items.value.isEmpty())
        vm.viewModelScope.cancel()
    }
}
