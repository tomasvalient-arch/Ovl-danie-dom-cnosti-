import sk.domov.ovladanie.*

// Slovenské názvy hodnôt (nikdy surový kód) a krátke texty pre popis pravidiel z Tuya (od 1.84.0 sa pravidlá netvoria ani neupravujú). Bez Androidu.

fun check(name: String, cond: Boolean) {
    println((if (cond) "OK   " else "FAIL ") + name)
    if (!cond) throw RuntimeException("FAIL: $name")
}

private fun b(code: String) = DpSchema(code, DpType.BOOLEAN, rawType = "Boolean")
private fun e(code: String, vararg r: String) = DpSchema(code, DpType.ENUM, range = r.toList(), rawType = "Enum")
private fun i(code: String, min: Long, max: Long) = DpSchema(code, DpType.INTEGER, min = min, max = max, rawType = "Integer")

fun main() {
    // ---- názvy hodnôt
    val expected = mapOf(
        "switch_led" to "Zapnutie", "switch_led_1" to "Zapnutie 1", "switch_1" to "Zapnutie 1", "switch_3" to "Zapnutie 3", "switch" to "Zapnutie",
        "bright_value" to "Jas", "bright_value_v2" to "Jas", "bright_value_1" to "Jas 1", "temp_value" to "Teplota farby", "temp_value_v2" to "Teplota farby",
        "do_not_disturb" to "Nerušiť (po výpadku prúdu)", "colour_data" to "Farba", "colour_data_v2" to "Farba", "work_mode" to "Režim",
        "switch_backlight" to "Podsvietenie", "relay_status" to "Stav po výpadku prúdu", "countdown_1" to "Odpočet 1", "battery_percentage" to "Batéria",
        "presence_state" to "Prítomnosť", "sensitivity" to "Citlivosť", "switch1_value" to "Stlačenie tlačidla 1",
    )
    for ((code, name) in expected) check("názov: $code → $name", DpNames.generic(code) == name)
    val odd = listOf("xyz_abc", "foo_bar_7", "switch_led", "bright_value_v2", "zzz")
    check("žiadny názov neobsahuje surový kód (podčiarkovník, anglické slová)", odd.all { c -> DpNames.generic(c).let { n -> !n.contains('_') && !n.contains(c) || c == "zzz" && !n.contains(c) } } &&
        DpNames.generic("xyz_abc") == "Ďalšia hodnota" && DpNames.generic("foo_bar_7") == "Ďalšia hodnota 7")
    val dev = Device(name = "Stmievač", ip = "", devId = "d", localKey = "", schema = mapOf("1" to b("switch_led"), "9" to b("do_not_disturb")), labels = mapOf("1" to "Svetlo v strope"))
    check("vlastný názov z appky má prednosť, inak všeobecný", DpNames.name(dev, "switch_led") == "Svetlo v strope" && DpNames.name(dev, "do_not_disturb") == "Nerušiť (po výpadku prúdu)" && DpNames.name(null, "bright_value_v2") == "Jas")
    check("rovnaké názvy sa odlíšia číslom", DpNames.unique(listOf("Zapnutie", "Jas", "Zapnutie")) == listOf("Zapnutie", "Jas", "Zapnutie (2)"))

    // ---- hodnoty spúšťača
    check("hodnoty: radar", SceneDps.valueLabel("presence_state", "presence") == "niekto je tu" && SceneDps.valueLabel("presence_state", "none") == "nikto" &&
        SceneDps.valueLabel("presence_state", "large_move") == "veľký pohyb" && SceneDps.valueLabel("presence_state", "peaceful") == "pokoj (niekto sedí)")
    check("hodnoty: vypínač a tlačidlo; neznáma hodnota bez podčiarkovníka", SceneDps.valueLabel("switch_1", true) == "zapnutie" && SceneDps.valueLabel("switch1_value", "double_click") == "dvojité stlačenie" &&
        SceneDps.valueLabel("x", "some_new_value") == "some new value" && SceneDps.valueLabel("relay_status", "memory") == "posledný stav")
    check("veta po „Keď“", RuleText.trigger("switch_1", true) == "sa zapne" && RuleText.trigger("switch_1", false) == "sa vypne" && RuleText.trigger("presence_state", "presence") == "niekto je tu")

    // ---- texty pre popis pravidiel z Tuya
    check("popis akcie: zapnúť, jas, teplota, po N vypnúť", RuleText.action(SceneAction(true)) == "zapnúť" && RuleText.action(SceneAction(true, bright = 10)) == "zapnúť na 10 %" &&
        RuleText.action(SceneAction(true, bright = 80, temp = 30)) == "zapnúť na 80 %, teplota 30 %" && RuleText.action(SceneAction(false)) == "vypnúť" &&
        RuleText.action(SceneAction(true, bright = 10, offAfterSec = 30)) == "zapnúť na 10 %, po 30 s vypnúť" && RuleText.action(SceneAction(false, offAfterSec = 90)) == "vypnúť po 90 s")
    check("okno: 23:00–6:00", RuleText.window(SceneWindow("23:00", "06:00")) == "23:00–6:00")
    check("čas: 06:00 → 6:00, 00:30 → 0:30, 12:05 ostane", RuleText.time("06:00") == "6:00" && RuleText.time("00:30") == "0:30" && RuleText.time("12:05") == "12:05")
    check("trvanie: sekundy, minúty, hodiny", RuleText.duration(30) == "30 s" && RuleText.duration(300) == "5 min" && RuleText.duration(3600) == "1 h")
    println("RuleBuilderTest: všetko OK")
}
