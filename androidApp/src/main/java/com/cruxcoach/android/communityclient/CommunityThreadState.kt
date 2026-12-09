package com.cruxcoach.android.communityclient

import com.cruxcoach.communityclient.CommunityMessage
import com.cruxcoach.communityclient.OutgoingMessage
import com.cruxcoach.communityclient.ReadStateBlob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onStart
import java.util.concurrent.atomic.AtomicBoolean

/**
 * What the thread screen shows: [timeline] carries the rows (the head first, then the replies)
 * and everything the room's timeline needs; [isTopic] is a forum topic with its comments.
 */
data class ThreadScreenState(
    val timeline: RoomScreenState = RoomScreenState(),
    val rootId: String = "",
    val isTopic: Boolean = false,
    /** The bell in the app bar: the user follows this thread; null where there is none (not a member, a DM, a muted room). */
    val following: Boolean? = null,
    /** The client counts this thread as one the user wrote in, so it is followed without a choice ([RoomPrefs.follows]). */
    val wroteHere: Boolean = false,
)

/**
 * The rows of a thread or forum topic: the [root] as [TimelineItem.Head] (once it came), then the
 * [replies] (oldest first) and the user's [outgoing] replies, built like a room's timeline: day
 * labels inside the rows, runs of one author within [GROUP_SECONDS], hidden runs, mentions, and
 * the "New" line above the first reply by someone else newer than [readMark] (the thread's mark
 * when it opened). The first reply carries no day label on the head's day.
 */
fun buildThreadTimeline(
    root: CommunityMessage?,
    replies: List<CommunityMessage>,
    outgoing: List<OutgoingMessage>,
    me: String,
    readMark: Long?,
    hidden: Set<String>,
    dayOf: (Long) -> Long,
): List<TimelineItem> {
    val rows = buildTimeline(
        messages = replies,
        threads = emptyMap(),
        outgoing = outgoing,
        me = me,
        readMark = readMark,
        quietJoiners = emptySet(),
        expanded = emptySet(),
        hidden = hidden,
        dayOf = dayOf,
    ).map { if (it is TimelineItem.Message) it.copy(inThread = true) else it }
    root ?: return rows
    val head = TimelineItem.Head(root, hidden = root.author != me && root.author in hidden, day = dayOf(root.createdAt))
    val first = rows.firstOrNull()
    return listOf(head) + if (first != null && first.day == head.day) listOf(first.withoutDay()) + rows.drop(1) else rows
}

private fun TimelineItem.withoutDay(): TimelineItem = when (this) {
    is TimelineItem.Message -> copy(day = null)
    is TimelineItem.Head -> copy(day = null)
    is TimelineItem.Notice -> copy(day = null)
    is TimelineItem.Joins -> copy(day = null)
    is TimelineItem.Outgoing -> copy(day = null)
    is TimelineItem.Hidden -> copy(day = null)
}

/**
 * A thread's read mark as its "New" line counts it: the newest of the room mark, the thread's
 * own mark, the old Buzz phone apps' thread catch-up mark and the 30-day floor, as
 * [com.cruxcoach.communityclient.UnreadRules.readAt] reads a reply.
 */
fun openThreadMark(marks: Map<String, Long>, channelId: String, rootId: String, now: Long): Long = listOfNotNull(
    ReadStateBlob.floor(now),
    marks[channelId],
    marks[ReadStateBlob.threadKey(rootId)],
    marks[ReadStateBlob.legacyThreadActivityKey(rootId)],
).max()

/**
 * A forum topic opened from its card: the mark its card's dot used ([handed], see
 * [topicCommentMark]) in place of the room mark, which the topic list may have moved past the
 * comments on this visit; with the thread's own marks and the 30-day floor as in [openThreadMark].
 */
fun openTopicMark(marks: Map<String, Long>, rootId: String, handed: Long, now: Long): Long = listOfNotNull(
    ReadStateBlob.floor(now),
    handed,
    marks[ReadStateBlob.threadKey(rootId)],
    marks[ReadStateBlob.legacyThreadActivityKey(rootId)],
).max()

/**
 * Where the thread's mark goes once row [lastShown] was on screen: the newest row reached (head,
 * reply or hidden run; own replies on their way carry no time), if that is past [readUpTo] (the
 * mark at open, or how far the user got). Never past what was reached.
 */
fun threadMarkTarget(items: List<TimelineItem>, lastShown: Int, readUpTo: Long): Long? =
    newestReached(items, lastShown)?.takeIf { it > readUpTo }

/**
 * The thread's states with the connection line from [connection], also before its first rows:
 * those wait for the sign-in, and offline without a cache they never come. Until they do, the
 * screen is [opening] (the app bar, a spinner) with the line, "Offline" with "Retry".
 *
 * Only before the first rows: built once per view model, the flow remembers that rows came, so a
 * new collection (the screen back after more than 5 s away) keeps the last state on screen until
 * the rows are built again, and never goes back to the empty opening (that would drop the composer
 * and its text).
 */
internal fun Flow<BuiltState<ThreadScreenState>>.withConnection(opening: ThreadScreenState, connection: Flow<ConnectionProblem?>): Flow<BuiltState<ThreadScreenState>> {
    val rowsCame = AtomicBoolean(false)
    return onEach { rowsCame.set(true) }
        .onStart { if (!rowsCame.get()) emit(BuiltState(opening, emptyList())) }
        .combine(connection) { built, problem -> BuiltState(built.state.copy(timeline = built.state.timeline.copy(connection = problem)), built.own) }
}
