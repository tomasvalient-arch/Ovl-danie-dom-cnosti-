import org.json.JSONObject
import sk.domov.ovladanie.*
import java.io.File

// Pravidlá z Tuya len na zobrazenie (1.84.0): ktoré pravidlá sa týkajú zariadenia a miestnosti, úloha zariadenia v pravidle,
// slovenský popis bez surových hodnôt (áno / nie), počet pravidiel, poznámka. Bez Androidu.

fun check(name: String, cond: Boolean) {
    println((if (cond) "OK   " else "FAIL ") + name)
    if (!cond) throw RuntimeException("FAIL: $name")
}

private fun b(code: String) = DpSchema(code, DpType.BOOLEAN, rawType = "Boolean")
private fun e(code: String, vararg r: String) = DpSchema(code, DpType.ENUM, range = r.toList(), rawType = "Enum")
private fun i(code: String, min: Long, max: Long) = DpSchema(code, DpType.INTEGER, min = min, max = max, rawType = "Integer")

fun main() {
    val sensor = Device(name = "Human presence sensor", ip = "", devId = "bf51a2df6b6996c193szgu", localKey = "", category = "hps", gatewayId = "gw1", cid = "a1b2c3",
        schema = mapOf("101" to e("human_motion_state", "none", "small_move", "large_move")))
    val dim = Device(name = "stmievač chodba", ip = "", devId = "bf49b7e9ce7493a64ajnij", localKey = "", category = "tgq", gatewayId = "gw1", cid = "d4e5f6",
        schema = mapOf("20" to b("switch_led"), "21" to e("work_mode", "white", "colour"), "22" to i("bright_value", 10, 1000), "23" to i("temp_value", 0, 1000)))
    val lamp = Device(name = "lampa kuchyňa", ip = "", devId = "lamp1", localKey = "", category = "dj", gatewayId = "gw1", cid = "e1",
        schema = mapOf("1" to b("switch_led")))
    val devs = listOf(sensor, dim, lamp)

    fun fx(n: String) = JSONObject(File("tools/fixtures/$n.json").readText())
    val rules = TuyaImport.analyze(listOf(fx("tuya-rule-denny-rezim"), fx("tuya-rule-ranny-rezim"), fx("tuya-rule-denna-chodba"), fx("tuya-rule-nocne-osvetlenie-chodba")), devs)
    check("štyri pravidlá z Tuya", rules.size == 4)

    // zariadenie
    val forSensor = TuyaRulesView.forDevice(rules, sensor)
    check("senzor: všetky štyri pravidlá, všetky ako spúšťač", forSensor.size == 4 && forSensor.all { it.part == TuyaRulesView.Part.TRIGGER })
    val forDim = TuyaRulesView.forDevice(rules, dim)
    check("stmievač: štyri pravidlá, všetky ako cieľ", forDim.size == 4 && forDim.all { it.part == TuyaRulesView.Part.TARGET })
    check("lampa: žiadne pravidlo", TuyaRulesView.forDevice(rules, lamp).isEmpty())
    check("zoradené podľa názvu", forDim.map { it.title.lowercase() } == forDim.map { it.title.lowercase() }.sorted())
    check("úloha po slovensky", TuyaRulesView.partText(TuyaRulesView.Part.TRIGGER) == "toto zariadenie ho spúšťa" && TuyaRulesView.partText(TuyaRulesView.Part.TARGET) == "toto zariadenie ovláda" && TuyaRulesView.partText(TuyaRulesView.Part.OTHER) == null)

    // miestnosť
    val chodba = SceneRoom(id = "ch", name = "chodba", devices = listOf(sensor.devId, dim.devId))
    val kuchyna = SceneRoom(id = "k", name = "kuchyňa", devices = listOf(lamp.devId))
    check("chodba: štyri pravidlá", TuyaRulesView.forRoom(rules, chodba, devs).size == 4)
    check("kuchyňa: žiadne pravidlo", TuyaRulesView.forRoom(rules, kuchyna, devs).isEmpty())
    check("miestnosť len s cieľom (stmievač) vidí pravidlá, ktoré ho ovládajú", TuyaRulesView.forRoom(rules, SceneRoom(id = "x", name = "x", devices = listOf(dim.devId)), devs).size == 4)

    // text
    val r1 = rules.first { TuyaRulesView.title(it) == "denný režim chodba" }
    val row = TuyaRulesView.forDevice(listOf(r1), dim).single()
    check("názov a popis pravidla", row.title == "denný režim chodba" && row.text == "Keď veľký pohyb → stmievač chodba zapnúť na 100 %, po 30 s vypnúť")
    check("doplnok: kto ho vykonáva, nie je vypnuté", row.note.contains("brána") && !row.note.contains("Vypnuté"))
    check("popis nemá surové kódy ani áno / nie", row.text.none { false } && listOf("human_motion_state", "switch_led", "true", "false", "áno", "nie ").none { row.text.contains(it) })
    val disabled = TuyaImport.analyze(listOf(JSONObject(File("tools/fixtures/tuya-rule-denny-rezim.json").readText()).put("status", "disable")), devs).single()
    check("vypnuté pravidlo sa označí", TuyaRulesView.note(disabled).startsWith("Vypnuté v Smart Life"))
    val noName = TuyaImport.analyze(listOf(JSONObject(File("tools/fixtures/tuya-rule-denny-rezim.json").readText()).put("name", "  ")), devs).single()
    check("pravidlo bez názvu", TuyaRulesView.title(noName) == "Pravidlo bez názvu")
    val unknownDev = TuyaImport.analyze(listOf(JSONObject(File("tools/fixtures/tuya-rule-denny-rezim.json").readText())), listOf(sensor)).single()
    check("časť zariadení nie je v appke → poznámka", TuyaRulesView.note(unknownDev).contains("nie je v appke"))

    check("počet: žiadne / 1 / 2 / 5 / 7", TuyaRulesView.countText(0) == "žiadne pravidlo" && TuyaRulesView.countText(1) == "1 pravidlo" && TuyaRulesView.countText(2) == "2 pravidlá" && TuyaRulesView.countText(5) == "5 pravidiel" && TuyaRulesView.countText(7) == "7 pravidiel")
    check("poznámka o Smart Life", TuyaRulesView.NOTE == "Pravidlá sa nastavujú v aplikácii Smart Life. Domov ich iba zobrazuje.")

    // hodnoty spúšťača po slovensky (nikdy surové áno / nie)
    check("vypínač: sa zapne / vypne", TriggerText.plain("switch_1", true) == "sa zapne" && TriggerText.plain("switch_1", false) == "sa vypne")
    check("dvere: sa otvoria / zatvoria", TriggerText.plain("doorcontact_state", true) == "sa otvoria" && TriggerText.plain("doorcontact_state", false) == "sa zatvoria")
    check("tlačidlo: krátke / dvojité / dlhé", TriggerText.plain("switch1_value", "click") == "krátke stlačenie" && TriggerText.plain("switch1_value", "double_click") == "dvojité stlačenie" && TriggerText.plain("switch1_value", "long_press") == "dlhé stlačenie")
    check("pohyb: žiadny / malý / veľký, prítomnosť", TriggerText.plain("human_motion_state", "none") == "žiadny pohyb" && TriggerText.plain("x", "none") == "nikto" && TriggerText.plain("human_motion_state", "small_move") == "malý pohyb" && TriggerText.plain("human_motion_state", "large_move") == "veľký pohyb" && TriggerText.plain("presence_state", "presence") == "niekto je tu")
    check("poplach a v poriadku", TriggerText.plain("watersensor_state", "alarm") == "sa spustí poplach" && TriggerText.plain("watersensor_state", "normal") == "je všetko v poriadku")
    check("neznáma hodnota nemá popis", TriggerText.plain("x", "zzz") == null && TriggerText.plain("temperature", true) == null)

    println("TuyaRulesViewTest: všetko OK")
}
