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
    /** Replies seen live, per thread head: id → message. */
    private val liveReplies = HashMap<String, LinkedHashMap<String, CommunityMessage>>()

    /** Adds stored or live events. Returns true if anything visible may have changed. */
    fun add(events: Collection<CommunityEvent>): Boolean {
        var changed = false
        for (event in events) {
            if (event.channelId != null && event.channelId != channelId && event.kind != CommunityKinds.REACTION) continue
            when {
                event.kind in CommunityKinds.AUX -> if (aux.put(event.id, event) == null) changed = true
                event.kind == CommunityKinds.THREAD_SUMMARY -> ThreadSummary.fromEvent(event)?.let { summaries[it.rootId] = it; changed = true }
                CommunityMessage.fromEvent(event) != null -> changed = addRow(event) || changed
            }
        }
        return changed
    }

    fun addSummaries(list: Collection<ThreadSummary>) {
        list.forEach { summaries[it.rootId] = it }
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
     * after it. A live reply no newer than the summary's last reply is already counted.
     */
    fun threadSummaries(): Map<String, ThreadSummary> {
        val keys = summaries.keys + liveReplies.keys
        return keys.associateWith { root ->
            val base = summaries[root]
            val newer = liveReplies[root]?.values.orEmpty()
                .filter { base?.lastReplyAt == null || it.createdAt > base.lastReplyAt }
                .sortedByDescending { it.createdAt }
            val directNew = newer.count { it.thread?.parentId == root }
            ThreadSummary(
                rootId = root,
                replyCount = (base?.replyCount ?: 0) + directNew,
                descendantCount = (base?.descendantCount ?: 0) + newer.size,
                lastReplyAt = listOfNotNull(base?.lastReplyAt, newer.firstOrNull()?.createdAt).maxOrNull(),
                participants = (newer.map { it.author } + base?.participants.orEmpty()).distinct().take(10),
            )
        }
    }

    val size: Int get() = rows.size

    /** Oldest row time, for a timestamp-only fallback page. */
    fun oldestCreatedAt(): Long? = rows.values.minOfOrNull { it.createdAt }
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
