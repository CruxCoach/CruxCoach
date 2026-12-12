package com.cruxcoach.communityclient

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * The newest message of one DM as the room list shows it: who wrote it, when, one plain line of it
 * and what it carries. Kept in memory and, as the [events] it was made from, in the encrypted
 * cache ([CacheView.dmLast]); never logged.
 */
data class DmPreview(
    val messageId: String,
    val author: String,
    val createdAt: Long,
    /** One plain line ([NotifyText.excerpt]): Markdown marks, links and code fences out; empty when [deleted]. */
    val text: String,
    /** The kind of the first attachment, if the message carries one; none when [deleted]. */
    val attachment: MediaKind? = null,
    val deleted: Boolean = false,
    /** A reply in a thread: the DM's timeline, which holds the top-level messages, cannot confirm it. */
    val inThread: Boolean = false,
    /** The message, its author's newest edit and a deletion of it, as the relay sent them: what the cache keeps. */
    val events: List<CommunityEvent> = emptyList(),
)

/**
 * The newest message of each DM ([DmPreview]): what the cache held at start, then what the live
 * subscription, an open DM's view and the lookup after each sign-in bring. The newest message wins;
 * an edit or a deletion of it changes it. Messages of people the user hid on this device never
 * become a preview. Pure apart from its state, which any thread may change.
 */
internal class DmPreviews(private val endpoint: CommunityEndpoint) {
    private val state = MutableStateFlow<Map<String, DmPreview>>(emptyMap())

    /** DM id → its newest message, as far as known. */
    val previews: StateFlow<Map<String, DmPreview>> = state.asStateFlow()

    /** What the cache held, by DM: shown before anything comes from the relay. Newer ones known already stay. */
    fun seed(cached: Map<String, Collection<CommunityEvent>>, hidden: Set<String>) {
        val found = cached.mapNotNull { (dm, events) -> newestOf(events, hidden)?.let { (message, changes) -> preview(message, changes)?.let { dm to it } } }
        if (found.isEmpty()) return
        state.update { all -> all + found.filter { (dm, p) -> all[dm]?.let { newer(p, it) } ?: true } }
    }

    /**
     * An event of the live subscription: a new message in a DM ([isDm]) becomes its preview when it
     * is the newest; a deletion of a preview's message marks it deleted.
     */
    fun live(event: CommunityEvent, hidden: Set<String>, isDm: (String) -> Boolean) {
        val room = event.channelId ?: return
        when (event.kind) {
            in DELETIONS -> {
                val gone = event.tagValues("e").toSet()
                state.update { all ->
                    val hit = all[room]?.takeIf { it.messageId in gone && !it.deleted } ?: return@update all
                    val changed = preview(hit.events.first(), hit.events.drop(1) + event) ?: return@update all
                    all + (room to changed)
                }
            }
            in KINDS -> {
                if (event.pubkey in hidden || !isDm(room)) return
                val fresh = preview(event, emptyList()) ?: return
                state.update { all -> if (all[room]?.let { newer(fresh, it) } != false) all + (room to fresh) else all }
            }
        }
    }

    /**
     * An open DM's events ([TimelineBuffer.events]) once the relay's first page came, at
     * [answeredAt] (unix seconds; never with what only the cache showed): the timeline is the
     * relay's now, so its newest message is the preview with the edit and deletion it holds, also
     * where the preview was newer (deleted while the app was closed). A newer preview stays only
     * where the timeline cannot know it: a reply in a thread, or a message that came live after the
     * page (the timeline gets it too). A timeline without a message of its own says nothing.
     */
    fun viewed(dm: String, events: Collection<CommunityEvent>, hidden: Set<String>, answeredAt: Long) {
        val (message, changes) = newestOf(events, hidden) ?: return
        state.update { all ->
            val known = all[dm]
            val merged = when {
                known == null -> preview(message, changes)
                known.messageId == message.id -> preview(message, (known.events.drop(1) + changes).distinctBy { it.id })
                newer(known, message) && (known.inThread || known.createdAt >= answeredAt - LIVE_OVERLAP_SECONDS) -> null
                else -> preview(message, changes)
            }
            if (merged == null || merged == known) all else all + (dm to merged)
        }
    }

    /**
     * The lookup's answer for [asked], sent at [askedAt]: the relay's newest message in each (it
     * leaves deleted ones out). Returns false, changing nothing, when the answer holds no message
     * at all: a relay whose history query failed ends it just as empty, so it is asked again. A DM
     * without a message in the answer keeps its preview (gone, or never answered: it cannot tell);
     * one whose preview came while asking keeps it; the same message keeps the edit or deletion
     * known of it.
     */
    fun answered(asked: Collection<String>, events: Collection<CommunityEvent>, askedAt: Long, hidden: Set<String>): Boolean {
        val byDm = events.filter { it.kind in KINDS }.groupBy { it.channelId }
        if (asked.none { it in byDm }) return false
        state.update { all ->
            val next = all.toMutableMap()
            for (dm in asked) {
                val answer = byDm[dm]?.maxWithOrNull(NEWEST) ?: continue
                val known = all[dm]
                when {
                    known != null && known.messageId == answer.id -> Unit
                    // Came live while the lookup was out.
                    known != null && known.createdAt >= askedAt - LIVE_OVERLAP_SECONDS && newer(known, answer) -> Unit
                    // A person the user hid wrote last: what was known stays.
                    answer.pubkey in hidden -> Unit
                    else -> preview(answer, emptyList())?.let { next[dm] = it }
                }
            }
            next
        }
        return true
    }

    /** [message] with [changes] applied as a timeline row shows it, as one plain line; null for no message. */
    private fun preview(message: CommunityEvent, changes: List<CommunityEvent>): DmPreview? {
        val row = CommunityMessage.fromEvent(message) ?: return null
        val shown = applyAux(listOf(row), changes).single()
        val excerpt = if (shown.isDeleted) null else NotifyText.excerpt(shown.displayContent, shown.carriedTags, endpoint)
        return DmPreview(
            messageId = message.id,
            author = message.pubkey,
            createdAt = message.createdAt,
            text = excerpt?.text.orEmpty(),
            attachment = excerpt?.attachment,
            deleted = shown.isDeleted,
            inThread = row.thread != null,
            events = listOf(message) + changes,
        )
    }

    companion object {
        /** The kinds a DM's message comes in, a reply in a thread included. */
        val KINDS = setOf(CommunityKinds.STREAM_MESSAGE, CommunityKinds.STREAM_MESSAGE_V2)
        private val DELETIONS = setOf(CommunityKinds.DELETION, CommunityKinds.GROUP_DELETE_EVENT)

        /** Newest last: by time, then by id. */
        private val NEWEST = compareBy<CommunityEvent>({ it.createdAt }, { it.id })

        /** A preview whose message came this long before the lookup was sent counts as live. */
        const val LIVE_OVERLAP_SECONDS = 2L

        private fun newer(a: DmPreview, b: DmPreview) = a.createdAt > b.createdAt || (a.createdAt == b.createdAt && a.messageId > b.messageId)

        private fun newer(a: CommunityEvent, b: DmPreview) = a.createdAt > b.createdAt || (a.createdAt == b.createdAt && a.id > b.messageId)

        private fun newer(a: DmPreview, b: CommunityEvent) = a.createdAt > b.createdAt || (a.createdAt == b.createdAt && a.messageId > b.id)

        /**
         * The newest message in [events] not by a [hidden] person, with its author's newest edit and
         * the deletions of it among [events]; null without one.
         */
        fun newestOf(events: Collection<CommunityEvent>, hidden: Set<String>): Pair<CommunityEvent, List<CommunityEvent>>? {
            val message = events.filter { it.kind in KINDS && it.pubkey !in hidden }.maxWithOrNull(NEWEST) ?: return null
            val edit = events.filter { it.kind == CommunityKinds.STREAM_MESSAGE_EDIT && it.pubkey == message.pubkey && it.tagValues("e").lastOrNull() == message.id }
                .maxWithOrNull(NEWEST)
            val deletions = events.filter { it.kind in DELETIONS && message.id in it.tagValues("e") }.take(1)
            return message to listOfNotNull(edit) + deletions
        }
    }
}
