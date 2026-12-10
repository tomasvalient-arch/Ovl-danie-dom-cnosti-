package sk.domov.ovladanie

/*
 * Slovenské názvy hodnôt zariadenia (nikdy surový kód Tuya) a krátke texty pre popis pravidiel z Tuya („zapnúť na 10 %“, „23:00–6:00“).
 * Od 1.84.0 sa tu pravidlá už netvoria ani neupravujú, len pomenúvajú. Súbor nepoužíva Android, testuje sa v JVM (tools/RuleBuilderTest.kt).
 */
object DpNames {
    private val CHANNEL_VERSION = Regex("""_?v\d+$""")
    private val DIGITS = Regex("""\d+""")

    /**
     * Slovenský názov hodnoty [code] zariadenia [d]: vlastný názov z appky (Device.labels, ak ho používateľ zadal), inak
     * všeobecný názov podľa kódu, inak „Ďalšia hodnota“. Kód sa nikdy nevracia.
     */
    fun name(d: Device?, code: String): String {
        d?.schema?.entries?.firstOrNull { it.value.code == code }?.key?.let { n ->
            d.labels[n]?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
        }
        return generic(code)
    }

    /** Všeobecný slovenský názov podľa kódu; číslo okruhu (switch_led_1, bright_value_2) sa pripíše („Zapnutie 1“). */
    fun generic(code: String): String {
        val c = code.trim().lowercase()
        val noVersion = c.replace(CHANNEL_VERSION, "")
        val n = DIGITS.find(noVersion)?.value?.trimStart('0')?.ifEmpty { "0" }
        val stem = noVersion.replace(Regex("""_?\d+"""), "").trim('_')
        fun ch(base: String) = if (n != null) "$base $n" else base
        return when {
            stem == "do_not_disturb" -> "Nerušiť (po výpadku prúdu)"
            stem.contains("backlight") -> "Podsvietenie"
            stem.startsWith("switch") && stem.endsWith("value") -> ch("Stlačenie tlačidla")
            stem.startsWith("switch_inching") || stem == "inching" -> "Impulzný režim"
            stem.startsWith("switch_usb") -> ch("Zapnutie USB")
            stem == "switch" || stem.startsWith("switch_") -> ch("Zapnutie")
            stem.startsWith("bright") && stem.endsWith("min") -> ch("Minimálny jas")
            stem.startsWith("bright") && stem.endsWith("max") -> ch("Maximálny jas")
            stem.startsWith("bright") -> ch("Jas")
            stem.startsWith("temp_value") -> ch("Teplota farby")
            stem.startsWith("colour_data") || stem.startsWith("color_data") -> "Farba"
            stem == "work_mode" || stem == "mode" -> "Režim"
            stem.startsWith("scene_data") || stem == "scene" -> "Scéna"
            stem.startsWith("countdown") -> ch("Odpočet")
            stem == "relay_status" -> "Stav po výpadku prúdu"
            stem == "light_mode" -> "Kontrolka"
            stem.contains("child_lock") -> "Detská poistka"
            stem.startsWith("battery") -> "Batéria"
            stem in setOf("presence_state", "pir_state", "presence", "human_state", "occupancy") -> "Prítomnosť"
            stem == "pir" || stem == "human_motion_state" || stem == "motion_state" -> "Pohyb"
            stem.contains("sensitivity") -> "Citlivosť"
            stem == "control" -> "Ovládanie"
            stem == "cur_power" -> "Výkon"
            stem == "cur_voltage" -> "Napätie"
            stem == "cur_current" -> "Prúd"
            stem == "add_ele" -> "Spotreba"
            stem == "temp_current" || stem == "va_temperature" -> "Teplota"
            stem.contains("humidity") -> "Vlhkosť"
            stem.contains("doorcontact") -> "Dvere"
            stem.startsWith("watersensor") -> "Senzor vody"
            stem.startsWith("smoke_sensor") -> "Senzor dymu"
            stem.startsWith("gas_sensor") -> "Senzor plynu"
            stem == "temper_alarm" -> "Ochrana proti odňatiu"
            stem.startsWith("random") -> "Náhodný čas"
            stem.startsWith("cycle") -> "Cyklus"
            else -> ch("Ďalšia hodnota")
        }
    }

    /** Rovnaké názvy v zozname sa odlíšia číslom: „Zapnutie“, „Zapnutie (2)“. */
    fun unique(names: List<String>): List<String> {
        val seen = HashMap<String, Int>()
        return names.map { n ->
            val k = (seen[n] ?: 0) + 1
            seen[n] = k
            if (k == 1) n else "$n ($k)"
        }
    }
}

object RuleText {
    /** „06:00“ → „6:00“ (hodina bez nuly na začiatku, ako sa píše v texte). */
    fun time(t: String): String = t.trim().let { if (it.length == 5 && it[0] == '0') it.substring(1) else it }

    fun window(w: SceneWindow): String = "${time(w.start)}–${time(w.end)}"

    /** Čo spúšťač nahlási, vetnou časťou po „Keď“: „sa zapne“, „niekto je tu“, „dvojklik“. */
    fun trigger(code: String, value: Any): String = TriggerText.plain(code, value) ?: when {
        value == true && code.startsWith("switch") -> "sa zapne"
        value == false && code.startsWith("switch") -> "sa vypne"
        else -> SceneDps.valueLabel(code, value)
    }

    /** Trvanie po slovensky: 30 s, 90 s, 5 min, 2 h (celé jednotky, inak sekundy). */
    fun duration(sec: Int): String = when {
        sec >= 3600 && sec % 3600 == 0 -> "${sec / 3600} h"
        sec >= 60 && sec % 60 == 0 -> "${sec / 60} min"
        else -> "$sec s"
    }

    /** „zapnúť“, „zapnúť na 10 %“, „zapnúť na 80 %, teplota 30 %“, „zapnúť na 10 %, po 30 s vypnúť“, „vypnúť“, „vypnúť po 30 s“. */
    fun action(a: SceneAction): String {
        if (!a.on) return "vypnúť" + (a.offAfterSec?.let { " po ${duration(it)}" } ?: "")
        val parts = ArrayList<String>()
        a.bright?.let { parts += "na $it %" }
        a.temp?.let { parts += "teplota $it %" }
        var text = "zapnúť" + if (parts.isEmpty()) "" else " " + parts.joinToString(", ")
        a.offAfterSec?.let { text += ", po ${duration(it)} vypnúť" }
        return text
    }
}
