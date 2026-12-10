import org.json.JSONArray
import org.json.JSONObject
import sk.domov.ovladanie.*

// Pravidlá z Tuya len na čítanie (od 1.84.0): JSON pravidla z cloudu → slovenský popis (nič sa nezapisuje, nič sa neprevzíma do Domova). Bez Androidu.

fun check(name: String, cond: Boolean) {
    println((if (cond) "OK   " else "FAIL ") + name)
    if (!cond) throw RuntimeException("FAIL: $name")
}

private fun b(code: String) = DpSchema(code, DpType.BOOLEAN, rawType = "Boolean")
private fun e(code: String, vararg r: String) = DpSchema(code, DpType.ENUM, range = r.toList(), rawType = "Enum")
private fun i(code: String, min: Long, max: Long) = DpSchema(code, DpType.INTEGER, min = min, max = max, rawType = "Integer")

private val dimmer = Device(name = "stmievac chodba", ip = "", devId = "dim", localKey = "", category = "tgq", gatewayId = "gw1", cid = "c",
    schema = mapOf("1" to b("switch_led"), "2" to e("work_mode", "white", "colour"), "3" to i("bright_value_v2", 10, 1000), "4" to i("temp_value_v2", 0, 1000), "5" to b("do_not_disturb")))
private val radar = Device(name = "Radar", ip = "", devId = "pir", localKey = "", category = "hps", gatewayId = "gw1", cid = "c9",
    schema = mapOf("1" to e("presence_state", "none", "presence", "small_move", "large_move", "peaceful")))
private val lampa = Device(name = "Lampa kuchyňa", ip = "", devId = "lamp", localKey = "", category = "dj", gatewayId = "gw1", cid = "c5",
    schema = mapOf("20" to b("switch_led"), "22" to i("bright_value_v2", 10, 1000)))
private val devices = listOf(dimmer, radar, lampa)

/** Pravidlo v tvare, ako ho vráti Tuya cloud (rovnaký tvar ako skutočné pravidlá v tools/fixtures). */
private fun cloudRule(
    id: String, name: String, trigDev: String, code: String, value: Any, target: String, issues: List<Pair<String, Any>>,
    delaySec: Int = 0, status: String = "enable", mode: String = "local", window: Pair<String, String>? = null,
): JSONObject {
    val actions = JSONArray()
    if (delaySec > 0) actions.put(JSONObject().put("action_executor", "delay").put("entity_id", "delay").put("executor_property", JSONObject().put("delay_seconds", delaySec)))
    issues.forEach { (c, v) -> actions.put(JSONObject().put("action_executor", "device_issue").put("entity_id", target).put("executor_property", JSONObject().put("function_code", c).put("function_value", v))) }
    val o = JSONObject().put("id", id).put("name", name).put("status", status).put("running_mode", mode).put("type", "automation").put("space_id", "sp")
        .put("conditions", JSONArray().put(JSONObject().put("code", 1).put("entity_id", trigDev).put("entity_type", "device_report")
            .put("expr", JSONObject().put("comparator", "==").put("status_code", code).put("status_value", value))))
        .put("actions", actions)
    window?.let { o.put("effective_time", JSONObject().put("start", it.first).put("end", it.second).put("loops", "1111111").put("time_zone_id", "Europe/Bratislava")) }
    return o
}

/** Falošné čítanie pravidiel (RuleReader má len get a list – zápis neexistuje). */
private class FakeReader(val items: List<JSONObject>, val details: Map<String, JSONObject>, val failGet: Set<String> = emptySet()) : RuleReader {
    val calls = ArrayList<String>()
    override fun get(id: String): JSONObject { calls += "get $id"; if (id in failGet) throw java.io.IOException("sieť"); return JSONObject().put("success", true).put("result", details[id] ?: JSONObject()) }
    override fun list(spaceId: String, page: Int, size: Int): JSONObject { calls += "list $page"; return JSONObject().put("result", JSONObject().put("list", JSONArray(items.map { it.toString() }.map(::JSONObject))).put("total", items.size)) }
}

fun main() {
    val room0 = SceneRoom(id = "R", name = "Chodba", devices = listOf("pir", "dim"))

    // ---- radar → stmievač zapnúť na 10 % len 23:00 – 06:00 (dve polovice cez polnoc ako ich ukladal Domov do 1.80.0)
    fun half(start: String, end: String, id: String) = cloudRule(id, "noc", "pir", "presence_state", "presence", "dim", listOf("switch_led" to true, "bright_value_v2" to 100L), window = start to end)
    val cloud = listOf(half("23:00", "23:59", "T1"), half("00:00", "06:00", "T2"))
    val imp = TuyaImport.analyze(cloud, devices)
    check("dve polovice cez polnoc sa zlúčia späť do jedného pravidla 23:00–06:00", imp.size == 1 && imp[0].window == SceneWindow("23:00", "06:00") && imp[0].ids == listOf("T1", "T2"))
    check("slovenský popis", imp[0].summary == "Keď niekto je tu, 23:00–6:00 → stmievac chodba zapnúť na 10 %")
    check("kto vykonáva slovom (bez LOCAL) a týka sa miestnosti", TuyaImport.modeText(imp[0].mode).startsWith("Vykonáva brána sama") && TuyaImport.touchesRoom(imp[0], room0))

    // ---- vypnúť po N min bez pohybu a oneskorenie
    val off = cloudRule("D1", "bez pohybu", "pir", "presence_state", "none", "dim", listOf("switch_led" to false), delaySec = 120)
    val impOff = TuyaImport.analyze(listOf(off), devices).single()
    check("„nikto → počkať 2 min → vypnúť“ sa popíše po slovensky", impOff.offAfter == 2 && impOff.summary == "Keď nikto → stmievac chodba vypnúť po 2 min bez pohybu")
    val off90 = cloudRule("D2", "x", "pir", "presence_state", "none", "dim", listOf("switch_led" to false), delaySec = 90)
    check("90 s → „vypnúť po 90 s“ (nie zaokrúhlené na minúty)", TuyaImport.analyze(listOf(off90), devices).single().summary == "Keď nikto → stmievac chodba vypnúť po 90 s")
    val oldDelay = cloudRule("D2b", "x", "pir", "presence_state", "none", "dim", listOf("switch_led" to false), delaySec = 1).also { o ->
        o.getJSONArray("actions").getJSONObject(0).put("executor_property", JSONObject().put("hours", "0").put("minutes", "2").put("seconds", "0")) }
    check("starý tvar delay (minutes) sa stále prečíta (2 min)", TuyaImport.analyze(listOf(oldDelay), devices).single().offAfter == 2)
    val delayOn = cloudRule("D3", "x", "pir", "presence_state", "presence", "dim", listOf("switch_led" to true), delaySec = 180)
    check("oneskorenie pred zapnutím: dôvod po slovensky, bez surových kódov", TuyaImport.analyze(listOf(delayOn), devices).single().let { it.problems.any { p -> p.contains("pred zapnutím") } && !it.summary.contains("switch_led") })

    // ---- DP 101 a hodnoty prítomnosti
    val bare = Device(name = "Neznámy radar", ip = "", devId = "pir2", localKey = "", category = "pir", gatewayId = "gw1", cid = "c10",
        schema = mapOf("1" to e("presence_state", "none", "presence", "small_move", "large_move", "peaceful")))
    fun bodyFor(code: String, value: Any, dev: String = "pir2") = cloudRule("X", "Pohyb", dev, code, value, "lamp", listOf("switch_led" to true))
    val r101 = TuyaImport.analyze(listOf(bodyFor("101", "small_move")), devices + bare).single()
    check("DP 101 + small_move sa rozpozná ako radar (malý pohyb)", r101.first.trigCode == "presence_state" && r101.summary.startsWith("Keď malý pohyb"))
    check("presence_state = large_move → veľký pohyb", TuyaImport.analyze(listOf(bodyFor("presence_state", "large_move")), devices + bare).single().summary.contains("veľký pohyb"))
    check("peaceful → pokoj", TuyaImport.analyze(listOf(bodyFor("presence_state", "peaceful")), devices + bare).single().summary.contains("pokoj"))
    check("neznáma hodnota sa ukáže slovom, nie ako true / false", TuyaImport.analyze(listOf(bodyFor("presence_state", "banana")), devices + bare).single().summary.startsWith("Keď "))

    // ---- jas a teplota
    val bt = cloudRule("B1", "x", "pir", "presence_state", "presence", "dim", listOf("switch_led" to true, "work_mode" to "white", "bright_value_v2" to 500L, "temp_value_v2" to 300L))
    val impBT = TuyaImport.analyze(listOf(bt), devices).single()
    check("jas 500 z 10–1000 = 50 %, teplota 300/1000 = 30 %, work_mode white sa ignoruje", impBT.summary.endsWith("stmievac chodba zapnúť na 50 %, teplota 30 %"))

    // ---- nepodporované tvary nesmú zhodiť parser
    val weird = listOf(
        JSONObject("""{"id":"W1","name":"Časovač","conditions":[{"entity_type":"timer","display":{"time":"22:00","loops":"1111111"}}],"actions":[{"action_executor":"mobile_push","executor_property":{"title":"x"}}]}"""),
        JSONObject("""{"id":"W2","name":"Prázdne"}"""),
        JSONObject("""{"id":"W3","conditions":"nie pole","actions":[1,2,null,"x"],"effective_time":"zle"}"""),
        JSONObject("""{"id":"W6","conditions":[{"entity_id":"neznamy","entity_type":1,"expr":{"status_code":"switch_1","comparator":"==","status_value":true}}],"actions":[{"entity_id":"dim","action_executor":"device_issue","executor_property":{"function_code":"switch_led","function_value":true}}]}"""),
        JSONObject("{}"),
    )
    val ws = TuyaImport.analyze(weird, devices)
    check("neznáme tvary: nič nespadne, každé sa dá aspoň popísať", ws.size == 5 && ws.all { it.summary.startsWith("Keď ") })
    check("časovač + oznámenie: popis po slovensky", ws[0].summary.contains("časová podmienka") && ws[0].summary.contains("oznámenie do telefónu"))
    check("zariadenie mimo appky: názov bez kódu", ws[3].problems.any { it.contains("nie je v appke") } && !ws[3].summary.contains("switch_1"))
    check("v popise nie je surový kód", ws.all { w -> w.summary.none { false } && !w.summary.contains("switch_led") && !w.summary.contains("presence_state") && !w.summary.contains("colour_data") })

    // ---- sťahovanie: zoznam, detaily, chyba jedného detailu, prázdny zoznam (iba čítanie)
    val items = listOf(JSONObject().put("id", "T1").put("name", "a").put("status", "enable"), JSONObject().put("id", "X9").put("name", "b"), JSONObject().put("name", "bez id"))
    val api = FakeReader(items, mapOf("T1" to cloud[0]), failGet = setOf("X9"))
    val f = TuyaImport.fetchAll(api, "sp")
    check("sťahovanie: zoznam, potom detail každého pravidla; chybný detail ostane zo zoznamu", f.rules.size == 2 && f.failed == listOf("X9") && f.rules[0].has("conditions") && api.calls.first() == "list 1" && api.calls.filter { it.startsWith("get") } == listOf("get T1", "get X9"))
    check("sťahovanie volá len list a get", api.calls.all { it.startsWith("list") || it.startsWith("get") })
    check("prázdny zoznam", TuyaImport.fetchAll(FakeReader(emptyList(), emptyMap()), "sp").rules.isEmpty())
    check("zoznam bez detailu (len id a názov) nespadne", TuyaImport.analyze(f.rules.drop(1), devices).single().summary.startsWith("Keď "))

    // ---- skutočné pravidlá zo Smart Life (snímky z telefónu v tools/fixtures)
    fun fx(n: String) = JSONObject(java.io.File("tools/fixtures/$n.json").readText())
    val fix1 = fx("tuya-rule-denny-rezim")
    val sensor = Device(name = "Human presence sensor", ip = "", devId = "bf51a2df6b6996c193szgu", localKey = "", category = "hps", gatewayId = "gw1", cid = "a1b2c3",
        schema = mapOf("101" to e("human_motion_state", "none", "small_move", "large_move")))
    val dimReal = Device(name = "stmievač chodba", ip = "", devId = "bf49b7e9ce7493a64ajnij", localKey = "", category = "tgq", gatewayId = "gw1", cid = "d4e5f6",
        schema = mapOf("20" to b("switch_led"), "21" to e("work_mode", "white", "colour"), "22" to i("bright_value", 10, 1000), "23" to i("temp_value", 0, 1000)))
    val devs1 = listOf(sensor, dimReal)
    val roomCh = SceneRoom(id = "ch", name = "chodba", devices = listOf(sensor.devId, dimReal.devId))
    val f1 = TuyaImport.analyze(listOf(fix1), devs1, roomCh).single()
    check("denný režim: spúšťač = veľký pohyb, kto vykonáva = brána, zapnuté", f1.first.trigCode == "human_motion_state" && f1.first.trigValue == "large_move" && f1.mode.lowercase() == "local" && f1.enabled)
    check("denný režim: popis „po 30 s“, nikdy „po 0 min“, „Jas 1000“ ani kódy", f1.summary == "Keď veľký pohyb → stmievač chodba zapnúť na 100 %, po 30 s vypnúť" &&
        listOf("0 min", "Jas 1000", "Zapnutie zapnuté", "human_motion_state", "bright_value").none { f1.summary.contains(it) })
    check("denný režim: týka sa miestnosti chodba", TuyaImport.touchesRoom(f1, roomCh, devs1))
    val fix2 = fx("tuya-rule-ranny-rezim")
    val imp2 = TuyaImport.analyze(listOf(fix2), devs1, roomCh).single()
    check("ranný režim: okno cez polnoc a jas ako v Smart Life (110 = 11 %)", imp2.window?.let { it.start.startsWith("23") } == true && imp2.summary.contains("11 %") && imp2.summary.contains("po 30 s vypnúť"))
    val fixNone = JSONObject(fix1.toString()); fixNone.getJSONArray("conditions").getJSONObject(0).getJSONObject("expr").put("status_value", "none")
    check("žiadny pohyb po slovensky", SceneDps.valueLabel("human_motion_state", "none") == "žiadny pohyb" && TuyaImport.analyze(listOf(fixNone), devs1, roomCh).single().summary.startsWith("Keď žiadny pohyb"))

    // dve pravidlá zo Smart Life (denná 14:00–23:00, nočná 23:00–07:00) – každé samostatne, s vlastným oknom a názvom
    val day = fx("tuya-rule-denna-chodba")
    val night = fx("tuya-rule-nocne-osvetlenie-chodba")
    val an = TuyaImport.analyze(listOf(day, night), devs1, roomCh)
    check("dve pravidlá zostanú dve, s oknami 14:00–23:00 a 23:00–07:00", an.size == 2 && an.map { it.window }.toSet() == setOf(SceneWindow("14:00", "23:00"), SceneWindow("23:00", "07:00")))
    check("názvy z Smart Life: denná chodba, nočné osvetlenie chodba", an.map { TuyaRulesView.title(it) }.toSet() == setOf("denná chodba", "nočné osvetlenie chodba"))
    check("popis: denná 100 %, nočná 11 %", an.first { it.window?.start == "14:00" }.summary.contains("100 %") && an.first { it.window?.start == "23:00" }.summary.contains("11 %"))
    val an2 = TuyaImport.analyze(listOf(night, day), devs1, roomCh)
    check("opačné poradie: tie isté okná", an2.map { it.window }.toSet() == an.map { it.window }.toSet())

    // priradenie miestnosti: tá istá vec pod iným ID (cid / interné id / názov z cloudu)
    val dimCid = dimReal.copy(id = "uuid-dim", devId = dimReal.cid)
    val roomCid = SceneRoom(id = "ch2", name = "chodba", devices = listOf(sensor.cid, dimCid.devId))
    check("miestnosť uchováva len cid → pravidlo sa stále týka miestnosti", TuyaImport.touchesRoom(f1, roomCid, listOf(sensor, dimReal)))
    check("miestnosť uchováva len interné id", TuyaImport.touchesRoom(f1, SceneRoom(id = "ch3", name = "chodba", devices = listOf(sensor.id, dimReal.id)), devs1))
    check("iná miestnosť sa pravidla netýka", !TuyaImport.touchesRoom(f1, SceneRoom(id = "k", name = "kuchyňa", devices = listOf("lamp")), devs1))
    val appOnly = listOf(sensor.copy(devId = sensor.cid), dimReal.copy(devId = dimReal.cid, cid = ""))
    val cloudList = listOf(CloudDevice(id = sensor.devId, name = sensor.name, localKey = "", nodeId = sensor.cid), CloudDevice(id = dimReal.devId, name = dimReal.name, localKey = ""))
    val roomApp = SceneRoom(id = "ch4", name = "chodba", devices = listOf(sensor.cid, dimReal.cid))
    val fCloud = TuyaImport.analyze(listOf(fix1), appOnly, roomApp, cloudList).single()
    check("priradenie cez cloud (node_id a názov)", fCloud.unresolved.isEmpty() && TuyaImport.touchesRoom(fCloud, roomApp, appOnly))
    check("diagnostika obsahuje ID", TuyaImport.diagnose(listOf(f1), devs1, roomCh).contains(sensor.devId))

    // položka zo zoznamu bez detailu (bez podmienok a akcií) sa nedá popísať podrobne, ale nespadne
    val listOnly = JSONObject().put("id", "vDB74gdqqA4Jz5YX").put("name", "denná chodba").put("running_mode", "local").put("space_id", "279438040").put("status", "enable").put("type", "automation")
    val anL = TuyaImport.analyze(listOf(listOnly), devs1, roomCh).single()
    check("položka bez detailu: názov ostane, popis nespadne", TuyaRulesView.title(anL) == "denná chodba" && anL.summary.startsWith("Keď "))

    println("TuyaImportTest: všetko OK")
}
