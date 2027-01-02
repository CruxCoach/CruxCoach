package com.cruxcoach.android.communityclient

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import com.halilibo.richtext.markdown.Markdown
import com.halilibo.richtext.ui.material3.RichText
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.roundToInt
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * A line of plain words is drawn in the row's first frame, at its full height and exactly as the
 * Markdown renderer draws it; everything that may be Markdown still goes to the renderer, which
 * parses it a frame later. Invented words, no network.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "de-w411dp-h891dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CommunityMarkdownFirstFrameTest {
    @get:Rule val compose = createComposeRule()

    private val plainLines = listOf(
        "Hallo zusammen, wer kommt morgen?",
        "5 Uhr? Ja (vielleicht).",
        "Grade 6b+ ist schwer!",
        "Café – Übersicht: 12:30 Uhr",
        "C# und F# 😀",
        "\"Zitat\" und 'so', 100 % sicher",
        "Ein langer Satz über das Bouldern an der Wand, der mehr als eine Zeile braucht und deshalb umbricht, wie lange Nachrichten es tun.",
        // Device round 3c, G3c-2: a mention's row was empty in its first frame, as for Markdown.
        "@Mira kommst du morgen?",
        "Bin um 7 da @Jonas Kraft @Mira",
        "Wer kommt? @Kai.B",
    )

    @Test
    fun linesOfPlainWords_areReadAsPlain() {
        plainLines.forEach { assertTrue(isPlainParagraph(it), it) }
    }

    /** Markdown within a line, block marks at its start, autolinks, line breaks, space at the ends, and the cautious misses. */
    @Test
    fun whatMayBeMarkdown_goesToTheRenderer() {
        listOf(
            "**fett**", "_kursiv_", "a*b", "`code`", "[Link](https://example.org)", "<b>fett</b>", "Tom &amp; Jerry", "a\\b",
            "~~weg~~", "a|b", "kai@example.org", "@Mira kai@example.org", "(@Mira)", "Mail an x@y.de", "@@Mira", "https://example.org", "siehe WWW.example.org", "# Titel", "#Titel", "- Punkt",
            "+ Punkt", "= x", "1. Punkt", "2) Punkt", "2.5 Stunden", "> Zitat", "---", " eingerückt", "Ende ", "zwei\nZeilen",
            "Tab\tTab", "", " ", "x\u0000y", "Bild !⁠[x](y)",
        ).forEach { assertFalse(isPlainParagraph(it), it) }
    }

    /** Pixel for pixel what the renderer's Markdown draws for the same line, wrapped lines and emoji included. */
    @Test
    fun aPlainLine_looksExactlyAsMarkdownDrawsIt() {
        var view: View? = null
        compose.setContent {
            view = LocalView.current
            MaterialTheme {
                Column {
                    plainLines.forEachIndexed { i, line ->
                        RichText(Modifier.width(280.dp).testTag("markdown-$i")) { Markdown(line) }
                        RichText(Modifier.width(280.dp).testTag("plain-$i")) { CommunityMarkdown(line) }
                    }
                }
            }
        }
        // The renderer parses a frame later: wait until it shows its last line too.
        compose.waitUntil(10_000) { compose.onAllNodes(hasText(plainLines.last()), useUnmergedTree = true).fetchSemanticsNodes().size == 2 }
        compose.waitForIdle()
        val screen = compose.runOnIdle {
            val root = requireNotNull(view)
            Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888).also { root.draw(Canvas(it)) }
        }
        plainLines.indices.forEach { i ->
            val markdown = pixels(screen, "markdown-$i")
            val plain = pixels(screen, "plain-$i")
            assertEquals(markdown.first, plain.first, "size: ${plainLines[i]}")
            assertTrue(markdown.second.toSet().size > 1, "Markdown drew nothing: ${plainLines[i]}")
            assertTrue(markdown.second.contentEquals(plain.second), "pixels differ: ${plainLines[i]}")
        }
        screen.recycle()
    }

    /**
     * In a lazy list, as in a room: the plain line has its height in its first layout and keeps
     * it; the line with Markdown is empty in its first layout and grows once it is parsed.
     */
    @Test
    fun aPlainLine_hasItsHeightInItsFirstLayout_markdownOnlyAfterItsParse() {
        val plain = "Wer kommt morgen an die Wand?"
        val markdown = "Wer kommt **morgen** an die Wand?"
        val heights = mapOf(plain to mutableListOf<Int>(), markdown to mutableListOf())
        compose.setContent {
            MaterialTheme {
                LazyColumn {
                    items(listOf(plain, markdown)) { line ->
                        RichText(Modifier.onSizeChanged { heights.getValue(line) += it.height }) { CommunityMarkdown(line) }
                    }
                }
            }
        }
        compose.waitUntil(10_000) { heights.getValue(markdown).lastOrNull()?.let { it > 0 } == true }
        compose.waitForIdle()
        val plainHeights = heights.getValue(plain)
        val markdownHeights = heights.getValue(markdown)
        assertEquals(1, plainHeights.size, "plain: $plainHeights")
        assertTrue(plainHeights.single() > 0, "plain: $plainHeights")
        assertEquals(0, markdownHeights.first(), "Markdown: $markdownHeights")
        assertTrue(markdownHeights.last() > 0, "Markdown: $markdownHeights")
    }

    /** The size and pixels of the node tagged [tag] on [screen]. */
    private fun pixels(screen: Bitmap, tag: String): Pair<Pair<Int, Int>, IntArray> {
        val bounds = compose.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot
        val left = bounds.left.roundToInt()
        val top = bounds.top.roundToInt()
        val width = bounds.width.roundToInt()
        val height = bounds.height.roundToInt()
        val out = IntArray(width * height)
        screen.getPixels(out, 0, width, left, top, width, height)
        return (width to height) to out
    }
}
