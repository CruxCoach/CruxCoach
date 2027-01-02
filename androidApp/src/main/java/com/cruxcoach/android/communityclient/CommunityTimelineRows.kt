package com.cruxcoach.android.communityclient

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Reply
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Done
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.PersonAdd
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Tag
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.cruxcoach.android.R
import com.cruxcoach.android.ui.theme.CruxCoachDesign
import com.cruxcoach.android.ui.theme.OrangeAccent
import com.cruxcoach.communityclient.CommunityMessage
import com.cruxcoach.communityclient.Npub
import com.cruxcoach.communityclient.OutgoingMessage
import com.cruxcoach.communityclient.SystemNotice
import com.cruxcoach.communityclient.ThreadSummary
import com.halilibo.richtext.ui.RichTextStyle
import com.halilibo.richtext.ui.material3.RichText
import com.halilibo.richtext.ui.string.RichTextStringStyle
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

private val AVATAR = 32.dp

/**
 * A message: initials, name (with a short key where two share one), role and agent chips and
 * time where a run of one author starts; then the text, the attachments, the reactions and "↩ 3" for a thread. A
 * tap opens the thread, a long press the action sheet, a long press on a reaction who reacted.
 * A message that names the user has an orange edge and tint. The user's own message on its way
 * is drawn here too ([onTheWay]), so the relay's copy changes the row instead of replacing it.
 */
@Composable
internal fun MessageRow(
    message: CommunityMessage,
    people: RoomPeople,
    me: String,
    thread: ThreadSummary?,
    onOpenThread: (() -> Unit)?,
    showHeader: Boolean = true,
    mentionsMe: Boolean = me in message.mentions && message.author != me,
    indent: Boolean = false,
    /** A broadcast reply on its thread screen: the "also in the room" chip. */
    alsoInRoom: Boolean = false,
    /** Long press: the action sheet. Null where the user cannot act. */
    onMenu: (() -> Unit)? = null,
    onToggleReaction: ((String) -> Unit)? = null,
    /** Long press on a reaction: who reacted with it. */
    onShowReactors: ((String) -> Unit)? = null,
    /**
     * An own row of a timeline: the clock or tick at its end ([SendMark]). Its place is kept from
     * the first frame, also while empty, so the text keeps its width when the mark changes. Null:
     * someone else's row, or not in a timeline.
     */
    mark: SendMark? = null,
    /** The user's message on its way: its pictures and files from this phone and, failed, the line with "Retry" and "×". */
    onTheWay: (@Composable () -> Unit)? = null,
) {
    val accent = OrangeAccent
    Row(
        Modifier.fillMaxWidth()
            .then(
                if (mentionsMe) {
                    Modifier.background(accent.copy(alpha = 0.10f)).drawBehind { drawRect(accent, size = Size(3.dp.toPx(), size.height)) }
                } else Modifier,
            )
            // On its way it is not a message yet: nothing to open or act on.
            .then(
                if (onTheWay != null) Modifier else Modifier.combinedClickable(
                    enabled = onOpenThread != null || onMenu != null,
                    onClickLabel = stringResource(R.string.community_client_reply_action),
                    onClick = { onOpenThread?.invoke() },
                    onLongClick = onMenu,
                ),
            )
            .padding(start = if (indent) 32.dp else 12.dp, end = if (mark != null) 4.dp else 12.dp, top = if (showHeader) 8.dp else 1.dp, bottom = 3.dp)
            .testTag(
                when {
                    onTheWay != null -> "community_outgoing"
                    mentionsMe -> "community_message_mention"
                    else -> "community_message"
                },
            ),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        val edited = message.editedContent != null && !message.isDeleted
        when {
            showHeader -> Avatar(message.author, people)
            edited -> EditedMarkSlot()
            else -> Spacer(Modifier.width(AVATAR))
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            if (showHeader) {
                HeaderLine(
                    authorName(message.author, people, me),
                    people.suffix(message.author),
                    rememberTimeFormat().ofSeconds(message.createdAt),
                    own = message.author == me,
                    edited = edited,
                ) { PersonChips(message.author, people) }
            }
            if (message.isDeleted) {
                Text(stringResource(R.string.community_client_deleted), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                // Attachments from the newest edit's imeta; their links leave the text.
                val media = LocalCommunityMedia.current
                val content = remember(message.displayContent) { shownMessageText(message.displayContent) }
                val shown = remember(media, content, message.carriedTags) { media?.store?.media(content, message.carriedTags) }
                val text = shown?.text ?: content
                val attachments = shown?.attachments.orEmpty()
                if (text.isNotBlank() || (attachments.isEmpty() && onTheWay == null)) {
                    val named = remember(message.displayContent, message.mentions, people) { mentionNames(message, people) }
                    val style = if (named.isNotEmpty() && remember(text) { onlyMentionsAreLinks(text) }) mentionStyle() else linkStyle()
                    RichText(style = style) { CommunityMarkdown(text, named) }
                }
                if (media != null && attachments.isNotEmpty()) MessageAttachments(attachments, media, onLongPress = onMenu)
                onTheWay?.invoke()
                ReactionChips(message, me, onToggleReaction, onShowReactors)
            }
            val replies = thread?.let { maxOf(it.replyCount, it.descendantCount) } ?: 0
            if (replies > 0 && onOpenThread != null) ThreadChip(replies, onOpenThread)
            if (alsoInRoom) AlsoInRoomChip()
        }
        if (mark != null) SendMarkSlot(mark, Modifier.align(Alignment.Bottom))
    }
}

/** The clock while an own message goes, the tick once the server stored it; nothing else in the mark's place. */
@Composable
private fun SendMarkSlot(mark: SendMark, modifier: Modifier) {
    Box(modifier.size(16.dp)) {
        when (mark) {
            SendMark.SENDING -> Icon(
                Icons.Outlined.Schedule,
                contentDescription = stringResource(R.string.community_room_sending),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(16.dp).testTag("community_outgoing_pending"),
            )
            // Stored on the server; nothing about who got it or read it.
            SendMark.STORED -> Icon(
                Icons.Outlined.Done,
                contentDescription = stringResource(R.string.community_room_stored),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(16.dp).testTag("community_outgoing_stored"),
            )
            SendMark.NONE -> Unit
        }
    }
}

/** A reply its author also showed in the room (`["broadcast", "1"]`): a small quiet chip. */
@Composable
private fun AlsoInRoomChip() {
    Surface(
        shape = RoundedCornerShape(50),
        color = MaterialTheme.colorScheme.surfaceVariant,
        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 2.dp).testTag("community_also_in_room"),
    ) {
        Row(Modifier.padding(horizontal = 8.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Icon(Icons.Outlined.Tag, null, modifier = Modifier.size(14.dp))
            Text(stringResource(R.string.community_thread_also_in_room), style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun HeaderLine(name: String, suffix: String?, time: String, own: Boolean, edited: Boolean, chips: @Composable () -> Unit = {}) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        NameText(
            name,
            suffix,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.Bold,
            color = if (own) OrangeAccent else MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f, fill = false),
        )
        chips()
        Text(time, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, softWrap = false)
        if (edited) EditedMark()
    }
}

/** The pencil of an edited message, read out as "(edited)". */
@Composable
private fun EditedMark() {
    Icon(
        Icons.Outlined.Edit,
        contentDescription = stringResource(R.string.community_client_edited),
        tint = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.size(12.dp),
    )
}

/**
 * [EditedMark] for a message without a header line (inside a run of one author): in the avatar's
 * empty place, beside the first line of the text, so neither the text nor the row changes its size.
 */
@Composable
private fun EditedMarkSlot() {
    val line = with(LocalDensity.current) { MaterialTheme.typography.bodyLarge.lineHeight.toDp() }
    Box(Modifier.width(AVATAR).height(line), contentAlignment = Alignment.CenterEnd) { EditedMark() }
}

/** Initials on a colour from the key; a person symbol for a key without a name. Never a picture. */
@Composable
internal fun Avatar(pubkey: String, people: RoomPeople) = Avatar(pubkey, people.plain(pubkey))

/** [Avatar] for the profile name [label] (null: none); a DM in the list and the people picker have no room's people. */
@Composable
internal fun Avatar(pubkey: String, label: String?, size: Dp = AVATAR) {
    val color = AVATAR_COLORS[(pubkey.hashCode() and Int.MAX_VALUE) % AVATAR_COLORS.size]
    Box(Modifier.size(size).background(color, CircleShape), contentAlignment = Alignment.Center) {
        val initials = label?.let(::initialsOf).orEmpty()
        if (initials.isEmpty()) {
            Icon(Icons.Outlined.Person, null, tint = Color.White, modifier = Modifier.size(18.dp))
        } else {
            // In dp, not sp: the circle does not grow with the font size, so its letters must not
            // either; the line is as tall as the letters, or a large font pushes them down.
            val size = with(LocalDensity.current) { 13.dp.toSp() }
            Text(
                initials,
                maxLines = 1,
                style = TextStyle(
                    color = Color.White,
                    fontSize = size,
                    lineHeight = size,
                    fontWeight = FontWeight.Bold,
                    lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.Both),
                ),
            )
        }
    }
}

/** Dark enough for white letters (contrast 5:1 or more), light and dark theme alike. */
private val AVATAR_COLORS = listOf(
    Color(0xFF3949AB), Color(0xFF00796B), Color(0xFF6D4C41), Color(0xFF5E35B1),
    Color(0xFF1565C0), Color(0xFF2E7D32), Color(0xFFAD1457), Color(0xFF455A64),
)

internal fun initialsOf(label: String): String =
    label.split(' ', '-', '_', '.').filter { it.isNotBlank() }.take(2)
        .mapNotNull { word -> word.firstOrNull { it.isLetterOrDigit() }?.uppercaseChar() }
        .joinToString("")

/** "↩ 3": the thread's replies; a tap opens the thread. */
@Composable
internal fun ThreadChip(count: Int, onOpen: () -> Unit) {
    val colors = CruxCoachDesign.colors
    val label = pluralStringResource(R.plurals.community_client_replies, count, count)
    Surface(
        onClick = onOpen,
        shape = RoundedCornerShape(50),
        color = colors.brandAccentContainer,
        contentColor = colors.onBrandAccentContainer,
        modifier = Modifier.padding(top = 2.dp).heightIn(min = 32.dp).semantics { contentDescription = label }.testTag("community_thread_chip"),
    ) {
        Row(Modifier.padding(horizontal = 10.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Icon(Icons.AutoMirrored.Outlined.Reply, null, modifier = Modifier.size(16.dp))
            Text(count.toString(), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold, maxLines = 1)
        }
    }
}

/**
 * Why a message did not go, with "Retry" (only its symbol at large font sizes) and "×", which
 * puts the text back into the composer: nothing the user wrote is lost. One that failed for want
 * of a connection says "offline" only while the session is [online] not: connected again, one
 * still here did not go by itself and waits for "Retry".
 */
@Composable
internal fun FailedLine(item: OutgoingMessage, online: Boolean, onResend: () -> Unit, onRestore: () -> Unit) {
    val error = MaterialTheme.colorScheme.error
    val reason = if (item.signFailed) PublishError.SIGN_REFUSED else publishErrorOf(item.error.orEmpty())
    Row(Modifier.fillMaxWidth().testTag("community_outgoing_failed"), verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Outlined.ErrorOutline, null, tint = error, modifier = Modifier.size(16.dp))
        Text(
            if (online && reason == PublishError.NETWORK) stringResource(R.string.community_room_not_sent) else shortReason(reason),
            color = error,
            style = MaterialTheme.typography.labelMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).padding(start = 4.dp),
        )
        val retry = stringResource(R.string.community_list_retry)
        if (LocalDensity.current.fontScale > COMPACT_FONT_SCALE) {
            IconButton(onClick = onResend, modifier = Modifier.size(40.dp).testTag("community_outgoing_retry")) {
                Icon(Icons.Outlined.Refresh, retry, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
            }
        } else {
            TextButton(onClick = onResend, modifier = Modifier.testTag("community_outgoing_retry")) {
                Text(retry, maxLines = 1)
            }
        }
        IconButton(onClick = onRestore, modifier = Modifier.size(40.dp).testTag("community_outgoing_restore")) {
            Icon(Icons.Outlined.Close, stringResource(R.string.community_room_restore), tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
        }
    }
}

/** A relay notice (someone joined, the topic changed) as one quiet line. */
@Composable
internal fun NoticeRow(notice: SystemNotice, createdAt: Long, people: RoomPeople, me: String) {
    val actor = notice.actor?.let { authorLabel(it, people) } ?: stringResource(R.string.community_client_notice_someone)
    val target = notice.target?.let { authorLabel(it, people) } ?: stringResource(R.string.community_client_notice_someone)
    val selfJoined = notice.target == null || notice.target == notice.actor
    val text = when (notice.type) {
        SystemNotice.Type.MEMBER_JOINED -> when {
            selfJoined && notice.actor == me -> stringResource(R.string.community_client_notice_you_joined)
            selfJoined -> stringResource(R.string.community_client_notice_joined, actor)
            notice.target == me -> stringResource(R.string.community_client_notice_added_you, actor)
            else -> stringResource(R.string.community_client_notice_added, actor, target)
        }
        SystemNotice.Type.MEMBER_LEFT ->
            if (notice.actor == me) stringResource(R.string.community_client_notice_you_left)
            else stringResource(R.string.community_client_notice_left, actor)
        SystemNotice.Type.MEMBER_REMOVED ->
            if (notice.target == me) stringResource(R.string.community_client_notice_removed_you, actor)
            else stringResource(R.string.community_client_notice_removed, actor, target)
        SystemNotice.Type.TOPIC_CHANGED -> notice.text?.let { stringResource(R.string.community_client_notice_topic, actor, it) }
            ?: stringResource(R.string.community_client_notice_topic_cleared, actor)
        SystemNotice.Type.PURPOSE_CHANGED -> notice.text?.let { stringResource(R.string.community_client_notice_purpose, actor, it) }
            ?: stringResource(R.string.community_client_notice_purpose_cleared, actor)
        SystemNotice.Type.CHANNEL_CREATED -> stringResource(R.string.community_client_notice_created, actor)
        SystemNotice.Type.CHANNEL_ARCHIVED -> stringResource(R.string.community_client_notice_archived, actor)
        SystemNotice.Type.CHANNEL_UNARCHIVED -> stringResource(R.string.community_client_notice_unarchived, actor)
    }
    Text(
        "$text · ${rememberTimeFormat().ofSeconds(createdAt)}",
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 4.dp).testTag("community_notice"),
    )
}

/** "+12 joined" for a run of joins; a tap folds the names out or in. */
@Composable
internal fun JoinsRow(count: Int, expanded: Boolean, onToggle: () -> Unit) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onToggle).heightIn(min = 40.dp).padding(horizontal = 24.dp).testTag("community_joins"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
    ) {
        Icon(Icons.Outlined.PersonAdd, null, tint = muted, modifier = Modifier.size(16.dp))
        Text(pluralStringResource(R.plurals.community_room_joined, count, count), style = MaterialTheme.typography.labelMedium, color = muted, maxLines = 1)
        Icon(if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, null, tint = muted, modifier = Modifier.size(18.dp))
    }
}

/** "Today", "Yesterday" or the date, between two thin lines. */
@Composable
internal fun DayRow(epochDay: Long, today: Long) {
    val locale = LocalConfiguration.current.locales[0]
    val label = when (epochDay) {
        today -> stringResource(R.string.community_room_today)
        today - 1 -> stringResource(R.string.community_room_yesterday)
        else -> remember(epochDay, today, locale) {
            val date = LocalDate.ofEpochDay(epochDay)
            val skeleton = if (date.year == LocalDate.ofEpochDay(today).year) "EEEdMMM" else "dMMMy"
            DateTimeFormatter.ofPattern(android.text.format.DateFormat.getBestDateTimePattern(locale, skeleton), locale).format(date)
        }
    }
    DividerWithLabel(Modifier.testTag("community_day")) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}

/** The orange "New" line above the first message that was unread when the room opened. */
@Composable
internal fun NewLineRow() {
    DividerWithLabel(Modifier.testTag("community_new_line"), color = OrangeAccent) {
        Surface(shape = RoundedCornerShape(50), color = OrangeAccent, contentColor = CruxCoachDesign.colors.onBrandAccent) {
            Text(
                stringResource(R.string.community_room_new),
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 2.dp),
            )
        }
    }
}

@Composable
private fun DividerWithLabel(modifier: Modifier, color: Color = MaterialTheme.colorScheme.outlineVariant, label: @Composable () -> Unit) {
    Row(
        modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        HorizontalDivider(Modifier.weight(1f), color = color)
        label()
        HorizontalDivider(Modifier.weight(1f), color = color)
    }
}

/** The name the room shows for [pubkey] (with a short key where two share one), else a short npub. */
internal fun authorLabel(pubkey: String, people: RoomPeople): String =
    people.name(pubkey) ?: shortNpubOf(pubkey)

/** Like [authorLabel], but "You" for the user's own messages while they have no profile name. */
@Composable
internal fun authorName(pubkey: String, people: RoomPeople, me: String): String =
    people.name(pubkey) ?: if (pubkey == me) stringResource(R.string.community_client_you) else shortNpubOf(pubkey)

internal fun shortNpub(npub: String): String = if (npub.length > 24) npub.take(12) + "…" + npub.takeLast(6) else npub

private val npubs = java.util.concurrent.ConcurrentHashMap<String, String>()

/** A key without a profile, in the npub form people copy and share. */
internal fun shortNpubOf(pubkey: String): String = npubs.getOrPut(pubkey) {
    Npub.of(pubkey).let { npub -> if (npub == pubkey) pubkey.take(8) + "…" else shortNpub(npub) }
}

/** Links in the brand colour, readable on the dark surface; headings in Material's sizes. */
@Composable
internal fun linkStyle(): RichTextStyle {
    val accent = OrangeAccent
    val type = MaterialTheme.typography
    return remember(accent, type) {
        RichTextStyle(
            // Material sizes with their own line heights: richtext's sizes keep the body's, so a heading's lines overlap.
            headingStyle = { level, base ->
                base.merge(if (level <= 1) type.titleLarge else if (level == 2) type.titleMedium else type.titleSmall)
                    .copy(fontWeight = FontWeight.Bold)
            },
            stringStyle = RichTextStringStyle(linkStyle = SpanStyle(color = accent, textDecoration = TextDecoration.Underline)),
        )
    }
}

/**
 * The time of day (the day rows carry the date), or with [withDate] date and time, in the app's
 * language and the phone's 12/24-hour setting: java.text's default locale can differ from both.
 */
@Composable
internal fun rememberTimeFormat(withDate: Boolean = false): DateTimeFormatter {
    val locale = LocalConfiguration.current.locales[0]
    val hours24 = android.text.format.DateFormat.is24HourFormat(LocalContext.current)
    val skeleton = (if (withDate) "yMd" else "") + (if (hours24) "Hm" else "hm")
    return remember(locale, skeleton) { timeFormat(locale, skeleton) }
}

/**
 * The formatter for [skeleton] in [locale] and the phone's time zone, made once for the process:
 * every row coming into view would ask ICU for its pattern again.
 */
internal fun timeFormat(locale: Locale, skeleton: String): DateTimeFormatter {
    val zone = ZoneId.systemDefault()
    return timeFormats.getOrPut(Triple(locale, skeleton, zone)) {
        DateTimeFormatter.ofPattern(android.text.format.DateFormat.getBestDateTimePattern(locale, skeleton), locale).withZone(zone)
    }
}

private val timeFormats = ConcurrentHashMap<Triple<Locale, String, ZoneId>, DateTimeFormatter>()

internal fun DateTimeFormatter.ofSeconds(unixSeconds: Long): String = format(Instant.ofEpochSecond(unixSeconds))
