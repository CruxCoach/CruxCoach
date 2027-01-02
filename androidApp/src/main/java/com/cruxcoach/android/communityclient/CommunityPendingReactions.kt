package com.cruxcoach.android.communityclient

import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableStateMapOf
import com.cruxcoach.communityclient.CommunityMessage
import com.cruxcoach.communityclient.PublishResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The user's reactions from the tap until the relay's copy shows them: the chip is drawn in the
 * next frame ([on]); refused, or without an answer in time, it goes again and [refused] says why
 * in a short note. Taken, it stays until the copy can have come ([ECHO_WAIT_MS]); the copy draws
 * the same chip, so nothing changes when it comes. Only on the main thread.
 */
@Stable
class PendingReactions(
    private val scope: CoroutineScope,
    private val react: suspend (messageId: String, emoji: String) -> PublishResult,
    private val refused: (PublishError) -> Unit,
    private val echoWaitMs: Long = ECHO_WAIT_MS,
) {
    private class Pending

    /** Message id and emoji → the reaction on its way. */
    private val pending = mutableStateMapOf<Pair<String, String>, Pending>()

    /** Reacts with [emoji] to [messageId]: drawn at once, sent, taken back if it does not go. Once while it is on its way. */
    fun add(messageId: String, emoji: String) {
        val key = messageId to emoji
        if (key in pending) return
        val entry = Pending()
        pending[key] = entry
        scope.launch {
            val error = publishError { react(messageId, emoji) }
            if (error == null) delay(echoWaitMs)
            // Not one that came after this one was dropped ([drop]).
            if (pending[key] === entry) pending.remove(key)
            if (error != null) refused(error)
        }
    }

    /** The copy shows the reaction (the user takes it back now): no longer drawn from here. */
    fun drop(messageId: String, emoji: String) {
        pending.remove(messageId to emoji)
    }

    /** How many reactions are on their way; read in a composition, it runs again whenever one comes or goes. */
    fun count(): Int = pending.size

    /** [message] as drawn: with the user's reactions on their way. */
    fun on(message: CommunityMessage, me: String): CommunityMessage {
        if (pending.isEmpty()) return message
        var reactions: MutableMap<String, Set<String>>? = null
        for ((id, emoji) in pending.keys) {
            if (id != message.id || me in message.reactions[emoji].orEmpty()) continue
            val all = reactions ?: message.reactions.toMutableMap().also { reactions = it }
            all[emoji] = all[emoji].orEmpty() + me
        }
        return reactions?.let { message.copy(reactions = it) } ?: message
    }

    private companion object {
        /** How long a taken reaction is drawn from here at most: its copy comes well before. */
        const val ECHO_WAIT_MS = 10_000L
    }
}
