package com.cruxcoach.communityclient

import com.cruxcoach.communityclient.CommunityTestEvents.ALICE
import com.cruxcoach.communityclient.CommunityTestEvents.BOB
import com.cruxcoach.communityclient.CommunityTestEvents.CHANNEL
import com.cruxcoach.communityclient.CommunityTestEvents.event
import com.cruxcoach.communityclient.CommunityTestEvents.id
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MentionsTest {

    @Test
    fun queryAt_findsTheAtTheUserIsTyping() {
        assertEquals(MentionQuery(0, ""), Mentions.queryAt("@", 1))
        assertEquals(MentionQuery(6, "Al"), Mentions.queryAt("hello @Al", 9))
        assertEquals(MentionQuery(6, "A"), Mentions.queryAt("hello @Al", 8))
        // Not after a word (an e-mail address), not across a space, not after the cursor.
        assertNull(Mentions.queryAt("mail me@host", 12))
        assertNull(Mentions.queryAt("@Al ice", 7))
        assertNull(Mentions.queryAt("hello", 5))
        assertNull(Mentions.queryAt("@Al", 0))
    }

    @Test
    fun candidates_putNamesThatStartWithTheQueryFirst() {
        val members = listOf(
            MentionCandidate("c".repeat(64), "Mia"),
            MentionCandidate(ALICE, "Alice"),
            MentionCandidate(BOB, "Kalia"),
        )
        assertEquals(listOf("Alice", "Kalia"), Mentions.candidates(members, "al").map { it.label })
        assertEquals(listOf("Alice", "Kalia", "Mia"), Mentions.candidates(members, "").map { it.label })
        assertEquals(1, Mentions.candidates(members, "", limit = 1).size)
    }

    @Test
    fun recipients_keepOnlyMembersStillNamedInTheText() {
        val alice = MentionCandidate(ALICE, "Alice")
        val bob = MentionCandidate(BOB, "Bob")
        val stranger = MentionCandidate("d".repeat(64), "Stranger")
        val members = setOf(ALICE, BOB)
        assertEquals(listOf(ALICE), Mentions.recipients("hi @Alice", listOf(alice, bob), members))
        assertEquals(listOf(ALICE, BOB), Mentions.recipients("@Alice and @Bob", listOf(alice, bob, alice), members))
        // A picked person who is not in the room is not tagged: the relay would refuse the message.
        assertEquals(emptyList(), Mentions.recipients("@Stranger", listOf(stranger), members))
        // A shorter name inside a longer one does not count.
        assertEquals(listOf(BOB), Mentions.recipients("@Bobby and @Bob.", listOf(MentionCandidate(ALICE, "Bobb"), bob), members))
        // An `@` inside a word is no mention: an address names no one.
        assertEquals(emptyList(), Mentions.recipients("write to info@Bob.de", listOf(bob), members))
        assertEquals(listOf(BOB), Mentions.recipients("(\n@Bob", listOf(bob), members))
        val many = (1..40).map { MentionCandidate(it.toString(16).padStart(64, '0'), "p$it") }
        val text = many.joinToString(" ") { "@" + it.label }
        assertEquals(MAX_MENTIONS, Mentions.recipients(text, many, many.map { it.pubkey }.toSet()).size)
    }

    /** A display name is inserted as plain words: no link, no formatting, no second line, no `@`. */
    @Test
    fun safeLabel_dropsWhatMarkdownOrAutolinksWouldRead() {
        assertEquals("Modshttpsphish.example", Mentions.safeLabel("[Mods](https://phish.example)"))
        assertEquals("wwwphish.example", Mentions.safeLabel("www.phish.example"))
        assertEquals("a-WWWphish.de x_wwwy", Mentions.safeLabel("a-WWW..phish.de x_www.y"), "no www. anywhere")
        assertEquals("Anna Berg", Mentions.safeLabel("  **Anna**\n\n# Berg  "))
        // Ordinary names stay as the Buzz apps know them, so they still link the mention.
        assertEquals("J. O'Neil-Smith", Mentions.safeLabel("J. O'Neil-Smith"))
        assertEquals("anna_b", Mentions.safeLabel("anna_b"))
        assertEquals("x", Mentions.safeLabel("_x_"), "an underscore at a word edge could open emphasis")
        assertEquals("ab", Mentions.safeLabel("a@b"))
        assertEquals("", Mentions.safeLabel("`*_~"))
        assertEquals("evil", Mentions.safeLabel("\u202Eevil"))
        assertEquals(40, Mentions.safeLabel("x".repeat(100)).length)
        assertEquals("Zoë 🧗", Mentions.safeLabel("Zoë 🧗"))
        assertEquals("x".repeat(39), Mentions.safeLabel("x".repeat(39) + "🧗"), "half an emoji is dropped")
    }

    @Test
    fun edits_tagWhomTheirTextMentions() {
        val target = id(10)
        val edit = CommunityEventTemplates.edit(CHANNEL, target, "now with @Bob", 1_000, mentions = listOf(BOB, BOB))
        // Desktop binds names in a marked edit to two-field `mention` tags only, so each person is named.
        assertEquals(
            listOf(listOf("h", CHANNEL), listOf("e", target), listOf("p", BOB), listOf("mention", BOB), listOf("buzz:mention-snapshot")),
            edit.tags,
        )
        // A broadcast reply stays one: the Buzz phone app reads an edit's tags as the message's.
        val broadcastEdit = CommunityEventTemplates.edit(CHANNEL, target, "x", 1_000, broadcast = true)
        assertTrue(listOf("broadcast", "1") in broadcastEdit.tags)

        // Attachments, reference-only mentions and custom emoji come along, other tags do not.
        val imeta = listOf("imeta", "url https://community.cruxcoach.org/media/${"a".repeat(64)}.jpg", "m image/jpeg")
        // The marker of an earlier edit is not repeated: the edit adds its own, once. Agent-address
        // mentions stay on the original (desktop keeps them there), so the edit leaves them out.
        val carried = listOf(
            imeta, listOf("mention", ALICE), listOf("emoji", "crux", "https://x.example/e.png"),
            listOf("e", id(12)), listOf("h", "other"), listOf("buzz:mention-snapshot"), listOf("mention", BOB, "agent-address"),
        )
        val keeping = CommunityEventTemplates.edit(CHANNEL, target, "x", 1_000, mentions = listOf(BOB), carried = carried)
        assertEquals(
            listOf(
                listOf("h", CHANNEL), listOf("e", target), listOf("p", BOB), imeta,
                listOf("emoji", "crux", "https://x.example/e.png"), listOf("mention", BOB), listOf("mention", ALICE),
                listOf("buzz:mention-snapshot"),
            ),
            keeping.tags,
        )

        // A name added in an edit counts as a mention of the message; one in the original stays.
        val message = CommunityMessage.fromEvent(event(9, listOf(listOf("h", CHANNEL), listOf("p", ALICE)), "hi @Alice", id = target))!!
        val applied = applyAux(
            listOf(message),
            listOf(event(40003, listOf(listOf("h", CHANNEL), listOf("e", target), listOf("p", BOB)), "hi @Alice and @Bob", id = id(11), createdAt = message.createdAt + 1)),
        ).single()
        assertEquals(listOf(ALICE, BOB), applied.mentions)
        assertEquals("hi @Alice and @Bob", applied.displayContent)
    }

    /** A row keeps the tags an edit must repeat, from the newest version: the newest edit supplies the attachments. */
    @Test
    fun rows_keepTheTagsAnEditRepeats() {
        val target = id(20)
        val photo = listOf("imeta", "url https://community.cruxcoach.org/media/${"b".repeat(64)}.png", "m image/png")
        val message = CommunityMessage.fromEvent(event(9, listOf(listOf("h", CHANNEL), photo, listOf("p", BOB)), "look", id = target))!!
        assertEquals(listOf(photo), message.carriedTags)
        val other = listOf("imeta", "url https://community.cruxcoach.org/media/${"c".repeat(64)}.png", "m image/png")
        val edited = applyAux(
            listOf(message),
            listOf(event(40003, listOf(listOf("h", CHANNEL), listOf("e", target), other), "look again", id = id(21), createdAt = message.createdAt + 1)),
        ).single()
        assertEquals(listOf(other), edited.carriedTags)
    }

    /** The carried tags follow Buzz desktop's edit overlay, so a CruxCoach edit repeats what desktop shows. */
    @Test
    fun carriedTags_followDesktopsEditOverlay() {
        val emoji = listOf("emoji", "crux", "https://x.example/e.png")
        val agent = listOf("mention", ALICE, "agent-address")
        val original = listOf(listOf("mention", ALICE), emoji, agent)
        // A phone edit (no marker, no emoji): names and emoji of the original stay.
        assertEquals(original + listOf(listOf("mention", BOB)), overlayCarriedTags(original, listOf(listOf("h", CHANNEL), listOf("mention", BOB))))
        // A marked edit: its names replace the original's, except agent-address ones; its emoji replace too.
        val other = listOf("emoji", "boulder", "https://x.example/b.png")
        assertEquals(
            listOf(agent, other, listOf("mention", BOB)),
            overlayCarriedTags(original, listOf(other, listOf("mention", BOB), listOf("buzz:mention-snapshot"))),
        )
    }
}
