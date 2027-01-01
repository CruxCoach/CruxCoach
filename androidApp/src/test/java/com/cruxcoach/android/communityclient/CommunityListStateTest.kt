package com.cruxcoach.android.communityclient

import com.cruxcoach.communityclient.ChannelType
import com.cruxcoach.communityclient.CommunityChannel
import com.cruxcoach.communityclient.RoomListItem
import com.cruxcoach.communityclient.RoomUnread
import com.cruxcoach.communityclient.RoomsState
import com.cruxcoach.communityclient.SessionState
import com.cruxcoach.communityclient.SignerProblem
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CommunityListStateTest {
    private fun room(
        id: String,
        name: String,
        member: Boolean = true,
        type: ChannelType = ChannelType.STREAM,
        private: Boolean = false,
        onlyOwner: Boolean = false,
    ) =
        RoomListItem(
            CommunityChannel(
                id = id, name = name, type = type, about = "", topic = null, isPrivate = private, isHidden = false,
                isArchived = false, joinRole = null, labels = emptyList(), creator = null, createdAt = null, revisionAt = 1,
            ),
            isMember = member,
            lastActivityAt = null,
            onlyOwner = onlyOwner,
        )

    private val rooms = RoomsState(
        loading = false,
        firstListAfterSeconds = 1.2,
        rooms = listOf(
            room("r-zebra", "Zebra"),
            room("r-alpha", "alpha"),
            room("r-beta", "Beta"),
            room("r-umlaut", "Ärger"),
            room("r-fav", "Training"),
            room("f-ideas", "ideas", type = ChannelType.FORUM),
            room("f-qa", "Q&A", type = ChannelType.FORUM),
            room("o-spray", "Spraywall", member = false),
            room("o-hang", "hangboard", member = false),
            room("o-forum", "Archive talk", member = false, type = ChannelType.FORUM),
        ),
    )
    private val unread = mapOf(
        "r-zebra" to RoomUnread(120, mentioned = false),
        "r-beta" to RoomUnread(2, mentioned = true),
        "r-alpha" to RoomUnread(0, mentioned = false),
        "f-qa" to RoomUnread(5, mentioned = false),
        "r-fav" to RoomUnread(3, mentioned = false),
        // A room the user is not in has no count, even if one was left over.
        "o-spray" to RoomUnread(4, mentioned = true),
    )
    private val prefs = RoomPrefs(favorites = setOf("r-fav", "o-hang"), muted = setOf("r-zebra"))

    private fun ids(rows: List<RoomRow>) = rows.map { it.id }

    /** The "i" in "More rooms" shows it; its lines are paragraphs, as the explanation dialog takes them. */
    @Test
    fun aRoomSaysWhatItIsAbout() {
        fun about(text: String) = RoomsState(rooms = listOf(room("o", "knot", member = false).let { it.copy(channel = it.channel.copy(about = text)) }))
            .let { buildListState(it, emptyMap(), RoomPrefs(), SessionState.Ready).more.single().about }
        assertEquals("Discuss Knot.\n\nA party game.", about(" Discuss Knot.\n\n\n A party game. \n"))
        assertEquals("", about(" \n "))
    }

    @Test
    fun sections_favouritesFirst_thenRoomsAndForumsByName_thenTheOpenRooms() {
        val state = buildListState(rooms, unread, prefs, SessionState.Ready)
        assertEquals(listOf("r-fav"), ids(state.favorites))
        // Case-insensitive, and Ä next to A rather than after Z.
        assertEquals(listOf("r-alpha", "r-umlaut", "r-beta", "r-zebra"), ids(state.rooms))
        assertEquals(listOf("f-ideas", "f-qa"), ids(state.forums))
        // A favourite the user is not in stays with the open rooms, without the star.
        assertEquals(listOf("o-forum", "o-hang", "o-spray"), ids(state.more))
        assertTrue(state.more.none { it.favorite || it.unread > 0 || it.mentioned })
        assertFalse(state.moreOpen)
        assertTrue(state.anyUnread)
        assertNull(state.connection)
        assertFalse(state.loading)
    }

    @Test
    fun aPen_marksTheRoomsWithUnsentText_onlyWhereTheUserIsIn() {
        val state = buildListState(rooms, unread, prefs, SessionState.Ready, RoomListChoices(moreOpen = true), draftRooms = setOf("r-beta", "r-fav", "o-spray", "gone"))
        val all = state.favorites + state.rooms + state.forums + state.dms + state.more
        assertEquals(setOf("r-beta", "r-fav"), all.filter { it.draft }.map { it.id }.toSet())
        assertTrue(buildListState(rooms, unread, prefs, SessionState.Ready).let { s -> (s.favorites + s.rooms).none { it.draft } })
    }

    @Test
    fun rows_carryCountMentionAndMute() {
        val state = buildListState(rooms, unread, prefs, SessionState.Ready)
        val zebra = state.rooms.single { it.id == "r-zebra" }
        assertEquals(120, zebra.unread)
        assertTrue(zebra.muted)
        assertEquals("99+", unreadLabel(zebra.unread))
        assertEquals("99", unreadLabel(99))
        val beta = state.rooms.single { it.id == "r-beta" }
        assertTrue(beta.mentioned)
        assertEquals("stream", beta.type)
        assertEquals("forum", state.forums.first().type)
    }

    /** A row carries the room's notification level; mute wins, and a room the user is not in has none. */
    @Test
    fun rows_carryTheNotificationLevel() {
        val chosen = prefs.copy(loud = setOf("r-beta", "r-zebra", "o-spray"))
        val state = buildListState(rooms, unread, chosen, SessionState.Ready)
        val beta = state.rooms.single { it.id == "r-beta" }
        assertTrue(beta.loud)
        assertEquals(RoomNotifyLevel.ALL, beta.notifyLevel)
        val zebra = state.rooms.single { it.id == "r-zebra" }
        assertFalse(zebra.loud, "muted wins")
        assertEquals(RoomNotifyLevel.MUTED, zebra.notifyLevel)
        assertEquals(RoomNotifyLevel.MENTIONS, state.rooms.single { it.id == "r-alpha" }.notifyLevel)
        assertFalse(state.more.single { it.id == "o-spray" }.loud)
    }

    @Test
    fun unreadFilter_showsOnlyRoomsWithUnread_mutedIncluded_andNoOpenRooms() {
        val state = buildListState(rooms, unread, prefs, SessionState.Ready, RoomListChoices(filter = RoomFilter.UNREAD, moreOpen = true))
        assertEquals(listOf("r-fav"), ids(state.favorites))
        assertEquals(listOf("r-beta", "r-zebra"), ids(state.rooms))
        assertEquals(listOf("f-qa"), ids(state.forums))
        assertTrue(state.more.isEmpty())
        assertEquals(RoomFilter.UNREAD, state.filter)

        val allRead = buildListState(rooms, emptyMap(), prefs, SessionState.Ready, RoomListChoices(filter = RoomFilter.UNREAD))
        assertTrue(allRead.isEmpty)
        assertFalse(allRead.anyUnread)
    }

    @Test
    fun dot_ignoresMutedRoomsAndRoomsTheUserIsNotIn() {
        val list = rooms.rooms
        assertTrue(hasUnreadForDot(list, unread, prefs.muted))
        // Only the muted room (and a room the user is not in) has unread: no dot.
        val onlyMuted = mapOf("r-zebra" to RoomUnread(120, false), "o-spray" to RoomUnread(4, true))
        assertFalse(hasUnreadForDot(list, onlyMuted, setOf("r-zebra")))
        assertTrue(hasUnreadForDot(list, onlyMuted, emptySet()))
        assertFalse(hasUnreadForDot(list, mapOf("r-alpha" to RoomUnread(0, false)), emptySet()))
    }

    /** As in the Buzz apps, a mention gets past mute: the muted room lights the dot then. */
    @Test
    fun dot_lightsForAMentionInAMutedRoom() {
        val mentioned = mapOf("r-zebra" to RoomUnread(3, mentioned = true))
        assertTrue(hasUnreadForDot(rooms.rooms, mentioned, setOf("r-zebra")))
        // Read meanwhile: an old mention flag without a count lights nothing.
        assertFalse(hasUnreadForDot(rooms.rooms, mapOf("r-zebra" to RoomUnread(0, mentioned = true)), setOf("r-zebra")))
        // In a room the user is not in, a mention lights nothing either.
        assertFalse(hasUnreadForDot(rooms.rooms, mapOf("o-spray" to RoomUnread(1, mentioned = true)), emptySet()))
    }

    /**
     * "Mark all read" reads up to the newest message not dated after now. A room whose unread
     * messages all are dated after now has nothing to read yet, so the button is not left on
     * with nothing to do.
     */
    @Test
    fun markAllRead_isOn_onlyWhileARoomHasMessagesDatedUpToNow() {
        val now = 1_800_000_000L
        val one = mapOf("r-beta" to RoomUnread(1, mentioned = false, oldestAt = now - 60))
        assertTrue(buildListState(rooms, one, prefs, SessionState.Ready, now = now).anyUnread)
        // A sender's clock ahead of this phone's: the message is dated two minutes from now.
        val ahead = mapOf("r-beta" to RoomUnread(1, mentioned = false, oldestAt = now + 120))
        val state = buildListState(rooms, ahead, prefs, SessionState.Ready, now = now)
        assertFalse(state.anyUnread)
        // The room still shows its count; once the phone's clock passes the message, the button works.
        assertEquals(1, state.rooms.single { it.id == "r-beta" }.unread)
        assertTrue(buildListState(rooms, ahead, prefs, SessionState.Ready, now = now + 120).anyUnread)
    }

    @Test
    fun connectionChip_onlyWhileNotConnected() {
        assertNull(connectionProblem(SessionState.Ready))
        assertNull(connectionProblem(SessionState.NotMember("restricted: not a relay member")))
        assertEquals(ConnectionProblem.OFFLINE, connectionProblem(SessionState.Offline("network down", 5)))
        assertEquals(ConnectionProblem.SIGN_REFUSED, connectionProblem(SessionState.Offline("refused", null, SignerProblem.REFUSED)))
        assertEquals(ConnectionProblem.SIGN_NO_ANSWER, connectionProblem(SessionState.Offline("no answer", null, SignerProblem.NO_ANSWER)))
        assertEquals(ConnectionProblem.CONNECTING, connectionProblem(SessionState.Connecting))
        assertEquals(ConnectionProblem.CONNECTING, connectionProblem(SessionState.Authenticating))
        assertEquals(ConnectionProblem.CONNECTING, connectionProblem(SessionState.Idle))

        // Offline, the chip replaces "Rooms not loaded"; connected, the failed load shows.
        val failed = rooms.copy(error = "timeout: no answer from the relay")
        assertFalse(buildListState(failed, unread, prefs, SessionState.Offline("down", 1)).loadFailed)
        assertTrue(buildListState(failed, unread, prefs, SessionState.Ready).loadFailed)
        // The first list on its way: under the Connecting chip that chip says it, connected a spinner does.
        assertFalse(buildListState(RoomsState(), emptyMap(), RoomPrefs(), SessionState.Connecting).loading)
        assertTrue(buildListState(RoomsState(), emptyMap(), RoomPrefs(), SessionState.Ready).loading)
    }

    /** Offline before the first list (the relay key did not come): the chip only, no "No rooms yet". */
    @Test
    fun offlineBeforeTheFirstList_isNoEmptyList() {
        val noKey = RoomsState(loading = false, error = "the community server did not name its key; trying again")
        val state = buildListState(noKey, emptyMap(), RoomPrefs(), SessionState.Offline("network down", 2))
        assertEquals(ConnectionProblem.OFFLINE, state.connection)
        assertFalse(state.listLoaded)
        assertFalse(state.loading, "the chip says why, no spinner under it")
        assertFalse(state.loadFailed)
        assertTrue(state.isEmpty)
    }

    /** Connected, but the first list failed: "Rooms not loaded" with Retry, nothing else. */
    @Test
    fun aFailedFirstLoad_whileConnected_isRoomsNotLoaded() {
        val state = buildListState(RoomsState(loading = false, error = "timeout: no answer from the relay"), emptyMap(), RoomPrefs(), SessionState.Ready)
        assertTrue(state.loadFailed)
        assertFalse(state.listLoaded)
        assertFalse(state.loading)
        assertNull(state.connection)
    }

    /** A list that loaded and holds no room is an empty list, which the screen may say. */
    @Test
    fun anEmptyListThatLoaded_isLoaded() {
        val state = buildListState(RoomsState(loading = false, firstListAfterSeconds = 0.8), emptyMap(), RoomPrefs(), SessionState.Ready)
        assertTrue(state.listLoaded)
        assertTrue(state.isEmpty)
        assertFalse(state.loading)
        assertFalse(state.loadFailed)
        // It stays loaded while it loads again, and after a failed reload.
        assertTrue(buildListState(RoomsState(loading = true, firstListAfterSeconds = 0.8), emptyMap(), RoomPrefs(), SessionState.Ready).listLoaded)
    }

    /** The only owner cannot leave: the row carries it (the menu leaves Leave out), and no leave question comes. */
    @Test
    fun theOnlyOwner_isNotAskedToLeave() {
        val owned = rooms.copy(rooms = rooms.rooms + room("r-own", "Ansagen", onlyOwner = true))
        val state = buildListState(owned, unread, prefs, SessionState.Ready, RoomListChoices(confirmLeave = "r-own"))
        assertTrue(state.rooms.single { it.id == "r-own" }.onlyOwner)
        assertFalse(state.rooms.single { it.id == "r-beta" }.onlyOwner)
        assertNull(state.confirmLeave)
    }

    /** A failed join or leave goes once the list shows it happened after all, and names its room. */
    @Test
    fun aFailure_namesItsRoom_andGoesOnceTheListSettledIt() {
        val leaveFailed = RoomListChoices(failure = RoomActionFailure(RoomAction.LEAVE, "r-beta", PublishError.NETWORK))
        val shown = buildListState(rooms, unread, prefs, SessionState.Ready, leaveFailed)
        assertEquals("r-beta", shown.failure?.roomId)
        assertEquals("Beta", shown.failureRoom)
        // The leave went through after all (the OK was lost): the room is no member room any more.
        val left = rooms.copy(rooms = rooms.rooms.map { if (it.channel.id == "r-beta") it.copy(isMember = false) else it })
        assertNull(buildListState(left, unread, prefs, SessionState.Ready, leaveFailed).failure)

        val joinFailed = RoomListChoices(failure = RoomActionFailure(RoomAction.JOIN, "o-spray", PublishError.NETWORK))
        assertEquals("Spraywall", buildListState(rooms, unread, prefs, SessionState.Ready, joinFailed).failureRoom)
        val joined = rooms.copy(rooms = rooms.rooms.map { if (it.channel.id == "o-spray") it.copy(isMember = true) else it })
        assertNull(buildListState(joined, unread, prefs, SessionState.Ready, joinFailed).failure)
        assertEquals("", buildListState(joined, unread, prefs, SessionState.Ready, joinFailed).failureRoom)
    }

    @Test
    fun menuAndLeaveQuestion_onlyForRoomsTheUserIsIn() {
        val choices = RoomListChoices(menuFor = "r-beta", confirmLeave = "f-qa")
        val state = buildListState(rooms, unread, prefs, SessionState.Ready, choices)
        assertEquals("r-beta", state.menuFor)
        assertEquals("f-qa", state.confirmLeave?.id)
        // Left meanwhile (now an open room) or gone: no menu, no question.
        val gone = buildListState(rooms, unread, prefs, SessionState.Ready, RoomListChoices(menuFor = "o-spray", confirmLeave = "missing"))
        assertNull(gone.menuFor)
        assertNull(gone.confirmLeave)
        // With the unread filter, a room read meanwhile leaves the list: its menu must not come back with it.
        val read = buildListState(rooms, emptyMap(), prefs, SessionState.Ready, RoomListChoices(filter = RoomFilter.UNREAD, menuFor = "r-beta"))
        assertNull(read.menuFor)
    }
}
