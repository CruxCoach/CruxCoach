package com.cruxcoach.android.communityclient

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Reply
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Forum
import androidx.compose.material.icons.outlined.Group
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.MailOutline
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Tag
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.cruxcoach.android.R
import com.cruxcoach.android.ui.theme.OrangeAccent
import com.cruxcoach.communityclient.ChannelType
import com.cruxcoach.communityclient.Npub
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** [text] with [bold] (from the search's match ranges) in bold and the brand colour. */
internal fun boldMatches(text: String, bold: List<IntRange>, color: androidx.compose.ui.graphics.Color): AnnotatedString = buildAnnotatedString {
    append(text)
    bold.forEach { r ->
        val start = r.first.coerceIn(0, text.length)
        val end = (r.last + 1).coerceIn(start, text.length)
        if (end > start) addStyle(SpanStyle(fontWeight = FontWeight.Bold, color = color), start, end)
    }
}

/** "now", "5 min", "3 h", "2 d", then the date: how long ago, as short as the row needs. */
@Composable
internal fun rememberAgo(now: Long): (Long) -> String {
    val justNow = stringResource(R.string.community_search_now)
    val minutes = stringResource(R.string.community_room_timer_minutes)
    val hours = stringResource(R.string.community_room_timer_hours)
    val days = stringResource(R.string.community_room_timer_days)
    val locale = androidx.compose.ui.platform.LocalConfiguration.current.locales[0]
    return remember(now, locale, justNow, minutes, hours, days) {
        val zone = ZoneId.systemDefault()
        fun pattern(skeleton: String) = DateTimeFormatter.ofPattern(android.text.format.DateFormat.getBestDateTimePattern(locale, skeleton), locale).withZone(zone)
        // The year only where it is not this one.
        val date = pattern("dMMM")
        val dateWithYear = pattern("dMMMyy")
        val year = Instant.ofEpochSecond(now).atZone(zone).year
        val format: (Long) -> String = { at ->
            val ago = (now - at).coerceAtLeast(0)
            val instant = Instant.ofEpochSecond(at)
            when {
                ago < 60 -> justNow
                ago < 3_600 -> String.format(minutes, ago / 60)
                ago < 86_400 -> String.format(hours, ago / 3_600)
                ago < 7 * 86_400 -> String.format(days, ago / 86_400)
                instant.atZone(zone).year == year -> date.format(instant)
                else -> dateWithYear.format(instant)
            }
        }
        format
    }
}

/** A message found: initials, sender and how long ago, the text around the match, its room (unless the search is in it). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun MessageResultRow(result: MessageResult, state: SearchScreenState, actions: SearchActions) {
    val ago = rememberAgo(state.now)
    Row(
        Modifier.fillMaxWidth().clickable { actions.onOpenMessage(result) }.heightIn(min = 56.dp)
            .padding(horizontal = 16.dp, vertical = 8.dp).testTag("community_search_message"),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Avatar(result.author, state.names)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                NameText(
                    authorName(result.author, state.names, if (result.own) result.author else ""),
                    state.names.suffix(result.author),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Text(ago(result.createdAt), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, softWrap = false)
            }
            Text(
                boldMatches(result.snippet.text, result.snippet.bold, OrangeAccent),
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
            val inRoom = state.room?.id == result.roomId
            if (!inRoom || result.threadRoot != null) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (!inRoom) FoundIn(result)
                    if (result.threadRoot != null) RoomTag(stringResource(R.string.community_search_in_thread), Icons.AutoMirrored.Outlined.Reply)
                }
            }
        }
    }
}

/** Where a message was found: a room, a forum, or a DM by the name the list gives it. */
@Composable
private fun FoundIn(result: MessageResult) = when (result.roomType) {
    ChannelType.DM.wire -> RoomTag(
        result.roomName.ifEmpty { stringResource(R.string.community_dm_untitled) },
        if (result.groupDm) Icons.Outlined.Group else Icons.Outlined.Person,
        wide = true,
    )
    ChannelType.FORUM.wire -> RoomTag(result.roomName, Icons.Outlined.Forum)
    else -> RoomTag(result.roomName, Icons.Outlined.Tag)
}

/**
 * A small grey chip: the room of a message found, or that it is a reply. A DM's names ([wide])
 * may take the row, so a group's "+N" shows more often.
 */
@Composable
private fun RoomTag(text: String, icon: ImageVector, wide: Boolean = false) {
    Surface(shape = RoundedCornerShape(6.dp), color = MaterialTheme.colorScheme.surfaceVariant, contentColor = MaterialTheme.colorScheme.onSurfaceVariant) {
        Row(Modifier.padding(horizontal = 6.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            Icon(icon, null, Modifier.size(14.dp))
            Text(text, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = if (wide) Modifier else Modifier.widthIn(max = 200.dp))
        }
    }
}

/** A room found: its symbol, the name and topic with the match in bold, a "+" where the user has not joined. */
@Composable
internal fun RoomResultRow(room: RoomResult, actions: SearchActions) {
    val accent = OrangeAccent
    Row(
        Modifier.fillMaxWidth().clickable { actions.onOpenRoom(room) }.heightIn(min = 56.dp)
            .padding(horizontal = 16.dp, vertical = 8.dp).testTag("community_search_room"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(
            when {
                room.isForum -> Icons.Outlined.Forum
                room.isPrivate -> Icons.Outlined.Lock
                else -> Icons.Outlined.Tag
            },
            stringResource(R.string.community_list_private).takeIf { room.isPrivate },
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(24.dp),
        )
        Column(Modifier.weight(1f)) {
            Text(boldMatches(room.name, room.nameBold, accent), style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
            room.topic?.let { topic ->
                Text(
                    boldMatches(topic, room.topicBold, accent),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (!room.isMember) {
            Icon(Icons.Filled.Add, stringResource(R.string.community_search_not_joined), tint = accent, modifier = Modifier.size(20.dp).testTag("community_search_not_joined"))
        }
    }
}

/** A person found: initials, the name with the match in bold, the short key under it; an eye crossed out when hidden. */
@Composable
internal fun PersonResultRow(person: PersonResult, names: RoomPeople, actions: SearchActions) {
    Row(
        Modifier.fillMaxWidth().clickable { actions.onOpenPerson(person.pubkey) }.heightIn(min = 56.dp)
            .padding(horizontal = 16.dp, vertical = 8.dp).testTag("community_search_person"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Avatar(person.pubkey, names)
        Column(Modifier.weight(1f)) {
            person.name?.let {
                Text(boldMatches(it, person.nameBold, OrangeAccent), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            Text(person.shortKey, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
        }
        PersonChips(person.pubkey, names)
        if (person.hidden) {
            Icon(Icons.Outlined.VisibilityOff, stringResource(R.string.community_search_hidden), tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
        }
    }
}

/**
 * A person's sheet: initials, name and chips, "Message", the short key with "Copy npub", and "Hide
 * person" (or "Show" once hidden), on this device only as in the room. Where "Message" failed
 * ([failure]), one line under the buttons says why, on the sheet, where the user looks.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun PersonSheet(person: PersonResult, names: RoomPeople, actions: SearchActions, messaging: Boolean = false, failure: PublishError? = null) {
    val clipboard = LocalClipboardManager.current
    ModalBottomSheet(onDismissRequest = actions.onClosePerson, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, bottom = 24.dp).testTag("community_person_sheet"),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Avatar(person.pubkey, names)
                Column(Modifier.weight(1f)) {
                    Text(person.name ?: person.shortKey, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (person.name != null) Text(person.shortKey, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) { PersonChips(person.pubkey, names) }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                // "Message", as on a person in a room: never the user, never someone hidden.
                if (!person.isMe && !person.hidden) {
                    OutlinedButton(onClick = { actions.onMessage(person.pubkey) }, enabled = !messaging, modifier = Modifier.testTag("community_person_message")) {
                        Icon(Icons.Outlined.MailOutline, null, Modifier.size(18.dp))
                        Text(stringResource(R.string.community_dm_message), Modifier.padding(start = 8.dp), maxLines = 1)
                    }
                }
                OutlinedButton(onClick = { clipboard.setText(AnnotatedString(Npub.of(person.pubkey))) }, modifier = Modifier.testTag("community_person_copy")) {
                    Icon(Icons.Outlined.ContentCopy, null, Modifier.size(18.dp))
                    Text(stringResource(R.string.community_client_copy_key), Modifier.padding(start = 8.dp), maxLines = 1)
                }
                OutlinedButton(onClick = { actions.onHidePerson(person.pubkey, !person.hidden) }, modifier = Modifier.testTag("community_person_hide")) {
                    Icon(if (person.hidden) Icons.Outlined.Visibility else Icons.Outlined.VisibilityOff, null, Modifier.size(18.dp))
                    Text(
                        stringResource(if (person.hidden) R.string.community_hidden_show else R.string.community_client_action_hide),
                        Modifier.padding(start = 8.dp),
                        maxLines = 1,
                    )
                }
            }
            if (failure != null && !person.isMe && !person.hidden) {
                MessageFailedLine(failure, { actions.onMessage(person.pubkey) }, actions.onDismissMessageFailure)
            }
        }
    }
}

/**
 * "Message: offline" in one line, with "Retry" where trying again can help (as the list's failure
 * lines), else "OK"; at a large font the button's symbol alone.
 */
@Composable
private fun MessageFailedLine(error: PublishError, onRetry: () -> Unit, onDismiss: () -> Unit) {
    val retryHelps = error == PublishError.NETWORK || error == PublishError.RATE_LIMITED || error == PublishError.SIGN_REFUSED
    Row(
        Modifier.fillMaxWidth().semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }.testTag("community_person_message_failed"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(Icons.Outlined.ErrorOutline, null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(20.dp))
        Text(
            stringResource(R.string.community_dm_failed, stringResource(R.string.community_dm_message), shortReason(error)),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.error,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        LineButton(
            stringResource(if (retryHelps) R.string.community_list_retry else R.string.action_ok),
            if (retryHelps) Icons.Outlined.Refresh else Icons.Outlined.Close,
            if (retryHelps) onRetry else onDismiss,
            Modifier.testTag("community_person_message_retry"),
        )
    }
}

/** The small "Offline" chip over results from this phone's cache. */
@Composable
internal fun OfflineChip() {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp).testTag("community_search_offline"),
    ) {
        Row(Modifier.heightIn(min = 28.dp).padding(horizontal = 10.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Icon(Icons.Outlined.CloudOff, null, Modifier.size(16.dp))
            Text(stringResource(R.string.community_client_offline), style = MaterialTheme.typography.labelLarge, maxLines = 1)
        }
    }
}

/** "Search failed" in one line with "Retry" next to it (at a large font, the symbol alone). */
@Composable
internal fun SearchFailedLine(onRetry: () -> Unit, tag: String) {
    val retry = stringResource(R.string.community_search_retry)
    Row(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp)
            .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }.testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(Icons.Outlined.ErrorOutline, null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(20.dp))
        Text(
            stringResource(R.string.community_search_failed),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.error,
            // One line; at a large font two, so the words stay whole next to the button.
            maxLines = if (LocalDensity.current.fontScale > COMPACT_FONT_SCALE) 2 else 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (LocalDensity.current.fontScale > COMPACT_FONT_SCALE) {
            IconButton(onClick = onRetry, modifier = Modifier.testTag("community_search_retry")) { Icon(Icons.Outlined.Refresh, retry) }
        } else {
            TextButton(onClick = onRetry, modifier = Modifier.testTag("community_search_retry")) { Text(retry, maxLines = 1) }
        }
    }
}
