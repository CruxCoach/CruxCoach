package com.cruxcoach.communityclient

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SafeMarkdownTest {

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

    @Test
    fun codeAndEscapes_stayAsWritten() {
        val text = "inline `![a](u)` and ``x ![b](v) x`` then ![c](w)\n```\n![d](z)\n```\n~~~~md\n![e](y)\n~~~~\n\\![f](q)"
        assertEquals(
            "inline `![a](u)` and ``x ![b](v) x`` then [c](w)\n```\n![d](z)\n```\n~~~~md\n![e](y)\n~~~~\n\\![f](q)",
            SafeMarkdown.withoutImages(text),
        )
        // An unclosed fence keeps the rest as code, as CommonMark does; nothing in it renders as an image anyway.
        assertEquals("```\n![a](u)", SafeMarkdown.withoutImages("```\n![a](u)"))
        // An unmatched backtick is plain text, so the image after it still becomes a link.
        assertEquals("a ` b [c](d)", SafeMarkdown.withoutImages("a ` b ![c](d)"))
        assertEquals("no images here", SafeMarkdown.withoutImages("no images here"))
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
