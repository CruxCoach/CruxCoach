package com.cruxcoach.android.communityclient

import android.app.Application
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.cruxcoach.communityclient.CommunityProfile
import com.cruxcoach.communityclient.RoomListItem
import com.cruxcoach.communityclient.RoomsState
import com.cruxcoach.communityclient.SearchScope
import com.cruxcoach.communityclient.SearchSnippet
import com.cruxcoach.communityclient.SearchSource
import com.cruxcoach.communityclient.SessionState
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals

/**
 * The search screen in German: the three chips, the room's chip with its "x", the one line where
 * the search runs, the offline chip, "Nothing found", the failed line with "Erneut"; a result opens
 * its room, thread or person; a new query starts at the top (also a new view model's after Android
 * ended the app), a page more or coming back keeps the place; with nothing to show yet but more to
 * come, the list pages on; the magnifier in the list's and the room's app bar. Invented names.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "de")
class CommunitySearchScreenTest {
    @get:Rule val compose = createComposeRule()

    private val room = "6d0f3a52-1c7e-4b9a-9f20-3e5a7c1b2d40"
    private val mira = "a1".repeat(32)
    private val events = mutableListOf<String>()
    private var shown by mutableStateOf(SearchScreenState())

    private val actions = SearchActions(
        onInput = { events += "input:$it" },
        onScope = { events += "scope:$it" },
        onClearRoom = { events += "clearRoom" },
        onRetry = { events += "retry" },
        onOpenMessage = { events += "message:${it.id}" },
        onOpenRoom = { events += "room:${it.id}" },
        onOpenPerson = { events += "person:$it" },
        onClosePerson = { events += "close" },
        onHidePerson = { key, on -> events += "hide:$key:$on" },
        onMessage = { events += "dm:$it" },
        onDismissMessageFailure = { events += "dmOk" },
    )

    private fun show(state: SearchScreenState) {
        shown = state
        compose.setContent { MaterialTheme { CommunitySearchContent(shown, actions) } }
    }

    private val names = RoomPeople(mapOf(mira to CommunityProfile(mira, "Mira Stein", null, null, 1)))

    private fun message(id: String, text: String, bold: List<IntRange>) = MessageResult(
        id = id, roomId = room, roomType = "stream", roomName = "boulder-treff", author = mira, own = false, createdAt = 1_800_000_000 - 120,
        snippet = SearchSnippet(text, bold), threadRoot = null, isTopic = false,
    )

    @Test
    fun empty_showsTheChips_andWhereTheSearchRuns() {
        show(SearchScreenState())
        compose.onNodeWithText("Nachrichten").assertIsDisplayed().assertIsSelected()
        compose.onNodeWithText("Räume").assertIsNotSelected()
        compose.onNodeWithText("Personen").performClick()
        compose.onNodeWithText("Suche läuft auf dem Server der Community").assertIsDisplayed()
        compose.onNodeWithTag("community_search_field").performTextInput("ta")
        assertEquals(listOf("scope:PEOPLE", "input:ta"), events)
        compose.onNodeWithTag("community_search_room_chip").assertDoesNotExist()
    }

    /** No client: nothing to search with, so only the field matters. */
    private class NoSearchPort : SearchPort {
        override val me = ""
        override val source: SearchSource? = null
        override val online = flowOf(false)
        override val rooms = flowOf(emptyList<RoomListItem>())
        override val profiles = flowOf(emptyMap<String, CommunityProfile>())
        override val hidden = flowOf(emptySet<String>())
        override fun requestProfiles(pubkeys: Collection<String>) = Unit
        override fun setHidden(pubkey: String, on: Boolean) = Unit
        override suspend fun openDm(pubkey: String): Pair<String?, PublishError?> = null to PublishError.REFUSED
    }

    @Test
    fun typing_showsEachLetterAtOnce_inOrder_whileTheStateIsBuiltElsewhere() {
        // The view model's work never runs here: its state does not follow the typing at all.
        val vm = CommunitySearchViewModel(NoSearchPort(), SavedStateHandle(), work = StandardTestDispatcher())
        try {
            compose.setContent {
                MaterialTheme { CommunitySearchScreen(onNavigateBack = {}, onOpenRoom = { _, _, _ -> }, onOpenThread = { _, _, _ -> }, viewModel = vm) }
            }
            val field = compose.onNodeWithTag("community_search_field")
            field.performTextInput("k")
            field.performTextInput("i")
            field.performTextInput("l")
            field.assert(hasText("kil"))
            assertEquals("kil", vm.input, "the view model hears the text")
        } finally {
            vm.viewModelScope.cancel()
        }
    }

    @Test
    fun onThePhone_theLineSaysSo() {
        show(SearchScreenState(scope = SearchScope.ROOMS, onPhone = true))
        compose.onNodeWithText("Suche im Gerätespeicher").assertIsDisplayed()
        compose.onNodeWithText("Suche läuft auf dem Server der Community").assertDoesNotExist()
    }

    @Test
    fun aRoomLimit_showsTheRoom_andItsXSearchesEverywhere() {
        show(SearchScreenState(room = SearchRoom(room, "boulder-treff")))
        compose.onNodeWithText("#boulder-treff").assertIsDisplayed()
        compose.onNodeWithTag("community_search_room_chip").performClick()
        assertEquals(listOf("clearRoom"), events)
    }

    @Test
    fun offlineResults_showTheChip_andAMessageOpens() {
        show(
            SearchScreenState(
                input = "tape", phase = SearchPhase.RESULTS, offline = true, onPhone = true, names = names, now = 1_800_000_000,
                messages = listOf(message("m1", "Ich bringe Tape mit", listOf(11..14))),
            ),
        )
        compose.onNodeWithTag("community_search_offline").assertIsDisplayed()
        compose.onNodeWithText("Offline").assertIsDisplayed()
        compose.onNodeWithText("Mira Stein").assertIsDisplayed()
        compose.onNodeWithText("2 Min").assertIsDisplayed()
        compose.onNodeWithText("boulder-treff").assertIsDisplayed()
        compose.onNodeWithTag("community_search_message").performClick()
        assertEquals(listOf("message:m1"), events)
    }

    @Test
    fun aFailedSearch_oneLine_withErneut() {
        show(SearchScreenState(input = "tape", phase = SearchPhase.FAILED))
        compose.onNodeWithText("Suche fehlgeschlagen").assertIsDisplayed()
        compose.onNodeWithText("Erneut").performClick()
        assertEquals(listOf("retry"), events)
        compose.onNodeWithText("Suche läuft auf dem Server der Community").assertDoesNotExist()
    }

    @Test
    fun nothingFound_inOneLine() {
        show(SearchScreenState(input = "tape", phase = SearchPhase.NOTHING))
        compose.onNodeWithTag("community_search_nothing").assertIsDisplayed()
        compose.onNodeWithText("Nichts gefunden").assertIsDisplayed()
    }

    @Test
    fun nothingToShowYet_butOlderMayBe_theListPagesOn() {
        var asked = 0
        shown = SearchScreenState(input = "release", phase = SearchPhase.RESULTS, hasMore = true, query = 1)
        compose.setContent { MaterialTheme { CommunitySearchContent(shown, actions.copy(onMore = { asked++ })) } }
        compose.onNodeWithTag("community_search_more").assertExists()
        compose.onNodeWithTag("community_search_nothing").assertDoesNotExist()
        compose.runOnIdle { assertEquals(1, asked) }
    }

    private lateinit var list: LazyListState

    private fun rows(from: Int, count: Int) = (from until from + count).map { message("m$it", "Tape $it", listOf(0..3)) }

    private fun results(query: Int, rows: List<MessageResult>, refreshing: Boolean = false) = SearchScreenState(
        input = "tape", phase = SearchPhase.RESULTS, messages = rows, names = names, refreshing = refreshing, query = query, now = 1_800_000_000,
    )

    private fun first() = compose.runOnIdle { list.firstVisibleItemIndex }

    @Test
    fun aNewQuery_startsAtTheTop_aPageMoreAndTheLastResultsWhileItRunsKeepThePlace() {
        shown = results(1, rows(0, 40))
        compose.setContent { MaterialTheme { list = rememberLazyListState(); CommunitySearchContent(shown, actions, list) } }
        compose.onNodeWithTag("community_search_results").performScrollToIndex(30)
        assertEquals(30, first())
        shown = results(1, rows(0, 45))
        assertEquals(30, first(), "a page more: the same place")
        shown = results(2, rows(0, 45), refreshing = true)
        assertEquals(30, first(), "the last results while the new search runs: the same place")
        shown = results(2, rows(100, 40))
        assertEquals(0, first(), "the new results: from the top")
    }

    @Test
    fun backFromAResult_keepsThePlace_butResultsThatCameMeanwhileStartAtTheTop() {
        val restoration = StateRestorationTester(compose)
        shown = results(1, rows(0, 40))
        restoration.setContent { MaterialTheme { list = rememberLazyListState(); CommunitySearchContent(shown, actions, list) } }
        compose.onNodeWithTag("community_search_results").performScrollToIndex(30)
        // A result opened and back, or the phone turned: the screen is made again from what it saved.
        restoration.emulateSavedInstanceStateRestore()
        assertEquals(30, first())
        shown = results(2, rows(0, 40), refreshing = true)
        compose.waitForIdle()
        restoration.emulateSavedInstanceStateRestore()
        shown = results(2, rows(100, 40))
        assertEquals(0, first())
    }

    @Test
    fun afterAndroidEndedTheApp_theNewViewModelsResultsStartAtTheTop() {
        val restoration = StateRestorationTester(compose)
        shown = results(2, rows(0, 40)).copy(counter = 7)
        restoration.setContent { MaterialTheme { list = rememberLazyListState(); CommunitySearchContent(shown, actions, list) } }
        compose.onNodeWithTag("community_search_results").performScrollToIndex(30)
        // The screen is made again from what it saved, with a new view model that counts from 1
        // again: the empty field (the term is not saved) is its query 1.
        shown = SearchScreenState(query = 1, counter = 8)
        restoration.emulateSavedInstanceStateRestore()
        assertEquals(30, first(), "the list's saved place, until results come")
        // Its first term is query 2, the number the screen saved from the other view model.
        shown = results(2, rows(100, 40)).copy(counter = 8)
        assertEquals(0, first(), "the new results: from the top")
    }

    @Test
    fun aRoomFound_opens_andShowsWhenNotJoined() {
        val found = RoomResult("spray", "Spraywall", "stream", isForum = false, isPrivate = false, isMember = false, topic = "Neue Griffe", nameBold = listOf(0..4), topicBold = emptyList())
        show(SearchScreenState(input = "spray", scope = SearchScope.ROOMS, phase = SearchPhase.RESULTS, rooms = listOf(found)))
        compose.onNodeWithTag("community_search_not_joined", useUnmergedTree = true).assertExists()
        compose.onNodeWithContentDescription("Nicht beigetreten", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("Spraywall").performClick()
        assertEquals(listOf("room:spray"), events)
    }

    @Test
    fun aPersonFound_opensTheSheet_whichHidesThemOnThisDevice() {
        val person = PersonResult(mira, "Mira Stein", listOf(0..3), "npub1abc…xyz", hidden = false, isAgent = false)
        show(SearchScreenState(input = "mira", scope = SearchScope.PEOPLE, phase = SearchPhase.RESULTS, people = listOf(person), names = names))
        compose.onNodeWithTag("community_search_person").performClick()
        assertEquals(listOf("person:$mira"), events)
        shown = shown.copy(person = person)
        compose.waitForIdle()
        compose.onNodeWithTag("community_person_sheet").assertExists()
        compose.onNodeWithTag("community_person_copy").assert(hasText("npub kopieren"))
        // The sheet slides in: its button's action, not a tap at a place that is still moving.
        compose.onNodeWithTag("community_person_hide").assert(hasText("Person ausblenden")).performSemanticsAction(SemanticsActions.OnClick)
        assertEquals("hide:$mira:true", events.last())
        // "Message", as on a person in a room.
        compose.onNodeWithTag("community_person_message").assert(hasText("Nachricht")).performSemanticsAction(SemanticsActions.OnClick)
        assertEquals("dm:$mira", events.last())
    }

    @Test
    fun aFailedMessage_saysWhyOnTheOpenSheet_withRetry_orOk() {
        val person = PersonResult(mira, "Mira Stein", emptyList(), "npub1abc…xyz", hidden = false, isAgent = false)
        show(SearchScreenState(scope = SearchScope.PEOPLE, phase = SearchPhase.RESULTS, people = listOf(person), names = names, person = person))
        compose.waitForIdle()
        compose.onNodeWithTag("community_person_message_failed").assertDoesNotExist()
        // Offline: trying again can help.
        shown = shown.copy(messageFailure = PublishError.NETWORK)
        compose.waitForIdle()
        compose.onNodeWithTag("community_person_sheet").assertExists()
        compose.onNodeWithTag("community_person_message_failed").assertExists().assert(hasText("Nachricht: offline"))
        compose.onNodeWithTag("community_person_message_retry").assert(hasText("Nochmal")).performSemanticsAction(SemanticsActions.OnClick)
        assertEquals("dm:$mira", events.last())
        // Refused (a DM the user left): "OK" puts the line away.
        shown = shown.copy(messageFailure = PublishError.REFUSED)
        compose.waitForIdle()
        compose.onNodeWithTag("community_person_message_failed").assert(hasText("Nachricht: abgelehnt"))
        compose.onNodeWithTag("community_person_message_retry").assert(hasText("OK")).performSemanticsAction(SemanticsActions.OnClick)
        assertEquals("dmOk", events.last())
    }

    @Test
    fun noMessage_forSomeoneHidden_orTheUser() {
        val hidden = PersonResult(mira, "Mira Stein", emptyList(), "npub1abc…xyz", hidden = true, isAgent = false)
        show(SearchScreenState(input = "mira", scope = SearchScope.PEOPLE, phase = SearchPhase.RESULTS, people = listOf(hidden), names = names, person = hidden))
        compose.waitForIdle()
        compose.onNodeWithTag("community_person_sheet").assertExists()
        compose.onNodeWithTag("community_person_message").assertDoesNotExist()
        shown = shown.copy(person = hidden.copy(hidden = false, isMe = true))
        compose.waitForIdle()
        compose.onNodeWithTag("community_person_sheet").assertExists()
        compose.onNodeWithTag("community_person_message").assertDoesNotExist()
    }

    @Test
    fun aDm_showsByTheListsName_inAResultAndOnTheRoomChip() {
        val inDm = message("m1", "Kilter morgen?", listOf(0..5)).copy(roomId = "dm-1", roomType = "dm", roomName = "Jonas Berg")
        show(SearchScreenState(input = "kilter", phase = SearchPhase.RESULTS, names = names, now = 1_800_000_000, messages = listOf(inDm)))
        compose.onNodeWithText("Jonas Berg").assertIsDisplayed()
        compose.onNodeWithText("#Jonas Berg").assertDoesNotExist()
        shown = SearchScreenState(room = SearchRoom("dm-2", "Mira Stein", dm = true))
        compose.onNodeWithText("Mira Stein").assertIsDisplayed()
        compose.onNodeWithText("#Mira Stein").assertDoesNotExist()
        shown = SearchScreenState(room = SearchRoom("dm-3", "", dm = true))
        compose.onNodeWithText("Direktnachricht").assertIsDisplayed()
    }

    @Test
    fun theOpenedMessage_goesToItsThreadOrItsRoomAtIt() {
        val opened = mutableListOf<String>()
        val plain = message("m1", "x", emptyList())
        openResult(plain, { id, type, focus -> opened += "room:$id:$type:$focus" }, { id, type, root -> opened += "thread:$id:$type:$root" })
        openResult(plain.copy(threadRoot = "r1"), { id, type, focus -> opened += "room:$id:$type:$focus" }, { id, type, root -> opened += "thread:$id:$type:$root" })
        assertEquals(listOf("room:$room:stream:m1", "thread:$room:stream:r1"), opened)
    }

    @Test
    fun theListsMagnifier_opensTheSearch() {
        var searches = 0
        val state = buildListState(RoomsState(loading = false, firstListAfterSeconds = 1.0), emptyMap(), RoomPrefs(), SessionState.Ready, RoomListChoices())
        compose.setContent { MaterialTheme { CommunityListScreen(state, CommunityListActions(onSearch = { searches++ }), onNavigateBack = {}) } }
        compose.onNodeWithTag("community_search_button").assertIsDisplayed().performClick()
        assertEquals(1, searches)
    }

    @Test
    fun theRoomsMagnifier_opensTheSearchInTheRoom() {
        var searches = 0
        val state = RoomScreenState(channelId = room, header = RoomHeader(name = "boulder-treff"), loading = false)
        compose.setContent { MaterialTheme { CommunityRoomContent(state, RoomActions(onSearch = { searches++ })) } }
        compose.onNodeWithTag("community_search_button").assertIsDisplayed().performClick()
        assertEquals(1, searches)
    }
}
