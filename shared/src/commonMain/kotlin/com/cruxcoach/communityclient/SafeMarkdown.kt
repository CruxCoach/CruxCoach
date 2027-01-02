package com.cruxcoach.communityclient

/**
 * Markdown that other people wrote, made safe to render: nothing loads by itself, and a tap
 * hands only ordinary links to another app.
 */
object SafeMarkdown {
    /** Link schemes a tap may hand to the browser or the mail app. */
    private val OPENABLE_SCHEMES = setOf("https", "http", "mailto")

    fun isOpenable(url: String): Boolean = url.substringBefore(':', "").lowercase() in OPENABLE_SCHEMES

    /**
     * Turns every image (`![alt](url)`, `![alt][ref]`) into a link, so the renderer fetches
     * nothing until someone taps it: an image from any host would tell that host who reads the
     * room, and when. An image without words shows its address instead. Code the line scanner
     * recognises (fences at the start of a line, code spans within one line) looks as written.
     * Code it misses (fences inside quotes or lists, indented code, code spans over two lines)
     * may show images rewritten as links; where it misreads text as code, an image may show as
     * `!` plus its link. Either only changes how the text reads.
     *
     * The rewrite below only makes the result read well; it does not decide safety. CommonMark
     * opens an image only at a literal `![`, so the last step breaks every one that is left,
     * wherever it is (also in code, which a line scanner cannot always tell apart), with an
     * invisible word joiner. No image can survive that, whatever the input.
     */
    fun withoutImages(markdown: String): String {
        if (!markdown.contains("![")) return markdown
        val out = StringBuilder(markdown.length)
        var fence: String? = null
        markdown.split('\n').forEachIndexed { index, line ->
            if (index > 0) out.append('\n')
            val trimmed = line.trimStart(' ')
            val leading = line.length - trimmed.length
            val marker = if (leading <= 3) fenceMarker(trimmed) else null
            when {
                fence != null -> {
                    out.append(line)
                    if (marker != null && marker.first() == fence!!.first() && marker.length >= fence!!.length &&
                        trimmed.removePrefix(marker).isBlank()
                    ) {
                        fence = null
                    }
                }
                marker != null -> {
                    out.append(line)
                    fence = marker
                }
                else -> appendWithoutImages(line, out)
            }
        }
        return out.toString().replace("![", BROKEN_IMAGE_OPENER)
    }

    /** `!`, a word joiner (U+2060, invisible) and `[`: reads like `![`, opens no image. */
    private const val BROKEN_IMAGE_OPENER = "!\u2060["


    private fun backtickRuns(line: String): Map<Int, ArrayDeque<Int>> {
        val runs = HashMap<Int, ArrayDeque<Int>>()
        var i = line.indexOf('`')
        while (i >= 0) {
            var j = i
            while (j < line.length && line[j] == '`') j++
            runs.getOrPut(j - i) { ArrayDeque() }.addLast(i)
            i = line.indexOf('`', j)
        }
        return runs
    }

    /** The run of three or more backticks or tildes that opens or closes a fenced code block, if any. */
    internal fun fenceMarker(trimmed: String): String? {
        val c = trimmed.firstOrNull() ?: return null
        if (c != '`' && c != '~') return null
        val run = trimmed.takeWhile { it == c }
        return run.takeIf { it.length >= 3 }
    }

    /**
     * One line, in time and output linear in its length: a message may hold 256 KB in one line,
     * and this runs while the row is composed. Closing backtick runs come from one pass over the
     * line; the searches for `)` and for the next `![](` are not repeated; and the target of an
     * `![](` is read only up to the next `![](`, so no two of them read the same characters.
     */
    private fun appendWithoutImages(line: String, out: StringBuilder) {
        // Maximal backtick runs by length, their starts ascending; read front to back only.
        val runs = backtickRuns(line)
        // The next `)` and the next `![](` at or after the last position asked for: -2 unknown, -1 none.
        var closeParen = -2
        var nextImage = -2
        var i = 0
        while (i < line.length) {
            val c = line[i]
            if (c == '\\' && i + 1 < line.length) {
                // An escaped character stays as it is, so `\![` remains plain text.
                out.append(c).append(line[i + 1])
                i += 2
                continue
            }
            if (c == '`') {
                var j = i
                while (j < line.length && line[j] == '`') j++
                val length = j - i
                // As in CommonMark: the span closes at the next run of exactly this length.
                val starts = runs[length]
                while (starts != null && starts.isNotEmpty() && starts.first() < j) starts.removeFirst()
                val close = starts?.firstOrNull()
                if (close != null) {
                    out.append(line, i, close + length)
                    i = close + length
                } else {
                    out.append(line, i, j)
                    i = j
                }
                continue
            }
            if (c == '!' && line.startsWith("![", i)) {
                if (line.startsWith("![](", i)) {
                    if (closeParen != -1 && closeParen < i + 4) closeParen = line.indexOf(')', i + 4)
                    if (nextImage != -1 && nextImage < i + 4) nextImage = line.indexOf("![](", i + 4)
                    // The first word after `![](`, before the `)` and never past the next `![](`.
                    val limit = if (closeParen < 0) -1 else if (nextImage < 0) closeParen else minOf(closeParen, nextImage)
                    var start = i + 4
                    while (start < limit && line[start].isWhitespace()) start++
                    var end = start
                    while (end < limit && !line[end].isWhitespace()) end++
                    val target = if (end > start) line.substring(start, end).removeSurrounding("<", ">") else ""
                    if (target.isNotEmpty()) {
                        out.append('[').append(target.replace("]", "\\]")).append("](")
                        i += 4
                        continue
                    }
                }
                // Dropping the "!" leaves the same text and target as a link.
                i += 1
                continue
            }
            out.append(c)
            i += 1
        }
    }
}
