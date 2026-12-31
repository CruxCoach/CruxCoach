package com.cruxcoach.communityclient

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlin.random.Random

/** Where an own message stands before the room shows it from the relay. */
enum class OutgoingState {
    /** Signing or waiting for the relay's answer. */
    SENDING,

    /**
     * Signing failed or the relay did not take it; "send again" is up to the user. One that failed
     * only for want of a connection goes again by itself once the session is back ([RoomOutbox.reconnected]).
     */
    FAILED,

    /** The relay took it; it goes once the room's timeline has it. */
    SENT,
}

/**
 * An own message that left the outbox once a screen showed it ([RoomOutbox.delivered]): its
 * [localId], and the event id of the one copy whose row keeps that local id as its key ([rowId]),
 * the newest try the screen showed.
 */
data class DeliveredAs(val localId: String, val rowId: String)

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
    /** Pictures and files that go with it: each is uploaded first (once), then the event names them. */
    val attachments: List<OutgoingAttachment> = emptyList(),
    /** 0..1 while its attachments upload, else null. */
    val uploadProgress: Float? = null,
    /**
     * Failed only for want of a connection: it goes again by itself once the session is back
     * ([RoomOutbox.reconnected]), so it is still on its way, not "not sent". False again once it
     * goes, or when the connection came and it may not go by itself.
     */
    val waitsForConnection: Boolean = false,
) {
    /** The signer refused; one that never answered says so in [error] ([SIGNER_NO_ANSWER]). */
    val signFailed: Boolean get() = state == OutgoingState.FAILED && event == null && error == null

    /** The timeline shows this message under one of [eventIds]: the current event or one the relay may have stored. */
    fun shownIn(eventIds: Set<String>): Boolean = event?.id in eventIds || priorIds.any { it in eventIds }

    /** Every event id it went out as, the newest try first: the current event, then the earlier ones. */
    val sentAs: List<String> get() = (listOfNotNull(event?.id) + priorIds.asReversed()).distinct()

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
 *
 * A message with attachments uploads them first through [uploader], one after the other, then
 * signs the event with one `imeta` tag and one Markdown link per attachment. A file the server
 * took is not uploaded again when the message is sent again.
 *
 * Each conversation (a room's timeline, a forum's new topics, one thread, one topic's comments)
 * keeps the order its messages were sent (or sent again) in: a message uploads, is signed and
 * handed to the relay before the next one of the same conversation starts, so a text sent after
 * a photo waits behind its upload. Other conversations do not wait for it. Across all of them
 * only one upload runs at a time (Buzz allows two per key), and every event is signed at least a
 * second after the one before, so the timeline keeps the order. The relay's answer is awaited
 * outside the turn.
 *
 * A message that failed only because there was no connection (it never got out, the line dropped,
 * or the relay did not answer) goes again by itself on the session's next connection: once, in the
 * order the messages were sent, and never so that it could show twice ([reconnected]). One the
 * relay refused keeps waiting for the user's "send again".
 */
class RoomOutbox(
    private val scope: CoroutineScope,
    private val sign: suspend (UnsignedEvent) -> CommunityEvent,
    private val publish: suspend (CommunityEvent) -> PublishResult,
    private val clock: UnixClock,
    private val uploader: MediaUploader? = null,
    /** The session's sign-in count while it is connected, else null: a higher count is a later connection. */
    private val connection: () -> Int? = { null },
) {
    private val _items = MutableStateFlow<List<OutgoingMessage>>(emptyList())

    /** Every message on its way, oldest first. */
    val items: StateFlow<List<OutgoingMessage>> = _items.asStateFlow()

    private val _shownAs = MutableStateFlow<Map<String, DeliveredAs>>(emptyMap())

    /**
     * Event id → local id of the messages that left the outbox because a screen showed them
     * ([delivered]), the newest [MAX_SHOWN_AS]; every id a message went out as, each with the one
     * copy whose row keeps the local id ([DeliveredAs.rowId]). A screen keys that copy of such a
     * message as it keyed the message on its way, so the row stays one row. Ids only. Written
     * before the outbox drops the message: a state built without it finds it here.
     */
    val shownAs: Map<String, DeliveredAs> get() = _shownAs.value

    /** Deliveries waiting for their turn, per conversation ([conversationOf]), first in line first. */
    private val turns = MutableStateFlow<Map<String, List<Any>>>(emptyMap())

    /** One upload at a time across all conversations. */
    private val uploadGate = Semaphore(1)

    /** Signing, one event at a time: conversations sign side by side now. Guards [lastSignedAt]. */
    private val signLock = Mutex()

    /** The time of the last event signed here: the next one is signed at least a second later, so the timeline keeps the send order. */
    private var lastSignedAt = 0L

    /**
     * Messages that failed only for want of a connection, with the connection their try went out
     * on ([NO_CONNECTION] for none): they go again on a later one.
     */
    private val waiting = MutableStateFlow<Map<String, Int>>(emptyMap())

    /**
     * Adds [text] to [channelId]'s outbox at once and sends it; returns its local id. [replyTo]:
     * the thread a reply goes to, or the topic a comment ([kind] 45003) answers; [kind] 45001 is
     * a new topic. [attachments] are uploaded before the event is signed.
     */
    fun send(
        channelId: String,
        text: String,
        mentions: List<String>,
        replyTo: ThreadRef? = null,
        kind: Int = CommunityKinds.STREAM_MESSAGE,
        attachments: List<OutgoingAttachment> = emptyList(),
    ): String {
        require(kind in SENDABLE_KINDS) { "not a message kind: $kind" }
        require((kind == CommunityKinds.FORUM_COMMENT) <= (replyTo != null)) { "a comment needs its topic" }
        require(kind != CommunityKinds.FORUM_POST || replyTo == null) { "a topic answers nothing" }
        val localId = "local-" + Random.nextLong().toULong().toString(16)
        require(attachments.size <= OutgoingMedia.MAX_ATTACHMENTS) { "too many attachments" }
        val item = OutgoingMessage(localId, channelId, text, mentions.distinct(), clock.nowSeconds(), replyTo = replyTo, kind = kind, attachments = attachments)
        _items.update { (it + item).capped() }
        val conversation = conversationOf(item)
        val turn = queueTurn(conversation)
        scope.launch { deliver(localId, conversation, turn) }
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
        var again: String? = null
        _items.update { all ->
            all.map { item ->
                if (item.localId != localId || item.state != OutgoingState.FAILED) return@map item
                again = conversationOf(item)
                retried(item, now)
            }
        }
        val conversation = again ?: return
        waiting.update { it - localId }
        val turn = queueTurn(conversation)
        scope.launch { deliver(localId, conversation, turn) }
    }

    /**
     * The session signed in again: the messages that failed only for want of a connection on an
     * earlier one go again, in the order they were sent. A message that never left the phone is
     * signed anew; one the relay may have goes as that same event while it is young enough
     * ([SAME_EVENT_SECONDS]), so the relay keeps it once. Otherwise it could show twice, so it
     * waits for the user's "send again" like a refused one.
     */
    fun reconnected() {
        val on = connection() ?: return
        var due: Set<String> = emptySet()
        // Taken out of the waiting list in one step: two calls never send a message twice.
        waiting.update { all -> all.filterValues { it < on }.keys.also { due = it }.let { all - it } }
        if (due.isEmpty()) return
        val now = clock.nowSeconds()
        val again = ArrayList<Pair<String, String>>()
        _items.update { all ->
            again.clear()
            all.map { item ->
                if (item.localId !in due) return@map item
                // It could show twice: it waits for "send again" like a refused one.
                if (!goesByItself(item, now)) return@map item.copy(waitsForConnection = false)
                again += item.localId to conversationOf(item)
                retried(item, now)
            }
        }
        for ((localId, conversation) in again) {
            val turn = queueTurn(conversation)
            scope.launch { deliver(localId, conversation, turn) }
        }
    }

    /**
     * A failed message sent again: the same signed event while the relay may have it (an earlier
     * try got no answer in time, or the line dropped after it went out) and it is young enough,
     * else none, so it is signed anew ([resend]).
     */
    private fun retried(item: OutgoingMessage, now: Long): OutgoingMessage {
        val same = item.event?.takeIf { (outcomeUnknown(item.error) || it.id in item.priorIds) && now - it.createdAt <= SAME_EVENT_SECONDS }
        return item.copy(state = OutgoingState.SENDING, error = null, event = same, waitsForConnection = false)
    }

    /**
     * Whether a waiting message may go by itself now without showing twice: it never reached the
     * relay (signed anew then), or the only event the relay may have is the one that goes again.
     */
    private fun goesByItself(item: OutgoingMessage, now: Long): Boolean {
        if (item.state != OutgoingState.FAILED || !connectionLost(item.error)) return false
        if (item.priorIds.isEmpty()) return true
        val event = item.event ?: return false
        return item.priorIds.all { it == event.id } && now - event.createdAt <= SAME_EVENT_SECONDS
    }

    /** [localId] failed for want of connection [on]: it waits for a later one, or goes now if that came meanwhile. */
    private fun waitForConnection(localId: String, on: Int) {
        waiting.update { it + (localId to on) }
        val now = connection()
        if (now != null && now > on) reconnected()
    }

    /**
     * Puts back messages a room screen saved before the app was closed, unless they are here
     * already: failed, without a signed event, so sending again signs them anew.
     */
    fun restore(entries: List<OutgoingMessage>) {
        val known = _items.value.mapTo(HashSet()) { it.localId }
        val back = entries.filter { it.localId !in known }
            .map { it.copy(event = null, state = OutgoingState.FAILED, error = it.error ?: PUBLISH_NOT_SENT, uploadProgress = null, waitsForConnection = false) }
        if (back.isNotEmpty()) _items.update { (it + back).capped() }
    }

    /**
     * Takes a failed message out, to be written again; null if it is not failed (any more): one
     * that goes again meanwhile, also by itself on a new connection ([reconnected]), stays and
     * goes. One step against that, so a message never both goes and comes back to be written.
     */
    fun takeBack(localId: String): OutgoingMessage? {
        var taken: OutgoingMessage? = null
        _items.update { all ->
            taken = all.firstOrNull { it.localId == localId && it.state == OutgoingState.FAILED }
            if (taken == null) all else all.filterNot { it.localId == localId }
        }
        val item = taken ?: return null
        waiting.update { it - localId }
        return item
    }

    /** Drops a failed message (it went out after all). */
    fun discard(localId: String) {
        _items.update { all -> all.filterNot { it.localId == localId && it.state == OutgoingState.FAILED } }
        waiting.update { it - localId }
    }

    /**
     * The room's timeline shows these event ids: their outbox entries are done, whatever their
     * state, also when it shows an earlier try the text was signed again after ([OutgoingMessage.priorIds]).
     */
    fun delivered(channelId: String, eventIds: Set<String>) {
        val done = _items.value.filter { it.channelId == channelId && it.shownIn(eventIds) }
        if (done.isEmpty()) return
        val gone = done.mapTo(HashSet()) { it.localId }
        // Shown, so signed after all its uploads: the prepared files can go, also when the relay's answer was lost.
        // They go first, so nobody sees the message leave the outbox while its files are still there.
        val files = done.flatMap { it.attachments }
        if (files.isNotEmpty()) uploader?.sent(files)
        // Before the outbox drops them, so no state is built without either.
        // The row keeps the newest try shown: if the relay stored an earlier one as well, that copy is a row of its own.
        val ids = done.flatMap { item ->
            val sentAs = item.sentAs
            val kept = DeliveredAs(item.localId, sentAs.first { it in eventIds })
            sentAs.map { it to kept }
        }
        _shownAs.update { known -> (known + ids).let { all -> if (all.size <= MAX_SHOWN_AS) all else all.entries.drop(all.size - MAX_SHOWN_AS).associate { it.toPair() } } }
        _items.update { all -> all.filterNot { it.localId in gone } }
        waiting.update { it - gone }
    }

    /** The conversation a message keeps its order in: its thread or topic, else its room (a forum: its new topics). */
    private fun conversationOf(item: OutgoingMessage): String = item.channelId + "/" + item.replyTo?.rootId.orEmpty()

    /** A place at the end of [conversation]'s line, taken when the message is sent so the order is the user's. */
    private fun queueTurn(conversation: String): Any = Any().also { turn ->
        turns.update { all -> all + (conversation to (all[conversation].orEmpty() + turn)) }
    }

    private suspend fun deliver(localId: String, conversation: String, turn: Any) {
        val started = try {
            turns.first { it[conversation]?.firstOrNull() === turn }
            start(localId)
        } finally {
            turns.update { all ->
                val rest = all[conversation].orEmpty().filterNot { it === turn }
                if (rest.isEmpty()) all - conversation else all + (conversation to rest)
            }
        }
        val (item, signed, answer, on) = started ?: return
        val result = answer.await()
        // `duplicate:` answers a second try of an event the relay already stored.
        val taken = result.accepted || relayReasonPrefix(result.message) == "duplicate"
        val mayBeStored = outcomeUnknown(result.message)
        // Taken: the prepared files go before the message counts as sent, so "sent" never shows with its files still there.
        if (taken && item.attachments.isNotEmpty()) uploader?.sent(item.attachments)
        change(localId) {
            val prior = if (mayBeStored && signed.id !in it.priorIds) it.priorIds + signed.id else it.priorIds
            if (taken) it.copy(state = OutgoingState.SENT, error = null, priorIds = prior)
            else it.copy(state = OutgoingState.FAILED, error = result.message, priorIds = prior, waitsForConnection = connectionLost(result.message))
        }
        if (!taken && connectionLost(result.message)) waitForConnection(localId, on)
    }

    /** One try of a message on its way: the event, the relay's answer to come, and the connection it went out on. */
    private data class Attempt(val item: OutgoingMessage, val signed: CommunityEvent, val answer: Deferred<PublishResult>, val on: Int)

    /**
     * The message's turn: uploads what the server does not have yet, signs it (unless the same
     * event goes again) and hands it to the relay. Null when it failed on the way (it is failed then).
     */
    private suspend fun start(localId: String): Attempt? {
        if (!uploadAll(localId, connection() ?: NO_CONNECTION)) return null
        val item = _items.value.firstOrNull { it.localId == localId } ?: return null
        val signed = item.event ?: try {
            signLock.withLock {
                sign(template(item, maxOf(clock.nowSeconds(), lastSignedAt + 1))).also { lastSignedAt = maxOf(lastSignedAt, it.createdAt) }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            val error = if (e is SignerNoAnswerException) SIGNER_NO_ANSWER else null
            change(localId) { it.copy(state = OutgoingState.FAILED, error = error, waitsForConnection = false) }
            return null
        }
        change(localId) { it.copy(event = signed, createdAt = signed.createdAt) }
        // After signing, which may have waited for Amber: the connection the event goes out on.
        val on = connection() ?: NO_CONNECTION
        // Started at once, so it is in the session's queue before the next message is.
        val answer = scope.async(start = CoroutineStart.UNDISPATCHED) {
            try {
                publish(signed)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                PublishResult(signed, false, "$PUBLISH_NOT_SENT: ${e.message.orEmpty()}")
            }
        }
        return Attempt(item, signed, answer, on)
    }

    /**
     * Uploads the attachments the server does not have yet, one after the other, with the
     * progress over all of them on the message. False when one failed: the message is failed
     * then, with the upload's reason (none when its token was not signed, as for a refused event).
     * A message that keeps its signed event uploaded everything before. [on]: the session's
     * connection when the uploads started, for an upload that failed for want of a connection.
     */
    private suspend fun uploadAll(localId: String, on: Int): Boolean {
        val item = _items.value.firstOrNull { it.localId == localId } ?: return false
        if (item.event != null) return true
        val pending = item.attachments.indices.filter { item.attachments[it].uploaded == null }
        if (pending.isEmpty()) return true
        val up = uploader ?: return false.also { failUpload(localId, NO_MEDIA_SERVER, on) }
        val total = item.attachments.size
        var done = total - pending.size
        for (index in pending) {
            val attachment = _items.value.firstOrNull { it.localId == localId }?.attachments?.getOrNull(index) ?: return false
            var shown = -1
            val report: (Float) -> Unit = { fraction ->
                val percent = ((done + fraction.coerceIn(0f, 1f)) * 100 / total).toInt()
                if (percent != shown) {
                    shown = percent
                    change(localId) { it.copy(uploadProgress = percent / 100f) }
                }
            }
            val blob = try {
                uploadGate.withPermit {
                    report(0f)
                    up.upload(attachment, report)
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: UploadSignException) {
                failUpload(localId, if (e.noAnswer) SIGNER_NO_ANSWER else null, on)
                return false
            } catch (e: MediaUploadException) {
                failUpload(localId, e.reason, on)
                return false
            } catch (e: Exception) {
                failUpload(localId, "$PUBLISH_NOT_SENT: upload", on)
                return false
            }
            change(localId) { it.copy(attachments = it.attachments.mapIndexed { i, a -> if (i == index) a.copy(uploaded = blob) else a }) }
            done++
        }
        change(localId) { it.copy(uploadProgress = null) }
        return true
    }

    private fun failUpload(localId: String, reason: String?, on: Int) {
        change(localId) { it.copy(state = OutgoingState.FAILED, error = reason, uploadProgress = null, waitsForConnection = connectionLost(reason)) }
        if (connectionLost(reason)) waitForConnection(localId, on)
    }

    /** The event [item] goes out as, in the tag shapes of the Buzz apps: attachments as `imeta` tags and Markdown links. */
    private fun template(item: OutgoingMessage, at: Long): UnsignedEvent {
        val content = OutgoingMedia.content(item.text, item.attachments)
        val base = when (item.kind) {
            CommunityKinds.FORUM_POST -> CommunityEventTemplates.forumPost(item.channelId, content, at, item.mentions)
            CommunityKinds.FORUM_COMMENT -> CommunityEventTemplates.forumComment(item.channelId, item.replyTo!!.parentId, content, at, item.mentions)
            else -> CommunityEventTemplates.streamMessage(item.channelId, content, at, item.replyTo, item.mentions)
        }
        return if (item.attachments.isEmpty()) base else base.copy(tags = base.tags + item.attachments.map(OutgoingMedia::imetaTag))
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

        /** How many delivered messages [shownAs] remembers. */
        private const val MAX_SHOWN_AS = 500

        private val SENDABLE_KINDS = setOf(CommunityKinds.STREAM_MESSAGE, CommunityKinds.FORUM_POST, CommunityKinds.FORUM_COMMENT)

        /** How long a signed event may wait for a second try as it is; the relay allows 900 s of drift. */
        const val SAME_EVENT_SECONDS = 600L

        /** The connection of a try made while the session was not connected: before every connection. */
        private const val NO_CONNECTION = -1

        /** A message with attachments and no media server to take them: a connection does not help. */
        private const val NO_MEDIA_SERVER = "$PUBLISH_NOT_SENT: no media server"

        /**
         * The message failed only for want of a connection: it never left the phone (also an
         * upload that did not go through), the line dropped after it went out, or no answer came.
         */
        fun connectionLost(error: String?): Boolean {
            val reason = error ?: return false
            return reason != NO_MEDIA_SERVER && relayReasonPrefix(reason).let { it == "offline" || it == "timeout" }
        }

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
