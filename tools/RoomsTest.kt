import sk.domov.ovladanie.*

// Miestnosti (1.77.0, od 1.84.0 bez vlastných pravidiel): miestnosť = zariadenia (vlastný zoznam Device ID); jedno zariadenie môže byť vo viacerých
// miestnostiach; migrácia 1.73–1.76 (skupiny, brány a staré Scény → členovia); Domov ukáže zariadenie v každej jeho miestnosti;
// zoznam podzariadení (appka + cloud + cid videné bránou), senzor pohybu (small_move na DP 101). Bez Androidu.

fun check(name: String, cond: Boolean) {
    println((if (cond) "OK   " else "FAIL ") + name)
    if (!cond) throw RuntimeException("FAIL: $name")
}

private fun sub(id: String, name: String, gw: String, cid: String, group: String = "", category: String = "kg") =
    Device(id = id, name = name, ip = "", devId = "dev-$id", localKey = "", gatewayId = gw, cid = cid, group = group, category = category)

fun main() {
    val gw1 = Device(id = "g1", name = "Zigbee Vedúci", ip = "192.168.1.5", devId = "gw1", localKey = "0123456789abcdef", category = "wg2")
    val lamp = Device(id = "l", name = "Lampa WiFi", ip = "192.168.1.9", devId = "lamp", localKey = "0123456789abcdef", group = "Obývačka", category = "dj")
    val sw = sub("s1", "Vypínač", "gw1", "n1", "Obývačka")
    val dim = sub("s2", "Stmievač", "gw1", "n2", "", "tgq")
    val kitchen = sub("s3", "Vypínač kuchyňa", "gw1", "n3", "Kuchyňa")
    val bath = Device(id = "b", name = "Ohrievač", ip = "192.168.1.8", devId = "heat", localKey = "0123456789abcdef", group = "Kúpeľňa")
    val devices0 = listOf(gw1, lamp, sw, dim, kitchen, bath)
    Gateways.update(devices0)

    // ---- názvy
    val rooms0 = listOf(SceneRoom(id = "R1", name = "Obývačka"))
    check("názov: prázdny, automatická skupina, duplicita (aj iná veľkosť písmen), voľný",
        Rooms.nameError(" ", rooms0) != null && Rooms.nameError("Svetlá", rooms0) != null && Rooms.nameError("obývačka", rooms0) != null &&
            Rooms.nameError("Obývačka", rooms0, exceptId = "R1") == null && Rooms.nameError("Spálňa", rooms0) == null)

    // ---- migrácia z 1.73–1.76: scénová miestnosť (brána, vypínač › svetlo) + skupiny zariadení
    val legacyJson = """[{"id":"R1","name":"Obývačka","gateways":["gw1"],"switches":[{"id":"S1","gateway":"gw1","devId":"dev-s1","channel":"1",
        "lights":[{"id":"L1","devId":"dev-s2","switch":"switch_led","rules":[{"id":"r1","code":"switch_1","value":true,"action":{"on":true}}]}]}]}]"""
    val legacy = GatewayScenes.fromJson(legacyJson)
    check("starý JSON (1.76): brány miestnosti sa načítajú ako jej zariadenia", legacy.single().devices == listOf("gw1"))
    val (rooms, devices) = Rooms.migrate(legacy, devices0)
    check("migrácia: skupiny Kuchyňa a Kúpeľňa sa stanú miestnosťami, stará scénová miestnosť ostáva (ID); jej pravidlá sa zahodili",
        rooms.map { it.name } == listOf("Obývačka", "Kuchyňa", "Kúpeľňa") && rooms[0].id == "R1" && !GatewayScenes.toJson(rooms).contains("rules"))
    check("migrácia: členovia = brána + zariadenia so skupinou (zariadenia zo starých pravidiel sa už nepridávajú)",
        rooms[0].devices.toSet() == setOf("gw1", "lamp", "dev-s1") && rooms[1].devices == listOf("dev-s3") && rooms[2].devices == listOf("heat"))
    check("migrácia: skupina zariadení sa vyprázdni (členstvo je v miestnosti), ostatné sa nemení",
        devices.none { it.group.isNotBlank() } && devices.map { it.id } == devices0.map { it.id } && devices.first { it.id == "s2" } == dim)
    check("migrácia je idempotentná", Rooms.migrate(rooms, devices) == (rooms to devices))
    check("automatická skupina nevytvorí miestnosť", Rooms.migrate(emptyList(), listOf(lamp.copy(group = "Svetlá"))).first.isEmpty())

    // ---- jedno zariadenie vo viacerých miestnostiach
    val living = Rooms.add(rooms[0], listOf("dev-s2"))
    val kit = Rooms.add(rooms[1], listOf("dev-s1", "dev-s1", ""))
    check("pridanie: to isté zariadenie aj do Kuchyne (bez duplicít, prázdne ID sa ignoruje)", kit.devices == listOf("dev-s3", "dev-s1") && Rooms.add(kit, listOf("dev-s1")) == kit)
    val both = listOf(living, kit, rooms[2])
    check("zariadenie je v oboch miestnostiach", Rooms.roomsOf(both, sw).map { it.name } == listOf("Obývačka", "Kuchyňa") && Rooms.otherRooms(both, sw, living) == "aj v Kuchyňa")
    check("členovia v poradí zoznamu zariadení, chýbajúce v appke sa vynechajú",
        Rooms.members(living.copy(devices = living.devices + "zmazane"), devices).map { it.id } == listOf("g1", "l", "s1", "s2"))
    check("kandidáti na pridanie: čo v miestnosti nie je, brány navrchu",
        Rooms.candidates(rooms[2], devices).first().id == "g1" && Rooms.candidates(rooms[2], devices).none { it.id == "b" } && Rooms.candidates(kit, devices).none { it.id == "s1" })

    // ---- odobratie zariadenia z miestnosti (len v telefóne)
    val noSw = Rooms.remove(living, "dev-s1")
    check("odobratie zariadenia: zmizne z miestnosti, v Kuchyni ostane", "dev-s1" !in noSw.devices && "dev-s1" in kit.devices && noSw.devices.size == living.devices.size - 1)

    // ---- premenovanie
    val ren = Rooms.rename(both, "R1", "Salón").getOrThrow()
    check("premenovanie: len názov (ID a zariadenia ostanú)", ren[0].name == "Salón" && ren[0].copy(name = "Obývačka") == living)
    check("premenovanie na obsadený / zlý názov zlyhá", Rooms.rename(both, "R1", "kuchyňa").isFailure && Rooms.rename(both, "R1", "").isFailure && Rooms.rename(both, "nie", "X").isFailure)

    // ---- brány pre trvalé spojenie: brána v miestnosti aj brány jej podzariadení
    check("trvalé spojenie: brány miestností", Rooms.gateways(both, devices) == setOf("gw1") && Rooms.gateways(listOf(rooms[2]), devices).isEmpty())

    // ---- zoznam podzariadení brány: appka + cloud + cid videné bránou
    Gateways.update(devices)
    val cloud = listOf(
        CloudDevice(id = "dev-s1", name = "Vypínač (cloud)", localKey = "", category = "kg", online = true, sub = true, nodeId = "n1", parentId = "gw1"),
        CloudDevice(id = "cl-radar", name = "Radar", localKey = "", category = "hps", online = true, sub = true, nodeId = "n7", parentId = "gw1"),
        CloudDevice(id = "cl-door", name = "Dvere", localKey = "", category = "mcs", online = false, sub = true, nodeId = "n8", parentId = "gw1"),
    )
    val seen = listOf(SeenCid("a4c138bb2e63ac08", mapOf("101" to "small_move"), 5L), SeenCid("n8", emptyMap(), 4L), SeenCid("n2", emptyMap(), 3L))
    val e = Rooms.entries(gw1, devices, cloud, seen)
    check("zoznam: najprv v appke (podľa názvu), potom z cloudu (online prvé), potom neznáme; nič sa nezdvojí",
        e.map { it.cid } == listOf("n2", "n3", "n1", "n7", "n8", "a4c138bb2e63ac08") || e.map { it.cid }.let { it.toSet().size == it.size && it.takeLast(1) == listOf("a4c138bb2e63ac08") })
    check("zoznam: neznáme zariadenie nesie cid a hodnoty, je označené ako neznáme a odhad druhu je senzor pohybu",
        e.last().unknown && e.last().name == "neznáme zariadenie a4c138bb2e63ac08" && e.last().seen?.dps == mapOf("101" to "small_move") && e.last().kind.contains("pohyb"))
    check("zoznam: položka v appke má cloud (online) pripojený podľa Device ID; cloud-only podľa cid",
        e.first { it.cid == "n1" }.cloud?.name == "Vypínač (cloud)" && e.first { it.cid == "n1" }.online == true && e.first { it.cid == "n7" }.device == null && e.first { it.cid == "n7" }.cloud != null)
    check("zoznam: bez cloudu len appka a videné cid", Rooms.entries(gw1, devices, null, seen).map { it.cid }.toSet() == setOf("n1", "n2", "n3", "a4c138bb2e63ac08", "n8"))
    check("zoznam: iná brána nemá cudzie zariadenia", Rooms.entries(gw1.copy(devId = "gwX"), devices, cloud.map { it.copy(parentId = "gwX") }, emptyList()).none { it.inApp })
    check("popis riadku: zariadenie aj v inej miestnosti ukáže „aj v …“ (nič sa nepresúva), neznáme ukáže hodnoty",
        Rooms.caption(e.first { it.cid == "n3" }, rooms, living).contains("aj v Kuchyňa") && !Rooms.caption(e.first { it.cid == "n3" }, rooms, living).contains("presunie") &&
            Rooms.caption(e.last(), rooms, living).contains("naposledy hlásilo: malý pohyb") && !Rooms.caption(e.last(), rooms, living).contains("101"))
    check("nové z brány: len tie, ktoré v appke nie sú (cloud aj videné cid)", Rooms.newFromGateway(gw1, devices, cloud, seen).map { it.cid }.toSet() == setOf("n7", "n8", "a4c138bb2e63ac08"))

    // ---- cid videné bránou (SeenCids)
    val report = """{"protocol":4,"data":{"dps":{"101":"small_move"},"cid":"a4c138bb2e63ac08"}}"""
    val fr = SeenCids.fromReport(report)
    check("hlásenie brány z podpory: cid a hodnoty", fr?.first == "a4c138bb2e63ac08" && fr.second == mapOf("101" to "small_move"))
    check("hlásenie bez cid / nie JSON → nič", SeenCids.fromReport("""{"dps":{"1":true}}""") == null && SeenCids.fromReport("nie json") == null && SeenCids.fromReport(null) == null)
    val all = SeenCids.fromTexts(listOf(report, """{"online":["n1","n2"],"offline":["n9"]}"""))
    check("odpovede brány: hlásenia aj zoznam podzariadení (cid bez hodnôt)", all.keys == setOf("a4c138bb2e63ac08", "n1", "n2", "n9") && all["n9"]!!.isEmpty())
    var map = SeenCids.record(emptyMap(), "gw1", "c1", mapOf("1" to true), 100L)
    map = SeenCids.record(map, "gw1", "c1", mapOf("2" to 5), 200L)
    check("zápis: hodnoty sa dopĺňajú, čas sa obnoví", map["gw1"]!!.single().dps == mapOf("1" to true, "2" to 5) && map["gw1"]!!.single().at == 200L)
    check("zápis: prázdne cid, cid = brána sa ignoruje", SeenCids.record(map, "gw1", "", mapOf("1" to 1), 1L) == map && SeenCids.record(map, "gw1", "gw1", mapOf("1" to 1), 1L) == map)
    for (i in 1..60) map = SeenCids.record(map, "gw1", "x$i", mapOf("1" to i), 1000L + i)
    check("zápis: najviac ${SeenCids.MAX} záznamov na bránu, najnovšie ostanú", map["gw1"]!!.size == SeenCids.MAX && map["gw1"]!!.any { it.cid == "x60" } && map["gw1"]!!.none { it.cid == "x1" })
    val back = SeenCids.parse(SeenCids.toJson(map))
    check("uloženie a načítanie (aj čísla a texty, zlé JSON → prázdne)", back == map && SeenCids.parse("{zle").isEmpty() && SeenCids.parse(null).isEmpty())

    // ---- senzor pohybu, ktorý pozná len brána (DP 101 = small_move)
    val local = DeviceAdd.localDevice("gw1", "a4c138bb2e63ac08", mapOf("101" to "small_move"), "Obývačka")
    check("senzor z brány: kategória pir, DP 101 = presence_state, miestnosť, brána a cid",
        local.category == "pir" && local.schema["101"]?.code == "presence_state" && local.schema["101"]?.range?.contains("small_move") == true &&
            local.group == "Obývačka" && local.isSub && local.gatewayId == "gw1" && local.cid == "a4c138bb2e63ac08" && local.name.startsWith("Senzor pohybu"))
    check("senzor z brány je senzor pohybu", Sensors.kind(local) == SensorKind.MOTION && Sensors.isSensor(local))
    val r1 = Sensors.read(local, mapOf("101" to "small_move"))!!
    check("stav: small_move = malý pohyb (poplach), none = bez pohybu, large_move, peaceful",
        r1.title == "Malý pohyb" && r1.alarm && Sensors.read(local, mapOf("101" to "none"))!!.let { it.title == "Bez pohybu" && !it.alarm } &&
            Sensors.read(local, mapOf("101" to "large_move"))!!.title == "Veľký pohyb" && Sensors.read(local, mapOf("101" to "peaceful"))!!.alarm)
    check("stav na dlaždici: text a súhrn", Sensors.tileText(r1) == "Malý pohyb" && Sensors.summary(r1).startsWith("Malý pohyb"))
    val pirLocal = DeviceAdd.localDevice("gw1", "c9", mapOf("1" to "pir"))
    check("senzor len s hodnotou pir: kód pir", pirLocal.schema["1"]?.code == "pir" && Sensors.read(pirLocal, mapOf("1" to "pir"))!!.title == "Pohyb")
    val other = DeviceAdd.localDevice("gw1", "c10", mapOf("1" to true, "2" to 40))
    check("iné zariadenie z brány: všeobecné, bez odhadu senzora", other.category.isEmpty() && other.schema.isEmpty() && other.name.startsWith("Neznáme zariadenie") && !Sensors.isSensor(other))
    check("odhad druhu pre zoznam", DeviceAdd.guessKind(mapOf("101" to "small_move")).contains("pohyb") && DeviceAdd.guessKind(mapOf("1" to true)) == "Zigbee zariadenie")
    // radar z cloudu: kód z popisu, hodnoty small_move / large_move / peaceful
    val cloudRadar = Device(name = "Radar", ip = "", devId = "r1", localKey = "", gatewayId = "gw1", cid = "n7", category = "hps",
        schema = mapOf("1" to DpSchema("presence_state", DpType.ENUM, range = listOf("none", "presence", "peaceful"), rawType = "enum")))
    check("radar z cloudu: peaceful = niekto je, none = nikto", Sensors.read(cloudRadar, mapOf("1" to "peaceful"))!!.alarm && !Sensors.read(cloudRadar, mapOf("1" to "none"))!!.alarm)
    val noCodeSensor = Device(name = "Pohyb", ip = "", devId = "r2", localKey = "", gatewayId = "gw1", cid = "n8", category = "pir")
    check("senzor pohybu bez popisu: DP sa nájde podľa hodnoty (101)", Sensors.read(noCodeSensor, mapOf("101" to "small_move"))!!.title == "Malý pohyb" && Sensors.read(noCodeSensor, mapOf("1" to "none"))!!.title == "Bez pohybu")
    check("Radar.isPresent pozná small_move, large_move, peaceful", listOf("small_move", "large_move", "peaceful").all { Radar.isPresent(it) == true } && Radar.isPresent("none") == false)
    check("scény: spúšťač prítomnosti má popis small_move", SceneDps.valueLabel("presence_state", "small_move") == "malý pohyb")

    // zariadenie pridané len podľa brány sa neponúka znova, keď ho neskôr pozná aj cloud
    val offered = DeviceAdd.newOnes(cloud, devices + local.copy(gatewayId = "gw1", cid = "n7"))
    check("po pridaní podľa cid sa to isté zariadenie z cloudu neponúka", offered.none { it.cid == "n7" } && offered.any { it.cid == "n8" })

    // ---- Domov: zariadenie v každej svojej miestnosti, ostatné podľa typu
    val groups = Groups.arrangeRooms(devices, Rooms.layout(both)) { emptyMap() }
    check("Domov: miestnosti v ich poradí, potom automatické skupiny pre zariadenia bez miestnosti",
        groups.map { it.first }.take(3) == listOf("Obývačka", "Kuchyňa", "Kúpeľňa") && groups.drop(3).all { it.first in Groups.AUTO })
    check("Domov: vypínač v Obývačke aj v Kuchyni (dvakrát), stmievač len v Obývačke",
        groups.count { g -> g.second.any { it.id == "s1" } } == 2 && groups.first { it.first == "Kuchyňa" }.second.map { it.id } == listOf("s1", "s3") &&
            groups.drop(3).none { g -> g.second.any { it.id == "s1" || it.id == "s2" } })
    check("Domov: prázdna miestnosť sa vynechá, bez miestností ako doteraz",
        Groups.arrangeRooms(devices, listOf("Prázdna" to emptySet())) { emptyMap() }.none { it.first == "Prázdna" } &&
            Groups.arrangeRooms(devices, emptyList()) { emptyMap() } == Groups.arrange(devices) { emptyMap() })

    // ---- uloženie a zlúčenie
    val saved = GatewayScenes.fromJson(GatewayScenes.toJson(both))
    check("JSON miestností nesie zariadenia (aj vo viacerých miestnostiach)", saved == both)
    val merged = GatewayScenes.merge(listOf(SceneRoom(id = "C1", name = "Obývačka", devices = listOf("gw1"))), listOf(SceneRoom(id = "B1", name = "obývačka", devices = listOf("gw2", "gw1")), SceneRoom(id = "B2", name = "Spálňa")))
    check("zlúčenie: rovnaký názov = rovnaká miestnosť (zariadenia sa spoja), nová sa pridá", merged.map { it.name } == listOf("Obývačka", "Spálňa") && merged[0].devices == listOf("gw1", "gw2") && merged[0].id == "C1")

    // ---- trvalé spojenie aj s bránou bez zariadení v appke, ak je v miestnosti
    val lonely = Device(id = "g2", name = "Brána 2", ip = "192.168.1.10", devId = "gw9", localKey = "0123456789abcdef", category = "wg2")
    check("trvalé spojenie: brána v miestnosti bez zariadení sa pripojí, bez miestnosti nie",
        Gateways.linkTargets(listOf(lonely)).isEmpty() && Gateways.linkTargets(listOf(lonely), setOf("gw9")).map { it.devId } == listOf("gw9"))

    println("RoomsTest: všetko OK")
}

