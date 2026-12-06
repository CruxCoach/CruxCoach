package com.cruxcoach.communityclient

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SafeMarkdownTest {
    private val J = "\u2060"

    @Test
    fun images_becomeLinks_soNothingLoadsByItself() {
        assertEquals("see [pixel](https://t.example/p.png?id=1)", SafeMarkdown.withoutImages("see ![pixel](https://t.example/p.png?id=1)"))
        assertEquals("[logo][ref]\n\n[ref]: https://t.example/l.png", SafeMarkdown.withoutImages("![logo][ref]\n\n[ref]: https://t.example/l.png"))
        // Without words, the address is the link text, so the link is not invisible.
        assertEquals("[https://t.example/x.gif](https://t.example/x.gif)", SafeMarkdown.withoutImages("![](https://t.example/x.gif)"))
        assertEquals("[https://t.example/x.gif](<https://t.example/x.gif> \"t\")", SafeMarkdown.withoutImages("![](<https://t.example/x.gif> \"t\")"))
        assertEquals("[a](u) and [b](v)", SafeMarkdown.withoutImages("![a](u) and ![b](v)"))
        assertEquals("[[inner](u)](v)", SafeMarkdown.withoutImages("[![inner](u)](v)"))
    }

    /** Code looks as written; its `![` only gets an invisible word joiner. */
    @Test
    fun codeAndEscapes_lookAsWritten() {
        val text = "inline `![a](u)` and ``x ![b](v) x`` then ![c](w)\n```\n![d](z)\n```\n~~~~md\n![e](y)\n~~~~\n\\![f](q)"
        assertEquals(
            "inline `!$J[a](u)` and ``x !$J[b](v) x`` then [c](w)\n```\n!$J[d](z)\n```\n~~~~md\n!$J[e](y)\n~~~~\n\\!$J[f](q)",
            SafeMarkdown.withoutImages(text),
        )
        assertEquals("```\n!$J[a](u)", SafeMarkdown.withoutImages("```\n![a](u)"))
        // An unmatched backtick is plain text, so the image after it still becomes a link.
        assertEquals("a ` b [c](d)", SafeMarkdown.withoutImages("a ` b ![c](d)"))
        assertEquals("no images here", SafeMarkdown.withoutImages("no images here"))
    }

    /**
     * CommonMark opens an image only at a literal `![`, so none may be left. These inputs got
     * past the line scanner alone (independent review with commonmark-java 0.21.0, the parser
     * compose-richtext uses).
     */
    @Test
    fun noImageSurvives_evenWhereTheScannerMisreadsTheStructure() {
        val inputs = listOf(
            "![](https://evil.example/p.png#![)",
            "`a\nb` ![x](https://evil.example/p.png) `",
            "<https://a.example/`>![x](https://evil.example/p.png)<https://b.example/`>",
            "``` `\n![x](https://evil.example/p.png)",
            "- a\n  ```\n![x](https://evil.example/p.png)",
            "<div>\n```\n</div>\n\n![x](https://evil.example/p.png)",
            // A lone CR ends a line for CommonMark, not for the scanner.
            "```\r```\r![x](https://evil.example/p.png)",
            "`\r\r![x](https://evil.example/p.png)\r\r`",
            // Inline HTML wins over a code span the scanner sees.
            "<a title=\"`\">![x](https://evil.example/p.png)<a title=\"`\">",
            "!![x](https://evil.example/p.png)",
        )
        for (input in inputs) assertFalse(SafeMarkdown.withoutImages(input).contains("!["), input)
    }

    /** Every short string over the characters that matter: no `![` comes out. */
    @Test
    fun noImageSurvives_inAnyShortInput() {
        val alphabet = listOf('!', '[', ']', '(', ')', '`', '~', '\\', '\n', '\r', '<', 'a')
        fun visit(prefix: String) {
            if (prefix.contains("![")) assertFalse(SafeMarkdown.withoutImages(prefix).contains("!["), prefix)
            if (prefix.length < 5) alphabet.forEach { visit(prefix + it) }
        }
        visit("")
    }

    @Test
    fun onlyOrdinaryLinks_areHandedToAnotherApp() {
        assertTrue(SafeMarkdown.isOpenable("https://cruxcoach.org"))
        assertTrue(SafeMarkdown.isOpenable("HTTP://example.org"))
        assertTrue(SafeMarkdown.isOpenable("mailto:someone@example.org"))
        assertFalse(SafeMarkdown.isOpenable("buzz://channel/123"))
        assertFalse(SafeMarkdown.isOpenable("intent://x#Intent;end"))
        assertFalse(SafeMarkdown.isOpenable("javascript:alert(1)"))
        assertFalse(SafeMarkdown.isOpenable("no-scheme"))
    }
}
