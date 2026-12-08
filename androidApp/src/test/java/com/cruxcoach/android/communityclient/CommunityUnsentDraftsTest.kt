package com.cruxcoach.android.communityclient

import com.cruxcoach.communityclient.MentionCandidate
import org.junit.Assert.assertEquals
import org.junit.Test

class CommunityUnsentDraftsTest {
    private val mira = MentionCandidate("a".repeat(64), "Mira")

    private fun draft(n: Int, text: String = "text $n", mentions: List<MentionCandidate> = emptyList()) =
        UnsentDraft("local-$n", text, 1_000L + n, mentions)

    @Test
    fun encodeDecode_keepsTextMentionsAndOrder() {
        val drafts = listOf(draft(1, "with @Mira", listOf(mira)), draft(2, "two\n\nlines"), draft(3, "", listOf(mira, MentionCandidate("b".repeat(64), "Jo Ann"))))
        assertEquals(drafts, UnsentDrafts.decode(UnsentDrafts.encode(drafts)))
        assertEquals(emptyList<UnsentDraft>(), UnsentDrafts.decode(null))
    }

    @Test
    fun decode_ofADamagedList_keepsTheWholeDraftsBeforeIt() {
        val flat = UnsentDrafts.encode(listOf(draft(1, mentions = listOf(mira)), draft(2, mentions = listOf(mira))))
        assertEquals(listOf(draft(1, mentions = listOf(mira))), UnsentDrafts.decode(flat.dropLast(1)))
        assertEquals(emptyList<UnsentDraft>(), UnsentDrafts.decode(listOf("local-1", "not a time", "x", "0")))
    }

    @Test
    fun bounded_keepsTheNewest_tenAtMost_andAbout100KbOfText() {
        val many = (1..14).map { draft(it) }
        assertEquals((5..14).map { "local-$it" }, UnsentDrafts.bounded(many.shuffled()).map { it.localId })
        val big = listOf(draft(1, "x".repeat(60_000)), draft(2, "y".repeat(50_000)), draft(3, "z".repeat(40_000)))
        assertEquals("the newest that fit together", listOf("local-2", "local-3"), UnsentDrafts.bounded(big).map { it.localId })
    }
}
