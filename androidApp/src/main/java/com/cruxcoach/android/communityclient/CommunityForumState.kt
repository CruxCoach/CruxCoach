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
 * person the user hid (never the user): a quiet card without title and name. [firstNewAt]: the
 * oldest activity by someone else (not hidden) after the forum's mark when the list opened.
 */
data class TopicCard(
    val post: CommunityMessage,
    val title: String,
    val comments: Int,
    val lastCommentAt: Long?,
    val unread: Boolean,
    val hidden: Boolean,
    val firstNewAt: Long? = null,
) {
    val id: String get() = post.id

    /** The topic's newest activity: itself or its newest comment. */
    val activityAt: Long get() = maxOf(post.createdAt, lastCommentAt ?: 0L)
}

/** A topic's title: its first line with text, without Markdown heading marks. */
fun topicTitle(content: String): String =
    content.lineSequence().map { it.trim().trimStart('#').trim() }.firstOrNull { it.isNotEmpty() }.orEmpty().take(TITLE_CHARS)

/**
 * What the user read of topic [id]: the forum's mark when the list opened ([openMark]), what the
 * user saw of the topic on this visit ([seenUpTo], set when its card is opened), its `msg:` mark
 * and the thread marks (`thread:<topic>`, the old apps' `thread-activity:<topic>`). Its card's dot
 * counts comments from here, and so does the topic's "New" line when the card opens it.
 */
fun topicCommentMark(id: String, marks: Map<String, Long>, openMark: Long, seenUpTo: Map<String, Long> = emptyMap()): Long = listOfNotNull(
    openMark, seenUpTo[id], marks[ReadStateBlob.msgKey(id)], marks[ReadStateBlob.threadKey(id)], marks[ReadStateBlob.legacyThreadActivityKey(id)],
).max()

/**
 * The cards of [view] in [sort] order. A topic is unread when someone else wrote it after its
 * mark (the forum's mark when the list opened, [openMark], null until then: no dots; what the
 * user saw of it on this visit, [seenUpTo]; its `msg:` mark), or a comment by someone else (not
 * hidden) is newer than its [topicCommentMark]. Hidden people's topics carry no dot; their
 * comments neither light it nor date the card. The "New" order leaves out topics older than
 * the pages reached ([ForumView.pagedThrough]: looked up by id for a fresh comment), so the
 * next page comes below what is shown.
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
            val commentMark = topicCommentMark(post.id, marks, openMark, seenUpTo)
            (post.author != me && post.createdAt > topicMark) || shown.any { it.author != me && it.createdAt > commentMark }
        }
        val firstNewAt = openMark?.let { open ->
            val byOthers = shown.filter { it.author != me }.map { it.createdAt } + listOfNotNull(post.createdAt.takeIf { post.author != me && !hiddenTopic })
            byOthers.filter { it > open }.minOrNull()
        }
        TopicCard(post, topicTitle(post.displayContent), view.commentCounts[post.id] ?: all.size, shown.maxOfOrNull { it.createdAt }, unread, hiddenTopic, firstNewAt)
    }
    return when (sort) {
        ForumSort.NEW -> {
            val paged = view.pagedThrough
            cards.filter { paged == null || it.post.createdAt >= paged }.sortedWith(compareByDescending<TopicCard> { it.post.createdAt }.thenBy { it.id })
        }
        ForumSort.ACTIVE -> cards.sortedWith(compareByDescending<TopicCard> { it.activityAt }.thenByDescending { it.post.createdAt }.thenBy { it.id })
    }
}

/**
 * How far the forum's room mark may move: up to the newest activity the user saw on a card
 * ([seen]: topic → its activity when its card was on screen), but not past activity newer than
 * [openMark] that was not seen, because a mark reads everything up to it. A card never on screen
 * holds it below its oldest new activity ([TopicCard.firstNewAt]); a seen card with newer
 * activity since holds it at what was seen. [cards]: every loaded topic, also those the "New"
 * order leaves out. Null when it would not move past [openMark].
 */
fun forumReadMark(cards: List<TopicCard>, seen: Map<String, Long>, openMark: Long): Long? {
    val newestSeen = seen.values.maxOrNull() ?: return null
    val holds = cards.mapNotNull { card ->
        val seenAt = seen[card.id]
        when {
            seenAt == null -> card.firstNewAt?.let { it - 1 }
            card.activityAt > seenAt -> seenAt
            else -> null
        }
    }
    return (holds + newestSeen).min().takeIf { it > openMark }
}

/**
 * Whether the list, showing row [lastVisible] of [rows], asks for the next older page of topics.
 * Not after a failed page ([olderError]): only the user's "Retry" asks again.
 */
fun needsOlderTopics(lastVisible: Int, rows: Int, hasMore: Boolean, loadingOlder: Boolean, olderError: String?): Boolean =
    hasMore && !loadingOlder && olderError == null && rows > 0 && lastVisible >= rows - LOAD_AHEAD_ROWS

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
