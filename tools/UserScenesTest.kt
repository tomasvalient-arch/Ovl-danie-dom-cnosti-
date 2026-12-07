import sk.domov.ovladanie.*

// Test vlastných scén (1.70.0) bez Androidu: model, príkazy pre svetlá / stmievač / vypínače / podhľad, zachytenie stavu,
// plán scény (chýbajúce a nepodporované zariadenia, spojenie položiek, dráhy pre bránu), uloženie a opätovné napojenie.

fun check(name: String, cond: Boolean) {
    println((if (cond) "OK   " else "FAIL ") + name)
    if (!cond) throw RuntimeException("FAIL: $name")
}

fun b(code: String) = DpSchema(code, DpType.BOOLEAN, rawType = "Boolean")
fun e(code: String, vararg r: String) = DpSchema(code, DpType.ENUM, range = r.toList(), rawType = "Enum")
fun i(code: String, min: Long, max: Long) = DpSchema(code, DpType.INTEGER, min = min, max = max, rawType = "Integer")
fun j(code: String) = DpSchema(code, DpType.JSON, rawType = "Json")
fun r(code: String) = DpSchema(code, DpType.RAW, rawType = "Raw")
fun s(code: String) = DpSchema(code, DpType.STRING, rawType = "String")

val CLT1_SCHEMA = mapOf(
    "20" to b("switch_led"), "21" to e("work_mode", "white", "colour", "scene", "music"),
    "22" to i("bright_value_v2", 10, 1000), "23" to i("temp_value_v2", 0, 1000), "24" to j("colour_data_v2"),
    "25" to s("scene_data_v2"), "26" to i("countdown_1", 0, 86400), "28" to s("control_data"), "34" to b("do_not_disturb"), "51" to r("mix_rgbcw"),
)
val MIX_WHITE_ONLY = "AAUAeAPoA+gD6AAA"
val CLT1_VALUES = mapOf<String, Any>("20" to true, "21" to "white", "22" to 1000, "23" to 0, "24" to "007803e803e8", "26" to 0, "34" to false, "51" to MIX_WHITE_ONLY)
val CLT1_OFF = CLT1_VALUES + mapOf("20" to false, "51" to "AAQAeAPoA+gD6AAA")

val BULB_SCHEMA = mapOf(
    "20" to b("switch_led"), "21" to e("work_mode", "white", "colour", "scene", "music"),
    "22" to i("bright_value_v2", 10, 1000), "23" to i("temp_value_v2", 0, 1000), "24" to j("colour_data_v2"),
    "25" to s("scene_data_v2"), "26" to i("countdown_1", 0, 86400),
)
val BULB_WHITE = mapOf<String, Any>("20" to true, "21" to "white", "22" to 500, "23" to 300, "24" to "000003e803e8", "26" to 0)
val BULB_COLOUR = mapOf<String, Any>("20" to true, "21" to "colour", "22" to 500, "23" to 300, "24" to "00dc03e80320", "26" to 0)
val BULB_OFF = mapOf<String, Any>("20" to false, "21" to "white", "22" to 500, "23" to 300, "24" to "000003e803e8", "26" to 0)

val DIMMER = mapOf(
    "1" to b("switch_led_1"), "2" to i("bright_value_1", 10, 1000), "3" to i("brightness_min_1", 10, 1000),
    "4" to e("led_type_1", "led", "incandescent", "halogen"), "5" to i("brightness_max_1", 10, 1000), "6" to i("countdown_1", 0, 43200),
)
val DIM_VALUES = mapOf<String, Any>("1" to true, "2" to 500, "3" to 10, "4" to "led", "5" to 1000, "6" to 0)

val RADAR3 = mapOf(
    "1" to b("switch_1"), "2" to b("switch_2"), "3" to b("switch_3"), "7" to i("countdown_1", 0, 43200),
    "101" to e("presence_state", "none", "presence"), "102" to i("sensitivity", 1, 10),
)
val SW_VALUES = mapOf<String, Any>("1" to true, "2" to false, "3" to true, "7" to 0, "101" to "presence", "102" to 7)

val SOCKET_VALUES = mapOf<String, Any>("1" to true, "9" to 0, "17" to 5, "18" to 300, "19" to 650, "20" to 2300)
val FRYER_VALUES = mapOf<String, Any>("1" to true, "2" to false, "3" to "Chips", "5" to "standby", "6" to 180, "9" to 15)

fun wifi(id: String, name: String, category: String, schema: Map<String, DpSchema> = emptyMap(), model: String = "") =
    Device(id = id, name = name, ip = "192.168.1.5", devId = "dev-$id", localKey = "0123456789abcdef", category = category, schema = schema, model = model)

fun sub(id: String, name: String, category: String, schema: Map<String, DpSchema>, labels: Map<String, String> = emptyMap()) =
    Device(id = id, name = name, ip = "", devId = "sub-$id", localKey = "", category = category, schema = schema, gatewayId = "gw1", cid = "n-$id", labels = labels)

fun item(d: Device, part: String = "", on: Boolean = true, pct: Int? = null, temp: Int? = null, hue: Int? = null, sat: Int? = null) =
    SceneItem(deviceId = d.id, devId = d.devId, part = part, on = on, percent = pct, temp = temp, hue = hue, sat = sat)

fun main() {
    val bulb = wifi("bulb", "Lampa", "dj", BULB_SCHEMA)
    val clt = wifi("clt", "Spálňa strop", "xdd", CLT1_SCHEMA, model = "BW-CLT1")
    val dim = sub("dim", "Stmievač", "tgq", DIMMER)
    val sw = sub("sw3", "Vypínač chodba", "kg", RADAR3, labels = mapOf("2" to "Kuchyňa"))
    val sock = wifi("sock", "Zásuvka TV", "cz")
    val fryer = wifi("fryer", "Fritéza", "kfj")
    val heater = wifi("heater", "Ohrievač", "qn")
    val door = sub("door", "Dvere", "mcs", emptyMap())
    val gw = Device(id = "gw", name = "Brána", ip = "192.168.1.9", devId = "gw1", localKey = "0123456789abcdef", category = "wg2")
    val all = listOf(bulb, clt, dim, sw, sock, fryer, heater, door, gw)
    Gateways.update(all)

    // ---------------------------------------------------------------- čo sa dá do scény
    check("svetlo, stmievač, zásuvka a vypínač sa do scény dať dajú",
        UserScenes.allowed(bulb, BULB_WHITE) && UserScenes.allowed(dim, DIM_VALUES) && UserScenes.allowed(sock, SOCKET_VALUES) && UserScenes.allowed(sw, SW_VALUES))
    check("fritéza, ohrievač, senzor a brána nie",
        !UserScenes.allowed(fryer, FRYER_VALUES) && !UserScenes.allowed(heater, emptyMap()) && !UserScenes.allowed(door, mapOf("1" to false)) && !UserScenes.allowed(gw, emptyMap()))
    check("fritéza nemá žiadne časti (ani keď má vypínač)", UserScenes.parts(fryer, FRYER_VALUES).isEmpty())

    val bp = UserScenes.parts(bulb, BULB_WHITE)
    check("žiarovka: jedna časť s jasom, teplotou aj farbou", bp.size == 1 && bp[0].key == "" && bp[0].canDim && bp[0].canTemp && bp[0].canColour)
    val cp = UserScenes.parts(clt, CLT1_VALUES)
    check("BW-CLT1: dve časti Hlavné svetlo a Podhľad", cp.map { it.name } == listOf("Hlavné svetlo", "Podhľad") && cp[0].canTemp && !cp[1].canTemp && cp[1].canColour)
    val dp = UserScenes.parts(dim, DIM_VALUES)
    check("stmievač: jedna časť s jasom bez farby", dp.size == 1 && dp[0].key == "" && dp[0].canDim && !dp[0].canColour)
    val sp = UserScenes.parts(sw, SW_VALUES)
    check("3-násobný vypínač: tri okruhy, vlastný názov okruhu", sp.map { it.key } == listOf("1", "2", "3") && sp[1].name == "Kuchyňa" && sp.none { it.canDim })
    val kp = UserScenes.parts(sock, SOCKET_VALUES)
    check("zásuvka: jedna časť len zapnúť / vypnúť", kp.size == 1 && kp[0].key == "" && !kp[0].canDim)
    check("zariadenie bez známych hodnôt nemá časti (stmievač-neznámy)", UserScenes.parts(sub("x", "Nové", "kg", emptyMap()), emptyMap()).isEmpty())

    // ---------------------------------------------------------------- príkazy: žiarovka
    val on40 = UserScenes.command(bulb, BULB_OFF, item(bulb, pct = 40, temp = 20))!!
    check("žiarovka: zapnúť 40 %, teplota 20 % = vypínač, biela, jas, teplota",
        on40["20"] == true && on40["21"] == "white" && on40["22"] == Bright.raw(40, 10, 1000) && on40["23"] == 200)
    check("žiarovka: zapnúť bez hodnôt = len vypínač (ostane, čo mala)", UserScenes.command(bulb, BULB_OFF, item(bulb)) == mapOf("20" to true))
    check("žiarovka: vypnúť = len vypínač", UserScenes.command(bulb, BULB_WHITE, item(bulb, on = false)) == mapOf("20" to false))
    val blue = UserScenes.command(bulb, BULB_WHITE, item(bulb, pct = 80, hue = 220, sat = 100))!!
    check("žiarovka: modrá 80 % = farebný režim a HSV 00dc 03e8 0320", blue["20"] == true && blue["21"] == "colour" && blue["24"] == "00dc03e80320")
    check("žiarovka: farba má prednosť pred teplotou", blue["23"] == null)
    check("žiarovka: jas bez teploty nezmení teplotu", UserScenes.command(bulb, BULB_WHITE, item(bulb, pct = 10))!!.let { "23" !in it && it["22"] == Bright.raw(10, 10, 1000) })
    check("vypnutá položka s jasom a farbou sa vyčistí na vypnutie", item(bulb, on = false, pct = 50, hue = 10).clean().let { it.percent == null && it.hue == null && it.temp == null })
    check("nezmyselné hodnoty sa vrátia do rozsahu", item(bulb, pct = 500, temp = -4, hue = 725, sat = 900).clean().let { it.percent == 100 && it.temp == 0 && it.hue == 5 && it.sat == 100 })

    // ---------------------------------------------------------------- príkazy: BW-CLT1 (mix_rgbcw)
    val mainCmd = UserScenes.command(clt, CLT1_OFF, item(clt, pct = 30, temp = 50))!!
    val mm = LightChannels.decodeMix(mainCmd["51"])!!
    check("CLT1: hlavné svetlo 30 %, teplota 50 % – príznak bielej, jas a teplota v mix, vypínač zapnutý",
        mainCmd["20"] == true && (mm.flags and LightChannels.MIX_WHITE) != 0 && mm.wb == Bright.raw(30, 10, 1000) && mm.wc == 500)
    val backCmd = UserScenes.command(clt, CLT1_VALUES, item(clt, part = cp[1].key, pct = 60, hue = 0, sat = 100))!!
    val bm = LightChannels.decodeMix(backCmd["51"])!!
    check("CLT1: podhľad červený 60 % – farebný príznak, hlavné svetlo ostáva svietiť",
        (bm.flags and LightChannels.MIX_COLOUR) != 0 && (bm.flags and LightChannels.MIX_WHITE) != 0 && bm.h == 0 && bm.v == 600)
    val mainOff = UserScenes.command(clt, CLT1_VALUES, item(clt, on = false))!!
    check("CLT1: vypnúť jediný svietiaci zdroj vypne aj celé svetlo", mainOff["20"] == false)
    check("CLT1: neznáma časť = nedá sa", UserScenes.command(clt, CLT1_VALUES, item(clt, part = "neexistuje")) == null)

    // ---------------------------------------------------------------- príkazy: stmievač, vypínač, zásuvka, zakázané
    check("stmievač: zapnúť 30 % = vypínač a jas", UserScenes.command(dim, DIM_VALUES, item(dim, pct = 30)) == mapOf("1" to true, "2" to Bright.raw(30, 10, 1000)))
    check("stmievač: vypnúť", UserScenes.command(dim, DIM_VALUES, item(dim, on = false)) == mapOf("1" to false))
    check("vypínač: jeden okruh vypnúť", UserScenes.command(sw, SW_VALUES, item(sw, part = "1", on = false)) == mapOf("1" to false))
    check("vypínač: celé zariadenie zapnúť = všetky tri okruhy", UserScenes.command(sw, SW_VALUES, item(sw))?.let { it == mapOf("1" to true, "2" to true, "3" to true) } == true)
    check("vypínač: neznámy okruh = nedá sa", UserScenes.command(sw, SW_VALUES, item(sw, part = "9")) == null)
    check("vypínač: radar sa nikdy nepíše", UserScenes.command(sw, SW_VALUES, item(sw))!!.keys.none { it == "101" || it == "102" })
    check("zásuvka: zapnúť / vypnúť hlavný vypínač", UserScenes.command(sock, SOCKET_VALUES, item(sock, on = false)) == mapOf("1" to false) && UserScenes.command(sock, SOCKET_VALUES, item(sock)) == mapOf("1" to true))
    check("fritéza a ohrievač: nikdy príkaz", UserScenes.command(fryer, FRYER_VALUES, item(fryer)) == null && UserScenes.command(heater, mapOf("1" to false), item(heater)) == null)

    // ---------------------------------------------------------------- zachytenie aktuálneho stavu
    check("zachytenie: biela žiarovka 50 %, teplota 30 %", UserScenes.capture(bulb, BULB_WHITE, "").let { it.on && it.percent == Bright.percent(500, 10, 1000) && it.temp == 30 && it.hue == null })
    check("zachytenie: farebná žiarovka = odtieň 220, jas 80 %", UserScenes.capture(bulb, BULB_COLOUR, "").let { it.on && it.hue == 220 && it.sat == 100 && it.percent == 80 && it.temp == null })
    check("zachytenie: vypnutá žiarovka = vypnúť bez jasu", UserScenes.capture(bulb, BULB_OFF, "").let { !it.on && it.percent == null })
    check("zachytenie: neznámy stav = zapnúť", UserScenes.capture(bulb, emptyMap(), "").let { it.on && it.percent == null })
    check("zachytenie CLT1: hlavné svieti 100 %, podhľad vypnutý", UserScenes.capture(clt, CLT1_VALUES, "").let { it.on && it.percent == 100 } && !UserScenes.capture(clt, CLT1_VALUES, cp[1].key).on)
    check("zachytenie: okruh vypínača", UserScenes.capture(sw, SW_VALUES, "1").on && !UserScenes.capture(sw, SW_VALUES, "2").on)
    check("zachytenie: zásuvka", UserScenes.capture(sock, SOCKET_VALUES, "").on && !UserScenes.capture(sock, SOCKET_VALUES + ("1" to false), "").on)
    check("zachytenie: stmievač 50 %", UserScenes.capture(dim, DIM_VALUES, "").let { it.on && it.percent == 50 })
    // zachytená položka sa dá znova poslať: žiarovka vo farbe -> rovnaký príkaz ako bol stav
    check("zachytená farba sa dá poslať späť (rovnaké HSV)", UserScenes.command(bulb, BULB_OFF, UserScenes.capture(bulb, BULB_COLOUR, ""))!!["24"] == "00dc03e80320")

    // ---------------------------------------------------------------- plán scény
    val vals = mapOf(
        bulb.id to BULB_OFF, clt.id to CLT1_VALUES, dim.id to DIM_VALUES, sw.id to SW_VALUES, sock.id to SOCKET_VALUES,
        fryer.id to FRYER_VALUES, heater.id to mapOf<String, Any>("1" to false),
    )
    val v: (Device) -> Map<String, Any> = { vals[it.id] ?: emptyMap() }
    val scene = UserScene(
        "s1", "Film",
        listOf(
            item(bulb, on = false),
            item(clt, pct = 30, temp = 50),
            item(clt, part = cp[1].key, pct = 60, hue = 220),
            item(sw, part = "1", on = false),
            item(sw, part = "3", on = false),
            item(fryer),
            item(heater),
            SceneItem(deviceId = "nikde", devId = "nikde-tuya"),
            item(door),
        ),
    )
    val plan = UserScenes.plan(scene, all, v)
    check("plán: lampa, strop (2 položky v 1 príkaze), vypínač (2 okruhy v 1 príkaze) = 3 príkazy", plan.sends.map { it.device.id } == listOf("bulb", "clt", "sw3"))
    val cltSend = plan.sends[1].cmd
    LightChannels.decodeMix(cltSend["51"])!!.let { m ->
        check("plán: strop má v jednom príkaze hlavné aj podhľad", (m.flags and 3) == 3 && m.wb == Bright.raw(30, 10, 1000) && m.wc == 500 && m.h == 220 && m.v == 600)
    }
    check("plán: oba okruhy vypínača naraz", plan.sends[2].cmd == mapOf("1" to false, "3" to false))
    check("plán: fritéza, ohrievač a senzor sa preskočia (nepodporovaný druh)", plan.skips.filter { it.reason == UserScenes.SKIP_KIND }.map { it.label }.toSet() == setOf("Fritéza", "Ohrievač", "Dvere"))
    check("plán: zmazané zariadenie sa preskočí s dôvodom", plan.skips.any { it.reason == UserScenes.SKIP_MISSING })

    val unknown = UserScenes.plan(UserScene("s2", "X", listOf(item(bulb, pct = 20))), all) { emptyMap() }
    check("plán: zariadenie bez známeho stavu = preskočené, nič sa nepošle", unknown.sends.isEmpty() && unknown.skips.single().reason == UserScenes.SKIP_UNKNOWN)
    val badPart = UserScenes.plan(UserScene("s3", "X", listOf(item(sw, part = "9", on = false))), all, v)
    check("plán: zmizol okruh = preskočené s dôvodom", badPart.sends.isEmpty() && badPart.skips.single().reason == UserScenes.SKIP_PART)
    check("plán: prázdna scéna nič neposiela", UserScenes.plan(UserScene("e", "Prázdna"), all, v).let { it.sends.isEmpty() && it.skips.isEmpty() })

    // zariadenie pridané znova s novým ID: nájde sa podľa Device ID z Tuya
    val bulb2 = bulb.copy(id = "bulb-nova")
    val all2 = listOf(bulb2, clt)
    val byTuya = UserScenes.plan(UserScene("s4", "X", listOf(item(bulb, pct = 20))), all2) { if (it.id == "bulb-nova") BULB_OFF else emptyMap() }
    check("plán: zariadenie nájdené podľa Device ID z Tuya", byTuya.sends.single().device.id == "bulb-nova")
    val relinked = UserScenes.relink(listOf(UserScene("s4", "X", listOf(item(bulb, pct = 20)))), all2)
    check("napojenie: položka dostane nové ID zariadenia", relinked.single().items.single().deviceId == "bulb-nova")
    check("napojenie: nič sa nezmenilo = ten istý zoznam", UserScenes.relink(listOf(scene), all).let { it === listOf(scene) || it == listOf(scene) })

    // ---------------------------------------------------------------- dráhy (brána ide po jednom, WiFi zariadenia naraz)
    val lanes = UserScenes.lanes(listOf(PlanSend(bulb, mapOf("20" to true)), PlanSend(dim, mapOf("1" to true)), PlanSend(sock, mapOf("1" to true)), PlanSend(sw, mapOf("1" to true))))
    check("dráhy: podzariadenia jednej brány v jednej dráhe, WiFi zariadenia osobitne", lanes.map { l -> l.map { it.device.id } } == listOf(listOf("bulb"), listOf("dim", "sw3"), listOf("sock")))

    // ---------------------------------------------------------------- texty
    check("popis: vypnúť", UserScenes.describe(item(bulb, on = false)) == "Vypnúť")
    check("popis: zapnúť 40 % teplá", UserScenes.describe(item(bulb, pct = 40, temp = 10)) == "Zapnúť · 40 % · teplá")
    check("popis: modrá 80 %", UserScenes.describe(item(bulb, pct = 80, hue = 225)) == "Zapnúť · 80 % · modrá")
    check("popis: len zapnúť", UserScenes.describe(item(bulb)) == "Zapnúť")
    check("názov farby: odtieň 355 je červená (kruh)", UserScenes.colourName(355) == "Červená" && UserScenes.colourName(-5) == "Červená")
    check("teplota: studená, neutrálna, teplá", UserScenes.tempName(90) == "studená" && UserScenes.tempName(50) == "neutrálna" && UserScenes.tempName(0) == "teplá")
    check("výsledok: všetko dobre", UserScenes.resultText("Film", listOf("A", "B"), emptyList(), emptyList()) == "Scéna Film – hotovo: A, B.")
    check("výsledok: chyby a preskočené", UserScenes.resultText("Film", listOf("A"), listOf("B (neodpovedá)"), listOf("C (stav neznámy)")) == "Scéna Film – hotovo: A. Nepodarilo sa: B (neodpovedá). Preskočené: C (stav neznámy).")
    check("výsledok: len chyby", UserScenes.resultText("Film", emptyList(), listOf("B (neodpovedá)"), emptyList()) == "Scéna Film – nepodarilo sa: B (neodpovedá).")
    check("výsledok: prázdna scéna", UserScenes.resultText("Film", emptyList(), emptyList(), emptyList()).contains("prázdna"))
    check("slovenské tvary počtu zariadení", UserScenes.itemsText(0) == "bez zariadení" && UserScenes.itemsText(1) == "1 zariadenie" && UserScenes.itemsText(3) == "3 zariadenia" && UserScenes.itemsText(7) == "7 zariadení")

    // ---------------------------------------------------------------- úpravy zoznamu
    var sc = UserScene("a", "A")
    sc = UserScenes.withItem(sc, item(bulb, pct = 10))
    sc = UserScenes.withItem(sc, item(bulb, pct = 70))
    check("rovnaké zariadenie a časť = jedna položka (nahradí sa)", sc.items.size == 1 && sc.items[0].percent == 70)
    sc = UserScenes.withItem(sc, item(sw, part = "1")).let { UserScenes.withItem(it, item(sw, part = "2")) }
    check("rôzne okruhy = rôzne položky", sc.items.size == 3)
    check("odobratie položky", UserScenes.withoutItem(sc, sw.id, "1").items.map { it.part } == listOf("", "2"))
    val list = listOf(UserScene("1", "A"), UserScene("2", "B"), UserScene("3", "C"))
    check("posun scény dozadu a dopredu", UserScenes.move(list, "1", 1).map { it.id } == listOf("2", "1", "3") && UserScenes.move(list, "3", -1).map { it.id } == listOf("1", "3", "2"))
    check("posun mimo zoznam nič nemení", UserScenes.move(list, "1", -1) == list && UserScenes.move(list, "3", 1) == list && UserScenes.move(list, "zz", 1) == list)
    check("upsert pridá a nahradí", UserScenes.upsert(list, UserScene("4", "D")).size == 4 && UserScenes.upsert(list, UserScene("2", "Bé"))[1].name == "Bé")
    check("predvolený názov sa neopakuje", UserScenes.defaultName(emptyList()) == "Scéna 1" && UserScenes.defaultName(listOf(UserScene("1", "Scéna 2"))) == "Scéna 3")
    check("názov: medzery a dĺžka", UserScenes.cleanName("   Filmový   večer  ") == "Filmový večer" && UserScenes.cleanName("x".repeat(80)).length == UserScenes.MAX_NAME)

    // ---------------------------------------------------------------- uloženie
    val json = UserScenes.toJson(listOf(scene))
    val back = UserScenes.fromJson(json)
    check("uloženie a načítanie: rovnaká scéna", back == listOf(scene.copy(items = scene.items.map { it.clean() })))
    check("poškodený JSON = prázdny zoznam", UserScenes.fromJson("{nie json").isEmpty() && UserScenes.fromJson("").isEmpty() && UserScenes.fromJson(null).isEmpty())
    val messy = """[{"id":"x","name":"  ","items":[{"dev":"d1","on":true,"pct":900},{"dev":"d1","on":false},{"nope":1},{"tuya":"t2","part":"3","hue":-20}]},{"id":"x","name":"Druhá"},"zle"]"""
    val loaded = UserScenes.fromJson(messy)
    check("načítanie: prázdny názov = Scéna 1, ID sa nezdvojí, zlé položky preč", loaded.size == 2 && loaded[0].name == "Scéna 1" && loaded[0].id != loaded[1].id)
    check("načítanie: duplicita zariadenia a časti sa zlúči, hodnoty v rozsahu", loaded[0].items.size == 2 && loaded[0].items[0].percent == 100 && loaded[0].items[1].hue == 340 && loaded[0].items[1].devId == "t2")
    check("načítanie: najviac MAX_SCENES scén", UserScenes.fromJson(UserScenes.toJson((1..60).map { UserScene("i$it", "S$it") })).size == UserScenes.MAX_SCENES)

    println("UserScenesTest: všetko OK")
}
