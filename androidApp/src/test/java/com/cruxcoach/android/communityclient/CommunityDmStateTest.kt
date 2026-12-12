package com.cruxcoach.android.communityclient

import com.cruxcoach.android.communityclient.DmFixtures.JONAS
import com.cruxcoach.android.communityclient.DmFixtures.LENA
import com.cruxcoach.android.communityclient.DmFixtures.ME
import com.cruxcoach.android.communityclient.DmFixtures.MIRA
import com.cruxcoach.android.communityclient.DmFixtures.MIRA_DM
import com.cruxcoach.android.communityclient.DmFixtures.PAUL
import com.cruxcoach.android.communityclient.DmFixtures.PAUL_DM
import com.cruxcoach.android.communityclient.DmFixtures.PROFILES
import com.cruxcoach.android.communityclient.DmFixtures.ROOMS
import com.cruxcoach.android.communityclient.DmFixtures.SANNE
import com.cruxcoach.android.communityclient.DmFixtures.TEAM_DM
import com.cruxcoach.android.communityclient.DmFixtures.TOBI
import com.cruxcoach.android.communityclient.DmFixtures.UNREAD
import com.cruxcoach.communityclient.ChannelType
import com.cruxcoach.communityclient.CommunityMessage
import com.cruxcoach.communityclient.NotifyRoom
import com.cruxcoach.communityclient.RoomUnread
import com.cruxcoach.communityclient.RoomsState
import com.cruxcoach.communityclient.SessionState
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What the DM screens show, decided outside Compose: names, the picker, the list's "Direct", a DM's menu. */
class CommunityDmStateTest {
    private val looks = DmFixtures.looks()

    @Test
    fun aOneToOneDm_isNamedAfterTheOtherPerson_aGroupAfterThreeWithTheRestCounted() {
        val mira = looks.getValue(MIRA_DM)
        assertEquals("Mira Stein", mira.title)
        assertFalse(mira.group)
        assertEquals(MIRA, mira.person)
        assertEquals("Mira Stein", mira.personLabel)

        val team = looks.getValue(TEAM_DM)
        // Sorted by name; the user is never in the name.
        assertEquals("Jonas Berg, Léna Kraft, Sanne Ost, +1 more", team.title)
        assertTrue(team.group)
        assertNull(team.person)

        assertTrue(looks.getValue(PAUL_DM).stranger)
        assertFalse(mira.stranger)
        // Without a profile: a short key, never empty.
        val nameless = dmLooks(ROOMS.rooms, emptyMap(), ME).getValue(MIRA_DM)
        assertTrue(nameless.title.startsWith("npub1"), nameless.title)
    }

    @Test
    fun thePicker_offersEveryoneButTheUserHiddenPeopleAndTheGroupsMembers_namedFirst() {
        val everyone = pickablePeople(ROOMS.people + "0c".repeat(32), PROFILES, ME, hidden = setOf(TOBI))
        assertEquals(listOf(JONAS, LENA, MIRA, PAUL, SANNE, "0c".repeat(32)), everyone.map { it.pubkey })
        assertFalse(everyone.any { it.pubkey == ME })

        val adding = pickablePeople(ROOMS.people, PROFILES, ME, hidden = emptySet(), exclude = setOf(ME, JONAS, LENA, TOBI, SANNE))
        assertEquals(listOf(MIRA, PAUL), adding.map { it.pubkey })
    }

    @Test
    fun thePicker_searchesNamesWithoutCaseOrAccents_andTakesAtMostEight() {
        val all = pickablePeople(ROOMS.people, PROFILES, ME, hidden = emptySet())
        assertEquals(listOf(LENA), buildPicker(all, PickerChoices(query = "lena")).people.map { it.pubkey })
        assertEquals(listOf(JONAS), buildPicker(all, PickerChoices(query = " BERG ")).people.map { it.pubkey })
        assertEquals(emptyList(), buildPicker(all, PickerChoices(query = "xyz")).people)

        var choices = PickerChoices()
        (1..10).forEach { choices = choices.toggle("%064x".format(it)) }
        assertEquals(8, choices.picked.size)
        assertEquals(8, choices.limit)
        // Taken out again, one more fits.
        choices = choices.toggle("%064x".format(1)).toggle("%064x".format(9))
        assertEquals(8, choices.picked.size)
        assertTrue("%064x".format(9) in choices.picked)

        val picked = buildPicker(all, PickerChoices(picked = listOf(PAUL, MIRA), limit = 2))
        assertEquals(listOf("Paul Fink", "Mira Stein"), picked.picked.map { it.name })
        assertTrue(picked.full)
    }

    @Test
    fun theList_putsDmsUnderDirect_byName_withoutHiddenOnes_andShowsDirectEmptyOnceLoaded() {
        val state = buildListState(ROOMS, UNREAD, RoomPrefs(), SessionState.Ready, dmLooks = looks)
        assertEquals(listOf("Jonas Berg, Léna Kraft, Sanne Ost, +1 more", "Mira Stein", "Paul Fink"), state.dms.map { it.name })
        assertEquals(listOf(5L, 2L, 1L), state.dms.map { it.unread })
        assertFalse(state.dms.first().mentioned, "every DM message is for the user: no \"@\"")
        assertEquals(listOf("boulder-treff", "Training"), state.rooms.map { it.name })
        assertEquals(listOf("Ideen"), state.forums.map { it.name })
        assertTrue(state.showDms)

        val hidden = ROOMS.copy(rooms = ROOMS.rooms.map { if (it.channel.id == MIRA_DM) it.copy(dmHidden = true) else it })
        assertEquals(listOf(TEAM_DM, PAUL_DM), buildListState(hidden, UNREAD, RoomPrefs(), SessionState.Ready, dmLooks = looks).dms.map { it.id })

        val noDms = ROOMS.copy(rooms = ROOMS.rooms.filter { it.channel.type != ChannelType.DM })
        val empty = buildListState(noDms, emptyMap(), RoomPrefs(), SessionState.Ready)
        assertTrue(empty.showDms, "\"+\" is there before the first DM")
        assertFalse(buildListState(RoomsState(loading = true), emptyMap(), RoomPrefs(), SessionState.Ready).showDms)
        assertFalse(buildListState(noDms, emptyMap(), RoomPrefs(), SessionState.Ready, RoomListChoices(filter = RoomFilter.UNREAD)).showDms)
    }

    @Test
    fun aHiddenDm_lightsNoDot_andAFailedHideNamesTheDmWithoutHash() {
        val hidden = ROOMS.rooms.map { if (it.channel.id == MIRA_DM) it.copy(dmHidden = true) else it }
        assertFalse(hasUnreadForDot(hidden, mapOf(MIRA_DM to UNREAD.getValue(MIRA_DM)), emptySet()))
        assertTrue(hasUnreadForDot(ROOMS.rooms, mapOf(MIRA_DM to UNREAD.getValue(MIRA_DM)), emptySet()))
        // Muted: a "mention" in a DM (Buzz apps tag its people) lights nothing; in a room it does.
        assertFalse(hasUnreadForDot(ROOMS.rooms, mapOf(TEAM_DM to UNREAD.getValue(TEAM_DM)), setOf(TEAM_DM)))
        assertTrue(hasUnreadForDot(ROOMS.rooms, mapOf("training" to RoomUnread(3, mentioned = true)), setOf("training")))

        // No Leave for a DM, also not when asked for one (Buzz offers none: the same people would open the old DM).
        assertNull(buildListState(ROOMS, UNREAD, RoomPrefs(), SessionState.Ready, RoomListChoices(confirmLeave = TEAM_DM), dmLooks = looks).confirmLeave)

        val failure = RoomActionFailure(RoomAction.HIDE, MIRA_DM, PublishError.REFUSED)
        val state = buildListState(ROOMS, UNREAD, RoomPrefs(), SessionState.Ready, RoomListChoices(failure = failure), dmLooks = looks)
        assertTrue(state.failureIsDm)
        assertEquals("Mira Stein", state.failureRoom)
    }

    @Test
    fun aDmsScreen_offersHideToAll_addToGroups_andNamesTheStranger() {
        val one = buildDmInfo(DmFixtures.miraDm, looks.getValue(MIRA_DM), DmChoices(), emptyList())!!
        assertFalse(one.canAdd)
        assertNull(one.stranger)

        val group = buildDmInfo(DmFixtures.teamDm, looks.getValue(TEAM_DM), DmChoices(), emptyList())!!
        assertTrue(group.canAdd)

        val stranger = buildDmInfo(DmFixtures.paulDm, looks.getValue(PAUL_DM), DmChoices(), emptyList())!!
        assertEquals(PAUL, stranger.stranger)

        assertNull(buildDmInfo(DmFixtures.room("x", "boulder-treff"), looks.getValue(MIRA_DM), DmChoices(), emptyList()))
    }

    @Test
    fun theBackgroundCheck_asksAboutDmsToo_withoutAName() {
        val rooms = notifyRoomsOf(ROOMS.rooms + DmFixtures.room("open", "Offen").copy(isMember = false))
        assertEquals(NotifyRoom(MIRA_DM, "", "dm"), rooms.single { it.id == MIRA_DM })
        assertEquals(NotifyRoom(DmFixtures.ROOM, "boulder-treff", "stream"), rooms.single { it.id == DmFixtures.ROOM })
        assertFalse(rooms.any { it.id == "open" })
        assertEquals(6, rooms.size)
    }

    @Test
    fun message_isOfferedOnOthersMessagesOnly_whereADmCanOpen() {
        fun msg(author: String) = CommunityMessage("%064x".format(author.hashCode()), DmFixtures.ROOM, author, 1L, 9, "Hallo", thread = null, isBroadcast = false, mentions = emptyList())
        assertEquals(
            listOf(MessageAction.REPLY, MessageAction.COPY, MessageAction.MESSAGE, MessageAction.REPORT, MessageAction.HIDE),
            messageActions(msg(MIRA), ME, myRole = "member", canReply = true, canMessage = true),
        )
        assertFalse(MessageAction.MESSAGE in messageActions(msg(MIRA), ME, myRole = "member", canReply = true))
        assertFalse(MessageAction.MESSAGE in messageActions(msg(ME), ME, myRole = "member", canReply = true, canMessage = true))
    }
}
