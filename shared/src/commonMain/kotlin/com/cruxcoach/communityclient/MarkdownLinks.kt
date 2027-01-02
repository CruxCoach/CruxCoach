package com.cruxcoach.communityclient

/**
 * Markdown links and images as plain text, in time linear in the text's length. A pattern such as
 * `\[([^\]]*)]\([^)]*\)` reads to the end again from every `[` without a partner: seconds to
 * minutes for one message of 256 KB, which the relay lets through.
 */
object MarkdownLinks {
    /** [markdown] with links as their words, and images as theirs ([imageWords]) or as a space. */
    fun toText(markdown: String, imageWords: Boolean): String =
        replace(replace(markdown, image = true, words = imageWords), image = false, words = true)

    /** The words run to the first `]`, the address right after it to the first `)`. */
    private fun replace(text: String, image: Boolean, words: Boolean): String {
        val opener = if (image) "![" else "["
        var open = text.indexOf(opener)
        if (open < 0) return text
        val out = StringBuilder(text.length)
        var copied = 0
        // The next `]` and `)` at or after the place last asked for; both only move forward.
        var bracket = -1
        var paren = -1
        while (open >= 0) {
            val from = open + opener.length
            if (bracket < from) bracket = text.indexOf(']', from)
            if (bracket < 0) break
            var next = from
            if (text.startsWith("(", bracket + 1)) {
                if (paren < bracket + 2) paren = text.indexOf(')', bracket + 2)
                if (paren < 0) break
                out.append(text, copied, open)
                if (words) out.append(text, from, bracket) else out.append(' ')
                copied = paren + 1
                next = copied
            }
            open = text.indexOf(opener, next)
        }
        return out.append(text, copied, text.length).toString()
    }
}
