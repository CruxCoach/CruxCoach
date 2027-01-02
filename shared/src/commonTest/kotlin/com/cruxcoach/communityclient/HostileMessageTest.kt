package com.cruxcoach.communityclient

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTime

/**
 * Messages of the size the relay lets through (256 KB), made to be slow or deep for the patterns that
 * read them. These run for a room's rows, the list's previews and notifications, so one such
 * message must neither throw nor take long. Invented texts, no network.
 */
class HostileMessageTest {
    private val endpoint = CommunityEndpoint("community.example.org")
    private val hash = "ab".repeat(32)
    private val url = "https://community.example.org/media/$hash.png"
    private val imeta = listOf(listOf("imeta", "url $url", "m image/png", "x $hash"))

    /** Generous for a slow test machine: linear work takes milliseconds, the quadratic patterns took minutes. */
    private val limit: Duration = 5.seconds

    private val hostile = mapOf(
        "images opened" to "![".repeat(SIZE / 2),
        "links opened" to "[".repeat(SIZE),
        "targets opened" to "[](".repeat(SIZE / 3),
        "autolinks opened" to "<http:".repeat(SIZE / 6),
        "quotes" to ">".repeat(SIZE),
        "empty lines" to "\n".repeat(SIZE),
        "spoilers opened" to "||a".repeat(SIZE / 3),
        "one word" to "a".repeat(SIZE),
    )

    @Test
    fun aVeryLongLinkLabel_besideAnAttachment_isNoError() {
        val content = "[" + "a".repeat(SIZE) + " " + url
        val media = MessageMedia.of(content, imeta, endpoint)
        assertEquals(1, media.attachments.size)
        assertEquals(content, media.text, "no link to the attachment: the text stays")
        OutgoingMedia.editedContent("new", content, imeta, endpoint)
        assertEquals("", MessageMedia.of("![" + "a".repeat(500) + "](" + url + ")", imeta, endpoint).text, "a long label still leaves with its link")
    }

    @Test
    fun excerpts_takeNoTimeAndDoNotThrow() {
        for ((name, content) in hostile) {
            val took = measureTime { assertTrue(NotifyText.excerpt(content, imeta, endpoint).text.length <= NotifyText.MAX_CHARS, name) }
            assertTrue(took < limit, "$name took $took")
        }
    }

    @Test
    fun aSpoilerLongerThanWhatIsRead_staysHidden() {
        assertEquals("Beta: …", NotifyText.excerpt("Beta: ||" + "secret ".repeat(5_000) + "||", emptyList(), endpoint).text)
    }

    @Test
    fun linksAsText_isLinearAndReadsAsBefore() {
        for ((name, content) in hostile) {
            val took = measureTime { MarkdownLinks.toText(content, imageWords = false) }
            assertTrue(took < limit, "$name took $took")
        }
        assertEquals("see topo and   end", MarkdownLinks.toText("see [topo](https://a.example) and ![pic](https://a.example/p.png) end", imageWords = false))
        assertEquals("see topo and pic end", MarkdownLinks.toText("see [topo](https://a.example) and ![pic](https://a.example/p.png) end", imageWords = true))
        assertEquals("pic", MarkdownLinks.toText("[![pic](https://a.example/p.png)](https://a.example)", imageWords = true))
        assertEquals("[a] (b) [c", MarkdownLinks.toText("[a] (b) [c", imageWords = true))
    }

    private companion object {
        const val SIZE = 250_000
    }
}
