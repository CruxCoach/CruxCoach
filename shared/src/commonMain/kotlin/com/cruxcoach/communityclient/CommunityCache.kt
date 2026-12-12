package com.cruxcoach.communityclient

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * One view the cache keeps events for: the room list, the profiles, a stream room, a forum, a
 * thread or a DM's newest message. [room] ties a room's views to it, so a room the relay no longer shows takes them along.
 */
data class CacheView(val key: String, val room: String) {
    /** Where [event] goes in this view: one row per event, in the profiles one per person (the newest). */
    fun slot(event: CommunityEvent): String = if (key == PROFILES.key) event.pubkey else event.id

    companion object {
        /** The room list: room metadata and the user's memberships, as the relay signed them. */
        val ROOMS = CacheView("rooms", "")
        val PROFILES = CacheView("profiles", "")
        fun stream(room: String) = CacheView("stream:$room", room)
        fun forum(room: String) = CacheView("forum:$room", room)
        fun thread(room: String, root: String) = CacheView("thread:$room:$root", room)

        /** A DM's newest message with its edit and deletion ([DmPreview]), also for a DM never opened. */
        fun dmLast(room: String) = CacheView("last:$room", room)
    }
}

/**
 * Events kept between runs (#73), so the last room list, profiles and messages show at once, also
 * offline. They are stored as the relay sent them (verified on arrival) and parsed again on load.
 * A cache: whatever fails reads as empty, and from the first network answer on the relay decides.
 * Never media bodies, the outbox or the read state.
 */
interface CommunityCache {
    /** What [view] holds, newest first. */
    suspend fun load(view: CacheView): List<CommunityEvent>

    /** The newest [limit] events of each of [views], newest first, by view key: the room list's DM previews. */
    suspend fun newest(views: List<CacheView>, limit: Int): Map<String, List<CommunityEvent>> =
        views.associate { it.key to load(it).take(limit) }

    /** Replaces what [view] holds with [events], in one transaction. */
    suspend fun replace(view: CacheView, events: List<CommunityEvent>)

    /** Adds [events] to [view], one per [CacheView.slot] (a newer one wins), keeping the [keep] saved last. */
    suspend fun add(view: CacheView, events: List<CommunityEvent>, keep: Int)

    /** The relay shows only [rooms] now: the views of every other room go. */
    suspend fun keepRooms(rooms: Set<String>)

    /**
     * The relay's room list has the user in [rooms] (rooms and DMs) and in no other: what the cache
     * keeps only for the user's own rooms goes for the others (on Android, the composer drafts).
     * Told only with a list the relay answered in full: never with one from the cache, nor when
     * the relay's answer holds none of the user's memberships (a relay whose query failed may still
     * end its answer) or as many as were asked for (it may be cut off), nor when the connection
     * dropped and signed in again before the answer ended (part of it may come from each).
     */
    suspend fun keepMemberRooms(rooms: Set<String>) {}

    /**
     * Offline search: the room views (in [room] only, when given) holding an event whose stored
     * JSON is SQL `LIKE` [pattern], the views with the newest events first, at most [limit].
     * [CommunitySearch.likePattern] makes a pattern that matches inside the message text only.
     */
    suspend fun viewsMatching(pattern: String, room: String?, limit: Int): List<CacheView> = emptyList()
}

/** A view as the cache holds it, for [CachePolicy.viewsToDrop]: its newest event and when it was saved last. */
data class CachedViewInfo(val key: String, val newestAt: Long, val savedAt: Long)

/**
 * What the cache keeps. Per room, forum and thread the newest [MAX_PER_VIEW] messages (topics,
 * comments, replies) of the last 30 days, whichever is fewer, with the edits, reactions and deletions
 * of those, so a deleted message or a taken-back reaction does not come back from the cache.
 */
object CachePolicy {
    const val MAX_PER_VIEW = 200
    /** The relay's retention: nothing older is kept. */
    const val MAX_AGE_SECONDS = ReadStateBlob.RETENTION_SECONDS
    const val MAX_PROFILES = 1_000
    /** Threads (and forum topics) opened: the ones saved last. */
    const val MAX_THREADS = 100
    /** Events read back per view at most (the rows with their reactions, edits and summaries). */
    const val MAX_LOAD = 5_000

    private fun floor(now: Long) = now - MAX_AGE_SECONDS

    private val newestFirst = compareByDescending<CommunityEvent> { it.createdAt }.thenBy { it.id }

    private fun newest(rows: Collection<CommunityEvent>, floor: Long): List<CommunityEvent> =
        rows.filter { it.createdAt >= floor }.sortedWith(newestFirst).take(MAX_PER_VIEW)

    /** A stream room: its newest rows, with their aux events and the relay's thread summaries. */
    fun stream(events: Collection<CommunityEvent>, now: Long): List<CommunityEvent> =
        withAux(newest(events.filter { it.kind in CommunityKinds.STREAM_CONTENT }, floor(now)), events)

    /** A thread: the head (whatever its age, the replies hang on it) and its newest replies. */
    fun thread(events: Collection<CommunityEvent>, rootId: String, now: Long): List<CommunityEvent> {
        val replies = events.filter { it.id != rootId && it.kind !in CommunityKinds.AUX && it.kind != CommunityKinds.THREAD_SUMMARY }
        return withAux(listOfNotNull(events.firstOrNull { it.id == rootId }) + newest(replies, floor(now)), events)
    }

    /**
     * A forum: the topics with the newest activity of the last 30 days (an older topic with fresh
     * comments stays, as the forum lists it), and per topic its newest comments.
     */
    fun forum(events: Collection<CommunityEvent>, now: Long): List<CommunityEvent> {
        val floor = floor(now)
        val comments = events.filter { it.kind == CommunityKinds.FORUM_COMMENT }.groupBy { ThreadRef.of(it)?.rootId }
        val all = events.filter { it.kind == CommunityKinds.FORUM_POST }
        val activity = all.associate { topic -> topic.id to maxOf(topic.createdAt, comments[topic.id]?.maxOf { it.createdAt } ?: 0L) }
        val topics = all.filter { activity.getValue(it.id) >= floor }
            .sortedWith(compareByDescending<CommunityEvent> { activity.getValue(it.id) }.thenBy { it.id })
            .take(MAX_PER_VIEW)
        return withAux(topics + topics.flatMap { newest(comments[it.id].orEmpty(), floor) }, events)
    }

    /** [kept] with the aux events that change them, the deletions of those (a reaction taken back), and their summaries. */
    private fun withAux(kept: List<CommunityEvent>, all: Collection<CommunityEvent>): List<CommunityEvent> {
        val ids = kept.mapTo(HashSet()) { it.id }
        val aux = all.filter { it.kind in CommunityKinds.AUX }
        val direct = aux.filter { event -> event.tagValues("e").any { it in ids } }
        val directIds = direct.mapTo(HashSet()) { it.id }
        val ofAux = aux.filter { event -> event.id !in directIds && event.tagValues("e").any { it in directIds } }
        val summaries = all.filter { it.kind == CommunityKinds.THREAD_SUMMARY && it.tagValue("e") in ids }
        return kept + direct + ofAux + summaries
    }

    /** Views to drop when the cache opens: rooms' views with nothing of the last 30 days, and threads beyond [MAX_THREADS]. */
    fun viewsToDrop(views: Collection<CachedViewInfo>, now: Long): Set<String> {
        val roomViews = views.filter { it.key != CacheView.ROOMS.key && it.key != CacheView.PROFILES.key }
        val stale = roomViews.filter { it.newestAt < floor(now) }.map { it.key }
        val spare = roomViews.filter { it.key.startsWith("thread:") }.sortedByDescending { it.savedAt }.drop(MAX_THREADS).map { it.key }
        return (stale + spare).toSet()
    }
}

/**
 * Keeps one view's cache in step with what it shows. Nothing is written before [answered]: until
 * the network answered, the view shows what the cache had. Then each change is written, at most one
 * transaction per [WRITE_PAUSE_MS] with the newest state only (not one per event), the first at once;
 * what is pending when the view closes is still written. Events are taken on the view's own thread
 * ([changed]); trimming ([trim]) and the write run on the client's [scope].
 */
internal class CacheSaver(
    private val cache: CommunityCache?,
    private val view: CacheView,
    scope: CoroutineScope,
    private val trim: (List<CommunityEvent>) -> List<CommunityEvent>,
) {
    private val pending = Channel<List<CommunityEvent>>(Channel.CONFLATED)
    private var answered = false

    init {
        if (cache != null) {
            scope.launch {
                for (events in pending) {
                    try {
                        cache.replace(view, trim(events))
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        // The cache only saves time; the relay stays the source.
                    }
                    delay(WRITE_PAUSE_MS)
                }
            }
        }
    }

    /** The network answered: from now on the view is the relay's, and [changed] writes it. */
    fun answered() {
        answered = true
    }

    /** The view changed; [events] are everything it holds now. */
    fun changed(events: () -> List<CommunityEvent>) {
        if (cache != null && answered) pending.trySend(events())
    }

    /** The view closed: what is pending is written, then the writer ends. */
    fun close() {
        pending.close()
    }

    companion object {
        const val WRITE_PAUSE_MS = 1_000L
    }
}
