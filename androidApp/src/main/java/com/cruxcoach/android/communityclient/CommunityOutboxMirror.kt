package com.cruxcoach.android.communityclient

import androidx.lifecycle.SavedStateHandle
import com.cruxcoach.communityclient.CommunityClient
import com.cruxcoach.communityclient.CommunityMessage
import com.cruxcoach.communityclient.MentionCandidate
import com.cruxcoach.communityclient.OutgoingAttachment
import com.cruxcoach.communityclient.OutgoingMedia
import com.cruxcoach.communityclient.OutgoingMessage
import com.cruxcoach.communityclient.OutgoingState
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch

/**
 * One screen's own messages on their way: room messages, thread replies or forum topics, picked
 * by [belongs]. Mirrors the unsent ones into the saved state under [key] (text, mentions and the
 * attachments' local names, never the signed event) and puts back those the client lost when
 * Android ended the app, as failed messages ([rebuild] gives them their room, thread and kind),
 * signed anew when sent again. [release] gets the attachments of a put-back message that went
 * out after all: their prepared files can go.
 */
internal class OutboxMirror(
    private val client: CommunityClient,
    private val savedState: SavedStateHandle,
    private val key: String,
    private val belongs: (OutgoingMessage) -> Boolean,
    private val rebuild: (UnsentDraft) -> OutgoingMessage,
    private val release: (List<OutgoingAttachment>) -> Unit = {},
) {
    /** Mentions as the user picked them, by local id: the text names them by these labels. */
    private val picked = HashMap<String, List<MentionCandidate>>()

    /** Messages put back from the saved state: the relay may have them after all (see [shown]). */
    private val restoredFromSaved = HashMap<String, UnsentDraft>()

    fun start(scope: CoroutineScope) {
        val saved = UnsentDrafts.decode(savedState.get<ArrayList<String>>(key))
        val known = client.outbox.items.value.mapTo(HashSet()) { it.localId }
        val back = saved.filter { it.localId !in known }
        back.forEach {
            restoredFromSaved[it.localId] = it
            picked[it.localId] = it.mentions
        }
        client.outbox.restore(back.map(rebuild))
        scope.launch {
            client.outbox.items.collect { all ->
                val unsent = all.filter { belongs(it) && it.state != OutgoingState.SENT }
                val drafts = unsent.map { UnsentDraft(it.localId, it.text, it.createdAt, mentionsOf(it), it.attachments) }
                savedState[key] = UnsentDrafts.encode(UnsentDrafts.bounded(drafts))
            }
        }
    }

    /** A message just sent from the screen, with the mentions as picked. */
    fun sent(localId: String, chosen: List<MentionCandidate>, mentions: List<String>) {
        picked[localId] = chosen.filter { it.pubkey in mentions }.distinctBy { it.pubkey }
    }

    /**
     * The relay shows [messages]: a message put back from the saved state has no event id, so it
     * went out before the app ended if one of them is mine with its text from then on.
     */
    fun shown(messages: List<CommunityMessage>) {
        if (restoredFromSaved.isEmpty()) return
        val mine = messages.filter { it.author == client.me }
        restoredFromSaved.values.filter { draft -> mine.any { it.content == sentContent(draft) && it.createdAt >= draft.createdAt - CLOCK_SLACK_SECONDS } }
            .forEach { draft ->
                restoredFromSaved.remove(draft.localId)
                client.outbox.discard(draft.localId)
                release(draft.attachments)
            }
    }

    /** What a put-back message was sent as: its text with the attachments' links; null if one was never uploaded (it cannot have gone). */
    private fun sentContent(draft: UnsentDraft): String? =
        if (draft.attachments.all { it.uploaded != null }) OutgoingMedia.content(draft.text, draft.attachments) else null

    /**
     * A failed message taken back (text, mentions and attachments) and out of the outbox, its
     * attachments handed to [putBack]; null if it is not failed, or if they do not [fit] next to
     * the picks: then it stays failed in the outbox, with nothing lost. One that goes again
     * meanwhile (by itself, on a new connection) is not taken: it goes, and nothing comes back.
     */
    fun takeBack(localId: String, fit: (List<OutgoingAttachment>) -> Boolean, putBack: (List<OutgoingAttachment>) -> Unit): RestoredDraft? {
        val failed = client.outbox.items.value.firstOrNull { it.localId == localId && it.state == OutgoingState.FAILED } ?: return null
        if (!fit(failed.attachments)) return null
        val item = client.outbox.takeBack(localId) ?: return null
        putBack(item.attachments)
        restoredFromSaved.remove(localId)
        return RestoredDraft(localId, item.text, mentionsOf(item), item.attachments)
    }

    /** The mentions of an own message with the labels its text uses: as picked, else as the composer would offer them now. */
    private fun mentionsOf(item: OutgoingMessage): List<MentionCandidate> {
        val chosen = picked[item.localId].orEmpty()
        val offered by lazy { mentionCandidates(item.mentions, RoomPeople(profiles = client.profiles.value), client.me) }
        return item.mentions.mapNotNull { pubkey -> chosen.firstOrNull { it.pubkey == pubkey } ?: offered.firstOrNull { it.pubkey == pubkey } }
    }
}

/**
 * × on a failed message: it goes back into the composer, its attachments into [attach]'s picks;
 * when they do not fit there (or nothing can be picked here) it stays failed in the outbox, and
 * the picks show the line about the limit.
 */
internal fun OutboxMirror.takeBackInto(attach: AttachmentDraft?, localId: String): RestoredDraft? =
    takeBack(localId, fit = { attachments -> attach?.fits(attachments) ?: attachments.isEmpty() }, putBack = { attachments -> attach?.putBack(attachments) })

/** A screen's state, and the own messages of the relay's content it was built from. */
internal class BuiltState<S>(val state: S, val own: List<CommunityMessage>)

/**
 * The states, built on [building], each handed on first; then [shown] gets its own messages, and
 * these leave the outbox ([com.cruxcoach.communityclient.RoomOutbox.delivered]) only once a state
 * that has them as rows was emitted. Taken out earlier, while the content on its way had not
 * reached the build, a state would show such a message neither as a row nor on its way.
 */
internal fun <S> Flow<BuiltState<S>>.shownThen(building: CoroutineDispatcher, shown: (List<CommunityMessage>) -> Unit): Flow<S> {
    val built = flowOn(building)
    return flow {
        built.collect {
            emit(it.state)
            shown(it.own)
        }
    }
}

/** How far the relay's time of an own message may be before the phone's time when it was written. */
private const val CLOCK_SLACK_SECONDS = 60L
