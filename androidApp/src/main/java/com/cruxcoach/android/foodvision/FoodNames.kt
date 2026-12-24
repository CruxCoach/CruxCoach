package com.cruxcoach.android.foodvision

import com.cruxcoach.athlete.data.AthleteRepository

/**
 * A food of the bundled table is saved with its name in the language of that day. After the app's language changed the
 * list read "Banane roh" in English, and "banana" did not find it (#153). Only names the table itself gave are
 * replaced; what the athlete typed stays.
 */
object FoodNames {

    suspend fun follow(repo: AthleteRepository, table: BlsRepository, german: Boolean) {
        // The name in the app's language, or null while nothing has to change. Reads the table only for its own foods.
        suspend fun renamed(foodItemId: String?, name: String): String? {
            val code = foodItemId?.takeIf { it.startsWith(PREFIX) }?.removePrefix(PREFIX) ?: return null
            val food = table.food(code) ?: return null
            val current = if (german) food.nameDe else food.nameEn
            return current.takeIf { it.isNotBlank() && it != name && (name == food.nameDe || name == food.nameEn) }
        }
        repo.foodItems().forEach { item ->
            renamed(item.id, item.name)?.let { repo.saveFoodItem(item.copy(name = it)) }
            val recipe = repo.recipe(item.id) ?: return@forEach
            val ingredients = recipe.ingredients.map { i -> renamed(i.foodItemId, i.name)?.let { i.copy(name = it) } ?: i }
            if (ingredients != recipe.ingredients) repo.saveRecipe(item.id, recipe.copy(ingredients = ingredients))
        }
        repo.foodLogBetween(FIRST_DAY, LAST_DAY).forEach { entry ->
            renamed(entry.foodItemId, entry.name)?.let { repo.saveFoodLog(entry.copy(name = it)) }
        }
    }

    private const val PREFIX = BlsRepository.SOURCE + ":"
    private const val FIRST_DAY = "0000-01-01"
    private const val LAST_DAY = "9999-12-31"
}
