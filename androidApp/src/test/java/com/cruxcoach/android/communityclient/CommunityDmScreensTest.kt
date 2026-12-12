package com.cruxcoach.android.communityclient

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.semantics.SemanticsActions
import com.cruxcoach.android.communityclient.DmFixtures.JONAS
import com.cruxcoach.android.communityclient.DmFixtures.ME
import com.cruxcoach.android.communityclient.DmFixtures.MIRA
import com.cruxcoach.android.communityclient.DmFixtures.MIRA_DM
import com.cruxcoach.android.communityclient.DmFixtures.PAUL
import com.cruxcoach.android.communityclient.DmFixtures.PAUL_DM
import com.cruxcoach.android.communityclient.DmFixtures.PROFILES
import com.cruxcoach.android.communityclient.DmFixtures.ROOMS
import com.cruxcoach.android.communityclient.DmFixtures.TEAM_DM
import com.cruxcoach.android.communityclient.DmFixtures.UNREAD
import com.cruxcoach.communityclient.ChannelMember
import com.cruxcoach.communityclient.CommunityMessage
import com.cruxcoach.communityclient.RoomListItem
import com.cruxcoach.communityclient.SessionState
import com.cruxcoach.communityclient.ThreadRef
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals

/** The DM parts of the list and the room screen, in German. Invented names only, no network. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "de")
class CommunityDmScreensTest {
    @get:Rule val compose = createComposeRule()

    private val looks = DmFixtures.looks()

    private fun list(choices: RoomListChoices = RoomListChoices()) =
        buildListState(ROOMS, UNREAD, RoomPrefs(), SessionState.Ready, choices, dmLooks = looks)

    private fun showList(state: CommunityListState, actions: CommunityListActions) =
        compose.setContent { MaterialTheme { CommunityListScreen(state, actions, onNavigateBack = {}) } }

    private fun dmScreen(room: RoomListItem, info: DmInfo, actions: RoomActions = RoomActions()) {
        val members = room.channel.participants.map { ChannelMember(it, "member") }
        val messages = listOf(
            CommunityMessage("%064x".format(1), room.channel.id, room.channel.participants.first { it != ME }, 1_800_000_000L, 9, "Hallo!", null, false, emptyList()),
        )
        val state = RoomScreenState(
            channelId = room.channel.id, room = room, header = roomHeader(room, members, null, 1_800_000_100L, 1_800_000_000L),
            items = buildTimeline(messages, emptyMap(), emptyList(), ME, null, emptySet(), emptySet(), emptySet()) { 20_000L },
            loading = false, people = roomPeople(PROFILES, members, shownPeople(messages), ME), me = ME, today = 20_000L, readUpTo = 1_800_000_000L,
            dm = info,
        )
        compose.setContent { MaterialTheme { CommunityRoomContent(state, actions) } }
    }

    @Test
    fun direct_comesAfterTheForums_withPlusForThePicker_andNewOnTheStrangersDm() {
        var newDm = 0
        var opened: Pair<String, String>? = null
        showList(list(), CommunityListActions(onNewDm = { newDm++ }, onOpenRoom = { id, type -> opened = id to type }))
        compose.onNodeWithTag("community_room_list").performScrollToNode(hasTestTag("community_room_$PAUL_DM"))
        compose.onNodeWithText("Direkt").assertIsDisplayed()
        compose.onNodeWithText("Paul Fink").assertIsDisplayed()
        compose.onNodeWithTag("community_dm_new_chip", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText("Neu", useUnmergedTree = true).assertIsDisplayed()

        compose.onNodeWithTag("community_dm_new").performClick()
        assertEquals(1, newDm)
        compose.onNodeWithText("Paul Fink").performClick()
        assertEquals(PAUL_DM to "dm", opened)
    }

    @Test
    fun aDmsMenu_offersHide_andNoLeave() {
        var hidden: String? = null
        showList(list(RoomListChoices(menuFor = MIRA_DM)), CommunityListActions(onHideDm = { hidden = it }))
        compose.onNodeWithTag("community_room_list").performScrollToNode(hasTestTag("community_room_$MIRA_DM"))
        compose.onNodeWithTag("community_menu_hide_dm").assertIsDisplayed()
        compose.onNodeWithTag("community_menu_leave").assertDoesNotExist()
        compose.onNodeWithTag("community_menu_hide_dm").performSemanticsAction(SemanticsActions.OnClick)
        assertEquals(MIRA_DM, hidden)
    }

    @Test
    fun aGroupDmsMenu_inTheList_offersNoLeaveEither() {
        showList(list(RoomListChoices(menuFor = TEAM_DM)), CommunityListActions())
        compose.onNodeWithTag("community_room_list").performScrollToNode(hasTestTag("community_room_$TEAM_DM"))
        compose.onNodeWithTag("community_menu_hide_dm").assertIsDisplayed()
        compose.onNodeWithTag("community_menu_leave").assertDoesNotExist()
    }

    @Test
    fun thePicker_showsPicksAsChips_countsThem_greysOutTheRestWhenFull_andOpens() {
        val all = pickablePeople(ROOMS.people, PROFILES, ME, hidden = emptySet())
        var toggled: String? = null
        var done = 0
        val picker = buildPicker(all, PickerChoices(picked = listOf(MIRA, JONAS), limit = 2))
        showList(list().copy(picker = picker), CommunityListActions(picker = PickerActions(onToggle = { toggled = it }, onDone = { done++ })))
        compose.onNodeWithTag("community_dm_picker").assertIsDisplayed()
        compose.onNodeWithTag("community_dm_picked_count").assertIsDisplayed()
        compose.onNodeWithText("2/2").assertIsDisplayed()
        compose.onNodeWithTag("community_dm_chip_${MIRA.take(8)}").assertIsDisplayed()
        compose.onNodeWithTag("community_dm_person_${PAUL.take(8)}").assertIsNotEnabled()
        // Sheets live in a window of their own: their clicks go through the semantics action.
        compose.onNodeWithTag("community_dm_person_${MIRA.take(8)}").assertIsEnabled().performSemanticsAction(SemanticsActions.OnClick)
        assertEquals(MIRA, toggled)
        compose.onNodeWithTag("community_dm_open").performSemanticsAction(SemanticsActions.OnClick)
        assertEquals(1, done)
    }

    /**
     * The list behind the picker is made in the background and comes back a moment after each
     * letter: the search field keeps what is typed in the meantime, also when an older list with
     * an earlier search arrives late, and asks for every new search.
     */
    @Test
    fun thePickersSearch_keepsWhatIsTyped_whileTheListCatchesUp() {
        val all = pickablePeople(ROOMS.people, PROFILES, ME, hidden = emptySet())
        val asked = mutableListOf<String>()
        var state by mutableStateOf(list().copy(picker = buildPicker(all, PickerChoices())))
        compose.setContent { MaterialTheme { CommunityListScreen(state, CommunityListActions(picker = PickerActions(onQuery = { asked += it })), onNavigateBack = {}) } }
        val field = compose.onNodeWithTag("community_dm_search")
        field.performTextInput("M")
        field.assert(SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString("M")))
        field.performTextInput("i")
        field.assert(SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString("Mi")))
        // The list for "M" comes only now.
        state = list().copy(picker = buildPicker(all, PickerChoices(query = "M")))
        compose.waitForIdle()
        field.assert(SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString("Mi")))
        assertEquals(listOf("M", "Mi"), asked)
    }

    @Test
    fun thePicker_saysWhenNobodyMatches() {
        val picker = buildPicker(pickablePeople(ROOMS.people, PROFILES, ME, hidden = emptySet()), PickerChoices(query = "xyz"))
        showList(list().copy(picker = picker), CommunityListActions())
        compose.onNodeWithText("Niemand gefunden").assertIsDisplayed()
        compose.onNodeWithTag("community_dm_open").assertIsNotEnabled()
    }

    @Test
    fun aDmThePickerOpened_isOpenedOnce() {
        val opened = mutableListOf<Pair<String, String>>()
        var shown = 0
        showList(list().copy(openDm = TEAM_DM), CommunityListActions(onOpenRoom = { id, type -> opened += id to type }, onDmOpened = { shown++ }))
        compose.waitForIdle()
        assertEquals(listOf(TEAM_DM to "dm"), opened)
        assertEquals(1, shown)
    }

    @Test
    fun aDm_isNamedAfterThePerson_andAlwaysSaysTheServerCanRead() {
        var honesty: Boolean? = null
        dmScreen(DmFixtures.miraDm, DmInfo(looks.getValue(MIRA_DM)), RoomActions(dm = DmActions(onHonesty = { honesty = it })))
        compose.onNodeWithTag("community_room_title").assertTextEquals("Mira Stein")
        compose.onNodeWithText("#", substring = true).assertDoesNotExist()
        compose.onNodeWithTag("community_room_info_button").assertDoesNotExist()
        compose.onNodeWithText("Server kann mitlesen").assertIsDisplayed().performClick()
        assertEquals(true, honesty)
        compose.onNode(hasText("Nachricht an Mira Stein", substring = true), useUnmergedTree = true).assertExists()
    }

    @Test
    fun aThreadInADm_saysTheServerCanRead_too_andOpensTheSheet() {
        var honesty: Boolean? = null
        val head = CommunityMessage("%064x".format(1), MIRA_DM, MIRA, 1_800_000_000L, 9, "Hallo!", null, false, emptyList())
        val reply = CommunityMessage("%064x".format(2), MIRA_DM, ME, 1_800_000_060L, 9, "Hi!", ThreadRef(head.id, head.id), false, emptyList())
        val members = DmFixtures.miraDm.channel.participants.map { ChannelMember(it, "member") }
        fun timeline(info: DmInfo) = RoomScreenState(
            channelId = MIRA_DM, room = DmFixtures.miraDm, header = RoomHeader(name = info.look.title),
            items = buildThreadTimeline(head, listOf(reply), emptyList(), ME, null, emptySet()) { 20_000L },
            loading = false, people = roomPeople(PROFILES, members, shownPeople(listOf(head, reply)), ME), me = ME, today = 20_000L,
            readUpTo = reply.createdAt, dm = info,
        )
        var open by mutableStateOf(false)
        compose.setContent {
            MaterialTheme {
                CommunityThreadContent(
                    ThreadScreenState(timeline(DmInfo(looks.getValue(MIRA_DM), honestyOpen = open)), head.id, isTopic = false),
                    RoomActions(dm = DmActions(onHonesty = { honesty = it; open = it })),
                )
            }
        }
        compose.onNodeWithText("Server kann mitlesen").assertIsDisplayed().performClick()
        assertEquals(true, honesty)
        compose.onNodeWithTag("community_dm_honesty").assertIsDisplayed()
    }

    @Test
    fun theHonestySheet_saysItInThreeLines() {
        dmScreen(DmFixtures.miraDm, DmInfo(looks.getValue(MIRA_DM), honestyOpen = true))
        compose.onNodeWithTag("community_dm_honesty").assertIsDisplayed()
        compose.onNodeWithText("Nicht Ende-zu-Ende verschlüsselt.").assertIsDisplayed()
        compose.onNodeWithText("Der Server-Betreiber kann mitlesen.").assertIsDisplayed()
        compose.onNodeWithText("Anhänge: jedes Mitglied mit Link kann sie öffnen.").assertIsDisplayed()
    }

    @Test
    fun aStrangersDm_namesThem_andOffersHideAndHidePerson_withoutAcceptOrDecline() {
        var hid = 0
        var hiddenPerson: String? = null
        val info = buildDmInfo(DmFixtures.paulDm, looks.getValue(PAUL_DM), DmChoices(), emptyList())!!
        dmScreen(DmFixtures.paulDm, info, RoomActions(dm = DmActions(onHide = { hid++ }, onHidePerson = { hiddenPerson = it })))
        compose.onNodeWithTag("community_dm_stranger").assertIsDisplayed()
        compose.onNodeWithTag("community_dm_stranger_hide").performClick()
        compose.onNodeWithTag("community_dm_stranger_hide_person").performClick()
        assertEquals(1, hid)
        assertEquals(PAUL, hiddenPerson)
        compose.onNodeWithText("Annehmen").assertDoesNotExist()
    }

    @Test
    fun aGroupDmsMenu_hasHideAndAdd_noLeave() {
        var hid = 0
        var added = 0
        val group = buildDmInfo(DmFixtures.teamDm, looks.getValue(TEAM_DM), DmChoices(menuOpen = true), emptyList())!!
        dmScreen(DmFixtures.teamDm, group, RoomActions(dm = DmActions(onHide = { hid++ }, onAdd = { added++ })))
        compose.onNodeWithTag("community_dm_menu_leave").assertDoesNotExist()
        compose.onNodeWithTag("community_dm_menu_hide").performClick()
        compose.onNodeWithTag("community_dm_menu_add").performClick()
        assertEquals(listOf(1, 1), listOf(hid, added))
        compose.onNodeWithText("Person hinzufügen").assertIsDisplayed()
    }

    @Test
    fun aOneToOneDmsMenu_hasOnlyHide() {
        val one = buildDmInfo(DmFixtures.miraDm, looks.getValue(MIRA_DM), DmChoices(menuOpen = true), emptyList())!!
        dmScreen(DmFixtures.miraDm, one)
        compose.onNodeWithTag("community_dm_menu_hide").assertIsDisplayed()
        compose.onNodeWithTag("community_dm_menu_add").assertDoesNotExist()
        compose.onNodeWithTag("community_dm_menu_leave").assertDoesNotExist()
    }

    @Test
    fun attachingInADm_saysFirstWhoCanOpenIt() {
        compose.setContent {
            MaterialTheme { AttachSheet(onPhoto = {}, onCamera = {}, onFile = {}, onDismiss = {}, note = "Anhang: jedes Mitglied mit Link kann ihn öffnen") }
        }
        compose.onNodeWithTag("community_attach_note").assertIsDisplayed()
        compose.onNodeWithText("Anhang: jedes Mitglied mit Link kann ihn öffnen").assertIsDisplayed()
    }

    @Test
    fun aPersonsSheet_offersMessage() {
        var chosen: MessageAction? = null
        val message = CommunityMessage("%064x".format(7), DmFixtures.ROOM, MIRA, 1_800_000_000L, 9, "Hallo", null, false, emptyList())
        compose.setContent {
            MaterialTheme {
                MessageActionSheet(
                    actions = messageActions(message, ME, "member", canReply = true, canMessage = true),
                    reacted = null, onReact = {}, onAction = { chosen = it }, onDismiss = {},
                )
            }
        }
        compose.onNodeWithText("Nachricht").assertIsDisplayed()
        compose.onNodeWithTag("community_action_message").performSemanticsAction(SemanticsActions.OnClick)
        assertEquals(MessageAction.MESSAGE, chosen)
    }
}
