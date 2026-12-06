package com.cruxcoach.communityclient

/**
 * The steps of the unread count that need no relay, so they can be tested alone: the live
 * filter, the per-room fallback of the recount, and how a recount meets the live counts.
 */
internal object UnreadRecount {
    /** The kinds the live subscription follows: what counts, and the deletions that take it back. */
    val LIVE_KINDS = UnreadRules.KINDS + CommunityKinds.DELETION + CommunityKinds.GROUP_DELETE_EVENT

    /**
     * New messages and deletions in [rooms] from [now] on. Live only (`limit: 0`): after a
     * reconnect the session sends this filter again, and stored events would come in bulk on
     * the socket; the recount on Ready covers the gap.
     */
    fun liveFilter(rooms: Collection<String>, now: Long): RelayFilter =
        RelayFilter(kinds = LIVE_KINDS, tags = mapOf('h' to rooms.toList()), since = now, limit = 0)

    /**
     * The events of each of [rooms], in one request ([filter] gives a room's filter with a
     * limit). If that fails (an answer over the HTTP size cap, say), each room alone, then with
     * [smallLimit]. A room that still fails is left out, so it keeps its count instead of none.
     * [query] gives null when a request fails.
     */
    suspend fun eventsByRoom(
        rooms: List<String>,
        limit: Int,
        smallLimit: Int,
        filter: (room: String, limit: Int) -> RelayFilter,
        query: suspend (List<RelayFilter>) -> List<CommunityEvent>?,
    ): List<Pair<String, List<CommunityEvent>>> {
        query(rooms.map { filter(it, limit) })?.let { events ->
            val byRoom = events.groupBy { it.channelId }
            return rooms.map { room -> room to byRoom[room].orEmpty() }
        }
        return rooms.mapNotNull { room ->
            val alone = if (rooms.size > 1) query(listOf(filter(room, limit))) else null
            (alone ?: query(listOf(filter(room, smallLimit))))?.let { room to it }
        }
    }

    /**
     * The counts after a recount that began at [startedAt]: each answered room in [found] gets
     * what the relay has now, without what was deleted live meanwhile ([deleted]) and, in an
     * [open] room, without its timeline messages (the screen shows them); plus what was counted
     * live from shortly before the recount on. Rooms not in [found] keep what they had. At most
     * [limit] per room, the newest.
     */
    fun merge(
        all: Map<String, Map<String, UnreadRules.Item>>,
        found: List<Pair<String, List<UnreadRules.Item>>>,
        deleted: Set<String>,
        open: Set<String>,
        startedAt: Long,
        limit: Int,
    ): Map<String, Map<String, UnreadRules.Item>> = all + found.associate { (id, items) ->
        val fresh = items.filter { (id !in open || it.inThread) && it.id !in deleted }.associateBy { it.id }
        val liveSince = all[id].orEmpty().filterValues { it.createdAt >= startedAt - LIVE_OVERLAP_SECONDS }
        id to newest(fresh + liveSince, limit)
    }

    fun newest(items: Map<String, UnreadRules.Item>, limit: Int): Map<String, UnreadRules.Item> =
        if (items.size <= limit) items else items.values.sortedByDescending { it.createdAt }.take(limit).associateBy { it.id }

    /** Live counts from this long before a recount began are kept: the recount may have missed them. */
    const val LIVE_OVERLAP_SECONDS = 2L
}
