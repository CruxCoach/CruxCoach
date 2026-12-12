package com.cruxcoach.android.communityclient

import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableStateListOf
import com.cruxcoach.communityclient.OutgoingMessage
import com.cruxcoach.communityclient.OutgoingState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * The user's messages from the tap that sends them until the screen's state has their rows. The
 * state is built in the background and comes some frames after the tap; these rows are drawn in
 * the first frame, as the composer empties ([rows]), and the list goes down to them in that frame.
 *
 * Fed on the main thread from the outbox, in the tap itself ([follow]); a row leaves once a state
 * with it was drawn ([shown]), so no frame goes without it. Only while the screen's list is drawn
 * ([Drawn]): another screen of the same room on top (from a link or a search) sends its own, and
 * this one, back on top, shows them from its state like any other row. Only on the main thread.
 */
@Stable
class InstantSends(private val me: String, private val dayOf: (Long) -> Long, private val now: () -> Long = SystemClock::uptimeMillis) {
    private class Waiting(val item: OutgoingMessage, val since: Long)

    private val waiting = mutableStateListOf<Waiting>()

    /** The outbox's local ids at its last change; null before the first. */
    private var known: Set<String>? = null

    /** The rows the list went down to already. */
    private val followed = HashSet<String>()

    /** The screen's list is drawn ([Drawn]): only then are messages taken. */
    private var drawn = false

    /** Takes the messages sent from now on that [belongs] to this screen, as the outbox takes them. */
    fun follow(items: StateFlow<List<OutgoingMessage>>, scope: CoroutineScope, belongs: (OutgoingMessage) -> Boolean) {
        // On the main thread without a dispatch: a message sent in a tap is here in that tap.
        scope.launch(start = CoroutineStart.UNDISPATCHED) { items.collect { take(it, belongs) } }
    }

    internal fun take(outbox: List<OutgoingMessage>, belongs: (OutgoingMessage) -> Boolean) {
        val before = known
        val ids = outbox.mapTo(HashSet()) { it.localId }
        known = ids
        // Only a message that left without its row ever drawn (none should): never one about to be drawn.
        if (waiting.isNotEmpty()) waiting.removeAll { it.item.localId !in ids && now() - it.since > GONE_MS }
        if (before == null || !drawn) return
        // Once each: a row per message (a list's key is one row's).
        outbox.forEach { item ->
            if (item.localId !in before && item.state == OutgoingState.SENDING && belongs(item) && waiting.none { it.item.localId == item.localId }) waiting += Waiting(item, now())
        }
    }

    /**
     * [items] with the rows sent since the state was built, at the end, as the state will have
     * them ([buildTimeline]): name and time unless the user's run goes on, the day if a new one
     * starts, the clock. The tick leaves the message before ([ownRows]: only the last has it).
     */
    fun rows(items: List<TimelineItem>): List<TimelineItem> {
        if (waiting.isEmpty() || items.isEmpty()) return items
        val keys = items.mapTo(HashSet()) { it.key }
        val missing = waiting.filter { it.item.localId !in keys }
        if (missing.isEmpty()) return items
        val rows = ArrayList<TimelineItem>(items.size + missing.size)
        items.forEach { row ->
            rows += when {
                row is TimelineItem.Message && row.mark == SendMark.STORED -> row.copy(mark = SendMark.NONE)
                row is TimelineItem.Outgoing && row.stored -> row.copy(stored = false)
                else -> row
            }
        }
        missing.sortedBy { it.item.createdAt }.forEach { rows += next(rows, it.item) }
        return rows
    }

    /**
     * After each drawing of the list: the messages the state ([items]) has leave ([shown]); and
     * [follow], in the frame a row was added, to go down to it.
     */
    @Composable
    fun Drawn(items: List<TimelineItem>, follow: () -> Unit) {
        DisposableEffect(this) {
            onScreen(true)
            onDispose { onScreen(false) }
        }
        // Read here: a message taken while the list's rows stay the same (its spinner, before the
        // first rows) draws this again too, so [follow] runs in its frame.
        waiting.size
        SideEffect {
            shown(items)
            if (toFollow()) follow()
        }
    }

    /**
     * The list is drawn, or it left the screen ([drawn] false): then nothing waits any longer and
     * nothing is taken until it is back. Its state has the messages once it is back.
     */
    internal fun onScreen(drawn: Boolean) {
        this.drawn = drawn
        if (drawn) return
        waiting.clear()
        followed.clear()
    }

    /** A state with these rows was drawn: the messages it has are no longer added. */
    internal fun shown(items: List<TimelineItem>) {
        if (waiting.isEmpty()) return
        val keys = items.mapTo(HashSet()) { it.key }
        waiting.removeAll { it.item.localId in keys }
        followed.retainAll(waiting.mapTo(HashSet()) { it.item.localId })
    }

    /** True once for each row added: the list goes down to it in the frame it is drawn. */
    internal fun toFollow(): Boolean {
        var any = false
        waiting.forEach { if (followed.add(it.item.localId)) any = true }
        return any
    }

    /** The row [buildTimeline] would add after [rows] for [item]. */
    private fun next(rows: List<TimelineItem>, item: OutgoingMessage): TimelineItem.Outgoing {
        // The run the rows end with: its author (none after a notice or a hidden line) and its time.
        val runAuthor = when (val last = rows.last()) {
            is TimelineItem.Message -> last.message.author
            is TimelineItem.Outgoing -> me
            else -> null
        }
        var runAt = 0L
        var lastAt = 0L
        for (row in rows.asReversed()) {
            when (row) {
                is TimelineItem.Outgoing -> runAt = maxOf(runAt, row.outgoing.createdAt)
                is TimelineItem.Message -> runAt = maxOf(runAt, row.message.createdAt)
                else -> Unit
            }
            lastAt = maxOf(lastAt, atOf(row))
            if (row is TimelineItem.Message || row is TimelineItem.Head) break
        }
        val day = dayOf(item.createdAt).takeIf { it > dayOf(lastAt) }
        val header = day != null || runAuthor != me || item.createdAt - runAt > GROUP_SECONDS
        return TimelineItem.Outgoing(item, header, day)
    }

    private fun atOf(row: TimelineItem): Long = when (row) {
        is TimelineItem.Message -> row.message.createdAt
        is TimelineItem.Outgoing -> row.outgoing.createdAt
        is TimelineItem.Head -> row.message.createdAt
        is TimelineItem.Notice -> row.message.createdAt
        is TimelineItem.Joins -> row.newestAt
        is TimelineItem.Hidden -> row.newestAt
    }

    private companion object {
        /** A message that left the outbox and was never drawn goes after this long. */
        const val GONE_MS = 2_000L
    }
}
