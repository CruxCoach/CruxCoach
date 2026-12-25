package com.cruxcoach.android.communityclient

import com.cruxcoach.communityclient.MentionCandidate
import com.cruxcoach.communityclient.OutgoingAttachment

/**
 * An own room message that has not reached the relay, as the room screen keeps it in its saved
 * state: if Android ends the app in the background, the text comes back as a failed message.
 * No signed event: it is signed anew when sent again. Nothing goes to disk here (that is S19);
 * its [attachments] are files in the community's outgoing folder, named, with what the server
 * answered for those already uploaded (they are not uploaded again).
 */
internal data class UnsentDraft(
    val localId: String,
    val text: String,
    val createdAt: Long,
    val mentions: List<MentionCandidate>,
    val attachments: List<OutgoingAttachment> = emptyList(),
)

internal object UnsentDrafts {
    /** Saved state goes through a Binder transaction, which has about 1 MB for everything. */
    const val MAX_ENTRIES = 10
    const val MAX_TEXT_CHARS = 100_000

    /** The newest drafts that fit, oldest first: at most [MAX_ENTRIES], at most [MAX_TEXT_CHARS] of text together. */
    fun bounded(drafts: List<UnsentDraft>): List<UnsentDraft> {
        val kept = ArrayList<UnsentDraft>()
        var chars = 0
        for (draft in drafts.sortedByDescending { it.createdAt }) {
            if (kept.size == MAX_ENTRIES || chars + draft.text.length > MAX_TEXT_CHARS) break
            chars += draft.text.length
            kept += draft
        }
        return kept.reversed()
    }

    /** Marks a draft's attachments after its mentions; a local id never looks like it. */
    private const val ATTACHMENTS = "\u0001attachments"

    /**
     * One flat list of strings, a type saved state takes as it is. A draft with attachments gets
     * [ATTACHMENTS], their count and their fields after its mentions; one without is written as before.
     */
    fun encode(drafts: List<UnsentDraft>): ArrayList<String> = ArrayList<String>().apply {
        for (draft in drafts) {
            add(draft.localId)
            add(draft.createdAt.toString())
            add(draft.text)
            add(draft.mentions.size.toString())
            draft.mentions.forEach { add(it.pubkey); add(it.label) }
            if (draft.attachments.isNotEmpty()) {
                add(ATTACHMENTS)
                add(draft.attachments.size.toString())
                addAll(OutgoingAttachments.encode(draft.attachments))
            }
        }
    }

    /** The drafts back; a list cut short or garbled keeps the whole drafts before the damage. */
    fun decode(flat: List<String>?): List<UnsentDraft> {
        if (flat == null) return emptyList()
        val drafts = ArrayList<UnsentDraft>()
        var i = 0
        while (i + 4 <= flat.size) {
            val createdAt = flat[i + 1].toLongOrNull() ?: break
            val count = flat[i + 3].toIntOrNull()?.takeIf { it >= 0 && i + 4 + 2 * it <= flat.size } ?: break
            val mentions = (0 until count).map { MentionCandidate(flat[i + 4 + 2 * it], flat[i + 5 + 2 * it]) }
            var next = i + 4 + 2 * count
            var attachments = emptyList<OutgoingAttachment>()
            if (next < flat.size && flat[next] == ATTACHMENTS) {
                val n = flat.getOrNull(next + 1)?.toIntOrNull() ?: break
                attachments = OutgoingAttachments.decode(flat, next + 2, n)
                if (attachments.size != n) break
                next += 2 + n * OutgoingAttachments.FIELDS
            }
            drafts += UnsentDraft(flat[i], flat[i + 2], createdAt, mentions, attachments)
            i = next
        }
        return drafts
    }
}
