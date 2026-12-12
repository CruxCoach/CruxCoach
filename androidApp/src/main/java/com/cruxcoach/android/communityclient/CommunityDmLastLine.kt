package com.cruxcoach.android.communityclient

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Videocam
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import com.cruxcoach.android.R
import com.cruxcoach.communityclient.DmPreview
import com.cruxcoach.communityclient.MediaKind
import com.cruxcoach.communityclient.OutgoingState
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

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
    /** The user's message still in the outbox: the clock while it goes, the warning sign when it did not; null once out. */
    val sending: OutgoingState? = null,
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

/**
 * A room's row as it is ([content] in a [Row] with [modifier]); a DM's ([dm] not null) the same on
 * top and its newest message below ([DmLastLineRow]), in line with the name.
 */
@Composable
internal fun RoomRowFrame(
    dm: DmLook?,
    modifier: Modifier,
    verticalAlignment: Alignment.Vertical,
    horizontalArrangement: Arrangement.Horizontal,
    content: @Composable RowScope.() -> Unit,
) {
    if (dm == null) {
        Row(modifier, horizontalArrangement, verticalAlignment, content)
        return
    }
    // Under the name: past the symbol (24 dp, as DmSymbol) and the gap after it; at large font sizes
    // from the row's start, where the words need the room more than the line its alignment.
    val large = LocalDensity.current.fontScale > COMPACT_FONT_SCALE
    Column(modifier, verticalArrangement = Arrangement.Center) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement, verticalAlignment, content)
        Box(Modifier.padding(start = if (large) 0.dp else 24.dp + horizontalArrangement.spacing)) { DmLastLineRow(dm.last) }
    }
}

/**
 * A DM's second line: "You:" (in a group the sender's name), the message as plain words with its
 * attachment's symbol, or only a symbol for a deleted message (a bin) or a hidden person's (a
 * crossed-out eye); the time on the right. Without a known message an empty line, so the row never
 * grows when one comes. TalkBack reads it as one phrase after the name, with the symbol's word
 * ("Deleted", "Hidden", "Picture", …) from its own label, not from the text on screen.
 */
@Composable
internal fun DmLastLineRow(line: DmLastLine?) {
    val style = MaterialTheme.typography.bodyMedium
    val color = MaterialTheme.colorScheme.onSurfaceVariant
    if (line == null) {
        Text("", style = style, maxLines = 1, modifier = Modifier.testTag("community_dm_last_none"))
        return
    }
    val prefix = when {
        line.mine -> stringResource(R.string.community_list_preview_from, stringResource(R.string.community_client_you))
        line.from != null -> stringResource(R.string.community_list_preview_from, line.from)
        else -> null
    }
    // Deleted and hidden: the symbol alone on screen, its word only for TalkBack.
    val label = when {
        line.deleted -> stringResource(R.string.community_list_preview_deleted)
        line.hidden -> stringResource(R.string.community_hidden_run)
        else -> null
    }
    val icon = when {
        line.deleted -> Icons.Outlined.Delete
        line.hidden -> Icons.Outlined.VisibilityOff
        else -> line.attachment?.let(::attachmentIcon)
    }
    val time = lastLineTime(line.at)
    val status = when (line.sending) {
        OutgoingState.SENDING -> stringResource(R.string.community_room_sending)
        OutgoingState.FAILED -> stringResource(R.string.community_room_not_sent)
        else -> null
    }
    val (body, spoken) = dmLineWords(line, prefix, label, line.attachment?.let { attachmentWord(it) }, time, status)
    Row(
        Modifier.fillMaxWidth().testTag("community_dm_last").clearAndSetSemantics { contentDescription = spoken },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            buildAnnotatedString {
                if (prefix != null) {
                    append(prefix)
                    append(' ')
                }
                if (icon != null) {
                    appendInlineContent(SYMBOL, " ")
                    if (body.isNotEmpty()) append(' ')
                }
                append(body)
            },
            inlineContent = icon?.let { symbol(it) }.orEmpty(),
            style = style,
            color = color,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            // As the room's own rows: the clock while it goes, the warning sign when it did not; TalkBack hears it with the line.
            when (line.sending) {
                OutgoingState.SENDING -> Icon(Icons.Outlined.Schedule, null, Modifier.size(14.dp), tint = color)
                OutgoingState.FAILED -> Icon(Icons.Outlined.ErrorOutline, null, Modifier.size(14.dp), tint = MaterialTheme.colorScheme.error)
                else -> Unit
            }
            Text(time, style = MaterialTheme.typography.labelMedium, color = color, maxLines = 1, softWrap = false)
        }
    }
}

/**
 * What [line] shows beside its symbol (after the [prefix]) and what TalkBack hears of it: a deleted
 * message or a hidden person's shows no word, its [label] is heard; an attachment shows its word
 * ([attachment]) only where it comes without words, and is heard before them. An own message on its
 * way is heard with its [status] ("Sending", "not sent") before the time.
 */
internal fun dmLineWords(line: DmLastLine, prefix: String?, label: String?, attachment: String?, time: String, status: String? = null): Pair<String, String> {
    val word = label ?: attachment
    val shown = if (label != null) "" else line.text.ifEmpty { attachment.orEmpty() }
    val spoken = listOfNotNull(prefix, word, line.text.takeIf { label == null && it.isNotEmpty() }).joinToString(" ") +
        status?.let { ", $it" }.orEmpty() + ", " + time
    return shown to spoken
}

private const val SYMBOL = "symbol"

private fun symbol(icon: ImageVector): Map<String, InlineTextContent> = mapOf(
    SYMBOL to InlineTextContent(Placeholder(1.em, 1.em, PlaceholderVerticalAlign.TextCenter)) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.fillMaxSize())
    },
)

@Composable
private fun attachmentWord(kind: MediaKind): String = stringResource(
    when (kind) {
        MediaKind.IMAGE -> R.string.community_notify_picture
        MediaKind.VIDEO -> R.string.community_notify_video
        MediaKind.VOICE -> R.string.community_notify_voice
        MediaKind.FILE -> R.string.community_notify_file
    },
)

private fun attachmentIcon(kind: MediaKind): ImageVector = when (kind) {
    MediaKind.IMAGE -> Icons.Outlined.Image
    MediaKind.VIDEO -> Icons.Outlined.Videocam
    MediaKind.VOICE -> Icons.Outlined.Mic
    MediaKind.FILE -> Icons.Outlined.AttachFile
}

/** [at] as the line shows it: the time of day when it is today here, else the short date, in the app's language. */
@Composable
private fun lastLineTime(at: Long): String {
    val locale = LocalConfiguration.current.locales[0]
    val hours24 = android.text.format.DateFormat.is24HourFormat(LocalContext.current)
    val zone = ZoneId.systemDefault()
    val instant = Instant.ofEpochSecond(at)
    val today = instant.atZone(zone).toLocalDate() == LocalDate.now(zone)
    return timeFormat(locale, if (today) (if (hours24) "Hm" else "hm") else "dMMM").format(instant)
}
