package com.cruxcoach.android.communityclient

import com.cruxcoach.communityclient.CommunityMessage
import com.cruxcoach.communityclient.ForumView
import com.cruxcoach.communityclient.OutgoingMessage
import com.cruxcoach.communityclient.ReadStateBlob

/** The order of a forum's topics: newest topic first, or newest activity (topic or comment) first. */
enum class ForumSort { NEW, ACTIVE }

/**
 * One card of a forum's topic list. [title] is the topic's first line; [comments] counts every
 * comment loaded; [lastCommentAt] is the newest comment by someone not hidden. [unread]: the
 * topic or a comment by someone else is newer than what the user read of it. [hidden]: by a
 * person the user hid (never the user): a quiet card without title and name.
 */
data class TopicCard(
    val post: CommunityMessage,
    val title: String,
    val comments: Int,
    val lastCommentAt: Long?,
    val unread: Boolean,
    val hidden: Boolean,
) {
    val id: String get() = post.id

    /** The topic's newest activity: itself or its newest comment. */
    val activityAt: Long get() = maxOf(post.createdAt, lastCommentAt ?: 0L)
}

/** A topic's title: its first line with text, without Markdown heading marks. */
fun topicTitle(content: String): String =
    content.lineSequence().map { it.trim().trimStart('#').trim() }.firstOrNull { it.isNotEmpty() }.orEmpty().take(TITLE_CHARS)

/**
 * The cards of [view] in [sort] order. A topic is unread when someone else wrote it after its
 * mark, or a comment by someone else (not hidden) is newer than the topic's comment mark: the
 * forum's mark when the list opened ([openMark], null until then: no dots), what the user saw of
 * the topic on this visit ([seenUpTo], set when a card is opened), its `msg:` mark, and for the
 * comments the thread marks (`thread:<topic>`, the old apps' `thread-activity:<topic>`).
 * Hidden people's topics carry no dot; their comments neither light it nor date the card.
 */
fun forumCards(
    view: ForumView,
    sort: ForumSort,
    me: String,
    hidden: Set<String>,
    marks: Map<String, Long>,
    openMark: Long?,
    seenUpTo: Map<String, Long> = emptyMap(),
): List<TopicCard> {
    val cards = view.posts.map { post ->
        val all = view.comments[post.id].orEmpty()
        val shown = all.filter { it.author == me || it.author !in hidden }
        val hiddenTopic = post.author != me && post.author in hidden
        val unread = openMark != null && !hiddenTopic && run {
            val topicMark = listOfNotNull(openMark, seenUpTo[post.id], marks[ReadStateBlob.msgKey(post.id)]).max()
            val commentMark = listOfNotNull(topicMark, marks[ReadStateBlob.threadKey(post.id)], marks[ReadStateBlob.legacyThreadActivityKey(post.id)]).max()
            (post.author != me && post.createdAt > topicMark) || shown.any { it.author != me && it.createdAt > commentMark }
        }
        TopicCard(post, topicTitle(post.displayContent), view.commentCounts[post.id] ?: all.size, shown.maxOfOrNull { it.createdAt }, unread, hiddenTopic)
    }
    return when (sort) {
        ForumSort.NEW -> cards.sortedWith(compareByDescending<TopicCard> { it.post.createdAt }.thenBy { it.id })
        ForumSort.ACTIVE -> cards.sortedWith(compareByDescending<TopicCard> { it.activityAt }.thenByDescending { it.post.createdAt }.thenBy { it.id })
    }
}

/**
 * How far the forum's room mark may move once the cards [seen] were on screen: up to the newest
 * activity among them, but below every card not seen yet whose activity is newer than
 * [openMark], because a mark reads everything up to it. Null when it would not move past [openMark].
 */
fun forumReadMark(cards: List<TopicCard>, seen: Set<String>, openMark: Long): Long? {
    val newestSeen = cards.filter { it.id in seen }.maxOfOrNull { it.activityAt } ?: return null
    val firstUnseen = cards.filter { it.id !in seen && it.activityAt > openMark }.minOfOrNull { it.activityAt }
    val mark = if (firstUnseen == null) newestSeen else minOf(newestSeen, firstUnseen - 1)
    return mark.takeIf { it > openMark }
}

/** Whether the list, showing row [lastVisible] of [rows], asks for the next older page of topics. */
fun needsOlderTopics(lastVisible: Int, rows: Int, hasMore: Boolean, loadingOlder: Boolean): Boolean =
    hasMore && !loadingOlder && rows > 0 && lastVisible >= rows - LOAD_AHEAD_ROWS

/** The user's own new topics of [channelId] still on their way: not in [view] yet, newest first. */
fun pendingTopics(outbox: List<OutgoingMessage>, channelId: String, view: ForumView): List<OutgoingMessage> {
    val shown = view.posts.mapTo(HashSet()) { it.id }
    return outbox.filter { it.channelId == channelId && it.isTopic && !it.shownIn(shown) }.sortedByDescending { it.createdAt }
}

/** A topic's text from the sheet's title line and body: the title first, a blank line, the body. */
fun topicText(title: String, body: String): String =
    listOf(title.trim().replace('\n', ' '), body.trim()).filter { it.isNotEmpty() }.joinToString("\n\n")

/** A topic's text back in the sheet: its first line as the title, the rest as the body. */
fun splitTopicText(text: String): Pair<String, String> {
    val trimmed = text.trim()
    val title = trimmed.substringBefore('\n').trim()
    val body = if ('\n' in trimmed) trimmed.substringAfter('\n').trim() else ""
    return title to body
}

/** How many characters of a topic's first line its card shows at most. */
private const val TITLE_CHARS = 140

/** Rows before the end of the list where the next older page of topics is asked for. */
private const val LOAD_AHEAD_ROWS = 3
