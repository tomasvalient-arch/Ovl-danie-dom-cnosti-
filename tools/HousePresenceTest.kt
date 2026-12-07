import org.json.JSONObject
import sk.domov.ovladanie.*
import java.time.ZoneId

// „Doma / nie doma“ cez internet (1.69.14): správa, staršie verzie, zlúčenie s UDP, odchod, texty, opakovanie.

fun check(name: String, cond: Boolean) {
    println((if (cond) "OK   " else "FAIL ") + name)
    if (!cond) throw RuntimeException("FAIL: $name")
}

fun main() {
    val utc = ZoneId.of("UTC")
    val min = 60_000L
    val t0 = 1_764_842_400_000L // 2025-12-04 10:00 UTC
    val me = "aaaaaa111111"
    val jana = "bbbbbb222222"
    val window = 10 * min

    // --- správa
    val plain = HousePresence.envelope(jana, "Jana", true, t0)
    val env = JSONObject(plain)
    check("obálka: typ here, verzia 1, odosielateľ", env.getInt("v") == 1 && env.getString("t") == "here" && env.getString("f") == jana)
    val p = HousePresence.parse(env, me, t0 + min)
    check("parse: meno, doma, čas", p != null && p.name == "Jana" && p.home && p.sentAt == t0 && p.gotAt == t0 + min)
    check("parse: vlastná správa sa ignoruje", HousePresence.parse(env, jana, t0) == null)
    check("parse: z budúcnosti sa zahodí", HousePresence.parse(env, me, t0 - 11 * min) == null)
    check("parse: staršia ako 12 h sa zahodí", HousePresence.parse(env, me, t0 + HousePresence.MAX_AGE_MS + 1) == null)
    check("parse: iný typ obálky", HousePresence.parse(JSONObject(plain.replace("\"here\"", "\"items\"")), me, t0) == null)
    check("parse: záznam za iný telefón ako odosielateľ", HousePresence.parse(JSONObject(HousePresence.envelope(jana, "Jana", true, t0)).put("f", "cccccc333333"), me, t0) == null)
    check("parse: bez h", HousePresence.parse(JSONObject(plain.replace(",\"h\":true", "").replace("\"h\":true,", "")), me, t0) == null)
    check("parse: poškodené", HousePresence.parse(JSONObject("{\"v\":1,\"t\":\"here\",\"f\":\"$jana\",\"i\":[1]}"), me, t0) == null)
    check("parse: dlhé meno sa skráti, prázdne = id", HousePresence.parse(JSONObject(HousePresence.envelope(jana, " ", false, t0)), me, t0)?.name == jana)
    check("správa je malá (pod limit ntfy)", plain.toByteArray().size < 400)

    // --- staršie verzie: obálka „here“ nie je items/want; druh presence nie je v KINDS → preskočí sa
    check("staršie verzie: typ nie je items ani want", env.getString("t") != HouseSync.TYPE_ITEMS && env.getString("t") != HouseSync.TYPE_WANT)
    check("staršie verzie: parseEnvelope ju prijme (v=1), ale nič nespraví", HouseSync.parseEnvelope(plain) != null)
    check("staršie verzie: druh presence nie je v KINDS", HousePresence.KIND !in HouseSync.KINDS)
    val (map, changed) = HouseSync.applyIncoming(emptyMap(), HouseSync.envelopeItems(env))
    check("staršie verzie: applyIncoming záznam presence preskočí", map.isEmpty() && changed.isEmpty())
    val (_, whole) = HouseSync.reassemble(JSONObject(), HouseSync.envelopeItems(env), t0)
    check("staršie verzie: reassemble ho len prepustí (potom ho preskočí applyIncoming)", whole.size == 1)
    val aes = HouseSync.aesKey(HouseholdCrypto.newKey())
    check("šifrovanie ako ostatné správy (tam a späť)", HouseSync.decryptText(HouseSync.encryptText(plain, aes), aes) == plain)

    // --- prijatie a opakovanie
    val a1 = NetPresence(jana, "Jana", true, t0, t0)
    val r1 = HousePresence.receive(emptyList(), a1)
    check("prvá správa sa uloží, predchádzajúca null", r1 != null && r1.first == listOf(a1) && r1.second == null)
    check("rovnaká / staršia správa sa ignoruje", HousePresence.receive(listOf(a1), a1) == null && HousePresence.receive(listOf(a1), a1.copy(sentAt = t0 - 1)) == null)
    val a2 = a1.copy(sentAt = t0 + 30 * min)
    check("novšia nahradí", HousePresence.receive(listOf(a1), a2)?.first == listOf(a2))
    check("denník: prvé „doma“ sa zapíše", HousePresence.changeText(null, a1, t0, utc) == "Jana je doma (správa cez internet o 10:00).")
    check("denník: opakované „doma“ nič", HousePresence.changeText(a1, a2, t0, utc) == null)
    check("denník: zmena na preč", HousePresence.changeText(a2, a2.copy(home = false, sentAt = t0 + 40 * min), t0, utc) == "Jana už nie je doma (správa cez internet o 10:40).")
    check("JSON tam a späť", HousePresence.fromJson(HousePresence.toJson(listOf(a1, a2.copy(id = "x")))) == listOf(a1, a2.copy(id = "x")))
    check("poškodený JSON → prázdne", HousePresence.fromJson("{x").isEmpty() && HousePresence.fromJson(null).isEmpty())

    // --- posielanie
    check("posielať: prvýkrát", HousePresence.shouldPublish(true, null, 0L, t0))
    check("posielať: zmena", HousePresence.shouldPublish(false, true, t0, t0 + 1))
    check("posielať: doma pred chvíľou nie", !HousePresence.shouldPublish(true, true, t0, t0 + 5 * min))
    check("posielať: doma po 30 min áno", HousePresence.shouldPublish(true, true, t0, t0 + 30 * min))
    check("posielať: „nie doma“ sa neopakuje", !HousePresence.shouldPublish(false, false, t0, t0 + 5 * 60 * min))
    check("posielať: hodiny posunuté dozadu → áno", HousePresence.shouldPublish(true, true, t0, t0 - min))

    // --- stav člena (Kto je doma)
    val janaUdp = Member(jana, "Jana", t0 - 2 * min, t0 - 2 * min)
    fun st(m: Member?, n: NetPresence?, now: Long, selfHome: Boolean) =
        HousePresence.statuses(listOfNotNull(m), listOfNotNull(n), me, now, window, selfHome).single()
    check("UDP v okne = doma (ako doteraz)", st(janaUdp, null, t0, true).where == Whereabouts.HOME)
    check("Tomáš mimo domu, Jana doma cez internet pred 20 min = doma", st(null, a1, t0 + 20 * min, false).let { it.where == Whereabouts.HOME && it.viaNet && it.name == "Jana" })
    check("UDP staré, internet „doma“ čerstvý = doma", st(janaUdp.copy(lastSeen = t0 - 60 * min), a1, t0 + 30 * min, false).where == Whereabouts.HOME)
    check("internet „doma“ starší ako 75 min = nevieme (naposledy doma)", st(null, a1, t0 + 80 * min, false).let { it.where == Whereabouts.UNKNOWN && it.lastHome })
    check("internet „nie doma“ = preč", st(null, a1.copy(home = false), t0 + 60 * min, false).where == Whereabouts.AWAY)
    check("novšie „nie doma“ prebije UDP v okne", st(janaUdp, a1.copy(home = false, sentAt = t0), t0 + min, true).where == Whereabouts.AWAY)
    check("staršie „nie doma“ neprebije novší UDP", st(janaUdp.copy(lastSeen = t0 + 5 * min), a1.copy(home = false), t0 + 6 * min, true).where == Whereabouts.HOME)
    check("bez správy, ja doma (UDP by ju počul) = preč", st(janaUdp.copy(lastSeen = t0 - 60 * min), null, t0, true).where == Whereabouts.AWAY)
    check("bez správy, ja mimo domu = nevieme", st(janaUdp.copy(lastSeen = t0 - 60 * min), null, t0, false).where == Whereabouts.UNKNOWN)
    check("správa staršia ako 12 h = nevieme", st(null, a1, t0 + 13 * 60 * min, false).where == Whereabouts.UNKNOWN)
    check("vlastné id sa v zozname neukáže", HousePresence.statuses(listOf(janaUdp.copy(id = me)), listOf(a1.copy(id = me)), me, t0, window, true).isEmpty())
    check("člen len z internetu aj len z UDP v jednom zozname", HousePresence.statuses(listOf(janaUdp), listOf(a1.copy(id = "cccccc", name = "Peter")), me, t0, window, true).map { it.name } == listOf("Jana", "Peter"))

    // pilulka a riadky
    check("pilulka: doma cez internet pred chvíľou = meno", HousePresence.chipNames(listOf(st(null, a1, t0 + 5 * min, false)), t0 + 5 * min, utc) == listOf("Jana"))
    check("pilulka: doma cez internet pred 40 min = meno s časom", HousePresence.chipNames(listOf(st(null, a1, t0 + 40 * min, false)), t0 + 40 * min, utc) == listOf("Jana (10:00)"))
    check("pilulka: stará správa „doma“ = s otáznikom", HousePresence.chipNames(listOf(st(null, a1, t0 + 3 * 60 * min, false)), t0 + 3 * 60 * min, utc) == listOf("Jana? (naposledy doma 10:00)"))
    check("pilulka: preč = nič", HousePresence.chipNames(listOf(st(null, a1.copy(home = false), t0, false)), t0, utc).isEmpty())
    check("riadok: Doma / Mimo domu / Asi doma? / Nevie sa", HousePresence.rowStatus(st(null, a1, t0, false)) == "Doma" &&
        HousePresence.rowStatus(st(null, a1.copy(home = false), t0, false)) == "Mimo domu" &&
        HousePresence.rowStatus(st(null, a1, t0 + 3 * 60 * min, false)) == "Asi doma?" &&
        HousePresence.rowStatus(MemberStatus(jana, "Jana", Whereabouts.UNKNOWN, 0L, false, false)) == "Nevie sa")

    // --- odchod
    val leftAt = t0
    val now = t0 + 5 * min
    val udpOnly = HousePresence.departure(listOf(janaUdp), emptyList(), me, leftAt, window, now)
    check("odchod: UDP pred odpojením = ostáva doma (doterajšie pravidlo)", udpOnly.stay.map { it.name } == listOf("Jana") && !udpOnly.stay[0].viaNet)
    check("odchod: stayText ako doteraz pre UDP", HousePresence.stayText(udpOnly.stay, now, utc) == "Doma je ešte Jana")
    check("odchod: stayText = HouseDecision.stayText pre UDP", HousePresence.stayText(udpOnly.stay, now, utc) == HouseDecision.stayText(listOf(janaUdp)))
    val viaNet = HousePresence.departure(listOf(janaUdp.copy(lastSeen = t0 - 3 * 60 * min)), listOf(a1.copy(sentAt = t0 - 20 * min)), me, leftAt, window, now)
    check("odchod: UDP neprišlo, ale internet „doma“ pred 25 min = nezhasínať", viaNet.stay.size == 1)
    check("odchod: text s časom správy", HousePresence.stayText(viaNet.stay, now, utc) == "Doma je ešte Jana (správa cez internet o 9:40)")
    val unknown = HousePresence.departure(listOf(janaUdp.copy(lastSeen = t0 - 3 * 60 * min)), emptyList(), me, leftAt, window, now)
    check("odchod: bez čerstvej správy = nevieme (nie „nikto doma“)", unknown.stay.isEmpty() && unknown.unknown.size == 1)
    check("odchod: doplnok netvrdí, že doma nikto nie je", HousePresence.departNote(unknown, now, utc) == "Či je doma Jana, neviem (naposledy doma o 7:00).")
    val away = HousePresence.departure(listOf(janaUdp.copy(lastSeen = t0 - 3 * 60 * min)), listOf(a1.copy(home = false, sentAt = t0 - 30 * min)), me, leftAt, window, now)
    check("odchod: „nie doma“ cez internet = preč", away.away.size == 1 && HousePresence.departNote(away, now, utc) == "Jana nie je doma (správa o 9:30).")
    check("odchod: bez ďalších členov žiadny doplnok", HousePresence.departNote(HousePresence.departure(emptyList(), emptyList(), me, leftAt, window, now), now, utc) == null)
    val two = HousePresence.departure(listOf(janaUdp, Member("dddddd", "Peter", t0 - 2 * min)), emptyList(), me, leftAt, window, now)
    check("odchod: dvaja doma", HousePresence.stayText(two.stay, now, utc) == "Doma sú ešte Jana, Peter")
    check("odchod: doma ešte nie je nikto, kto poslal „nie doma“ neskôr ako UDP", HousePresence.departure(listOf(janaUdp), listOf(a1.copy(home = false, sentAt = t0 + 2 * min)), me, leftAt, window, now).stay.isEmpty())
    check("čas iný deň = s dátumom", HousePresence.clock(t0 - 24 * 60 * min, t0, utc) == "3.12. 10:00")

    // --- 1.69.15: tento telefón je 12 h a viac mimo domu = stav ostatných sa neukazuje (len zobrazenie)
    val h12 = 12 * 60 * min
    val awaySince = t0
    check("skrytie: 12 h = pevná konštanta", HousePresence.HIDE_AFTER_AWAY_MS == h12)
    check("skrytie: mimo domu presne 12 h = skryté", HousePresence.othersHidden(true, PresenceState.AWAY, awaySince, awaySince + h12))
    check("skrytie: mimo domu 13 h = skryté", HousePresence.othersHidden(true, PresenceState.AWAY, awaySince, awaySince + 13 * 60 * min))
    check("skrytie: mimo domu o minútu menej ako 12 h = vidno (ako 1.69.14)", !HousePresence.othersHidden(true, PresenceState.AWAY, awaySince, awaySince + h12 - 1))
    check("skrytie: mimo domu 2 h = vidno", !HousePresence.othersHidden(true, PresenceState.AWAY, awaySince, awaySince + 2 * 60 * min))
    check("skrytie: LEAVING (výpadok WiFi) sa nepočíta ani po 20 h", !HousePresence.othersHidden(true, PresenceState.LEAVING, awaySince, awaySince + 20 * 60 * min))
    check("skrytie: UNKNOWN neskrýva", !HousePresence.othersHidden(true, PresenceState.UNKNOWN, awaySince, awaySince + 20 * 60 * min))
    check("skrytie: UNKNOWN bez času neskrýva", !HousePresence.othersHidden(true, PresenceState.UNKNOWN, 0L, awaySince + 20 * 60 * min))
    check("skrytie: doma = vidno (po návrate sa ukáže znova)", !HousePresence.othersHidden(true, PresenceState.HOME, awaySince, awaySince + 20 * 60 * min))
    check("skrytie: AWAY bez času (0) neskrýva", !HousePresence.othersHidden(true, PresenceState.AWAY, 0L, awaySince + 20 * 60 * min))
    check("skrytie: hodiny telefónu dozadu neskrývajú", !HousePresence.othersHidden(true, PresenceState.AWAY, awaySince, awaySince - 5 * 60 * min))
    check("skrytie: automatika vypnutá / bez domácej WiFi neskrýva (stav sa nesleduje)", !HousePresence.othersHidden(false, PresenceState.AWAY, awaySince, awaySince + 20 * 60 * min))
    // riadky v histórii, ktoré hovoria o ostatných (na skrytie)
    check("história: zápis o príchode cez internet", HousePresence.isOthersLine(HousePresence.changeText(null, a1, t0, utc)!!))
    check("história: zápis o odchode cez internet", HousePresence.isOthersLine(HousePresence.changeText(a1, a1.copy(home = false, sentAt = t0 + 5 * min), t0, utc)!!))
    check("história: zápis s menom s medzerou", HousePresence.isOthersLine(HousePresence.changeText(null, a1.copy(name = "Jana Nováková"), t0, utc)!!))
    check("história: odchod – Doma je ešte (UDP)", HousePresence.isOthersLine(HousePresence.stayText(udpOnly.stay, now, utc) + " – nezhasínam."))
    check("história: odchod – Doma je ešte (internet)", HousePresence.isOthersLine(HousePresence.stayText(viaNet.stay, now, utc) + " – nezhasínam."))
    check("história: odchod – Doma sú ešte dvaja", HousePresence.isOthersLine(HousePresence.stayText(two.stay, now, utc) + " – nezhasínam."))
    check("história: príchod – doma už je Jana", HousePresence.isOthersLine("Príchod domov – doma už je Jana, nič nezapínam."))
    check("história: príchod – doma už sú dvaja", HousePresence.isOthersLine("Príchod domov – doma už sú Jana, Peter, nič nezapínam."))
    check("história: vlastné riadky ostávajú (odchod)", !HousePresence.isOthersLine("Odišiel si – zhaslo 2 svetlá: Lampa, LED pás."))
    check("história: vlastné riadky ostávajú (príchod)", !HousePresence.isOthersLine("Príchod domov – zapnuté: Lampa."))
    check("história: vlastné riadky ostávajú (fritéza)", !HousePresence.isOthersLine("Fritéza: fritéza varí, kým nie si doma – upozornenie."))
    check("história: vlastné riadky ostávajú (WiFi)", !HousePresence.isOthersLine("Domáca WiFi nastavená: Doma."))
    check("história: doplnok o ostatných nie je samostatný riadok", !HousePresence.isOthersLine(HousePresence.departNote(unknown, now, utc)!!))
}
