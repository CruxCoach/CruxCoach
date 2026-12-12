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
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * What TalkBack hears for a room with a draft, read from the accessibility tree the screen hands to
 * Android (a node without a size is not in it): "Draft" with the name, once, also on a row with no
 * other mark and while the row is busy.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "en")
// Which nodes are in the tree depends on their bounds, worked out with android.graphics.Region.
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CommunityRoomRowDraftTest {
    @get:Rule val compose = createComposeRule()
    private lateinit var view: View

    private fun row(id: String, name: String, draft: Boolean = true, private: Boolean = false, unread: Long = 0, mentioned: Boolean = false) =
        RoomRow(id = id, name = name, type = "stream", isForum = false, isPrivate = private, isMember = true, unread = unread, mentioned = mentioned, draft = draft)

    /** The labels of the row's nodes in the accessibility tree, in tree order; a node not in the tree says nothing. */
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
    fun theDraft_isHeardWithTheName_alsoAlone_andWhileTheRowIsBusy() {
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
                    RoomRowItem(row("kilter", "Kilterboard"), busy = false, menuOpen = false, actions)
                    RoomRowItem(row("setters", "Routensetzer", private = true, unread = 2, mentioned = true), busy = false, menuOpen = false, actions)
                    RoomRowItem(row("boulder", "Bouldern"), busy = true, menuOpen = false, actions)
                    RoomRowItem(row("hall", "Kletterhalle", draft = false), busy = false, menuOpen = false, actions)
                }
            }
        }
        compose.waitForIdle()
        val all = listOf("kilter", "setters", "boulder", "hall").associateWith(::heard)

        // No other mark: "Draft" still comes, right with the name.
        assertEquals(listOf("Kilterboard, Draft"), all.getValue("kilter"), all.toString())
        // With other marks: after "Private" (the symbol) and the name, before them, once.
        val marked = all.getValue("setters")
        val name = marked.indexOf("Routensetzer, Draft")
        assertTrue(marked.indexOf("Private") in 0 until name && name < marked.indexOf("Mentions you"), all.toString())
        assertEquals(1, marked.count { "Draft" in it }, all.toString())
        // Busy (joining, leaving): the marks give way to a spinner, "Draft" stays.
        assertEquals(listOf("Bouldern, Draft"), all.getValue("boulder").filter { "Bouldern" in it || "Draft" in it }, all.toString())
        // No draft, no word of one.
        assertEquals(listOf("Kletterhalle"), all.getValue("hall"), all.toString())
    }
}
