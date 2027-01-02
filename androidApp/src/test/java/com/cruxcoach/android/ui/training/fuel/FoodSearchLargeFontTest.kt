package com.cruxcoach.android.ui.training.fuel

import android.app.Application
import android.view.View
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.cruxcoach.android.ui.training.AthleteScreenTest
import com.cruxcoach.athlete.logic.BlsFood
import com.cruxcoach.athlete.logic.OffProduct
import com.cruxcoach.athlete.model.FoodItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * The food search at the largest font with the keyboard open (device check of 0.2.6): the title, the meal, an empty
 * "My foods" with its two buttons and the source line filled the room, so no result was to be seen.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "en")
class FoodSearchLargeFontTest : AthleteScreenTest() {

    /** The font scale is set before the compose rule starts its activity, and reset after it. */
    @get:Rule(order = -10) val largestFont = object : ExternalResource() {
        override fun before() = RuntimeEnvironment.setFontScale(2f)
        override fun after() = RuntimeEnvironment.setFontScale(1f)
    }

    /** A view of the sheet's own window: the phone reports the keyboard to it. */
    private var sheet: View? = null
    private var created = 0

    private val milk = FoodItem(id = "milk", name = "Oat milk", kcalPer100 = 45.0, proteinPer100 = 1.0, carbsPer100 = 7.0, fatPer100 = 1.5)
    private val banana = BlsFood("F503100", "Banane roh", "Banana raw", kcal = 79.0, protein = 1.3, fat = 0.4, carbs = 15.9)
    private val bar = OffProduct("4000000000024", nameDe = "Riegel", nameEn = "Bar", brand = "Brand", kcal = 400.0, protein = 20.0,
        fat = 15.0, carbs = 45.0, servingG = null, regions = OffProduct.REGION_ENGLISH)

    private fun showSheet() {
        render {
            FoodsSheet(
                foods = listOf(milk), onDismiss = {}, onPick = {}, onToggleFavorite = {}, onDelete = {}, onCreate = { created++ },
                onCreateRecipe = {}, title = "Add food",
                searchBls = { q -> listOf(banana).filter { q in it.nameEn.lowercase() } },
                searchProducts = { q -> listOf(bar).filter { q in "a bar" } },
                addActions = { sheet = LocalView.current },
            )
        }
        compose.waitUntil(WAIT_MS) { sheet != null }
        waitForTag("fuel_foods_search")
    }

    private fun keyboard(open: Boolean) {
        compose.waitForIdle()
        compose.runOnUiThread {
            ViewCompat.dispatchApplyWindowInsets(sheet!!, WindowInsetsCompat.Builder()
                .setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, if (open) KEYBOARD else 0))
                .setVisible(WindowInsetsCompat.Type.ime(), open)
                .build())
        }
        compose.waitForIdle()
    }

    private fun type(text: String) = compose.onNodeWithTag("fuel_foods_search").performTextReplacement(text)

    private fun top(tag: String) = compose.onNodeWithTag(tag).fetchSemanticsNode().positionInRoot.y

    @Test
    fun `what the search finds stands first above the keyboard`() {
        showSheet()
        compose.onNodeWithText("Add food").assertExists()
        keyboard(open = true)
        type("banana")
        waitForTag("fuel_bls_F503100")
        compose.onNodeWithTag("fuel_bls_F503100").assertIsDisplayed()
        // Neither the title and the meal nor an empty "My foods" stands above it.
        compose.onNodeWithText("Add food").assertDoesNotExist()
        compose.onNodeWithText("My foods").assertDoesNotExist()

        // The keyboard closes: the title is back.
        keyboard(open = false)
        compose.onNodeWithText("Add food").assertExists()
        compose.onNodeWithText("My foods").assertDoesNotExist()
    }

    @Test
    fun `a product stands first when the food table has no match`() {
        showSheet()
        keyboard(open = true)
        type("bar")
        waitForTag("fuel_off_4000000000024")
        compose.onNodeWithTag("fuel_off_4000000000024").assertIsDisplayed()
        compose.onNodeWithTag("fuel_foods_bls_hint").assertDoesNotExist()
    }

    @Test
    fun `own foods that match keep their title`() {
        showSheet()
        keyboard(open = true)
        type("milk")
        waitForTag("fuel_food_milk")
        compose.onNodeWithText("My foods").assertExists()
        compose.onNodeWithTag("fuel_food_milk").assertIsDisplayed()
        assertTrue(top("fuel_food_milk") > compose.onNodeWithText("My foods").fetchSemanticsNode().positionInRoot.y)
    }

    @Test
    fun `without a match the way to a new food stays`() {
        showSheet()
        keyboard(open = true)
        type("xyz")
        compose.waitUntil(WAIT_MS) {
            runCatching { compose.onNodeWithTag("fuel_foods_list").performScrollToNode(hasTestTag("fuel_food_new")) }.isSuccess
        }
        compose.onNodeWithTag("fuel_recipe_new").assertExists()
        compose.onNodeWithTag("fuel_food_new").performSemanticsAction(SemanticsActions.OnClick)
        compose.runOnIdle { assertEquals(1, created) }
    }

    private companion object {
        /** Leaves about the room above it that the phone of the device check had. */
        const val KEYBOARD = 130
    }
}
