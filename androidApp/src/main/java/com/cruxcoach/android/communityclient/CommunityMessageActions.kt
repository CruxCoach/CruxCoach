package com.cruxcoach.android.communityclient

import com.cruxcoach.communityclient.CommunityClient
import com.cruxcoach.communityclient.CommunityMessage
import com.cruxcoach.communityclient.OutgoingMedia
import com.cruxcoach.communityclient.PublishResult
import com.cruxcoach.communityclient.ReportTarget
import com.cruxcoach.communityclient.ReportType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** What happened to the last message action, for a short note on screen. */
sealed interface ActionFeedback {
    data class Failed(val reason: PublishError) : ActionFeedback
    data object Reported : ActionFeedback

    /** A reaction drawn at once did not go; its chip went again ([PendingReactions]). */
    data class ReactionNotSent(val reason: PublishError) : ActionFeedback
}

/**
 * The edit of [messageId] being saved or just answered. It lives with the screen's ViewModel, not
 * the dialog: the dialog may close, or the activity be recreated, before the relay answered.
 * [text] is what is being saved, so a dialog opened again shows it. [detached]: the dialog closed
 * while saving, so a refusal shows as a note instead.
 */
data class EditStatus(
    val messageId: String,
    val text: String,
    val saving: Boolean,
    val error: PublishError? = null,
    val saved: Boolean = false,
    val detached: Boolean = false,
)

/** Room roles that may remove other people's messages (the relay checks this too). */
private val MODERATOR_ROLES = setOf("owner", "admin")

fun canModerate(role: String?): Boolean = role in MODERATOR_ROLES

/**
 * Reactions, edits, deletions and reports, shared by the room and the thread screen; the action
 * sheet ([MessageActionsHost]) and the reaction chips call it. Events as in slice 2: kind:7 and
 * its kind:5, kind:40003, kind:5 for own messages, kind:9005 for admins, kind:1984.
 */
class CommunityMessageActions(
    private val client: CommunityClient?,
    private val channelId: String,
    private val scope: CoroutineScope,
) {
    private val _feedback = MutableStateFlow<ActionFeedback?>(null)
    val feedback: StateFlow<ActionFeedback?> = _feedback.asStateFlow()

    // One entry per message being edited, so a second edit never takes the answer of the first.
    private val _edits = MutableStateFlow<Map<String, EditStatus>>(emptyMap())
    val editStatus: StateFlow<Map<String, EditStatus>> = _edits.asStateFlow()

    /** Your reactions on their way: drawn at once, taken back with a note if they do not go. */
    val reactions = PendingReactions(
        scope,
        react = { id, emoji -> requireNotNull(client).react(id, emoji) },
        refused = { _feedback.value = ActionFeedback.ReactionNotSent(it) },
    )

    /** Adds your reaction with [emoji] (drawn at once, [reactions]), or takes it back if you already reacted so. */
    fun toggleReaction(message: CommunityMessage, emoji: String) {
        val c = client ?: return
        val mine = message.reactionId(emoji, c.me)
        if (mine != null) {
            reactions.drop(message.id, emoji)
            run { c.removeReaction(mine) }
        } else {
            reactions.add(message.id, emoji)
        }
    }

    /**
     * Saves new text for your own message; [editStatus] tells how it went. The edit keeps the
     * message's mentions, attachments and custom emoji. It adds no mentions: the edit dialog has
     * no member picker, and guessing from names could notify the wrong people. [text] is what
     * [editableText] gave to change: the attachments' links go after it again, so the edit keeps
     * every attachment with its `imeta` (none can be added or removed here).
     */
    fun edit(message: CommunityMessage, text: String) {
        val c = client ?: return
        val content = OutgoingMedia.editedContent(text.trim(), message.displayContent, message.carriedTags, c.endpoint)
        if (text.isBlank() || content.trim() == message.displayContent.trim()) return
        if (_edits.value[message.id]?.saving == true) return
        _edits.update { it + (message.id to EditStatus(message.id, text.trim(), saving = true)) }
        scope.launch {
            val error = publishError {
                c.editMessage(channelId, message.id, content, message.mentions, message.isBroadcast, message.carriedTags)
            }
            var unseen = false
            _edits.update { all ->
                val current = all[message.id]
                when {
                    // The dialog is closed: nobody waits for this answer.
                    current == null || current.detached -> {
                        unseen = true
                        all - message.id
                    }
                    error == null -> all + (message.id to current.copy(saving = false, saved = true))
                    else -> all + (message.id to current.copy(saving = false, error = error))
                }
            }
            if (unseen && error != null) _feedback.value = ActionFeedback.Failed(error)
        }
    }

    /**
     * The user opened the edit dialog for [messageId] (once per tap, not again after a recreation):
     * a save still running belongs to it again; an old answer is dropped.
     */
    /** The text the edit dialog offers: the message without the links to its attachments. */
    fun editableText(message: CommunityMessage): String =
        client?.let { OutgoingMedia.editableText(message.displayContent, message.carriedTags, it.endpoint) } ?: message.displayContent

    fun editOpened(messageId: String) {
        _edits.update { all ->
            val current = all[messageId] ?: return@update all
            if (current.saving) all + (messageId to current.copy(detached = false)) else all - messageId
        }
    }

    /** The edit dialog for [messageId] closed; a refusal still on its way shows as a note. */
    fun editClosed(messageId: String) {
        _edits.update { all ->
            val current = all[messageId] ?: return@update all
            if (current.saving) all + (messageId to current.copy(detached = true)) else all - messageId
        }
    }

    fun delete(message: CommunityMessage) {
        val c = client ?: return
        run { c.deleteMessage(channelId, message.id) }
    }

    fun remove(message: CommunityMessage) {
        val c = client ?: return
        run { c.removeMessage(channelId, message.id) }
    }

    fun report(target: ReportTarget, type: ReportType, reason: String) {
        val c = client ?: return
        run(onDone = { _feedback.value = ActionFeedback.Reported }) { c.report(target, type, reason) }
    }

    fun clearFeedback() {
        _feedback.value = null
    }

    private fun run(onDone: () -> Unit = {}, block: suspend () -> PublishResult) {
        scope.launch {
            val error = publishError(block)
            if (error != null) _feedback.value = ActionFeedback.Failed(error) else onDone()
        }
    }
}
