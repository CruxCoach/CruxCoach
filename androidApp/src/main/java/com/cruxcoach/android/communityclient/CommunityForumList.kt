package com.cruxcoach.android.communityclient

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Reply
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Forum
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.cruxcoach.android.R
import com.cruxcoach.android.ui.theme.OrangeAccent
import com.cruxcoach.communityclient.OutgoingMessage
import com.cruxcoach.communityclient.OutgoingState
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * A forum's topics: "Active" / "New" order, the user's new topics on their way, then a card per
 * topic (a quiet one for a hidden person's topic). The next older page loads near the end; the
 * cards that stay on screen for a moment count as seen for the room mark.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ForumList(state: RoomScreenState, actions: RoomActions, listState: LazyListState, onNewTopic: (() -> Unit)?) {
    KeepTopInView(state, listState)
    Column(Modifier.fillMaxSize()) {
        SortChips(state.sort, actions.onSort)
        if (state.topics.isEmpty() && state.pendingTopics.isEmpty()) {
            EmptyForum(state, onNewTopic)
            return@Column
        }
        val rows by rememberUpdatedState(state.topics)
        val onSeen by rememberUpdatedState(actions.onSeenTopics)
        LaunchedEffect(listState) {
            snapshotFlow {
                if (listState.isScrollInProgress) null
                else listState.layoutInfo.let { info ->
                    info.visibleItemsInfo.filter { it.offset >= info.viewportStartOffset && it.offset + it.size <= info.viewportEndOffset }.mapNotNull { it.key as? String }.toSet()
                }
            }.collectLatest { keys ->
                if (keys.isNullOrEmpty()) return@collectLatest
                // What the cards show now: activity that comes while they settle is not seen yet.
                val shown = rows.filter { it.id in keys }.associate { it.id to it.activityAt }
                delay(SETTLE_MS)
                onSeen(shown)
            }
        }
        val lastVisible by remember { derivedStateOf { listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1 } }
        val total = state.pendingTopics.size + state.topics.size
        LaunchedEffect(lastVisible, total, state.hasMore, state.loadingOlder, state.olderError) {
            if (needsOlderTopics(lastVisible, total, state.hasMore, state.loadingOlder, state.olderError)) actions.onLoadOlder()
        }
        val time = rememberCardTime(state.today)
        LazyColumn(
            Modifier.fillMaxSize().testTag("community_forum"),
            state = listState,
            contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 88.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(state.pendingTopics, key = { it.localId }) { item ->
                PendingTopicCard(item, online = state.connection == null, onResend = { actions.onResend(item.localId) }, onRestore = { actions.onRestore(item.localId) })
            }
            items(state.topics, key = { it.id }) { card ->
                if (card.hidden) {
                    HiddenTopicCard(card.comments, onOpen = { actions.onOpenThread(card.id) }, onShow = { actions.onShowPerson(card.post.author) })
                } else {
                    TopicCardRow(card, state, time) { actions.onOpenThread(card.id) }
                }
            }
            if (state.loadingOlder || (state.hasMore && state.olderError != null)) {
                item(key = "forum-more") { MoreRow(state.loadingOlder, actions.onLoadOlder) }
            }
        }
    }
}

/**
 * Cards that come above the first one on screen would stay out of view, as the list keeps its
 * first card in place: a new order or the user's new topic shows the top, and so does a new
 * first card (a live, bumped or looked-up topic) while the list is at its very top. Runs in
 * composition, so the next measure applies it; what it saw last is kept across a topic opened on
 * top and rotation, so coming back does not jump.
 */
@Composable
private fun KeepTopInView(state: RoomScreenState, listState: LazyListState) {
    val firstKey = state.pendingTopics.firstOrNull()?.localId ?: state.topics.firstOrNull()?.id
    val last = rememberSaveable(saver = ListTop.Saver) { ListTop(state.sort, state.sentCount, firstKey) }
    if (state.sort != last.sort || state.sentCount > last.sentCount) {
        listState.requestScrollToItem(0)
    } else if (firstKey != last.firstKey && listState.firstVisibleItemIndex == 0 && listState.firstVisibleItemScrollOffset == 0) {
        listState.requestScrollToItem(0)
    }
    last.sort = state.sort
    last.sentCount = state.sentCount
    last.firstKey = firstKey
}

/** What the forum list showed last ([KeepTopInView]): plain fields, so keeping them up to date recomposes nothing. */
private class ListTop(var sort: ForumSort, var sentCount: Int, var firstKey: String?) {
    companion object {
        val Saver = listSaver<ListTop, Any?>(
            save = { listOf(it.sort.name, it.sentCount, it.firstKey) },
            restore = { ListTop(ForumSort.valueOf(it[0] as String), it[1] as Int, it[2] as String?) },
        )
    }
}

/** "Active" (newest activity first, the default) and "New" (newest topic first). */
@Composable
private fun SortChips(sort: ForumSort, onSort: (ForumSort) -> Unit) {
    val label = stringResource(R.string.community_forum_sort)
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp).semantics { contentDescription = label }.selectableGroup().testTag("community_forum_sort"),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        for ((value, text) in listOf(ForumSort.ACTIVE to R.string.community_forum_sort_active, ForumSort.NEW to R.string.community_forum_sort_new)) {
            FilterChip(
                selected = sort == value,
                onClick = { onSort(value) },
                label = { Text(stringResource(text), maxLines = 1) },
                modifier = Modifier.testTag(if (value == ForumSort.ACTIVE) "community_sort_active" else "community_sort_new"),
            )
        }
    }
}

@Composable
private fun EmptyForum(state: RoomScreenState, onNewTopic: (() -> Unit)?) {
    Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
        if (state.loading) {
            CircularProgressIndicator()
            return@Box
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(Icons.Outlined.Forum, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(40.dp))
            Text(state.error ?: stringResource(R.string.community_client_no_posts), textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (onNewTopic != null) {
                Button(onClick = onNewTopic, modifier = Modifier.testTag("community_forum_empty_new")) {
                    Icon(Icons.Outlined.Add, null, modifier = Modifier.size(18.dp))
                    Text(stringResource(R.string.community_forum_new_topic), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 6.dp))
                }
            }
        }
    }
}

/** A topic: unread dot, title, who and when, comments and the newest comment's time. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TopicCardRow(card: TopicCard, state: RoomScreenState, time: (Long) -> String, onOpen: () -> Unit) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Card(
        Modifier.fillMaxWidth().clickable(onClick = onOpen).testTag(if (card.unread) "community_topic_unread" else "community_topic"),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Row(Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    card.title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = if (card.unread) FontWeight.Bold else FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                    // No weight here: a long name ends in "…" on its own line and the chips wrap below it.
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        NameText(
                            authorName(card.post.author, state.people, state.me), state.people.suffix(card.post.author),
                            MaterialTheme.typography.labelMedium, if (card.post.author == state.me) OrangeAccent else muted,
                            Modifier.weight(1f, fill = false), FontWeight.SemiBold,
                        )
                        Text(" · " + time(card.post.createdAt), style = MaterialTheme.typography.labelMedium, color = muted, maxLines = 1, softWrap = false)
                    }
                    val comments = pluralStringResource(R.plurals.community_client_comments, card.comments, card.comments)
                    Meta(Icons.Outlined.ChatBubbleOutline, card.comments.toString(), comments, if (card.comments > 0) OrangeAccent else muted)
                    card.lastCommentAt?.let { at ->
                        val shown = time(at)
                        Meta(Icons.AutoMirrored.Outlined.Reply, shown, stringResource(R.string.community_forum_last_comment, shown), muted)
                    }
                }
            }
            if (card.unread) {
                val description = stringResource(R.string.community_forum_unread)
                Box(
                    Modifier.padding(top = 6.dp).size(10.dp).background(OrangeAccent, CircleShape)
                        .semantics { contentDescription = description }.testTag("community_topic_dot"),
                )
            }
        }
    }
}

@Composable
private fun Meta(icon: androidx.compose.ui.graphics.vector.ImageVector, text: String, description: String, color: androidx.compose.ui.graphics.Color) {
    Row(Modifier.semantics(mergeDescendants = true) { contentDescription = description }, verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = color, modifier = Modifier.size(14.dp))
        Text(text, style = MaterialTheme.typography.labelMedium, color = color, maxLines = 1, softWrap = false, modifier = Modifier.padding(start = 3.dp))
    }
}

/** An own new topic on its way: its title with a clock, or refused: the reason, "Retry" and "×" (back into the sheet). */
@Composable
private fun PendingTopicCard(item: OutgoingMessage, online: Boolean, onResend: () -> Unit, onRestore: () -> Unit) {
    Card(
        Modifier.fillMaxWidth().testTag("community_topic_pending"),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Column(Modifier.fillMaxWidth().padding(start = 12.dp, top = 10.dp, bottom = 6.dp, end = 4.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(topicTitle(item.text), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                if (item.state != OutgoingState.FAILED) {
                    Icon(
                        Icons.Outlined.Schedule, stringResource(R.string.community_room_sending), tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(end = 8.dp).size(16.dp),
                    )
                }
            }
            Box(Modifier.padding(end = 8.dp)) { OutgoingAttachments(item) }
            if (item.state == OutgoingState.FAILED) FailedLine(item, online, onResend, onRestore)
        }
    }
}

/** The end of the list: a spinner while older topics load, else the failure in one line with "Retry". */
@Composable
private fun MoreRow(loading: Boolean, onRetry: () -> Unit) {
    Box(Modifier.fillMaxWidth().heightIn(min = 48.dp), contentAlignment = Alignment.Center) {
        if (loading) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp) else OlderFailedLine(onRetry)
    }
}

/** An older page did not load: one line with "Retry" next to it; nothing loads by itself until then. */
@Composable
internal fun OlderFailedLine(onRetry: () -> Unit, modifier: Modifier = Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Icon(Icons.Outlined.ErrorOutline, null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(16.dp))
        Text(
            stringResource(R.string.community_forum_load_failed), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelMedium,
            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false),
        )
        TextButton(onClick = onRetry, modifier = Modifier.testTag("community_older_retry")) { Text(stringResource(R.string.community_list_retry), maxLines = 1) }
    }
}

/** A card's time: the time of day for today, else the short date, in the app's language. */
@Composable
private fun rememberCardTime(today: Long): (Long) -> String {
    val locale = LocalConfiguration.current.locales[0]
    val hours24 = android.text.format.DateFormat.is24HourFormat(LocalContext.current)
    return remember(locale, hours24, today) {
        val zone = ZoneId.systemDefault()
        val clock = DateTimeFormatter.ofPattern(android.text.format.DateFormat.getBestDateTimePattern(locale, if (hours24) "Hm" else "hm"), locale).withZone(zone)
        val date = DateTimeFormatter.ofPattern(android.text.format.DateFormat.getBestDateTimePattern(locale, "dMMM"), locale).withZone(zone)
        val format: (Long) -> String = { at ->
            val instant = Instant.ofEpochSecond(at)
            if (instant.atZone(zone).toLocalDate().toEpochDay() == today) clock.format(instant) else date.format(instant)
        }
        format
    }
}
