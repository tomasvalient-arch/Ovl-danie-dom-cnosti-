import sk.domov.ovladanie.*
import java.time.LocalDateTime

// Test nočného jasu (1.71.0) bez Androidu: okno cez polnoc, rozhodovanie (zníž / vráť / nič), nasledujúca hranica,
// príkazy len na jas (bez zapnutia a bez zmeny režimu), plány zníženia a návratu, uloženie a opätovné napojenie.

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

val BULB_SCHEMA = mapOf(
    "20" to b("switch_led"), "21" to e("work_mode", "white", "colour", "scene", "music"),
    "22" to i("bright_value_v2", 10, 1000), "23" to i("temp_value_v2", 0, 1000), "24" to j("colour_data_v2"),
    "25" to s("scene_data_v2"), "26" to i("countdown_1", 0, 86400),
)
val BULB_WHITE = mapOf<String, Any>("20" to true, "21" to "white", "22" to 500, "23" to 300, "24" to "000003e803e8", "26" to 0)
val BULB_COLOUR = mapOf<String, Any>("20" to true, "21" to "colour", "22" to 500, "23" to 300, "24" to "00dc03e80320", "26" to 0)
val BULB_OFF = mapOf<String, Any>("20" to false, "21" to "white", "22" to 500, "23" to 300, "24" to "000003e803e8", "26" to 0)
val BULB_SCENE = mapOf<String, Any>("20" to true, "21" to "scene", "22" to 500, "23" to 300, "24" to "000003e803e8", "26" to 0)

val DIMMER = mapOf(
    "1" to b("switch_led_1"), "2" to i("bright_value_1", 10, 1000), "3" to i("brightness_min_1", 10, 1000),
    "4" to e("led_type_1", "led", "incandescent", "halogen"), "5" to i("brightness_max_1", 10, 1000), "6" to i("countdown_1", 0, 43200),
)
val DIM_VALUES = mapOf<String, Any>("1" to true, "2" to 500, "3" to 10, "4" to "led", "5" to 1000, "6" to 0)

val CLT1_SCHEMA = mapOf(
    "20" to b("switch_led"), "21" to e("work_mode", "white", "colour", "scene", "music"),
    "22" to i("bright_value_v2", 10, 1000), "23" to i("temp_value_v2", 0, 1000), "24" to j("colour_data_v2"),
    "25" to s("scene_data_v2"), "26" to i("countdown_1", 0, 86400), "28" to s("control_data"), "34" to b("do_not_disturb"), "51" to r("mix_rgbcw"),
)
val MIX_WHITE_ONLY = "AAUAeAPoA+gD6AAA"
val CLT1_VALUES = mapOf<String, Any>("20" to true, "21" to "white", "22" to 1000, "23" to 0, "24" to "007803e803e8", "26" to 0, "34" to false, "51" to MIX_WHITE_ONLY)
val CLT1_OFF = CLT1_VALUES + mapOf("20" to false, "51" to "AAQAeAPoA+gD6AAA")

val SOCKET_VALUES = mapOf<String, Any>("1" to true, "9" to 0, "17" to 5, "18" to 300, "19" to 650, "20" to 2300)
val FRYER_VALUES = mapOf<String, Any>("1" to true, "2" to false, "3" to "Chips", "5" to "standby", "6" to 180, "9" to 15)

fun wifi(id: String, name: String, category: String, schema: Map<String, DpSchema> = emptyMap(), model: String = "") =
    Device(id = id, name = name, ip = "192.168.1.5", devId = "dev-$id", localKey = "0123456789abcdef", category = category, schema = schema, model = model)

fun sub(id: String, name: String, category: String, schema: Map<String, DpSchema>) =
    Device(id = id, name = name, ip = "", devId = "sub-$id", localKey = "", category = category, schema = schema, gatewayId = "gw1", cid = "n-$id")

fun at(h: Int, m: Int, day: Int = 7, s: Int = 0): LocalDateTime = LocalDateTime.of(2026, 12, day, h, m, s)

fun main() {
    val bulb = wifi("bulb", "Chodba pás", "dj", BULB_SCHEMA)
    val clt = wifi("clt", "Spálňa strop", "xdd", CLT1_SCHEMA, model = "BW-CLT1")
    val dim = sub("dim", "Stmievač", "tgq", DIMMER)
    val sock = wifi("sock", "Zásuvka TV", "cz")
    val fryer = wifi("fryer", "Fritéza", "kfj")
    val gw = Device(id = "gw", name = "Brána", ip = "192.168.1.9", devId = "gw1", localKey = "0123456789abcdef", category = "wg2")
    Gateways.update(listOf(bulb, clt, dim, sock, fryer, gw))

    // ---------------------------------------------------------------- čas
    check("okno 23:00–6:00: 22:59 mimo, 23:00 v okne", !NightDim.inWindow(1380, 360, 22 * 60 + 59) && NightDim.inWindow(1380, 360, 23 * 60))
    check("okno 23:00–6:00: polnoc a 5:59 v okne, 6:00 mimo", NightDim.inWindow(1380, 360, 0) && NightDim.inWindow(1380, 360, 5 * 60 + 59) && !NightDim.inWindow(1380, 360, 6 * 60))
    check("okno 8:00–17:00 v rámci dňa", NightDim.inWindow(480, 1020, 480) && !NightDim.inWindow(480, 1020, 1020) && !NightDim.inWindow(480, 1020, 60))
    check("rovnaký začiatok a koniec = prázdne okno", !NightDim.inWindow(600, 600, 600) && !NightDim.inWindow(0, 0, 0))

    val night = DimRule("r1", listOf(DimTarget("bulb", "dev-bulb")), percent = 10)
    check("kľúč okna večer = dnešný dátum", NightDim.windowKey(night, at(23, 30)) == "2026-12-07")
    check("kľúč okna po polnoci = včerajší dátum (začiatok okna)", NightDim.windowKey(night, at(2, 0, 8)) == "2026-12-07")
    check("kľúč okna cez deň = null", NightDim.windowKey(night, at(12, 0)) == null)
    val dayRule = night.copy(fromMin = 480, toMin = 1020)
    check("okno v rámci dňa: kľúč = dnešný dátum", NightDim.windowKey(dayRule, at(9, 0)) == "2026-12-07" && NightDim.windowKey(dayRule, at(18, 0)) == null)

    check("najbližšia hranica o 12:00 = 23:00", NightDim.nextBoundary(listOf(night), at(12, 0)) == at(23, 0))
    check("najbližšia hranica o 23:30 = 6:00 nasledujúceho dňa", NightDim.nextBoundary(listOf(night), at(23, 30)) == at(6, 0, 8))
    check("najbližšia hranica o 5:59:30 = 6:00", NightDim.nextBoundary(listOf(night), at(5, 59, 7, 30)) == at(6, 0))
    check("presne o 23:00 je najbližšia hranica až 6:00", NightDim.nextBoundary(listOf(night), at(23, 0)) == at(6, 0, 8))
    val early = night.copy(id = "r2", fromMin = 20 * 60, toMin = 21 * 60)
    check("viac pravidiel: vyberie najskoršiu", NightDim.nextBoundary(listOf(night, early), at(12, 0)) == at(20, 0))
    check("vypnuté pravidlo ani pravidlo bez svetiel sa nepočíta",
        NightDim.nextBoundary(listOf(night.copy(enabled = false), night.copy(id = "x", targets = emptyList())), at(12, 0)) == null)

    // ---------------------------------------------------------------- rozhodovanie
    val none = DimState()
    check("v okne, ešte neznížené = zníž", NightDim.decide(night, none, at(23, 5)) == NightDim.Step.APPLY)
    check("v okne, už znížené v tomto okne = nič (ručná zmena sa nepreruší)", NightDim.decide(night, DimState(saved = 80, applied = "2026-12-07@10"), at(23, 5)) == NightDim.Step.NONE)
    check("po polnoci toho istého okna = nič", NightDim.decide(night, DimState(saved = 80, applied = "2026-12-07@10"), at(2, 0, 8)) == NightDim.Step.NONE)
    check("zmenený jas v pravidle znova použije pravidlo aj v bežiacom okne", NightDim.decide(night.copy(percent = 5), DimState(saved = 80, applied = "2026-12-07@10"), at(23, 5)) == NightDim.Step.APPLY)
    check("značka REAPPLY v okne = zníž znova, mimo okna = vráť", NightDim.decide(night, DimState(saved = 80, applied = NightDim.REAPPLY), at(23, 5)) == NightDim.Step.APPLY && NightDim.decide(night, DimState(saved = 80, applied = NightDim.REAPPLY), at(12, 0)) == NightDim.Step.RESTORE)
    check("kľúč použitia = dátum okna a jas", NightDim.appliedKey(night, at(2, 0, 8)) == "2026-12-07@10" && NightDim.appliedKey(night, at(12, 0)) == null)
    check("ďalšia noc: staré okno ešte nevrátené = zníž znova", NightDim.decide(night, DimState(saved = 80, applied = "2026-12-07"), at(23, 5, 8)) == NightDim.Step.APPLY)
    check("mimo okna, znížené = vráť", NightDim.decide(night, DimState(saved = 80, applied = "2026-12-07"), at(6, 0, 8)) == NightDim.Step.RESTORE)
    check("mimo okna, nič neznížené = nič", NightDim.decide(night, none, at(12, 0)) == NightDim.Step.NONE)
    check("vypnuté pravidlo so zníženým svetlom = vráť", NightDim.decide(night.copy(enabled = false), DimState(saved = 80, applied = "2026-12-07"), at(23, 30)) == NightDim.Step.RESTORE)
    check("vypnuté pravidlo bez stavu = nič", NightDim.decide(night.copy(enabled = false), none, at(23, 30)) == NightDim.Step.NONE)
    check("zmazané pravidlo (null) so zníženým svetlom = vráť", NightDim.decide(null, DimState(saved = 80, applied = "2026-12-07"), at(23, 30)) == NightDim.Step.RESTORE)
    check("zmazané pravidlo bez stavu = nič", NightDim.decide(null, none, at(23, 30)) == NightDim.Step.NONE)
    check("po príliš veľa neúspešných návratoch sa návrat vzdá", NightDim.decide(night, DimState(saved = 80, applied = "2026-12-07", tries = NightDim.MAX_RESTORE_TRIES), at(12, 0)) == NightDim.Step.ABANDON)
    check("zapísané, ale nepotvrdené zníženie (saved bez applied) sa mimo okna vráti", NightDim.decide(night, DimState(saved = 50), at(12, 0)) == NightDim.Step.RESTORE)
    check("zapísané, ale nepotvrdené zníženie v okne = zníž znova", NightDim.decide(night, DimState(saved = 50), at(23, 5)) == NightDim.Step.APPLY)
    check("opakovanie: prvých 8 pokusov po 15 min, potom po hodine", NightDim.retryMinutes(0) == 15L && NightDim.retryMinutes(7) == 15L && NightDim.retryMinutes(8) == 60L && NightDim.retryMinutes(100) == 60L)
    check("neúspešné pokusy o zníženie nikdy nevzdajú (okno raz skončí)", NightDim.decide(night, DimState(tries = 500), at(23, 5)) == NightDim.Step.APPLY)

    // ---------------------------------------------------------------- čo sa dá stlmiť
    check("svetlo, stmievač a svetlo s podhľadom sa stlmiť dajú", NightDim.dimmable(bulb, BULB_WHITE).isNotEmpty() && NightDim.dimmable(dim, DIM_VALUES).isNotEmpty() && NightDim.dimmable(clt, CLT1_VALUES).isNotEmpty())
    check("zásuvka a fritéza nie", NightDim.dimmable(sock, SOCKET_VALUES).isEmpty() && NightDim.dimmable(fryer, FRYER_VALUES).isEmpty())
    check("jas neznámeho zariadenia (bez stavu) sa nedá zistiť", NightDim.currentPercent(bulb, emptyMap(), "") == null && NightDim.brightnessCommand(bulb, emptyMap(), "", 10) == null)
    check("fritéza: jas ani príkaz nikdy", NightDim.currentPercent(fryer, FRYER_VALUES, "") == null && NightDim.brightnessCommand(fryer, FRYER_VALUES, "", 10) == null)
    check("zásuvka bez jasu: príkaz null", NightDim.brightnessCommand(sock, SOCKET_VALUES, "", 10) == null)

    // ---------------------------------------------------------------- jas a príkazy
    check("jas bielej žiarovky 500/1000 = 50 %", NightDim.currentPercent(bulb, BULB_WHITE, "") == Bright.percent(500, 10, 1000))
    check("vypnutá žiarovka pozná zapamätaný jas", NightDim.currentPercent(bulb, BULB_OFF, "") == Bright.percent(500, 10, 1000))
    check("jas farebného režimu = jas farby (80 %)", NightDim.currentPercent(bulb, BULB_COLOUR, "") == 80)
    check("režim scéna: jas sa nedá zistiť ani nastaviť", NightDim.currentPercent(bulb, BULB_SCENE, "") == null && NightDim.brightnessCommand(bulb, BULB_SCENE, "", 10) == null)

    val whiteCmd = NightDim.brightnessCommand(bulb, BULB_WHITE, "", 10)
    check("biela: len jas, bez vypínača a bez zmeny režimu", whiteCmd == mapOf("22" to Bright.raw(10, 10, 1000)))
    val colourCmd = NightDim.brightnessCommand(bulb, BULB_COLOUR, "", 10)
    val colourV = (colourCmd?.get("24") as? String)?.let { Light.parseColor(LightFormat.V2, it) }
    check("farba: farebný režim ostane, mení sa len jas farby", colourCmd != null && colourCmd["21"] == "colour" && "20" !in colourCmd && colourV != null && Math.abs(colourV.v - 0.1f) < 0.01f && Math.abs(colourV.h - 220f) < 1f)
    val dimCmd = NightDim.brightnessCommand(dim, DIM_VALUES, "", 10)
    check("stmievač: príkaz na jas bez vypínača", dimCmd != null && dimCmd.isNotEmpty() && "1" !in dimCmd)
    val cltCmd = NightDim.brightnessCommand(clt, CLT1_VALUES, "", 10)
    check("svetlo s podhľadom: príkaz na jas", cltCmd != null && cltCmd.containsKey("51"))

    // ---------------------------------------------------------------- plán zníženia
    val rule = DimRule("r1", listOf(DimTarget("bulb", "dev-bulb")), percent = 10)
    val ap = NightDim.planApply(bulb, BULB_WHITE, "", rule, none, "2026-12-07")
    check("zníženie: príkaz, zapamätaný pôvodný jas a kľúč okna", ap != null && ap.cmd == whiteCmd && ap.after == DimState(saved = 50, applied = "2026-12-07") && ap.from == 50 && ap.to == 10)
    val low = BULB_WHITE + mapOf("22" to 55)
    val apLow = NightDim.planApply(bulb, low, "", rule, none, "2026-12-07")
    check("svetlo už slabšie ako cieľ: nič sa neposiela a nič sa nezapamätá", apLow != null && apLow.cmd == null && apLow.after == DimState(saved = null, applied = "2026-12-07"))
    val apOff = NightDim.planApply(bulb, BULB_OFF, "", rule, none, "2026-12-07")
    check("vypnuté svetlo: jas sa zníži (zapamätá sa)", apOff != null && apOff.cmd == whiteCmd && apOff.after?.saved == 50)
    val apAgain = NightDim.planApply(bulb, BULB_WHITE + mapOf("22" to 100), "", rule, DimState(saved = 80, applied = "2026-12-06"), "2026-12-07")
    check("neukončené predchádzajúce okno: pôvodný jas zostane starý (80), nie 10", apAgain != null && apAgain.after?.saved == 80)
    check("jas sa nedá prečítať (neznámy stav) = null (skúsi sa znova)", NightDim.planApply(bulb, emptyMap(), "", rule, none, "2026-12-07") == null)
    val apScene = NightDim.planApply(bulb, BULB_SCENE, "", rule, none, "2026-12-07")
    check("režim scéna: stav sa označí, nič sa neposiela", apScene == null)

    // zápis pred odoslaním: pôvodný jas je uložený, ale okno ešte nie je potvrdené
    val wa = ap?.let { NightDim.beforeSend(none, it) }
    check("zápis pred odoslaním: saved áno, applied nie", wa == DimState(saved = 50, applied = null, tries = 0))
    val oldSt = DimState(saved = 80, applied = "2026-12-06", tries = 2)
    val wa2 = NightDim.planApply(bulb, BULB_WHITE, "", rule, oldSt, "2026-12-07")?.let { NightDim.beforeSend(oldSt, it) }
    check("zápis pred odoslaním nezmaže applied predchádzajúceho okna", wa2 == DimState(saved = 80, applied = "2026-12-06", tries = 2))
    // neúspešný pokus (príkaz neprešiel, svetlo je stále nad cieľom, saved zostalo zapísané): nový pokus berie súčasný jas
    val retry = NightDim.planApply(bulb, BULB_WHITE + mapOf("22" to 700), "", rule, DimState(saved = 50, applied = null, tries = 1), "2026-12-07")
    check("opakovaný pokus po neúspechu: pôvodný jas = súčasný (70 %), nie starý zápis", retry != null && retry.after?.saved == Bright.percent(700, 10, 1000) && retry.cmd == whiteCmd)
    // príkaz prešiel, ale odpoveď sa stratila: svetlo je už na 10 %, zapísaný pôvodný jas zostane
    val retryDone = NightDim.planApply(bulb, BULB_WHITE + (whiteCmd ?: emptyMap()), "", rule, DimState(saved = 50, applied = null, tries = 1), "2026-12-07")
    check("príkaz prešiel, odpoveď sa stratila: zapísaný jas 50 % ostane a okno sa potvrdí", retryDone != null && retryDone.cmd == null && retryDone.after == DimState(saved = 50, applied = "2026-12-07"))

    // ---------------------------------------------------------------- plán návratu
    val dimmed = BULB_WHITE + (whiteCmd ?: emptyMap())
    val rs = NightDim.planRestore(bulb, dimmed, "", rule, DimState(saved = 50, applied = "2026-12-07"))
    check("návrat: pôvodný jas 50 %, stav sa zmaže", rs != null && rs.cmd == mapOf("22" to Bright.raw(50, 10, 1000)) && rs.after == null && rs.from == 10 && rs.to == 50)
    val rsDay = NightDim.planRestore(bulb, dimmed, "", rule.copy(dayPercent = 80), DimState(saved = 50, applied = "2026-12-07"))
    check("návrat na zadaný jas (80 %) namiesto pôvodného", rsDay != null && rsDay.cmd == mapOf("22" to Bright.raw(80, 10, 1000)))
    val rsOff = NightDim.planRestore(bulb, dimmed, "", rule.copy(dayPercent = 80, enabled = false), DimState(saved = 50, applied = "2026-12-07"))
    check("vypnuté pravidlo: návrat len na pôvodný jas (50 %)", rsOff != null && rsOff.cmd == mapOf("22" to Bright.raw(50, 10, 1000)))
    val rsDeleted = NightDim.planRestore(bulb, dimmed, "", null, DimState(saved = 50, applied = "2026-12-07"))
    check("zmazané pravidlo: návrat na pôvodný jas", rsDeleted != null && rsDeleted.cmd == mapOf("22" to Bright.raw(50, 10, 1000)))
    val rsNothing = NightDim.planRestore(bulb, BULB_WHITE, "", rule, DimState(saved = null, applied = "2026-12-07"))
    check("nič sa nezmenilo (saved null) a bez zadaného jasu: nič sa neposiela, stav sa zmaže", rsNothing != null && rsNothing.cmd == null && rsNothing.after == null)
    val rsFixed = NightDim.planRestore(bulb, BULB_WHITE, "", rule.copy(dayPercent = 80), DimState(saved = null, applied = "2026-12-07"))
    check("zadaný jas po okne sa nastaví aj keď sa v noci nič neznižovalo", rsFixed != null && rsFixed.cmd == mapOf("22" to Bright.raw(80, 10, 1000)))
    val rsSame = NightDim.planRestore(bulb, BULB_WHITE, "", rule, DimState(saved = 50, applied = "2026-12-07"))
    check("jas už je pôvodný: nič sa neposiela", rsSame != null && rsSame.cmd == null && rsSame.after == null)
    check("návrat: jas sa nedá prečítať = null (skúsi sa znova)", NightDim.planRestore(bulb, emptyMap(), "", rule, DimState(saved = 50, applied = "2026-12-07")) == null)

    // celý cyklus: zníž, potom vráť; po návrate je jas rovnaký ako pred znížením
    val roundTrip = NightDim.planRestore(bulb, BULB_WHITE + (ap?.cmd ?: emptyMap()), "", rule, ap?.after ?: none)
    val restored = BULB_WHITE + (ap?.cmd ?: emptyMap()) + (roundTrip?.cmd ?: emptyMap())
    check("zníženie a návrat: pôvodný jas 500 sa vráti presne", restored["22"] == 500)
    val roundColour = NightDim.planApply(bulb, BULB_COLOUR, "", rule, none, "2026-12-07")
    val colourNow = BULB_COLOUR + (roundColour?.cmd ?: emptyMap())
    val backColour = NightDim.planRestore(bulb, colourNow, "", rule, roundColour?.after ?: none)
    val colourBack = (backColour?.cmd?.get("24") as? String)?.let { Light.parseColor(LightFormat.V2, it) }
    check("farebný pás: zníženie a návrat vrátia jas farby 80 % a odtieň", roundColour?.after?.saved == 80 && colourBack != null && Math.abs(colourBack.v - 0.8f) < 0.01f && Math.abs(colourBack.h - 220f) < 1f)

    // vypnuté svetlo, ktoré jas zapol: príkaz na vypnutie
    check("príkaz na opätovné vypnutie jednoduchého svetla", NightDim.offCommand(bulb, BULB_WHITE, "") == mapOf("20" to false))
    check("zapnuté / vypnuté sa číta zo stavu", NightDim.isOn(bulb, BULB_WHITE, "") && !NightDim.isOn(bulb, BULB_OFF, ""))

    // ---------------------------------------------------------------- zoznam, uloženie, napojenie
    val t2 = DimTarget("dim", "sub-dim")
    val r1 = DimRule("r1", listOf(DimTarget("bulb", "dev-bulb")), 1380, 360, 10, null)
    check("withTarget pridá svetlo len raz", NightDim.withTarget(NightDim.withTarget(r1, t2), t2).targets.size == 2)
    check("withoutTarget odoberie svetlo", NightDim.withoutTarget(NightDim.withTarget(r1, t2), t2.key).targets.map { it.deviceId } == listOf("bulb"))
    val list = NightDim.upsert(NightDim.upsert(emptyList(), r1), r1.copy(percent = 5))
    check("upsert nahradí pravidlo podľa ID", list.size == 1 && list[0].percent == 5)
    check("upsert vráti hodnoty do rozsahu", NightDim.upsert(emptyList(), r1.copy(percent = 500, fromMin = 5000, dayPercent = 0))[0].let { it.percent == 100 && it.fromMin == 1439 && it.dayPercent == 1 })

    val json = NightDim.toJson(listOf(r1.copy(dayPercent = 70, enabled = false), DimRule("r2", listOf(t2.copy(part = "back")), 22 * 60, 5 * 60 + 30, 3)))
    val back = NightDim.fromJson(json)
    check("JSON: tam a späť (čas, jas, jas po okne, zapnuté, svetlá aj časť)",
        back.size == 2 && back[0].dayPercent == 70 && !back[0].enabled && back[0].fromMin == 1380 && back[1].targets[0].part == "back" && back[1].dayPercent == null && back[1].percent == 3 && back[1].enabled)
    check("JSON: poškodený text = prázdny zoznam", NightDim.fromJson("nie je json").isEmpty() && NightDim.fromJson(null).isEmpty() && NightDim.fromJson("").isEmpty())
    check("JSON: duplicitné ID dostane nové a duplicitné svetlo sa zlúči",
        NightDim.fromJson("""[{"id":"a","targets":[{"dev":"x","part":""},{"dev":"x","part":""}]},{"id":"a","targets":[]}]""").let { it.size == 2 && it[0].id != it[1].id && it[0].targets.size == 1 })
    check("JSON: najviac MAX_RULES pravidiel", NightDim.fromJson(JSONArrayText(30)).size == NightDim.MAX_RULES)
    check("JSON: hodnoty mimo rozsahu sa vrátia do rozsahu", NightDim.fromJson("""[{"id":"a","pct":0,"from":-5,"to":9999,"targets":[{"dev":"x"}]}]""").let { it[0].percent == 1 && it[0].fromMin == 0 && it[0].toMin == 1439 })

    val states = mapOf("r1|bulb|" to DimState(80, "2026-12-07", 3), "r1|dim|" to DimState())
    val sb = NightDim.statesFromJson(NightDim.statesToJson(states))
    check("stav: tam a späť", sb == states)
    check("stav: poškodený text = prázdny", NightDim.statesFromJson("{{").isEmpty() && NightDim.statesFromJson(null).isEmpty())
    check("kľúč stavu = ID pravidla + svetlo", NightDim.stateKey("r1", DimTarget("bulb", "dev-bulb", "back")) == "r1|bulb|back")

    val moved = Device(id = "bulb2", name = "Chodba pás", ip = "192.168.1.5", devId = "dev-bulb", localKey = "k")
    val re = NightDim.relink(listOf(r1), listOf(moved))
    check("zariadenie pridané znova (nové ID, rovnaké Device ID): pravidlo sa napojí", re[0].targets[0].deviceId == "bulb2")
    check("nič sa nezmenilo = rovnaký zoznam", NightDim.relink(listOf(r1), listOf(bulb)).let { it[0] == r1 })
    check("zariadenie sa nájde aj podľa Device ID", NightDim.deviceOf(DimTarget("stare", "dev-bulb"), listOf(bulb))?.id == "bulb" && NightDim.deviceOf(DimTarget("stare", ""), listOf(bulb)) == null)

    // ---------------------------------------------------------------- texty
    check("čas", NightDim.clock(1380) == "23:00" && NightDim.clock(5) == "0:05" && NightDim.windowText(r1) == "23:00 – 6:00")
    check("popis pravidla: pôvodný jas", NightDim.summary(r1) == "23:00 – 6:00 · 10 % · potom pôvodný jas")
    check("popis pravidla: zadaný jas", NightDim.summary(r1.copy(dayPercent = 70)) == "23:00 – 6:00 · 10 % · potom 70 %")
    check("stav pravidla: cez deň", NightDim.statusText(r1, at(12, 0)) == "Najbližšie sa jas zníži dnes o 23:00.")
    check("stav pravidla: v okne", NightDim.statusText(r1, at(23, 30)) == "Okno práve beží – svetlá sa vrátia o 6:00." && NightDim.statusText(r1, at(2, 0, 8)) == "Okno práve beží – svetlá sa vrátia o 6:00.")
    check("stav pravidla: ráno po okne", NightDim.statusText(r1, at(6, 30)) == "Najbližšie sa jas zníži dnes o 23:00.")
    check("stav pravidla: okno v rámci dňa po jeho začiatku = zajtra", NightDim.statusText(r1.copy(fromMin = 480, toMin = 540), at(12, 0)) == "Najbližšie sa jas zníži zajtra o 8:00.")
    check("stav pravidla: vypnuté, bez svetiel alebo prázdne okno = nič", NightDim.statusText(r1.copy(enabled = false), at(12, 0)) == null && NightDim.statusText(r1.copy(targets = emptyList()), at(12, 0)) == null && NightDim.statusText(r1.copy(toMin = r1.fromMin), at(12, 0)) == null)
    check("počet svetiel", NightDim.lightsText(0) == "bez svetiel" && NightDim.lightsText(1) == "1 svetlo" && NightDim.lightsText(3) == "3 svetlá" && NightDim.lightsText(5) == "5 svetiel")

    println("NightDimTest: všetko OK")
}

fun JSONArrayText(n: Int): String = (1..n).joinToString(",", "[", "]") { """{"id":"r$it","targets":[{"dev":"d$it"}]}""" }
