package com.cruxcoach.android.communityclient

import com.cruxcoach.communityclient.DmPreview
import com.cruxcoach.communityclient.MediaKind

/**
 * A DM's newest message as its second line in the room list shows it, made off the main thread
 * ([lastLineOf]): plain words, never Markdown to parse.
 */
data class DmLastLine(
    /** When it was written (unix seconds): the time of day today, else the date. */
    val at: Long,
    /** The user wrote it: "You:" before it. */
    val mine: Boolean,
    /** In a group DM, who else wrote it: their name before it. */
    val from: String? = null,
    /** The message as one plain line; empty for an attachment alone, a deleted message or one of a hidden person. */
    val text: String = "",
    val attachment: MediaKind? = null,
    val deleted: Boolean = false,
    /** By a person the user hid (since): neither words nor attachment show. */
    val hidden: Boolean = false,
)

/** [preview] as its DM's line for [me]: a sender's [name] only in a [group]; nothing of a [hidden] person's message. */
internal fun lastLineOf(preview: DmPreview, me: String, group: Boolean, hidden: Set<String>, name: (String) -> String): DmLastLine {
    val mine = preview.author == me
    val hiddenAuthor = !mine && preview.author in hidden
    return DmLastLine(
        at = preview.createdAt,
        mine = mine,
        from = name(preview.author).takeIf { group && !mine && !hiddenAuthor },
        text = if (preview.deleted || hiddenAuthor) "" else preview.text,
        attachment = preview.attachment.takeIf { !preview.deleted && !hiddenAuthor },
        deleted = preview.deleted,
        hidden = hiddenAuthor,
    )
}
