package com.cruxcoach.android.ui.training.workouts

import android.app.Application
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import com.cruxcoach.android.ui.common.LargestFontRule
import com.cruxcoach.android.ui.common.announceKeyboard
import com.cruxcoach.android.ui.common.windowView
import com.cruxcoach.android.ui.training.AthleteScreenTest
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Adding an exercise to a workout at the largest font (device check of 0.2.6): above the open keyboard the title, the
 * categories and a button that adds nothing yet left a sliver of the first exercise.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "en")
class ExercisePickerLargeFontTest : AthleteScreenTest() {
    @get:Rule(order = -10) val largestFont = LargestFontRule()

    private var added: List<String>? = null

    private fun showPicker() {
        runBlocking { service.catalogStore.ensureLoaded() }
        render { ExercisePickerSheet(service.catalog, emptySet(), "en", {}, {}, { added = it }) }
        waitForTag("routine_picker_search")
        compose.onNodeWithText("Add exercises").assertExists()
        compose.onNodeWithTag("routine_picker_confirm").assertExists()
    }

    private fun keyboard(open: Boolean) {
        compose.waitForIdle()
        announceKeyboard(compose.onNodeWithTag("routine_picker_search").windowView(), open, height = 130)
        compose.waitForIdle()
    }

    @Test
    fun `what the search finds has the room above the keyboard`() {
        showPicker()
        keyboard(open = true)
        compose.onNodeWithTag("routine_picker_search").performTextReplacement("hang")
        val first = "routine_picker_row_" + service.catalog.search("hang", "en").first().slug
        waitForTag(first)
        compose.onNodeWithTag(first).assertIsDisplayed()
        compose.onNodeWithText("Add exercises").assertDoesNotExist()
        compose.onNodeWithTag("routine_picker_categories").assertDoesNotExist()
        compose.onNodeWithTag("routine_picker_confirm").assertDoesNotExist()

        // With something ticked there is something to add, also without closing the keyboard first.
        click(first)
        waitForTag("routine_picker_confirm")
        keyboard(open = false)
        compose.onNodeWithText("Add exercises").assertExists()
        compose.onNodeWithTag("routine_picker_categories").assertExists()
        click("routine_picker_confirm")
        compose.runOnIdle { assertEquals(listOf(first.removePrefix("routine_picker_row_")), added) }
    }

    @Test
    fun `a chosen category stays in sight`() {
        showPicker()
        compose.onAllNodes(hasClickAction() and hasAnyAncestor(hasTestTag("routine_picker_categories")))[1]
            .performSemanticsAction(SemanticsActions.OnClick)
        keyboard(open = true)
        compose.onNodeWithTag("routine_picker_search").performTextReplacement("hang")
        compose.waitForIdle()
        compose.onNodeWithText("Add exercises").assertDoesNotExist()
        compose.onNodeWithTag("routine_picker_categories").assertExists()
    }
}
