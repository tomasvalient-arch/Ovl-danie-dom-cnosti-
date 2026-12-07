import sk.domov.ovladanie.*

// Stav z Tuya cloudu mimo WiFi (1.69.14): zlúčenie s posledným známym stavom, novší miestny zápis, popis dlaždice.

fun check(name: String, cond: Boolean) {
    println((if (cond) "OK   " else "FAIL ") + name)
    if (!cond) throw RuntimeException("FAIL: $name")
}

fun main() {
    val t0 = 1_700_000_000_000L
    val cached = mapOf<String, Any>("20" to false, "22" to 500)
    val on = listOf(ShadowProp(20, "switch_led", "bool", true, t0 + 5_000))

    // ranný prehľad / appka: cloud hlási zapnuté, uložené bolo vypnuté (napr. po odchode cez cloud) → uloží sa zapnuté
    val m1 = CloudState.merge(cached, t0, false, on, t0 + 10_000)
    check("cloud novší než uložený stav → zapnuté", m1 != null && m1["20"] == true)
    check("DP, ktoré cloud neposlal, ostanú", m1 != null && m1["22"] == 500)
    check("bez uloženého stavu → hodnoty z cloudu", CloudState.merge(null, 0L, true, on, t0) == mapOf<String, Any>("20" to true))

    // kým sa čítalo z cloudu, zapísal sa novší stav → nič neukladať
    check("novší miestny zápis počas čítania → null", CloudState.merge(cached, t0 + 11_000, true, on, t0 + 10_000) == null)
    check("zápis presne v čase začiatku čítania sa ešte prepíše", CloudState.merge(cached, t0 + 10_000, true, on, t0 + 10_000) != null)

    // stav prečítaný cez WiFi neskôr, než cloud naposledy dostal hlásenie → cloud zaostáva, miestne ostáva
    val oldCloud = listOf(ShadowProp(20, "switch_led", "bool", true, t0 - 60_000), ShadowProp(22, "bright", "value", 700, t0 - 60_000))
    val m2 = CloudState.merge(cached, t0, true, oldCloud, t0 + 1_000)
    check("WiFi stav novší než hlásenie v cloude → ostane vypnuté", m2 != null && m2["20"] == false && m2["22"] == 500)
    // po príkaze (stav len predpokladaný) má prednosť cloud aj so starším časom
    val m3 = CloudState.merge(cached, t0, false, oldCloud, t0 + 1_000)
    check("predpokladaný stav po príkaze → platí cloud", m3 != null && m3["20"] == true && m3["22"] == 700)
    // cloud bez času hlásenia → platí cloud
    val m4 = CloudState.merge(cached, t0, true, listOf(ShadowProp(20, "switch_led", "bool", true)), t0 + 1_000)
    check("cloud bez času → platí cloud", m4 != null && m4["20"] == true)
    // rovnaká hodnota sa uloží (posunie sa čas a zdroj)
    val same = CloudState.merge(cached, t0, true, listOf(ShadowProp(20, "switch_led", "bool", false, t0 - 60_000)), t0 + 1_000)
    check("rovnaký stav sa uloží znova (čas a zdroj)", same == cached)
    // prázdna odpoveď / len null hodnoty → nič
    check("prázdny cloud → null", CloudState.merge(cached, t0, true, emptyList(), t0 + 1) == null)
    check("len hodnoty null → null", CloudState.merge(cached, t0, true, listOf(ShadowProp(20, "switch_led", "bool", null, t0)), t0 + 1) == null)
    check("pôvodná mapa sa nemení", cached == mapOf<String, Any>("20" to false, "22" to 500))

    // popis dlaždice
    check("čerstvo z cloudu → Z cloudu", CloudState.tilePrefix(CloudState.SRC_CLOUD, t0, t0 + 60_000) == "Z cloudu")
    check("z cloudu, ale starší ako 10 min → Naposledy", CloudState.tilePrefix(CloudState.SRC_CLOUD, t0, t0 + CloudState.FRESH_MS + 1) == "Naposledy")
    check("iný zdroj → Naposledy", CloudState.tilePrefix("cez WiFi", t0, t0 + 1_000) == "Naposledy")
    check("bez času → Naposledy", CloudState.tilePrefix(CloudState.SRC_CLOUD, null, t0) == "Naposledy")
    check("čas z budúcnosti (iné hodiny) → Naposledy", CloudState.tilePrefix(CloudState.SRC_CLOUD, t0 + 120_000, t0) == "Naposledy")

    // kedy čítať z cloudu
    check("na WiFi nikdy", !CloudState.shouldRefresh(true, true, false, 0L, t0, true))
    check("bez cloudu nikdy", !CloudState.shouldRefresh(false, false, false, 0L, t0, true))
    check("počas iného čítania nie", !CloudState.shouldRefresh(false, true, true, 0L, t0, true))
    check("prvé čítanie áno", CloudState.shouldRefresh(false, true, false, 0L, t0, false))
    check("pred chvíľou nie", !CloudState.shouldRefresh(false, true, false, t0, t0 + 30_000, false))
    check("potiahnutie nadol áno aj pred chvíľou", CloudState.shouldRefresh(false, true, false, t0, t0 + 30_000, true))
    check("po intervale áno", CloudState.shouldRefresh(false, true, false, t0, t0 + CloudState.MIN_INTERVAL_MS, false))

    // shadow: čas hlásenia z odpovede cloudu
    val parsed = CloudParse.shadow(org.json.JSONObject("{\"properties\":[{\"code\":\"switch_led\",\"dp_id\":20,\"time\":1733300000123,\"type\":\"bool\",\"value\":true},{\"code\":\"x\",\"dp_id\":21,\"type\":\"enum\",\"value\":\"white\"}]}"))
    check("shadow: čas hlásenia sa načíta", parsed[0].time == 1733300000123L && parsed[0].value == true)
    check("shadow: bez času = 0", parsed[1].time == 0L)
    check("shadow: čas v sekundách sa prepočíta na ms", CloudParse.shadow(org.json.JSONObject("{\"properties\":[{\"dp_id\":1,\"time\":1733300000,\"value\":true}]}"))[0].time == 1733300000000L)
    check("StateCache.SRC_CLOUD text", CloudState.SRC_CLOUD == "z cloudu")
}
