package com.cruxcoach.android.communityclient

import com.cruxcoach.communityclient.CommunityMessage
import com.cruxcoach.communityclient.ForumComment
import com.cruxcoach.communityclient.ForumView
import com.cruxcoach.communityclient.OutgoingMessage
import com.cruxcoach.communityclient.OutgoingState
import com.cruxcoach.communityclient.ReadStateBlob
import com.cruxcoach.communityclient.ThreadRef
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The forum's topic cards: both orders, unread dots, hidden people, the room mark, paging and the new-topic text. */
class CommunityForumStateTest {
    private val forum = "1f2e3d4c-0000-4000-8000-000000000001"
    private val me = "b0".repeat(32)
    private val mira = "a1".repeat(32)
    private val jonas = "c2".repeat(32)
    private val tobi = "e4".repeat(32)
    private val t0 = 1_800_000_000L

    private fun hex(n: Int) = n.toString(16).padStart(64, '0')

    private fun topic(id: Int, author: String, at: Long, text: String = "Topic $id\n\nbody") =
        CommunityMessage(hex(id), forum, author, at, 45001, text, thread = null, isBroadcast = false, mentions = emptyList())

    private fun comment(id: Int, author: String, at: Long) = ForumComment(hex(id), author, at)

    /** 1: old, fresh comment by Mira; 2: newest topic, none; 3: own, own comment; 4: Tobi's, comments by Jonas. */
    private val view = ForumView(
        posts = listOf(topic(2, jonas, t0 + 500), topic(3, me, t0 + 300), topic(4, tobi, t0 + 200), topic(1, mira, t0 + 100)),
        comments = mapOf(
            hex(1) to listOf(comment(11, jonas, t0 + 150), comment(12, mira, t0 + 900)),
            hex(3) to listOf(comment(31, me, t0 + 950)),
            hex(4) to listOf(comment(41, jonas, t0 + 210), comment(42, tobi, t0 + 990)),
        ),
        loading = false,
    )

    private fun cards(
        sort: ForumSort = ForumSort.ACTIVE,
        hidden: Set<String> = emptySet(),
        marks: Map<String, Long> = emptyMap(),
        openMark: Long? = t0 + 400,
        seenUpTo: Map<String, Long> = emptyMap(),
        view: ForumView = this.view,
    ) = forumCards(view, sort, me, hidden, marks, openMark, seenUpTo)

    private fun List<TopicCard>.ids() = map { it.id.trimStart('0') }

    @Test
    fun active_ordersByNewestActivity_new_byNewestTopic() {
        assertEquals(listOf("4", "3", "1", "2"), cards().ids())
        assertEquals(listOf("2", "3", "4", "1"), cards(ForumSort.NEW).ids())
        val first = cards().first()
        assertEquals(2, first.comments)
        assertEquals(t0 + 990, first.lastCommentAt)
        assertEquals("Topic 4", first.title)
    }

    @Test
    fun hiddenPeople_quietTheirTopics_andTheirCommentsNeitherDateNorLightACard() {
        val hidden = cards(hidden = setOf(tobi))
        // Tobi's own comment no longer dates his topic: Jonas' comment does.
        assertEquals(listOf("3", "1", "2", "4"), hidden.ids())
        val tobis = hidden.single { it.id == hex(4) }
        assertTrue(tobis.hidden)
        assertFalse("a hidden person's topic carries no dot", tobis.unread)
        assertEquals("the count stays", 2, tobis.comments)
        assertEquals(t0 + 210, tobis.lastCommentAt)
        // Comments of a hidden person on someone else's topic light nothing.
        val onMira = ForumView(posts = listOf(topic(1, mira, t0)), comments = mapOf(hex(1) to listOf(comment(11, tobi, t0 + 900))), loading = false)
        assertFalse(forumCards(onMira, ForumSort.ACTIVE, me, setOf(tobi), emptyMap(), t0 + 400).single().unread)
        // The user is never hidden.
        assertFalse(forumCards(view, ForumSort.ACTIVE, me, setOf(me), emptyMap(), t0 + 400).single { it.id == hex(3) }.hidden)
    }

    @Test
    fun unreadDots_newTopicsAndCommentsByOthers_pastTheTopicsMark() {
        val byId = cards().associateBy { it.id.trimStart('0') }
        assertTrue("Mira's fresh comment", byId.getValue("1").unread)
        assertTrue("Jonas' topic is newer than the mark", byId.getValue("2").unread)
        assertFalse("only the user's own comment", byId.getValue("3").unread)
        assertTrue("Tobi's comment", byId.getValue("4").unread)
        // The thread's mark reads the comments, also the old apps' catch-up mark.
        val read = cards(marks = mapOf(ReadStateBlob.threadKey(hex(1)) to t0 + 900, ReadStateBlob.legacyThreadActivityKey(hex(4)) to t0 + 990))
            .associateBy { it.id.trimStart('0') }
        assertFalse(read.getValue("1").unread)
        assertFalse(read.getValue("4").unread)
        // A topic opened on this visit is read as far as it showed then.
        assertFalse(cards(seenUpTo = mapOf(hex(2) to t0 + 500)).single { it.id == hex(2) }.unread)
        // Until the list opened, no dots.
        assertTrue(cards(openMark = null).none { it.unread })
    }

    @Test
    fun theRoomMark_followsTheSeenCards_butNotPastAnUnseenNewerOne() {
        val list = cards()
        fun seen(vararg ids: Int) = ids.associate { n -> hex(n) to list.single { it.id == hex(n) }.activityAt }
        // Only Tobi's card seen: the mark stays below the unseen cards with activity by others after the open mark.
        assertEquals(t0 + 499, forumReadMark(list, seen(4), openMark = t0 + 400))
        assertEquals(t0 + 899, forumReadMark(list, seen(4, 2), openMark = t0 + 400))
        // The user's own topic and comment hold nothing back.
        assertEquals(t0 + 990, forumReadMark(list, seen(4, 2, 1), openMark = t0 + 400))
        assertEquals(t0 + 990, forumReadMark(list, seen(1, 2, 3, 4), openMark = t0 + 400))
        assertNull("nothing seen", forumReadMark(list, emptyMap(), openMark = t0 + 400))
        assertNull("not past the open mark", forumReadMark(list, seen(2), openMark = t0 + 980))
    }

    private fun at(hours: Int, minutes: Int) = t0 + hours * 3_600L + minutes * 60L

    private fun active(view: ForumView, open: Long) = forumCards(view, ForumSort.ACTIVE, me, emptySet(), emptyMap(), open)

    @Test
    fun theRoomMark_holdsBelowNewActivityByOthersOnASeenCard_andOnAnUnseenOne() {
        val open = at(9, 0)
        // A and B were on screen with Mira's 10:30 and 09:20.
        val before = ForumView(
            posts = listOf(topic(1, jonas, at(8, 0)), topic(2, tobi, at(8, 30))),
            comments = mapOf(hex(1) to listOf(comment(11, mira, at(10, 30))), hex(2) to listOf(comment(21, mira, at(9, 20)))),
            loading = false,
        )
        val seen = active(before, open).associate { it.id to it.activityAt }
        assertEquals(at(10, 30), forumReadMark(active(before, open), seen, open))
        // Jonas comments on B at 10:05, which B moves up for: the mark stays just below it.
        fun onB(author: String) = before.copy(comments = before.comments + (hex(2) to listOf(comment(21, mira, at(9, 20)), comment(22, author, at(10, 5)))))
        assertEquals(at(10, 5) - 1, forumReadMark(active(onB(jonas), open), seen, open))
        // The user's own comment holds nothing.
        assertEquals(at(10, 30), forumReadMark(active(onB(me), open), seen, open))

        // S (Mira's 09:40) on screen, U cut off below with comments at 09:10 and 09:50: not past 09:10.
        val cutOff = ForumView(
            posts = listOf(topic(3, jonas, at(8, 30)), topic(4, mira, at(7, 0))),
            comments = mapOf(hex(3) to listOf(comment(31, mira, at(9, 40))), hex(4) to listOf(comment(41, jonas, at(9, 10)), comment(42, tobi, at(9, 50)))),
            loading = false,
        )
        val list = forumCards(cutOff, ForumSort.NEW, me, emptySet(), emptyMap(), open)
        assertEquals(at(9, 10), list.single { it.id == hex(4) }.firstOtherAfter(open))
        assertEquals(at(9, 10) - 1, forumReadMark(list, mapOf(hex(3) to at(9, 40)), open))
    }

    @Test
    fun theRoomMark_reachesTheNewestSeen_afterTheUserCommentedOnACardThatLeftTheScreen() {
        val open = at(9, 0)
        // A (11:00), B (10:30) and T (10:00) on the first screen; C (09:30) and D (09:10) below; E old and read.
        val start = ForumView(
            posts = listOf(topic(1, jonas, at(7, 0)), topic(2, mira, at(7, 10)), topic(3, tobi, at(7, 20)), topic(4, jonas, at(7, 30)), topic(5, mira, at(7, 40)), topic(6, tobi, at(6, 0))),
            comments = mapOf(
                hex(1) to listOf(comment(11, mira, at(11, 0))),
                hex(2) to listOf(comment(21, jonas, at(10, 30))),
                hex(3) to listOf(comment(31, mira, at(10, 0))),
                hex(4) to listOf(comment(41, tobi, at(9, 30))),
                hex(5) to listOf(comment(51, jonas, at(9, 10))),
                hex(6) to listOf(comment(61, jonas, at(6, 30))),
            ),
            loading = false,
        )
        val shown = active(start, open).associate { it.id to it.activityAt }
        val firstScreen = shown.filterKeys { it in setOf(hex(1), hex(2), hex(3), hex(6)) }
        assertEquals("C and D still unseen", at(9, 10) - 1, forumReadMark(active(start, open), firstScreen, open))
        // The user opens T and comments at 11:05; T moves to the top, off screen, and is not seen again.
        // E gets a comment from before the open mark late (an older page): it is read already.
        val later = start.copy(
            comments = start.comments + (hex(3) to listOf(comment(31, mira, at(10, 0)), comment(32, me, at(11, 5)))) +
                (hex(6) to listOf(comment(61, jonas, at(6, 30)), comment(62, mira, at(8, 50)))),
        )
        assertEquals(at(11, 0), forumReadMark(active(later, open), shown, open))
        // Someone else's later comment on T holds the mark only below it, never below what was seen there.
        val answered = later.copy(comments = later.comments + (hex(3) to later.comments.getValue(hex(3)) + comment(33, jonas, at(11, 10))))
        assertEquals(at(11, 0), forumReadMark(active(answered, open), shown, open))
    }

    @Test
    fun newOrder_leavesOutTopicsPastThePages_soTheNextPageComesBelow() {
        // The pages reached t0+600 (topics 7 and 8 share that second); topic 9 came by id for Jonas' fresh comment.
        val first = ForumView(
            posts = listOf(topic(5, jonas, t0 + 800), topic(6, mira, t0 + 700), topic(7, jonas, t0 + 600), topic(8, mira, t0 + 600), topic(9, tobi, t0 + 100)),
            comments = mapOf(hex(5) to listOf(comment(51, mira, t0 + 990)), hex(9) to listOf(comment(91, jonas, t0 + 950))),
            loading = false,
            hasMore = true,
            pagedThrough = t0 + 600,
        )
        fun new(view: ForumView) = forumCards(view, ForumSort.NEW, me, emptySet(), emptyMap(), t0 + 400)
        val shown = new(first)
        assertEquals(listOf("5", "6", "7", "8"), shown.ids())
        // "Active" shows it where its comment puts it.
        assertEquals(listOf("5", "9", "6", "7", "8"), cards(view = first).ids())
        // The unseen topic 9 holds the room mark, though "New" does not show it yet.
        val seen = shown.associate { it.id to it.activityAt }
        assertEquals(t0 + 949, forumReadMark(forumCards(first, ForumSort.ACTIVE, me, emptySet(), emptyMap(), t0 + 400), seen, t0 + 400))

        // Page 2 comes below what was shown.
        val second = first.copy(posts = first.posts + listOf(topic(10, jonas, t0 + 500), topic(11, mira, t0 + 300)), pagedThrough = t0 + 300)
        assertEquals(listOf("5", "6", "7", "8", "a", "b"), new(second).ids())
        // At the end every topic shows, topic 9 in its place.
        val end = second.copy(posts = second.posts + topic(12, jonas, t0 + 50), hasMore = false, pagedThrough = null)
        assertEquals(listOf("5", "6", "7", "8", "a", "b", "9", "c"), new(end).ids())
    }

    @Test
    fun olderTopics_loadNearTheEnd_onceAtATime_untilThereAreNoMore_andNotAgainAfterAFailure() {
        assertFalse(needsOlderTopics(lastVisible = 5, rows = 20, hasMore = true, loadingOlder = false, olderError = null))
        assertTrue(needsOlderTopics(lastVisible = 17, rows = 20, hasMore = true, loadingOlder = false, olderError = null))
        assertFalse(needsOlderTopics(lastVisible = 19, rows = 20, hasMore = true, loadingOlder = true, olderError = null))
        assertFalse(needsOlderTopics(lastVisible = 19, rows = 20, hasMore = false, loadingOlder = false, olderError = null))
        assertFalse(needsOlderTopics(lastVisible = -1, rows = 0, hasMore = true, loadingOlder = false, olderError = null))
        assertFalse("only Retry asks again", needsOlderTopics(lastVisible = 19, rows = 20, hasMore = true, loadingOlder = false, olderError = "closed: error"))
    }

    @Test
    fun ownTopicsOnTheirWay_untilTheListHasThem() {
        val failed = OutgoingMessage("local-1", forum, "A\n\nB", emptyList(), t0 + 10, null, OutgoingState.FAILED, "rate-limited: x", kind = 45001)
        val reply = OutgoingMessage("local-2", forum, "c", emptyList(), t0 + 20, replyTo = ThreadRef(hex(1), hex(1)), kind = 45003)
        val elsewhere = OutgoingMessage("local-3", "other", "d", emptyList(), t0 + 30, kind = 45001)
        assertEquals(listOf("local-1"), pendingTopics(listOf(failed, reply, elsewhere), forum, view).map { it.localId })
    }

    @Test
    fun theSheetsTitleLineAndBody_makeTheTopicsText_andComeBackFromIt() {
        assertEquals("Chalk\n\nWer macht mit?", topicText("  Chalk ", "Wer macht mit?\n"))
        assertEquals("Chalk", topicText("Chalk", "  "))
        assertEquals("Chalk" to "Wer macht mit?\nIch.", splitTopicText("Chalk\n\nWer macht mit?\nIch."))
        assertEquals("Chalk" to "", splitTopicText("Chalk"))
        assertEquals("Winterregeln", topicTitle("\n## Winterregeln\nText"))
    }

    /** A card's title is plain text: the Markdown of the topic's first line shows as what it marks up, not as marks. */
    @Test
    fun aTopicsTitle_isPlainText_withoutMarkdownMarks() {
        val plain = mapOf(
            "**CruxCoach 0.2.5**\n\nDas Update ist da." to "CruxCoach 0.2.5",
            "__Wichtig__: Hallenregeln" to "Wichtig: Hallenregeln",
            "*neu* und _frisch_" to "neu und frisch",
            "~~alt~~ neu" to "alt neu",
            "***fett und kursiv*** und **_beides_**" to "fett und kursiv und beides",
            "`v0.2.5` ist da" to "v0.2.5 ist da",
            "Version ``a*b*c`` bleibt" to "Version a*b*c bleibt",
            "[Release 0.2.5](https://example.org/r) ist da" to "Release 0.2.5 ist da",
            "![Wand](https://example.org/w.png) neu geschraubt" to "Wand neu geschraubt",
            "> Zitat" to "Zitat",
            "- Punkt" to "Punkt",
            "* Punkt" to "Punkt",
            "> - **Fett** und *kursiv*" to "Fett und kursiv",
            "---\n# Titel" to "Titel",
            "#\nTitel" to "Titel",
        )
        plain.forEach { (text, title) -> assertEquals(text, title, topicTitle(text)) }
        // A mark without its pair, an escaped mark, a word with underscores and a number stay as written.
        val asWritten = listOf("5* Boulder", "5* und 6* Boulder", "5*-Hotel und 6*", "Ein * Stern", "snake_case_name", "1. Bouldercup", "#hashtag bleibt")
        asWritten.forEach { assertEquals(it, topicTitle(it)) }
        assertEquals("*kein* Fett", topicTitle("\\*kein\\* Fett"))
        // Code ends at a run of as many backticks, as the topic shows it.
        assertEquals("`a`` bleibt", topicTitle("`a`` bleibt"))
        // A star after an emoji is no mark where the topic shows it as a star.
        assertEquals("\$\uD83D\uDE00*!/*", topicTitle("\$\uD83D\uDE00*!/*"))
    }

    /**
     * A first line of thousands of marks without their pairs (a topic anyone in the forum can
     * write) is read in about the time of its length: the forum's cards are made for every change,
     * and once on the main thread when the user scrolls.
     */
    @Test
    fun aLongLineOfUnpairedMarks_takesNoLongerThanItsLength() {
        val patterns = listOf(
            "*a ", "**a ", "***a ", "__a ", "_a ", "~~a ", "`a ``a ", "![a ", "[a ", "[a](", "<http:a", "> ", "- ", "# ", "\\*", "a*-", "_",
        )
        topicTitle("**warm** up _and_ [go](x)")
        for (pattern in patterns) {
            val line = pattern.repeat(20_000 / pattern.length) + "x"
            val started = System.nanoTime()
            val title = topicTitle(line)
            val millis = (System.nanoTime() - started) / 1_000_000
            // Expected: a few milliseconds. The bound leaves room for a slow test machine.
            assertTrue("\"$pattern\" × ${line.length / pattern.length}: $millis ms", millis < 500)
            assertTrue(title.length <= 140)
        }
    }
}
