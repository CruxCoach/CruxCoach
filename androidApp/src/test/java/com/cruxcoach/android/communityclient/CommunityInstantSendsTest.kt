package com.cruxcoach.android.communityclient

import com.cruxcoach.communityclient.CommunityEvent
import com.cruxcoach.communityclient.CommunityMessage
import com.cruxcoach.communityclient.DeliveredAs
import com.cruxcoach.communityclient.OutgoingMessage
import com.cruxcoach.communityclient.OutgoingState
import com.cruxcoach.communityclient.ThreadRef
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The rows of messages just sent, before the screen's state has them: which messages they are,
 * and that they look as the state's rows will look, so nothing changes when the state comes.
 * Invented texts, no network.
 */
class CommunityInstantSendsTest {
    private val room = "9b353519-f4fe-4757-aef4-bec6cc0ae54c"
    private val me = "b0".repeat(32)
    private val mira = "a1".repeat(32)
    private val t0 = 20_000L * 86_400 + 36_000
    private var clock = 0L

    private fun hex(n: Int) = n.toString(16).padStart(64, '0')
    private fun dayOf(at: Long) = at / 86_400

    private fun msg(n: Int, author: String, at: Long, thread: ThreadRef? = null) =
        CommunityMessage(hex(n), room, author, at, 9, "Nachricht $n", thread, isBroadcast = false, mentions = emptyList())

    private fun out(localId: String, at: Long, state: OutgoingState = OutgoingState.SENDING, eventId: String? = null, replyTo: ThreadRef? = null) =
        OutgoingMessage(localId, room, "Bin um 19 Uhr da.", emptyList(), at, eventId?.let { CommunityEvent(it, me, at, 9, emptyList(), "", "5a".repeat(64)) }, state, replyTo = replyTo)

    /** As on a screen whose list is drawn. */
    private fun sends() = InstantSends(me, ::dayOf) { clock }.also { it.onScreen(true) }

    private fun roomRows(messages: List<CommunityMessage>, outgoing: List<OutgoingMessage>, shownAs: Map<String, DeliveredAs> = emptyMap(), hidden: Set<String> = emptySet()) =
        buildTimeline(messages, emptyMap(), outgoing, me, null, emptySet(), emptySet(), hidden) { dayOf(it) }.ownRows(outgoing, shownAs, me)

    private val inRoom = { o: OutgoingMessage -> o.channelId == room && o.inRoomTimeline }

    /** Only messages sent from now on, for this screen, on their way: not those the state had, a resend or a thread's reply. */
    @Test
    fun takes_onlyNewMessagesOfTheScreen() {
        val sends = sends()
        val old = out("old", t0)
        sends.take(listOf(old), inRoom)
        val base = roomRows(listOf(msg(1, mira, t0 - 60)), listOf(old))
        assertSame(base, sends.rows(base))
        val reply = out("reply", t0 + 5, replyTo = ThreadRef(hex(1), hex(1)))
        val elsewhere = out("elsewhere", t0 + 6).copy(channelId = "other")
        sends.take(listOf(old.copy(state = OutgoingState.SENDING), reply, elsewhere), inRoom)
        assertSame(base, sends.rows(base))
        val new = out("new", t0 + 10)
        sends.take(listOf(old, reply, elsewhere, new), inRoom)
        assertEquals(base.map { it.key } + "new", sends.rows(base).map { it.key })
        assertTrue(sends.toFollow())
        assertFalse(sends.toFollow())
    }

    /**
     * The row added is the row the state will have: name and time unless the user's run goes
     * on, the day where a new one starts, the clock; the tick leaves the message before.
     */
    @Test
    fun theAddedRow_isTheRowTheStateWillHave() {
        val m = listOf(msg(1, mira, t0))
        val mine = msg(900, me, t0 + 30)
        val stored = out("local-1", t0 + 30, OutgoingState.SENT, eventId = hex(900))
        val cases = listOf(
            "after someone else" to Triple(m, emptyList<OutgoingMessage>(), t0 + 60),
            "the user's run goes on, the tick moves" to Triple(m + mine, emptyList(), t0 + 90),
            "after one still on its way, stored" to Triple(m, listOf(stored), t0 + 90),
            "after a break" to Triple(m + mine, emptyList(), t0 + 30 + GROUP_SECONDS + 1),
            "on a new day" to Triple(m + mine, emptyList(), (dayOf(t0) + 1) * 86_400 + 60),
        )
        for ((name, case) in cases) {
            val (messages, outgoing, at) = case
            val shownAs = mapOf(hex(900) to DeliveredAs("local-1", hex(900)))
            val sends = sends()
            sends.take(outgoing, inRoom)
            val new = out("new", at)
            sends.take(outgoing + new, inRoom)
            assertEquals(name, roomRows(messages, outgoing + new, shownAs), sends.rows(roomRows(messages, outgoing, shownAs)))
        }
        // After a hidden person's line.
        val sends = sends()
        sends.take(emptyList(), inRoom)
        sends.take(listOf(out("new", t0 + 60)), inRoom)
        assertEquals(roomRows(m, listOf(out("new", t0 + 60)), hidden = setOf(mira)), sends.rows(roomRows(m, emptyList(), hidden = setOf(mira))))
    }

    /** A thread: the first reply below the head has name and time, and no day of its own on the head's day. */
    @Test
    fun inAThread_asTheThreadsRows() {
        val root = msg(1, mira, t0)
        val ref = ThreadRef(root.id, root.id)
        val inThread = { o: OutgoingMessage -> o.inThread(root.id) }
        val sends = sends()
        sends.take(emptyList(), inThread)
        val reply = out("r", t0 + 60, replyTo = ref)
        sends.take(listOf(reply), inThread)
        val before = buildThreadTimeline(root, emptyList(), emptyList(), me, null, emptySet(), ::dayOf)
        assertEquals(buildThreadTimeline(root, emptyList(), listOf(reply), me, null, emptySet(), ::dayOf), sends.rows(before))
    }

    /** Once a drawn state has the row it is not added again; one that left the outbox undrawn goes after a while, not at once. */
    @Test
    fun leaves_whenTheStateHasIt() {
        val sends = sends()
        sends.take(emptyList(), inRoom)
        val new = out("new", t0 + 60)
        sends.take(listOf(new), inRoom)
        val base = roomRows(listOf(msg(1, mira, t0)), emptyList())
        val withIt = roomRows(listOf(msg(1, mira, t0)), listOf(new))
        sends.shown(base)
        assertEquals(withIt, sends.rows(base))
        sends.shown(withIt)
        assertSame(base, sends.rows(base))

        val gone = out("gone", t0 + 90)
        sends.take(listOf(gone), inRoom)
        sends.take(emptyList(), inRoom)
        assertEquals(base.map { it.key } + "gone", sends.rows(base).map { it.key })
        clock += 2_001
        sends.take(emptyList(), inRoom)
        assertSame(base, sends.rows(base))
    }

    /**
     * A key is one row's: a message the state has (keyed by its local id) is not added again, and
     * one the outbox let go and took back before it was drawn is added once. Before, it was
     * added once for each time it came.
     */
    @Test
    fun aKey_isOneRowsOnly() {
        val sends = sends()
        sends.take(emptyList(), inRoom)
        val new = out("new", t0 + 60)
        sends.take(listOf(new), inRoom)
        sends.take(emptyList(), inRoom)
        sends.take(listOf(new), inRoom)
        val base = roomRows(listOf(msg(1, mira, t0)), emptyList())
        assertEquals(base.map { it.key } + "new", sends.rows(base).map { it.key })
        val sent = new.copy(state = OutgoingState.SENT, event = CommunityEvent(hex(900), me, t0 + 60, 9, emptyList(), "", "5a".repeat(64)))
        val withIt = roomRows(listOf(msg(1, mira, t0), msg(900, me, t0 + 60)), listOf(sent))
        assertEquals(base.map { it.key } + "new", withIt.map { it.key })
        assertEquals(withIt.map { it.key }, sends.rows(withIt).map { it.key })
    }

    /**
     * Its list off the screen (another screen of the room on top, from a link or a search): what
     * is sent there is that screen's. Back on top, nothing of it is added or followed, and what
     * waited when the list left is gone (the state has it by then). Sent here again: taken.
     */
    @Test
    fun offTheScreen_takesNothing() {
        val sends = sends()
        sends.take(emptyList(), inRoom)
        val before = out("before", t0 + 30)
        sends.take(listOf(before), inRoom)
        sends.onScreen(false)
        val elsewhere = out("elsewhere", t0 + 60)
        sends.take(listOf(before, elsewhere), inRoom)
        sends.onScreen(true)
        val base = roomRows(listOf(msg(1, mira, t0)), emptyList())
        assertSame(base, sends.rows(base))
        assertFalse(sends.toFollow())
        val mine = out("mine", t0 + 90)
        sends.take(listOf(before, elsewhere, mine), inRoom)
        assertEquals(base.map { it.key } + "mine", sends.rows(base).map { it.key })
        assertTrue(sends.toFollow())
    }
}
