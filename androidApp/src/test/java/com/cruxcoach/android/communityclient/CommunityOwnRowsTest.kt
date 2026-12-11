package com.cruxcoach.android.communityclient

import com.cruxcoach.communityclient.CommunityEvent
import com.cruxcoach.communityclient.CommunityMessage
import com.cruxcoach.communityclient.DeliveredAs
import com.cruxcoach.communityclient.OutgoingMessage
import com.cruxcoach.communityclient.OutgoingState
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The user's own rows in a timeline: a message on its way and the relay's copy that comes for it
 * are one row with one key. Invented texts, no network.
 */
class CommunityOwnRowsTest {
    private val room = "9b353519-f4fe-4757-aef4-bec6cc0ae54c"
    private val me = "b0".repeat(32)
    private val mira = "a1".repeat(32)
    private val t0 = 20_000L * 86_400 + 36_000

    private fun hex(n: Int) = n.toString(16).padStart(64, '0')

    private fun msg(id: String, author: String, at: Long, text: String = "m") =
        CommunityMessage(id, room, author, at, 9, text, thread = null, isBroadcast = false, mentions = emptyList())

    private fun event(id: String, at: Long) = CommunityEvent(id, me, at, 9, listOf(listOf("h", room)), "Bin um 19 Uhr da.", "5a".repeat(64))

    private fun outgoing(state: OutgoingState, eventId: String? = hex(900), priorIds: List<String> = emptyList()) =
        OutgoingMessage("local-1", room, "Bin um 19 Uhr da.", emptyList(), t0 + 60, eventId?.let { event(it, t0 + 60) }, state, priorIds = priorIds)

    private fun rows(messages: List<CommunityMessage>, outgoing: List<OutgoingMessage>, shownAs: Map<String, DeliveredAs> = emptyMap()) =
        buildTimeline(messages, emptyMap(), outgoing, me, null, emptySet(), emptySet()) { it / 86_400 }.ownRows(outgoing, shownAs, me)

    /** What the outbox keeps of a message it let go ([com.cruxcoach.communityclient.RoomOutbox.shownAs]): its ids, the row with [kept]. */
    private fun gone(kept: String, vararg also: String) = (listOf(kept) + also).associateWith { DeliveredAs("local-1", kept) }

    /**
     * On its way, sent, its copy shown while the outbox still has it, and after the outbox let it
     * go: one key all along. Before, the key changed to the event id with the copy, and the list
     * made a new row (device test: the row collapsed for a frame).
     */
    @Test
    fun anOwnMessage_keepsItsRowKey_fromItsWayToTheRelaysCopy() {
        val before = listOf(msg(hex(1), mira, t0, "Wer kommt heute?"))
        val copy = msg(hex(900), me, t0 + 60, "Bin um 19 Uhr da.")
        val sending = rows(before, listOf(outgoing(OutgoingState.SENDING, eventId = null)))
        val sent = rows(before, listOf(outgoing(OutgoingState.SENT)))
        val shown = rows(before + copy, listOf(outgoing(OutgoingState.SENT)))
        val left = rows(before + copy, emptyList(), shownAs = gone(hex(900)))
        listOf(sending, sent, shown, left).forEach { assertEquals(listOf(hex(1), "local-1"), it.map(TimelineItem::key)) }
        assertEquals(copy, (left.last() as TimelineItem.Message).message)
        // Opened again later, the copy has no local id here: the event id, as for every other row.
        assertEquals(listOf(hex(1), hex(900)), rows(before + copy, emptyList()).map(TimelineItem::key))
    }

    /** Sent again after an unknown outcome: the relay's copy of the earlier try keeps the row too. */
    @Test
    fun theCopyOfAnEarlierTry_keepsTheRow() {
        val copy = msg(hex(800), me, t0 + 60, "Bin um 19 Uhr da.")
        val again = outgoing(OutgoingState.SENT, eventId = hex(900), priorIds = listOf(hex(800)))
        assertEquals(listOf("local-1"), rows(listOf(copy), listOf(again)).map(TimelineItem::key))
        assertEquals(listOf("local-1"), rows(listOf(copy), emptyList(), shownAs = gone(hex(800), hex(900))).map(TimelineItem::key))
    }

    /**
     * Signed again after the window, and the relay stored both tries: two copies, one row keyed by
     * the local id (the newest try), the other by its event id; in the outbox and after it let
     * the message go. Before, both rows had the local id, and a list with both ended the app.
     */
    @Test
    fun bothTriesStored_onlyOneRowHasTheLocalId() {
        val first = msg(hex(800), me, t0 + 60, "Bin um 19 Uhr da.")
        val second = msg(hex(900), me, t0 + 61, "Bin um 19 Uhr da.")
        val again = outgoing(OutgoingState.SENT, eventId = hex(900), priorIds = listOf(hex(800)))
        assertEquals(listOf(hex(800), "local-1"), rows(listOf(first, second), listOf(again)).map(TimelineItem::key))
        assertEquals(listOf(hex(800), "local-1"), rows(listOf(first, second), emptyList(), gone(hex(900), hex(800))).map(TimelineItem::key))
        // Only the earlier try had come back when the outbox let it go: that row keeps the local id when the other comes too.
        assertEquals(listOf("local-1"), rows(listOf(first), listOf(again)).map(TimelineItem::key))
        assertEquals(listOf("local-1", hex(900)), rows(listOf(first, second), emptyList(), gone(hex(800), hex(900))).map(TimelineItem::key))
        // The kept copy not loaded (an older page): the other one has the row.
        assertEquals(listOf("local-1"), rows(listOf(second), emptyList(), gone(hex(800), hex(900))).map(TimelineItem::key))
        // The tick: at the user's last message, if that one is the row from this phone.
        assertEquals(listOf("NONE", "STORED"), marks(rows(listOf(first, second), listOf(again))))
    }

    /** Only the user's own copies: another person's message keeps its id, whatever the map says. */
    @Test
    fun othersRows_keepTheirIds() {
        val theirs = msg(hex(900), mira, t0 + 60)
        assertEquals(listOf(hex(900)), rows(listOf(theirs), emptyList(), shownAs = gone(hex(900))).map(TimelineItem::key))
    }

    /** A link or search result names the message by its event id: it finds the row also when it is keyed by its local id. */
    @Test
    fun aLinkToAnOwnMessage_findsItsRow() {
        val items = rows(listOf(msg(hex(1), mira, t0), msg(hex(900), me, t0 + 60), msg(hex(2), mira, t0 + 120)), emptyList(), gone(hex(900)))
        assertEquals(1, indexOfMessage(items, hex(900)))
        assertEquals(1, indexOfMessage(items, "local-1"))
        assertEquals(1, initialIndex(items, hex(900)))
        assertEquals(-1, indexOfMessage(items, hex(3)))
    }

    /** Each row's mark, in order: "-" someone else's row (no place for one), else the [SendMark]. */
    private fun marks(items: List<TimelineItem>) = items.map { sendMarkOf(it, me)?.name ?: "-" }

    /**
     * The clock while it goes, the tick once the relay said OK, kept when the copy comes and after
     * the outbox let it go. Before there was no tick at all.
     */
    @Test
    fun theTick_comesWithTheRelaysOk_andStaysWithTheCopy() {
        val before = listOf(msg(hex(1), mira, t0, "Wer kommt heute?"))
        val copy = msg(hex(900), me, t0 + 60, "Bin um 19 Uhr da.")
        assertEquals(listOf("-", "SENDING"), marks(rows(before, listOf(outgoing(OutgoingState.SENDING, eventId = null)))))
        assertEquals(listOf("-", "SENDING"), marks(rows(before, listOf(outgoing(OutgoingState.SENDING)))))
        assertEquals(listOf("-", "STORED"), marks(rows(before, listOf(outgoing(OutgoingState.SENT)))))
        assertEquals(listOf("-", "STORED"), marks(rows(before + copy, listOf(outgoing(OutgoingState.SENT)))))
        assertEquals(listOf("-", "STORED"), marks(rows(before + copy, emptyList(), shownAs = gone(hex(900)))))
        // Its copy before the relay's OK: still the clock.
        assertEquals(listOf("-", "SENDING"), marks(rows(before + copy, listOf(outgoing(OutgoingState.SENDING)))))
    }

    /** One tick, at the user's last message: an earlier one loses it, someone's answer after it does not. */
    @Test
    fun onlyTheLastOwnMessage_hasTheTick() {
        val first = msg(hex(900), me, t0, "Bin um 19 Uhr da.")
        val answer = msg(hex(2), mira, t0 + 30, "Super!")
        val second = OutgoingMessage("local-2", room, "Bringe Tape mit.", emptyList(), t0 + 60, event(hex(901), t0 + 60), OutgoingState.SENT)
        val known = gone(hex(900))
        assertEquals(listOf("STORED", "-"), marks(rows(listOf(first, answer), emptyList(), known)))
        assertEquals(listOf("NONE", "-", "STORED"), marks(rows(listOf(first, answer), listOf(second), known)))
        assertEquals(listOf("NONE", "-", "SENDING"), marks(rows(listOf(first, answer), listOf(second.copy(state = OutgoingState.SENDING)), known)))
        // Sent from another phone, or before the app started: from the server, no tick of this phone's.
        assertEquals(listOf("NONE", "-"), marks(rows(listOf(first, answer), emptyList())))
    }

    /**
     * The user deleted their last message: the deleted row has no mark, and the message before it,
     * sent from here and stored, has the tick. Before, the deleted row had it and the other none.
     */
    @Test
    fun aDeletedMessage_hasNoMark_theTickIsOnTheOneBefore() {
        val first = msg(hex(900), me, t0, "Bin um 19 Uhr da.")
        val deleted = msg(hex(901), me, t0 + 60, "").copy(isDeleted = true)
        val known = gone(hex(900)) + (hex(901) to DeliveredAs("local-2", hex(901)))
        assertEquals(listOf("STORED", "NONE"), marks(rows(listOf(first, deleted), emptyList(), known)))
        // It keeps its row (and its key).
        assertEquals(listOf("local-1", "local-2"), rows(listOf(first, deleted), emptyList(), known).map(TimelineItem::key))
        // Deleted while it went (its copy came, the relay's OK not yet): no clock either.
        val going = OutgoingMessage("local-2", room, "Bringe Tape mit.", emptyList(), t0 + 60, event(hex(901), t0 + 60), OutgoingState.SENDING)
        assertEquals(listOf("STORED", "NONE"), marks(rows(listOf(first, deleted), listOf(going), gone(hex(900)))))
        // The one before came from the server, not from here: no tick at all.
        assertEquals(listOf("NONE", "NONE"), marks(rows(listOf(first, deleted), emptyList(), known - hex(900))))
    }

    /** Failed, or written offline and waiting for "Retry": no tick, on it or on an earlier message. */
    @Test
    fun noTick_offlineOrFailed() {
        val first = msg(hex(900), me, t0, "Bin um 19 Uhr da.")
        val known = gone(hex(900))
        val offline = OutgoingMessage("local-2", room, "Bringe Tape mit.", emptyList(), t0 + 60, event(hex(901), t0 + 60), OutgoingState.FAILED, error = "offline: not connected")
        val refused = offline.copy(error = "invalid: refused")
        assertEquals(listOf("NONE", "NONE"), marks(rows(listOf(first), listOf(offline), known)))
        assertEquals(listOf("NONE", "NONE"), marks(rows(listOf(first), listOf(refused), known)))
        assertEquals(listOf("NONE"), marks(rows(emptyList(), listOf(offline.copy(event = null)))))
    }
}
