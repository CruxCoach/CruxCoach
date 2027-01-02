package com.cruxcoach.android.ui.training

import android.app.Application
import android.view.View
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTextReplacement
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.cruxcoach.android.ui.training.exercises.ExerciseCatalogScreen
import com.cruxcoach.android.ui.training.exercises.ExerciseCatalogViewModel
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The exercise search on a 1080x1920 phone with the keyboard open (device check of 0.2.6): the tab bar and the round
 * button stood above the keyboard and the filters filled the rest, so no result was to be seen.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "w360dp-h640dp-xxhdpi")
class KeyboardRoomTest : AthleteScreenTest() {

    private lateinit var view: View

    /** The keyboard as the phone reports it to the app's window; a test window has none of its own. */
    private fun keyboard(open: Boolean) {
        compose.waitForIdle()
        compose.runOnUiThread {
            ViewCompat.dispatchApplyWindowInsets(view, WindowInsetsCompat.Builder()
                .setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, if (open) KEYBOARD else 0))
                .setVisible(WindowInsetsCompat.Type.ime(), open)
                .build())
        }
        compose.waitForIdle()
    }

    private val resultRow = SemanticsMatcher("a result") { node ->
        node.config.getOrNull(SemanticsProperties.TestTag)?.startsWith("exercise_row_") == true
    }

    /** Results that lie whole between the search field and the keyboard, or the tab bar if one stands above it. */
    private fun resultsInSight(): Int {
        val top = compose.onNodeWithTag("exercise_search").fetchSemanticsNode().boundsInRoot.bottom
        val bar = compose.onAllNodesWithTag("training_tab_today").fetchSemanticsNodes().firstOrNull()?.positionInRoot?.y
        val bottom = minOf((SCREEN - KEYBOARD).toFloat(), bar ?: Float.MAX_VALUE)
        return compose.onAllNodes(resultRow, useUnmergedTree = true).fetchSemanticsNodes().count { node ->
            val y = node.positionInRoot.y
            y >= top && y + node.size.height <= bottom
        }
    }

    /** Whether any part of the filters is to be seen; what the list scrolled out has no height left. */
    private fun filtersInSight() =
        compose.onAllNodesWithTag("exercise_filter_mine").fetchSemanticsNodes().any { it.boundsInRoot.height > 0f }

    private fun showCatalogue() {
        val vm = loaded(ExerciseCatalogViewModel(service))
        render {
            view = LocalView.current
            // The app's navigation keeps every page above the keyboard.
            Box(Modifier.fillMaxSize().imePadding()) {
                ExerciseCatalogScreen(null, {}, {}, {}, {}, viewModel = vm, tabBar = { TrainingTabBar(TrainingTab.WORKOUTS) {} })
            }
        }
        waitForTag("exercise_list")
    }

    @Test
    fun `the tab bar and the round button make room for the keyboard and come back`() {
        showCatalogue()
        compose.onNodeWithTag("training_tab_today").assertIsDisplayed()
        compose.onNodeWithTag("exercise_create_custom").assertIsDisplayed()
        keyboard(open = true)
        compose.onNodeWithTag("training_tab_today").assertDoesNotExist()
        compose.onNodeWithTag("exercise_create_custom").assertDoesNotExist()
        keyboard(open = false)
        compose.onNodeWithTag("training_tab_today").assertIsDisplayed()
        compose.onNodeWithTag("exercise_create_custom").assertIsDisplayed()
    }

    @Test
    fun `what the search finds shows above the keyboard`() {
        showCatalogue()
        keyboard(open = true)
        compose.onNodeWithTag("exercise_search").performTextReplacement("hang")
        compose.waitUntil(WAIT_MS) { resultsInSight() > 0 }
        assertTrue(resultsInSight() > 0)
        // The filters gave their room to the results.
        assertFalse(filtersInSight())
        // An empty field brings the filters back.
        compose.onNodeWithTag("exercise_search").performTextReplacement("")
        waitForTag("exercise_filter_mine")
        compose.onNodeWithTag("exercise_filter_mine").assertIsDisplayed()
    }

    @Test
    fun `the board browser's round buttons make room for what its search finds`() {
        render {
            view = LocalView.current
            com.cruxcoach.android.ui.board.BrowserButtons(searchVisible = true, onCreate = {}, onSearch = {})
        }
        compose.onNodeWithTag("board_search_fab").assertIsDisplayed()
        keyboard(open = true)
        compose.onNodeWithTag("board_create_fab").assertDoesNotExist()
        compose.onNodeWithTag("board_search_fab").assertDoesNotExist()
        keyboard(open = false)
        compose.onNodeWithTag("board_create_fab").assertIsDisplayed()
        compose.onNodeWithTag("board_search_fab").assertIsDisplayed()
    }

    @Test
    fun `what stands above the climbs makes room for what their search finds`() {
        val hide = context.getString(com.cruxcoach.android.R.string.yr_card_hide)
        render {
            view = LocalView.current
            androidx.compose.foundation.layout.Column {
                com.cruxcoach.android.ui.yearreview.YearReviewCard(2026, soFar = true, onOpen = {}, onHide = {})
                com.cruxcoach.android.ui.board.SessionTimerBar()
            }
        }
        compose.onNodeWithContentDescription(hide).assertIsDisplayed()
        compose.onNodeWithTag("board_random_climb").assertIsDisplayed()
        keyboard(open = true)
        compose.onNodeWithContentDescription(hide).assertDoesNotExist()
        compose.onNodeWithTag("board_random_climb").assertDoesNotExist()
        keyboard(open = false)
        compose.onNodeWithContentDescription(hide).assertIsDisplayed()
        compose.onNodeWithTag("board_random_climb").assertIsDisplayed()
    }

    private companion object {
        const val SCREEN = 1920
        /** Its height on the phone of the device check, in pixels. */
        const val KEYBOARD = 898
    }
}
