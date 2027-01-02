package com.cruxcoach.android.ui.training.fuel

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import com.cruxcoach.android.foodvision.BlsRepository
import com.cruxcoach.android.foodvision.DeviceFactsReader
import com.cruxcoach.android.foodvision.FoodNames
import com.cruxcoach.android.foodvision.VisionModelStore
import com.cruxcoach.android.ui.training.AthleteScreenTest
import com.cruxcoach.athlete.logic.MacroTotals
import com.cruxcoach.athlete.logic.Recipe
import com.cruxcoach.athlete.model.FoodItem
import com.cruxcoach.athlete.model.FoodLogEntry
import com.cruxcoach.athlete.model.Meal
import com.cruxcoach.athlete.model.UnitSystem
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.spyk
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Nutrition lines that named another number, unit or language than the rest of the page (#153, "Nutrition"). */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "w360dp-h800dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class FuelDisplayFixesTest : AthleteScreenTest() {

    @Test
    fun `saved foods of the table follow the language of the app and typed names stay`() {
        val day = service.today().toString()
        repo.saveFoodItem(FoodItem("bls:F503100", "Banane roh", kcalPer100 = 79.0, source = BlsRepository.SOURCE))
        repo.saveFoodItem(FoodItem("own", "Banane roh", kcalPer100 = 79.0, source = "portion"))
        repo.saveFoodLog(FoodLogEntry("e1", day, 1, Meal.LUNCH, foodItemId = "bls:F503100", name = "Banane roh", amountG = 120.0))
        repo.saveFoodLog(FoodLogEntry("e2", day, 2, Meal.LUNCH, foodItemId = "bls:F503100", name = "My banana", amountG = 120.0))
        val recipe = Recipe("Brei", 1, listOf(Recipe.Ingredient("bls:F503100", "Banane roh", 100.0, kcalPer100 = 79.0)))
        repo.saveFoodItem(recipe.toFoodItem("dish", 1))
        repo.saveRecipe("dish", recipe)

        runBlocking { FoodNames.follow(repo, BlsRepository(context), german = false) }

        assertEquals("Banana raw", repo.foodItem("bls:F503100")!!.name)
        assertEquals("Banane roh", repo.foodItem("own")!!.name)
        assertEquals(mapOf("e1" to "Banana raw", "e2" to "My banana"), repo.foodLog(day).associate { it.id to it.name })
        assertEquals("Banana raw", repo.recipe("dish")!!.ingredients.single().name)
        assertEquals("Brei", repo.foodItem("dish")!!.name)

        runBlocking { FoodNames.follow(repo, BlsRepository(context), german = true) }
        assertEquals("Banane roh", repo.foodItem("bls:F503100")!!.name)
        assertEquals("My banana", repo.foodLog(day).first { it.id == "e2" }.name)
    }

    @Test
    fun `the table is asked once per food and what the athlete does meanwhile stays`() {
        val day = service.today().toString()
        fun entry(id: String) = FoodLogEntry(id, day, 1, Meal.LUNCH, foodItemId = "bls:F503100", name = "Banane roh", amountG = 120.0)
        val recipe = Recipe("Brei", 1, listOf(Recipe.Ingredient("bls:F503100", "Banane roh", 100.0, kcalPer100 = 79.0)))
        repo.saveFoodItem(FoodItem("bls:F503100", "Banane roh", kcalPer100 = 79.0, source = BlsRepository.SOURCE))
        for (n in 1..5) repo.saveFoodLog(entry("e$n"))
        repo.saveRecipe("dish", recipe)
        repo.saveRecipe("gone", recipe.copy(name = "Kuchen"))
        // While the names are looked up, the athlete deletes an entry and a recipe and changes an amount.
        val table = spyk(BlsRepository(context))
        coEvery { table.food("F503100") } coAnswers {
            repo.deleteFoodLog("e2")
            repo.saveFoodLog(entry("e3").copy(amountG = 200.0))
            repo.deleteFoodItem("gone")
            callOriginal()
        }

        runBlocking { FoodNames.follow(repo, table, german = false) }

        coVerify(exactly = 1) { table.food(any()) }
        assertEquals(mapOf("e1" to 120.0, "e3" to 200.0, "e4" to 120.0, "e5" to 120.0), repo.foodLog(day).associate { it.id to it.amountG })
        assertEquals(setOf("Banana raw"), repo.foodLog(day).map { it.name }.toSet())
        assertEquals("Banana raw", repo.recipe("dish")!!.ingredients.single().name)
        assertNull(repo.recipe("gone"))
        assertNull(repo.foodItem("gone"))
    }

    @Test
    fun `a food without values says so and table values are whole and in the unit of the athlete`() {
        render {
            Column {
                Text(macrosText(null, null, null, null, showCalories = true), Modifier.testTag("none"))
                Text(macrosText(null, null, null, MacroTotals.Energy(120.0, false), showCalories = true), Modifier.testTag("energy"))
                Text(per100Text(371.8, 13.22, 58.7, 7.04, UnitSystem.METRIC), Modifier.testTag("metric"))
                Text(per100Text(371.8, 13.22, 58.7, 7.04, UnitSystem.IMPERIAL), Modifier.testTag("us"))
            }
        }
        compose.onNodeWithTag("none").assertTextEquals("No nutrition values")
        compose.onNodeWithTag("energy").assertTextEquals("120\u00A0kcal")
        compose.onNodeWithTag("metric").assertTextEquals("per 100\u00A0g: 372\u00A0kcal · C\u00A059 · P\u00A013 · F\u00A07\u00A0g")
        compose.onNodeWithTag("us").assertTextEquals("per 3.5\u00A0oz: 372\u00A0kcal · C\u00A059 · P\u00A013 · F\u00A07\u00A0g")
    }

    private fun tagPrefix(prefix: String) = SemanticsMatcher("testTag starts with $prefix") {
        it.config.getOrNull(SemanticsProperties.TestTag)?.startsWith(prefix) == true
    }

    @Test
    fun `the piece buttons of a typed meal stand in one row`() {
        val photo = FoodPhotoViewModel(context, service, VisionModelStore(context), BlsRepository(context), DeviceFactsReader(context)).tracked()
        photo.onText("2 Bananen")
        // Nothing is on screen yet, so nothing runs the main looper the view model answers on.
        val main = org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
        compose.waitUntil(WAIT_MS) { main.idle(); photo.state.value.phase is PhotoPhase.Review }
        render { ReviewPane(photo.state.value.phase as PhotoPhase.Review, Meal.LUNCH, photo) {} }
        compose.waitUntil(WAIT_MS) { compose.onAllNodes(tagPrefix("fuel_photo_piece_more_")).fetchSemanticsNodes().size == 1 }
        compose.onNode(tagPrefix("fuel_photo_piece_more_")).performScrollTo()
        val less = compose.onNode(tagPrefix("fuel_photo_piece_less_")).getBoundsInRoot()
        val more = compose.onNode(tagPrefix("fuel_photo_piece_more_")).getBoundsInRoot()
        assertEquals(less.top, more.top)
        assertTrue(more.left > less.right, "$less $more")
    }
}
