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
 * An own room message on its way. The signed [event] is kept, so sending again sends exactly
 * the same event: the same id, which the relay stores only once even if the first try arrived
 * after all. [error] is the relay's or the connection's reason (NIP-01 prefix); a failure with
 * no [event] means signing failed (e.g. refused in Amber), and sending again signs anew.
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
) {
    val signFailed: Boolean get() = state == OutgoingState.FAILED && event == null
}

/**
 * Own room messages from the moment the user sends them until the room's timeline shows them.
 * It lives as long as the client (the app process), not as long as a room screen, so a text
 * that did not go out is still there when the user comes back to the room.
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

    /** Adds [text] to [channelId]'s outbox at once and sends it; returns its local id. */
    fun send(channelId: String, text: String, mentions: List<String>): String {
        val localId = "local-" + Random.nextLong().toULong().toString(16)
        val item = OutgoingMessage(localId, channelId, text, mentions.distinct(), clock.nowSeconds())
        _items.update { (it + item).capped() }
        scope.launch { deliver(localId) }
        return localId
    }

    /** Sends a failed message again: the same signed event, or a new signature if signing failed. */
    fun resend(localId: String) {
        var again = false
        _items.update { all ->
            all.map { if (it.localId == localId && it.state == OutgoingState.FAILED) it.copy(state = OutgoingState.SENDING, error = null).also { again = true } else it }
        }
        if (again) scope.launch { deliver(localId) }
    }

    /** Drops a failed message the user does not want to send any more. */
    fun discard(localId: String) {
        _items.update { all -> all.filterNot { it.localId == localId && it.state == OutgoingState.FAILED } }
    }

    /** The room's timeline shows these event ids: their outbox entries are done, whatever their state. */
    fun delivered(channelId: String, eventIds: Set<String>) {
        if (_items.value.none { it.channelId == channelId && it.event?.id in eventIds }) return
        _items.update { all -> all.filterNot { it.channelId == channelId && it.event?.id in eventIds } }
    }

    private suspend fun deliver(localId: String) {
        val item = _items.value.firstOrNull { it.localId == localId } ?: return
        val signed = item.event ?: try {
            sign(CommunityEventTemplates.streamMessage(item.channelId, item.text, clock.nowSeconds(), mentions = item.mentions))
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
            PublishResult(signed, false, "offline: ${e.message ?: "not sent"}")
        }
        // `duplicate:` answers a second try of an event the relay already stored.
        val taken = result.accepted || relayReasonPrefix(result.message) == "duplicate"
        change(localId) {
            if (taken) it.copy(state = OutgoingState.SENT, error = null) else it.copy(state = OutgoingState.FAILED, error = result.message)
        }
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

    private companion object {
        const val MAX_ITEMS = 200
    }
}
