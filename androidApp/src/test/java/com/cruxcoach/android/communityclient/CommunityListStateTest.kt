package com.cruxcoach.android.communityclient

import com.cruxcoach.communityclient.ChannelType
import com.cruxcoach.communityclient.CommunityChannel
import com.cruxcoach.communityclient.RoomListItem
import com.cruxcoach.communityclient.RoomUnread
import com.cruxcoach.communityclient.RoomsState
import com.cruxcoach.communityclient.SessionState
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CommunityListStateTest {
    private fun room(id: String, name: String, member: Boolean = true, type: ChannelType = ChannelType.STREAM, private: Boolean = false) =
        RoomListItem(
            CommunityChannel(
                id = id, name = name, type = type, about = "", topic = null, isPrivate = private, isHidden = false,
                isArchived = false, joinRole = null, labels = emptyList(), creator = null, createdAt = null, revisionAt = 1,
            ),
            isMember = member,
            lastActivityAt = null,
        )

    private val rooms = RoomsState(
        loading = false,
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

    @Test
    fun markAllRead_marksEveryMemberRoomWithUnread_upToNow() {
        val marked = mutableListOf<Pair<String, Long>>()
        val result = markAllRoomsRead(rooms.rooms, unread, now = 1_800_000_000) { id, at -> marked += id to at }
        val expected = listOf("r-zebra", "r-beta", "r-fav", "f-qa")
        assertEquals(expected, result)
        assertEquals(expected.map { it to 1_800_000_000L }, marked)
    }

    @Test
    fun connectionChip_onlyWhileNotConnected() {
        assertNull(connectionProblem(SessionState.Ready))
        assertNull(connectionProblem(SessionState.NotMember("restricted: not a relay member")))
        assertEquals(ConnectionProblem.OFFLINE, connectionProblem(SessionState.Offline("network down", 5)))
        assertEquals(ConnectionProblem.CONNECTING, connectionProblem(SessionState.Connecting))
        assertEquals(ConnectionProblem.CONNECTING, connectionProblem(SessionState.Authenticating))
        assertEquals(ConnectionProblem.CONNECTING, connectionProblem(SessionState.Idle))

        // Offline, the chip replaces "Rooms not loaded"; connected, the failed load shows.
        val failed = rooms.copy(error = "timeout: no answer from the relay")
        assertFalse(buildListState(failed, unread, prefs, SessionState.Offline("down", 1)).loadFailed)
        assertTrue(buildListState(failed, unread, prefs, SessionState.Ready).loadFailed)
        assertTrue(buildListState(RoomsState(), emptyMap(), RoomPrefs(), SessionState.Connecting).loading)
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
    }
}
