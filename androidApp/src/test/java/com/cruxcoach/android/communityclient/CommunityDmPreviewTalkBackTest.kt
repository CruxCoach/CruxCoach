package com.cruxcoach.android.communityclient

import android.app.Application
import android.view.View
import android.view.accessibility.AccessibilityManager
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.core.app.ApplicationProvider
import com.cruxcoach.android.communityclient.DmFixtures.PAUL
import com.cruxcoach.android.communityclient.DmFixtures.PAUL_DM
import com.cruxcoach.android.communityclient.DmFixtures.TOBI
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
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
 * What TalkBack hears for a DM whose newest message was deleted or is a hidden person's, read from
 * the accessibility tree the screen hands to Android (a node without a size is not in it): the line
 * shows only its symbol, and its own label says "Deleted" or "Hidden", after the name, with "You:"
 * before it where the user wrote it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "en")
// Which nodes are in the tree depends on their bounds, worked out with android.graphics.Region.
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CommunityDmPreviewTalkBackTest {
    @get:Rule val compose = createComposeRule()
    private lateinit var view: View

    private val zone = ZoneId.systemDefault()
    private val at = LocalDate.of(2026, 11, 3).atTime(18, 5).atZone(zone).toEpochSecond()
    private val date = DateTimeFormatter.ofPattern(android.text.format.DateFormat.getBestDateTimePattern(Locale.ENGLISH, "dMMM"), Locale.ENGLISH)
        .format(Instant.ofEpochSecond(at).atZone(zone))

    private fun dmRow(id: String, name: String, person: String, last: DmLastLine) = RoomRow(
        id = id, name = name, type = "stream", isForum = false, isPrivate = true, isMember = true,
        dm = DmLook(name, group = false, person = person, personLabel = name, last = last, activityAt = last.at),
    )

    /** The labels of the row's nodes in the accessibility tree, in tree order; a node not in the tree says so. */
    private fun heard(id: String): List<String> {
        val provider = view.accessibilityNodeProvider ?: error("no accessibility tree")
        val out = mutableListOf<String>()
        fun walk(node: SemanticsNode) {
            val info = provider.createAccessibilityNodeInfo(node.id)
            if (info == null) out += "<not in the tree: ${node.id}>"
            info?.let { (it.contentDescription ?: it.text)?.let { label -> out += label.toString() } }
            node.children.forEach(::walk)
        }
        walk(compose.onNodeWithTag("community_room_$id", useUnmergedTree = true).fetchSemanticsNode())
        return out
    }

    @Test
    fun aDeletedMessage_andAHiddenPersons_areHeardByTheirWord_afterTheName() {
        val actions = CommunityListActions()
        // A screen reader on: the screen keeps its accessibility tree.
        val context = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(context.getSystemService(AccessibilityManager::class.java)).apply {
            setEnabled(true)
            setTouchExplorationEnabled(true)
        }
        compose.setContent {
            view = LocalView.current
            MaterialTheme {
                Column {
                    RoomRowItem(dmRow(PAUL_DM, "Paul Fink", PAUL, DmLastLine(at, mine = false, deleted = true)), busy = false, menuOpen = false, actions)
                    RoomRowItem(dmRow("tobi", "Tobi Hahn", TOBI, DmLastLine(at, mine = false, hidden = true)), busy = false, menuOpen = false, actions)
                    RoomRowItem(dmRow("mine", "Mira Stein", DmFixtures.MIRA, DmLastLine(at, mine = true, deleted = true)), busy = false, menuOpen = false, actions)
                }
            }
        }
        compose.waitForIdle()
        val all = listOf(PAUL_DM, "tobi", "mine").associateWith(::heard)
        fun check(id: String, name: String, line: String) {
            // Nodes without a size (the closed menu, marks the row does not have) are not heard.
            val labels = all.getValue(id).filterNot { it.startsWith("<not in the tree") }
            assertEquals(line, labels.last(), all.toString())
            assertTrue(labels.indexOf(name) in 0 until labels.lastIndex, all.toString())
        }
        check(PAUL_DM, "Paul Fink", "Deleted, $date")
        check("tobi", "Tobi Hahn", "Hidden, $date")
        check("mine", "Mira Stein", "You: Deleted, $date")
    }
}
