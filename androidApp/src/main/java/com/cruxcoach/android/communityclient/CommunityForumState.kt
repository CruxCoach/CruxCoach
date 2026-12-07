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
 * person the user hid (never the user): a quiet card without title and name. [othersAt]: the
 * times of the topic and its comments by someone else (not hidden), oldest first.
 */
data class TopicCard(
    val post: CommunityMessage,
    val title: String,
    val comments: Int,
    val lastCommentAt: Long?,
    val unread: Boolean,
    val hidden: Boolean,
    val othersAt: List<Long> = emptyList(),
) {
    val id: String get() = post.id

    /** The oldest activity by someone else after [at], or null: what the user has not seen if they saw the card up to [at]. */
    fun firstOtherAfter(at: Long): Long? = othersAt.firstOrNull { it > at }

    /** The topic's newest activity: itself or its newest comment. */
    val activityAt: Long get() = maxOf(post.createdAt, lastCommentAt ?: 0L)
}

/**
 * A topic's title: its first line with text, as plain text. Its Markdown marks go: heading, quote
 * and bullet marks at its start, emphasis pairs (`**`, `__`, `*`, `_`, `~~`), code backticks, and
 * links and pictures, whose text stays. A mark without its pair stays, as in "5* Boulder"; so does
 * a number at the start ("1. Bouldercup"), which the topic itself shows too.
 */
fun topicTitle(content: String): String =
    content.lineSequence().map(::plainTitleLine).firstOrNull { it.isNotEmpty() }.orEmpty().take(TITLE_CHARS)

/** One line as plain text ([topicTitle]); a line of marks only (a heading mark, a rule) is empty. */
private fun plainTitleLine(line: String): String {
    var text = line.trim()
    if (THEMATIC_BREAK.matches(text)) return ""
    while (true) {
        val rest = LEADING_MARK.replaceFirst(text, "").trimStart()
        if (rest == text) break
        text = rest
    }
    // Code keeps its text as written; Markdown outside it loses its marks.
    val plain = StringBuilder()
    var at = 0
    for (code in CODE_SPAN.findAll(text)) {
        plain.append(plainInline(text.substring(at, code.range.first))).append(code.groupValues[2].trim())
        at = code.range.last + 1
    }
    plain.append(plainInline(text.substring(at)))
    return plain.toString().replace(SPACES, " ").trim()
}

/** Inline Markdown without its marks: escaped characters stay as they are, links keep their text, emphasis pairs go (nested ones too). */
private fun plainInline(text: String): String {
    // An escaped mark is no mark: it stands in for itself (a private-use character) until the end.
    var plain = ESCAPED.replace(text) { (ESCAPE_BASE + it.groupValues[1][0].code).toChar().toString() }
    plain = IMAGE.replace(plain, "$1")
    plain = LINK.replace(plain, "$1")
    plain = AUTOLINK.replace(plain, "$1")
    var rounds = EMPHASIS_ROUNDS
    do {
        val before = plain
        for (pair in EMPHASIS) plain = pair.replace(plain, "$1")
    } while (plain != before && --rounds > 0)
    return buildString { plain.forEach { append(if (it.code in ESCAPE_BASE until ESCAPE_BASE + 128) (it.code - ESCAPE_BASE).toChar() else it) } }
}

private val THEMATIC_BREAK = Regex("""([-*_])(\s*\1){2,}""")

/** A heading (`#` to `######` with a space or nothing after), a quote (`>`) or a bullet (`-`, `*`, `+` with a space). */
private val LEADING_MARK = Regex("""^(#{1,6}(?=\s|$)|>|[-*+](?=\s))""")
private val CODE_SPAN = Regex("""(`+)(.+?)\1""")
private val ESCAPED = Regex("""\\([!-/:-@\[-`{-~])""")
private val IMAGE = Regex("""!\[([^\]]*)]\([^)]*\)""")
private val LINK = Regex("""\[([^\]]+)]\([^)]*\)""")
private val AUTOLINK = Regex("""<((?:https?|mailto):[^>\s]+)>""")
private val SPACES = Regex("""\s+""")

/**
 * Emphasis pairs as CommonMark reads them: the marks touch the text inside, `_` never inside a
 * word, and a single `*` next to a word on one side and a sign on the other is no mark ("5*-Hotel").
 */
private val EMPHASIS = listOf(
    Regex("""~~(?=\S)(.+?)(?<=\S)~~"""),
    Regex("""\*\*(?=\S)(.+?)(?<=\S)\*\*"""),
    Regex("""(?<![\p{L}\p{N}_])__(?=\S)(.+?)(?<=\S)__(?![\p{L}\p{N}_])"""),
    Regex("""(?:(?<=^|[\s\p{P}\p{S}])\*(?=[^\s*])|\*(?=[^\s\p{P}\p{S}]))(.+?)(?:(?<=[^\s\p{P}\p{S}])\*|(?<=[^\s*])\*(?=$|[\s\p{P}\p{S}]))"""),
    Regex("""(?<![\p{L}\p{N}_])_(?=[^\s_])(.+?)(?<=[^\s_])_(?![\p{L}\p{N}_])"""),
)
private const val EMPHASIS_ROUNDS = 4
private const val ESCAPE_BASE = 0xE000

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
        val othersAt = (shown.filter { it.author != me }.map { it.createdAt } + listOfNotNull(post.createdAt.takeIf { post.author != me && !hiddenTopic })).sorted()
        TopicCard(post, topicTitle(post.displayContent), view.commentCounts[post.id] ?: all.size, shown.maxOfOrNull { it.createdAt }, unread, hiddenTopic, othersAt)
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
 * ([seen]: topic → its activity when its card was on screen), but not past activity by someone
 * else that was not seen, because a mark reads everything up to it: each card holds it just
 * below its oldest activity by someone else after what the card showed (a card never on screen:
 * after [openMark]). The user's own activity holds nothing. [cards]: every loaded topic, also
 * those the "New" order leaves out. Null when it would not move past [openMark].
 */
fun forumReadMark(cards: List<TopicCard>, seen: Map<String, Long>, openMark: Long): Long? {
    val newestSeen = seen.values.maxOrNull() ?: return null
    val holds = cards.mapNotNull { card -> card.firstOtherAfter(maxOf(seen[card.id] ?: openMark, openMark))?.minus(1) }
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
