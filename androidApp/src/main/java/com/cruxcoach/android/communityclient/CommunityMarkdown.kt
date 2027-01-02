package com.cruxcoach.android.communityclient

import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import com.cruxcoach.android.R
import com.cruxcoach.android.ui.common.openUriOrToast
import com.cruxcoach.communityclient.BuzzLinks
import com.cruxcoach.communityclient.Mentions
import com.cruxcoach.communityclient.SafeMarkdown
import com.halilibo.richtext.markdown.Markdown
import com.halilibo.richtext.ui.RichTextScope
import com.halilibo.richtext.ui.string.Text
import com.halilibo.richtext.ui.string.richTextString

/**
 * Markdown from other people (messages, posts, canvases, the server's rules): images show as
 * links and load nothing by themselves; a tap opens only web and mail links, and a phone without
 * an app for them shows a toast instead of crashing. buzz:// links go to [LocalBuzzLinks] (the
 * room screen opens the room or message in CruxCoach); elsewhere they show a short note.
 *
 * The renderer parses Markdown on the main thread one frame after the row appears, so a row is
 * empty in its first frame and grows in the next. A line of plain words ([isPlainParagraph]),
 * which Markdown would show unchanged, skips that: the renderer's own text draws it at once, the
 * same as Markdown draws a paragraph. The frame Markdown first shows in, and the frame a changed
 * text's Markdown shows in, is told to [LocalMarkdownGrows] before its layout. A text the renderer
 * cannot take ([isTooMuchMarkdown]) is drawn as it was written, too.
 *
 * [people]: whom the message tags and the names they go by ([mentionNames]); a tap on such a name
 * opens the person ([LocalOpenPerson]).
 */
@Composable
internal fun RichTextScope.CommunityMarkdown(content: String, people: Map<String, List<String>> = emptyMap()) {
    val uriHandler = LocalUriHandler.current
    val context = LocalContext.current
    val links = LocalBuzzLinks.current
    val names = links?.roomNames.orEmpty()
    val tooMuch = remember(content) { isTooMuchMarkdown(content) }
    val openPerson by rememberUpdatedState(LocalOpenPerson.current)
    val safe = remember(content, names, people) { if (tooMuch) content else communityMarkdownSource(content, names, people) }
    val plain = remember(content, safe) {
        when {
            tooMuch -> richTextString { append(content) }
            isPlainParagraph(content) -> plainWithMentions(content, Mentions.spans(content, people)) { openPerson?.invoke(it) }
            else -> null
        }
    }
    if (plain != null) {
        Text(plain)
    } else {
        // Flips right before the frame the renderer's Markdown shows in: started first, as its parse.
        // A new text (an edit) starts over: the renderer shows the old Markdown until it parsed it.
        LocalMarkdownGrows.current?.let { grows ->
            var shown by remember(safe) { mutableStateOf(false) }
            LaunchedEffect(safe) { shown = true }
            val told = remember(safe) { booleanArrayOf(false) }
            if (shown && !told[0]) {
                SideEffect {
                    told[0] = true
                    grows()
                }
            }
        }
        Markdown(
            content = safe,
            onLinkClicked = { url ->
                val person = Mentions.personIn(url)
                when {
                    // Only someone the message tags: a link of this kind written by hand opens nobody.
                    person != null && person in people -> openPerson?.invoke(person)
                    BuzzLinks.isBuzz(url) && links != null -> links.onLink(BuzzLinks.parse(url))
                    BuzzLinks.isBuzz(url) -> Toast.makeText(context, R.string.community_room_link_unsupported, Toast.LENGTH_SHORT).show()
                    SafeMarkdown.isOpenable(url) -> uriHandler.openUriOrToast(context, url)
                    else -> Toast.makeText(context, R.string.link_open_failed, Toast.LENGTH_SHORT).show()
                }
            },
        )
    }
}

/**
 * Told in the frame a message's Markdown first shows ([CommunityMarkdown]: a frame after its row
 * came, and the row grows then), and in the frame an edited text's Markdown shows, before that
 * frame's layout: the timeline keeps its newest row in place. Null outside a timeline.
 */
internal val LocalMarkdownGrows = staticCompositionLocalOf<(() -> Unit)?> { null }

/**
 * Whether CommonMark, with the renderer's tables, strikethrough and autolinks, reads [source] as
 * one paragraph of exactly these characters: one line without space at either end, no character
 * that can start Markdown within a line (emphasis, code, links, HTML, entities, escapes, tables,
 * strikethrough), no block mark at its start (heading, quote, list, rule, a number with `.` or
 * `)`), and nothing autolinks turns into a link (`://`, `www.`, an e-mail's `@`). A mention's `@`
 * (at the start or after a space: no e-mail has nothing before it) stays plain. Anything else,
 * also what would only look the same ("2.5 Stunden"), goes to Markdown.
 */
internal fun isPlainParagraph(source: String): Boolean =
    source.isNotEmpty() && !source.first().isWhitespace() && !source.last().isWhitespace() &&
        source.indices.none { i -> source[i].let { it.isISOControl() || it in MARKDOWN_CHARS || it == '@' && i > 0 && !source[i - 1].isWhitespace() } } &&
        source.first() !in BLOCK_STARTS && !ORDERED_ITEM.containsMatchIn(source) &&
        !source.contains("://") && !source.contains("www.", ignoreCase = true)

/** Characters that can start Markdown anywhere in a line (`>` also opens a quote, `*` a list); `@` see [isPlainParagraph]. */
private const val MARKDOWN_CHARS = "\\`*_[]<>&~|"

/** Characters that can open a block at the start of a line: heading, list, rule, setext line. */
private const val BLOCK_STARTS = "#-+="

/** An ordered list item's number at the start of a line. */
private val ORDERED_ITEM = Regex("""^\d+[.)]""")

/**
 * The Markdown [CommunityMarkdown] hands to the renderer: the names of the [people] the message
 * tags as links to them, bare buzz:// addresses as links named after their room, then every image
 * turned into a link. Images go last, so nothing the link steps write can open one.
 */
internal fun communityMarkdownSource(content: String, roomNames: Map<String, String>, people: Map<String, List<String>> = emptyMap()): String =
    SafeMarkdown.withoutImages(BuzzLinks.linkify(Mentions.link(content, people)) { buzzLinkLabel(it, roomNames) })

/** The most characters of a message its row shows; "Copy" in its menu takes all of it. */
internal const val MAX_SHOWN_CHARS = 20_000

/** [text] as a row shows it: a longer one ends in "…", since a row is laid out as a whole while the user scrolls. */
internal fun shownMessageText(text: String): String {
    if (text.length <= MAX_SHOWN_CHARS) return text
    val end = if (text[MAX_SHOWN_CHARS - 1].isHighSurrogate()) MAX_SHOWN_CHARS - 1 else MAX_SHOWN_CHARS
    return text.substring(0, end) + "…"
}

/**
 * Whether [source] has more parts or levels than the Markdown renderer can take. It turns the parsed
 * text into its own tree by calling itself for every level and for every next part, and draws every
 * quote and list in a quote or list inside the one around it, all on the main thread: thousands of
 * them (the relay lets 256 KB through) end the app. Such a text shows as it was written.
 */
internal fun isTooMuchMarkdown(source: String): Boolean {
    if (source.length > MAX_MARKDOWN_CHARS) return true
    if (source.indices.count { mayStartAPart(source, it) } > MAX_MARKDOWN_MARKS) return true
    var start = 0
    while (start < source.length) {
        if (opensTooDeep(source, start)) return true
        val end = source.indexOf('\n', start)
        if (end < 0) break
        start = end + 1
    }
    return false
}

/** Line ends, Markdown's marks, and what autolinks turn into a link: an e-mail's `@`, `://` and `www.`. */
private fun mayStartAPart(source: String, at: Int): Boolean = when (val c = source[at]) {
    '\n', '@' -> true
    '/' -> at > 0 && source[at - 1] == ':'
    '.' -> at > 0 && source[at - 1].lowercaseChar() == 'w'
    else -> c in MARKDOWN_CHARS
}

/**
 * Whether the line at [start] opens too many quotes and lists in each other: by their marks (`>`,
 * `-`, `+`, `*`, `1.`, `1)`), or by its indentation, two columns of which keep one more list open.
 */
private fun opensTooDeep(source: String, start: Int): Boolean {
    var at = start
    var columns = 0
    var marks = 0
    while (at < source.length) {
        val c = source[at]
        when {
            c == ' ' -> columns++
            c == '\t' -> columns += 4
            c == '>' -> marks++
            c in "-+*" && source.getOrNull(at + 1).endsMark() -> marks++
            c in '0'..'9' -> {
                var end = at
                while (end < source.length && end - at < 9 && source[end] in '0'..'9') end++
                if (source.getOrNull(end) != '.' && source.getOrNull(end) != ')' || !source.getOrNull(end + 1).endsMark()) return false
                marks++
                at = end
            }
            else -> return false
        }
        if (marks > MAX_MARKDOWN_DEPTH || columns > MAX_MARKDOWN_COLUMNS) return true
        at++
    }
    return false
}

/** After a list's mark: a space, a tab or the line's end. */
private fun Char?.endsMark(): Boolean = this == null || this == ' ' || this == '\t' || this == '\n'

private const val MAX_MARKDOWN_CHARS = MAX_SHOWN_CHARS + 1
private const val MAX_MARKDOWN_MARKS = 1_000
private const val MAX_MARKDOWN_DEPTH = 16
private const val MAX_MARKDOWN_COLUMNS = 100
