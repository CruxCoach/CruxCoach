package com.cruxcoach.communityclient

/**
 * In-memory state of one room's message list: rows by id, the aux events that change
 * them, and reply stats. Pure and synchronous; [CommunityClient] feeds it from the
 * window query and the live subscription.
 */
class TimelineBuffer(private val channelId: String, private val topLevelOnly: Boolean) {
    private val rows = LinkedHashMap<String, CommunityEvent>()
    private val aux = LinkedHashMap<String, CommunityEvent>()
    private val summaries = HashMap<String, ThreadSummary>()
    /** The relay's summary events as they came, by thread head, for the offline cache. */
    private val summaryEvents = HashMap<String, CommunityEvent>()
    /** Replies seen live, per thread head: id → message. */
    private val liveReplies = HashMap<String, LinkedHashMap<String, CommunityMessage>>()

    /** The order things came in: a deletion that came after a head's summary may be counted in it. */
    private var arrived = 0L
    private val auxArrived = HashMap<String, Long>()
    private val summaryArrived = HashMap<String, Long>()

    /** Adds stored or live events. Returns true if anything visible may have changed. */
    fun add(events: Collection<CommunityEvent>): Boolean {
        var changed = false
        for (event in events) {
            if (event.channelId != null && event.channelId != channelId && event.kind != CommunityKinds.REACTION) continue
            when {
                event.kind in CommunityKinds.AUX -> if (aux.put(event.id, event) == null) {
                    auxArrived[event.id] = ++arrived
                    changed = true
                }
                event.kind == CommunityKinds.THREAD_SUMMARY -> ThreadSummary.fromEvent(event)?.let {
                    setSummary(it)
                    summaryEvents[it.rootId] = event
                    changed = true
                }
                CommunityMessage.fromEvent(event) != null -> changed = addRow(event) || changed
            }
        }
        return changed
    }

    fun addSummaries(list: Collection<ThreadSummary>) {
        list.forEach(::setSummary)
    }

    private fun setSummary(summary: ThreadSummary) {
        summaries[summary.rootId] = summary
        summaryArrived[summary.rootId] = ++arrived
    }

    private fun addRow(event: CommunityEvent): Boolean {
        val message = CommunityMessage.fromEvent(event) ?: return false
        if (topLevelOnly && !message.isTopLevel) {
            // A reply seen live: count it on its thread head.
            val root = message.thread!!.rootId
            return liveReplies.getOrPut(root) { LinkedHashMap() }.put(message.id, message) == null
        }
        return rows.put(event.id, event) == null
    }

    /** Rows oldest first, with edits, deletions and reactions applied. */
    fun messages(): List<CommunityMessage> {
        val list = rows.values.mapNotNull { CommunityMessage.fromEvent(it) }
            .sortedWith(compareBy<CommunityMessage> { it.createdAt }.thenBy { it.id })
        return applyAux(list, aux.values)
    }

    /**
     * Reply stats per thread head: the relay's summary plus replies that arrived live
     * after it. A live reply no newer than the summary's last reply is already counted;
     * one deleted since (by its author or a room admin) no longer counts, as on the relay. A
     * reply the summary counted that is deleted after the summary came is taken off it, when
     * this room saw it live or a thread view loaded it ([loaded]). A head whose replies were all
     * deleted has none.
     */
    fun threadSummaries(loaded: Map<String, KnownReply> = emptyMap()): Map<String, ThreadSummary> {
        // Each deleted id, with when its newest deletion came.
        val deletedAt = HashMap<String, Long>()
        for (deletion in aux.values) {
            if (deletion.kind != CommunityKinds.DELETION && deletion.kind != CommunityKinds.GROUP_DELETE_EVENT) continue
            val at = auxArrived[deletion.id] ?: 0L
            for (id in deletion.tagValues("e")) deletedAt[id] = maxOf(deletedAt[id] ?: 0L, at)
        }
        // Deleted replies by thread head, as seen live or loaded in a thread.
        val deletedReplies = HashMap<String, MutableList<Pair<KnownReply, Long>>>()
        for ((id, at) in deletedAt) {
            val reply = liveReplies.values.firstNotNullOfOrNull { it[id] }?.let { live -> live.thread?.let { KnownReply(it.rootId, it.parentId, live.createdAt) } }
                ?: loaded[id] ?: continue
            deletedReplies.getOrPut(reply.rootId) { ArrayList() } += reply to at
        }
        val keys = summaries.keys + liveReplies.keys
        return keys.mapNotNull { root ->
            val base = summaries[root]
            val newer = liveReplies[root]?.values.orEmpty()
                .filter { it.id !in deletedAt && (base?.lastReplyAt == null || it.createdAt > base.lastReplyAt) }
                .sortedByDescending { it.createdAt }
            // Counted in the summary (no newer than its last reply), deleted after it came.
            val counted = summaryArrived[root] ?: 0L
            val gone = if (base?.lastReplyAt == null) {
                emptyList()
            } else {
                deletedReplies[root].orEmpty().filter { (reply, at) -> reply.createdAt <= base.lastReplyAt && at > counted }.map { it.first }
            }
            val directNew = newer.count { it.thread?.parentId == root }
            val replyCount = maxOf(0, (base?.replyCount ?: 0) - gone.count { it.parentId == root }) + directNew
            val descendantCount = maxOf(0, (base?.descendantCount ?: 0) - gone.size) + newer.size
            if (replyCount == 0 && descendantCount == 0) return@mapNotNull null
            root to ThreadSummary(
                rootId = root,
                replyCount = replyCount,
                descendantCount = descendantCount,
                lastReplyAt = listOfNotNull(base?.lastReplyAt, newer.firstOrNull()?.createdAt).maxOrNull(),
                participants = (newer.map { it.author } + base?.participants.orEmpty()).distinct().take(10),
            )
        }.toMap()
    }

    val size: Int get() = rows.size

    /** Every event held, rows, aux and summaries, as they came: what the offline cache keeps of this view. */
    fun events(): List<CommunityEvent> = rows.values + aux.values + summaryEvents.values

    /** Oldest row time, for a timestamp-only fallback page. */
    fun oldestCreatedAt(): Long? = rows.values.minOfOrNull { it.createdAt }
}

/** A reply a thread view loaded: its thread head, the message it answers, and its time. */
data class KnownReply(val rootId: String, val parentId: String, val createdAt: Long)

/**
 * A forum's topics and comments as loaded, with the edits and deletions of both: what [ForumView]
 * lists. Pure and synchronous; [CommunityClient.forum] feeds it from the network, and from the
 * offline cache ([addAll]).
 */
internal class ForumBuffer(private val channelId: String) {
    val topics = TimelineBuffer(channelId, topLevelOnly = false)
    /** Topic id → its comments as they came, by id. */
    private val comments = HashMap<String, LinkedHashMap<String, CommunityEvent>>()
    private val deletedComments = HashSet<String>()

    /** Topics with comments, loaded or not. */
    val commentedTopics: Set<String> get() = comments.keys

    /** A comment on one of this forum's topics; true if it is new. */
    fun addComment(event: CommunityEvent): Boolean {
        if (event.kind != CommunityKinds.FORUM_COMMENT || event.channelId != channelId) return false
        val topic = ThreadRef.of(event)?.rootId ?: return false
        return comments.getOrPut(topic) { LinkedHashMap() }.put(event.id, event) == null
    }

    /** Edits, deletions and reactions of topics and comments. */
    fun addAux(events: Collection<CommunityEvent>): Boolean {
        events.filter { it.kind == CommunityKinds.DELETION || it.kind == CommunityKinds.GROUP_DELETE_EVENT }
            .forEach { deletedComments += it.tagValues("e") }
        return topics.add(events)
    }

    /** Topics, comments and their aux events in one go, as the offline cache gives them back. */
    fun addAll(events: Collection<CommunityEvent>) {
        topics.add(events.filter { it.kind == CommunityKinds.FORUM_POST })
        events.forEach(::addComment)
        addAux(events.filter { it.kind in CommunityKinds.AUX })
    }

    /** Topics newest first (deleted ones left out), with their comments as far as loaded. */
    fun view(hasMore: Boolean, loadingOlder: Boolean, error: String?, olderError: String?, pagedThrough: Long?, loading: Boolean = false): ForumView {
        val list = topics.messages().filter { it.kind == CommunityKinds.FORUM_POST && !it.isDeleted }
            .sortedWith(compareByDescending<CommunityMessage> { it.createdAt }.thenBy { it.id })
        val byTopic = comments.mapValues { (_, all) ->
            all.values.filter { it.id !in deletedComments }.map { ForumComment(it.id, it.pubkey, it.createdAt) }.sortedBy { it.createdAt }
        }.filterValues { it.isNotEmpty() }
        val newest = listOfNotNull(list.firstOrNull()?.createdAt, byTopic.values.maxOfOrNull { it.last().createdAt }).maxOrNull()
        return ForumView(
            list, byTopic, newestAt = newest, loading = loading, hasMore = hasMore, loadingOlder = loadingOlder, error = error,
            olderError = olderError, pagedThrough = pagedThrough,
        )
    }

    /** Every topic, comment and aux event held, as they came: what the offline cache keeps of this forum. */
    fun events(): List<CommunityEvent> = topics.events() + comments.values.flatMap { it.values }
}

/** What a stream room screen shows. */
data class StreamTimeline(
    val messages: List<CommunityMessage> = emptyList(),
    val threads: Map<String, ThreadSummary> = emptyMap(),
    val loading: Boolean = true,
    /** Older messages exist; ask for them with the timeline's older-page requests. */
    val hasMore: Boolean = false,
    val loadingOlder: Boolean = false,
    val error: String? = null,
    /** Why the last older page failed: the screen stops loading older pages by itself until the user asks again. */
    val olderError: String? = null,
    /** Older-page loads that ended (loaded or failed), so a screen waiting for one sees it end even when states are conflated. */
    val olderLoads: Int = 0,
    /**
     * The relay's first page came: from then on the rows are the room's history. Before, they are
     * the cache's or live ones only, and [loading] does not tell: a first page that failed with
     * nothing cached is no longer loading, and live messages may come in after it.
     */
    val answered: Boolean = false,
)

/** What a thread screen shows: the head and its replies, oldest first. */
data class ThreadView(
    val root: CommunityMessage? = null,
    val replies: List<CommunityMessage> = emptyList(),
    val loading: Boolean = true,
    /** Earlier replies exist than the ones loaded. */
    val hasOlder: Boolean = false,
    val loadingOlder: Boolean = false,
    val error: String? = null,
    /** Why the last page of earlier replies failed: no more automatic loads until the user asks again. */
    val olderError: String? = null,
)

/** One comment on a forum topic, as the topic list needs it: who wrote it and when. */
data class ForumComment(val id: String, val author: String, val createdAt: Long)

/**
 * A forum room: topics newest first (deleted ones left out, edits applied), with their comments
 * as far as loaded: the newest comments of the forum, and every comment of an older page's topics.
 */
data class ForumView(
    val posts: List<CommunityMessage> = emptyList(),
    /** Topic id → its comments, oldest first. */
    val comments: Map<String, List<ForumComment>> = emptyMap(),
    val commentCounts: Map<String, Int> = comments.mapValues { it.value.size },
    /** Time of the newest topic or comment, for the read state. */
    val newestAt: Long? = null,
    val loading: Boolean = true,
    /** Older topics exist; ask for them with the forum's older-page requests. */
    val hasMore: Boolean = false,
    val loadingOlder: Boolean = false,
    val error: String? = null,
    /** Why the last older page failed: no more automatic loads until the user asks again. */
    val olderError: String? = null,
    /**
     * While [hasMore]: the time of the oldest topic the pages reached. Older topics in [posts]
     * came by id for their fresh comments; an order by topic time leaves them out until paging
     * gets there, so pages arrive below what is shown.
     */
    val pagedThrough: Long? = null,
)
