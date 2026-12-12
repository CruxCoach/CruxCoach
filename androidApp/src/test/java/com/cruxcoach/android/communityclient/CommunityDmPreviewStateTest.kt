package com.cruxcoach.android.communityclient

import com.cruxcoach.android.communityclient.DmFixtures.JONAS
import com.cruxcoach.android.communityclient.DmFixtures.ME
import com.cruxcoach.android.communityclient.DmFixtures.MIRA
import com.cruxcoach.android.communityclient.DmFixtures.MIRA_DM
import com.cruxcoach.android.communityclient.DmFixtures.PAUL
import com.cruxcoach.android.communityclient.DmFixtures.PAUL_DM
import com.cruxcoach.android.communityclient.DmFixtures.PROFILES
import com.cruxcoach.android.communityclient.DmFixtures.ROOMS
import com.cruxcoach.android.communityclient.DmFixtures.TEAM_DM
import com.cruxcoach.android.communityclient.DmFixtures.UNREAD
import com.cruxcoach.communityclient.ChannelType
import com.cruxcoach.communityclient.DmPreview
import com.cruxcoach.communityclient.MediaKind
import com.cruxcoach.communityclient.RoomUnread
import com.cruxcoach.communityclient.RoomsState
import com.cruxcoach.communityclient.SessionState
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The list's DMs by their newest message, each with it as its second line: who wrote last is on
 * top, a message coming in moves its DM up; "You:" before the user's own, the sender's first name
 * in a group; nothing of a deleted message or a hidden person's; a hidden DM stays out; rooms and
 * forums keep their order whatever is written.
 */
class CommunityDmPreviewStateTest {
    private val now = 1_800_100_000L
    private var counter = 0

    private fun preview(author: String, at: Long, text: String = "hello", attachment: MediaKind? = null, deleted: Boolean = false) =
        DmPreview("%064x".format(++counter), author, at, text, attachment, deleted)

    private fun list(previews: Map<String, DmPreview>, rooms: RoomsState = ROOMS, unread: Map<String, RoomUnread> = emptyMap(), hidden: Set<String> = emptySet()) =
        buildListState(rooms, unread, RoomPrefs(), SessionState.Ready, now = now, dmLooks = dmLooks(rooms.rooms, PROFILES, ME, previews = previews, hidden = hidden))

    @Test
    fun someoneWritesInAThenInB_BIsOnTop_andAMessageInAMovesAUp() {
        val first = mapOf(MIRA_DM to preview(MIRA, now - 120), PAUL_DM to preview(PAUL, now - 60))
        assertEquals(listOf(PAUL_DM, MIRA_DM, TEAM_DM), list(first).dms.map { it.id })
        // A message coming in (the client's line for the DM changes): its DM goes up.
        val then = first + (MIRA_DM to preview(MIRA, now - 5))
        assertEquals(listOf(MIRA_DM, PAUL_DM, TEAM_DM), list(then).dms.map { it.id })
        // The user's own message counts the same.
        val answered = then + (TEAM_DM to preview(ME, now - 1))
        assertEquals(listOf(TEAM_DM, MIRA_DM, PAUL_DM), list(answered).dms.map { it.id })
    }

    @Test
    fun withoutAKnownMessage_unreadMessagesOrTheOpeningCount_andAMessageDatedAheadIsNow() {
        // Paul's DM has unread messages from a minute ago, Mira's a message from two.
        val order = list(mapOf(MIRA_DM to preview(MIRA, now - 120)), unread = mapOf(PAUL_DM to RoomUnread(1, mentioned = false, oldestAt = now - 60)))
        assertEquals(listOf(PAUL_DM, MIRA_DM, TEAM_DM), order.dms.map { it.id })
        // Dated an hour ahead and one written now: as if both were now, by name (Mira before Paul).
        val ahead = list(mapOf(PAUL_DM to preview(PAUL, now + 3600), MIRA_DM to preview(MIRA, now)))
        assertEquals(listOf(MIRA_DM, PAUL_DM, TEAM_DM), ahead.dms.map { it.id })
    }

    @Test
    fun roomsAndForums_keepTheirSectionsAndOrder_whateverIsWritten() {
        val rooms = ROOMS.copy(
            rooms = ROOMS.rooms + listOf(
                DmFixtures.room("alpha", "alpha"), DmFixtures.room("zebra", "Zebra"), DmFixtures.room("qa", "Q&A", type = ChannelType.FORUM),
            ),
        )
        val unread = UNREAD + mapOf("zebra" to RoomUnread(4, mentioned = false, oldestAt = now - 1))
        val quiet = list(emptyMap(), rooms, unread)
        val written = list(mapOf(MIRA_DM to preview(MIRA, now - 1), PAUL_DM to preview(PAUL, now - 2)), rooms, unread)
        assertEquals(listOf("alpha", "boulder-treff", "Training", "Zebra"), written.rooms.map { it.name })
        assertEquals(listOf("Ideen", "Q&A"), written.forums.map { it.name })
        assertEquals(quiet.copy(dms = emptyList()), written.copy(dms = emptyList()))
        assertTrue(written.rooms.all { it.dm == null })
    }

    @Test
    fun theUsersOwnMessage_saysYou_aGroupNamesTheSender_aOneToOneNobody() {
        val looks = dmLooks(
            ROOMS.rooms, PROFILES, ME,
            previews = mapOf(MIRA_DM to preview(ME, now - 30, "Ja, ab 19 Uhr."), TEAM_DM to preview(JONAS, now - 20, "Wer schraubt?"), PAUL_DM to preview(PAUL, now - 10, "Hallo!")),
        )
        val mine = looks.getValue(MIRA_DM).last!!
        assertTrue(mine.mine)
        assertNull(mine.from)
        assertEquals("Ja, ab 19 Uhr.", mine.text)
        assertEquals(now - 30, mine.at)
        assertEquals("Jonas", looks.getValue(TEAM_DM).last!!.from, "the first name is enough")
        assertFalse(looks.getValue(TEAM_DM).last!!.mine)
        assertNull(looks.getValue(PAUL_DM).last!!.from, "in a 1:1 DM the name is the DM's")
        assertNull(dmLooks(ROOMS.rooms, PROFILES, ME).getValue(MIRA_DM).last, "no line while none is known")
    }

    @Test
    fun aDeletedMessage_showsAsDeleted_withoutItsText() {
        val line = dmLooks(ROOMS.rooms, PROFILES, ME, previews = mapOf(MIRA_DM to preview(MIRA, now - 30, "", deleted = true))).getValue(MIRA_DM).last!!
        assertTrue(line.deleted)
        assertEquals("", line.text)
        assertNull(line.attachment)
    }

    @Test
    fun anAttachment_isItsKind() {
        val line = dmLooks(ROOMS.rooms, PROFILES, ME, previews = mapOf(MIRA_DM to preview(MIRA, now - 30, "", attachment = MediaKind.VOICE))).getValue(MIRA_DM).last!!
        assertEquals(MediaKind.VOICE, line.attachment)
        assertEquals("", line.text)
    }

    @Test
    fun deletedAndHidden_showOnlyTheirSymbol_andAreHeardByTheirWord_anAttachmentAloneShowsItsWord() {
        fun words(line: DmLastLine, label: String? = null, attachment: String? = null, prefix: String? = null) =
            dmLineWords(line, prefix, label, attachment, "18:05")
        assertEquals("" to "Gelöscht, 18:05", words(DmLastLine(now, mine = false, deleted = true), label = "Gelöscht"))
        assertEquals("" to "Du: Gelöscht, 18:05", words(DmLastLine(now, mine = true, deleted = true), label = "Gelöscht", prefix = "Du:"))
        assertEquals("" to "Ausgeblendet, 18:05", words(DmLastLine(now, mine = false, hidden = true), label = "Ausgeblendet"))
        assertEquals("Bild" to "Bild, 18:05", words(DmLastLine(now, mine = false, attachment = MediaKind.IMAGE), attachment = "Bild"))
        assertEquals(
            "Bin dabei" to "Jonas: Bild Bin dabei, 18:05",
            words(DmLastLine(now, mine = false, from = "Jonas", text = "Bin dabei", attachment = MediaKind.IMAGE), attachment = "Bild", prefix = "Jonas:"),
        )
    }

    @Test
    fun aHiddenPersonsMessage_showsNothingOfIt_andAHiddenDmStaysOut() {
        val previews = mapOf(TEAM_DM to preview(JONAS, now - 30, "secret"), MIRA_DM to preview(MIRA, now - 10))
        val line = dmLooks(ROOMS.rooms, PROFILES, ME, previews = previews, hidden = setOf(JONAS)).getValue(TEAM_DM).last!!
        assertTrue(line.hidden)
        assertEquals("", line.text)
        assertNull(line.from)
        // The user hid Mira's DM: a newest message does not bring it back (only the relay's list does).
        val rooms = ROOMS.copy(rooms = ROOMS.rooms.map { if (it.channel.id == MIRA_DM) it.copy(dmHidden = true) else it })
        assertEquals(listOf(TEAM_DM, PAUL_DM), list(previews, rooms).dms.map { it.id })
    }
}
