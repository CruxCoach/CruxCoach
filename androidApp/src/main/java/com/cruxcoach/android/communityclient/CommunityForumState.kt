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
 * a number at the start ("1. Bouldercup"), which the topic itself shows too. Each step goes over
 * the line once: a line of thousands of marks without their pairs takes no longer than its length.
 */
fun topicTitle(content: String): String =
    content.lineSequence().map(::plainTitleLine).firstOrNull { it.isNotEmpty() }.orEmpty().take(TITLE_CHARS)

/** One line as plain text ([topicTitle]); a line of marks only (a heading mark, a rule) is empty. */
private fun plainTitleLine(line: String): String {
    val trimmed = line.trim()
    if (isThematicBreak(trimmed)) return ""
    val text = trimmed.substring(afterLeadingMarks(trimmed))
    // Code keeps its text as written; Markdown outside it loses its marks.
    val plain = StringBuilder()
    var at = 0
    for (code in codeSpans(text)) {
        plain.append(plainInline(text.substring(at, code.first))).append(text.substring(code.first + code.marks, code.last + 1 - code.marks).trim())
        at = code.last + 1
    }
    plain.append(plainInline(text.substring(at)))
    return plain.toString().replace(SPACES, " ").trim()
}

/** A rule: three or more of one mark (`-`, `*` or `_`), spaces between them allowed. */
private fun isThematicBreak(text: String): Boolean {
    val mark = text.firstOrNull()?.takeIf { it in "-*_" } ?: return false
    var marks = 0
    for (char in text) {
        if (char == mark) marks++ else if (!char.isAsciiSpace()) return false
    }
    return marks >= 3 && text.last() == mark
}

/**
 * Where [text] starts after its heading (`#` to `######` with a space or nothing after), quote
 * (`>`) and bullet (`-`, `*`, `+` with a space) marks, and the spaces after each.
 */
private fun afterLeadingMarks(text: String): Int {
    var at = 0
    while (at < text.length) {
        at = when (text[at]) {
            '#' -> {
                var end = at
                while (end < text.length && text[end] == '#') end++
                if (end - at > 6 || !(atEnd(text, end) || text[end].isAsciiSpace())) break
                end
            }
            '>' -> at + 1
            '-', '*', '+' -> if (at + 1 < text.length && text[at + 1].isAsciiSpace()) at + 1 else break
            else -> break
        }
        while (at < text.length && text[at].isWhitespace()) at++
    }
    return at
}

/** A code span: from its first backtick to its last, with [marks] backticks on each side. */
private class CodeSpan(val first: Int, val last: Int, val marks: Int)

/** The code spans of [text]: a run of backticks up to the next run of as many; a run without one stays as text. */
private fun codeSpans(text: String): List<CodeSpan> {
    val runs = ArrayList<IntArray>()
    var at = 0
    while (at < text.length) {
        if (text[at] != '`') {
            at++
            continue
        }
        val start = at
        while (at < text.length && text[at] == '`') at++
        runs += intArrayOf(start, at - start)
    }
    // For each run, the next run of the same length, found in one pass from the end.
    val nextSame = IntArray(runs.size) { -1 }
    val laterByLength = HashMap<Int, Int>()
    for (i in runs.indices.reversed()) {
        nextSame[i] = laterByLength[runs[i][1]] ?: -1
        laterByLength[runs[i][1]] = i
    }
    val spans = ArrayList<CodeSpan>()
    var i = 0
    while (i < runs.size) {
        val close = nextSame[i]
        if (close < 0) {
            i++
            continue
        }
        spans += CodeSpan(runs[i][0], runs[close][0] + runs[close][1] - 1, runs[i][1])
        i = close + 1
    }
    return spans
}

/** Inline Markdown without its marks: escaped characters stay as they are, links keep their text, emphasis pairs go (nested ones too). */
private fun plainInline(text: String): String {
    // An escaped mark is no mark: it stands in for itself (a private-use character) until the end.
    var plain = ESCAPED.replace(text) { (ESCAPE_BASE + it.groupValues[1][0].code).toChar().toString() }
    plain = linkTexts(plain, picture = true)
    plain = linkTexts(plain, picture = false)
    plain = autolinkTexts(plain)
    var rounds = EMPHASIS_ROUNDS
    do {
        val before = plain
        for (pair in EMPHASIS) plain = pair.strip(plain)
    } while (plain != before && --rounds > 0)
    return buildString { plain.forEach { append(if (it.code in ESCAPE_BASE until ESCAPE_BASE + 128) (it.code - ESCAPE_BASE).toChar() else it) } }
}

/**
 * Links `[text](target)` (a [picture]: `![text](target)`, its text may be empty) as their text:
 * the text runs to the first `]`, the target to the first `)`.
 */
private fun linkTexts(text: String, picture: Boolean): String {
    val closeBracket = nextIndexOf(text, ']')
    val closeParen = nextIndexOf(text, ')')
    val out = StringBuilder(text.length)
    var at = 0
    while (at < text.length) {
        val open = if (picture) at + 1 else at
        if ((!picture || text[at] == '!') && open < text.length && text[open] == '[') {
            val close = closeBracket[open + 1]
            if (close >= 0 && (picture || close > open + 1) && close + 1 < text.length && text[close + 1] == '(') {
                val end = closeParen[close + 2]
                if (end >= 0) {
                    out.append(text, open + 1, close)
                    at = end + 1
                    continue
                }
            }
        }
        out.append(text[at])
        at++
    }
    return out.toString()
}

/** Autolinks `<https://…>`, `<http:…>` and `<mailto:…>` as their address. */
private fun autolinkTexts(text: String): String {
    // For each place, where the address would end: the next `>` or space.
    val stop = IntArray(text.length + 1)
    stop[text.length] = text.length
    for (i in text.indices.reversed()) stop[i] = if (text[i] == '>' || text[i].isAsciiSpace()) i else stop[i + 1]
    val out = StringBuilder(text.length)
    var at = 0
    while (at < text.length) {
        if (text[at] == '<') {
            val scheme = AUTOLINK_SCHEMES.firstOrNull { text.startsWith(it, at + 1) }
            if (scheme != null) {
                val from = at + 1 + scheme.length
                val end = stop[from]
                if (end > from && end < text.length && text[end] == '>') {
                    out.append(text, at + 1, end)
                    at = end + 1
                    continue
                }
            }
        }
        out.append(text[at])
        at++
    }
    return out.toString()
}

/** For each index of [text] (and its end), the first index from there that holds [char], or -1. */
private fun nextIndexOf(text: String, char: Char): IntArray {
    val next = IntArray(text.length + 1) { -1 }
    for (i in text.indices.reversed()) next[i] = if (text[i] == char) i else next[i + 1]
    return next
}

/**
 * One kind of emphasis pair as CommonMark reads it: [mark] opens where [opens] says so and closes
 * at the first place after at least one character where [closes] says so, on the same line; the
 * pair goes, its text stays. Both look at the text around the mark, as it was before this pass.
 */
private class Emphasis(val mark: String, val opens: (String, Int) -> Boolean, val closes: (String, Int) -> Boolean) {
    fun strip(text: String): String {
        val length = mark.length
        // For each index, the first closing mark from there on that no line separator comes before, or -1.
        val nextClose = IntArray(text.length + 1) { -1 }
        for (i in text.indices.reversed()) {
            nextClose[i] = when {
                i > 0 && text.startsWith(mark, i) && closes(text, i) -> i
                text[i] in LINE_SEPARATORS -> -1
                else -> nextClose[i + 1]
            }
        }
        val out = StringBuilder(text.length)
        var at = 0
        while (at < text.length) {
            val inner = at + length
            if (text.startsWith(mark, at) && inner < text.length && text[inner] !in LINE_SEPARATORS && opens(text, at)) {
                val close = nextClose[inner + 1]
                if (close >= 0) {
                    out.append(text, inner, close)
                    at = close + length
                    continue
                }
            }
            out.append(text[at])
            at++
        }
        return out.toString()
    }
}

/**
 * The emphasis pairs, in this order: the marks touch the text inside, `_` never inside a word, and
 * a single `*` next to a word on one side and a sign on the other is no mark ("5*-Hotel").
 */
private val EMPHASIS = listOf(
    Emphasis("~~", opens = { s, at -> !s[at + 2].isAsciiSpace() }, closes = { s, at -> !s[at - 1].isAsciiSpace() }),
    Emphasis("**", opens = { s, at -> !s[at + 2].isAsciiSpace() }, closes = { s, at -> !s[at - 1].isAsciiSpace() }),
    Emphasis(
        "__",
        opens = { s, at -> !before(s, at).isWordPart() && !s[at + 2].isAsciiSpace() },
        closes = { s, at -> !s[at - 1].isAsciiSpace() && !after(s, at + 2).isWordPart() },
    ),
    Emphasis(
        "*",
        opens = { s, at ->
            val next = s[at + 1]
            val nextSign = after(s, at + 1).isSign()
            !next.isAsciiSpace() && ((next != '*' && (at == 0 || before(s, at).let { it.isAsciiSpaceCode() || it.isSign() })) || !nextSign)
        },
        closes = { s, at ->
            val previous = s[at - 1]
            !previous.isAsciiSpace() && (
                !before(s, at).isSign() ||
                    (previous != '*' && (atEnd(s, at + 1) || s[at + 1].isAsciiSpace() || after(s, at + 1).isSign()))
                )
        },
    ),
    Emphasis(
        "_",
        opens = { s, at -> !before(s, at).isWordPart() && s[at + 1] != '_' && !s[at + 1].isAsciiSpace() },
        closes = { s, at -> s[at - 1] != '_' && !s[at - 1].isAsciiSpace() && !after(s, at + 1).isWordPart() },
    ),
)

/** [at] is the end of [text], or only a line separator follows: where `$` matches in a pattern. */
private fun atEnd(text: String, at: Int): Boolean = at >= text.length || (at == text.length - 1 && text[at] in LINE_SEPARATORS)

/**
 * What a mark sees before it at [at], or -1 at the start: one UTF-16 unit. Of an emoji (any
 * character outside the BMP) that is its second half, which is no letter, digit or sign, so a
 * star after an emoji reads as it did and as the topic shows it: the app's renderer
 * (commonmark-java 0.21) takes an emoji for an ordinary character, not for punctuation.
 */
private fun before(text: String, at: Int): Int = if (at > 0) text[at - 1].code else -1

/** The code point at [at], or -1 at the end. */
private fun after(text: String, at: Int): Int = if (at < text.length) Character.codePointAt(text, at) else -1

/** A space as Markdown's patterns mean it: space, tab, line feed, vertical tab, form feed, carriage return. */
private fun Char.isAsciiSpace(): Boolean = this == ' ' || this in '\t'..'\r'

private fun Int.isAsciiSpaceCode(): Boolean = this == ' '.code || this in '\t'.code..'\r'.code

/** A letter, a digit or `_`: emphasis with `_` does not open or close inside a word. */
private fun Int.isWordPart(): Boolean = this >= 0 && (Character.isLetter(this) || this == '_'.code || Character.getType(this) in NUMBER_TYPES)

/** Punctuation or a symbol. */
private fun Int.isSign(): Boolean = this >= 0 && Character.getType(this) in SIGN_TYPES

private val NUMBER_TYPES = setOf(Character.DECIMAL_DIGIT_NUMBER, Character.LETTER_NUMBER, Character.OTHER_NUMBER).map { it.toInt() }.toSet()
private val SIGN_TYPES = setOf(
    Character.CONNECTOR_PUNCTUATION, Character.DASH_PUNCTUATION, Character.START_PUNCTUATION, Character.END_PUNCTUATION,
    Character.INITIAL_QUOTE_PUNCTUATION, Character.FINAL_QUOTE_PUNCTUATION, Character.OTHER_PUNCTUATION,
    Character.MATH_SYMBOL, Character.CURRENCY_SYMBOL, Character.MODIFIER_SYMBOL, Character.OTHER_SYMBOL,
).map { it.toInt() }.toSet()

/** Characters `.` in a pattern does not cross besides line ends: a pair of marks is on one line. */
private const val LINE_SEPARATORS = "\u0085\u2028\u2029"
private val AUTOLINK_SCHEMES = listOf("https:", "http:", "mailto:")

private val ESCAPED = Regex("""\\([!-/:-@\[-`{-~])""")
private val SPACES = Regex("""\s+""")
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
