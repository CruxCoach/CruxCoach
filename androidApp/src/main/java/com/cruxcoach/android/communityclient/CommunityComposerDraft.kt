package com.cruxcoach.android.communityclient

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.cruxcoach.communityclient.MentionCandidate
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * The draft of one composer, as the room and thread view models keep it ([CommunityDrafts]): a
 * room's or DM's ([DraftKey.root] empty), or a thread's or forum topic's. Without a running client
 * nothing is kept, and the composer starts empty, as before.
 */
internal class ComposerDraftSlot(private val drafts: CommunityDrafts?, private val key: DraftKey) {
    /** The drafts were read from the file: [current] knows this one now. */
    val ready: StateFlow<Boolean> = drafts?.loaded ?: MutableStateFlow(true)

    /** What is kept now: the last change of any screen with this composer. */
    fun current(): ComposerDraft? = drafts?.get(key)

    /** The field changed: typing, a person picked by `@`, a failed message taken back, or Send emptying it. */
    fun changed(text: String, mentions: List<MentionCandidate>) {
        drafts?.put(key, text, mentions)
    }

    /** The message was taken: the draft goes, and so does its write still waiting. */
    fun sent() {
        drafts?.clear(key)
    }
}

/**
 * What the composer starts from and where it reports: [current] is the kept draft, known once
 * [ready]; every change of the field goes to [onChange].
 */
@Stable
class ComposerDraftUi(
    val ready: Boolean,
    val current: () -> ComposerDraft?,
    val onChange: (text: String, mentions: List<MentionCandidate>) -> Unit,
)

/** [slot] for the composer; changes once, when the drafts were read. */
@Composable
internal fun rememberComposerDraft(slot: ComposerDraftSlot): ComposerDraftUi {
    val ready by slot.ready.collectAsStateWithLifecycle()
    return remember(slot, ready) { ComposerDraftUi(ready, slot::current, slot::changed) }
}
