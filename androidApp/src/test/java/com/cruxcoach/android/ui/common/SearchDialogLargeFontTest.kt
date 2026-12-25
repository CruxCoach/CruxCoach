package com.cruxcoach.android.ui.common

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTextReplacement
import com.cruxcoach.android.ui.map.MapVenue
import com.cruxcoach.android.ui.settings.GymBoardPickerState
import com.cruxcoach.android.ui.settings.GymBoardPickerViewModel
import com.cruxcoach.android.ui.settings.GymBoardSearchSheet
import com.cruxcoach.android.ui.spraywall.SprayGymPickerDialog
import com.cruxcoach.android.ui.training.fuel.ChooseFoodDialog
import com.cruxcoach.android.ui.training.fuel.FoodPhotoViewModel
import com.cruxcoach.athlete.logic.BlsFood
import com.cruxcoach.athlete.model.UnitSystem
import com.cruxcoach.data.repository.AccessType
import com.cruxcoach.data.repository.Adjustability
import com.cruxcoach.data.repository.BoardLocation
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

/**
 * The app's dialogs with a search, at the largest font: while something is typed with the keyboard open, title and
 * buttons leave their room to what it finds. The dialogs have a window of their own, which hears of the keyboard.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "en")
class SearchDialogLargeFontTest {
    @get:Rule(order = -10) val largestFont = LargestFontRule()
    @get:Rule val compose = createComposeRule(effectsOnTestThread())

    private fun show(content: @Composable () -> Unit) {
        compose.setContent { MaterialTheme { content() } }
        compose.waitForIdle()
    }

    private fun keyboard(open: Boolean) {
        compose.waitForIdle()
        announceKeyboard(ShadowDialog.getLatestDialog().window!!.decorView, open, height = 130)
        compose.waitForIdle()
    }

    private fun waitForTag(tag: String) =
        compose.waitUntil(WAIT_MS) { compose.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }

    /** Typed with the keyboard open, [found] shows without [around]; the keyboard closes and [around] is back. */
    private fun assertMakesRoom(field: String, typed: String, found: String, around: List<String>) {
        around.forEach { compose.onNodeWithText(it).assertExists() }
        keyboard(open = true)
        // Nothing typed yet: nothing to make room for.
        around.forEach { compose.onNodeWithText(it).assertExists() }
        compose.onNodeWithTag(field).performTextReplacement(typed)
        waitForTag(found)
        around.forEach { compose.onNodeWithText(it).assertDoesNotExist() }
        keyboard(open = false)
        around.forEach { compose.onNodeWithText(it).assertExists() }
        compose.onNodeWithTag(found).assertExists()
    }

    @Test
    fun `the gym of a spray wall`() {
        val venues = listOf(MapVenue("Boulderhaus", 48.0, 11.0, "Boulderhaus", "Ulm", "DE", emptyList()))
        show { SprayGymPickerDialog(venues, current = null, onPick = {}, onDismiss = {}) }
        assertMakesRoom("spray_gym_search", "boulder", found = "spray_gym_row", around = listOf("Where is the wall?", "Cancel"))
    }

    @Test
    fun `another food for a photo`() {
        val banana = BlsFood("F503100", "Banane roh", "Banana raw", kcal = 79.0, protein = 1.3, fat = 0.4, carbs = 15.9)
        val viewModel = mockk<FoodPhotoViewModel>(relaxed = true) {
            every { units } returns UnitSystem.METRIC
            coEvery { searchWithProducts(any()) } returns listOf(banana)
        }
        show { ChooseFoodDialog(suggestions = emptyList(), viewModel = viewModel, allowNone = false, onDismiss = {}, onPick = {}) }
        assertMakesRoom("fuel_photo_search", "banana", found = "fuel_photo_pick_F503100", around = listOf("Choose a food", "Cancel"))
    }

    private val gym = BoardLocation(
        id = "g1", name = "Boulderhaus", lat = 0.0, lng = 0.0, address = null, city = "Ulm", countryCode = "DE", phone = null, email = null,
        url = null, instagram = null, layoutName = null, layoutId = 1, sizeLabel = null, productSizeId = null,
        accessType = AccessType.PUBLIC, adjustability = Adjustability.UNKNOWN, fixedAngle = null, frameMaker = null,
    )

    private fun showGymSearch() {
        val state = MutableStateFlow(GymBoardPickerState(enabled = true))
        val viewModel = mockk<GymBoardPickerViewModel>(relaxed = true)
        every { viewModel.state } returns state
        every { viewModel.onQueryChange(any()) } answers {
            val typed = firstArg<String>()
            state.update { it.copy(query = typed, results = if (typed.isEmpty()) emptyList() else listOf(gym)) }
        }
        show { GymBoardSearchSheet({}, {}, {}, vm = viewModel, boardPickerViewModel = mockk(relaxed = true)) }
    }

    @Test
    fun `the gym whose board to use`() {
        showGymSearch()
        assertMakesRoom("gym_search_field", "boulder", found = "gym_result_g1", around = listOf("Find your gym", "Close"))
    }

    /** At any font: the button and its note stood above the field and left the gyms found below the edge. */
    @Test
    fun `gyms nearby are offered until something is typed`() {
        showGymSearch()
        compose.onNodeWithTag("gym_nearby").assertExists()
        compose.onNodeWithTag("gym_search_field").performTextReplacement("boulder")
        waitForTag("gym_result_g1")
        compose.onNodeWithTag("gym_nearby").assertDoesNotExist()
        compose.onNodeWithTag("gym_search_field").performTextReplacement("")
        waitForTag("gym_nearby")
    }

    private companion object {
        const val WAIT_MS = 60_000L
    }
}
