package com.cruxcoach.android.communityclient

import com.cruxcoach.communityclient.CacheView
import com.cruxcoach.communityclient.CommunityCache
import com.cruxcoach.communityclient.CommunityClient
import com.cruxcoach.communityclient.CommunityEndpoint
import com.cruxcoach.communityclient.CommunityEvent
import com.cruxcoach.communityclient.CommunityHttp
import com.cruxcoach.communityclient.HttpResult
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The room list's first state ([roomListState]): with a client running for the joined key, the
 * rooms its cache holds show in the screen's first frame, sorted with the user's favourites, and
 * never a spinner; without one, no spinner either and nothing is read. The client here never goes
 * online (no socket, no HTTP answer). Invented room names, no people.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CommunityListStartTest {
    private val endpoint = CommunityEndpoint("community.example.org")
    private val signer = JvmTestSigner.fromHex("3a1f5c7e9b2d4f6a8c0e1b3d5f7a9c2e4b6d8f0a1c3e5b7d9f2a4c6e8b0d1f3a")
    private val me = signer.pubkey
    private val other = "c2".repeat(32)
    private val relay = "aa".repeat(32)
    private val setup = CommunitySetup(enabled = true, joined = endpoint, pubkey = me)

    private val stream = "6d0f3a52-1c7e-4b9a-9f20-3e5a7c1b2d40"
    private val board = "7e1f4b63-2d8f-4cab-8f31-4f6b8d2c3e51"
    private val forum = "8f2a5c74-3e9a-4dbc-9a42-5a7c9e3d4f62"
    private val open = "9a3b6d85-4fab-4ecd-8b53-6b8daf4e5a73"

    private fun id(n: Int) = n.toString(16).padStart(64, '0')

    private fun metadata(n: Int, room: String, name: String, type: String) = CommunityEvent(
        id(n), relay, 1_760_000_000, 39000,
        listOf(listOf("d", room), listOf("name", name), listOf("t", type), listOf("public"), listOf("join_role", "member")),
        "", "5a".repeat(64),
    )

    private fun members(n: Int, room: String, type: String, vararg who: String) = CommunityEvent(
        id(n), relay, 1_760_000_000, 39002,
        listOf(listOf("d", room), listOf("t", type)) + who.map { listOf("p", it, "", "member") },
        "", "5a".repeat(64),
    )

    /** The room list as the relay sent it last time: three rooms the user is in, one open room. */
    private val cachedRooms = listOf(
        metadata(1, stream, "Kraftraum", "stream"), members(2, stream, "stream", me, other),
        metadata(3, board, "Ankündigungen", "stream"), members(4, board, "stream", me),
        metadata(5, forum, "Ideen", "forum"), members(6, forum, "forum", me, other),
        metadata(7, open, "Offener Raum", "stream"), members(8, open, "stream", other),
    )

    private class RoomsOnly(private val rooms: List<CommunityEvent>) : CommunityCache {
        override suspend fun load(view: CacheView): List<CommunityEvent> = if (view == CacheView.ROOMS) rooms else emptyList()
        override suspend fun replace(view: CacheView, events: List<CommunityEvent>) = Unit
        override suspend fun add(view: CacheView, events: List<CommunityEvent>, keep: Int) = Unit
        override suspend fun keepRooms(rooms: Set<String>) = Unit
    }

    /** A client that shows its cache and never goes online. */
    private fun TestScope.cachedClient(): CommunityClient = CommunityClient(
        endpoint = endpoint,
        socketFactory = { _, _ -> error("no network in tests") },
        http = object : CommunityHttp {
            override suspend fun get(url: String, headers: Map<String, String>): HttpResult = error("no network in tests")
            override suspend fun post(url: String, body: String, headers: Map<String, String>): HttpResult = error("no network in tests")
        },
        signer = signer,
        verifier = JvmTestVerifier,
        clock = { 1_760_100_000 },
        scope = backgroundScope,
        cache = RoomsOnly(cachedRooms),
    ).also {
        it.start()
        runCurrent()
    }

    /** What the background would build: nothing yet, as on a slow phone. */
    private val notYet: Flow<CommunityListState> = flow { }

    @Test
    fun aClientRunningForTheKey_startsTheListWithTheRoomsItsCacheHolds_withoutASpinner() = runTest {
        val client = cachedClient()
        assertNull(client.rooms.value.firstListAfterSeconds, "the relay's list has not come: these are the cache's rooms")

        val first = roomListState(backgroundScope, notYet, client, setup, RoomListChoices(), PeopleWording()) {
            RoomPrefs(favorites = setOf(board))
        }.value

        assertFalse(first.loading, "no spinner while rooms are there")
        assertEquals(listOf("Ankündigungen"), first.favorites.map { it.name })
        assertEquals(listOf("Kraftraum"), first.rooms.map { it.name })
        assertEquals(listOf("Ideen"), first.forums.map { it.name })
        assertEquals(listOf("Offener Raum"), first.more.map { it.name })
        assertTrue(first.connection != null, "the chip says why the relay's list has not come")
        assertFalse(first.listLoaded, "no \"no rooms\" line can show before the relay's list")
    }

    /**
     * The first state takes the client's values as they are now, with the user's choices, through
     * the list's own steps ([buildListState], [dmLooks]), which the view model's background path
     * runs too. That path itself is not run here: it needs the holder, which JVM tests cannot
     * build; its favourites come from [CommunityClientHolder.roomPrefsFor] like the first state's.
     */
    @Test
    fun theFirstState_takesTheClientsValuesNow_andTheUsersChoices_throughTheListSteps() = runTest {
        val client = cachedClient()
        val prefs = RoomPrefs(favorites = setOf(forum), muted = setOf(stream))
        val choices = RoomListChoices(moreOpen = true)

        val first = roomListState(backgroundScope, notYet, client, setup, choices, PeopleWording()) { prefs }.value

        assertEquals(listOf("Ideen"), first.favorites.map { it.name }, "the favourite on top")
        assertEquals(listOf("Ankündigungen" to false, "Kraftraum" to true), first.rooms.map { it.name to it.muted }, "the mute shows")
        assertTrue(first.moreOpen, "the open \"more rooms\" stays open")
        val steps = buildListState(
            client.rooms.value, client.unreadRooms.value, prefs, client.session.state.value, choices,
            dmLooks = dmLooks(client.rooms.value.rooms, client.profiles.value, me),
        )
        assertEquals(steps, first, "the list's own steps over the client's values now")
    }

    @Test
    fun withoutARunningClient_theListStartsWithoutASpinner_andReadsNothing() = runTest {
        var read = 0
        val first = roomListState(backgroundScope, notYet, null, setup, RoomListChoices(), PeopleWording()) { read++; RoomPrefs() }.value

        assertFalse(first.loading, "no spinner: the client is made in the background")
        assertTrue(first.isEmpty)
        assertEquals(ConnectionProblem.CONNECTING, first.connection)
        assertEquals(0, read, "no favourites are read without a client")
    }

    @Test
    fun aClientForAnotherKeyOrCommunity_givesNoneOfItsRooms() = runTest {
        val client = cachedClient()
        val otherKey = setup.copy(pubkey = other)
        val otherCommunity = setup.copy(joined = CommunityEndpoint("other.example.org"))
        val off = setup.copy(enabled = false)

        for (now in listOf(otherKey, otherCommunity, off)) {
            val first = roomListState(backgroundScope, notYet, client, now, RoomListChoices(), PeopleWording()) { RoomPrefs() }.value
            assertTrue(first.isEmpty, "nothing of another key's or community's list: $now")
            assertFalse(first.loading)
        }
    }

    @Test
    fun theBackground_takesOverOnceItBuiltTheList() = runTest {
        val client = cachedClient()
        val later = CommunityListState(listLoaded = true)
        val state = roomListState(backgroundScope, flow { emit(later) }, client, setup, RoomListChoices(), PeopleWording()) { RoomPrefs() }

        assertEquals(listOf("Ankündigungen", "Kraftraum"), state.value.rooms.map { it.name }, "the first state: the cache's rooms")
        backgroundScope.launch { state.collect { } }
        runCurrent()
        assertEquals(later, state.value)
    }
}
