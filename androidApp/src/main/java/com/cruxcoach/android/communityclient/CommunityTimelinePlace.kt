package com.cruxcoach.android.communityclient

/**
 * Where the user left a timeline: the row [key] on top of the screen, its top [offset] px above
 * the list's top, and [newestAt], the time of the newest row the timeline had then (see
 * [initialPlacement]). No content: keys and numbers only.
 */
data class TimelinePlace(val key: String, val offset: Int, val newestAt: Long)

/** Whose place: a room or DM ([rootId] null), or a thread or forum topic in it. */
data class PlaceKey(val channelId: String, val rootId: String? = null)

/**
 * Where the timelines of one community client were left, in memory only: at most [MAX_PLACES]
 * rooms, DMs and threads, the one used longest ago goes first. They go with the client (another
 * key or community, forgetting it) and with the app's process.
 */
class TimelinePlaces {
    private val places = object : LinkedHashMap<PlaceKey, TimelinePlace>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<PlaceKey, TimelinePlace>?): Boolean = size > MAX_PLACES
    }

    @Synchronized
    operator fun get(key: PlaceKey): TimelinePlace? = places[key]

    /** Keeps [place] for [key]; null forgets it (the timeline opens by the usual rule). */
    @Synchronized
    operator fun set(key: PlaceKey, place: TimelinePlace?) {
        if (place == null) places.remove(key) else places[key] = place
    }

    /** The user left the room [channelId]: its place and its threads' go. */
    @Synchronized
    fun forgetRoom(channelId: String) {
        places.keys.removeAll { it.channelId == channelId }
    }

    companion object {
        const val MAX_PLACES = 64
    }
}

/**
 * Where a timeline opens: row [index] with its top [offset] px above the list's top, and the
 * [anchor] the list holds from then on ([BOTTOM] for the newest row, else that row's key).
 */
data class Placement(val index: Int, val offset: Int, val anchor: String)

/**
 * Where a timeline opens, in this order: the message from a link ([focus]); the "New" line, if
 * someone wrote after the user left ([wroteSince]); the [place] the user left it at, if its row is
 * loaded; else the "New" line or the newest row ([initialIndex]).
 */
fun initialPlacement(items: List<TimelineItem>, focus: String?, place: TimelinePlace?, me: String): Placement {
    if (items.isEmpty()) return Placement(0, 0, BOTTOM)
    val start = initialIndex(items, focus)
    val usual = Placement(start, 0, if (start == items.lastIndex) BOTTOM else items[start].key)
    // The link's message by its id: an own message sent from here has its local id as its row's key (ownRows).
    if (place == null || (focus != null && indexOfMessage(items, focus) == start)) return usual
    if (wroteSince(items, place, me)) return usual
    val at = items.indexOfFirst { it.key == place.key }
    return if (at >= 0) Placement(at, place.offset, place.key) else usual
}

/**
 * Whether someone wrote after the user left at [place]: below the "New" line is a message by
 * someone else newer than every row the timeline had then ([TimelinePlace.newestAt]), also when
 * older unread messages come first. Only the rows decide: a notice, a hidden person's message and
 * the user's own (from another device) never count.
 */
private fun wroteSince(items: List<TimelineItem>, place: TimelinePlace, me: String): Boolean {
    val line = items.indexOfFirst { it is TimelineItem.Message && it.newLine }
    if (line < 0) return false
    return (line..items.lastIndex).any { i ->
        val message = (items[i] as? TimelineItem.Message)?.message
        message != null && message.author != me && message.createdAt > place.newestAt
    }
}

/**
 * Where rows from the cache open, before the relay's first page: at [place], if its row is among
 * them and so near the newest that the first page ([firstPage] rows) will have it too, with
 * [PAGE_SPARE] rows to spare for what came since; else null, and they hold the newest row as
 * before. The page then replaces them under a list that need not move, and a place further up
 * never makes the list jump from it to the newest row.
 */
fun cachedPlacement(items: List<TimelineItem>, place: TimelinePlace?, firstPage: Int): Placement? {
    if (place == null) return null
    val at = items.indexOfFirst { it.key == place.key }
    if (at < 0) return null
    val fromNewest = (at..items.lastIndex).sumOf { relayRows(items[it]) }
    return if (fromNewest <= firstPage - PAGE_SPARE) Placement(at, place.offset, place.key) else null
}

/** How many of the relay's rows [item] stands for: a run of joins or of hidden messages one each, an own message on its way none. */
private fun relayRows(item: TimelineItem): Int = when (item) {
    is TimelineItem.Joins -> item.count
    is TimelineItem.Hidden -> item.count
    is TimelineItem.Outgoing -> 0
    else -> 1
}

/** A room's first page from the relay, in rows: its view model asks for this many. */
const val ROOM_FIRST_PAGE = 50

/** Rows of the first page left for rows that came after the user left ([cachedPlacement]). */
const val PAGE_SPARE = 10

/**
 * The place to keep for a timeline whose first row on screen is [firstIndex], scrolled
 * [firstOffset] px past its top; null at the newest row ([atNewest]): the timeline opens there
 * anyway, so nothing is kept.
 */
fun timelinePlace(items: List<TimelineItem>, firstIndex: Int, firstOffset: Int, atNewest: Boolean): TimelinePlace? {
    if (atNewest) return null
    val row = items.getOrNull(firstIndex) ?: return null
    return TimelinePlace(row.key, firstOffset, newestReached(items, items.lastIndex) ?: 0L)
}

/**
 * One timeline's place in [places] (null without a client) under [key], as its view model keeps
 * it. The screen tells where the user is ([left]); an own message ([sent]) forgets the place, and
 * until the screen reports the newest row again it keeps none: a place reported in between (the
 * screen went before it followed the message down) does not bring the old one back.
 */
internal class PlaceKeeper(private val places: TimelinePlaces?, private val key: PlaceKey) {
    private var sentSinceNewest = false

    /** Where the timeline opens: the kept place, none for a link's message ([focus]). */
    fun opening(focus: String?): TimelinePlace? = if (focus != null) null else places?.get(key)

    fun sent() {
        sentSinceNewest = true
        places?.set(key, null)
    }

    fun left(place: TimelinePlace?) {
        if (place == null) sentSinceNewest = false else if (sentSinceNewest) return
        places?.set(key, place)
    }
}
