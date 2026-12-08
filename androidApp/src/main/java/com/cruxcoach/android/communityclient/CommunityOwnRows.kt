package com.cruxcoach.android.communityclient

import com.cruxcoach.communityclient.OutgoingMessage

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
