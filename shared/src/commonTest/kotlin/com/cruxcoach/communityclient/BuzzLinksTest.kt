package com.cruxcoach.communityclient

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Link shapes from the Buzz apps at d676c7b (deep_link.dart, channelLink.ts, buzz-cli links.rs). */
class BuzzLinksTest {
    private val room = "25c301df-eb4f-5c91-86d9-8f451b237904"
    private val id = "ab".repeat(32)
    private val root = "cd".repeat(32)

    @Test
    fun channelLink() {
        assertEquals(BuzzLink.Channel(room), BuzzLinks.parse("buzz://channel/$room"))
        assertEquals(BuzzLink.Channel(room), BuzzLinks.parse("BUZZ://channel/${room.uppercase()}"))
    }

    @Test
    fun desktopChannelLinkWithMessage() {
        assertEquals(BuzzLink.Channel(room, id), BuzzLinks.parse("buzz://channel/$room/$id"))
    }

    @Test
    fun messageLink_withAndWithoutThread() {
        assertEquals(BuzzLink.Message(room, id), BuzzLinks.parse("buzz://message?channel=$room&id=$id"))
        assertEquals(BuzzLink.Message(room, id, root), BuzzLinks.parse("buzz://message?id=$id&thread=$root&channel=$room"))
    }

    @Test
    fun knownFormsThisClientDoesNotOpen() {
        assertEquals(BuzzLink.Unsupported("join"), BuzzLinks.parse("buzz://join?relay=wss://relay.example&code=abc"))
        assertEquals(BuzzLink.Unsupported("pr"), BuzzLinks.parse("buzz://pr?repo=x&number=1"))
        assertEquals(BuzzLink.Unsupported("add-community"), BuzzLinks.parse("buzz://add-community?relay=wss://relay.example"))
    }

    @Test
    fun malformedLinksAreInvalid() {
        listOf(
            "buzz://channel/not-a-uuid",
            "buzz://channel/$room?x=1",
            "buzz://channel/$room#top",
            "buzz://channel/",
            "buzz://channel/$room/$id/extra",
            "buzz://channel/$room/short",
            "buzz://user@channel/$room",
            "buzz://channel:80/$room",
            "buzz://message?channel=$room",
            "buzz://message?channel=$room&id=$id&id=$id",
            "buzz://message?channel=$room&id=$id&foo=1",
            "buzz://message?channel=$room&id=$id&thread=xyz",
            "buzz://message/x?channel=$room&id=$id",
            "buzz://settings",
            "buzz://",
            "https://example.org",
        ).forEach { assertEquals(BuzzLink.Invalid, BuzzLinks.parse(it), it) }
    }

    @Test
    fun linkify_namesKnownRooms_andWrapsTheRest() {
        val names = mapOf(room to "welcome-everyone")
        val label: (BuzzLink) -> String? = { (it as? BuzzLink.Channel)?.let { c -> names[c.channelId]?.let { n -> "#$n" } } }
        val other = "9b353519-f4fe-4757-aef4-bec6cc0ae54c"
        assertEquals(
            "Start in [\\#welcome\\-everyone](buzz://channel/$room). Then <buzz://channel/$other>!",
            BuzzLinks.linkify("Start in buzz://channel/$room. Then buzz://channel/$other!", label),
        )
    }

    @Test
    fun linkify_leavesLinksAndCodeAlone() {
        val text = listOf(
            "[here](buzz://channel/$room) <buzz://channel/$room>",
            "`buzz://channel/$room`",
            "```",
            "buzz://channel/$room",
            "```",
            "    buzz://channel/$room",
        ).joinToString("\n")
        assertEquals(text, BuzzLinks.linkify(text) { "#x" })
    }

    @Test
    fun linkify_keepsQueryLinksWhole() {
        val url = "buzz://message?channel=$room&id=$id"
        assertEquals("see <$url>, ok", BuzzLinks.linkify("see $url, ok"))
    }

    @Test
    fun linkify_longLines_inLinearTime() {
        // 100 000 code spans in one line: copying or searching the rest of the line per span would take minutes.
        val line = "`a` ".repeat(50_000) + "buzz://channel/$room " + "`".repeat(3) + "x".repeat(100_000)
        val out = BuzzLinks.linkify(line)
        assertTrue(out.contains("<buzz://channel/$room>"))
        assertEquals(line.length + 2, out.length)
    }

    @Test
    fun linkifiedTextCannotOpenAnImage() {
        val out = SafeMarkdown.withoutImages(BuzzLinks.linkify("!buzz://channel/$room") { "#room" })
        assertTrue("![" !in out, out)
    }
}
