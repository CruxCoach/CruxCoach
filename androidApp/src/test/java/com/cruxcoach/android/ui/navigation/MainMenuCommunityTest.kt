package com.cruxcoach.android.ui.navigation

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performSemanticsAction
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The community has its own entry in the main menu, with a dot while messages are unread. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "en")
class MainMenuCommunityTest {

    @get:Rule val compose = createComposeRule()

    @Test
    fun `the main menu opens the community`() {
        val opened = mutableListOf<String>()
        compose.setContent { MaterialTheme { BrowserMainDrawer { opened += it } } }

        // The sheet sits outside the small Robolectric window, so a synthetic touch misses it.
        compose.onNodeWithTag("menu_community").performSemanticsAction(SemanticsActions.OnClick)
        compose.waitForIdle()

        assertEquals(listOf(Routes.COMMUNITY), opened)
    }

    @Test
    fun `the dot is there only while messages are unread`() {
        var unread by mutableStateOf(false)
        compose.setContent { MaterialTheme { BrowserMainDrawer(communityDot = unread) {} } }
        compose.onNodeWithTag("menu_community_dot", useUnmergedTree = true).assertDoesNotExist()

        unread = true
        compose.waitForIdle()
        compose.onNodeWithTag("menu_community_dot", useUnmergedTree = true).assertContentDescriptionEquals("New messages")
    }
}
