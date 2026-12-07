package com.cruxcoach.android.ui.settings

import android.app.Application
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import com.cruxcoach.android.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "de")
class SettingsNavigationTest {
    @get:Rule val compose = createComposeRule()
    private val openUpdates = mutableStateOf(false)
    private val loading = mutableStateOf(false)
    private var exits = 0
    private var shares = 0
    private var paintBoxOpens = 0
    private lateinit var backDispatcher: OnBackPressedDispatcher

    private var trainingOpened = 0
    private var communityOpened = 0

    /** [withCommunity]: as SettingsScreen passes it in every build, the row leads to the in-app Community. */
    private fun render(
        startPage: SettingsPage? = null,
        withTraining: Boolean = false,
        withCommunity: Boolean = true,
        dots: Map<SettingsPage, String> = emptyMap(),
    ): StateRestorationTester {
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            backDispatcher = LocalOnBackPressedDispatcherOwner.current!!.onBackPressedDispatcher
            MaterialTheme {
                Box(Modifier.width(280.dp).height(600.dp)) {
                    SettingsLayout(
                        isLoading = loading.value,
                        openUpdates = openUpdates.value,
                        startPage = startPage,
                        onNavigateBack = { exits++ },
                        onNavigateToAppShare = { shares++ },
                        onNavigateToPaintBox = { paintBoxOpens++ },
                        banners = { Text("Connection status", Modifier.testTag("banner")) },
                        externalPages = buildMap {
                            if (withTraining) put(SettingsPage.TRAINING) { trainingOpened++ }
                            if (withCommunity) put(SettingsPage.COMMUNITY) { communityOpened++ }
                        },
                        dots = dots,
                    ) { page ->
                        Text(page.name, Modifier.testTag("page_${page.name}"))
                        Spacer(Modifier.height(1000.dp))
                        Text("Last action", Modifier.testTag("last_action"))
                    }
                }
            }
        }
        return restoration
    }

    @Test fun `a row shows its dot only when asked, and says what it means`() {
        render(dots = mapOf(SettingsPage.COMMUNITY to "Neue Nachrichten"))
        compose.onNodeWithTag("settings_open_COMMUNITY").performScrollTo()
        compose.onNode(hasTestTag("settings_dot") and hasContentDescription("Neue Nachrichten"), useUnmergedTree = true)
            .assertExists()
        compose.onAllNodesWithTag("settings_dot", useUnmergedTree = true).assertCountEquals(1)
        compose.onNode(hasTestTag("settings_open_COMMUNITY") and hasAnyDescendant(hasTestTag("settings_dot")), useUnmergedTree = true)
            .assertExists()
    }

    @Test fun `no dot without unread messages`() {
        render()
        compose.onAllNodesWithTag("settings_dot", useUnmergedTree = true).assertCountEquals(0)
    }

    @Test fun `the community row opens the in-app Community, never a page here`() {
        assertTrue(SettingsPage.COMMUNITY.external)
        render()
        compose.onNodeWithTag("settings_open_COMMUNITY").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(1, communityOpened) }
        compose.onNodeWithTag("page_COMMUNITY").assertDoesNotExist()
        compose.onNodeWithTag("settings_open_COMMUNITY").assertIsDisplayed()
        compose.runOnIdle { assertEquals(0, exits) }
    }

    @Test fun `the community row says nothing about Buzz, and the Buzz join page is gone`() {
        render()
        compose.onNodeWithTag("settings_open_COMMUNITY").performScrollTo()
        compose.onNodeWithText("Buzz", substring = true).assertDoesNotExist()
        // The page that sent people to the separate Buzz app (0.2.5) has no strings left.
        for (gone in listOf("community_join_title", "community_join_action", "community_join_note", "community_point_talk")) {
            assertNull(gone, runCatching { R.string::class.java.getField(gone) }.getOrNull())
        }
    }

    @Test fun `the training row is hidden when the caller gives it no place to go`() {
        render()
        compose.onNodeWithTag("settings_open_TRAINING").assertDoesNotExist()
    }

    @Test fun `the training row leads to the training area's settings, not a page here`() {
        render(withTraining = true)
        compose.onNodeWithTag("settings_open_TRAINING").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(1, trainingOpened) }
        compose.onNodeWithTag("page_TRAINING").assertDoesNotExist()
        compose.onNodeWithTag("settings_open_TRAINING").assertIsDisplayed()
    }

    @Test fun `Extras is a separate group and PaintBox opens directly from overview`() {
        render()
        compose.onNodeWithTag("settings_open_EXTRAS").assertDoesNotExist()
        compose.onNodeWithTag("settings_open_paintbox").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Extras").assertExists()
        compose.onNodeWithTag("settings_open_paintbox").performClick()
        compose.runOnIdle { assertEquals(1, paintBoxOpens) }
        compose.onNodeWithTag("settings_open_paintbox").assertIsDisplayed()
        compose.onNodeWithTag("page_EXTRAS").assertDoesNotExist()
    }

    @Test fun `backup entry opens directly and back exits to its caller`() {
        val restoration = render(startPage = SettingsPage.BACKUP)
        compose.onNodeWithTag("page_BACKUP").assertIsDisplayed()
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithTag("page_BACKUP").assertIsDisplayed()
        compose.onNodeWithTag("settings_back").performClick()
        compose.runOnIdle { assertEquals(1, exits) }
    }

    @Test fun `every task opens its own page and back returns to its overview row`() {
        render()
        SettingsPage.entries.filterNot { it.external }.forEach { page ->
            compose.onNodeWithTag("settings_open_${page.name}").performScrollTo().performClick()
            compose.onNodeWithTag("page_${page.name}").assertIsDisplayed()
            compose.onNodeWithTag("banner").assertIsDisplayed()
            compose.onNodeWithTag("settings_back").performClick()
            compose.onNodeWithTag("settings_open_${page.name}").assertIsDisplayed()
        }
        compose.runOnIdle { assertEquals(0, exits) }
        compose.onNodeWithTag("settings_back").performClick()
        compose.runOnIdle { assertEquals(1, exits) }
    }

    @Test fun `page and scroll survive recreation and a return through the overview`() {
        val restoration = render()
        compose.onNodeWithTag("settings_open_BACKUP").performScrollTo().performClick()
        compose.onNodeWithTag("last_action").performScrollTo().assertIsDisplayed()
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithTag("last_action").assertIsDisplayed()
        compose.onNodeWithTag("settings_back").performClick()
        compose.onNodeWithTag("settings_open_BACKUP").assertIsDisplayed().performClick()
        compose.onNodeWithTag("last_action").assertIsDisplayed()
    }

    @Test fun `system back stays in settings and app sharing remains reachable`() {
        render()
        compose.onNodeWithTag("settings_open_DISPLAY").performClick()
        compose.onNodeWithContentDescription("App teilen").performClick()
        compose.runOnIdle {
            assertEquals(1, shares)
            backDispatcher.onBackPressed()
        }
        compose.onNodeWithTag("settings_open_DISPLAY").assertIsDisplayed()
        compose.runOnIdle { assertEquals(0, exits) }
    }

    @Test fun `notification opens updates from another page without losing a request during loading`() {
        render()
        compose.onNodeWithTag("settings_open_DISPLAY").performClick()
        compose.runOnIdle { loading.value = true; openUpdates.value = true }
        compose.waitForIdle()
        compose.runOnIdle { loading.value = false }
        compose.onNodeWithTag("page_UPDATES").assertIsDisplayed()
        compose.runOnIdle { openUpdates.value = false }
        compose.onNodeWithTag("page_UPDATES").assertIsDisplayed()
        compose.onNodeWithTag("settings_back").performClick()
        compose.onNodeWithTag("settings_open_DISPLAY").assertIsDisplayed()
    }
}
