package com.cruxcoach.android.communityclient

import androidx.compose.runtime.Composable
import com.cruxcoach.communityclient.CommunityMessage
import com.cruxcoach.communityclient.OutgoingMessage
import com.cruxcoach.communityclient.OutgoingState

/**
 * The rows with the user's own messages that went out from this phone keyed by their local id,
 * as their rows were keyed on the way ([TimelineItem.Outgoing.key]): when the relay's copy comes,
 * it takes the row's place, and the list keeps the row instead of making a new one. [outgoing]:
 * the messages still in the outbox (their copy may show already); [shownAs]: those that left it
 * ([com.cruxcoach.communityclient.RoomOutbox.shownAs]). Other rows stay as they are.
 */
fun List<TimelineItem>.ownRows(outgoing: List<OutgoingMessage>, shownAs: Map<String, String>, me: String): List<TimelineItem> {
    if (outgoing.isEmpty() && shownAs.isEmpty()) return this
    val waiting = HashMap<String, String>()
    for (item in outgoing) {
        item.event?.id?.let { waiting[it] = item.localId }
        item.priorIds.forEach { waiting[it] = item.localId }
    }
    var rows: MutableList<TimelineItem>? = null
    forEachIndexed { i, row ->
        if (row !is TimelineItem.Message || row.message.author != me || row.localKey != null) return@forEachIndexed
        val local = shownAs[row.message.id] ?: waiting[row.message.id] ?: return@forEachIndexed
        (rows ?: toMutableList().also { rows = it })[i] = row.copy(localKey = local)
    }
    return rows ?: this
}

/** The row of the message [id] (also an own one keyed by its local id, [TimelineItem.Message.localKey]); -1 if it is not loaded. */
fun indexOfMessage(items: List<TimelineItem>, id: String): Int =
    items.indexOfFirst { it.key == id || (it is TimelineItem.Message && it.message.id == id) }

/** What ends an own row of a timeline: the clock while the message goes, else nothing. */
enum class SendMark { NONE, SENDING }

/** The mark of a timeline row: null for someone else's message, which has no place for one. */
internal fun sendMarkOf(item: TimelineItem, me: String): SendMark? = when (item) {
    is TimelineItem.Outgoing -> if (item.outgoing.state == OutgoingState.SENDING) SendMark.SENDING else SendMark.NONE
    is TimelineItem.Message -> if (item.message.author == me) SendMark.NONE else null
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
        message = message,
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
