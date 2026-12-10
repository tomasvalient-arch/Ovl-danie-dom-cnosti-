package sk.domov.ovladanie

/** Malé spoločné pomocné funkcie (texty a porovnanie hodnôt zariadení). Čistý Kotlin bez Androidu. */

/** Rovnaká hodnota (čísla bez ohľadu na Int/Long, text bez ohľadu na veľkosť písmen). */
fun sameValue(a: Any?, b: Any?): Boolean = when {
    a == null || b == null -> false
    a is Number && b is Number -> a.toDouble() == b.toDouble()
    a is String && b is String -> a.equals(b, ignoreCase = true)
    else -> a == b
}

/** „vypne 4 zariadenia“ – slovenské tvary. */
fun devicesText(n: Int): String = when (n) {
    1 -> "1 zariadenie"
    2, 3, 4 -> "$n zariadenia"
    else -> "$n zariadení"
}
