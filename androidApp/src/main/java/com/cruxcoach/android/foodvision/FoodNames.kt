package com.cruxcoach.android.foodvision

import com.cruxcoach.athlete.data.AthleteRepository
import com.cruxcoach.athlete.logic.Recipe

/**
 * A food of the bundled table is saved with its name in the language of that day. After the app's language changed the
 * list read "Banane roh" in English, and "banana" did not find it (#153). Only names the table itself gave are
 * replaced; what the athlete typed stays.
 */
object FoodNames {

    suspend fun follow(repo: AthleteRepository, table: BlsRepository, german: Boolean) {
        val items = repo.foodItems()
        val recipes = items.filter { it.source == Recipe.SOURCE }.map { it.id }
        // Every food once, with the names it is saved under: however often it was eaten, the table is asked once.
        val saved = items.map { it.id to it.name } + repo.foodLogNames(PREFIX) +
            recipes.flatMap { id -> repo.recipe(id)?.ingredients.orEmpty().map { it.foodItemId to it.name } }
        val renamed = HashMap<Pair<String, String>, String>()
        saved.filter { it.first.startsWith(PREFIX) }.groupBy({ it.first }, { it.second }).forEach { (id, names) ->
            val food = table.food(id.removePrefix(PREFIX)) ?: return@forEach
            val current = (if (german) food.nameDe else food.nameEn).takeIf { it.isNotBlank() } ?: return@forEach
            names.filter { it != current && (it == food.nameDe || it == food.nameEn) }.forEach { renamed[id to it] = current }
        }
        if (renamed.isEmpty()) return

        renamed.forEach { (food, name) -> repo.renameFood(food.first, from = food.second, to = name) }
        recipes.forEach { id ->
            // Read again with the write: a recipe edited or deleted since stays as it is now.
            repo.transaction {
                val recipe = repo.recipe(id) ?: return@transaction
                val ingredients = recipe.ingredients.map { i -> renamed[i.foodItemId to i.name]?.let { i.copy(name = it) } ?: i }
                if (ingredients != recipe.ingredients) repo.saveRecipe(id, recipe.copy(ingredients = ingredients))
            }
        }
    }

    private const val PREFIX = BlsRepository.SOURCE + ":"
}
