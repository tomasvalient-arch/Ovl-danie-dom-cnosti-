package sk.domov.ovladanie

import androidx.compose.runtime.saveable.Saver

/**
 * Uloženie rozpracovaného objektu (otvorený editor) pri otočení, zmene témy alebo reštarte procesu cez rememberSaveable.
 * Objekt sa uloží v tom istom JSON tvare, ako ho appka ukladá natrvalo (M1, 1.69.1).
 */
object Saveables {
    private fun <T : Any> json(save: (T) -> String, restore: (String) -> T?): Saver<T?, String> =
        Saver(save = { v -> v?.let { runCatching { save(it) }.getOrNull() } }, restore = { s -> runCatching { restore(s) }.getOrNull() })

    val event: Saver<EventItem?, String> = json({ Events.toJson(listOf(it)) }, { Events.fromJson(it).firstOrNull() })
    val shopItem: Saver<ShopItem?, String> = json({ ShoppingList.toJson(listOf(it)) }, { ShoppingList.fromJson(it).firstOrNull() })
    val recipe: Saver<Meals.Recipe?, String> = json({ Meals.recipesToJson(listOf(it)) }, { Meals.recipesFromJson(it).firstOrNull() })
    val reminder: Saver<Reminder?, String> = json({ Reminders.toJson(listOf(it)) }, { Reminders.fromJson(it).firstOrNull() })
    val pantryItem: Saver<Meals.PantryItem?, String> = json({ Meals.pantryToJson(listOf(it)) }, { Meals.pantryFromJson(it).firstOrNull() })
}

/** Riadky ingrediencií v editore receptu – aj prázdne (rozpísané), ktoré úložný formát vynecháva. */
val ingredientsSaver: Saver<List<Meals.Ingredient>, String> = Saver(
    save = { list ->
        val a = org.json.JSONArray()
        list.forEach { a.put(org.json.JSONArray().put(it.name).put(it.amount.takeIf { d -> d.isFinite() } ?: 0.0).put(it.unit)) }
        a.toString()
    },
    restore = { s ->
        runCatching {
            val a = org.json.JSONArray(s)
            (0 until a.length()).map { i ->
                val x = a.getJSONArray(i)
                Meals.Ingredient(x.optString(0), x.optDouble(1, 0.0), x.optString(2).ifBlank { "ks" })
            }
        }.getOrNull()
    },
)
