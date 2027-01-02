package com.cruxcoach.communityclient

import com.cruxcoach.communityclient.CommunityTestEvents.ALICE
import com.cruxcoach.communityclient.CommunityTestEvents.BOB
import com.cruxcoach.communityclient.CommunityTestEvents.id
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A DM's newest message as the room list shows it: the newest wins, from wherever it comes; a
 * deletion leaves no text, an edit its text; Markdown as plain words, an attachment as its kind;
 * people the user hid never make the line; the lookup's answer takes over, except what came while
 * it was out.
 */
class DmPreviewsTest {
    private val endpoint = CommunityEndpoint("community.example")
    private val dmA = "11111111-0000-4000-8000-00000000000a"
    private val dmB = "11111111-0000-4000-8000-00000000000b"
    private val now = 1_800_000_000L
    private val dms = setOf(dmA, dmB)

    private fun message(n: Int, dm: String, at: Long, text: String = "m$n", by: String = ALICE, tags: List<List<String>> = emptyList()) =
        CommunityTestEvents.event(CommunityKinds.STREAM_MESSAGE, listOf(listOf("h", dm)) + tags, text, pubkey = by, createdAt = at, id = id(n))

    private fun deletion(n: Int, dm: String, target: Int, by: String = ALICE) =
        CommunityTestEvents.event(CommunityKinds.DELETION, listOf(listOf("h", dm), listOf("e", id(target))), pubkey = by, createdAt = now, id = id(n))

    private fun edit(n: Int, dm: String, target: Int, text: String, by: String = ALICE, at: Long = now) =
        CommunityTestEvents.event(CommunityKinds.STREAM_MESSAGE_EDIT, listOf(listOf("h", dm), listOf("e", id(target))), text, pubkey = by, createdAt = at, id = id(n))

    private fun DmPreviews.live(event: CommunityEvent, hidden: Set<String> = emptySet()) = live(event, hidden) { it in dms }

    @Test
    fun theNewestMessage_isTheLine_whereverItComesFrom() {
        val previews = DmPreviews(endpoint)
        previews.live(message(1, dmA, now - 60))
        previews.live(message(2, dmB, now - 30, by = BOB))
        // An older one coming late changes nothing.
        previews.live(message(3, dmA, now - 120))
        assertEquals(id(1), previews.previews.value[dmA]?.messageId)
        assertEquals(BOB, previews.previews.value[dmB]?.author)
        assertEquals(now - 30, previews.previews.value[dmB]?.createdAt)
        // Not a DM: no line.
        previews.live(message(4, "room", now))
        assertNull(previews.previews.value["room"])
    }

    @Test
    fun aDeletedMessage_keepsNoText_andSaysDeleted() {
        val previews = DmPreviews(endpoint)
        previews.live(message(1, dmA, now - 60, "secret plan"))
        previews.live(deletion(2, dmA, target = 1))
        val line = previews.previews.value.getValue(dmA)
        assertTrue(line.deleted)
        assertEquals("", line.text)
        assertEquals(listOf(id(1), id(2)), line.events.map { it.id }, "the cache keeps the deletion with the message")
        // A deletion of another message changes nothing.
        previews.live(deletion(3, dmB, target = 9))
        assertNull(previews.previews.value[dmB])
    }

    @Test
    fun markdown_isPlainWords_onOneLine_andAnAttachmentIsItsKind() {
        val previews = DmPreviews(endpoint)
        previews.live(message(1, dmA, now - 60, "**Bold** and _soft_ with [a link](https://example.org)\n\n> quoted\n```\ncode\n```"))
        assertEquals("Bold and soft with a link quoted code", previews.previews.value[dmA]?.text)
        val hash = "ab".repeat(32)
        val url = "https://community.example/media/$hash.jpg"
        previews.live(message(2, dmB, now - 30, "![image]($url)", tags = listOf(listOf("imeta", "url $url", "m image/jpeg", "x $hash"))))
        val picture = previews.previews.value.getValue(dmB)
        assertEquals(MediaKind.IMAGE, picture.attachment)
        assertEquals("", picture.text, "the link to the attachment leaves the text")
    }

    @Test
    fun anOpenDm_bringsItsEdit_andKeepsADeletionSeenLive() {
        val previews = DmPreviews(endpoint)
        previews.live(message(1, dmA, now - 60, "first words"))
        previews.viewed(dmA, listOf(message(1, dmA, now - 60, "first words"), edit(2, dmA, target = 1, text = "better words")), emptySet(), answeredAt = now)
        assertEquals("better words", previews.previews.value[dmA]?.text)
        // An edit by someone else does not count, as in the timeline.
        previews.viewed(dmA, listOf(message(1, dmA, now - 60, "first words"), edit(3, dmA, target = 1, text = "not theirs", by = BOB, at = now + 1)), emptySet(), answeredAt = now)
        assertEquals("better words", previews.previews.value[dmA]?.text)
        previews.live(deletion(4, dmA, target = 1))
        // The view still holds the message without its deletion: it stays deleted.
        previews.viewed(dmA, listOf(message(1, dmA, now - 60, "first words")), emptySet(), answeredAt = now)
        assertTrue(previews.previews.value.getValue(dmA).deleted)
    }

    @Test
    fun anOpenDmsTimeline_isTheRelays_aNewerLineItLacksWasDeleted_unlessItCameAfterOrIsAReply() {
        val previews = DmPreviews(endpoint)
        // From the cache: the newest message, deleted while the app was closed.
        previews.seed(mapOf(dmA to listOf(message(1, dmA, now - 60, "regret"))), emptySet())
        // The relay's page lacks it: its newest message is the line, older as it is.
        previews.viewed(dmA, listOf(message(2, dmA, now - 600, "still there")), emptySet(), answeredAt = now)
        assertEquals("still there", previews.previews.value[dmA]?.text)
        // A message that came live after the page stays until the timeline has it too.
        previews.live(message(3, dmA, now + 5, "just now"))
        previews.viewed(dmA, listOf(message(2, dmA, now - 600, "still there")), emptySet(), answeredAt = now)
        assertEquals("just now", previews.previews.value[dmA]?.text)
        // A reply in a thread: the timeline (top-level messages) cannot know it.
        val reply = CommunityTestEvents.event(
            CommunityKinds.STREAM_MESSAGE, listOf(listOf("h", dmB), listOf("e", id(4), "", "root"), listOf("e", id(4), "", "reply")), "in the thread",
            pubkey = ALICE, createdAt = now - 30, id = id(5),
        )
        previews.live(reply)
        assertTrue(previews.previews.value.getValue(dmB).inThread)
        previews.viewed(dmB, listOf(message(4, dmB, now - 300, "the thread's head")), emptySet(), answeredAt = now)
        assertEquals("in the thread", previews.previews.value[dmB]?.text)
        // A timeline without a message says nothing (an empty or failed page).
        previews.viewed(dmA, emptyList(), emptySet(), answeredAt = now + 10)
        assertEquals("just now", previews.previews.value[dmA]?.text)
    }

    @Test
    fun aMissedDeletion_whereAHiddenPersonWroteLast_goesWhenTheDmOpens() {
        val previews = DmPreviews(endpoint)
        val hidden = setOf(BOB)
        previews.seed(mapOf(dmA to listOf(message(1, dmA, now - 60, "deleted since"))), hidden)
        // The lookup's newest is by the hidden person: what was known stays.
        previews.answered(listOf(dmA), listOf(message(2, dmA, now - 10, "hidden words", by = BOB)), askedAt = now, hidden = hidden)
        assertEquals("deleted since", previews.previews.value[dmA]?.text)
        // The open DM: the newest message not by the hidden person, without the deleted one.
        previews.viewed(dmA, listOf(message(3, dmA, now - 900, "earlier"), message(2, dmA, now - 10, "hidden words", by = BOB)), hidden, answeredAt = now)
        assertEquals("earlier", previews.previews.value[dmA]?.text)
    }

    @Test
    fun aHiddenPersonsMessage_neverMakesTheLine() {
        val previews = DmPreviews(endpoint)
        previews.live(message(1, dmA, now - 60, "visible", by = BOB))
        previews.live(message(2, dmA, now - 30, "from someone hidden"), hidden = setOf(ALICE))
        assertEquals(id(1), previews.previews.value[dmA]?.messageId)
        previews.seed(mapOf(dmB to listOf(message(3, dmB, now - 20, by = BOB), message(4, dmB, now - 10))), hidden = setOf(ALICE))
        assertEquals(id(3), previews.previews.value[dmB]?.messageId, "the newest not by a hidden person")
        previews.answered(listOf(dmA), listOf(message(5, dmA, now - 5)), askedAt = now, hidden = setOf(ALICE))
        assertEquals(id(1), previews.previews.value[dmA]?.messageId, "what was known stays")
    }

    @Test
    fun theLookupsAnswer_takesOver_butNotFromWhatCameWhileAsking() {
        val previews = DmPreviews(endpoint)
        // From the cache: a message the relay no longer has (deleted while the app was closed).
        previews.seed(mapOf(dmA to listOf(message(1, dmA, now - 600, "gone")), dmB to listOf(message(2, dmB, now - 500))), emptySet())
        // A message comes live while the lookup is out.
        previews.live(message(3, dmB, now + 1))
        previews.answered(listOf(dmA, dmB), listOf(message(4, dmA, now - 900, "still there"), message(5, dmB, now - 400)), askedAt = now, hidden = emptySet())
        assertEquals("still there", previews.previews.value[dmA]?.text)
        assertEquals(id(3), previews.previews.value[dmB]?.messageId)
    }

    @Test
    fun anAnswerWithoutAnyMessage_isAFailure_andADmWithoutOneKeepsItsLine() {
        val previews = DmPreviews(endpoint)
        previews.seed(mapOf(dmA to listOf(message(1, dmA, now - 600, "kept")), dmB to listOf(message(2, dmB, now - 500, "kept too"))), emptySet())
        val before = previews.previews.value
        // A failed query ends as empty as one with nothing: nothing changes, and it says so.
        assertFalse(previews.answered(listOf(dmA, dmB), emptyList(), askedAt = now, hidden = emptySet()))
        assertEquals(before, previews.previews.value)
        // One DM answered, the other not: the other keeps its line (it cannot tell why).
        assertTrue(previews.answered(listOf(dmA, dmB), listOf(message(3, dmB, now - 100, "newer")), askedAt = now, hidden = emptySet()))
        assertEquals("kept", previews.previews.value[dmA]?.text)
        assertEquals("newer", previews.previews.value[dmB]?.text)
    }

    @Test
    fun theCache_seedsOnlyWhereNothingNewerIsKnown_andAppliesItsDeletion() {
        val previews = DmPreviews(endpoint)
        previews.live(message(1, dmA, now - 10))
        previews.seed(
            mapOf(dmA to listOf(message(2, dmA, now - 60)), dmB to listOf(message(3, dmB, now - 60, "old text"), deletion(4, dmB, target = 3))),
            emptySet(),
        )
        assertEquals(id(1), previews.previews.value[dmA]?.messageId)
        assertTrue(previews.previews.value.getValue(dmB).deleted)
        assertEquals("", previews.previews.value.getValue(dmB).text)
    }
}
