import org.json.JSONArray
import org.json.JSONObject
import sk.domov.ovladanie.*
import sk.domov.ovladanie.Calendar.RepeatKind as K
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

// 1.69.5: opakovanie udalostí – denne / týždenne (aj dni) / mesačne / ročne / každých N, „do“ dátumu; kompatibilita so staršími telefónmi.

fun check(name: String, cond: Boolean) {
    println((if (cond) "OK   " else "FAIL ") + name)
    if (!cond) throw RuntimeException("FAIL: $name")
}

fun d(s: String): LocalDate = LocalDate.parse(s)

fun rev(
    id: String = "r", start: String = "2026-12-02", rep: Repeat? = null, yearly: Boolean = false,
    offs: List<Int> = listOf(0), startMin: Int = -1, remindMin: Int = -1,
): EventItem {
    val s = d(start)
    return EventItem(id, "Kurz", false, s.year, s.monthValue, s.dayOfMonth, yearly, offs, startMin = startMin, endMin = -1, remindMin = remindMin, repeat = rep)
}

fun main() {
    val wed = d("2026-12-02") // streda
    val t8 = LocalTime.of(8, 0)

    // ---- výpočet: denne / každých N dní
    val daily = Repeat(RepeatUnit.DAY)
    check("denne: od začiatku každý deň", Recur.next(wed, daily, d("2026-12-01")) == wed && Recur.next(wed, daily, d("2026-12-10")) == d("2026-12-10"))
    check("denne: pred začiatkom nič", !Recur.occursOn(wed, daily, d("2026-12-01")) && Recur.occursOn(wed, daily, wed))
    val every3 = Repeat(RepeatUnit.DAY, every = 3)
    check("každé 3 dni", Recur.next(wed, every3, d("2026-12-03")) == d("2026-12-05") && Recur.occursOn(wed, every3, d("2026-12-08")) && !Recur.occursOn(wed, every3, d("2026-12-07")))
    check("každé 3 dni cez koniec roka", Recur.next(wed, every3, d("2026-12-30")) == d("2027-01-01") && Recur.occursOn(wed, every3, d("2027-01-01")))

    // ---- týždenne, dni v týždni, každé 2 týždne
    val weekly = Repeat(RepeatUnit.WEEK)
    check("týždenne: v deň začiatku (streda)", Recur.next(wed, weekly, d("2026-12-03")) == d("2026-12-09") && !Recur.occursOn(wed, weekly, d("2026-12-07")))
    val monWed = Repeat(RepeatUnit.WEEK, weekdays = listOf(1, 3))
    check("týždenne po + st: pondelok pred začiatkom nie, ďalší áno",
        !Recur.occursOn(wed, monWed, d("2026-11-30")) && Recur.next(wed, monWed, d("2026-12-03")) == d("2026-12-07") && Recur.occursOn(wed, monWed, d("2026-12-09")))
    val biweekly = Repeat(RepeatUnit.WEEK, every = 2)
    check("každé 2 týždne", Recur.next(wed, biweekly, d("2026-12-03")) == d("2026-12-16") && !Recur.occursOn(wed, biweekly, d("2026-12-09")) &&
        Recur.occursOn(wed, biweekly, d("2026-12-30")))
    val biMonFri = Repeat(RepeatUnit.WEEK, every = 2, weekdays = listOf(1, 5))
    check("každé 2 týždne v po a pi: týždeň začiatku pi, potom o 2 týždne po",
        Recur.next(wed, biMonFri, wed) == d("2026-12-04") && Recur.next(wed, biMonFri, d("2026-12-05")) == d("2026-12-14") &&
            !Recur.occursOn(wed, biMonFri, d("2026-12-07")))
    check("týždenne cez nový rok (týždeň 53/1)", Recur.next(d("2026-12-31"), weekly, d("2027-01-01")) == d("2027-01-07"))

    // ---- mesačne: koniec mesiaca
    val monthly = Repeat(RepeatUnit.MONTH)
    val jan31 = d("2027-01-31")
    check("mesačne 31.: február 28., marec zase 31., apríl 30.",
        Recur.next(jan31, monthly, d("2027-02-01")) == d("2027-02-28") && Recur.next(jan31, monthly, d("2027-03-01")) == d("2027-03-31") &&
            Recur.next(jan31, monthly, d("2027-04-01")) == d("2027-04-30"))
    check("mesačne 31.: priestupný február 29.", Recur.next(d("2027-12-31"), monthly, d("2028-02-01")) == d("2028-02-29"))
    check("mesačne 31.: 28. 2. je výskyt, 27. 2. nie", Recur.occursOn(jan31, monthly, d("2027-02-28")) && !Recur.occursOn(jan31, monthly, d("2027-02-27")))
    check("mesačne 15.: deň po výskyte → ďalší mesiac", Recur.next(d("2026-12-15"), monthly, d("2026-12-16")) == d("2027-01-15"))
    val quarterly = Repeat(RepeatUnit.MONTH, every = 3)
    check("každé 3 mesiace", Recur.next(d("2026-11-30"), quarterly, d("2026-12-01")) == d("2027-02-28") && Recur.next(d("2026-11-30"), quarterly, d("2027-03-01")) == d("2027-05-30"))

    // ---- ročne, 29. 2., každé 2 roky
    val yearly = Repeat(RepeatUnit.YEAR)
    val leap = d("2028-02-29")
    check("ročne 29. 2.: v nepriestupnom roku 28. 2.", Recur.next(leap, yearly, d("2028-03-01")) == d("2029-02-28") && Recur.next(leap, yearly, d("2031-03-01")) == d("2032-02-29"))
    val every2y = Repeat(RepeatUnit.YEAR, every = 2)
    check("každé 2 roky", Recur.next(d("2026-06-10"), every2y, d("2026-06-11")) == d("2028-06-10") && !Recur.occursOn(d("2026-06-10"), every2y, d("2027-06-10")))

    // ---- dátum „do“
    val until = Repeat(RepeatUnit.WEEK, until = d("2026-12-16"))
    check("do 16. 12.: posledný výskyt 16. 12., potom nič", Recur.next(wed, until, d("2026-12-10")) == d("2026-12-16") && Recur.next(wed, until, d("2026-12-17")) == null)
    check("do: výskyt po dátume nie je", !Recur.occursOn(wed, until, d("2026-12-23")))
    val e = rev(rep = until)
    check("udalosť s „do“ po skončení = ako prešlá jednorazová", Events.occurrence(e, d("2026-12-20")) == null && Events.groups(listOf(e), d("2026-12-20")).past.size == 1)

    // ---- Events nad pravidlom
    val wk = rev(rep = weekly)
    check("Events.occurrence / happensOn pre týždennú", Events.occurrence(wk, d("2026-12-03")) == d("2026-12-09") && Events.happensOn(wk, d("2026-12-23")) && !Events.happensOn(wk, d("2026-12-22")))
    check("výskyty v rozsahu", Events.occurrencesBetween(wk, d("2026-12-01"), d("2026-12-31")) == listOf("2026-12-02", "2026-12-09", "2026-12-16", "2026-12-23", "2026-12-30").map { d(it) })
    check("výskyty: jednorazová 1, ročná 1", Events.occurrencesBetween(rev(), d("2026-12-01"), d("2027-12-31")).size == 1 &&
        Events.occurrencesBetween(rev(yearly = true), d("2026-12-03"), d("2027-12-31")) == listOf(d("2027-12-02")))
    check("narodeniny pravidlo ignorujú (vždy každý rok)", Events.rule(wk.copy(birthday = true, yearly = true)) == null)
    check("kalendár: týždenná je v mriežke každú stredu", (0..27).map { d("2026-12-01").plusDays(it.toLong()) }.filter { day -> Calendar.onDay(listOf(wk), day, "me").isNotEmpty() } ==
        listOf("2026-12-02", "2026-12-09", "2026-12-16", "2026-12-23").map { d(it) })

    // ---- texty
    check("text: denne, každé 2 týždne (po, pi), každých 5 dní, mesačne do",
        Events.repeatText(daily) == "každý deň" && Events.repeatText(biMonFri) == "každé 2 týždne (po, pi)" && Events.repeatText(Repeat(RepeatUnit.DAY, 5)) == "každých 5 dní" &&
            Events.repeatText(Repeat(RepeatUnit.MONTH, until = d("2027-06-30"))) == "každý mesiac do 30. júna 2027" && Events.repeatText(every2y) == "každé 2 roky")
    check("text: týždenne v deň začiatku bez zoznamu dní", Events.repeatText(Repeat(RepeatUnit.WEEK, weekdays = listOf(3)), wed) == "každý týždeň")
    check("riadok v zozname: dátum bez roku + opakovanie", Events.dateLine(wk, d("2026-12-03")) == "streda 9. decembra · každý týždeň")
    check("riadok: stará ročná ako doteraz", Events.dateLine(rev(yearly = true).copy(year = 0), d("2026-12-03")).endsWith("· každý rok"))

    // ---- upozornenia
    val wkRem = rev(rep = weekly, offs = listOf(1, 0))
    val tue8 = LocalDateTime.of(2026, 12, 8, 9, 0)
    val due1 = Events.due(listOf(wkRem), emptySet(), tue8, t8)
    check("týždenná s „1 deň vopred“: v utorok príde na stredu", due1.size == 1 && due1[0].occurrence == d("2026-12-09") && due1[0].offset == 1)
    val fired = due1.flatMap { it.keys }.toSet()
    val wed8 = LocalDateTime.of(2026, 12, 9, 8, 30)
    val due2 = Events.due(listOf(wkRem), fired, wed8, t8)
    check("v stredu príde „v ten deň“ (nová kontrola, iný kľúč)", due2.size == 1 && due2[0].occurrence == d("2026-12-09") && due2[0].offset == 0)
    val all = fired + due2.flatMap { it.keys }
    check("ďalší týždeň znova (kľúč s dátumom výskytu)", Events.due(listOf(wkRem), all, LocalDateTime.of(2026, 12, 15, 8, 5), t8).single().occurrence == d("2026-12-16"))
    val dailyRem = rev(rep = daily, offs = listOf(1, 0))
    val dd = Events.due(listOf(dailyRem), emptySet(), LocalDateTime.of(2026, 12, 5, 8, 1), t8)
    check("denná s „1 deň vopred“: jedna notifikácia (dnes), vybaví aj zajtrajšie „vopred“",
        dd.size == 1 && dd[0].occurrence == d("2026-12-05") && dd[0].offset == 0 && dd[0].keys.any { it.endsWith("|1|2026-12-06") })
    val saved = Events.afterSave(emptySet(), dailyRem, LocalDateTime.of(2026, 12, 5, 9, 0), t8)
    check("po uložení: už prešlé upozornenia sa nepošlú", Events.due(listOf(dailyRem), saved, LocalDateTime.of(2026, 12, 5, 9, 1), t8).isEmpty())
    check("s „do“: po skončení nič", Events.due(listOf(rev(rep = until)), emptySet(), LocalDateTime.of(2026, 12, 20, 9, 0), t8).isEmpty())

    // časované: nasledujúci výskyt, DST (29. 3. 2026 a 25. 10. 2026 v Európe)
    val timedWk = rev(start = "2026-03-22", rep = weekly, startMin = 9 * 60, remindMin = 60) // nedeľa 9:00, pripomenúť o 8:00
    val after = LocalDateTime.of(2026, 3, 22, 8, 30)
    check("časovaná týždenná: po dnešnej pripomienke ďalšia o týždeň (deň zmeny času) 8:00",
        Calendar.nextTimedAt(timedWk, after) == LocalDateTime.of(2026, 3, 29, 8, 0))
    val zone = ZoneId.of("Europe/Bratislava")
    check("DST: 8:00 miestneho času v deň zmeny = 6:00 UTC (letný čas)", Calendar.nextTimedAt(timedWk, after)!!.atZone(zone).toInstant().toString() == "2026-03-29T06:00:00Z")
    check("DST jeseň: 25. 10. 8:00 = 7:00 UTC", Calendar.nextTimedAt(timedWk, LocalDateTime.of(2026, 10, 18, 9, 0))!!.atZone(zone).toInstant().toString() == "2026-10-25T07:00:00Z")
    val dailyDayBefore = rev(rep = daily, startMin = 18 * 60, remindMin = 1440)
    check("denná časovaná „1 deň vopred“: dnes 18:00 pripomína zajtrajší výskyt",
        Calendar.dueTimed(listOf(dailyDayBefore), LocalDateTime.of(2026, 12, 5, 18, 1), emptySet()).any { it.occurrence == d("2026-12-06") } &&
            Calendar.nextTimedAt(dailyDayBefore, LocalDateTime.of(2026, 12, 5, 18, 1)) == LocalDateTime.of(2026, 12, 6, 18, 0))
    check("budík: najbližší z časovaných opakovaných", Calendar.nextAlarm(listOf(timedWk), after, t8) == LocalDateTime.of(2026, 3, 23, 8, 0) &&
        Calendar.nextTimed(listOf(timedWk), after) == LocalDateTime.of(2026, 3, 29, 8, 0))
    check("jednorazová časovaná po termíne → nič", Calendar.nextTimedAt(rev(startMin = 600, remindMin = 0), LocalDateTime.of(2026, 12, 3, 0, 0)) == null)

    // ranný prehľad: dnes aj „vopred“ ďalšieho výskytu
    val brief = MorningBrief.eventLines(listOf(rev(rep = Repeat(RepeatUnit.DAY, every = 2), offs = listOf(1, 0))), d("2026-12-04"))
    check("ranný prehľad: každý 2. deň – dnes výskyt, vopred nič (zajtra nie je)", brief.size == 1 && brief[0].startsWith("Dnes"))
    val brief2 = MorningBrief.eventLines(listOf(rev(rep = daily, offs = listOf(1, 0))), d("2026-12-04"))
    check("ranný prehľad: denná – Dnes aj Zajtra", brief2.size == 2 && brief2[0].startsWith("Dnes") && brief2[1].startsWith("Zajtra"))

    // ---- uloženie: nové pole, staré dáta, starší telefón
    val full = rev(rep = Repeat(RepeatUnit.WEEK, every = 2, weekdays = listOf(1, 5), until = d("2027-03-01")))
    val json = Events.toJson(listOf(full))
    check("tam a späť", Events.fromJson(json).single() == full)
    val o = JSONArray(json).getJSONObject(0)
    check("JSON: staré polia ostávajú (r=false, y=rok začiatku), nové rp", !o.getBoolean("r") && o.getInt("y") == 2026 && o.getJSONObject("rp").let { rp ->
        rp.getString("u") == "w" && rp.getInt("n") == 2 && rp.getJSONArray("wd").toString() == "[1,5]" && rp.getString("to") == "2027-03-01" && rp.length() == 4
    })
    check("JSON: denné bez n a wd", JSONArray(Events.toJson(listOf(rev(rep = daily)))).getJSONObject(0).getJSONObject("rp").toString() == """{"u":"d"}""")
    check("bez opakovania sa rp nezapíše (výstup ako 1.69.4)", !JSONArray(Events.toJson(listOf(rev(yearly = true)))).getJSONObject(0).has("rp"))
    val old = """[{"i":"a","n":"Výročie","b":false,"y":0,"m":6,"d":10,"r":true,"o":[7,0]},{"i":"b","n":"Zubár","b":false,"y":2026,"m":12,"d":24,"r":false,"o":[1]}]"""
    val oldList = Events.fromJson(old)
    check("staré dáta bez rp: ročná a jednorazová ako doteraz", oldList.all { it.repeat == null } && Events.occurrence(oldList[0], d("2026-12-03")) == d("2027-06-10") &&
        Events.occurrence(oldList[1], d("2026-12-03")) == d("2026-12-24"))
    check("neznáma jednotka / poškodené rp → bez opakovania", Events.fromJson("""[{"i":"a","n":"X","y":2026,"m":12,"d":2,"r":false,"o":[0],"rp":{"u":"q"}}]""").single().repeat == null &&
        Events.fromJson("""[{"i":"a","n":"X","y":2026,"m":12,"d":2,"r":false,"o":[0],"rp":"zlé"}]""").single().repeat == null)
    check("rp: n mimo rozsahu a zlé dni sa opravia", Events.fromJson("""[{"i":"a","n":"X","y":2026,"m":12,"d":2,"r":false,"o":[0],"rp":{"u":"w","n":500,"wd":[9,3,3,1],"to":"x"}}]""").single().repeat ==
        Repeat(RepeatUnit.WEEK, 99, listOf(1, 3), null))
    // starší telefón: rovnaké čítanie bez rp
    val asOld = JSONArray(json).getJSONObject(0).apply { remove("rp") }
    val oldView = Events.fromJson(JSONArray().put(asOld).toString()).single()
    check("starší telefón (bez rp): týždenná = jednorazová v deň začiatku", !oldView.yearly && Events.occurrence(oldView, d("2026-12-01")) == wed && Events.occurrence(oldView, d("2026-12-03")) == null)
    val y2 = rev(start = "2026-06-10", rep = every2y, yearly = true)
    val y2old = Events.fromJson(JSONArray().put(JSONArray(Events.toJson(listOf(y2))).getJSONObject(0).apply { remove("rp") }).toString()).single()
    check("starší telefón: každé 2 roky = každý rok (r=true)", y2old.yearly && Events.occurrence(y2old, d("2026-06-11")) == d("2027-06-10"))
    check("narodeniny s rp sa načítajú bez rp", Events.fromJson("""[{"i":"a","n":"Mama","b":true,"y":1960,"m":3,"d":1,"r":true,"o":[0],"rp":{"u":"w"}}]""").single().repeat == null)

    // ---- formulár
    fun draft(f: Calendar.RepeatForm?, date: LocalDate = wed) = Calendar.EventDraft(name = "Kurz", date = date, repeat = f)
    fun built(f: Calendar.RepeatForm?, date: LocalDate = wed) = Calendar.buildEvent(draft(f, date), "me", emptyList(), 1L, "x")
    check("formulár Nie = jednorazová", built(Calendar.RepeatForm()).let { it.repeat == null && !it.yearly && it.year == 2026 })
    check("formulár Ročne bez „do“ = staré „každý rok“ (y=0, bez rp)", built(Calendar.RepeatForm(Calendar.RepeatKind.YEAR)).let { it.repeat == null && it.yearly && it.year == 0 })
    check("formulár Ročne s „do“ = r=true + rp", built(Calendar.RepeatForm(Calendar.RepeatKind.YEAR, until = d("2030-01-01"))).let { it.yearly && it.repeat?.unit == RepeatUnit.YEAR && it.year == 2026 })
    check("formulár Týždenne", built(Calendar.RepeatForm(Calendar.RepeatKind.WEEK)).repeat == Repeat(RepeatUnit.WEEK))
    check("formulár Týždenne len v pondelok, začiatok streda → začiatok najbližší pondelok",
        built(Calendar.RepeatForm(Calendar.RepeatKind.WEEK, weekdays = listOf(1))).let { it.day == 7 && it.repeat == Repeat(RepeatUnit.WEEK, weekdays = listOf(1)) })
    check("formulár Vlastné: každé 2 týždne", built(Calendar.RepeatForm(Calendar.RepeatKind.CUSTOM, 2, RepeatUnit.WEEK)).repeat == Repeat(RepeatUnit.WEEK, 2))
    check("formulár Vlastné: každé 3 roky → aj yearly", built(Calendar.RepeatForm(Calendar.RepeatKind.CUSTOM, 3, RepeatUnit.YEAR)).let { it.yearly && it.repeat == Repeat(RepeatUnit.YEAR, 3) })
    check("formulár: „do“ pred začiatkom = začiatok", built(Calendar.RepeatForm(Calendar.RepeatKind.DAY, until = d("2026-11-01"))).repeat?.until == wed)
    check("formulár: narodeniny opakovanie ignorujú", Calendar.buildEvent(draft(Calendar.RepeatForm(Calendar.RepeatKind.WEEK)).copy(birthday = true), "me", emptyList(), 1L, "x").let { it.repeat == null && it.yearly })
    check("starý formulár (repeat = null) ako doteraz", Calendar.buildEvent(draft(null).copy(yearly = true), "me", emptyList(), 1L, "x").let { it.yearly && it.repeat == null && it.year == 0 })
    check("späť do formulára", Calendar.repeatForm(built(Calendar.RepeatForm(Calendar.RepeatKind.CUSTOM, 2, RepeatUnit.WEEK, listOf(1, 5), d("2027-03-01")))) ==
        Calendar.RepeatForm(Calendar.RepeatKind.CUSTOM, 2, RepeatUnit.WEEK, listOf(1, 5), d("2027-03-01")) &&
        Calendar.repeatForm(rev(yearly = true)).kind == Calendar.RepeatKind.YEAR && Calendar.repeatForm(rev()).kind == Calendar.RepeatKind.NONE &&
        Calendar.repeatForm(rev(rep = monthly)).kind == Calendar.RepeatKind.MONTH)
    check("jednotky: 1 týždeň, 2 týždne, 5 týždňov, 3 mesiace", Calendar.unitWord(RepeatUnit.WEEK, 1) == "týždeň" && Calendar.unitWord(RepeatUnit.WEEK, 2) == "týždne" &&
        Calendar.unitWord(RepeatUnit.WEEK, 5) == "týždňov" && Calendar.unitWord(RepeatUnit.MONTH, 3) == "mesiace")
    // M1: editor sa ukladá cez JSON (Saveables.event) – opakovanie sa musí vrátiť
    check("rozpracovaná udalosť (Saveable JSON) s opakovaním", Events.fromJson(Events.toJson(listOf(full))).firstOrNull() == full)


    // ---- 1.69.6: zjednodušený formulár (rovnaké pravidlo rp ako 1.69.5)
    val tue = d("2026-12-01") // utorok
    check("voľby Opakovať", K.values().map { it.label } == listOf("Nie", "Každý deň", "Každý týždeň", "Každý mesiac", "Každý rok", "Každých N dní"))
    check("Každých N: predvolene dni", Calendar.RepeatForm(K.CUSTOM).unit == RepeatUnit.DAY && Calendar.repeatFrom(Calendar.RepeatForm(K.CUSTOM, 3), tue) == Repeat(RepeatUnit.DAY, 3))
    check("jednoduché voľby → pravidlo", Calendar.repeatFrom(Calendar.RepeatForm(K.DAY), tue) == Repeat(RepeatUnit.DAY) &&
        Calendar.repeatFrom(Calendar.RepeatForm(K.WEEK), tue) == Repeat(RepeatUnit.WEEK) && Calendar.repeatFrom(Calendar.RepeatForm(K.MONTH), tue) == Repeat(RepeatUnit.MONTH) &&
        Calendar.repeatFrom(Calendar.RepeatForm(K.YEAR), tue) == null && Calendar.repeatFrom(Calendar.RepeatForm(K.NONE), tue) == null)
    check("Každý týždeň = v deň „Od“ (bez zoznamu dní)", built(Calendar.RepeatForm(K.WEEK), tue).let { it.repeat == Repeat(RepeatUnit.WEEK) && it.day == 1 && it.month == 12 } &&
        Recur.next(tue, Repeat(RepeatUnit.WEEK), d("2026-12-02")) == d("2026-12-08"))
    check("pravidlo → jednoduchá voľba", Calendar.repeatForm(rev(rep = Repeat(RepeatUnit.DAY))).kind == K.DAY && Calendar.repeatForm(rev(rep = Repeat(RepeatUnit.WEEK))).kind == K.WEEK &&
        Calendar.repeatForm(rev(rep = Repeat(RepeatUnit.DAY, 3))).let { it.kind == K.CUSTOM && it.every == 3 && it.unit == RepeatUnit.DAY })
    check("text voľby: Každé 3 dni / Každých 5 týždňov / jednoduché", Calendar.repeatOptionLabel(K.CUSTOM, 3, RepeatUnit.DAY) == "Každé 3 dni" &&
        Calendar.repeatOptionLabel(K.CUSTOM, 5, RepeatUnit.WEEK) == "Každých 5 týždňov" && Calendar.repeatOptionLabel(K.WEEK, 2, RepeatUnit.DAY) == "Každý týždeň")
    // Ďalšie možnosti: zatvorené pri jednoduchých, otvorené pri udalostiach z 1.69.5, ktoré ich používajú
    check("Ďalšie možnosti zatvorené: nová, Nie, Každý týždeň, Každé 3 dni, starý každý rok",
        !Calendar.repeatAdvanced(Calendar.repeatForm(null)) && !Calendar.repeatAdvanced(Calendar.repeatForm(rev())) &&
            !Calendar.repeatAdvanced(Calendar.repeatForm(rev(rep = Repeat(RepeatUnit.WEEK)))) && !Calendar.repeatAdvanced(Calendar.repeatForm(rev(rep = Repeat(RepeatUnit.DAY, 3)))) &&
            !Calendar.repeatAdvanced(Calendar.repeatForm(rev(yearly = true))))
    check("Ďalšie možnosti otvorené: dni v týždni, dátum do, každé 2 týždne, každé 2 roky (1.69.5)",
        Calendar.repeatAdvanced(Calendar.repeatForm(full)) && Calendar.repeatAdvanced(Calendar.repeatForm(rev(rep = Repeat(RepeatUnit.WEEK, weekdays = listOf(1, 3))))) &&
            Calendar.repeatAdvanced(Calendar.repeatForm(rev(rep = Repeat(RepeatUnit.DAY, until = d("2027-01-01"))))) &&
            Calendar.repeatAdvanced(Calendar.repeatForm(rev(rep = Repeat(RepeatUnit.WEEK, 2))))
            && Calendar.repeatAdvanced(Calendar.repeatForm(rev(rep = Repeat(RepeatUnit.YEAR, 2), yearly = true))))
    check("udalosť z 1.69.5 sa otvorí a uloží bez zmeny pravidla", built(Calendar.repeatForm(full), wed).repeat == full.repeat &&
        built(Calendar.repeatForm(rev(rep = Repeat(RepeatUnit.MONTH, until = d("2027-06-30")))), wed).repeat == Repeat(RepeatUnit.MONTH, until = d("2027-06-30")))
    // súhrn
    check("súhrn: Pripomenie každý utorok od 1. 12. 2026", Calendar.repeatSummary(Calendar.RepeatForm(K.WEEK), tue, true) == "Pripomenie každý utorok od 1. 12. 2026")
    check("súhrn: každú stredu (rod), bez pripomienky v ten deň „Opakuje sa“", Calendar.repeatSummary(Calendar.RepeatForm(K.WEEK), wed, false) == "Opakuje sa každú stredu od 2. 12. 2026")
    check("súhrn: denne, každé 3 dni, viac dní, do", Calendar.repeatSummary(Calendar.RepeatForm(K.DAY), tue, true) == "Pripomenie každý deň od 1. 12. 2026" &&
        Calendar.repeatSummary(Calendar.RepeatForm(K.CUSTOM, 3), tue, true) == "Pripomenie každé 3 dni od 1. 12. 2026" &&
        Calendar.repeatSummary(Calendar.RepeatForm(K.WEEK, weekdays = listOf(5, 1, 3)), tue, true) == "Pripomenie každý pondelok, stredu a piatok od 2. 12. 2026" &&
        Calendar.repeatSummary(Calendar.RepeatForm(K.CUSTOM, 2, RepeatUnit.WEEK, until = d("2027-03-01")), tue, true) == "Pripomenie každé 2 týždne v utorok od 1. 12. 2026 do 1. 3. 2027")
    check("súhrn: mesačne 31. a ročne", Calendar.repeatSummary(Calendar.RepeatForm(K.MONTH), d("2027-01-31"), true) == "Pripomenie každý mesiac 31. dňa (v kratšom mesiaci posledný deň) od 31. 1. 2027" &&
        Calendar.repeatSummary(Calendar.RepeatForm(K.YEAR), tue, true) == "Pripomenie každý rok 1. decembra" && Calendar.repeatSummary(Calendar.RepeatForm(K.NONE), tue, true) == null)
    check("pripomienka pri opakovaní", Calendar.remindTitle(true) == "Pripomienka (pri každom opakovaní)" && Calendar.remindTitle(false) == "Pripomienka" &&
        Calendar.offsetChip(0) == "V ten deň" && Calendar.offsetChip(1) == "1 deň vopred" && Calendar.offsetChip(7) == "1 týždeň vopred" && Calendar.offsetChip(3) == "3 dni vopred")

    println("RecurrenceTest OK")
}
