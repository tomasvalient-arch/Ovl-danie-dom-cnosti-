import sk.domov.ovladanie.*

// Zariadenia za Zigbee bránou (1.69): stmievač (jas, min/max), 1–3-násobný nástenný vypínač s radarom prítomnosti
// (vypínače sa ovládajú, radar sa len zobrazuje), widget pre jeden okruh, scény a odchod. Bez Androidu.

fun check(name: String, cond: Boolean) {
    println((if (cond) "OK   " else "FAIL ") + name)
    if (!cond) throw RuntimeException("FAIL: $name")
}

fun b(code: String) = DpSchema(code, DpType.BOOLEAN, rawType = "Boolean")
fun e(code: String, vararg r: String) = DpSchema(code, DpType.ENUM, range = r.toList(), rawType = "Enum")
fun i(code: String, min: Long, max: Long, unit: String = "", scale: Int = 0) = DpSchema(code, DpType.INTEGER, unit = unit, min = min, max = max, scale = scale, rawType = "Integer")

// Tuya Zigbee stmievač (kategória tgq, TS110E / TS0601 dimmer): štandardné kódy Tuya
val DIMMER = mapOf(
    "1" to b("switch_led_1"),
    "2" to i("bright_value_1", 10, 1000),
    "3" to i("brightness_min_1", 10, 1000),
    "4" to e("led_type_1", "led", "incandescent", "halogen"),
    "5" to i("brightness_max_1", 10, 1000),
    "6" to i("countdown_1", 0, 43200),
)

// 3-násobný vypínač s 6 m radarom (kategória kg). Kódy radaru sa líšia podľa výrobcu; toto je typický tvar.
val RADAR3 = mapOf(
    "1" to b("switch_1"),
    "2" to b("switch_2"),
    "3" to b("switch_3"),
    "7" to i("countdown_1", 0, 43200),
    "101" to e("presence_state", "none", "presence"),
    "102" to i("sensitivity", 1, 10),
    "103" to i("far_detection", 0, 600, "cm"),
    "104" to i("none_delay", 5, 600, "s"),
    "105" to i("illuminance_value", 0, 10000, "lux"),
)

fun dev(id: String, schema: Map<String, DpSchema>, category: String, labels: Map<String, String> = emptyMap()) =
    Device(id = id, name = id, ip = "", devId = "sub-$id", localKey = "", category = category, schema = schema, gatewayId = "gw1", cid = "n-$id", labels = labels)

fun main() {
    // ---------------------------------------------------------------- stmievač
    val dim = dev("dim", DIMMER, "tgq")
    val dv = mapOf<String, Any>("1" to true, "2" to 500, "3" to 10, "4" to "led", "5" to 1000, "6" to 0)
    val ml = LightChannels.detect(dim, dv)
    check("stmievač sa spozná ako svetlo s jedným kanálom", ml != null && ml.channels.size == 1 && ml.channels[0].switchDp == "1" && ml.channels[0].brightDp == "2")
    check("stmievač: jas 500 z 10–1000 = 50 %", ml!!.let { LightChannels.read(it, it.channels[0], dv).percent } == 50)
    check("stmievač: dlaždica „Zapnuté · 50 %“", LightChannels.summary(ml, dv) == "Zapnuté · 50 %")
    check("stmievač: 1 % = 10, 100 % = 1000", LightChannels.brightness(ml, ml.channels[0], 1, dv)["2"] == 10 && LightChannels.brightness(ml, ml.channels[0], 100, dv)["2"] == 1000)
    check("stmievač: vypínač a jas sú ovládanie, min/max/typ ostávajú vo Všetkých hodnotách", ml.handled.containsAll(listOf("1", "2")) && "3" !in ml.handled && "5" !in ml.handled)
    val dv2 = dv + mapOf("3" to 200, "5" to 800)
    val ml2 = LightChannels.detect(dim, dv2)!!
    check("stmievač s nastaveným min 200 a max 800: 1 % = 200, 100 % = 800",
        LightChannels.brightness(ml2, ml2.channels[0], 1, dv2)["2"] == 200 && LightChannels.brightness(ml2, ml2.channels[0], 100, dv2)["2"] == 800)
    check("stmievač s min 200: hodnota 200 = 1 %", LightChannels.read(ml2, ml2.channels[0], dv2 + ("2" to 200)).percent == 1)
    check("nezmyselné min/max (min ≥ max) sa ignorujú", LightChannels.detect(dim, dv + mapOf("3" to 900, "5" to 100))!!.channels[0].let { it.brightMin == 10 && it.brightMax == 1000 })
    check("stmievač: hlavný vypínač pre widget = DP 1", powerDpOf(dim, dv) == "1")
    check("stmievač: scéna stlmiť na 30 % zapne a nastaví jas", Scenes.dimCommand(dim, dv, 30) == mapOf("1" to true, "2" to Bright.raw(30, 10, 1000)))
    check("stmievač: vypnúť všetko pošle DP 1 = false", Scenes.offCommand(dim, dv) == mapOf("1" to false))
    check("stmievač: automatika ho berie ako svetlo", AutoDevices.kind(dim, dv) == AutoKind.LIGHT)
    check("stmievač bez popisu z cloudu (kategória tgq): DP 1 + 2, min z DP 3", LightChannels.detect(dim.copy(schema = emptyMap()), dv2)?.channels?.single()?.let { it.brightDp == "2" && it.brightMin == 200 && it.brightMax == 800 } == true)
    check("bez popisu a bez kategórie tgq sa nič neháda", LightChannels.detect(dim.copy(schema = emptyMap(), category = "kg"), dv) == null)
    check("stmievač nie je senzor", !Sensors.isSensor(dim) && Radar.read(dim, dv) == null)
    check("názvy hodnôt stmievača po slovensky", Schema.label("brightness_min_1") == "Minimálny jas 1" && Schema.label("led_type_1") == "Typ žiarovky 1" && Schema.label("switch_led_1") == "Svetlo 1")
    check("2-kanálový stmievač ostáva 2 svetlá", LightChannels.detect(dev("d2", DIMMER + mapOf("7" to b("switch_led_2"), "8" to i("bright_value_2", 10, 1000)), "tgq"), dv + mapOf("7" to false, "8" to 10))?.channels?.size == 2)

    // ---------------------------------------------------------------- 3-násobný vypínač s radarom
    val sw = dev("sw3", RADAR3, "kg", labels = mapOf("2" to "Kuchyňa"))
    val sv = mapOf<String, Any>("1" to true, "2" to false, "3" to true, "7" to 0, "101" to "presence", "102" to 7, "103" to 450, "104" to 30, "105" to 120)
    check("vypínač s radarom NIE je senzor (dá sa ovládať)", !Sensors.isSensor(sw) && Sensors.read(sw, sv) == null && AutoDevices.kind(sw, sv) != AutoKind.SENSOR)
    val t = Templates.detect(sv, sw.schema, sw.category)
    check("vypínač: 3 okruhy", t is SocketTemplate && t.switches == listOf("1", "2", "3"))
    val radar = Radar.read(sw, sv)
    check("radar: niekto je v miestnosti", radar != null && radar.present == true && radar.presenceDp == "101" && radar.title == "Niekto je v miestnosti")
    check("radar: citlivosť, dosah 450 cm, oneskorenie, osvetlenie", radar!!.details.map { it.third }.containsAll(listOf("102", "103", "104", "105")) &&
        radar.details.any { it.first == "Dosah radaru" && it.second.contains("450") })
    check("radar: „none“ = nikto", Radar.read(sw, sv + ("101" to "none"))?.present == false)
    check("radar: prítomnosť ako true/false aj 1/0", Radar.isPresent(true) == true && Radar.isPresent(0) == false && Radar.isPresent("xyz") == null)
    check("radar: bez hodnoty = čakám", Radar.read(sw, sv - "101")?.present == null)
    check("radar: prítomnosť je len na čítanie", Schema.isReadOnly("presence_state") && Schema.isReadOnly("illuminance_value") && !Schema.isReadOnly("sensitivity"))
    check("vypnúť všetko vypne všetky 3 okruhy, radar nechá", Scenes.offCommand(sw, sv) == mapOf("1" to false, "3" to false, "2" to false) || Scenes.offCommand(sw, sv)?.let { it.keys == setOf("1", "2", "3") && it.values.all { v -> v == false } } == true)
    check("widget: 3 okruhy na výber, vlastný názov okruhu", widgetChannels(sw, sv) == listOf("1" to "Okruh 1", "2" to "Kuchyňa", "3" to "Okruh 3"))
    check("widget: stmievač s jedným svetlom = bez výberu", widgetChannels(dim, dv).isEmpty())
    check("widget: 1-násobný vypínač = bez výberu", widgetChannels(dev("sw1", mapOf("1" to b("switch_1"), "101" to e("presence_state", "none", "presence")), "kg"), mapOf("1" to true)).isEmpty())
    val sw1 = dev("sw1", mapOf("1" to b("switch_1"), "101" to e("presence_state", "none", "presence")), "kg")
    check("1-násobný vypínač s radarom: hlavný vypínač DP 1, radar sa zobrazí", powerDpOf(sw1, mapOf("1" to true, "101" to "none")) == "1" && Radar.read(sw1, mapOf("1" to true, "101" to "none"))?.present == false)
    // samostatný senzor prítomnosti (hps, bez vypínača) ostáva senzor
    val hps = dev("hps", mapOf("1" to e("presence_state", "none", "presence"), "2" to i("sensitivity", 0, 9)), "hps")
    check("samostatný radar (hps) ostáva senzor, nie Radar v zariadení", Sensors.isSensor(hps) && Radar.read(hps, mapOf("1" to "presence")) == null &&
        Sensors.read(hps, mapOf("1" to "presence"))?.alarm == true)
    check("WiFi zásuvka bez radaru: Radar nič nevracia", Radar.read(dev("p", mapOf("1" to b("switch_1")), "cz").copy(gatewayId = "", cid = ""), mapOf("1" to true)) == null)

    println("ZigbeeDevicesTest: všetko OK")
}
