package com.cruxcoach.android.communityclient

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import com.halilibo.richtext.ui.material3.RichText
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Messages the relay lets through (256 KB) that are too deep or have too many parts for the
 * Markdown renderer, which calls itself for every level and for every part: they show as plain
 * text instead of ending the app. Ordinary Markdown still goes to the renderer. Invented texts.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "en-w411dp-h891dp-xhdpi")
class CommunityHostileMarkdownTest {
    @get:Rule val compose = createComposeRule()

    private val hostile = mapOf(
        "quotes in quotes" to ">".repeat(5_000) + " end-of-message",
        "lists in lists" to "- ".repeat(5_000) + "end-of-message",
        "numbered lists in lists" to "1. ".repeat(5_000) + "end-of-message",
        "short lines" to "a\n".repeat(9_000) + "end-of-message",
        "emphasis in emphasis" to "**".repeat(4_000) + "end-of-message" + "**".repeat(4_000),
        "e-mail addresses" to "a@b.cc ".repeat(2_500) + "end-of-message",
        "web addresses" to "www.a.cc ".repeat(2_100) + "end-of-message",
        "lists by indentation" to (0 until 90).joinToString("\n") { "  ".repeat(it) + "- a" } + "\nend-of-message",
    )

    @Test
    fun whatTheRendererCannotTake_isFoundBeforeIt() {
        for ((name, text) in hostile) assertTrue(isTooMuchMarkdown(text), name)
        assertTrue(isTooMuchMarkdown("a@b.example ".repeat(20_000)), "long")
    }

    @Test
    fun ordinaryMessages_stayMarkdown() {
        listOf(
            "**bold** and [a link](https://example.org)",
            "> quote\n>> answer\n>>> answer to that",
            "- a\n  - b\n    - c\n      1. d",
            "---------------------------------------",
            "| a | b |\n|---|---|\n" + "| 1 | 2 |\n".repeat(100),
            "```\n" + "    at some.Method(File.kt:12)\n".repeat(200) + "```",
            "A long report. ".repeat(1_000),
        ).forEach { assertFalse(isTooMuchMarkdown(it), it.take(40)) }
    }

    @Test
    fun hostileMessages_showAsTextAndDoNotEndTheApp() {
        compose.setContent {
            MaterialTheme { Column { hostile.values.forEach { RichText(Modifier.width(300.dp)) { CommunityMarkdown(it) } } } }
        }
        compose.waitUntil(20_000) { compose.onAllNodes(hasText("end-of-message", substring = true)).fetchSemanticsNodes().size == hostile.size }
    }

    /** The limits are only right if the renderer takes what is just below them, and in time. */
    @Test
    fun justBelowTheLimits_theRendererHolds() {
        val allowed = listOf(
            "a\n".repeat(1_900) + "end-of-message",
            ">".repeat(16) + " end-of-message",
            "- ".repeat(16) + "end-of-message",
            (0 until 50).joinToString("\n") { "  ".repeat(it) + "- a" } + " end-of-message",
            "*a ".repeat(950) + "end-of-message" + "*".repeat(950),
            "a@b.cc ".repeat(1_900) + "end-of-message",
            "[a](https://a.example) ".repeat(600) + "end-of-message",
        )
        allowed.forEach { assertFalse(isTooMuchMarkdown(it), it.take(40)) }
        var shown by mutableStateOf("")
        compose.setContent { MaterialTheme { RichText(Modifier.width(300.dp)) { CommunityMarkdown(shown) } } }
        for (text in allowed) {
            compose.runOnIdle { shown = text }
            compose.waitUntil(30_000) { compose.onAllNodes(hasText("end-of-message", substring = true)).fetchSemanticsNodes().isNotEmpty() }
            compose.runOnIdle { shown = "" }
            compose.waitUntil(30_000) { compose.onAllNodes(hasText("end-of-message", substring = true)).fetchSemanticsNodes().isEmpty() }
        }
    }

    @Test
    fun aRowShowsTheStartOfAVeryLongMessage() {
        assertEquals("short", shownMessageText("short"))
        val shown = shownMessageText("a".repeat(250_000))
        assertTrue(shown.length <= MAX_SHOWN_CHARS + 1 && shown.endsWith("…"))
        assertFalse(shownMessageText("a".repeat(MAX_SHOWN_CHARS - 1) + "\uD83D\uDE00".repeat(10)).dropLast(1).last().isHighSurrogate(), "no half emoji")
    }

    @Test
    fun searchResults_readAHostileMessageInTime() {
        val start = System.nanoTime()
        listOf("![", "[", "[](", "<http:", "\n").forEach { plainText(it.repeat(250_000 / it.length)) }
        val seconds = (System.nanoTime() - start) / 1e9
        assertTrue(seconds < 10, "took $seconds s")
    }

    @Test
    fun forumTitles_readAHostileTopicInTime() {
        val start = System.nanoTime()
        listOf("![", "[", "[](", "<http:", "\n", ">", "- ", "**", "_a", "`", "\\", "||a", "# ").forEach { topicTitle(it.repeat(250_000 / it.length)) }
        val seconds = (System.nanoTime() - start) / 1e9
        assertTrue(seconds < 20, "took $seconds s")
    }
}
