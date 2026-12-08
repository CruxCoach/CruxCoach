package com.cruxcoach.android.communityclient

import com.cruxcoach.communityclient.CommunityKinds
import com.cruxcoach.communityclient.CommunityMessage
import com.cruxcoach.communityclient.CommunityProfile
import com.cruxcoach.communityclient.RoomListItem
import com.cruxcoach.communityclient.SearchResults
import com.cruxcoach.communityclient.SearchScope
import com.cruxcoach.communityclient.SearchSnippet
import com.cruxcoach.communityclient.SearchTerm
import com.cruxcoach.communityclient.ChannelType

/** The room a search is limited to, for its chip; a DM ([dm]) by the name the list gives it ([group]: more than two people). */
data class SearchRoom(val id: String, val name: String, val dm: Boolean = false, val group: Boolean = false)

/** What the result area shows. */
enum class SearchPhase { IDLE, LOADING, RESULTS, NOTHING, FAILED }

/** One message found, as its row shows it. */
data class MessageResult(
    val id: String,
    val roomId: String,
    /** The room type as the routes take it (`stream`, `forum`, `dm`). */
    val roomType: String,
    val roomName: String,
    val author: String,
    val own: Boolean,
    val createdAt: Long,
    /** The text around the first match, the matches in bold. */
    val snippet: SearchSnippet,
    /** A reply or a forum comment: the head of its thread. */
    val threadRoot: String?,
    /** A forum topic: it opens as its thread. */
    val isTopic: Boolean,
    /** In a group DM ([roomName] is the DM's name as the list shows it, for every DM). */
    val groupDm: Boolean = false,
)

/** One room found. */
data class RoomResult(
    val id: String,
    val name: String,
    val type: String,
    val isForum: Boolean,
    val isPrivate: Boolean,
    val isMember: Boolean,
    val topic: String?,
    val nameBold: List<IntRange>,
    val topicBold: List<IntRange>,
)

/** One person found; [name] null for a key without one (the row shows the short key). */
data class PersonResult(
    val pubkey: String,
    val name: String?,
    val nameBold: List<IntRange>,
    val shortKey: String,
    val hidden: Boolean,
    val isAgent: Boolean,
    /** The user: no "Message". */
    val isMe: Boolean = false,
)

/** Everything the search screen shows. The view model builds it; the screen keeps only its list position. */
data class SearchScreenState(
    val input: String = "",
    val scope: SearchScope = SearchScope.MESSAGES,
    /** Messages in this room only: the removable chip. */
    val room: SearchRoom? = null,
    val phase: SearchPhase = SearchPhase.IDLE,
    /** The search runs on this phone (rooms, or offline): the idle line says so instead of "server". */
    val onPhone: Boolean = false,
    /** The messages come from the offline cache: the "Offline" chip on the results. */
    val offline: Boolean = false,
    val messages: List<MessageResult> = emptyList(),
    val rooms: List<RoomResult> = emptyList(),
    val people: List<PersonResult> = emptyList(),
    /** A new search runs while the last results show. */
    val refreshing: Boolean = false,
    val hasMore: Boolean = false,
    val loadingMore: Boolean = false,
    val moreFailed: Boolean = false,
    /** Names and initials, as rooms show them. */
    val names: RoomPeople = RoomPeople(),
    /** The person whose sheet is open. */
    val person: PersonResult? = null,
    /** Unix seconds, for the results' times. */
    val now: Long = 0,
    /** Which query the results answer, counted by the view model: a new number starts them at the top. */
    val query: Int = 0,
    /**
     * The view model that counted [query], a random number of its own. After Android ended the app,
     * a new view model counts from 1 again: the same number from another counter is another query.
     */
    val counter: Long = 0,
    /** "Message" on a person's sheet is opening the DM. */
    val messaging: Boolean = false,
    /** Why "Message" did not open the DM: one line on the person's sheet. */
    val messageFailure: PublishError? = null,
)

/**
 * The screen state from what the search found ([found]) and what the user chose: results of the
 * scope on screen only, people the user hid left out of the messages at once (also after a search
 * that came before), names resolved as in a room.
 */
internal fun buildSearchState(
    found: SearchResults,
    scope: SearchScope,
    roomId: String?,
    personKey: String?,
    online: Boolean,
    rooms: List<RoomListItem>,
    profiles: Map<String, CommunityProfile>,
    hidden: Set<String>,
    me: String,
    words: PeopleWording,
    now: Long,
    query: Int = 0,
): SearchScreenState {
    // A DM the user hid stays out, as in the list; every DM carries the name the list gives it.
    val byId = rooms.filter { !it.dmHidden }.associateBy { it.channel.id }
    val looks = dmLooks(rooms, profiles, me, words)
    val term = found.term
    val current = found.scope == scope && term != null
    val messages = if (!current) emptyList() else found.messages.filter { it.author !in hidden }
        .mapNotNull { m -> byId[m.channelId]?.let { messageResult(m, it, term!!, me, looks[m.channelId]) } }
    val roomRows = if (!current) emptyList() else found.rooms.map { roomResult(it, term!!) }
    val foundPeople = if (current) found.people else emptyList()
    // The profile a search found may be newer than the one the client holds, or the only one.
    val known = (profiles.values + foundPeople).groupBy { it.pubkey }.mapValues { (_, all) -> all.maxBy { it.updatedAt } }
    val names = roomPeople(known, emptyList(), messages.map { it.author } + foundPeople.map { it.pubkey }, me, words)
    fun person(key: String): PersonResult {
        val name = names.name(key)
        return PersonResult(key, name, name?.let { term?.ranges(it) }.orEmpty(), shortNpubOf(key), key in hidden, known[key]?.isAgent == true, isMe = key == me)
    }
    val people = foundPeople.map { person(it.pubkey) }
    val empty = when (scope) {
        SearchScope.MESSAGES -> messages.isEmpty()
        SearchScope.ROOMS -> roomRows.isEmpty()
        SearchScope.PEOPLE -> people.isEmpty()
    }
    val phase = when {
        term == null -> SearchPhase.IDLE
        !current || (found.loading && empty) -> SearchPhase.LOADING
        found.failed -> SearchPhase.FAILED
        // Nothing to show yet, but older messages may be: the list with only its "more" row pages on.
        empty && !found.hasMore -> SearchPhase.NOTHING
        else -> SearchPhase.RESULTS
    }
    return SearchScreenState(
        scope = scope,
        room = roomId?.let { searchRoom(it, rooms, looks[it]) },
        phase = phase,
        onPhone = scope == SearchScope.ROOMS || !online,
        offline = current && scope == SearchScope.MESSAGES && found.offline,
        messages = messages,
        rooms = roomRows,
        people = people,
        refreshing = phase == SearchPhase.RESULTS && found.loading,
        hasMore = current && found.hasMore,
        loadingMore = current && found.loadingMore,
        moreFailed = current && found.moreFailed,
        names = names,
        person = personKey?.let(::person),
        now = now,
        query = query,
    )
}

private fun searchRoom(id: String, rooms: List<RoomListItem>, look: DmLook?): SearchRoom {
    val item = rooms.firstOrNull { it.channel.id == id }
    return SearchRoom(id, look?.title ?: item?.channel?.name.orEmpty(), dm = item?.channel?.type == ChannelType.DM, group = look?.group == true)
}

private fun messageResult(m: CommunityMessage, room: RoomListItem, term: SearchTerm, me: String, look: DmLook?) = MessageResult(
    id = m.id,
    roomId = m.channelId,
    roomType = room.channel.type.wire,
    roomName = look?.title ?: room.channel.name,
    author = m.author,
    own = m.author == me,
    createdAt = m.createdAt,
    snippet = SearchSnippet.of(plainText(m.displayContent), term),
    threadRoot = m.thread?.rootId,
    isTopic = m.kind == CommunityKinds.FORUM_POST,
    groupDm = look?.group == true,
)

private fun roomResult(item: RoomListItem, term: SearchTerm): RoomResult {
    val c = item.channel
    return RoomResult(
        id = c.id,
        name = c.name,
        type = c.type.wire,
        isForum = c.type == ChannelType.FORUM,
        isPrivate = c.isPrivate,
        isMember = item.isMember,
        topic = c.topic?.takeIf { it.isNotBlank() },
        nameBold = term.ranges(c.name),
        topicBold = c.topic?.let { term.ranges(it) }.orEmpty(),
    )
}

private val IMAGE = Regex("""!\[[^\]]*]\([^)]*\)""")
private val LINK = Regex("""\[([^\]]*)]\([^)]*\)""")
private val MARKS = Regex("""(\*\*|__|~~|`)|(?m)^\s{0,3}(#{1,6}|>)\s+""")

/** Markdown as a result line reads it: pictures out, links as their text, no emphasis marks. */
internal fun plainText(markdown: String): String =
    markdown.replace(IMAGE, " ").replace(LINK, "$1").replace(MARKS, "").trim()

/** Where a message found opens: a topic or a reply in its thread, anything else in its room at that message. */
internal fun searchTarget(result: MessageResult): LinkTarget = when {
    result.isTopic -> LinkTarget.OpenThread(result.roomId, result.roomType, result.id)
    result.threadRoot != null -> LinkTarget.OpenThread(result.roomId, result.roomType, result.threadRoot)
    else -> LinkTarget.OpenRoom(result.roomId, result.roomType, focus = result.id)
}
