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
     * recognises (fences at the start of a line, code spans within one line) looks as written;
     * in code it misses (a fence inside a quote, a code span over two lines) an image's `!` may
     * go, which only changes how that code reads.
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


    /** The run of three or more backticks or tildes that opens or closes a fenced code block, if any. */
    private fun fenceMarker(trimmed: String): String? {
        val c = trimmed.firstOrNull() ?: return null
        if (c != '`' && c != '~') return null
        val run = trimmed.takeWhile { it == c }
        return run.takeIf { it.length >= 3 }
    }

    private fun appendWithoutImages(line: String, out: StringBuilder) {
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
                val run = line.substring(i).takeWhile { it == '`' }
                val close = line.indexOf(run, i + run.length).takeIf { it >= 0 && !line.startsWith(run + "`", it) }
                if (close != null) {
                    out.append(line, i, close + run.length)
                    i = close + run.length
                } else {
                    out.append(run)
                    i += run.length
                }
                continue
            }
            if (c == '!' && line.startsWith("![", i)) {
                if (line.startsWith("![](", i)) {
                    val end = line.indexOf(')', i + 4)
                    val target = if (end > 0) line.substring(i + 4, end).trim().substringBefore(' ').removeSurrounding("<", ">") else ""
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
