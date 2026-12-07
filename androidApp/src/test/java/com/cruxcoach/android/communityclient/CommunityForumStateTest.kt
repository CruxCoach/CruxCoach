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
        // Only Tobi's card seen: the mark stays below the unseen cards newer than the open mark.
        assertEquals(t0 + 499, forumReadMark(list, setOf(hex(4)), openMark = t0 + 400))
        assertEquals(t0 + 899, forumReadMark(list, setOf(hex(4), hex(2)), openMark = t0 + 400))
        assertEquals(t0 + 949, forumReadMark(list, setOf(hex(4), hex(2), hex(1)), openMark = t0 + 400))
        assertEquals(t0 + 990, forumReadMark(list, list.map { it.id }.toSet(), openMark = t0 + 400))
        assertNull("nothing seen", forumReadMark(list, emptySet(), openMark = t0 + 400))
        assertNull("not past the open mark", forumReadMark(list, setOf(hex(2)), openMark = t0 + 980))
    }

    @Test
    fun olderTopics_loadNearTheEnd_onceAtATime_untilThereAreNoMore() {
        assertFalse(needsOlderTopics(lastVisible = 5, rows = 20, hasMore = true, loadingOlder = false))
        assertTrue(needsOlderTopics(lastVisible = 17, rows = 20, hasMore = true, loadingOlder = false))
        assertFalse(needsOlderTopics(lastVisible = 19, rows = 20, hasMore = true, loadingOlder = true))
        assertFalse(needsOlderTopics(lastVisible = 19, rows = 20, hasMore = false, loadingOlder = false))
        assertFalse(needsOlderTopics(lastVisible = -1, rows = 0, hasMore = true, loadingOlder = false))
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
}
