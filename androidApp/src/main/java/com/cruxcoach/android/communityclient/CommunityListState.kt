package com.cruxcoach.android.communityclient

import com.cruxcoach.communityclient.ChannelType
import com.cruxcoach.communityclient.RoomListItem
import com.cruxcoach.communityclient.RoomUnread
import com.cruxcoach.communityclient.RoomsState
import com.cruxcoach.communityclient.SessionState
import java.text.Collator
import java.util.Locale

/** Which rows the room list shows. */
enum class RoomFilter { ALL, UNREAD }

/** A connection problem, shown as a chip above the list; none while connected. */
enum class ConnectionProblem { CONNECTING, OFFLINE }

/** What the user did to a room from the list. */
enum class RoomAction { JOIN, LEAVE }

/**
 * One row of the room list. There is no last-message line: the client keeps only ids and times
 * of unread messages, and a preview would need a query per room.
 */
data class RoomRow(
    val id: String,
    val name: String,
    /** The room type as the room screen's route takes it (`stream`, `forum`, …). */
    val type: String,
    val isForum: Boolean,
    val isPrivate: Boolean,
    val isMember: Boolean,
    val unread: Long = 0,
    /** An unread message names the user. */
    val mentioned: Boolean = false,
    val favorite: Boolean = false,
    val muted: Boolean = false,
)

/** A join or leave the relay did not take, until the user tries again or dismisses it. */
data class RoomActionFailure(val action: RoomAction, val roomId: String, val error: PublishError)

/** Everything the room list screen shows. The view model builds it; the screen keeps no state. */
data class CommunityListState(
    val favorites: List<RoomRow> = emptyList(),
    val rooms: List<RoomRow> = emptyList(),
    val forums: List<RoomRow> = emptyList(),
    /** Open rooms the user is not in. Folded away unless [moreOpen]; left out with the unread filter. */
    val more: List<RoomRow> = emptyList(),
    val moreOpen: Boolean = false,
    val filter: RoomFilter = RoomFilter.ALL,
    val connection: ConnectionProblem? = null,
    /** The first list is still on its way. */
    val loading: Boolean = false,
    /** The user pulled the list down and it is loading again. */
    val refreshing: Boolean = false,
    /** Loading the rooms failed while connected; "Retry" loads them again. */
    val loadFailed: Boolean = false,
    /** A room the user is in has unread messages: "Mark all read" has something to do. */
    val anyUnread: Boolean = false,
    /** Rooms with a join or leave on its way. */
    val busy: Set<String> = emptySet(),
    val failure: RoomActionFailure? = null,
    /** The room whose long-press menu is open. */
    val menuFor: String? = null,
    /** The room the user is asked about before leaving it. */
    val confirmLeave: RoomRow? = null,
) {
    /** No row to show: no rooms yet, or nothing unread with the filter on. */
    val isEmpty: Boolean get() = favorites.isEmpty() && rooms.isEmpty() && forums.isEmpty() && more.isEmpty()
}

/** What the user chose on the list screen; the view model keeps it. */
data class RoomListChoices(
    val filter: RoomFilter = RoomFilter.ALL,
    val moreOpen: Boolean = false,
    val refreshing: Boolean = false,
    val busy: Set<String> = emptySet(),
    val failure: RoomActionFailure? = null,
    val menuFor: String? = null,
    val confirmLeave: String? = null,
)

/**
 * Sorts the client's rooms into the list's sections: favourites, rooms, forums, each by name
 * (case and accents aside), then the open rooms the user may join. With the unread filter only
 * rooms with unread messages show, muted ones included (they keep their count).
 */
internal fun buildListState(
    rooms: RoomsState,
    unread: Map<String, RoomUnread>,
    prefs: RoomPrefs,
    session: SessionState,
    choices: RoomListChoices = RoomListChoices(),
): CommunityListState {
    val collator = Collator.getInstance(Locale.ROOT).apply { strength = Collator.SECONDARY }
    val byName = Comparator<RoomRow> { a, b -> collator.compare(a.name, b.name) }.thenBy { it.id }
    val rows = rooms.rooms.map { it.toRow(unread[it.channel.id], prefs) }
    val mine = rows.filter { it.isMember }
    val shown = mine.filter { choices.filter == RoomFilter.ALL || it.unread > 0 }
    val connection = connectionProblem(session)
    return CommunityListState(
        favorites = shown.filter { it.favorite }.sortedWith(byName),
        rooms = shown.filter { !it.favorite && !it.isForum }.sortedWith(byName),
        forums = shown.filter { !it.favorite && it.isForum }.sortedWith(byName),
        more = if (choices.filter == RoomFilter.ALL) rows.filter { !it.isMember }.sortedWith(byName) else emptyList(),
        moreOpen = choices.moreOpen,
        filter = choices.filter,
        connection = connection,
        loading = rooms.loading && rooms.rooms.isEmpty(),
        refreshing = choices.refreshing,
        // Offline, the chip says it all, and the list loads again once connected.
        loadFailed = rooms.error != null && !rooms.loading && connection == null,
        anyUnread = mine.any { it.unread > 0 },
        busy = choices.busy,
        failure = choices.failure,
        menuFor = choices.menuFor?.takeIf { id -> mine.any { it.id == id } },
        confirmLeave = choices.confirmLeave?.let { id -> mine.firstOrNull { it.id == id } },
    )
}

private fun RoomListItem.toRow(unread: RoomUnread?, prefs: RoomPrefs): RoomRow {
    val id = channel.id
    // A room the user is not in has no count (the client counts member rooms only).
    val counted = unread?.takeIf { isMember }
    return RoomRow(
        id = id,
        name = channel.name,
        type = channel.type.wire,
        isForum = channel.type == ChannelType.FORUM,
        isPrivate = channel.isPrivate,
        isMember = isMember,
        unread = counted?.count ?: 0,
        mentioned = counted?.let { it.mentioned && it.count > 0 } ?: false,
        favorite = isMember && id in prefs.favorites,
        muted = isMember && id in prefs.muted,
    )
}

/** The chip above the list: none while connected (or when the key is no member, which has its own pane). */
internal fun connectionProblem(session: SessionState): ConnectionProblem? = when (session) {
    SessionState.Ready, is SessionState.NotMember -> null
    is SessionState.Offline -> ConnectionProblem.OFFLINE
    SessionState.Idle, SessionState.Connecting, SessionState.Authenticating -> ConnectionProblem.CONNECTING
}

/** The dot at Settings → Community: a room the user is in and did not mute has unread messages. */
internal fun hasUnreadForDot(rooms: List<RoomListItem>, unread: Map<String, RoomUnread>, muted: Set<String>): Boolean =
    rooms.any { it.isMember && it.channel.id !in muted && (unread[it.channel.id]?.count ?: 0) > 0 }

/**
 * "Mark all read": every room the user is in that has unread messages is read up to [now]
 * through [markRead] (the client's room mark). Returns those rooms.
 */
internal fun markAllRoomsRead(
    rooms: List<RoomListItem>,
    unread: Map<String, RoomUnread>,
    now: Long,
    markRead: (channelId: String, at: Long) -> Unit,
): List<String> {
    val ids = rooms.filter { it.isMember && (unread[it.channel.id]?.count ?: 0) > 0 }.map { it.channel.id }
    ids.forEach { markRead(it, now) }
    return ids
}
