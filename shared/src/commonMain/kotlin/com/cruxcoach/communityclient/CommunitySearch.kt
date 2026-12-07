package com.cruxcoach.communityclient

import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonPrimitive

/** What the search looks through. */
enum class SearchScope { MESSAGES, ROOMS, PEOPLE }

/**
 * The relay's NIP-50 search as Buzz has it at the pinned version (d676c7b): over HTTP `POST /query`
 * (the client's NIP-98 path, as for the channel window), because only there does the relay take its
 * `buzz-search-sort` extension (`search_sort: "newest"`) and `search_mode: "prefix"`
 * (crates/buzz-relay/src/api/bridge.rs `extract_search_sort`, `extract_search_mode`); a REQ on the
 * socket ignores both and answers in relevance order. Postgres full text, so a word must match whole
 * except the last one (prefix), case aside, accents not; `#h` optional; the relay searches every
 * room the user may read (open rooms too) and leaves out deleted messages (`deleted_at IS NULL`).
 */
object SearchFilters {
    /**
     * The kinds the relay's search index holds that the client shows (migration 0008's allow-list
     * is 0, 9, 40002, 45001, 45003): messages, forum topics and comments. Edits (40003) are not
     * indexed: the relay finds a message by its first text.
     */
    val KINDS = listOf(CommunityKinds.STREAM_MESSAGE, CommunityKinds.STREAM_MESSAGE_V2, CommunityKinds.FORUM_POST, CommunityKinds.FORUM_COMMENT)

    /** Messages per page (the relay takes up to 500 over HTTP). */
    const val PAGE = 50

    /**
     * Messages with [term], newest first, in [room] or wherever the user may read; with [until], the
     * page from that time on back (the relay's bound is inclusive: the page repeats that second).
     */
    fun messages(term: SearchTerm, room: String? = null, until: Long? = null, limit: Int = PAGE): RelayFilter = RelayFilter(
        kinds = KINDS,
        tags = room?.let { mapOf('h' to listOf(it)) }.orEmpty(),
        until = until,
        limit = limit,
        extensions = mapOf(
            "search" to JsonPrimitive(term.text),
            "search_sort" to JsonPrimitive("newest"),
            "search_mode" to JsonPrimitive("prefix"),
        ),
    )

    /** Edits and deletions of [found], over the socket: the result shows a message as its room does. */
    fun changes(found: List<CommunityMessage>): RelayFilter = RelayFilter(
        kinds = listOf(CommunityKinds.DELETION, CommunityKinds.GROUP_DELETE_EVENT, CommunityKinds.STREAM_MESSAGE_EDIT),
        tags = mapOf('h' to found.map { it.channelId }.distinct(), 'e' to found.map { it.id }.distinct()),
        limit = 1000,
    )
}

/**
 * One page of messages found: [messages] as the user may see them, [until] where the next page
 * starts, [ids] every message the relay sent (also those left out here), for paging.
 */
data class MessagePage(val messages: List<CommunityMessage>, val until: Long?, val hasMore: Boolean, val ids: Set<String> = emptySet())

/** Where the search screen gets its results; [CommunitySearch] for a client, a fake in tests. */
interface SearchSource {
    /** Messages on the server; throws when the search failed. */
    suspend fun messages(term: SearchTerm, room: String?, until: Long?): MessagePage

    /** Messages in the offline cache, newest first. */
    suspend fun cachedMessages(term: SearchTerm, room: String?): List<CommunityMessage>

    /** People: on the server when [online] (throws when that failed), else the profiles this phone knows. */
    suspend fun people(term: SearchTerm, online: Boolean): List<CommunityProfile>

    /** Rooms in the client's list, on this phone. */
    fun rooms(term: SearchTerm): List<RoomListItem>
}

/**
 * Search for one client. Messages: the relay's search ([SearchFilters]), then on the phone as in
 * the timeline: edits and deletions applied, people the user hid and rooms not in the user's list
 * (archived, unknown) left out. Offline: the same over the cache ([CommunityCache.viewsMatching]).
 * Rooms: the client's list. People: `POST /profiles/search` ([CommunityApi.searchProfiles]).
 */
class CommunitySearch internal constructor(
    /** One search filter over `POST /query`. */
    private val find: suspend (RelayFilter) -> List<CommunityEvent>,
    /** A plain filter over the socket; may fail. */
    private val changes: suspend (RelayFilter) -> List<CommunityEvent>,
    private val findPeople: suspend (query: String, limit: Int) -> List<CommunityEvent>,
    private val cache: CommunityCache?,
    private val roomList: () -> List<RoomListItem>,
    private val hidden: () -> Set<String>,
    private val profiles: () -> Map<String, CommunityProfile>,
    private val profileOf: (CommunityEvent) -> CommunityProfile?,
    private val me: String,
) : SearchSource {
    override suspend fun messages(term: SearchTerm, room: String?, until: Long?): MessagePage {
        val events = find(SearchFilters.messages(term, room, until))
        val found = events.filter { it.kind in SearchFilters.KINDS && (room == null || it.channelId == room) }
            .mapNotNull { CommunityMessage.fromEvent(it) }
        val aux = if (found.isEmpty()) emptyList() else try {
            changes(SearchFilters.changes(found))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Without them the result shows the text the relay found.
            emptyList()
        }
        return MessagePage(
            messages = shownMessages(found, aux, term, visibleRooms(), hidden(), relayMatched = true),
            until = events.minOfOrNull { it.createdAt },
            hasMore = events.size >= SearchFilters.PAGE,
            ids = events.mapTo(HashSet()) { it.id },
        )
    }

    override suspend fun cachedMessages(term: SearchTerm, room: String?): List<CommunityMessage> {
        val c = cache ?: return emptyList()
        return try {
            val views = c.viewsMatching(likePattern(term), room, MAX_CACHED_VIEWS)
            val visible = visibleRooms()
            val hidden = hidden()
            views.flatMap { view ->
                val buffer = TimelineBuffer(view.room, topLevelOnly = false).apply { add(c.load(view)) }
                shownMessages(buffer.messages(), emptyList(), term, visible, hidden, relayMatched = false)
            }.distinctBy { it.id }.sortedWith(NEWEST_FIRST).take(MAX_CACHED_RESULTS)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // A cache that cannot be read finds nothing.
            emptyList()
        }
    }

    override suspend fun people(term: SearchTerm, online: Boolean): List<CommunityProfile> {
        if (!online) return knownPeople(profiles().values, term, me)
        return findPeople(term.text.take(PEOPLE_QUERY_MAX), PEOPLE_LIMIT)
            .mapNotNull(profileOf)
            .filter { it.pubkey != me }
            .distinctBy { it.pubkey }
    }

    override fun rooms(term: SearchTerm): List<RoomListItem> = matchRooms(roomList(), term)

    /** The rooms and DMs the list shows: not a DM the user hid (until someone writes in it again). */
    private fun visibleRooms(): Set<String> = roomList().filter { !it.dmHidden }.mapTo(HashSet()) { it.channel.id }

    companion object {
        /** People per search (the relay takes 1 to 100). */
        const val PEOPLE_LIMIT = 20

        /** The relay takes a people query of 1 to 100 characters. */
        const val PEOPLE_QUERY_MAX = 100

        /** How long the edits and deletions of a page may take on the socket before the page shows without them. */
        const val CHANGES_TIMEOUT_MS = 10_000L

        /** Cached views (rooms, forums, threads) read at most for one offline search. */
        const val MAX_CACHED_VIEWS = 40
        const val MAX_CACHED_RESULTS = 100

        private val NEWEST_FIRST = compareByDescending<CommunityMessage> { it.createdAt }.thenBy { it.id }

        /**
         * [found] as the user may see them, newest first: edits and deletions applied, no deleted
         * message, nobody the user hid, only rooms in [visible]. What the relay found
         * ([relayMatched]) matched its first text, as edits are not indexed: an edit that took the
         * words out leaves it out. What the cache holds has to match its shown text.
         */
        internal fun shownMessages(
            found: List<CommunityMessage>,
            aux: List<CommunityEvent>,
            term: SearchTerm,
            visible: Set<String>,
            hidden: Set<String>,
            relayMatched: Boolean,
        ): List<CommunityMessage> = applyAux(found, aux)
            .filter { it.kind in SearchFilters.KINDS && !it.isDeleted && it.author !in hidden && it.channelId in visible }
            .filter { if (relayMatched) it.editedContent == null || term.matches(it.editedContent) else term.matches(it.displayContent) }
            .distinctBy { it.id }
            .sortedWith(NEWEST_FIRST)

        /**
         * The SQL LIKE pattern an offline search narrows the cache with: the term's longest word,
         * its letters and digits as typed (SQLite's LIKE ignores ASCII case), anything else as `%`,
         * so `Über` also finds `über` and `uber`; the words are then compared on the phone, case
         * and accents aside. A word typed without its accent does not find it with one offline.
         *
         * The word has to be in the message text. The cache stores each event as
         * [CommunityEvent.toJson]: compact [CommunityJson], the fields always in the order id,
         * pubkey, created_at, kind, tags, content, sig (no defaults, nothing left out), and every
         * quote inside a string escaped (`\"`). So `"content":"` and `","sig":"` stand exactly once
         * in a row, around the text, and the hex of ids, keys and signatures, the room's id or
         * the JSON's own keys (`kind`, `tags`) never match: a grade like `6a` or a word like `Tag`
         * finds messages, not every row. An edit (kind 40003) has its new text in its own content,
         * so the view of an edited message still matches.
         */
        fun likePattern(term: SearchTerm): String {
            val word = term.text.split(' ').maxByOrNull { it.length }.orEmpty()
            val body = buildString {
                for (c in word) {
                    if (c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9') append(c) else if (!endsWith('%')) append('%')
                }
            }
            return CONTENT_START + body.trim('%') + CONTENT_END
        }

        /** Around the text in a stored event (see [likePattern]). */
        private const val CONTENT_START = "%\"content\":\"%"
        private const val CONTENT_END = "%\",\"sig\":\"%"

        /**
         * The rooms whose name or topic hold every word of [term] (case and accents aside): those
         * whose name does first, then the user's own, then by name. Not DMs: their people are
         * found under "People".
         */
        fun matchRooms(rooms: List<RoomListItem>, term: SearchTerm): List<RoomListItem> = rooms
            .filter { it.channel.type != ChannelType.DM && term.matches(it.channel.name + "\n" + it.channel.topic.orEmpty()) }
            .sortedWith(
                compareByDescending<RoomListItem> { term.matches(it.channel.name) }
                    .thenByDescending { it.isMember }
                    .thenBy { foldForSearch(it.channel.name) }
                    .thenBy { it.channel.id },
            )

        /** Offline: the people this phone knows whose name or display name hold every word of [term]. */
        fun knownPeople(profiles: Collection<CommunityProfile>, term: SearchTerm, me: String): List<CommunityProfile> = profiles
            .filter { p -> p.pubkey != me && listOfNotNull(p.displayName, p.name).any { term.matches(it) } }
            .sortedWith(compareBy<CommunityProfile> { foldForSearch(it.label.orEmpty()) }.thenBy { it.pubkey })
    }
}
