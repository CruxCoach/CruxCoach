package com.cruxcoach.android.communityclient

import android.app.Application
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import com.cruxcoach.communityclient.ChannelType
import com.cruxcoach.communityclient.CommunityChannel
import com.cruxcoach.communityclient.RoomListItem
import com.cruxcoach.communityclient.RoomsState
import com.cruxcoach.communityclient.SessionState
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** What the room list shows in the states the review found unclear, in German. Invented names only. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "de")
class CommunityListPaneTest {
    @get:Rule val compose = createComposeRule()

    private var reloads = 0
    private var shown by mutableStateOf(CommunityListState())

    private fun room(id: String, name: String, type: ChannelType = ChannelType.STREAM, private: Boolean = false, onlyOwner: Boolean = false) =
        RoomListItem(
            CommunityChannel(
                id = id, name = name, type = type, about = "", topic = null, isPrivate = private, isHidden = false,
                isArchived = false, joinRole = null, labels = emptyList(), creator = null, createdAt = null, revisionAt = 1,
            ),
            isMember = true,
            lastActivityAt = null,
            onlyOwner = onlyOwner,
        )

    /** Enough rooms that the list scrolls. */
    private val listed = RoomsState(
        loading = false,
        firstListAfterSeconds = 1.0,
        rooms = listOf(
            room("general", "allgemein", onlyOwner = true),
            room("setters", "Routensetzer", private = true),
            room("team", "Team intern", type = ChannelType.FORUM, private = true),
        ) + (1..14).map { room("wall-$it", "Wand $it") },
    )

    private fun show(state: CommunityListState) {
        shown = state
        compose.setContent {
            MaterialTheme { CommunityListScreen(shown, CommunityListActions(onRefresh = { reloads++ }), onNavigateBack = {}) }
        }
    }

    private fun state(rooms: RoomsState, session: SessionState = SessionState.Ready, choices: RoomListChoices = RoomListChoices()) =
        buildListState(rooms, emptyMap(), RoomPrefs(), session, choices)

    /** "More rooms": names alone say little, so an "i" next to the name has the room's description; it neither opens nor joins. */
    @Test
    fun aRoomNotJoined_hasItsDescriptionBehindTheI() {
        val calls = mutableListOf<String>()
        fun open(id: String, name: String, about: String) = room(id, name).let { it.copy(isMember = false, channel = it.channel.copy(about = about)) }
        val rooms = RoomsState(loading = false, firstListAfterSeconds = 1.0, rooms = listOf(open("knot", "feat-knot", "A party game for the wall"), open("bare", "leer", "")))
        val state = state(rooms, choices = RoomListChoices(moreOpen = true))
        val actions = CommunityListActions(onOpenRoom = { id, _ -> calls += "open $id" }, onJoin = { calls += "join $it" })
        compose.setContent { MaterialTheme { CommunityListScreen(state, actions, onNavigateBack = {}) } }
        compose.onNodeWithTag("community_room_about").assert(hasContentDescription("Informationen zu feat-knot anzeigen")).performClick()
        compose.onNodeWithText("A party game for the wall").assertIsDisplayed()
        assertEquals(emptyList(), calls)
        compose.onNodeWithText("Schließen").performClick()
        compose.onNodeWithText("feat-knot").performClick()
        assertEquals(listOf("open knot"), calls)
    }

    @Test
    fun offlineBeforeTheFirstList_showsTheChipOnly() {
        show(state(RoomsState(loading = false, error = "the community server did not name its key; trying again"), SessionState.Offline("down", 2)))
        compose.onNodeWithTag("community_connection").assertIsDisplayed()
        compose.onNodeWithTag("community_rooms_empty").assertDoesNotExist()
        compose.onNodeWithTag("community_rooms_failed").assertDoesNotExist()
        compose.onNodeWithText("Noch keine Räume.").assertDoesNotExist()
    }

    @Test
    fun aFailedFirstLoad_whileConnected_showsRoomsNotLoadedOnly() {
        show(state(RoomsState(loading = false, error = "timeout: no answer from the relay")))
        compose.onNodeWithTag("community_rooms_failed").assertIsDisplayed()
        compose.onNodeWithTag("community_rooms_empty").assertDoesNotExist()
        compose.onNodeWithTag("community_connection").assertDoesNotExist()
    }

    @Test
    fun anEmptyListThatLoaded_saysSo() {
        show(state(RoomsState(loading = false, firstListAfterSeconds = 0.5)))
        compose.onNodeWithText("Noch keine Räume.").assertIsDisplayed()
    }

    /** Wherever the list is scrolled to, a failed leave shows on top, names its room, and TalkBack reads it. */
    @Test
    fun aFailedLeave_staysOnTop_namesItsRoom_andIsAnnounced() {
        val failure = RoomActionFailure(RoomAction.LEAVE, "setters", PublishError.ONLY_OWNER)
        show(state(listed, choices = RoomListChoices(failure = failure)))
        compose.onNodeWithTag("community_room_list").performScrollToNode(hasTestTag("community_list_account"))
        compose.onNodeWithTag("community_room_failure")
            .assertIsDisplayed()
            .assert(hasContentDescription("Nicht verlassen"))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
            // "#Routensetzer: alleinige Inhaberschaft", the reason apart so it stays where the name is cut.
            .assert(hasText("#Routensetzer:"))
            .assert(hasText("alleinige Inhaberschaft"))
    }

    /** Switch and keyboard users cannot pull: the list offers "Neu laden" as an action. */
    @Test
    fun theList_offersReloadAsAnAccessibilityAction() {
        show(state(listed))
        val actions = compose.onNodeWithTag("community_room_list").fetchSemanticsNode().config[SemanticsActions.CustomActions]
        val reload = actions.single { it.label == "Neu laden" }
        compose.runOnIdle { reload.action() }
        assertEquals(1, reloads)
    }

    /** The room's only owner gets no Leave in the menu; another room has it. */
    @Test
    fun theOnlyOwner_getsNoLeave() {
        show(state(listed, choices = RoomListChoices(menuFor = "general")))
        compose.onNodeWithTag("community_menu_favorite").assertIsDisplayed()
        compose.onNodeWithTag("community_menu_leave").assertDoesNotExist()
        compose.runOnIdle { shown = state(listed, choices = RoomListChoices(menuFor = "setters")) }
        compose.onNodeWithTag("community_menu_leave").assertIsDisplayed()
    }

    /** The menu ticks the room's notification level, and a tap on another one asks for it. */
    @Test
    fun theMenu_ticksTheRoomsLevel_andATapChoosesAnother() {
        var picked: Pair<String, RoomNotifyLevel>? = null
        shown = buildListState(listed, emptyMap(), RoomPrefs(loud = setOf("setters")), SessionState.Ready, RoomListChoices(menuFor = "setters"))
        compose.setContent {
            MaterialTheme { CommunityListScreen(shown, CommunityListActions(onNotifyLevel = { id, level -> picked = id to level }), onNavigateBack = {}) }
        }
        compose.onNodeWithText("Alle Nachrichten").assertIsDisplayed()
        compose.onNodeWithText("Erwähnungen und Antworten").assertIsDisplayed()
        compose.onNodeWithTag("community_menu_notify_all").assertIsSelected()
        compose.onNodeWithTag("community_menu_notify_mentions").assertIsNotSelected()
        compose.onNodeWithTag("community_menu_mute").assertIsNotSelected().performClick()
        assertEquals("setters" to RoomNotifyLevel.MUTED, picked)
    }

    /**
     * The account shows in place of the list, so the list leaves the screen. Its scroll state sits
     * above both, as on the home screen: back from the account, every row is where it was.
     */
    @Test
    fun backFromTheAccount_theListIsWhereItWas() {
        shown = state(listed)
        var account by mutableStateOf(false)
        lateinit var list: LazyListState
        compose.setContent {
            MaterialTheme {
                list = rememberLazyListState()
                if (account) Text("Konto") else CommunityListScreen(shown, CommunityListActions(), onNavigateBack = {}, listState = list)
            }
        }
        compose.onNodeWithTag("community_room_list").performScrollToNode(hasTestTag("community_room_wall-14"))
        compose.waitForIdle()
        val index = list.firstVisibleItemIndex
        val offset = list.firstVisibleItemScrollOffset
        assertTrue(index > 0, "the list scrolled: $index")
        val before = compose.onNodeWithTag("community_room_wall-14").fetchSemanticsNode().boundsInRoot
        compose.runOnIdle { account = true }
        compose.onNodeWithTag("community_room_list").assertDoesNotExist()
        compose.runOnIdle { account = false }
        compose.waitForIdle()
        assertEquals(index to offset, list.firstVisibleItemIndex to list.firstVisibleItemScrollOffset)
        assertEquals(before, compose.onNodeWithTag("community_room_wall-14").fetchSemanticsNode().boundsInRoot)
    }

    /**
     * Device round 3c, G3c-5: the connection line pushed the rooms down when it came, "Retry"
     * ("Connecting…", 42 px lower) moved them up and back, and they moved up by its height when it
     * went. Now it lies over the list: the rooms stay where they are, at the top and scrolled.
     */
    @Test
    fun theConnectionLine_comingChangingAndGoing_leavesTheRoomsWhereTheyAre() {
        val offline = SessionState.Offline("down", 2)
        show(state(listed))
        fun at(tag: String) = compose.waitForIdle().let { compose.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot }
        for (row in listOf("community_room_general", "community_room_wall-14")) {
            if (row != "community_room_general") {
                compose.runOnIdle { shown = state(listed) }
                compose.onNodeWithTag("community_room_list").performScrollToNode(hasTestTag(row))
            }
            compose.waitForIdle()
            val before = at(row)
            compose.runOnIdle { shown = state(listed, offline) }
            compose.onNodeWithTag("community_connection").assertIsDisplayed()
            val offlineLine = at("community_connection")
            assertEquals(before, at(row), "offline: $row")
            if (row == "community_room_general") assertTrue(at("community_filter_unread").bottom <= offlineLine.top, "the filters stay free")
            compose.runOnIdle { shown = state(listed, SessionState.Connecting) }
            assertEquals(offlineLine.height, at("community_connection").height, "\"Connecting…\" as high as \"Offline\" with \"Retry\"")
            assertEquals(before, at(row), "connecting: $row")
            compose.runOnIdle { shown = state(listed) }
            compose.onNodeWithTag("community_connection").assertDoesNotExist()
            assertEquals(before, at(row), "connected: $row")
        }
    }

    /** "Privat" is spoken with a private room's row, also for a private forum. */
    @Test
    fun privateRooms_sayPrivate() {
        show(state(listed))
        compose.onNodeWithTag("community_room_setters").assert(hasContentDescription("Privat"))
        compose.onNodeWithTag("community_room_general").assert(!hasContentDescription("Privat"))
        compose.onNodeWithTag("community_room_list").performScrollToNode(hasTestTag("community_room_team"))
        compose.onNodeWithTag("community_room_team").assert(hasContentDescription("Privat"))
    }
}
