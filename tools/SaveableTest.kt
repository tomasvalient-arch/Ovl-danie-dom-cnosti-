import sk.domov.ovladanie.*

/** M1 (1.69.1): otvorený editor sa ukladá cez rememberSaveable v JSON tvare úložiska – musí sa vrátiť celý. */
fun main() {
    fun check(name: String, cond: Boolean) {
        if (!cond) throw IllegalStateException("FAIL: $name")
        println("ok  $name")
    }
    val e = EventItem("e1", "Mama", birthday = true, year = 1960, month = 2, day = 29, yearly = true, offsets = listOf(7, 0),
        meninyMonth = 5, meninyDay = 3, startMin = -1, endMin = -1, color = "rose")
    check("udalosť tam a späť", Events.fromJson(Events.toJson(listOf(e))).firstOrNull() == e)
    val rep = EventItem("e2", "Kurz", birthday = false, year = 2026, month = 12, day = 2, yearly = false, offsets = listOf(1, 0),
        repeat = Repeat(RepeatUnit.WEEK, every = 2, weekdays = listOf(1, 3), until = java.time.LocalDate.of(2027, 3, 1)))
    check("udalosť s opakovaním (1.69.5) tam a späť", Events.fromJson(Events.toJson(listOf(rep))).firstOrNull() == rep)
    val s = ShopItem("s1", "mlieko 2 l", done = false, addedAt = 123L, addedById = "p1", addedByName = "Tomáš", list = ShopListKind.MINE)
    check("položka nákupu tam a späť", ShoppingList.fromJson(ShoppingList.toJson(listOf(s))).firstOrNull() == s)
    val r = Meals.Recipe(Meals.newRecipeId(), "", portions = 2, ingredients = listOf(Meals.Ingredient("múka", 500.0, "g")), steps = listOf("miešaj"))
    check("nový recept bez názvu tam a späť", Meals.recipesFromJson(Meals.recipesToJson(listOf(r))).firstOrNull() == r)
    val p = Meals.PantryItem("p1", "ryža", 1.5, "kg", always = true, expires = "2026-12-24", pieceG = 0.0, pack = 1000.0)
    check("zásoba tam a späť", Meals.pantryFromJson(Meals.pantryToJson(listOf(p))).firstOrNull() == p)
    println("SaveableTest ok")
}
