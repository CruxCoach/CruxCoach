package com.cruxcoach.android.communityclient

import com.cruxcoach.communityclient.CommunityEvent
import com.cruxcoach.communityclient.CommunityMessage
import com.cruxcoach.communityclient.ForumComment
import com.cruxcoach.communityclient.ForumView
import com.cruxcoach.communityclient.OutgoingMessage
import com.cruxcoach.communityclient.OutgoingState
import com.cruxcoach.communityclient.ReadStateBlob
import com.cruxcoach.communityclient.ThreadRef
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The thread screen's rows (head, "New" line, runs, hidden runs, broadcast chip) and its read mark. */
class CommunityThreadStateTest {
    private val room = "9b353519-f4fe-4757-aef4-bec6cc0ae54c"
    private val me = "b0".repeat(32)
    private val mira = "a1".repeat(32)
    private val jonas = "c2".repeat(32)
    private val tobi = "e4".repeat(32)
    private val day = 20_000L
    private val t0 = day * 86_400 + 36_000 // 10:00 UTC on day 20000
    private val root = hex(1)

    private fun hex(n: Int) = n.toString(16).padStart(64, '0')

    private fun head(at: Long = t0, author: String = mira) =
        CommunityMessage(root, room, author, at, 9, "head", thread = null, isBroadcast = false, mentions = emptyList())

    private fun reply(id: Int, author: String, at: Long, broadcast: Boolean = false, mentions: List<String> = emptyList()) =
        CommunityMessage(hex(id), room, author, at, 9, "r$id", thread = ThreadRef(root, root), isBroadcast = broadcast, mentions = mentions)

    private fun build(
        replies: List<CommunityMessage>,
        readMark: Long? = null,
        outgoing: List<OutgoingMessage> = emptyList(),
        hidden: Set<String> = emptySet(),
        rootMessage: CommunityMessage? = head(),
    ) = buildThreadTimeline(rootMessage, replies, outgoing, me, readMark, hidden) { it / 86_400 }

    /** The rows as the screen draws them: a day label and the "New" line show above their row. */
    private fun List<TimelineItem>.shape(): List<String> = flatMap {
        listOfNotNull(
            it.day?.let { d -> "day${d - day}" },
            "new".takeIf { _ -> it is TimelineItem.Message && it.newLine },
            when (it) {
                is TimelineItem.Head -> if (it.hidden) "H-hidden" else "H"
                is TimelineItem.Message -> (if (it.showHeader) "R" else "r") + it.message.content.removePrefix("r") +
                    (if (it.inThread && it.message.isBroadcast) "+room" else "") + (if (it.mentionsMe) "@" else "")
                is TimelineItem.Outgoing -> "O" + it.outgoing.text
                is TimelineItem.Hidden -> "hidden${it.count}"
                else -> "?"
            },
        )
    }

    @Test
    fun theHeadComesFirst_andTheFirstReplyOnItsDayCarriesNoDayLabel() {
        val rows = build(listOf(reply(2, jonas, t0 + 60), reply(3, jonas, t0 + 120), reply(4, mira, t0 + 86_400)))
        assertEquals(listOf("day0", "H", "R2", "r3", "day1", "R4"), rows.shape())
        assertTrue(rows.drop(1).all { (it as TimelineItem.Message).inThread })
    }

    @Test
    fun aRunEndsAfterFiveMinutes_andAtTheNewLine() {
        val replies = listOf(
            reply(2, jonas, t0 + 10), reply(3, jonas, t0 + 10 + GROUP_SECONDS), reply(4, jonas, t0 + 20 + 2 * GROUP_SECONDS),
            reply(5, me, t0 + 1_000), reply(6, mira, t0 + 1_100), reply(7, mira, t0 + 1_120),
        )
        // Read up to Jonas' second reply: the line goes above his third, not above the user's own reply.
        assertEquals(listOf("day0", "H", "R2", "r3", "new", "R4", "R5", "R6", "r7"), build(replies, readMark = t0 + 10 + GROUP_SECONDS).shape())
        // Own replies never carry the line.
        assertEquals(listOf("day0", "H", "R5"), build(listOf(reply(5, me, t0 + 1_000)), readMark = t0).shape())
    }

    @Test
    fun broadcastReplies_carryAlsoInRoom_mentionsAndHiddenRuns() {
        val replies = listOf(
            reply(2, jonas, t0 + 10, broadcast = true), reply(3, tobi, t0 + 20), reply(4, tobi, t0 + 30),
            reply(5, mira, t0 + 40, mentions = listOf(me)),
        )
        assertEquals(listOf("day0", "H", "R2+room", "hidden2", "R5@"), build(replies, hidden = setOf(tobi)).shape())
        // A hidden person's head is one quiet line; the user is never hidden.
        assertEquals(listOf("day0", "H-hidden"), build(emptyList(), rootMessage = head(author = tobi), hidden = setOf(tobi)).shape())
        assertEquals(listOf("day0", "H"), build(emptyList(), rootMessage = head(author = me), hidden = setOf(me)).shape())
    }

    @Test
    fun ownRepliesOnTheirWay_followAtTheEnd_untilTheThreadShowsThem() {
        val event = CommunityEvent(hex(9), me, t0 + 50, 9, listOf(listOf("h", room)), "x", "5a".repeat(64))
        val shown = reply(9, me, t0 + 50)
        val outgoing = listOf(
            OutgoingMessage("local-1", room, "pending", emptyList(), t0 + 50, event, replyTo = ThreadRef(root, root)),
            OutgoingMessage("local-2", room, "failed", emptyList(), t0 + 60, null, OutgoingState.FAILED, "rate-limited: slow down", replyTo = ThreadRef(root, root)),
        )
        assertEquals(listOf("day0", "H", "R2", "Opending", "Ofailed"), build(listOf(reply(2, jonas, t0 + 10)), outgoing = outgoing).shape())
        assertEquals(listOf("day0", "H", "R2", "R9", "Ofailed"), build(listOf(reply(2, jonas, t0 + 10), shown), outgoing = outgoing).shape())
    }

    @Test
    fun withoutItsHead_theThreadShowsTheReplies() {
        assertEquals(listOf("day0", "R2"), build(listOf(reply(2, jonas, t0 + 10)), rootMessage = null).shape())
    }

    @Test
    fun theOpenMark_isTheNewestOfRoomThreadAndOldAppMarks_andTheFloor() {
        val now = t0 + 86_400
        val floor = ReadStateBlob.floor(now)
        assertEquals(floor, openThreadMark(emptyMap(), room, root, now))
        val marks = mapOf(room to floor + 10, ReadStateBlob.threadKey(root) to floor + 30, ReadStateBlob.legacyThreadActivityKey(root) to floor + 20, "other" to floor + 99)
        assertEquals(floor + 30, openThreadMark(marks, room, root, now))
        assertEquals(floor + 40, openThreadMark(marks + (room to floor + 40), room, root, now))
    }

    @Test
    fun theThreadMark_neverPassesWhatWasReached() {
        val event = CommunityEvent(hex(9), me, t0 + 500, 9, listOf(listOf("h", room)), "x", "5a".repeat(64))
        val rows = build(
            listOf(reply(2, jonas, t0 + 10), reply(3, mira, t0 + 20), reply(4, tobi, t0 + 30)),
            outgoing = listOf(OutgoingMessage("local-1", room, "mine", emptyList(), t0 + 500, event, replyTo = ThreadRef(root, root))),
            hidden = setOf(tobi),
        )
        // Rows: head, 2, 3, hidden 4, own on its way.
        assertEquals(t0 + 10, threadMarkTarget(rows, lastShown = 1, readUpTo = t0))
        assertEquals(t0 + 20, threadMarkTarget(rows, lastShown = 2, readUpTo = t0))
        assertEquals("a hidden run counts as reached", t0 + 30, threadMarkTarget(rows, lastShown = 3, readUpTo = t0))
        assertEquals("an own reply on its way has no time yet", t0 + 30, threadMarkTarget(rows, lastShown = 4, readUpTo = t0))
        assertNull("not past what is read already", threadMarkTarget(rows, lastShown = 2, readUpTo = t0 + 20))
        assertNull("the head alone moves nothing", threadMarkTarget(rows, lastShown = 0, readUpTo = t0))
    }

    @Test
    fun aTopicOpenedFromItsCard_keepsItsNewLine_thoughTheListMovedTheRoomMarkPastItsComments() {
        val open = t0 - 3_600 // the forum's mark when the list opened: 09:00
        val now = t0 + 1_300
        val comments = listOf(reply(2, jonas, t0 - 7_200), reply(3, me, t0 + 30), reply(4, mira, t0 + 60), reply(5, tobi, t0 + 120), reply(6, mira, t0 + 1_200))
        val view = ForumView(
            posts = listOf(head(at = t0 - 86_400)),
            comments = mapOf(root to comments.map { ForumComment(it.id, it.author, it.createdAt) }),
            loading = false,
        )
        val marks = mapOf(room to open)
        val card = forumCards(view, ForumSort.ACTIVE, me, emptySet(), marks, open).single()
        assertTrue("the card has its dot", card.unread)
        // The card was on screen: the list moves the room mark through its newest comment.
        val moved = marks + (room to forumReadMark(listOf(card), mapOf(root to card.activityAt), open)!!)
        assertEquals(t0 + 1_200, moved[room])
        // The room mark alone would leave the topic without its "New" line and open it at the end.
        val plain = build(comments, readMark = openThreadMark(moved, room, root, now))
        assertTrue(plain.none { it is TimelineItem.Message && it.newLine })
        assertEquals(plain.lastIndex, initialIndex(plain, focus = null))
        // Opened from the card, it counts from the mark the dot used: the line is above Mira's first new comment.
        val handed = topicCommentMark(root, moved, open)
        val rows = build(comments, readMark = openTopicMark(moved, root, handed, now))
        val line = rows.indexOfFirst { it is TimelineItem.Message && it.newLine }
        assertEquals(hex(4), (rows[line] as TimelineItem.Message).message.id)
        assertEquals(line, initialIndex(rows, focus = null))
        assertEquals(3, newerCount(rows, lastVisible = 0, me = me, readUpTo = open))
        // The topic's own marks still count.
        assertEquals(t0 + 60, openTopicMark(moved + (ReadStateBlob.threadKey(root) to t0 + 60), root, handed, now))
    }

    @Test
    fun theDownArrow_countsUnreadRepliesByOthersBelow() {
        val rows = build(listOf(reply(2, jonas, t0 + 10), reply(3, me, t0 + 20), reply(4, mira, t0 + 30), reply(5, mira, t0 + 40)), readMark = t0 + 10)
        assertEquals(2, newerCount(rows, lastVisible = 1, me = me, readUpTo = t0 + 10))
        assertEquals(0, newerCount(rows, lastVisible = 1, me = me, readUpTo = t0 + 40))
    }
}
