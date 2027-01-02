package com.cruxcoach.android.communityclient

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import com.cruxcoach.android.data.DarkModeSetting
import com.cruxcoach.android.ui.theme.CruxCoachTheme
import com.cruxcoach.communityclient.CommunityMessage
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals

/**
 * An edited message says so, also inside a run of one author, where the row has no header line
 * with name and time. The mark takes the avatar's empty place: the row keeps its height.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "en-w411dp-h891dp-xhdpi")
class CommunityEditedMarkTest {
    @get:Rule val compose = createComposeRule()

    private val lena = "d3".repeat(32)

    private fun message(edited: Boolean, deleted: Boolean = false) = CommunityMessage(
        "1".padStart(64, '0'), "room", lena, 1_000, 9, "Hallo", thread = null, isBroadcast = false, mentions = emptyList(),
        editedContent = if (edited) "Hallo" else null, isDeleted = deleted,
    )

    /** The rows' spoken marks and heights, in the order of [rows] (edited, with a header line). */
    private fun show(vararg rows: Pair<Boolean, Boolean>): List<Pair<Int, Int>> {
        compose.setContent {
            CruxCoachTheme(DarkModeSetting.LIGHT) {
                Column {
                    for ((edited, header) in rows) {
                        MessageRow(message(edited), RoomPeople(), me = "b0".repeat(32), thread = null, onOpenThread = {}, showHeader = header)
                    }
                }
            }
        }
        // Markdown is read in the background: heights count once every text shows.
        compose.waitUntil(10_000) { compose.onAllNodes(hasText("Hallo", substring = true)).fetchSemanticsNodes().size == rows.size }
        return compose.onAllNodesWithTag("community_message").fetchSemanticsNodes().map { row ->
            row.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().count { it == "(edited)" } to row.size.height
        }
    }

    @Test
    fun insideARunOfOneAuthor_anEditedMessageSaysSo() {
        val (plain, edited) = show(false to false, true to false)
        assertEquals(0, plain.first)
        assertEquals(1, edited.first)
        assertEquals(plain.second, edited.second, "row height")
    }

    @Test
    fun withAHeaderLine_theMarkIsThereOnce() {
        val (plain, edited) = show(false to true, true to true)
        assertEquals(0, plain.first)
        assertEquals(1, edited.first)
    }

    @Test
    fun deletedAfterTheEdit_theMarkIsGone() {
        compose.setContent {
            CruxCoachTheme(DarkModeSetting.LIGHT) {
                Column {
                    for (header in listOf(true, false)) {
                        MessageRow(message(edited = true, deleted = true), RoomPeople(), me = "b0".repeat(32), thread = null, onOpenThread = {}, showHeader = header)
                    }
                }
            }
        }
        compose.onAllNodesWithTag("community_message").assertCountEquals(2)
        compose.onAllNodesWithContentDescription("(edited)", useUnmergedTree = true).assertCountEquals(0)
    }
}
