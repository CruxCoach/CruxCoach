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

    /** "@Kai W" stays open while it is the start of a name; a whole name and a space is ordinary text. */
    @Test
    fun queryAt_followsANameWithASpace() {
        val names = listOf("Kai Weber", "Mira")
        assertEquals(MentionQuery(3, "Kai "), Mentions.queryAt("hi @Kai ", 8, names))
        assertEquals(MentionQuery(3, "kai we"), Mentions.queryAt("hi @kai we", 10, names))
        assertNull(Mentions.queryAt("hi @Kai wo", 10, names), "no name starts like that")
        assertNull(Mentions.queryAt("hi @Mira ", 9, names), "a whole name and a space")
        assertNull(Mentions.queryAt("hi @Kai Weber ", 14, names))
        assertEquals(MentionQuery(0, "Mira"), Mentions.queryAt("@Mira", 5, names))
        assertNull(Mentions.queryAt("@ ", 2, names), "an @ on its own")
        assertNull(Mentions.queryAt("@Kai\nWeber", 10, names), "not over two lines")
        assertEquals(MentionQuery(1, "Mi"), Mentions.queryAt("(@Mi", 4, names))
        assertNull(Mentions.queryAt("x".repeat(500), 500, names))
    }

    /** Words of a name count, people without a name come last and are found by their npub. */
    @Test
    fun candidates_findLaterWordsAndNpubs() {
        val npub = Npub.of(BOB)
        val nameless = MentionCandidate(BOB, npub.take(12) + "…" + npub.takeLast(6))
        val members = listOf(nameless, MentionCandidate(ALICE, "Kai Weber"), MentionCandidate("c".repeat(64), "Schweber"))
        assertEquals(listOf("Kai Weber", "Schweber"), Mentions.candidates(members, "we").map { it.label })
        assertEquals(listOf("Kai Weber", "Schweber", nameless.label), Mentions.candidates(members, "").map { it.label })
        assertEquals(listOf(BOB), Mentions.candidates(members, npub.take(30)).map { it.pubkey })
        assertEquals(listOf(ALICE), Mentions.candidates(members, Npub.of(ALICE)).map { it.pubkey }, "also someone with a name")
    }

    /** A name typed in full without picking it tags its one owner; the longest name wins. */
    @Test
    fun recipients_takeANameTypedInFull() {
        val alice = MentionCandidate(ALICE, "Crux")
        val bob = MentionCandidate(BOB, "Crux Bot")
        val carl = MentionCandidate("c".repeat(64), "Tom")
        val dora = MentionCandidate("d".repeat(64), "Tom")
        val all = listOf(alice, bob, carl, dora)
        val members = all.mapTo(HashSet()) { it.pubkey }
        assertEquals(listOf(BOB), Mentions.recipients("hi @crux bot!", emptyList(), members, all))
        assertEquals(listOf(ALICE), Mentions.recipients("hi @Crux, hello", emptyList(), members, all))
        assertEquals(listOf(BOB), Mentions.recipients("@Crux Bot", listOf(alice, bob), members, all), "not the shorter name in it")
        assertEquals(emptyList(), Mentions.recipients("@Tom", emptyList(), members, all), "two people of one name: nobody is guessed")
        assertEquals(listOf(dora.pubkey), Mentions.recipients("@Tom", listOf(dora), members, all), "unless one was picked")
        assertEquals(emptyList(), Mentions.recipients("@Crux", emptyList(), setOf(BOB), all), "only room members")
        assertEquals(emptyList(), Mentions.recipients("@Crux-Team x@Crux /@Crux", emptyList(), members, all))
        assertEquals(listOf(MentionSpan(3, 12, listOf(BOB))), Mentions.named("hi @Crux Bot's", emptyList(), members, all))
    }

    /** Where a received message names the people its tags mention. */
    @Test
    fun spans_findTaggedPeopleByTheirNames() {
        val people = mapOf(ALICE to listOf("Kai Weber"), BOB to listOf("Mira"))
        assertEquals(listOf(MentionSpan(0, 10, listOf(ALICE)), MentionSpan(15, 20, listOf(BOB))), Mentions.spans("@Kai Weber und @mira!", people))
        assertEquals(listOf(MentionSpan(0, 4, listOf(ALICE))), Mentions.spans("@Kai kommst du?", people), "the first name, as in the Buzz apps")
        assertEquals(emptyList(), Mentions.spans("@Miranda, mail an x@mira.de", people))
        assertEquals(emptyList(), Mentions.spans("@Jonas", people), "someone the message does not tag")
        val toms = linkedMapOf(ALICE to listOf("Tom"), BOB to listOf("Tom"))
        assertEquals(listOf(listOf(ALICE), listOf(BOB), listOf(BOB)), Mentions.spans("@Tom @Tom @Tom", toms).map { it.pubkeys })
        assertEquals(MAX_MENTIONS, Mentions.spans("@Mira ".repeat(500), people).size)
    }

    /** In Markdown a name becomes a link to its person; code, links and images around it stay. */
    @Test
    fun link_makesNamesLinks_outsideCodeAndLinks() {
        val people = mapOf(BOB to listOf("Mira S."))
        val link = "[**\\@Mira S\\.**](cruxcoach-person:$BOB)"
        assertEquals("**Hi** $link!", Mentions.link("**Hi** @Mira S.!", people))
        assertEquals("- $link\n- **$link**", Mentions.link("- @Mira S.\n- **@Mira S.**", people))
        for (same in listOf("`@Mira S.`", "```\n@Mira S.\n```", "    @Mira S.", "[an @Mira S.](https://x.example)", "[x](@Mira S.)", "!@Mira S.", "\\@Mira S.")) {
            assertEquals(same, Mentions.link(same, people))
        }
        assertEquals(BOB, Mentions.personIn("cruxcoach-person:$BOB"))
        assertNull(Mentions.personIn("cruxcoach-person:x"))
        assertNull(Mentions.personIn(BOB))
        // Two of one name on two lines: each place its own person.
        val toms = linkedMapOf(ALICE to listOf("Tom"), BOB to listOf("Tom"))
        assertEquals("[**\\@Tom**](cruxcoach-person:$ALICE)\n[**\\@Tom**](cruxcoach-person:$BOB)", Mentions.link("@Tom\n@Tom", toms))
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
