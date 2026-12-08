package com.cruxcoach.android.communityclient

import androidx.lifecycle.SavedStateHandle
import com.cruxcoach.communityclient.ChannelType
import com.cruxcoach.communityclient.CommunityChannel
import com.cruxcoach.communityclient.CommunityException
import com.cruxcoach.communityclient.CommunityKinds
import com.cruxcoach.communityclient.CommunityMessage
import com.cruxcoach.communityclient.CommunityProfile
import com.cruxcoach.communityclient.CommunitySearch
import com.cruxcoach.communityclient.MessagePage
import com.cruxcoach.communityclient.RoomListItem
import com.cruxcoach.communityclient.SEARCH_DEBOUNCE_MS
import com.cruxcoach.communityclient.SearchScope
import com.cruxcoach.communityclient.SearchSource
import com.cruxcoach.communityclient.SearchTerm
import com.cruxcoach.communityclient.ThreadRef
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The search screen's view model over a fake client: the room from the route as a limit, the last
 * scope remembered for this run only, results with names, hidden people left out at once, the
 * offline cache, a failed search and its retry, a person's sheet. Invented names only.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CommunitySearchViewModelTest {
    private val main = StandardTestDispatcher()
    private val me = "b0".repeat(32)
    private val mira = "a1".repeat(32)
    private val jonas = "c2".repeat(32)
    private val room = "6d0f3a52-1c7e-4b9a-9f20-3e5a7c1b2d40"

    private fun item(id: String, name: String, type: ChannelType = ChannelType.STREAM) = RoomListItem(
        CommunityChannel(id, name, type, "", null, isPrivate = false, isHidden = false, isArchived = false, joinRole = null, labels = emptyList(), creator = null, createdAt = null, revisionAt = 1),
        isMember = true,
        lastActivityAt = null,
    )

    private fun message(n: Int, author: String, text: String, kind: Int = CommunityKinds.STREAM_MESSAGE, thread: ThreadRef? = null, channel: String = room) =
        CommunityMessage(n.toString(16).padStart(64, '0'), channel, author, 1_800_000_000L - n, kind, text, thread, isBroadcast = false, mentions = emptyList())

    private class FakeSource(val rooms: List<RoomListItem>) : SearchSource {
        val calls = mutableListOf<String>()
        var found: List<CommunityMessage> = emptyList()
        var cached: List<CommunityMessage> = emptyList()
        var fail = false

        /** Pages before [found] whose messages the client leaves out (a hidden person's, say). */
        var leftOutPages = 0

        override suspend fun messages(term: SearchTerm, room: String?, until: Long?): MessagePage {
            calls += "messages:${term.text}:$room"
            if (fail) throw CommunityException("query: HTTP 503")
            if (leftOutPages > 0) {
                leftOutPages--
                return MessagePage(emptyList(), 1_900_000_000L - calls.size, hasMore = true, ids = setOf("left-out-${calls.size}"))
            }
            return MessagePage(found, found.minOfOrNull { it.createdAt }, false)
        }

        override suspend fun cachedMessages(term: SearchTerm, room: String?): List<CommunityMessage> {
            calls += "cached:${term.text}:$room"
            return cached
        }

        override suspend fun people(term: SearchTerm, online: Boolean): List<CommunityProfile> {
            calls += "people:${term.text}:$online"
            return listOf(CommunityProfile("d3".repeat(32), "Mira Kraft", null, null, 5))
        }

        override fun rooms(term: SearchTerm): List<RoomListItem> = CommunitySearch.matchRooms(rooms, term)
    }

    private inner class FakePort : SearchPort {
        override val me: String = this@CommunitySearchViewModelTest.me
        val list = listOf(item(room, "boulder-treff"), item("qa", "Fragen", ChannelType.FORUM))
        val fake = FakeSource(list)
        override val source: SearchSource = fake
        override val online = MutableStateFlow(true)
        override val rooms = MutableStateFlow(list)
        override val profiles = MutableStateFlow(mapOf(mira to CommunityProfile(mira, "Mira Stein", null, null, 1)))
        override val hidden = MutableStateFlow(emptySet<String>())
        val requested = mutableListOf<String>()
        val hides = mutableListOf<Pair<String, Boolean>>()
        val dms = mutableListOf<String>()
        var dmAnswer: Pair<String?, PublishError?> = "dm-new" to null
        override suspend fun openDm(pubkey: String): Pair<String?, PublishError?> {
            dms += pubkey
            return dmAnswer
        }
        override fun requestProfiles(pubkeys: Collection<String>) {
            requested += pubkeys
        }
        override fun setHidden(pubkey: String, on: Boolean) {
            hides += pubkey to on
        }
    }

    private val port = FakePort()

    @Before
    fun setUp() {
        Dispatchers.setMain(main)
        LastSearchScope.scope = SearchScope.MESSAGES
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        LastSearchScope.scope = SearchScope.MESSAGES
    }

    private fun TestScope.model(saved: SavedStateHandle = SavedStateHandle()): CommunitySearchViewModel {
        val vm = CommunitySearchViewModel(port, saved, work = main)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.state.collect {} }
        runCurrent()
        return vm
    }

    private fun TestScope.type(vm: CommunitySearchViewModel, text: String) {
        vm.onInput(text)
        runCurrent()
        advanceTimeBy(SEARCH_DEBOUNCE_MS + 1)
        runCurrent()
    }

    @Test
    fun fromTheList_messagesEverywhere_onTheServer_withNamesAndTheMatchInBold() = runTest(main) {
        port.fake.found = listOf(message(1, mira, "Wer ist am Kilterboard?"), message(2, jonas, "Kilterboard ab 19 Uhr", thread = ThreadRef(rootId = "r1".padEnd(64, '0'), parentId = "r1".padEnd(64, '0'))))
        val vm = model()
        assertEquals(SearchPhase.IDLE, vm.state.value.phase)
        assertFalse(vm.state.value.onPhone, "the line says: on the server")
        type(vm, "kilter")
        val s = vm.state.value
        assertEquals("kilter", vm.input)
        assertEquals(listOf("messages:kilter:null"), port.fake.calls)
        assertEquals(SearchPhase.RESULTS, s.phase)
        assertEquals("Mira Stein", s.names.name(mira))
        assertEquals(listOf(0..5), s.messages[1].snippet.bold, "Kilter in Kilterboard, at the start")
        assertEquals("boulder-treff", s.messages.first().roomName)
        assertEquals("r1".padEnd(64, '0'), s.messages[1].threadRoot)
        assertTrue(port.requested.containsAll(listOf(mira, jonas)), "names are asked for")
    }

    @Test
    fun fromARoom_itsMessages_andTheChipTakesTheLimitAway() = runTest(main) {
        LastSearchScope.scope = SearchScope.PEOPLE
        val vm = model(SavedStateHandle(mapOf("room" to room)))
        assertEquals(SearchScope.MESSAGES, vm.state.value.scope)
        assertEquals(SearchRoom(room, "boulder-treff"), vm.state.value.room)
        type(vm, "tape")
        assertEquals("messages:tape:$room", port.fake.calls.last())
        vm.clearRoom()
        runCurrent()
        assertNull(vm.state.value.room)
        assertEquals("messages:tape:null", port.fake.calls.last(), "the same text everywhere, at once")
    }

    @Test
    fun theLastScope_isRememberedForTheNextSearch_inMemoryOnly() = runTest(main) {
        val first = model()
        first.setScope(SearchScope.ROOMS)
        runCurrent()
        assertEquals(SearchScope.ROOMS, model().state.value.scope)
        assertEquals(SearchScope.MESSAGES, model(SavedStateHandle(mapOf("room" to room))).state.value.scope, "a room's magnifier searches its messages")
    }

    @Test
    fun rooms_areFoundOnThePhone_andTheLineSaysSo() = runTest(main) {
        val vm = model()
        vm.setScope(SearchScope.ROOMS)
        runCurrent()
        assertTrue(vm.state.value.onPhone)
        type(vm, "FRAGEN")
        assertEquals(listOf("qa"), vm.state.value.rooms.map { it.id })
        assertTrue(vm.state.value.rooms.single().isForum)
        assertTrue(port.fake.calls.none { it.startsWith("messages") })
    }

    @Test
    fun aHiddenPerson_leavesTheResultsAtOnce() = runTest(main) {
        port.fake.found = listOf(message(1, mira, "Tape mitbringen"), message(2, jonas, "Tape ist da"))
        val vm = model()
        type(vm, "tape")
        assertEquals(2, vm.state.value.messages.size)
        port.hidden.value = setOf(jonas)
        runCurrent()
        assertEquals(listOf(mira), vm.state.value.messages.map { it.author })
    }

    @Test
    fun offline_searchesTheCache_withTheOfflineChip() = runTest(main) {
        port.online.value = false
        port.fake.cached = listOf(message(1, mira, "Tape mitbringen"))
        val vm = model()
        assertTrue(vm.state.value.onPhone, "the line says: on this phone")
        type(vm, "tape")
        assertEquals(listOf("cached:tape:null"), port.fake.calls)
        assertTrue(vm.state.value.offline)
        assertEquals(SearchPhase.RESULTS, vm.state.value.phase)
    }

    @Test
    fun offline_resultsAskForNoNames_theSearchOnReconnectDoes() = runTest(main) {
        port.online.value = false
        port.fake.cached = listOf(message(1, mira, "Tape mitbringen"), message(2, jonas, "Tape ist da"))
        port.fake.found = port.fake.cached
        val vm = model()
        type(vm, "tape")
        assertEquals(listOf(mira, jonas), vm.state.value.messages.map { it.author })
        assertTrue(vm.state.value.offline)
        assertTrue(port.requested.isEmpty(), "offline nothing is sent, not even a request for the authors' names")

        port.online.value = true
        runCurrent()
        assertEquals(listOf("cached:tape:null", "messages:tape:null"), port.fake.calls)
        assertFalse(vm.state.value.offline)
        assertEquals(listOf(mira, jonas), port.requested.distinct(), "online, the names of what the server found are asked for")
    }

    @Test
    fun aFailedSearch_failsInOneLine_andRetryAsksAgain() = runTest(main) {
        port.fake.fail = true
        val vm = model()
        type(vm, "tape")
        assertEquals(SearchPhase.FAILED, vm.state.value.phase)
        port.fake.fail = false
        port.fake.found = listOf(message(1, mira, "Tape"))
        vm.retry()
        runCurrent()
        assertEquals(SearchPhase.RESULTS, vm.state.value.phase)
        assertEquals(2, port.fake.calls.size)
    }

    @Test
    fun nothingFound_andAShortTerm() = runTest(main) {
        val vm = model()
        type(vm, "t")
        assertEquals(SearchPhase.IDLE, vm.state.value.phase)
        assertTrue(port.fake.calls.isEmpty())
        type(vm, "tape")
        assertEquals(SearchPhase.NOTHING, vm.state.value.phase)
    }

    @Test
    fun pagesWithNothingToShow_areNotNothingFound_theNextStepFindsTheOlderMessage() = runTest(main) {
        port.fake.leftOutPages = 5
        port.fake.found = listOf(message(1, mira, "Tape vom letzten Jahr"))
        val vm = model()
        type(vm, "tape")
        assertEquals(4, port.fake.calls.size, "one step: four pages at most")
        assertEquals(SearchPhase.RESULTS, vm.state.value.phase, "older messages may come: the list pages on")
        assertTrue(vm.state.value.messages.isEmpty())
        assertTrue(vm.state.value.hasMore)
        vm.loadMore()
        runCurrent()
        assertEquals(listOf(message(1, mira, "").id), vm.state.value.messages.map { it.id })
        assertFalse(vm.state.value.hasMore)
        assertEquals(6, port.fake.calls.size)
    }

    @Test
    fun aNewText_scopeOrRoom_isANewQuery_aRetryIsNot() = runTest(main) {
        port.fake.found = listOf(message(1, mira, "Tape"))
        val vm = model(SavedStateHandle(mapOf("room" to room)))
        type(vm, "tape")
        val first = vm.state.value.query
        vm.retry()
        runCurrent()
        assertEquals(first, vm.state.value.query)
        type(vm, "tapes")
        val second = vm.state.value.query
        assertTrue(second > first)
        vm.clearRoom()
        runCurrent()
        val third = vm.state.value.query
        assertTrue(third > second)
        vm.setScope(SearchScope.ROOMS)
        runCurrent()
        assertTrue(vm.state.value.query > third)
    }

    @Test
    fun eachViewModel_marksItsQueryNumbersAsItsOwn() = runTest(main) {
        port.fake.found = listOf(message(1, mira, "Tape"))
        val first = model()
        val counter = first.state.value.counter
        assertTrue(counter != 0L, "not the number of a state no view model built")
        type(first, "tape")
        assertEquals(counter, first.state.value.counter, "all of a view model's states")
        // Another view model, as after Android ended the app, counts from 1 again: under its own mark.
        val second = model()
        type(second, "tape")
        assertEquals(first.state.value.query, second.state.value.query)
        assertTrue(second.state.value.counter != counter)
    }

    @Test
    fun people_openTheirSheet_andHideGoesToTheDevice() = runTest(main) {
        val vm = model()
        vm.setScope(SearchScope.PEOPLE)
        type(vm, "mira")
        val person = vm.state.value.people.single()
        assertEquals("Mira Kraft", person.name)
        assertEquals(listOf(0..3), person.nameBold)
        vm.openPerson(person.pubkey)
        runCurrent()
        assertEquals(person.pubkey, vm.state.value.person?.pubkey)
        vm.setHidden(person.pubkey, true)
        assertEquals(listOf(person.pubkey to true), port.hides)
        vm.closePerson()
        runCurrent()
        assertNull(vm.state.value.person)
    }

    private fun dm(id: String, people: List<String>, name: String = "", hidden: Boolean = false) = RoomListItem(
        CommunityChannel(
            id, name, ChannelType.DM, "", null, isPrivate = true, isHidden = true, isArchived = false, joinRole = null, labels = emptyList(),
            creator = me, createdAt = null, revisionAt = 1, participants = people,
        ),
        isMember = true,
        lastActivityAt = null,
        dmHidden = hidden,
    )

    @Test
    fun dms_showByTheListsName_aHiddenOneNot_andTheChipOfADm() = runTest(main) {
        val lena = "d3".repeat(32)
        val noah = "e4".repeat(32)
        port.profiles.value = listOf(mira to "Mira Stein", jonas to "Jonas Berg", lena to "Lena Kraft", noah to "Noah Weiss")
            .associate { (key, name) -> key to CommunityProfile(key, name, null, null, 1) }
        port.rooms.value = port.list + dm("dm-1", listOf(me, mira)) + dm("dm-g", listOf(me, mira, jonas, lena, noah), "Group DM (5)") +
            dm("dm-h", listOf(me, jonas), hidden = true)
        port.fake.found = listOf(
            message(1, mira, "Kilter morgen?", channel = "dm-1"),
            message(2, jonas, "Kilter heute?", channel = "dm-g"),
            message(3, jonas, "Kilter, nur wir zwei", channel = "dm-h"),
        )
        val vm = model()
        type(vm, "kilter")
        val shown = vm.state.value.messages
        assertEquals(listOf("Mira Stein", "Jonas Berg, Lena Kraft, Mira Stein, +1 more"), shown.map { it.roomName })
        assertEquals(listOf(false, true), shown.map { it.groupDm })
        assertEquals(listOf("dm", "dm"), shown.map { it.roomType })

        val fromDm = model(SavedStateHandle(mapOf("room" to "dm-1")))
        assertEquals(SearchRoom("dm-1", "Mira Stein", dm = true), fromDm.state.value.room)
    }

    @Test
    fun message_opensTheDm_closesTheSheet_andTheScreenGoesThere_neverWithTheUser() = runTest(main) {
        val vm = model()
        vm.openPerson(jonas)
        runCurrent()
        vm.message(me)
        runCurrent()
        assertTrue(port.dms.isEmpty())
        vm.message(jonas)
        runCurrent()
        assertEquals(listOf(jonas), port.dms)
        assertEquals("dm-new", vm.openedDm.value)
        assertNull(vm.state.value.person)
        assertFalse(vm.state.value.messaging)
        vm.openedDmShown()
        assertNull(vm.openedDm.value)

        port.dmAnswer = null to PublishError.NETWORK
        vm.openPerson(jonas)
        runCurrent()
        vm.message(jonas)
        runCurrent()
        assertEquals(PublishError.NETWORK, vm.state.value.messageFailure, "the sheet says why")
        assertNull(vm.openedDm.value)
        assertEquals(jonas, vm.state.value.person?.pubkey, "the sheet stays")
        vm.clearDmError()
        runCurrent()
        assertNull(vm.state.value.messageFailure)

        // Trying again clears the line; closing the sheet or another person's sheet does too.
        vm.message(jonas)
        runCurrent()
        assertEquals(PublishError.NETWORK, vm.state.value.messageFailure)
        vm.openPerson(mira)
        runCurrent()
        assertNull(vm.state.value.messageFailure, "not on another person's sheet")
        vm.closePerson()
        runCurrent()
        assertNull(vm.state.value.person)
    }

    @Test
    fun aFailure_afterTheSheetWasClosed_orAnotherOpened_showsNowhere() = runTest(main) {
        port.dmAnswer = null to PublishError.REFUSED
        val vm = model()
        vm.openPerson(jonas)
        runCurrent()
        vm.message(jonas)
        // Before the answer: the user went on to Mira's sheet.
        vm.openPerson(mira)
        runCurrent()
        assertEquals(mira, vm.state.value.person?.pubkey)
        assertNull(vm.state.value.messageFailure)
        assertFalse(vm.state.value.messaging)
    }

    @Test
    fun aResult_opensItsThread_orItsRoomAtTheMessage() {
        val base = MessageResult(
            id = "m1", roomId = room, roomType = "stream", roomName = "boulder-treff", author = mira, own = false, createdAt = 1,
            snippet = com.cruxcoach.communityclient.SearchSnippet("x", emptyList()), threadRoot = null, isTopic = false,
        )
        assertEquals(LinkTarget.OpenRoom(room, "stream", focus = "m1"), searchTarget(base))
        assertEquals(LinkTarget.OpenThread(room, "stream", "r1"), searchTarget(base.copy(threadRoot = "r1")))
        assertEquals(LinkTarget.OpenThread(room, "forum", "m1"), searchTarget(base.copy(roomType = "forum", isTopic = true)))
        assertEquals(LinkTarget.OpenThread(room, "forum", "t1"), searchTarget(base.copy(roomType = "forum", threadRoot = "t1")))
    }

    @Test
    fun plainText_dropsMarkdownMarks_andPictures() {
        assertEquals("Wer ist am Kilterboard?", plainText("Wer ist am **Kilterboard**?"))
        assertEquals("Foto und Karte", plainText("![bild](https://example.invalid/a.png) Foto und [Karte](https://example.invalid/k)"))
    }
}
