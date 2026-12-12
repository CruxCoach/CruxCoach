package com.cruxcoach.android.communityclient

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollToNode
import com.cruxcoach.android.communityclient.DmFixtures.JONAS
import com.cruxcoach.android.communityclient.DmFixtures.ME
import com.cruxcoach.android.communityclient.DmFixtures.MIRA
import com.cruxcoach.android.communityclient.DmFixtures.MIRA_DM
import com.cruxcoach.android.communityclient.DmFixtures.PAUL_DM
import com.cruxcoach.android.communityclient.DmFixtures.PROFILES
import com.cruxcoach.android.communityclient.DmFixtures.ROOMS
import com.cruxcoach.android.communityclient.DmFixtures.TEAM_DM
import com.cruxcoach.android.communityclient.DmFixtures.UNREAD
import com.cruxcoach.communityclient.DmPreview
import com.cruxcoach.communityclient.MediaKind
import com.cruxcoach.communityclient.SessionState
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A DM's second line in the list, in German: there in the first frame with the list it came with,
 * "Du:" before the user's own words, the sender's first name in a group, "Gelöscht" for a deleted
 * message, the attachment's word to TalkBack; the time today, else the date. A DM without a known
 * message keeps the line's room, so nothing moves when one comes.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "de")
// Text measured as on the phone: the heights below compare lines of text.
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CommunityDmPreviewRowTest {
    @get:Rule val compose = createComposeRule()

    private val zone = ZoneId.systemDefault()
    private val todayAt9 = LocalDate.now(zone).atTime(9, 21).atZone(zone).toEpochSecond()
    private val earlier = LocalDate.of(2026, 11, 3).atTime(18, 5).atZone(zone).toEpochSecond()

    private val previews = mapOf(
        MIRA_DM to DmPreview("a".repeat(64), ME, todayAt9, "Ja, ab 19 Uhr."),
        TEAM_DM to DmPreview("b".repeat(64), JONAS, earlier, "Bin dabei", attachment = MediaKind.IMAGE),
        PAUL_DM to DmPreview("c".repeat(64), DmFixtures.PAUL, earlier - 60, "", deleted = true),
    )

    private fun state(previews: Map<String, DmPreview>) =
        buildListState(ROOMS, UNREAD, RoomPrefs(), SessionState.Ready, dmLooks = dmLooks(ROOMS.rooms, PROFILES, ME, previews = previews))

    /** What TalkBack reads for [dm]'s row: with its name (after the avatar's initials) and, last, the second line. */
    private fun spoken(dm: String, name: String? = null): String? {
        compose.onNodeWithTag("community_room_list").performScrollToNode(hasTestTag("community_room_$dm"))
        val row = compose.onNodeWithTag("community_room_$dm").fetchSemanticsNode().config
        name?.let { assertTrue(row.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == name }, "$dm reads $name") }
        return row.getOrNull(SemanticsProperties.ContentDescription)?.last()
    }

    @Test
    fun theLine_isThereInTheFirstFrame_sayingWhoWroteWhatAndWhen() {
        // Nothing to wait for: the line comes with the state the list is shown with.
        compose.setContent { MaterialTheme { CommunityListScreen(state(previews), CommunityListActions(), onNavigateBack = {}) } }
        val hours24 = android.text.format.DateFormat.is24HourFormat(RuntimeEnvironment.getApplication())
        fun format(at: Long, skeleton: String) = DateTimeFormatter.ofPattern(android.text.format.DateFormat.getBestDateTimePattern(Locale.GERMAN, skeleton), Locale.GERMAN)
            .format(Instant.ofEpochSecond(at).atZone(zone))
        val time = format(todayAt9, if (hours24) "Hm" else "hm")
        assertEquals("Du: Ja, ab 19 Uhr., $time", spoken(MIRA_DM, "Mira Stein"))
        assertEquals("Jonas: Bild Bin dabei, ${format(earlier, "dMMM")}", spoken(TEAM_DM))
        assertEquals("Gelöscht, ${format(earlier - 60, "dMMM")}", spoken(PAUL_DM, "Paul Fink"))
    }

    @Test
    fun aDmWithoutAKnownMessage_keepsTheLinesRoom_soNothingMovesWhenOneComes() {
        var known by mutableStateOf(emptyMap<String, DmPreview>())
        compose.setContent { MaterialTheme { CommunityListScreen(state(known), CommunityListActions(), onNavigateBack = {}) } }
        val room = compose.onNodeWithTag("community_room_${DmFixtures.ROOM}").fetchSemanticsNode().boundsInRoot.height
        compose.onNodeWithTag("community_room_list").performScrollToNode(hasTestTag("community_room_$MIRA_DM"))
        val before = compose.onNodeWithTag("community_room_$MIRA_DM").fetchSemanticsNode().boundsInRoot
        known = mapOf(MIRA_DM to DmPreview("a".repeat(64), MIRA, todayAt9, "Super, ich bringe den Plan mit."))
        compose.waitForIdle()
        val after = compose.onNodeWithTag("community_room_$MIRA_DM").fetchSemanticsNode().boundsInRoot
        val line = compose.onNodeWithTag("community_dm_last", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.height
        assertEquals(before.height, after.height, "the line is $line high")
        assertTrue(before.height > room, "a DM's row has the second line, a room's not")
    }
}
