package com.cruxcoach.android.communityclient

import com.cruxcoach.communityclient.ChannelMember
import com.cruxcoach.communityclient.CommunityChannel
import com.cruxcoach.communityclient.CommunityMessage
import com.cruxcoach.communityclient.CommunityProfile
import com.cruxcoach.communityclient.ForumView
import com.cruxcoach.communityclient.MentionCandidate
import com.cruxcoach.communityclient.NotifyState
import com.cruxcoach.communityclient.OutgoingMessage
import com.cruxcoach.communityclient.ReadStateBlob
import com.cruxcoach.communityclient.RoomListItem
import com.cruxcoach.communityclient.RoomsState
import com.cruxcoach.communityclient.SessionState
import com.cruxcoach.communityclient.StreamTimeline
import com.cruxcoach.communityclient.SystemNotice
import com.cruxcoach.communityclient.ThreadSummary

/**
 * One row of a room's timeline, oldest first. [key] stays the same across updates. Every row
 * shows a message, a notice or folded joins: the date and the "New" line are drawn above the row
 * they belong to, so the row a list keeps its place by is always one with content, also when an
 * older page of the same day comes in above it.
 */
sealed interface TimelineItem {
    val key: String

    /** Set on the first row of a day: "Today", "Yesterday" or the date above it (days since 1970 in the phone's zone). */
    val day: Long?

    /**
     * A message; [showHeader] is false inside a run of the same author (name and time once).
     * [newLine]: the first message that was unread when the room opened, with the "New" line above it.
     * [inThread]: a reply on a thread screen (a broadcast one carries "also in the room").
     * [localKey]: an own message sent from this phone, keyed as it was on its way
     * ([Outgoing.key]), so the relay's copy keeps its row ([ownRows]); [mark]: its clock or tick.
     */
    data class Message(
        val message: CommunityMessage,
        val showHeader: Boolean,
        val thread: ThreadSummary?,
        val mentionsMe: Boolean,
        val newLine: Boolean = false,
        override val day: Long? = null,
        val inThread: Boolean = false,
        val localKey: String? = null,
        val mark: SendMark = SendMark.NONE,
    ) : TimelineItem {
        override val key: String get() = localKey ?: message.id
    }

    /**
     * The head of a thread or forum topic, first on its screen, with its room as a chip.
     * [hidden]: by a person the user hid (never the user): one quiet line instead.
     */
    data class Head(val message: CommunityMessage, val hidden: Boolean, override val day: Long?) : TimelineItem {
        override val key: String get() = message.id
    }

    /**
     * A relay notice: joined, left, topic, … [grouped]: one of an unfolded run of joins. A join on
     * its own is keyed like a run of joins ([joinsKey]), so it keeps its key when it becomes one.
     */
    data class Notice(val message: CommunityMessage, val grouped: Boolean = false, override val day: Long? = null, val single: Boolean = false) : TimelineItem {
        override val key: String get() = if (single) joinsKey(message.id) else message.id
    }

    /**
     * A run of joins folded into "+12 joined"; unfolded, its notices follow it. [id] is the run's
     * newest join: an older page only adds joins in front, so the key and the unfolding stay.
     */
    data class Joins(val id: String, val count: Int, val newestAt: Long, val expanded: Boolean, override val day: Long? = null) : TimelineItem {
        override val key: String get() = joinsKey(id)
    }

    /**
     * An own message the relay has not shown back yet. [stored]: the relay took it and it is the
     * user's last message here, so it carries the tick ([ownRows]).
     */
    data class Outgoing(val outgoing: OutgoingMessage, val showHeader: Boolean, override val day: Long? = null, val stored: Boolean = false) : TimelineItem {
        override val key: String get() = outgoing.localId
    }

    /**
     * [count] messages in a row by [author], whom the user hid: one quiet line with "Show". Keyed by
     * the run's newest message [lastId], so an older page adding to the run keeps its key. A run
     * ends at a message with replies: [thread] is its thread, whose chip still opens it.
     */
    data class Hidden(
        val author: String,
        val lastId: String,
        val count: Int,
        val newestAt: Long,
        override val day: Long? = null,
        val thread: ThreadSummary? = null,
    ) : TimelineItem {
        override val key: String get() = "hidden-$lastId"
    }
}

/** The key of a run of joins (or a single join) whose newest join is [newestJoinId]. */
fun joinsKey(newestJoinId: String): String = "joins-$newestJoinId"

/**
 * A failed message's text on its way back into the composer; [id] is the message's local id, so it
 * goes in once. Its [attachments] go back to the composer's picks through the view model.
 */
data class RestoredDraft(
    val id: String,
    val text: String,
    val mentions: List<MentionCandidate>,
    val attachments: List<com.cruxcoach.communityclient.OutgoingAttachment> = emptyList(),
)

/** The room as the bar above the timeline shows it, and what the info card shows. */
data class RoomHeader(
    val name: String = "",
    /** How many members the relay's member list names; null until it is loaded. */
    val members: Int? = null,
    /** The user cannot post here: a guest, or the room gives joiners only the guest role. */
    val readOnly: Boolean = false,
    val timer: RoomTimer? = null,
    /** The room's canvas (Markdown), else null. */
    val canvas: String? = null,
    /** The room's description, shown when it has no canvas. */
    val about: String = "",
)

/**
 * An ephemeral room's cleanup timer (Buzz `ttl` / `ttl_deadline`): the room is archived after
 * [seconds] without activity. [untilDeadline]: [seconds] are left until the current deadline;
 * else they are the room's TTL, as the phone app shows "1d TTL" without a deadline.
 */
data class RoomTimer(val seconds: Long, val untilDeadline: Boolean)

/** Everything the room screen shows. The view model builds it; the screen keeps only scroll state. */
data class RoomScreenState(
    val channelId: String = "",
    val room: RoomListItem? = null,
    val isForum: Boolean = false,
    val header: RoomHeader = RoomHeader(),
    val items: List<TimelineItem> = emptyList(),
    val loading: Boolean = true,
    val loadingOlder: Boolean = false,
    val hasMore: Boolean = false,
    val error: String? = null,
    /** Why the last older page failed: older pages wait for the user's "Retry" then. */
    val olderError: String? = null,
    val forum: ForumView = ForumView(),
    /** A forum's topics as cards, in [sort] order. */
    val topics: List<TopicCard> = emptyList(),
    val sort: ForumSort = ForumSort.ACTIVE,
    /** A forum's own new topics on their way (sending or failed), newest first. */
    val pendingTopics: List<OutgoingMessage> = emptyList(),
    /** Names (with a short key where two share one), roles and agents of the room's people. */
    val people: RoomPeople = RoomPeople(),
    /** People the user hid on this device (never the user). */
    val hidden: Set<String> = emptySet(),
    val me: String = "",
    /** Today in the phone's zone, for "Today" and "Yesterday". */
    val today: Long = 0,
    /**
     * Messages up to this time count as read on this screen: the read mark when the room opened,
     * or how far the user got since. The "↓" counts only newer messages by others.
     */
    val readUpTo: Long = 0,
    /** Text of a failed message the user took back, for the composer (a forum: a topic for the new-topic sheet). */
    val restored: RestoredDraft? = null,
    /** Room names by id, for buzz:// links. */
    val roomNames: Map<String, String> = emptyMap(),
    /** Room members, for `@` mentions. */
    val members: List<String> = emptyList(),
    /** A message to show first (opened from a link), else the "New" line or the newest message. */
    val focus: String? = null,
    /** The info card (canvas or description) is open. */
    val infoOpen: Boolean = false,
    /** Why joining the room failed. */
    val sendError: PublishError? = null,
    /** Messages sent from this screen; a forum's new-topic sheet clears its text when this goes up. */
    val sentCount: Int = 0,
    val joining: Boolean = false,
    /** The outcome of the last reaction, edit, deletion or report, until it was shown. */
    val feedback: ActionFeedback? = null,
    /** Not connected: the chip the room list has too. Rows may come from the offline cache then. */
    val connection: ConnectionProblem? = null,
    /** A DM: its name, "Server can read", the stranger line, its menu; null in a room. */
    val dm: DmInfo? = null,
    /** What this room notifies for, as the bell chip under its title shows it; null where there is no choice (not a member, a DM, a thread). */
    val notifyLevel: RoomNotifyLevel? = null,
    /** Where the user left this timeline before, to open there again ([initialPlacement]); null: none kept, or a link's message shows first. */
    val place: TimelinePlace? = null,
    /** How many rows the relay's first page has (a room's, a thread's): the cache's rows open at [place] only that near the newest ([cachedPlacement]). */
    val firstPage: Int = ROOM_FIRST_PAGE,
    /**
     * Nothing of the timeline came yet, neither the cache's rows nor the relay's: the composer takes
     * text but does not send, and a forum offers no new topic, since what went now would not show.
     */
    val beforeContent: Boolean = false,
)

/** Messages of one author within this many seconds share one name and time, as in the phone app. */
const val GROUP_SECONDS = 300L

/** The one room whose joins of bots and agents show (they greet newcomers there). */
const val WELCOME_ROOM = "welcome-everyone"

/**
 * The timeline rows for [messages] (top-level, oldest first) and the user's [outgoing] messages
 * of this room. The first row of each day carries the day; a run of one author within
 * [GROUP_SECONDS] on one day shows name and time once (a notice, the "New" line or a new day
 * starts a new run, as in the phone app's message_list.dart). [readMark] is the room's read mark
 * from when it opened: the first later message by someone else gets the "New" line. Joins of [quietJoiners] (bots,
 * agents) and the user's own joins are left out; runs of two or more joins fold into one row
 * unless their id is in [expanded]. Outgoing messages the timeline already has are left out;
 * the rest follow the timeline in the order they were written. Messages of [hidden] people fold
 * into one [TimelineItem.Hidden] per run; they never carry the "New" line (nor count as unread).
 * A run ends at a message with replies, so its thread stays reachable.
 */
fun buildTimeline(
    messages: List<CommunityMessage>,
    threads: Map<String, ThreadSummary>,
    outgoing: List<OutgoingMessage>,
    me: String,
    readMark: Long?,
    quietJoiners: Set<String>,
    expanded: Set<String>,
    hidden: Set<String> = emptySet(),
    dayOf: (Long) -> Long,
): List<TimelineItem> {
    val items = ArrayList<TimelineItem>(messages.size + outgoing.size + 8)
    var lastDay: Long? = null
    // A day that started and whose label goes on the next row added.
    var dayLabel: Long? = null
    var runAuthor: String? = null
    var runAt = 0L
    var newLineDone = readMark == null
    val joins = ArrayList<CommunityMessage>()

    fun startDay(at: Long) {
        val day = dayOf(at)
        if (lastDay == null || day > lastDay!!) {
            dayLabel = day
            lastDay = day
            runAuthor = null
        }
    }
    fun takeDay(): Long? = dayLabel.also { dayLabel = null }
    fun flushJoins() {
        when (joins.size) {
            0 -> return
            1 -> items += TimelineItem.Notice(joins.single(), day = takeDay(), single = true)
            else -> {
                val id = joins.last().id
                val open = id in expanded
                items += TimelineItem.Joins(id, joins.size, joins.maxOf { it.createdAt }, open, day = takeDay())
                if (open) joins.forEach { items += TimelineItem.Notice(it, grouped = true) }
            }
        }
        joins.clear()
        runAuthor = null
    }
    fun header(author: String, at: Long): Boolean {
        val show = runAuthor != author || at - runAt > GROUP_SECONDS
        runAuthor = author
        runAt = at
        return show
    }

    for (message in messages) {
        val notice = message.notice
        if (notice != null && notice.type == SystemNotice.Type.MEMBER_JOINED && isQuietJoin(notice, me, quietJoiners)) continue
        if (lastDay == null || dayOf(message.createdAt) > lastDay) flushJoins()
        startDay(message.createdAt)
        if (notice != null) {
            if (notice.type == SystemNotice.Type.MEMBER_JOINED) {
                joins += message
            } else {
                flushJoins()
                items += TimelineItem.Notice(message, day = takeDay())
                runAuthor = null
            }
            continue
        }
        flushJoins()
        if (message.author != me && message.author in hidden) {
            val last = items.lastOrNull()
            val thread = threads[message.id]?.takeIf { maxOf(it.replyCount, it.descendantCount) > 0 }
            if (dayLabel == null && last is TimelineItem.Hidden && last.author == message.author && last.thread == null) {
                items[items.lastIndex] = last.copy(lastId = message.id, count = last.count + 1, newestAt = message.createdAt, thread = thread)
            } else {
                items += TimelineItem.Hidden(message.author, message.id, 1, message.createdAt, takeDay(), thread)
            }
            runAuthor = null
            continue
        }
        val newLine = !newLineDone && message.author != me && message.createdAt > readMark!!
        if (newLine) {
            newLineDone = true
            runAuthor = null
        }
        val mentionsMe = me in message.mentions && message.author != me
        items += TimelineItem.Message(message, header(message.author, message.createdAt), threads[message.id], mentionsMe, newLine, takeDay())
    }
    flushJoins()
    val shown = messages.mapTo(HashSet()) { it.id }
    outgoing.filterNot { it.shownIn(shown) }.sortedBy { it.createdAt }.forEach { item ->
        // A message written before the newest one shown still goes at the end: it has not been posted yet.
        startDay(item.createdAt)
        items += TimelineItem.Outgoing(item, header(me, maxOf(item.createdAt, runAt)), takeDay())
    }
    return items
}

/** The user's own joins, and joins of bots and agents, say nothing to the reader. */
private fun isQuietJoin(notice: SystemNotice, me: String, quietJoiners: Set<String>): Boolean {
    val selfJoin = notice.target == null || notice.target == notice.actor
    val joiner = notice.target ?: notice.actor
    return (selfJoin && notice.actor == me) || joiner in quietJoiners
}

/**
 * Whose joins stay quiet in [roomName]: members with the relay's `bot` role and profiles of
 * agents (NIP-OA owner tag); none in [WELCOME_ROOM], where the greeting bot's join belongs.
 */
fun quietJoiners(roomName: String?, members: List<ChannelMember>, profiles: Map<String, CommunityProfile>): Set<String> {
    if (roomName == WELCOME_ROOM) return emptySet()
    return members.filter { it.role == "bot" }.mapTo(HashSet()) { it.pubkey } + profiles.values.filter { it.isAgent }.map { it.pubkey }
}

/**
 * The room's read mark as the timeline counts it: the newest of the room mark, the old Buzz
 * phone apps' catch-up mark and the 30-day floor (messages older than that never count as unread).
 */
fun openReadMark(marks: Map<String, Long>, channelId: String, now: Long): Long = listOfNotNull(
    ReadStateBlob.floor(now),
    marks[channelId],
    marks[ReadStateBlob.legacyActivityKey(channelId)],
).max()

/**
 * How far the room counts as read for the "↓" count: the read mark the screen took ([readMark]), or
 * while the view still loads (rows from the offline cache) the stored [marks] as [openReadMark]
 * reads them; never less than the user reached. Only read: no mark moves here.
 */
fun shownReadUpTo(readMark: Long?, reachedUpTo: Long, marks: Map<String, Long>, channelId: String, now: Long): Long =
    maxOf(readMark ?: openReadMark(marks, channelId, now), reachedUpTo)

/**
 * Connected, but the first page failed while cached rows show: the connection line with "Retry"
 * (which asks for the page again), so the room does not stay on stale rows without a way out.
 */
fun firstPageProblem(loading: Boolean, error: String?): ConnectionProblem? =
    if (loading && error != null) ConnectionProblem.OFFLINE else null

/**
 * Whether the relay's first page of [stream] is in, so the room may take its read mark and place
 * its list. Not while only the cache's rows show, nor after the page failed (then the read mark
 * waits for the page after "Retry"), also when live messages came in since.
 */
fun firstPageIn(stream: StreamTimeline): Boolean = stream.answered

/**
 * [stream] as the room shows it: rows that came without the relay's first page (live messages
 * after the page failed, with nothing cached, or the user's own on their way: [ownRows]) still
 * load, as the cache's rows do: the list is not placed on them, nothing is read, and the
 * connection line offers "Retry".
 */
fun shownStream(stream: StreamTimeline, ownRows: Boolean = false): StreamTimeline =
    if (!stream.answered && !stream.loading && (stream.messages.isNotEmpty() || ownRows)) stream.copy(loading = true) else stream

/**
 * Whether a room or thread the client's room list lacks may show its rows: the relay's list came
 * (without it), its load failed, or no list from the relay comes for now ([session] offline, or not
 * a member of the community; the cache's list is all there is). Until then its rows wait: without
 * the room there is no composer and no chips yet, and when they come, the rows on screen move up
 * by their height. A cached list does not count: a DM or a room joined since it was saved is in
 * the relay's list only.
 */
fun roomListCame(rooms: RoomsState, session: SessionState): Boolean =
    rooms.firstListAfterSeconds != null || rooms.error != null || session is SessionState.Offline || session is SessionState.NotMember

/**
 * The name of room [channelId] in the notification state ([NotifyState.rooms], kept with the room
 * list the app loaded last); null for a DM (kept without one) or a room it does not know.
 */
fun roomNameIn(state: NotifyState, channelId: String): String? =
    state.rooms?.firstOrNull { it.id == channelId }?.name?.takeIf { it.isNotBlank() }

/** The row to show first: the message from a link, else the first unread one (with the "New" line), else the newest row. */
fun initialIndex(items: List<TimelineItem>, focus: String?): Int {
    if (items.isEmpty()) return 0
    focus?.let { id -> indexOfMessage(items, id).takeIf { it >= 0 }?.let { return it } }
    val line = items.indexOfFirst { it is TimelineItem.Message && it.newLine }
    return if (line >= 0) line else items.lastIndex
}

/**
 * The number on the "↓" button: messages by others below row [lastVisible] that are newer than
 * [readUpTo] (read when the room opened, or reached since). Nothing read counts as new.
 */
fun newerCount(items: List<TimelineItem>, lastVisible: Int, me: String, readUpTo: Long): Int =
    (lastVisible + 1 until items.size).count { i ->
        val message = (items[i] as? TimelineItem.Message)?.message
        message != null && message.author != me && message.createdAt > readUpTo
    }

/**
 * The time of the newest timeline row at or above [lastVisible], or null: how far the room mark
 * may move. The rows are in time order, so it is the last one with a time.
 */
fun newestReached(items: List<TimelineItem>, lastVisible: Int): Long? {
    for (i in minOf(lastVisible, items.lastIndex) downTo 0) {
        when (val item = items[i]) {
            is TimelineItem.Message -> return item.message.createdAt
            is TimelineItem.Head -> return item.message.createdAt
            is TimelineItem.Notice -> return item.message.createdAt
            is TimelineItem.Joins -> return item.newestAt
            is TimelineItem.Hidden -> return item.newestAt
            else -> Unit
        }
    }
    return null
}

/**
 * The bar above the timeline: name, member count, read-only and the cleanup timer. [newestActivity]
 * is the newest event time the screen knows ([newestActivity] of the timeline, a forum's newest post or comment).
 */
fun roomHeader(room: RoomListItem?, members: List<ChannelMember>?, canvas: String?, now: Long, newestActivity: Long? = null): RoomHeader {
    val channel = room?.channel
    return RoomHeader(
        name = channel?.name.orEmpty(),
        members = members?.size?.takeIf { it > 0 },
        readOnly = room != null && ((room.isMember && !room.canWrite) || (!room.isMember && room.channel.isReadOnlyOnJoin)),
        timer = channel?.let { roomTimer(it, now, newestActivity) },
        canvas = canvas,
        about = channel?.about?.takeIf { it.isNotBlank() } ?: channel?.topic.orEmpty(),
    )
}

/**
 * The newest event of a stream room the screen knows: its newest top-level row or thread reply.
 * Reactions and edits also move the relay's deadline but carry no time here, so a timer from this
 * can only show less time than the room has.
 */
fun newestActivity(messages: List<CommunityMessage>, threads: Map<String, ThreadSummary>): Long? =
    listOfNotNull(messages.maxOfOrNull { it.createdAt }, threads.values.mapNotNull { it.lastReplyAt }.maxOrNull()).maxOrNull()

/**
 * Whether the room needs an older page before its list is placed: every loaded row is newer than
 * [readMark] (the first unread message is not in yet), there are older ones, and fewer than
 * [CATCH_UP_ROWS] rows are loaded. Placed earlier, the next page would move the "New" line above
 * the screen, and the unread rows in between would count as read without being shown.
 */
fun needsOlderBeforePlacing(messages: List<CommunityMessage>, readMark: Long, hasMore: Boolean): Boolean {
    val oldest = messages.minOfOrNull { it.createdAt } ?: return false
    return oldest > readMark && hasMore && messages.size < CATCH_UP_ROWS
}

/**
 * The mark the "New" line goes by once the rows before placing are in. If the cap stopped the
 * loading before the first unread message, the line stays at the oldest loaded one, also when
 * the user loads older pages later.
 */
fun placedReadMark(messages: List<CommunityMessage>, readMark: Long): Long {
    val oldest = messages.minOfOrNull { it.createdAt } ?: return readMark
    return if (oldest > readMark) oldest - 1 else readMark
}

/** About four pages: a room is placed after at most this many rows, as far as they reach. */
const val CATCH_UP_ROWS = 200

/**
 * An ephemeral room's timer; null for a room that is not ephemeral. The relay moves the deadline
 * on every event but only in its database: the 39000 it sends keeps the deadline of the last
 * create, edit or membership change. So the deadline counts from the newest activity the screen
 * knows, and the stored one is only a lower bound. Without a known activity, or once that
 * deadline has passed (the stored data is behind), the room's TTL shows instead of a countdown.
 */
fun roomTimer(channel: CommunityChannel, now: Long, newestActivity: Long?): RoomTimer? {
    val ttl = channel.ttlSeconds ?: return null
    val activity = newestActivity ?: return RoomTimer(ttl, untilDeadline = false)
    val deadline = maxOf(channel.ttlDeadline ?: 0L, activity + ttl)
    return if (deadline > now) RoomTimer(deadline - now, untilDeadline = true) else RoomTimer(ttl, untilDeadline = false)
}
