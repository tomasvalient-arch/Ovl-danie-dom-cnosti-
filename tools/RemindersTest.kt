import sk.domov.ovladanie.*
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

// Pripomienky (1.74.0, model „Pre koho“ od 1.75.0): sekcie Moje úlohy / Zadané pre … / Hotové z pohľadu oboch telefónov,
// kto dostane aké upozornenie pri každej voľbe, kto smie odškrtnúť a odstrániť, prechod z 1.74.0 (aj opakovaný,
// bez duplikátov a bez vzkriesenia), LWW zlúčenie a tombstone, JSON, skloňovanie mien.

fun check(name: String, cond: Boolean) {
    println((if (cond) "OK   " else "FAIL ") + name)
    if (!cond) throw RuntimeException("FAIL: $name")
}

const val T = "tomas-phone"
const val J = "jana-phone"
const val P = "peter-phone"
val ZONE: ZoneId = ZoneId.of("Europe/Bratislava")

/** Jeden telefón: zoznam pripomienok, poslané upozornenia a zmeny „od ostatných“, ktoré by šli do notifikácie. */
class Phone(val id: String, val name: String, val migrates: Boolean = true) {
    var items: List<Reminder> = emptyList()
    var fired: Set<String> = emptySet()
    val notified = ArrayList<RemindChange>()
    fun live() = items.filter { !it.deleted }
    fun find(text: String) = live().firstOrNull { it.text == text }
    fun people(vararg others: Phone) = listOf(Calendar.HousePerson(id, name, self = true)) + others.map { Calendar.HousePerson(it.id, it.name) }
}

/** Synchronizácia ako HouseSync: spoločné záznamy (aj tombstone) cez JSON obálku, LWW, potom prechod (ako appka). */
fun sync(from: Phone, to: Phone, now: Long) {
    val wire = Reminders.forSync(from.items).map { r ->
        val rec = HouseSync.record(HouseSync.KIND_REMIND, r.id, r.updatedAt, r.deviceId, r.deleted, Reminders.toObj(r))
        Reminders.fromObj(rec.getJSONObject("p"))!!.copy(
            id = rec.getString("i"), updatedAt = rec.getLong("u"), deleted = rec.getBoolean("x"), deviceId = rec.getString("d"), mine = false,
        )
    }
    check("na drôt nejde nič súkromné (${from.name} → ${to.name})", wire.none { from.items.first { i -> i.id == it.id }.mine })
    val m = Reminders.mergeIncoming(to.items, wire, to.id, now)
    if (m.changed) to.items = m.items
    to.notified += m.changes
    if (to.migrates) to.items = Reminders.migrate(to.items, to.id, now)
}

fun both(a: Phone, b: Phone, now: Long) { sync(a, b, now); sync(b, a, now) }

fun add(p: Phone, text: String, target: String, now: Long, whenKind: RemindWhen = RemindWhen.NONE, dueAt: Long = 0L): Reminder {
    val r = Reminders.withTarget(Reminders.newReminder(text, now, p.id, p.name, whenKind = whenKind, dueAt = dueAt), target)
    p.items = Reminders.add(p.items, r)
    return r
}

fun main() {
    var now = Instant.parse("2026-12-08T08:00:00Z").toEpochMilli()
    val today = Instant.ofEpochMilli(now).atZone(ZONE).toLocalDate()
    val tom = Phone(T, "Tomáš")
    val jana = Phone(J, "Jana")
    val tp = tom.people(jana)
    val jp = jana.people(tom)

    // ---------------------------------------------------------------- voľba Pre koho → dáta
    val inHour = now + 3_600_000
    add(tom, "Zavolať zubárovi", Reminders.FOR_ME, now, RemindWhen.TIME, inHour)
    add(tom, "Zobrať nabíjačku do auta", J, now + 1, RemindWhen.TIME, inHour)
    add(tom, "Objednať vodu", Reminders.FOR_ALL, now + 2, RemindWhen.TIME, inHour)
    add(tom, "Zaliať kvety", J, now + 3, RemindWhen.HOME)
    add(jana, "Vyniesť smeti", T, now + 4, RemindWhen.HOME)
    add(jana, "Kúpiť chlieb", Reminders.FOR_ALL, now + 5)
    check("Pre mňa = súkromná", tom.find("Zavolať zubárovi")!!.let { it.mine && it.forIds.isEmpty() })
    check("Pre Janu = spoločná pre Janu", tom.find("Zobrať nabíjačku do auta")!!.let { !it.mine && it.forIds == listOf(J) })
    check("Pre oboch = spoločná pre všetkých", tom.find("Objednať vodu")!!.let { !it.mine && it.forIds.isEmpty() })
    check("voľba sa dá späť prečítať (okno Upraviť)", tom.live().map { Reminders.targetOf(it, T) }.toSet() == setOf(Reminders.FOR_ME, J, Reminders.FOR_ALL))
    check("Pre oboch pri dvoch, Pre všetkých pri troch aj samom", Reminders.everyoneLabel(tp) == "Pre oboch" &&
        Reminders.everyoneLabel(tom.people(jana, Phone(P, "Peter"))) == "Pre všetkých" && Reminders.everyoneLabel(tom.people()) == "Pre všetkých")

    both(tom, jana, now + 10)

    // ---------------------------------------------------------------- kto čo vidí (sekcie) – Tomáš
    val ts = Reminders.sections(tom.items, T)
    check("Tomáš · Moje úlohy: súkromná, pre oboch (obe) a od Jany pre neho",
        ts.mine.map { it.text }.toSet() == setOf("Zavolať zubárovi", "Objednať vodu", "Vyniesť smeti", "Kúpiť chlieb"))
    check("Tomáš · Zadané pre Janu: obe jeho pripomienky pre Janu", ts.assigned.size == 1 && ts.assigned[0].first == listOf(J) &&
        ts.assigned[0].second.map { it.text }.toSet() == setOf("Zobrať nabíjačku do auta", "Zaliať kvety"))
    check("Tomáš · Hotové: prázdne (sekcia sa skryje)", ts.done.isEmpty())
    check("nadpis sekcie bez rodu autora", Reminders.assignedTitle(listOf(J), tp) == "Zadané pre Janu")
    check("stav bez rodu: ešte nesplnené", Reminders.assignedStatus(tom.find("Zobrať nabíjačku do auta")!!, now, ZONE) == "ešte nesplnené")

    // ---------------------------------------------------------------- kto čo vidí – Jana
    val js = Reminders.sections(jana.items, J)
    check("Jana · Moje úlohy: od Tomáša pre ňu, pre oboch (obe); nie jeho súkromná ani jej zadaná Tomášovi",
        js.mine.map { it.text }.toSet() == setOf("Zobrať nabíjačku do auta", "Zaliať kvety", "Objednať vodu", "Kúpiť chlieb"))
    check("Jana · Zadané pre Tomáša", js.assigned.single().second.single().text == "Vyniesť smeti" &&
        Reminders.assignedTitle(js.assigned.single().first, jp) == "Zadané pre Tomáša")
    check("Tomášova súkromná v Janinom telefóne vôbec nie je", jana.items.none { it.text == "Zavolať zubárovi" })

    // ---------------------------------------------------------------- texty pod pripomienkou
    check("meta: súkromná", Reminders.metaText(tom.find("Zavolať zubárovi")!!, T, tp) == "súkromná · len v tomto telefóne")
    check("meta: pre oboch · od teba", Reminders.metaText(tom.find("Objednať vodu")!!, T, tp) == "pre oboch · od teba")
    check("meta: pre oboch · od Tomáša (u Jany)", Reminders.metaText(jana.find("Objednať vodu")!!, J, jp) == "pre oboch · od Tomáša")
    check("meta: zadaná mne = od Jany", Reminders.metaText(tom.find("Vyniesť smeti")!!, T, tp) == "od Jany")

    // ---------------------------------------------------------------- upozornenia pri pridaní (zmeny od ostatných)
    val janaAdded = jana.notified.filter { it.kind == RemindChange.Kind.ADDED }.map { it.text }.toSet()
    val tomAdded = tom.notified.filter { it.kind == RemindChange.Kind.ADDED }.map { it.text }.toSet()
    check("Jana dostane: Pre Janu (2×) a Pre oboch od Tomáša – nič súkromné", janaAdded == setOf("Zobrať nabíjačku do auta", "Zaliať kvety", "Objednať vodu"))
    check("Tomáš dostane: od Jany pre neho a Pre oboch od Jany – nie svoje", tomAdded == setOf("Vyniesť smeti", "Kúpiť chlieb"))
    check("autor sám sebe nič neoznámi", tom.notified.none { it.actorId == T } && jana.notified.none { it.actorId == J })
    tom.notified.clear(); jana.notified.clear()
    both(tom, jana, now + 20)
    check("opakovaná synchronizácia neoznamuje znova", tom.notified.isEmpty() && jana.notified.isEmpty())

    // ---------------------------------------------------------------- upozornenia v čase termínu
    val due = inHour + 1000
    val tomDue = Reminders.dueNow(tom.items, T, tom.fired, due).map { it.text }.toSet()
    val janaDue = Reminders.dueNow(jana.items, J, jana.fired, due).map { it.text }.toSet()
    check("termín · Tomáš: súkromná a pre oboch (nie Pre Janu)", tomDue == setOf("Zavolať zubárovi", "Objednať vodu"))
    check("termín · Jana: Pre Janu a pre oboch (nie Tomášova súkromná)", janaDue == setOf("Zobrať nabíjačku do auta", "Objednať vodu"))
    check("budík len na moje termíny", Reminders.nextDue(tom.items, T, emptySet(), now) == inHour &&
        Reminders.nextDue(tom.items.filter { it.text == "Zobrať nabíjačku do auta" }, T, emptySet(), now) == null)

    // ---------------------------------------------------------------- upozornenia pri príchode domov
    val arrive = now + 30
    check("príchod · Tomáš: len od Jany pre neho (nie Zaliať kvety pre Janu)",
        Reminders.onArrival(tom.items, T, emptySet(), arrive).map { it.text } == listOf("Vyniesť smeti"))
    check("príchod · Jana: len Zaliať kvety", Reminders.onArrival(jana.items, J, emptySet(), arrive).map { it.text } == listOf("Zaliať kvety"))

    // ---------------------------------------------------------------- karta Domov, Dnes, widget (len Moje úlohy)
    check("karta Domov: počet mojich úloh", Reminders.homeText(tom.items, T) == "4 pre teba" && Reminders.homeText(jana.items, J) == "4 pre teba")
    check("karta Domov: riadky len z mojich úloh", Reminders.myOpen(tom.items, T).none { Reminders.assignedByMe(it, T) })
    val tomToday = Reminders.dnesTasks(tom.items, T, today, ZONE)
    check("Dnes · Tomáš: dnešné termíny, potom bez termínu (nič cudzie)",
        tomToday.map { it.text }.let { it.take(2).toSet() == setOf("Zavolať zubárovi", "Objednať vodu") && it.drop(2) == listOf("Kúpiť chlieb", "Vyniesť smeti") })
    check("Dnes · Tomáš = presne moje otvorené úlohy (počet ako karta Domov)", tomToday.size == Reminders.myOpen(tom.items, T).size)
    check("Dnes · Jana: Pre Janu a pre oboch + bez termínu", Reminders.dnesTasks(jana.items, J, today, ZONE).map { it.text }.toSet() ==
        setOf("Zobrať nabíjačku do auta", "Objednať vodu", "Zaliať kvety", "Kúpiť chlieb"))
    val wr = Reminders.widgetRows(tom.items, T, today, now, 4, ZONE)!!
    check("widget · nadpis s počtom (${wr.header})", wr.header == "Pripomienky · 4" && wr.lines.size == 4 && wr.lines.none { it.contains("nabíjačku") })
    check("widget · bez termínu sa ukáže (aj pri príchode domov)", wr.lines.any { it.startsWith("Kúpiť chlieb") } && wr.lines.any { it.startsWith("Vyniesť smeti · keď niekto príde domov") })
    val wr2 = Reminders.widgetRows(tom.items, T, today, now, 2, ZONE)!!
    check("widget · 2 miesta: 1 úloha + „+3 ďalších“", wr2.lines.size == 2 && wr2.lines[1] == "+3 ďalších")
    val wr1 = Reminders.widgetRows(tom.items, T, today, now, 1, ZONE)!!
    check("widget · 1 miesto: úloha a „+3“", wr1.lines.size == 1 && wr1.lines[0].endsWith(" · +3"))
    check("widget · žiadne úlohy = null", Reminders.widgetRows(emptyList(), T, today, now, 3, ZONE) == null)

    // ---------------------------------------------------------------- výber do widgetu a karty Dnes (1.75.1)
    run {
        val d1 = 86_400_000L
        fun r(text: String, due: Long = 0, kind: RemindWhen = if (due > 0) RemindWhen.TIME else RemindWhen.NONE, imp: Boolean = false, forIds: List<String> = emptyList(),
              mine: Boolean = false, byId: String = T, done: Boolean = false, added: Long = now) =
            Reminders.newReminder(text, added, byId, "x", mine = mine, forIds = forIds, whenKind = kind, dueAt = due, important = imp).copy(id = text, done = done)
        val list = listOf(
            r("bez termínu"), r("bez termínu dôležitá", imp = true), r("bez termínu súkromná", mine = true),
            r("dnes večer", due = now + 3_600_000), r("dnes dôležitá neskôr", due = now + 7_200_000, imp = true),
            r("zmeškaná včera", due = now - d1), r("zajtra", due = now + d1), r("o týždeň", due = now + 7 * d1),
            r("po príchode", kind = RemindWhen.HOME), r("pre Janu", forIds = listOf(J)), r("pre Janu s termínom", forIds = listOf(J), due = now + 3_600_000),
            r("od Jany pre mňa", forIds = listOf(T), byId = J), r("hotová", done = true), r("hotová s termínom", due = now + 3_600_000, done = true),
            r("Janina súkromná", mine = true).copy(forIds = emptyList()),
        )
        val out = Reminders.dnesTasks(list, T, today, ZONE).map { it.id }
        check("výber · s termínom dnes/zmeškané najprv (dôležitá hore), potom bez termínu (dôležitá hore): $out",
            out == listOf("dnes dôležitá neskôr", "zmeškaná včera", "dnes večer", "bez termínu dôležitá", "bez termínu", "bez termínu súkromná", "po príchode", "od Jany pre mňa", "Janina súkromná"))
        check("výber · budúci termín (zajtra, o týždeň) nie", "zajtra" !in out && "o týždeň" !in out)
        check("výber · zadané iným (pre Janu) nie", "pre Janu" !in out && "pre Janu s termínom" !in out)
        check("výber · hotové nie", "hotová" !in out && "hotová s termínom" !in out)
        check("výber · bez termínu, súkromná a pre mňa áno", listOf("bez termínu", "bez termínu súkromná", "od Jany pre mňa", "po príchode").all { it in out })
        check("výber · rovnaký počet ako myOpen mínus budúce", out.size == Reminders.myOpen(list, T).size - 2)
        check("výber · cudzí telefón (Jana) vidí svoje: pre Janu, nie pre Tomáša", Reminders.dnesTasks(list, J, today, ZONE).map { it.id }.let { "pre Janu" in it && "od Jany pre mňa" !in it })
        // nový deň: včerajší dnešok je zmeškaný, zajtrajšok je dnes
        val tomorrow = today.plusDays(1)
        check("výber · polnoc: zajtrajšia úloha sa stane dnešnou", Reminders.dnesTasks(list, T, tomorrow, ZONE).map { it.id }.indexOf("zajtra") in 0..4)
        // sekcia widgetu: len jedna úloha bez termínu sa ukáže, widget nezostane prázdny
        val only = listOf(r("len bez termínu"))
        check("výber · samotná úloha bez termínu sa ukáže vo widgete", Reminders.widgetRows(only, T, today, now, 3, ZONE)?.lines == listOf("Len bez termínu"))
        check("výber · samotná budúca úloha: widget nič", Reminders.widgetRows(listOf(r("zajtra", due = now + d1)), T, today, now, 3, ZONE) == null)
        // rozdelenie miesta medzi kalendár a pripomienky
        check("miesto · 3 riadky: kalendár 1, pripomienky 2", Reminders.widgetSplit(3, 4, 5) == (1 to 2))
        check("miesto · bez úloh celý kalendár", Reminders.widgetSplit(6, 4, 0) == (4 to 0))
        check("miesto · málo kalendára: úlohy dostanú zvyšok", Reminders.widgetSplit(6, 1, 9) == (1 to 5))
        check("miesto · bez kalendára: nadpis + 4 úlohy", Reminders.widgetSplit(9, 0, 9) == (0 to 5))
        check("miesto · 1 úloha = nadpis + 1", Reminders.widgetSplit(9, 0, 1) == (0 to 2))
        check("miesto · nikdy viac než rozpočet", (3..9).all { b -> (0..6).all { c -> (0..8).all { n -> Reminders.widgetSplit(b, c, n).let { (x, y) -> x + y <= b || (n == 0 && x <= b) } } } })
    }

    // ---------------------------------------------------------------- odškrtnutie a jeho upozornenie
    now += 60_000
    val charger = tom.find("Zobrať nabíjačku do auta")!!
    check("Tomáš nesmie odškrtnúť pripomienku pre Janu", !Reminders.canTick(charger, T) &&
        Reminders.toggle(tom.items, charger.id, now, T, T, "Tomáš") == tom.items)
    check("Jana smie", Reminders.canTick(jana.find("Zobrať nabíjačku do auta")!!, J))
    jana.items = Reminders.toggle(jana.items, charger.id, now, J, J, "Jana")
    both(jana, tom, now + 1)
    check("Tomáš dostane: Jana splnila jeho pripomienku", tom.notified.singleOrNull()?.let { it.kind == RemindChange.Kind.DONE && it.text == charger.text && it.actorId == J } == true)
    check("Jane o vlastnom odškrtnutí nič", jana.notified.isEmpty())
    val doneCharger = tom.items.first { it.id == charger.id }
    check("u Tomáša ostane v Zadané pre Janu so stavom ✓ splnené", Reminders.sections(tom.items, T).assigned.single().second.any { it.id == charger.id && it.done } &&
        Reminders.assignedStatus(doneCharger, now + 2, ZONE).startsWith("✓ splnené dnes "))
    check("u Jany ide do Hotové", Reminders.sections(jana.items, J).done.any { it.id == charger.id })
    tom.notified.clear()

    val water = tom.find("Objednať vodu")!!
    check("pre oboch: odškrtne ktokoľvek", Reminders.canTick(water, T) && Reminders.canTick(jana.find("Objednať vodu")!!, J))
    jana.items = Reminders.toggle(jana.items, water.id, now + 5, J, J, "Jana")
    both(jana, tom, now + 6)
    check("pre oboch od Tomáša splnila Jana → Tomáš dostane", tom.notified.singleOrNull()?.kind == RemindChange.Kind.DONE)
    tom.notified.clear()
    val bread = tom.find("Kúpiť chlieb")!!
    tom.items = Reminders.toggle(tom.items, bread.id, now + 7, T, T, "Tomáš")
    both(tom, jana, now + 8)
    check("pre oboch od Jany splnil Tomáš → Jana dostane, Tomáš nie", jana.notified.singleOrNull()?.let { it.kind == RemindChange.Kind.DONE && it.actorId == T } == true && tom.notified.isEmpty())
    jana.notified.clear()
    check("hotové sa už nepripomenú", Reminders.dueNow(jana.items, J, emptySet(), due).none { it.id == water.id || it.id == charger.id })

    // ---------------------------------------------------------------- úprava a odstránenie
    val flowers = tom.find("Zaliať kvety")!!
    check("autor smie upraviť aj odstrániť pripomienku pre Janu", Reminders.canChangeFor(flowers, T) && Reminders.canDelete(flowers, T))
    val janaFlowers = jana.find("Zaliať kvety")!!
    check("Jana ju neodstráni, kým nie je hotová, a nezmení pre koho", !Reminders.canDelete(janaFlowers, J) && !Reminders.canChangeFor(janaFlowers, J))
    val janaEdit = Reminders.save(jana.items, Reminders.withTarget(janaFlowers.copy(text = "Zaliať kvety v obývačke"), Reminders.FOR_ME), now + 9, J)
    val saved = janaEdit.first { it.id == flowers.id }
    check("Jana môže upraviť text, ale pre koho ostane (Pre Janu, od Tomáša)", saved.text == "Zaliať kvety v obývačke" && !saved.mine && saved.forIds == listOf(J) && saved.byId == T)
    check("pre oboch od iného môže odstrániť ktokoľvek", Reminders.canDelete(jana.find("Objednať vodu")!!, J))
    check("hotovú, ktorú mi zadal iný, už odstrániť smiem (Vymazať hotové)", Reminders.canDelete(jana.items.first { it.id == charger.id }, J))

    // presun súkromná → pre Janu: to isté id, Jana dostane upozornenie
    val dentist = tom.find("Zavolať zubárovi")!!
    tom.items = Reminders.save(tom.items, Reminders.withTarget(dentist, J), now + 10, T)
    check("súkromná → Pre Janu: rovnaké id, už nie súkromná", tom.items.first { it.id == dentist.id }.let { !it.mine && it.forIds == listOf(J) })
    both(tom, jana, now + 11)
    check("Jana dostane presunutú pripomienku", jana.notified.singleOrNull()?.let { it.kind == RemindChange.Kind.ADDED && it.id == dentist.id } == true)
    jana.notified.clear()
    // a späť Pre mňa: Jane tombstone, Tomášovi súkromná kópia
    tom.items = Reminders.save(tom.items, Reminders.withTarget(tom.items.first { it.id == dentist.id }, Reminders.FOR_ME), now + 12, T) { "private-copy" }
    both(tom, jana, now + 13)
    check("Pre Janu → Pre mňa: u Jany zmizne (tombstone)", jana.items.first { it.id == dentist.id }.deleted && jana.find("Zavolať zubárovi") == null)
    check("u Tomáša súkromná kópia", tom.items.first { it.id == "private-copy" }.mine && tom.live().count { it.text == "Zavolať zubárovi" } == 1)
    check("tombstone nič neoznámi", jana.notified.isEmpty())

    // ---------------------------------------------------------------- traja členovia: preradenie pripomienky
    val peter = Phone(P, "Peter")
    val t3 = Phone(T, "Tomáš").also { it.items = tom.items }
    add(t3, "Skontrolovať poštu", J, now + 20)
    sync(t3, jana, now + 21); sync(t3, peter, now + 21)
    check("pre Janu: Peter nič nedostane ani nevidí v úlohách", peter.notified.isEmpty() && Reminders.sections(peter.items, P).mine.none { it.text == "Skontrolovať poštu" })
    jana.notified.clear()
    val post = t3.find("Skontrolovať poštu")!!
    t3.items = Reminders.save(t3.items, Reminders.withTarget(post, P), now + 22, T)
    sync(t3, peter, now + 23); sync(t3, jana, now + 23)
    check("preradenie na Petra: Peter dostane upozornenie, Jana nie", peter.notified.singleOrNull()?.id == post.id && jana.notified.isEmpty())
    check("Pre všetkých pri troch: meta „pre všetkých“", Reminders.metaText(t3.find("Kúpiť chlieb") ?: t3.items.first { it.id == bread.id }, T, t3.people(jana, peter)).startsWith("pre všetkých"))

    // ---------------------------------------------------------------- prechod z 1.74.0
    val legacyT = Reminder(id = "L1", text = "Zaplatiť nájom", addedAt = now, byId = T, byName = "Tomáš", forIds = listOf(T), updatedAt = now + 500_000, deviceId = T)
    val legacyJ = Reminder(id = "L2", text = "Janina vec pre seba", addedAt = now, byId = J, byName = "Jana", forIds = listOf(J), updatedAt = now, deviceId = J)
    val legacyForJ = Reminder(id = "L3", text = "Pre Janu z 1.74", addedAt = now, byId = T, byName = "Tomáš", forIds = listOf(J), updatedAt = now, deviceId = T)
    val legacyAll = Reminder(id = "L4", text = "Pre všetkých z 1.74", addedAt = now, byId = T, byName = "Tomáš", updatedAt = now, deviceId = T)
    val legacyMine = Reminder(id = "L5", text = "Súkromná z 1.74", addedAt = now, byId = T, byName = "Tomáš", updatedAt = now, deviceId = T, mine = true)
    val old = Phone(J, "Jana (1.74)", migrates = false) // Janin telefón ešte so starou verziou: len LWW zlúčenie, bez prechodu
    val tm = Phone(T, "Tomáš")
    tm.items = listOf(legacyT, legacyJ, legacyForJ, legacyAll, legacyMine)
    old.items = listOf(legacyT, legacyJ, legacyForJ, legacyAll)
    tm.fired = setOf("L1|123")
    val migrated = Reminders.migrate(tm.items, T, now)
    check("prechod: spoločná pre seba → súkromná (nové id) + tombstone", migrated.first { it.id == "L1" }.deleted &&
        migrated.first { it.id == Reminders.migratedId("L1") }.let { it.mine && !it.deleted && it.text == "Zaplatiť nájom" })
    check("tombstone je novší ako posledná zmena (vyhrá LWW aj pri posune hodín)", migrated.first { it.id == "L1" }.updatedAt > legacyT.updatedAt)
    check("prechod: pre Janu, pre všetkých a súkromná ostanú", migrated.first { it.id == "L3" } == legacyForJ && migrated.first { it.id == "L4" } == legacyAll && migrated.first { it.id == "L5" } == legacyMine)
    check("prechod: Janina „pre seba“ sa u Tomáša nemení, ale nezobrazí", migrated.first { it.id == "L2" } == legacyJ &&
        Reminders.sections(migrated, T).all.none { it.id == "L2" })
    check("Janina „pre seba“ Tomášovi nič neoznámi ani nepripomenie", Reminders.change(null, legacyJ, T, now) == null && !Reminders.isForMe(legacyJ, T))
    check("prechod je opakovateľný (druhýkrát nič)", Reminders.migrate(migrated, T, now + 1) == migrated)
    check("poslané upozornenie sa prenesie na nové id", Reminders.carryFired(tm.fired, mapOf("L1" to Reminders.migratedId("L1"))) == setOf("L1|123", "m-L1|123"))
    tm.items = migrated
    check("prechod: sekcie u Tomáša", Reminders.sections(tm.items, T).let { s ->
        s.mine.map { it.id }.toSet() == setOf("m-L1", "L4", "L5") && s.assigned.single().second.single().id == "L3"
    })
    sync(tm, old, now + 1000)
    check("starší telefón dostane tombstone – zmizne aj u Jany", old.items.first { it.id == "L1" }.deleted)
    // starší telefón bol offline a pripomienku medzitým zmenil (novší čas) – po synchronizácii ožije, prechod ju znova schová
    val revived = legacyT.copy(text = "Zaplatiť nájom", important = true, updatedAt = now + 9_000_000, deviceId = J)
    old.items = old.items.map { if (it.id == "L1") revived else it }
    sync(old, tm, now + 9_000_100)
    check("vzkriesená spoločná pre seba sa znova schová, bez duplikátu", tm.items.first { it.id == "L1" }.deleted &&
        tm.live().count { it.text == "Zaplatiť nájom" } == 1 && tm.items.first { it.id == "L1" }.updatedAt > revived.updatedAt)
    sync(tm, old, now + 9_000_200)
    check("…a tombstone opäť vyhrá aj na staršom telefóne", old.items.first { it.id == "L1" }.deleted)
    check("starší telefón: Janina „pre seba“ ostane jej (prechod ju zmení až po aktualizácii)", old.items.first { it.id == "L2" } == legacyJ)
    val upgraded = Reminders.migrate(old.items, J, now + 9_000_300)
    check("po aktualizácii Janinho telefónu: jej „pre seba“ je súkromná a Tomášovi príde tombstone",
        upgraded.first { it.id == "L2" }.deleted && upgraded.first { it.id == "m-L2" }.mine)
    check("vlastná súkromná s id zo synchronizácie sa neprepíše", Reminders.mergeIncoming(tm.items, listOf(legacyMine.copy(text = "cudzia", mine = false, updatedAt = now * 2)), T, now).items.first { it.id == "L5" }.text == "Súkromná z 1.74")

    // ---------------------------------------------------------------- LWW a tombstone
    val a = Reminder(id = "X", text = "Kľúče", byId = T, byName = "Tomáš", updatedAt = 100, deviceId = T)
    val newer = a.copy(text = "Kľúče od pivnice", updatedAt = 200, deviceId = J)
    check("LWW: novšia vyhrá", Reminders.mergeIncoming(listOf(a), listOf(newer), T, 300).items.single().text == "Kľúče od pivnice")
    check("LWW: staršia nevyhrá", !Reminders.mergeIncoming(listOf(newer), listOf(a), T, 300).changed)
    check("LWW remíza: rozhodne id telefónu", Reminders.mergeIncoming(listOf(a.copy(deviceId = "a")), listOf(a.copy(text = "B", deviceId = "b")), T, 300).items.single().text == "B")
    val tomb = a.copy(deleted = true, updatedAt = 150, deviceId = J)
    check("tombstone: odstránená nezobrazená a nevzkriesi ju staršia", Reminders.mergeIncoming(listOf(tomb), listOf(a), T, 300).let { !it.changed })
    check("tombstone sa po 90 dňoch odprace", Reminders.mergeIncoming(listOf(tomb), listOf(a.copy(id = "Y", updatedAt = 400)), T, 150 + HouseSync.TOMBSTONE_MS + 1).items.none { it.id == "X" })

    // ---------------------------------------------------------------- skloňovanie, JSON, ostatné
    check("4. pád: Janu, Tomáša, Luciu, Marka, Petra, Ester, Ocina", listOf("Jana", "Tomáš", "Lucia", "Marek", "Peter", "Ester", "Ocino").map { Reminders.accusative(it) } ==
        listOf("Janu", "Tomáša", "Luciu", "Marka", "Petra", "Ester", "Ocina"))
    check("2. pád: Jany, Tomáša, Lucie, Danice", listOf("Jana", "Tomáš", "Lucia", "Danica").map { Reminders.genitive(it) } == listOf("Jany", "Tomáša", "Lucie", "Danice"))
    check("neznáme meno (Člen 2) sa neskloňuje", Reminders.accusative("Člen 2") == "Člen 2")
    val all = tom.items + tm.items
    check("JSON tam a späť", Reminders.fromJson(Reminders.toJson(all)) == all)
    check("pokazený JSON = prázdny zoznam", Reminders.fromJson("{xx").isEmpty() && Reminders.fromJson(null).isEmpty())
    check("HouseSync pozná druh remind", HouseSync.KIND_REMIND in HouseSync.KINDS)
    check("prázdny text sa nepridá", Reminders.add(emptyList(), Reminders.newReminder("   ", now, T, "Tomáš")).isEmpty())
    check("dueToday: bez termínu nie (je v druhej skupine výberu)", !Reminders.dueToday(Reminders.newReminder("x", now, T, "Tomáš"), LocalDate.now()))
    println("Pripomienky: všetko OK")
}
