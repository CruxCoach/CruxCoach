package com.cruxcoach.communityclient

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.random.Random

/** Where an own message stands before the room shows it from the relay. */
enum class OutgoingState {
    /** Signing or waiting for the relay's answer. */
    SENDING,

    /** Signing failed or the relay did not take it; "send again" is up to the user. */
    FAILED,

    /** The relay took it; it goes once the room's timeline has it. */
    SENT,
}

/**
 * An own message on its way: a room message, a thread reply, a forum topic or a comment on one.
 * The signed [event] is kept while it may still go as it is
 * (see [RoomOutbox.resend]). [error] is the relay's or the connection's reason (NIP-01 prefix);
 * a failure with no [event] means signing failed (e.g. refused in Amber) or the message is to be
 * signed anew, and sending again signs it. [priorIds]: every event id this message went out as
 * whose fate is unknown (no answer, or the line dropped after it went out): the relay may store
 * any of them, so the timeline showing one of them means the message is there.
 */
data class OutgoingMessage(
    val localId: String,
    val channelId: String,
    val text: String,
    val mentions: List<String>,
    val createdAt: Long,
    val event: CommunityEvent? = null,
    val state: OutgoingState = OutgoingState.SENDING,
    val error: String? = null,
    val priorIds: List<String> = emptyList(),
    /** What a thread reply or a forum comment answers; null for a room message or a topic. */
    val replyTo: ThreadRef? = null,
    /** kind:9 (a room message or thread reply), 45001 (a forum topic) or 45003 (a comment on a topic). */
    val kind: Int = CommunityKinds.STREAM_MESSAGE,
) {
    val signFailed: Boolean get() = state == OutgoingState.FAILED && event == null && error == null

    /** The timeline shows this message under one of [eventIds]: the current event or one the relay may have stored. */
    fun shownIn(eventIds: Set<String>): Boolean = event?.id in eventIds || priorIds.any { it in eventIds }

    /** A row of its room's own timeline: a top-level message, not a reply, topic or comment. */
    val inRoomTimeline: Boolean get() = kind == CommunityKinds.STREAM_MESSAGE && replyTo == null

    /** A reply or comment in the thread or topic whose head is [rootId]. */
    fun inThread(rootId: String): Boolean = replyTo?.rootId == rootId

    /** A new forum topic. */
    val isTopic: Boolean get() = kind == CommunityKinds.FORUM_POST
}

/**
 * Own messages from the moment the user sends them until the screen they belong to shows them
 * from the relay: room messages in the room's timeline, thread replies and forum comments in
 * their thread, topics in the forum's list. It lives as long as the client (the app process),
 * not as long as a screen, so a text that did not go out is still there when the user comes back.
 */
class RoomOutbox(
    private val scope: CoroutineScope,
    private val sign: suspend (UnsignedEvent) -> CommunityEvent,
    private val publish: suspend (CommunityEvent) -> PublishResult,
    private val clock: UnixClock,
) {
    private val _items = MutableStateFlow<List<OutgoingMessage>>(emptyList())

    /** Every message on its way, oldest first. */
    val items: StateFlow<List<OutgoingMessage>> = _items.asStateFlow()

    /**
     * Adds [text] to [channelId]'s outbox at once and sends it; returns its local id. [replyTo]:
     * the thread a reply goes to, or the topic a comment ([kind] 45003) answers; [kind] 45001 is
     * a new topic.
     */
    fun send(
        channelId: String,
        text: String,
        mentions: List<String>,
        replyTo: ThreadRef? = null,
        kind: Int = CommunityKinds.STREAM_MESSAGE,
    ): String {
        require(kind in SENDABLE_KINDS) { "not a message kind: $kind" }
        require((kind == CommunityKinds.FORUM_COMMENT) <= (replyTo != null)) { "a comment needs its topic" }
        require(kind != CommunityKinds.FORUM_POST || replyTo == null) { "a topic answers nothing" }
        val localId = "local-" + Random.nextLong().toULong().toString(16)
        val item = OutgoingMessage(localId, channelId, text, mentions.distinct(), clock.nowSeconds(), replyTo = replyTo, kind = kind)
        _items.update { (it + item).capped() }
        scope.launch { deliver(localId) }
        return localId
    }

    /**
     * Sends a failed message again. The same signed event goes only while the relay may have it
     * (an earlier try of it got no answer in time, or the connection dropped after it went out;
     * a later "not sent" does not change that) and it is at most [SAME_EVENT_SECONDS] old: the
     * relay stores an id once, so it cannot show twice. In
     * every other case the text is signed anew with the current time: Buzz refuses an event more
     * than 900 s off its clock (and checks that before duplicates, ingest.rs), and a new time puts
     * the message where the room is now, inside a reopened room's live subscription.
     */
    fun resend(localId: String) {
        val now = clock.nowSeconds()
        var again = false
        _items.update { all ->
            all.map { item ->
                if (item.localId != localId || item.state != OutgoingState.FAILED) return@map item
                again = true
                val same = item.event?.takeIf { (outcomeUnknown(item.error) || it.id in item.priorIds) && now - it.createdAt <= SAME_EVENT_SECONDS }
                item.copy(state = OutgoingState.SENDING, error = null, event = same)
            }
        }
        if (again) scope.launch { deliver(localId) }
    }

    /**
     * Puts back messages a room screen saved before the app was closed, unless they are here
     * already: failed, without a signed event, so sending again signs them anew.
     */
    fun restore(entries: List<OutgoingMessage>) {
        val known = _items.value.mapTo(HashSet()) { it.localId }
        val back = entries.filter { it.localId !in known }
            .map { it.copy(event = null, state = OutgoingState.FAILED, error = it.error ?: PUBLISH_NOT_SENT) }
        if (back.isNotEmpty()) _items.update { (it + back).capped() }
    }

    /** Drops a failed message (its text went back to the composer, or it went out after all). */
    fun discard(localId: String) {
        _items.update { all -> all.filterNot { it.localId == localId && it.state == OutgoingState.FAILED } }
    }

    /**
     * The room's timeline shows these event ids: their outbox entries are done, whatever their
     * state, also when it shows an earlier try the text was signed again after ([OutgoingMessage.priorIds]).
     */
    fun delivered(channelId: String, eventIds: Set<String>) {
        if (_items.value.none { it.channelId == channelId && it.shownIn(eventIds) }) return
        _items.update { all -> all.filterNot { it.channelId == channelId && it.shownIn(eventIds) } }
    }

    private suspend fun deliver(localId: String) {
        val item = _items.value.firstOrNull { it.localId == localId } ?: return
        val signed = item.event ?: try {
            sign(template(item, clock.nowSeconds()))
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            change(localId) { it.copy(state = OutgoingState.FAILED, error = null) }
            return
        }
        change(localId) { it.copy(event = signed, createdAt = signed.createdAt) }
        val result = try {
            publish(signed)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            PublishResult(signed, false, "$PUBLISH_NOT_SENT: ${e.message.orEmpty()}")
        }
        // `duplicate:` answers a second try of an event the relay already stored.
        val taken = result.accepted || relayReasonPrefix(result.message) == "duplicate"
        val mayBeStored = outcomeUnknown(result.message)
        change(localId) {
            val prior = if (mayBeStored && signed.id !in it.priorIds) it.priorIds + signed.id else it.priorIds
            if (taken) it.copy(state = OutgoingState.SENT, error = null, priorIds = prior)
            else it.copy(state = OutgoingState.FAILED, error = result.message, priorIds = prior)
        }
    }

    /** The event [item] goes out as, in the tag shapes of the Buzz apps. */
    private fun template(item: OutgoingMessage, at: Long): UnsignedEvent = when (item.kind) {
        CommunityKinds.FORUM_POST -> CommunityEventTemplates.forumPost(item.channelId, item.text, at, item.mentions)
        CommunityKinds.FORUM_COMMENT -> CommunityEventTemplates.forumComment(item.channelId, item.replyTo!!.parentId, item.text, at, item.mentions)
        else -> CommunityEventTemplates.streamMessage(item.channelId, item.text, at, item.replyTo, item.mentions)
    }

    private fun change(localId: String, transform: (OutgoingMessage) -> OutgoingMessage) {
        _items.update { all -> all.map { if (it.localId == localId) transform(it) else it } }
    }

    /** Sent messages the timeline never showed (e.g. a room never opened again) go first past the cap; unsent ones stay. */
    private fun List<OutgoingMessage>.capped(): List<OutgoingMessage> {
        val extra = size - MAX_ITEMS
        if (extra <= 0) return this
        val drop = filter { it.state == OutgoingState.SENT }.take(extra).map { it.localId }.toSet()
        return filterNot { it.localId in drop }
    }

    companion object {
        private const val MAX_ITEMS = 200

        private val SENDABLE_KINDS = setOf(CommunityKinds.STREAM_MESSAGE, CommunityKinds.FORUM_POST, CommunityKinds.FORUM_COMMENT)

        /** How long a signed event may wait for a second try as it is; the relay allows 900 s of drift. */
        const val SAME_EVENT_SECONDS = 600L

        /** The relay may have the event after all: it did not answer in time, or the connection dropped after the event went out. */
        fun outcomeUnknown(error: String?): Boolean {
            val reason = error ?: return false
            return when (relayReasonPrefix(reason)) {
                "timeout" -> true
                "offline" -> !reason.startsWith(PUBLISH_NOT_SENT)
                else -> false
            }
        }
    }
}
