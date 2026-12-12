package com.cruxcoach.android.communityclient

import androidx.compose.runtime.Composable
import com.cruxcoach.communityclient.CommunityMessage
import com.cruxcoach.communityclient.DeliveredAs
import com.cruxcoach.communityclient.OutgoingMessage
import com.cruxcoach.communityclient.OutgoingState

/**
 * The rows with the user's own messages that went out from this phone keyed by their local id,
 * as their rows were keyed on the way ([TimelineItem.Outgoing.key]): when the relay's copy comes,
 * it takes the row's place, and the list keeps the row instead of making a new one. [outgoing]:
 * the messages still in the outbox (their copy may show already); [shownAs]: those that left it
 * ([com.cruxcoach.communityclient.RoomOutbox.shownAs]). Other rows stay as they are.
 *
 * One row per local id, as a list needs (a key used twice ends the app): a message signed again
 * may come back twice, when the relay stored an earlier try as well. The newest try shown keeps
 * the local id (after the outbox let it go: the one it kept, [DeliveredAs.rowId]); another copy
 * is a row of its own, keyed by its event id.
 *
 * The user's last message here gets the tick ([SendMark.STORED]) once the server stored it: the
 * relay said OK, or its copy came back. Only that one (every row from the server is stored), and
 * only one sent from this phone; never while it goes, failed or waits for a connection. A deleted
 * message has no mark and does not count: the tick is on the last one that is not deleted.
 */
fun List<TimelineItem>.ownRows(outgoing: List<OutgoingMessage>, shownAs: Map<String, DeliveredAs>, me: String): List<TimelineItem> {
    if (outgoing.isEmpty() && shownAs.isEmpty()) return this
    // The messages' ids, and the keys rows have already (one on its way is keyed by its local id): those stay theirs.
    val shown = HashSet<String>()
    val taken = HashSet<String>()
    for (row in this) {
        if (row is TimelineItem.Message && row.localKey == null) shown += row.message.id else taken += row.key
    }
    val waiting = HashMap<String, OutgoingMessage>()
    // Per local id, the copy whose row takes it: the newest try shown, as the outbox keeps it when it lets it go.
    val newest = HashMap<String, String>()
    for (item in outgoing) {
        val sentAs = item.sentAs
        sentAs.forEach { waiting[it] = item }
        sentAs.firstOrNull { it in shown }?.let { newest[item.localId] = it }
    }
    val rows = toMutableList()
    rows.forEachIndexed { i, row ->
        if (row !is TimelineItem.Message || row.message.author != me || row.localKey != null) return@forEachIndexed
        val id = row.message.id
        val on = waiting[id]
        val left = shownAs[id]
        val local = on?.localId ?: left?.localId ?: return@forEachIndexed
        val holder = newest[local] ?: left?.rowId?.takeIf { it in shown }
        if ((holder != null && holder != id) || !taken.add(local)) return@forEachIndexed
        // Its copy came before the relay's OK: still the clock.
        val going = on?.state == OutgoingState.SENDING && !row.message.isDeleted
        rows[i] = row.copy(localKey = local, mark = if (going) SendMark.SENDING else SendMark.NONE)
    }
    val last = rows.indexOfLast { it is TimelineItem.Outgoing || (it is TimelineItem.Message && it.message.author == me && !it.message.isDeleted) }
    when (val row = rows.getOrNull(last)) {
        is TimelineItem.Outgoing -> if (row.outgoing.state == OutgoingState.SENT) rows[last] = row.copy(stored = true)
        is TimelineItem.Message -> if (row.localKey != null && row.mark == SendMark.NONE) rows[last] = row.copy(mark = SendMark.STORED)
        else -> Unit
    }
    return rows
}

/** The row of the message [id] (also an own one keyed by its local id, [TimelineItem.Message.localKey]); -1 if it is not loaded. */
fun indexOfMessage(items: List<TimelineItem>, id: String): Int =
    items.indexOfFirst { it.key == id || (it is TimelineItem.Message && it.message.id == id) }

/** What ends an own row of a timeline: the clock while the message goes, one tick once the server stored it, else nothing. */
enum class SendMark { NONE, SENDING, STORED }

/** The mark of a timeline row: null for someone else's message, which has no place for one. */
internal fun sendMarkOf(item: TimelineItem, me: String): SendMark? = when (item) {
    is TimelineItem.Outgoing -> when {
        item.outgoing.state == OutgoingState.SENDING -> SendMark.SENDING
        item.stored -> SendMark.STORED
        else -> SendMark.NONE
    }
    is TimelineItem.Message -> if (item.message.author == me) item.mark else null
    else -> null
}

/** The message on its way as the row its relay copy will be: the user's, with the text as written. */
internal fun OutgoingMessage.asRow(me: String): CommunityMessage =
    CommunityMessage(localId, channelId, me, createdAt, kind, text, thread = replyTo, isBroadcast = false, mentions = mentions)

/** The rows a list may reuse for each other: a message and one on its way are drawn alike. */
internal fun rowType(item: TimelineItem): Any = if (item is TimelineItem.Outgoing) TimelineItem.Message::class.java else item.javaClass

/**
 * A message of a timeline, also the user's own on its way: both go through the same [MessageRow],
 * so when the relay's copy takes the row (its key stays, [ownRows]) the row changes, its text
 * stays as it was laid out, and nothing collapses for a frame.
 */
@Composable
internal fun TimelineMessage(item: TimelineItem, state: RoomScreenState, actions: RoomActions, member: Boolean, writer: Boolean) {
    val row = item as? TimelineItem.Message
    val outgoing = (item as? TimelineItem.Outgoing)?.outgoing
    val message = row?.message ?: outgoing?.asRow(state.me) ?: return
    val inThread = row?.inThread == true
    MessageRow(
        // With the user's reactions on their way: their chips are drawn in the frame after the tap.
        message = actions.reactionsOnTheWay?.on(message, state.me) ?: message,
        people = state.people,
        me = state.me,
        thread = row?.thread,
        // A reply also sent to the room belongs to its thread: open that thread. On the thread screen it is there.
        onOpenThread = if (row == null || inThread) null else ({ actions.onOpenThread(message.thread?.rootId ?: message.id) }),
        showHeader = row?.showHeader ?: (item as TimelineItem.Outgoing).showHeader,
        mentionsMe = row?.mentionsMe == true,
        alsoInRoom = inThread && message.isBroadcast,
        onMenu = if (member && row != null) ({ actions.onMenu(message) }) else null,
        onToggleReaction = if (writer && row != null) ({ emoji: String -> actions.onToggleReaction(message, emoji) }) else null,
        onShowReactors = if (row != null) ({ emoji -> actions.onShowReactors(message, emoji) }) else null,
        mark = sendMarkOf(item, state.me),
        onTheWay = if (outgoing == null) null else ({
            OutgoingAttachments(outgoing)
            if (outgoing.state == OutgoingState.FAILED) {
                FailedLine(outgoing, online = state.connection == null, onResend = { actions.onResend(outgoing.localId) }, onRestore = { actions.onRestore(outgoing.localId) })
            }
        }),
    )
}
