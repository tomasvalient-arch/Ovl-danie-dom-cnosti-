import org.json.JSONArray
import org.json.JSONObject
import sk.domov.ovladanie.*

// Miestnosti a popis hodnôt (od 1.84.0 bez zápisu pravidiel): tlačidlá zo schémy (viacnásobný vypínač, scénický, radar, dvere),
// ukladanie miestností bez pravidiel (staré „switches“ z 1.73 – 1.83 sa zahodia), zlúčenie zálohy, režim vykonávania. Bez Androidu.

fun check(name: String, cond: Boolean) {
    println((if (cond) "OK   " else "FAIL ") + name)
    if (!cond) throw RuntimeException("FAIL: $name")
}

fun b(code: String) = DpSchema(code, DpType.BOOLEAN, rawType = "Boolean")
fun e(code: String, vararg r: String) = DpSchema(code, DpType.ENUM, range = r.toList(), rawType = "Enum")
fun i(code: String, min: Long, max: Long) = DpSchema(code, DpType.INTEGER, min = min, max = max, rawType = "Integer")

val GANG3 = Device(name = "Vypínač 3x", ip = "", devId = "sw3", localKey = "", category = "kg", gatewayId = "gw1", cid = "a1",
    schema = mapOf("1" to b("switch_1"), "2" to b("switch_2"), "3" to b("switch_3"), "13" to b("switch_backlight"),
        "101" to e("presence_state", "none", "presence"), "102" to i("sensitivity", 0, 10), "14" to e("relay_status", "on", "off", "memory")))
val SCENE_SW = Device(name = "Scénický", ip = "", devId = "wx", localKey = "", category = "wxkg", gatewayId = "gw1", cid = "a2",
    schema = mapOf("1" to e("switch1_value", "single_click", "double_click", "long_press"), "2" to e("switch2_value", "single_click", "double_click", "long_press"), "10" to i("battery_percentage", 0, 100)))
val BARE = Device(name = "Neznámy", ip = "", devId = "bare", localKey = "", gatewayId = "gw1", cid = "a3")
val DIMMER = Device(name = "Stmievač obývačka", ip = "", devId = "dim", localKey = "", category = "tgq", gatewayId = "gw1", cid = "b1",
    schema = mapOf("1" to b("switch_led_1"), "2" to i("bright_value_1", 10, 1000), "3" to i("brightness_min_1", 10, 1000)))
val BULB = Device(name = "Žiarovka", ip = "", devId = "bulb", localKey = "", category = "dj", gatewayId = "gw1", cid = "b2",
    schema = mapOf("20" to b("switch_led"), "21" to e("work_mode", "white", "colour", "scene"), "22" to i("bright_value_v2", 10, 1000), "23" to i("temp_value_v2", 0, 1000)))
val FAR = DIMMER.copy(devId = "far", gatewayId = "gw2")

fun main() {
    // ------------------------------------------------ tlačidlá zo schémy
    val ch3 = SceneDps.channels(GANG3)
    check("3-násobný: tlačidlá 1, 2, 3 + radar", ch3.map { it.key } == listOf("1", "2", "3", "presence"))
    check("3-násobný: názvy", ch3.map { it.label } == listOf("Tlačidlo 1", "Tlačidlo 2", "Tlačidlo 3", "Radar (prítomnosť)"))
    check("tlačidlo 2: zapnutie / vypnutie switch_2 (bez podsvietenia a relay_status)",
        ch3[1].options.map { it.code to it.value } == listOf("switch_2" to true, "switch_2" to false) && ch3.flatMap { it.options }.none { it.code == "switch_backlight" || it.code == "relay_status" })
    check("radar: niekto je tu / nikto", ch3[3].options.map { it.label }.toSet() == setOf("niekto je tu", "nikto"))
    val chW = SceneDps.channels(SCENE_SW)
    check("scénický: 2 tlačidlá s krátke / dvojité / dlhé", chW.map { it.label } == listOf("Tlačidlo 1", "Tlačidlo 2") &&
        chW[0].options.map { it.label } == listOf("krátke stlačenie", "dvojité stlačenie", "dlhé stlačenie") && chW[1].options.all { it.code == "switch2_value" })
    val chB = SceneDps.channels(BARE)
    check("bez schémy: odhad switch_1", chB.single().guessed && chB.single().options.map { it.code }.distinct() == listOf("switch_1"))
    check("jeden okruh: „Vypínač“", SceneDps.channels(GANG3.copy(schema = mapOf("1" to b("switch_1")))).single().label == "Vypínač")
    check("svetlo: kódy zo schémy", SceneDps.lightSwitchCodes(BULB).first() == "switch_led" && SceneDps.lightBrightCodes(BULB) == listOf("bright_value_v2") &&
        SceneDps.lightTempCodes(BULB) == listOf("temp_value_v2") && SceneDps.lightBrightCodes(DIMMER) == listOf("bright_value_1"))
    check("svetlo bez schémy: switch_led", SceneDps.lightSwitchCodes(BARE) == listOf("switch_led"))

    // ------------------------------------------------ režim vykonávania, strany zoznamu, oneskorenie
    check("najhorší režim", GatewayScenes.worstMode(listOf("local", "cloud")) == "cloud" && GatewayScenes.worstMode(listOf("local")) == "local" &&
        GatewayScenes.worstMode(listOf("local", "")) == "" && GatewayScenes.worstMode(listOf("lan", "local")) == "lan" && GatewayScenes.worstMode(emptyList()) == "")
    check("zoznam: has_more / total", GatewayScenes.hasMore(JSONObject("{\"result\":{\"has_more\":true}}"), 100) && !GatewayScenes.hasMore(JSONObject("{\"result\":{\"total\":3,\"page_no\":1,\"list\":[]}}"), 100))
    check("oneskorenie: sekundy a starší tvar", GatewayScenes.delaySeconds(JSONObject("{\"delay_seconds\":30}")) == 30 && GatewayScenes.delaySeconds(JSONObject("{\"minutes\":2,\"seconds\":5}")) == 125)

    // ------------------------------------------------ miestnosti: JSON bez pravidiel
    val room = SceneRoom(id = "R1", name = "Obývačka", devices = listOf("gw1", "dim"))
    val back = GatewayScenes.fromJson(GatewayScenes.toJson(listOf(room)))
    check("JSON: tam a späť (názov a zariadenia)", back == listOf(room))
    check("JSON: neukladá žiadne pravidlá ani spúšťače", !GatewayScenes.toJson(listOf(room)).let { it.contains("switches") || it.contains("lights") || it.contains("rules") })
    val old = """[{"id":"R1","name":"Obývačka","devices":["gw1","dim"],"switches":[{"id":"s1","gateway":"gw1","devId":"sw3","channel":"2","lights":[{"id":"L1","devId":"dim","switch":"switch_led_1","bright":"bright_value_1","temp":"","offAfter":5,"rules":[{"id":"ru1","code":"switch_2","value":true,"action":{"on":true,"bright":80},"enabled":true}]}]}]}]"""
    val migrated = GatewayScenes.fromJson(old)
    check("starý JSON (1.73 – 1.83) s pravidlami: ostane názov a zariadenia, pravidlá sa zahodia", migrated == listOf(room))
    check("starý JSON po novom uložení už nemá pravidlá (migrácia)", GatewayScenes.toJson(migrated) == GatewayScenes.toJson(listOf(room)))
    check("JSON: 1.76 „gateways“ → členovia", GatewayScenes.fromJson("""[{"id":"a","name":"A","gateways":["g1"],"devices":["d1"]}]""").single().devices == listOf("d1", "g1"))
    check("JSON: pokazený text → prázdne", GatewayScenes.fromJson("{xx").isEmpty() && !GatewayScenes.isValidJson("{xx") && GatewayScenes.isValidJson("[]"))
    check("JSON: neplatné položky sa preskočia", GatewayScenes.fromJson("[{\"name\":\"bez id\"},{\"id\":\"a\",\"name\":\"A\"}]").map { it.id } == listOf("a"))
    val merged = GatewayScenes.merge(listOf(room.copy(name = "Obývačka (telefón)")), listOf(room.copy(name = "zo zálohy", devices = listOf("gw1", "lamp")), SceneRoom(id = "R2", name = "Kuchyňa")))
    check("zlúčenie zálohy: existujúca miestnosť ostane, zariadenia sa doplnia, chýbajúca sa pridá",
        merged.map { it.name } == listOf("Obývačka (telefón)", "Kuchyňa") && merged[0].devices == listOf("gw1", "dim", "lamp"))
    check("updateRoom: pridá aj prepíše", GatewayScenes.updateRoom(listOf(room), room.copy(name = "X")).single().name == "X" && GatewayScenes.updateRoom(listOf(room), SceneRoom(id = "N", name = "N")).size == 2)
    println("GatewayScenesTest: všetko OK")
}
