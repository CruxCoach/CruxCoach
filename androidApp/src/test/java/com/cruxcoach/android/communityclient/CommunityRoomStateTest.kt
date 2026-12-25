package com.cruxcoach.android.communityclient

import com.cruxcoach.communityclient.ChannelMember
import com.cruxcoach.communityclient.ChannelType
import com.cruxcoach.communityclient.CommunityChannel
import com.cruxcoach.communityclient.CommunityEvent
import com.cruxcoach.communityclient.CommunityMessage
import com.cruxcoach.communityclient.CommunityProfile
import com.cruxcoach.communityclient.OutgoingMessage
import com.cruxcoach.communityclient.OutgoingState
import com.cruxcoach.communityclient.RoomListItem
import com.cruxcoach.communityclient.SystemNotice
import com.cruxcoach.communityclient.ThreadSummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CommunityRoomStateTest {
    private val room = "9b353519-f4fe-4757-aef4-bec6cc0ae54c"
    private val me = "b0".repeat(32)
    private val mira = "a1".repeat(32)
    private val jonas = "c2".repeat(32)
    private val bot = "d3".repeat(32)
    private val day = 20_000L
    private val t0 = day * 86_400 + 36_000 // 10:00 UTC on day 20000

    private fun msg(id: Int, author: String, at: Long, mentions: List<String> = emptyList()) =
        CommunityMessage(hex(id), room, author, at, 9, "m$id", thread = null, isBroadcast = false, mentions = mentions)

    private fun joined(id: Int, at: Long, who: String, by: String = who) = CommunityMessage(
        hex(id), room, "aa".repeat(32), at, 40099, "{}", thread = null, isBroadcast = false, mentions = emptyList(),
        notice = SystemNotice(SystemNotice.Type.MEMBER_JOINED, by, who, null),
    )

    private fun hex(n: Int) = n.toString(16).padStart(64, '0')

    private fun build(
        messages: List<CommunityMessage>,
        outgoing: List<OutgoingMessage> = emptyList(),
        readMark: Long? = null,
        quiet: Set<String> = emptySet(),
        expanded: Set<String> = emptySet(),
        threads: Map<String, ThreadSummary> = emptyMap(),
        hidden: Set<String> = emptySet(),
    ) = buildTimeline(messages, threads, outgoing, me, readMark, quiet, expanded, hidden) { it / 86_400 }

    /** The rows as the screen draws them: a day label and the "New" line show above their row. */
    private fun List<TimelineItem>.shape(): List<String> = flatMap {
        listOfNotNull(
            it.day?.let { d -> "day${d - day}" },
            "new".takeIf { _ -> it is TimelineItem.Message && it.newLine },
            when (it) {
                is TimelineItem.Message -> (if (it.showHeader) "M" else "m") + it.message.content.removePrefix("m")
                is TimelineItem.Notice -> if (it.grouped) "n" else "N"
                is TimelineItem.Joins -> "joins${it.count}" + if (it.expanded) "+" else ""
                is TimelineItem.Outgoing -> (if (it.showHeader) "O" else "o") + it.outgoing.text
                is TimelineItem.Hidden -> "hidden${it.count}" + (it.thread?.let { t -> "+${t.replyCount}" } ?: "")
                is TimelineItem.Head -> "H" + it.message.content.removePrefix("m")
            },
        )
    }

    private fun List<TimelineItem>.hasNewLine() = any { it is TimelineItem.Message && it.newLine }

    @Test
    fun aHiddenPersonsRuns_foldIntoOneLineEach_andNeverCarryTheNewLine() {
        val messages = listOf(
            msg(1, mira, t0), msg(2, jonas, t0 + 10), msg(3, jonas, t0 + 20), msg(4, mira, t0 + 30), msg(5, jonas, t0 + 40), msg(6, me, t0 + 50),
        )
        val items = build(messages, readMark = t0 + 5, hidden = setOf(jonas))
        // Jonas wrote first after the mark, but the line waits for Mira; Mira's rows after a hidden line start a new run.
        assertEquals(listOf("day0", "M1", "hidden2", "new", "M4", "hidden1", "M6"), items.shape())
        assertEquals(TimelineItem.Hidden(jonas, hex(3), 2, t0 + 20), items[1])
        assertEquals("keyed by the run's newest message", "hidden-${hex(3)}", items[1].key)
        assertEquals("hidden people never count as newer", 1, newerCount(items, lastVisible = 1, me = me, readUpTo = t0 + 5))
        assertEquals("reading past a hidden line reads it", t0 + 40, newestReached(items, lastVisible = 3))
        val overNight = build(listOf(msg(7, jonas, t0), msg(8, jonas, t0 + 86_400)), hidden = setOf(jonas))
        assertEquals("a new day starts a new line, with its date", listOf("day0", "hidden1", "day1", "hidden1"), overNight.shape())
        assertEquals("the user is never hidden", build(messages.take(1) + msg(6, me, t0 + 50)).shape(), build(messages.take(1) + msg(6, me, t0 + 50), hidden = setOf(me)).shape())
        assertEquals("without anyone hidden nothing changes", listOf("day0", "M1", "M2", "m3", "M4", "M5", "M6"), build(messages).shape())
    }

    @Test
    fun aHiddenHeadWithReplies_endsItsRun_andKeepsTheThreadChip() {
        val thread = ThreadSummary(hex(2), 3, 3, t0 + 90, listOf(mira, me))
        val messages = listOf(msg(1, jonas, t0), msg(2, jonas, t0 + 10), msg(3, jonas, t0 + 20), msg(4, mira, t0 + 30))
        val items = build(messages, threads = mapOf(hex(2) to thread), hidden = setOf(jonas))
        // The thread (maybe the user's own conversation) stays one tap away; Jonas's next message starts a new line.
        assertEquals(listOf("day0", "hidden2+3", "hidden1", "M4"), items.shape())
        assertEquals(thread, (items[0] as TimelineItem.Hidden).thread)
        val empty = ThreadSummary(hex(2), 0, 0, null, emptyList())
        assertEquals("a thread without replies changes nothing", listOf("day0", "hidden3", "M4"), build(messages, threads = mapOf(hex(2) to empty), hidden = setOf(jonas)).shape())
    }

    @Test
    fun anOlderPageEndingWithTheSameHiddenPerson_keepsTheFirstRowsKey() {
        val page = listOf(msg(5, jonas, t0 + 50), msg(6, jonas, t0 + 60), msg(7, mira, t0 + 70))
        val before = build(page, hidden = setOf(jonas))
        val older = listOf(msg(1, mira, t0), msg(2, jonas, t0 + 10), msg(3, jonas, t0 + 20))
        val after = build(older + page, hidden = setOf(jonas))
        // The run grows at its old end; the list keeps its place by the same key.
        assertEquals(listOf("day0", "M1", "hidden4", "M7"), after.shape())
        assertEquals(before.first().key, after[1].key)
    }

    @Test
    fun daySeparators_betweenYesterdayAndToday() {
        val items = build(listOf(msg(1, mira, t0 - 86_400), msg(2, mira, t0)))
        assertEquals(listOf("day-1", "M1", "day0", "M2"), items.shape())
    }

    @Test
    fun runsOfOneAuthor_shareOneHeader_withinFiveMinutes() {
        val items = build(
            listOf(
                msg(1, mira, t0), msg(2, mira, t0 + 60), msg(3, mira, t0 + 60 + GROUP_SECONDS),
                msg(4, mira, t0 + 60 + GROUP_SECONDS + 301), msg(5, jonas, t0 + 1_000), msg(6, mira, t0 + 1_010),
            ),
        )
        assertEquals(listOf("day0", "M1", "m2", "m3", "M4", "M5", "M6"), items.shape())
    }

    @Test
    fun newLine_aboveTheFirstMessageByOthersAfterTheMark() {
        val messages = listOf(msg(1, mira, t0), msg(2, me, t0 + 10), msg(3, mira, t0 + 20), msg(4, jonas, t0 + 30))
        assertEquals(listOf("day0", "M1", "M2", "new", "M3", "M4"), build(messages, readMark = t0 + 5).shape())
        assertFalse(build(messages, readMark = t0 + 30).hasNewLine())
        assertFalse(build(messages, readMark = null).hasNewLine())
        assertEquals("the line starts a new run", listOf("day0", "M1", "new", "M3"), build(listOf(msg(1, mira, t0), msg(3, mira, t0 + 20)), readMark = t0).shape())
    }

    @Test
    fun anOlderPageOfTheSameDay_keepsEveryRowAMessage_andTheirKeys() {
        val page = listOf(msg(3, mira, t0 + 600), msg(4, jonas, t0 + 700))
        val before = build(page, readMark = t0 + 650)
        val after = build(listOf(msg(1, jonas, t0), msg(2, mira, t0 + 60)) + page, readMark = t0 + 650)
        // No row without content: the list keeps its place by a message, not by a date above it.
        assertEquals(listOf(hex(3), hex(4)), before.map { it.key })
        assertEquals(listOf(hex(1), hex(2), hex(3), hex(4)), after.map { it.key })
        assertEquals("the date moves to the new first row", listOf(day, null, null, null), after.map { it.day })
        assertEquals(listOf("day0", "M1", "M2", "M3", "new", "M4"), after.shape())
    }

    @Test
    fun thirtyJoins_foldIntoOneRow_andUnfold() {
        val joins = (0 until 30).map { joined(100 + it, t0 + 10 + it, "%064x".format(1000 + it)) }
        val messages = listOf(msg(1, mira, t0)) + joins + listOf(msg(2, mira, t0 + 100))
        assertEquals(listOf("day0", "M1", "joins30", "M2"), build(messages).shape())
        // A run is known by its newest join.
        val open = build(messages, expanded = setOf(hex(129)))
        assertEquals(listOf("day0", "M1", "joins30+") + List(30) { "n" } + "M2", open.shape())
        val single = build(listOf(msg(1, mira, t0), joins[0], msg(2, mira, t0 + 100)))
        assertEquals(listOf("day0", "M1", "N", "M2"), single.shape())
    }

    @Test
    fun anOlderPageEndingInJoins_keepsTheFirstRowsKey_andItsUnfolding() {
        val older = listOf(msg(1, mira, t0), joined(11, t0 + 100, "%064x".format(1)), joined(12, t0 + 200, "%064x".format(2)))
        // The loaded timeline starts with a run of two joins.
        val run = listOf(joined(13, t0 + 300, "%064x".format(3)), joined(14, t0 + 301, "%064x".format(4)), msg(5, jonas, t0 + 400))
        val before = build(run, expanded = setOf(hex(14)))
        val after = build(older + run, expanded = setOf(hex(14)))
        assertEquals(joinsKey(hex(14)), before.first().key)
        val grown = after.single { it.key == joinsKey(hex(14)) } as TimelineItem.Joins
        assertEquals(4, grown.count)
        assertTrue("still unfolded", grown.expanded)
        // A single join keeps its key when it becomes a run.
        val single = listOf(joined(13, t0 + 300, "%064x".format(3)), msg(5, jonas, t0 + 400))
        assertEquals(joinsKey(hex(13)), build(single).first().key)
        assertEquals(joinsKey(hex(13)), (build(older + single).single { it is TimelineItem.Joins } as TimelineItem.Joins).let { joinsKey(it.id) })
    }

    @Test
    fun moreThanAPageUnread_loadsOlderPagesBeforePlacing_thenOpensAtTheFirstUnread() {
        val all = (0 until 150).map { msg(1_000 + it, mira, t0 + it * 60L) }
        val mark = all[40].createdAt
        fun loaded(pages: Int) = all.takeLast(50 * pages)
        assertTrue("only unread rows in", needsOlderBeforePlacing(loaded(1), mark, hasMore = true))
        assertTrue(needsOlderBeforePlacing(loaded(2), mark, hasMore = true))
        assertFalse("the row at the mark is in", needsOlderBeforePlacing(loaded(3), mark, hasMore = false))
        assertFalse("nothing older", needsOlderBeforePlacing(loaded(1), mark, hasMore = false))
        val items = build(loaded(3), readMark = placedReadMark(loaded(3), mark))
        assertEquals("opens at the first unread message", all[41].id, items[initialIndex(items, focus = null)].key)

        // A room read long ago: placed after four pages, at the oldest loaded row, and the line stays there.
        val long = (0 until 260).map { msg(2_000 + it, mira, t0 + it * 60L) }
        val capped = long.takeLast(200)
        assertFalse("the cap", needsOlderBeforePlacing(capped, t0 - 1, hasMore = true))
        val placed = placedReadMark(capped, t0 - 1)
        val first = build(capped, readMark = placed)
        assertEquals(long[60].id, first[initialIndex(first, null)].key)
        val moreLater = build(long.takeLast(250), readMark = placed)
        assertEquals("an older page later does not move the line", long[60].id, moreLater[initialIndex(moreLater, null)].key)
    }

    @Test
    fun joinRuns_endAtAMessageAndAtANewDay() {
        val messages = listOf(
            joined(10, t0, mira), joined(11, t0 + 1, jonas), msg(1, mira, t0 + 2), joined(12, t0 + 3, "%064x".format(7)),
            joined(13, t0 + 86_400, "%064x".format(8)), joined(14, t0 + 86_401, "%064x".format(9)),
        )
        assertEquals(listOf("day0", "joins2", "M1", "N", "day1", "joins2"), build(messages).shape())
    }

    @Test
    fun ownJoins_andBotJoins_stayQuiet_butBeingAddedShows() {
        val messages = listOf(joined(10, t0, me), joined(11, t0 + 1, bot), joined(12, t0 + 2, me, by = mira), msg(1, mira, t0 + 3))
        val quiet = quietJoiners("general", listOf(ChannelMember(bot, "bot"), ChannelMember(mira, "member")), emptyMap())
        assertEquals(setOf(bot), quiet)
        assertEquals(listOf("day0", "N", "M1"), build(messages, quiet = quiet).shape())
        val added = build(messages, quiet = quiet).filterIsInstance<TimelineItem.Notice>().single()
        assertEquals(mira, added.message.notice?.actor)
    }

    @Test
    fun botJoins_showInWelcomeEveryone_andAgentsCountAsBots() {
        val agent = CommunityProfile(jonas, "Helper", null, null, 1, isAgent = true)
        assertEquals(setOf(bot, jonas), quietJoiners("general", listOf(ChannelMember(bot, "bot")), mapOf(jonas to agent)))
        assertTrue(quietJoiners(WELCOME_ROOM, listOf(ChannelMember(bot, "bot")), mapOf(jonas to agent)).isEmpty())
    }

    @Test
    fun mentionsAndThreads_ride_onTheMessage() {
        val summary = ThreadSummary(hex(1), 3, 3, t0 + 50, listOf(jonas))
        val items = build(listOf(msg(1, mira, t0, mentions = listOf(me)), msg(2, me, t0 + 1, mentions = listOf(me))), threads = mapOf(hex(1) to summary))
        val (first, second) = items.filterIsInstance<TimelineItem.Message>()
        assertTrue(first.mentionsMe)
        assertEquals(summary, first.thread)
        assertFalse("naming yourself is no mention", second.mentionsMe)
    }

    private fun event(id: String, at: Long) = CommunityEvent(id, me, at, 9, listOf(listOf("h", room)), "x", "5a".repeat(64))

    @Test
    fun ownMessages_followTheTimeline_untilTheRelayShowsThem() {
        val sent = OutgoingMessage("local-1", room, "sent", emptyList(), t0 + 20, event(hex(9), t0 + 20), OutgoingState.SENT)
        val pending = OutgoingMessage("local-2", room, "pending", emptyList(), t0 + 30, event(hex(8), t0 + 30))
        val failed = OutgoingMessage("local-3", room, "failed", emptyList(), t0 + 40, event(hex(7), t0 + 40), OutgoingState.FAILED, "rate-limited: x")
        val before = build(listOf(msg(1, me, t0)), outgoing = listOf(failed, pending, sent))
        assertEquals(listOf("day0", "M1", "osent", "opending", "ofailed"), before.shape())
        val live = msg(9, me, t0 + 20).copy(id = hex(9))
        val after = build(listOf(msg(1, me, t0), live), outgoing = listOf(failed, pending, sent))
        assertEquals("the live message replaces the sent one", listOf("day0", "M1", "m9", "opending", "ofailed"), after.shape())
        val alone = build(listOf(msg(1, mira, t0)), outgoing = listOf(pending))
        assertEquals("after someone else, a new header", listOf("day0", "M1", "Opending"), alone.shape())
    }

    @Test
    fun scrollHelpers() {
        val items = build(listOf(msg(1, mira, t0), msg(2, jonas, t0 + 10), msg(3, me, t0 + 20), msg(4, mira, t0 + 30)), readMark = t0 + 5)
        // M1 (with the day), M2 (with the "New" line), M3, M4
        assertEquals("the first unread row, the line above it", 1, initialIndex(items, focus = null))
        assertEquals(2, initialIndex(items, focus = hex(3)))
        assertEquals(1, initialIndex(items, focus = "gone"))
        assertEquals(0, initialIndex(build(listOf(msg(1, mira, t0))), null))
        assertEquals("M4 below; M3 is mine", 1, newerCount(items, lastVisible = 1, me = me, readUpTo = t0 + 5))
        assertEquals(0, newerCount(items, lastVisible = 3, me = me, readUpTo = t0 + 5))
        assertEquals(t0 + 10, newestReached(items, lastVisible = 1))
        assertEquals(t0, newestReached(items, lastVisible = 0))
        assertNull(newestReached(items, lastVisible = -1))
    }

    @Test
    fun toNewest_countsOnlyWhatWasNotRead() {
        val read = build(listOf(msg(1, mira, t0), msg(2, jonas, t0 + 10), msg(3, mira, t0 + 20), msg(4, jonas, t0 + 30)))
        assertEquals("read to the end, scrolled up: nothing new", 0, newerCount(read, lastVisible = 0, me = me, readUpTo = t0 + 30))
        val more = build(listOf(msg(1, mira, t0), msg(2, jonas, t0 + 10), msg(3, mira, t0 + 20), msg(4, jonas, t0 + 30), msg(5, mira, t0 + 90)))
        assertEquals("a new message while scrolled up", 1, newerCount(more, lastVisible = 0, me = me, readUpTo = t0 + 30))
    }

    @Test
    fun openReadMark_takesTheNewestMark_andTheFloor() {
        val now = 2_000_000_000L
        assertEquals(now - 30 * 86_400, openReadMark(emptyMap(), room, now))
        assertEquals(now - 10, openReadMark(mapOf(room to now - 10, "activity:$room" to now - 99), room, now))
        assertEquals(now - 5, openReadMark(mapOf(room to now - 10, "activity:$room" to now - 5), room, now))
    }

    private fun channel(joinRole: String? = "member", ttl: Long? = null, deadline: Long? = null) = CommunityChannel(
        id = room, name = "allgemein", type = ChannelType.STREAM, about = "Rund ums Bouldern", topic = null, isPrivate = false,
        isHidden = false, isArchived = false, joinRole = joinRole, labels = emptyList(), creator = null, createdAt = null,
        revisionAt = 1, ttlSeconds = ttl, ttlDeadline = deadline,
    )

    @Test
    fun header_readOnly_members_timer() {
        val members = listOf(ChannelMember(mira, "owner"), ChannelMember(me, "guest"))
        val guest = roomHeader(RoomListItem(channel(), isMember = true, lastActivityAt = null, myRole = "guest"), members, "# Hi", 0)
        assertTrue(guest.readOnly)
        assertEquals(2, guest.members)
        assertEquals("# Hi", guest.canvas)
        assertEquals("Rund ums Bouldern", guest.about)
        assertFalse(roomHeader(RoomListItem(channel(), true, null, "member"), members, null, 0).readOnly)
        assertTrue("an announce room before joining", roomHeader(RoomListItem(channel("guest"), false, null), null, null, 0).readOnly)
        assertFalse("join to write", roomHeader(RoomListItem(channel(), false, null), null, null, 0).readOnly)
        assertNull(roomHeader(RoomListItem(channel(), true, null), emptyList(), null, 0).members)
        assertEquals("the stored deadline is the later one", RoomTimer(3_600, untilDeadline = true), roomTimer(channel(ttl = 3_600, deadline = 10_000), now = 6_400, newestActivity = 5_000))
        assertEquals(RoomTimer(86_400, untilDeadline = false), roomTimer(channel(ttl = 86_400), now = 0, newestActivity = null))
        assertNull(roomTimer(channel(), now = 0, newestActivity = 0))
        assertNull("no TTL: no timer", roomTimer(channel(deadline = 10), now = 50, newestActivity = 40))
    }

    @Test
    fun timer_countsFromTheNewestMessage_whenTheStoredDeadlineIsBehind() {
        val day = 86_400L
        // The stored deadline passed long ago, but a message came an hour ago: a day after it, less one hour.
        val stale = channel(ttl = day, deadline = 1_000)
        assertEquals(RoomTimer(day - 3_600, untilDeadline = true), roomTimer(stale, now = 10 * day, newestActivity = 10 * day - 3_600))
        // Neither the deadline nor the newest message is ahead: the TTL, never "1 min".
        assertEquals(RoomTimer(day, untilDeadline = false), roomTimer(stale, now = 10 * day, newestActivity = 8 * day))
        assertEquals(RoomTimer(day, untilDeadline = false), roomTimer(stale, now = 10 * day, newestActivity = null))
        val room = RoomListItem(stale, isMember = true, lastActivityAt = null)
        assertEquals(RoomTimer(day - 60, untilDeadline = true), roomHeader(room, null, null, 10 * day, newestActivity = 10 * day - 60).timer)
        assertEquals(RoomTimer(day, untilDeadline = false), roomHeader(room, null, null, 10 * day).timer)
    }

    @Test
    fun timer_countsFromAThreadReply_newerThanTheTopLevelMessages() {
        val day = 86_400L
        val now = 10 * day
        val top = msg(1, mira, now - 22 * 3_600)
        val threads = mapOf(top.id to ThreadSummary(top.id, 4, 4, now - 3_600, listOf(jonas)))
        val activity = newestActivity(listOf(top), threads)
        assertEquals(now - 3_600, activity)
        assertEquals(RoomTimer(23 * 3_600, untilDeadline = true), roomTimer(channel(ttl = day, deadline = 1_000), now, activity))
        assertEquals(top.createdAt, newestActivity(listOf(top), emptyMap()))
        assertNull(newestActivity(emptyList(), emptyMap()))
    }
}
