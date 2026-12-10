package sk.domov.ovladanie

import java.util.Locale

/*
 * Slovenský popis hodnôt spúšťača v pravidlách z Tuya (nikdy surové áno / nie): vypínač „sa zapne“, tlačidlo „krátke stlačenie“,
 * pohyb „veľký pohyb“, dvere „sa otvoria“. Súbor nepoužíva Android, testuje sa v JVM (tools/TriggerTextTest.kt).
 */
/** Slovenský popis hodnoty spúšťača. Hodnota, ktorú nepoznáme, nemá popis (null) a v appke je len v Pokročilé s kódom. */
object TriggerText {
    private val CONTACT = listOf("doorcontact", "contact_state")

    fun isContact(code: String) = CONTACT.any { code.lowercase(Locale.ROOT).contains(it) }

    /** Veta po „Keď“: „sa zapne“, „krátke stlačenie“, „veľký pohyb“, „sa otvoria“; null = neznáma hodnota. */
    fun plain(code: String, value: Any): String? {
        val c = code.lowercase(Locale.ROOT)
        if (value is Boolean) return when {
            isContact(c) -> if (value) "sa otvoria" else "sa zatvoria"
            SceneDps.isTargetSwitchCode(c) -> if (value) "sa zapne" else "sa vypne"
            else -> null
        }
        return when (value.toString().lowercase(Locale.ROOT)) {
            "click", "single_click", "single", "press" -> "krátke stlačenie"
            "double_click", "double" -> "dvojité stlačenie"
            "long_press", "long", "hold" -> "dlhé stlačenie"
            "presence", "pir" -> "niekto je tu"
            "none" -> if (c in SceneDps.MOTION_CODE_SET) "žiadny pohyb" else "nikto"
            "peaceful" -> "pokoj (niekto sedí)"
            "motion", "move" -> "pohyb"
            "small_move" -> "malý pohyb"
            "large_move" -> "veľký pohyb"
            "alarm" -> "sa spustí poplach"
            "normal" -> "je všetko v poriadku"
            "open", "opened" -> "sa otvoria"
            "close", "closed" -> "sa zatvoria"
            else -> null
        }
    }
}
