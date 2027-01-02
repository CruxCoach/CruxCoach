package com.cruxcoach.android.communityclient

import com.cruxcoach.communityclient.ChannelType
import com.cruxcoach.communityclient.RoomListItem
import com.cruxcoach.communityclient.RoomUnread
import com.cruxcoach.communityclient.RoomsState
import com.cruxcoach.communityclient.SessionState
import com.cruxcoach.communityclient.SignerProblem
import java.text.Collator
import java.util.Locale

/** Which rows the room list shows. */
enum class RoomFilter { ALL, UNREAD }

/** A connection problem, shown as a chip above the list; none while connected. */
enum class ConnectionProblem { CONNECTING, OFFLINE, SIGN_REFUSED, SIGN_NO_ANSWER }

/** What the user did to a room from the list: join, leave, or hide a DM. */
enum class RoomAction { JOIN, LEAVE, HIDE }

/**
 * One row of the room list. A DM's row has its newest message as a second line ([DmLook.last], from
 * [com.cruxcoach.communityclient.CommunityClient.dmLastMessages]); a room's has none.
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
    /** The room notifies for every message ("all"); never together with [muted], never a DM. */
    val loud: Boolean = false,
    /** The user is the room's only owner: the relay refuses the leave, so the menu does not offer it. */
    val onlyOwner: Boolean = false,
    /** A DM: its look (name, avatar or group symbol, "New"); null for a room. */
    val dm: DmLook? = null,
    /** The room's or DM's composer has text the user has not sent ([CommunityDrafts]). */
    val draft: Boolean = false,
    /** What the room is about, its lines as paragraphs; empty without a description, and for a DM. */
    val about: String = "",
) {
    /** What the room notifies for, as its menu ticks it. */
    val notifyLevel: RoomNotifyLevel
        get() = when {
            muted -> RoomNotifyLevel.MUTED
            loud -> RoomNotifyLevel.ALL
            else -> RoomNotifyLevel.MENTIONS
        }
}

/** A join or leave the relay did not take, until the user tries again or dismisses it. */
data class RoomActionFailure(val action: RoomAction, val roomId: String, val error: PublishError)

/** Everything the room list screen shows. The view model builds it; the screen keeps no state. */
data class CommunityListState(
    val favorites: List<RoomRow> = emptyList(),
    val rooms: List<RoomRow> = emptyList(),
    val forums: List<RoomRow> = emptyList(),
    /** The user's DMs, without the hidden ones. */
    val dms: List<RoomRow> = emptyList(),
    /** The "Direct" section shows, with its "+": also without DMs, unless the unread filter leaves none. */
    val showDms: Boolean = false,
    /** Open rooms the user is not in. Folded away unless [moreOpen]; left out with the unread filter. */
    val more: List<RoomRow> = emptyList(),
    val moreOpen: Boolean = false,
    val filter: RoomFilter = RoomFilter.ALL,
    val connection: ConnectionProblem? = null,
    /** A list came from the relay once: only then may the screen say there are no rooms. */
    val listLoaded: Boolean = false,
    /** The first list is on its way and no chip or message says why it is not there yet. */
    val loading: Boolean = false,
    /** The user pulled the list down and it is loading again. */
    val refreshing: Boolean = false,
    /** Loading the rooms failed while connected; "Retry" loads them again. */
    val loadFailed: Boolean = false,
    /** A room the user is in has unread messages "Mark all read" may read: it has something to do. */
    val anyUnread: Boolean = false,
    /** Rooms with a join or leave on its way. */
    val busy: Set<String> = emptySet(),
    val failure: RoomActionFailure? = null,
    /** The name of [failure]'s room, for its line. */
    val failureRoom: String = "",
    /** The room whose long-press menu is open. */
    val menuFor: String? = null,
    /** The room the user is asked about before leaving it. */
    val confirmLeave: RoomRow? = null,
    /** [failure]'s room is a DM: its line names it without "#". */
    val failureIsDm: Boolean = false,
    /** The people picker for a new DM, while open. */
    val picker: PeoplePicker? = null,
    /** A DM the picker opened: the screen goes there once. */
    val openDm: String? = null,
) {
    /** No row to show: no rooms yet, or nothing unread with the filter on. */
    val isEmpty: Boolean get() = favorites.isEmpty() && rooms.isEmpty() && forums.isEmpty() && dms.isEmpty() && more.isEmpty()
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
 * Sorts the client's rooms into the list's sections: favourites, rooms, forums, DMs (without the
 * hidden ones, named by [dmLooks], their newest message first ([DmLook.activityAt])), the others
 * by name (case and accents aside), then the open rooms
 * the user may join. With the unread filter only rooms with unread messages show, muted ones
 * included (they keep their count). [now]: the device's clock in unix seconds, for messages dated
 * ahead of it. [draftRooms]: rooms and DMs whose composer keeps unsent text.
 */
internal fun buildListState(
    rooms: RoomsState,
    unread: Map<String, RoomUnread>,
    prefs: RoomPrefs,
    session: SessionState,
    choices: RoomListChoices = RoomListChoices(),
    now: Long = System.currentTimeMillis() / 1000,
    dmLooks: Map<String, DmLook> = emptyMap(),
    draftRooms: Set<String> = emptySet(),
): CommunityListState {
    val collator = Collator.getInstance(Locale.ROOT).apply { strength = Collator.SECONDARY }
    val byName = Comparator<RoomRow> { a, b -> collator.compare(a.name, b.name) }.thenBy { it.id }
    // A hidden DM is not in the list until someone writes in it again.
    val rows = rooms.rooms.filter { !it.dmHidden }.map { it.toRow(unread[it.channel.id], prefs, dmLooks[it.channel.id], it.channel.id in draftRooms) }
    val mine = rows.filter { it.isMember }
    val shown = mine.filter { choices.filter == RoomFilter.ALL || it.unread > 0 }
    val connection = connectionProblem(session)
    val listLoaded = rooms.firstListAfterSeconds != null
    // Offline, the chip says it all, and the list loads again once connected.
    val loadFailed = rooms.error != null && !rooms.loading && connection == null
    // A failure the list already settled goes: the room was left, or joined, after all.
    val failure = choices.failure?.takeIf { f ->
        when (f.action) {
            RoomAction.LEAVE, RoomAction.HIDE -> mine.any { it.id == f.roomId }
            RoomAction.JOIN -> rows.any { it.id == f.roomId && !it.isMember }
        }
    }
    val favorites = shown.filter { it.favorite && it.dm == null }.sortedWith(byName)
    val roomRows = shown.filter { !it.favorite && !it.isForum && it.dm == null }.sortedWith(byName)
    val forums = shown.filter { !it.favorite && it.isForum && it.dm == null }.sortedWith(byName)
    // Whoever wrote last is on top; a DM without a known message by when it was opened or its unread
    // messages began, one dated ahead of the clock as now.
    val byActivity = compareByDescending<RoomRow> { row ->
        minOf(maxOf(row.dm?.activityAt ?: 0L, unread[row.id]?.takeIf { it.count > 0 }?.oldestAt ?: 0L), now)
    }.then(byName)
    val dms = shown.filter { it.dm != null }.sortedWith(byActivity)
    return CommunityListState(
        favorites = favorites,
        rooms = roomRows,
        forums = forums,
        dms = dms,
        showDms = dms.isNotEmpty() || (choices.filter == RoomFilter.ALL && listLoaded && !loadFailed),
        more = if (choices.filter == RoomFilter.ALL) rows.filter { !it.isMember }.sortedWith(byName) else emptyList(),
        moreOpen = choices.moreOpen,
        filter = choices.filter,
        connection = connection,
        listLoaded = listLoaded,
        // Under the Offline or Connecting chip, or "Rooms not loaded", no spinner as well.
        loading = !listLoaded && rooms.rooms.isEmpty() && connection == null && !loadFailed,
        refreshing = choices.refreshing,
        loadFailed = loadFailed,
        // A room whose unread messages are all dated after now has nothing "Mark all read" may read yet.
        anyUnread = mine.any { row -> unread[row.id]?.let { it.count > 0 && it.oldestAt <= now } == true },
        busy = choices.busy,
        failure = failure,
        failureRoom = failure?.let { f -> rows.first { it.id == f.roomId }.name }.orEmpty(),
        failureIsDm = failure?.let { f -> rows.first { it.id == f.roomId }.dm != null } ?: false,
        // Only for a row on screen: with the unread filter a row can go while its menu is open.
        menuFor = choices.menuFor?.takeIf { id -> listOf(favorites, roomRows, forums, dms).any { section -> section.any { it.id == id } } },
        // Not a DM: the list offers no Leave there (see DmMenuButton).
        confirmLeave = choices.confirmLeave?.let { id -> mine.firstOrNull { it.id == id && !it.onlyOwner && it.dm == null } },
    )
}

private fun RoomListItem.toRow(unread: RoomUnread?, prefs: RoomPrefs, look: DmLook?, drafted: Boolean): RoomRow {
    val id = channel.id
    // A room the user is not in has no count (the client counts member rooms only).
    val counted = unread?.takeIf { isMember }
    // A DM is named after its people, never by the relay's "DM" / "Group DM (n)".
    val dm = if (channel.type == ChannelType.DM) look ?: DmLook("", group = channel.participants.size > 2, stranger = dmStranger) else null
    return RoomRow(
        id = id,
        name = dm?.title ?: channel.name,
        type = channel.type.wire,
        isForum = channel.type == ChannelType.FORUM,
        isPrivate = channel.isPrivate,
        isMember = isMember,
        unread = counted?.count ?: 0,
        // In a DM every message is for the user, and the Buzz apps tag its people in each: no "@" there.
        mentioned = dm == null && counted?.let { it.mentioned && it.count > 0 } ?: false,
        favorite = isMember && id in prefs.favorites,
        muted = isMember && id in prefs.muted,
        // A DM notifies for every message as it is: no level above that.
        loud = isMember && dm == null && prefs.levelOf(id) == RoomNotifyLevel.ALL,
        onlyOwner = onlyOwner,
        dm = dm,
        // Only where the user can write; a room left takes its drafts along (CommunityDrafts).
        draft = isMember && drafted,
        about = if (dm == null) channel.about.lines().map { it.trim() }.filter { it.isNotEmpty() }.joinToString("\n\n") else "",
    )
}

/** The chip above the list: none while connected (or when the key is no member, which has its own pane). */
internal fun connectionProblem(session: SessionState): ConnectionProblem? = when (session) {
    SessionState.Ready, is SessionState.NotMember -> null
    is SessionState.Offline -> when (session.signer) {
        null -> ConnectionProblem.OFFLINE
        SignerProblem.REFUSED -> ConnectionProblem.SIGN_REFUSED
        SignerProblem.NO_ANSWER -> ConnectionProblem.SIGN_NO_ANSWER
    }
    SessionState.Idle, SessionState.Connecting, SessionState.Authenticating -> ConnectionProblem.CONNECTING
}

/**
 * The dot at Settings → Community: a room the user is in has unread messages, and either it is
 * not muted or one of them mentions the user. As in the Buzz apps, a mention gets past mute
 * (should_notify_for_event.dart, unread_badge_provider at d676c7b).
 */
internal fun hasUnreadForDot(rooms: List<RoomListItem>, unread: Map<String, RoomUnread>, muted: Set<String>): Boolean =
    rooms.any { room ->
        // A hidden DM keeps its count for when it comes back, but lights nothing meanwhile.
        // A DM's "mention" is any message from a Buzz app (they tag the DM's people): it does not get past mute.
        room.isMember && !room.dmHidden && unread[room.channel.id]?.let { it.count > 0 && (room.channel.id !in muted || (it.mentioned && room.channel.type != ChannelType.DM)) } == true
    }
