package sk.domov.ovladanie

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.YearMonth
import java.time.temporal.ChronoUnit

/**
 * Kalendár nad existujúcimi [EventItem]: mriežka mesiaca (od pondelka), filtrovanie podľa
 * „pre koho“, výskyt v konkrétny deň, časované pripomienky. Bez Androidu, dá sa testovať.
 */
object Calendar {
    val WEEKDAYS = listOf("Po", "Ut", "St", "Št", "Pi", "So", "Ne")
    val MONTHS = listOf(
        "január", "február", "marec", "apríl", "máj", "jún",
        "júl", "august", "september", "október", "november", "december",
    )
    val MONTHS_GEN = listOf(
        "januára", "februára", "marca", "apríla", "mája", "júna",
        "júla", "augusta", "septembra", "októbra", "novembra", "decembra",
    )
    val WEEKDAYS_LONG = listOf("Pondelok", "Utorok", "Streda", "Štvrtok", "Piatok", "Sobota", "Nedeľa")

    const val COLOR_AMBER = "amber"
    val COLORS = listOf("amber", "rose", "teal", "blue", "purple", "peach")

    /** Hex farby bodiek / bloku (ARGB bez alfa v komentári pre widget). */
    fun colorHex(id: String): Long = when (id) {
        "rose" -> 0xFFE57373
        "teal" -> 0xFF4DB6AC
        "blue" -> 0xFF64B5F6
        "purple" -> 0xFFBA68C8
        "peach" -> 0xFFFFAB91
        else -> 0xFFFFB35A
    }

    data class CalDay(val date: LocalDate, val inMonth: Boolean)

    /** 6 týždňov × 7 dní, začiatok v pondelok, aj dni z predošlého / nasledujúceho mesiaca. */
    fun monthGrid(month: YearMonth): List<CalDay> {
        val first = month.atDay(1)
        val start = first.minusDays((first.dayOfWeek.value - 1).toLong())
        return (0 until 42).map { i ->
            val d = start.plusDays(i.toLong())
            CalDay(d, d.year == month.year && d.monthValue == month.monthValue)
        }
    }

    fun weekStart(date: LocalDate): LocalDate = date.minusDays((date.dayOfWeek.value - 1).toLong())

    fun weekDays(date: LocalDate): List<LocalDate> {
        val start = weekStart(date)
        return (0 until 7).map { start.plusDays(it.toLong()) }
    }

    /** Má sa udalosť ukázať tomuto telefónu? */
    fun visibleTo(e: EventItem, myId: String): Boolean {
        if (e.deleted) return false
        if (e.audienceIds.isNotEmpty()) return myId in e.audienceIds
        if (e.audience.isBlank() || e.audience == "both" || e.audience == "all" || e.ownerId.isBlank()) return true
        return when (e.audience) {
            "me" -> e.ownerId == myId
            "partner" -> e.ownerId != myId
            else -> true
        }
    }

    /** Udalosti, ktoré má tento telefón ukazovať a pripomínať (rovnaké pravidlo ako [onDay]). */
    fun visibleAmong(events: List<EventItem>, myId: String): List<EventItem> =
        events.filter { visibleTo(it, myId) }

    fun happensOn(e: EventItem, date: LocalDate): Boolean = Events.happensOn(e, date)

    fun onDay(events: List<EventItem>, date: LocalDate, myId: String): List<EventItem> =
        events.filter { visibleTo(it, myId) }
            .flatMap { Events.parts(it) }
            .filter { happensOn(it, date) }
            .sortedWith(compareBy<EventItem> { if (it.startMin < 0) -1 else it.startMin }.thenBy { it.name.lowercase() })

    /** Farby bodiek v bunke mesiaca (max 3). Všeobecné meniny sa do bodiek nedávajú (len do zoznamu dňa). */
    fun dots(events: List<EventItem>, date: LocalDate, myId: String, includeMeniny: Boolean = false): List<String> {
        val ev = onDay(events, date, myId)
        val colors = ev.map { it.color.ifBlank { COLOR_AMBER } }.distinct().take(3).toMutableList()
        if (includeMeniny && ev.none { it.isMeniny } && Meniny.zoznam(date).isNotEmpty() && colors.size < 3) {
            colors += "peach"
        }
        return colors
    }

    fun monthTitle(month: YearMonth): String =
        MONTHS[month.monthValue - 1].replaceFirstChar { it.uppercase() } + " " + month.year

    fun dayTitle(date: LocalDate, today: LocalDate): String {
        val name = WEEKDAYS_LONG[date.dayOfWeek.value - 1]
        val body = "$name ${date.dayOfMonth}. ${MONTHS_GEN[date.monthValue - 1]}"
        return when (ChronoUnit.DAYS.between(today, date)) {
            0L -> "Dnes · $body"
            1L -> "Zajtra · $body"
            -1L -> "Včera · $body"
            else -> body
        }
    }

    /** Člen domácnosti pre výber „Pre koho“. */
    data class HousePerson(val id: String, val name: String, val self: Boolean = false) {
        fun chipLabel(): String = if (self) "$name · ja" else name
    }

    /** Výber adresátov v formulári. [legacyPartner] = staré „partner“ bez známych ostatných členov. */
    data class AudienceSel(val all: Boolean, val ids: Set<String>, val legacyPartner: Boolean = false)

    /**
     * Zoznam ľudí na čipy: tento telefón (vlastné meno) a ostatní členovia podľa mena.
     * Chýbajúce meno → „Člen 2“, nikdy „Priateľka“.
     */
    fun people(selfId: String, selfName: String, members: List<Member>): List<HousePerson> {
        val self = HousePerson(selfId, selfName.trim().ifBlank { "Ja" }, self = true)
        val others = members.filter { it.id.isNotBlank() && it.id != selfId }
            .sortedBy { it.name.ifBlank { it.id } }
        return listOf(self) + others.mapIndexed { i, m ->
            HousePerson(m.id, m.name.trim().ifBlank { "Člen ${i + 2}" })
        }
    }

    /** Doplní neznámych adresátov (napr. člen, ktorý ešte nie je v zozname) ako „Člen N“. */
    fun peopleWithAudience(people: List<HousePerson>, selectedIds: Set<String>): List<HousePerson> {
        val extra = selectedIds.filter { id -> id.isNotBlank() && people.none { it.id == id } }.sorted()
        return people + extra.mapIndexed { i, id -> HousePerson(id, "Člen ${people.size + i + 1}") }
    }

    fun namesFor(ids: Collection<String>, people: List<HousePerson>): List<String> {
        val unknown = ids.filter { id -> people.none { it.id == id } }.sorted()
        val order = ids.sortedBy { id ->
            val i = people.indexOfFirst { it.id == id }
            if (i >= 0) i else 1_000 + unknown.indexOf(id)
        }
        return order.map { id ->
            people.find { it.id == id }?.name
                ?: "Člen ${people.size + 1 + unknown.indexOf(id)}"
        }
    }

    fun decodeAudience(e: EventItem, people: List<HousePerson>): AudienceSel {
        if (e.audienceIds.isNotEmpty()) {
            val known = people.map { it.id }.toSet()
            val ids = e.audienceIds.filter { it.isNotBlank() }.toSet()
            if (known.isNotEmpty() && ids.containsAll(known) && ids.all { it in known }) {
                return AudienceSel(all = true, ids = emptySet())
            }
            return AudienceSel(all = false, ids = ids)
        }
        val owner = e.ownerId
        return when (e.audience) {
            "me" -> {
                val id = owner.ifBlank { people.firstOrNull { it.self }?.id.orEmpty() }
                AudienceSel(all = false, ids = if (id.isBlank()) emptySet() else setOf(id))
            }
            "partner" -> {
                val others = people.filter { it.id != owner }.map { it.id }.toSet()
                if (others.isEmpty()) AudienceSel(all = false, ids = emptySet(), legacyPartner = true)
                else AudienceSel(all = false, ids = others)
            }
            else -> AudienceSel(all = true, ids = emptySet())
        }
    }

    /**
     * Zápis spätne čitateľný starším telefónom: both / me / partner bez zoznamu id.
     * Konkrétna podmnožina (nie „všetci okrem autora“) ide ako members + audienceIds.
     */
    fun encodeAudience(sel: AudienceSel, ownerId: String, people: List<HousePerson>): Pair<String, List<String>> {
        if (sel.all) return "both" to emptyList()
        val ids = sel.ids.filter { it.isNotBlank() }.toSet()
        if (ids.isEmpty()) {
            return if (sel.legacyPartner) "partner" to emptyList() else "both" to emptyList()
        }
        val known = people.map { it.id }.toSet()
        if (known.isNotEmpty() && ids.containsAll(known) && ids.all { it in known }) {
            return "both" to emptyList()
        }
        if (ids == setOf(ownerId)) return "me" to emptyList()
        val others = known - ownerId
        if (others.isNotEmpty() && ids == others) return "partner" to emptyList()
        return "members" to ids.sorted()
    }

    /** Starý trojstavový štítok bez zoznamu členov (nikdy „Priateľka“). */
    fun audienceLabel(audience: String): String = when (audience) {
        "me" -> "Ja"
        "partner" -> "Ostatní"
        "members" -> ""
        else -> "Všetci"
    }

    fun audienceLabel(e: EventItem, people: List<HousePerson> = emptyList()): String {
        val sel = decodeAudience(e, people)
        if (sel.all) return if (people.size <= 1) "" else "Všetci"
        if (sel.legacyPartner) return "Ostatní"
        return namesFor(sel.ids, people).joinToString(", ")
    }

    fun remindLabel(allDay: Boolean, remindMin: Int, offsets: List<Int>): String {
        if (!allDay && remindMin >= 0) return when (remindMin) {
            0 -> "V čase začiatku"
            10 -> "10 minút vopred"
            30 -> "30 minút vopred"
            60 -> "1 hodinu vopred"
            120 -> "2 hodiny vopred"
            1440 -> "1 deň vopred"
            else -> if (remindMin < 60) "$remindMin min. vopred" else "${remindMin / 60} h vopred"
        }
        if (offsets.isEmpty()) return "Bez pripomienky"
        return offsets.sortedDescending().joinToString(", ") { Events.inText(it) }
    }

    fun repeatLabel(yearly: Boolean, birthday: Boolean): String = when {
        birthday || yearly -> "Každý rok"
        else -> "Neopakuje sa"
    }

    /**
     * Voľby opakovania vo formulári. 1.69.6: jeden výber „Opakovať“ s jednoduchými názvami; CUSTOM = „Každých N dní“
     * (jednotku týždne/mesiace/roky mení až „Ďalšie možnosti“). Uložené pravidlo ([Repeat], pole rp) je rovnaké ako v 1.69.5.
     */
    enum class RepeatKind(val label: String) {
        NONE("Nie"), DAY("Každý deň"), WEEK("Každý týždeň"), MONTH("Každý mesiac"), YEAR("Každý rok"), CUSTOM("Každých N dní")
    }

    /** Stav časti „Opakovanie“ vo formulári (do rememberSaveable sa ukladá po poliach). */
    data class RepeatForm(
        val kind: RepeatKind = RepeatKind.NONE,
        val every: Int = 2,
        /** Jednotka pri „Každých N …“ – predvolene dni (1.69.6). */
        val unit: RepeatUnit = RepeatUnit.DAY,
        val weekdays: List<Int> = emptyList(),
        val until: LocalDate? = null,
    )

    /** Formulár z uloženej udalosti. Staré „každý rok“ = Ročne; „každý 1“ = jednoduchá voľba, inak Vlastné. */
    fun repeatForm(e: EventItem?): RepeatForm {
        if (e == null) return RepeatForm()
        val r = Events.rule(e)
        if (r == null) return RepeatForm(kind = if (e.yearly || e.birthday) RepeatKind.YEAR else RepeatKind.NONE)
        val kind = if (r.every != 1) RepeatKind.CUSTOM else when (r.unit) {
            RepeatUnit.DAY -> RepeatKind.DAY
            RepeatUnit.WEEK -> RepeatKind.WEEK
            RepeatUnit.MONTH -> RepeatKind.MONTH
            RepeatUnit.YEAR -> RepeatKind.YEAR
        }
        return RepeatForm(kind, if (r.every != 1) r.every else 2, r.unit, r.weekdays, r.until)
    }

    /**
     * Pravidlo z formulára. Ročne bez dátumu „do“ = staré „každý rok“ (null + yearly) – presne ako doteraz, aj pre starší telefón.
     * Týždeň s jediným dňom začiatku sa uloží bez zoznamu dní; „do“ pred začiatkom = do začiatku.
     */
    fun repeatFrom(f: RepeatForm, start: LocalDate): Repeat? {
        val (unit, every) = when (f.kind) {
            RepeatKind.NONE -> return null
            RepeatKind.DAY -> RepeatUnit.DAY to 1
            RepeatKind.WEEK -> RepeatUnit.WEEK to 1
            RepeatKind.MONTH -> RepeatUnit.MONTH to 1
            RepeatKind.YEAR -> RepeatUnit.YEAR to 1
            RepeatKind.CUSTOM -> f.unit to f.every.coerceIn(1, Repeat.MAX_EVERY)
        }
        val until = f.until?.let { if (it.isBefore(start)) start else it }
        if (unit == RepeatUnit.YEAR && every == 1 && until == null) return null
        val wd = if (unit == RepeatUnit.WEEK) f.weekdays.filter { it in 1..7 }.distinct().sorted()
            .takeIf { it.isNotEmpty() && it != listOf(start.dayOfWeek.value) } ?: emptyList() else emptyList()
        return Repeat(unit, every, wd, until)
    }

    /** Je pri voľbe [f] udalosť „každý rok“ (yearly pre starší telefón)? */
    fun repeatYearly(f: RepeatForm): Boolean = f.kind == RepeatKind.YEAR || (f.kind == RepeatKind.CUSTOM && f.unit == RepeatUnit.YEAR)

    /** Text voľby v zozname „Opakovať“; pri „Každých N“ s aktuálnym N a jednotkou („Každé 2 týždne“). */
    fun repeatOptionLabel(kind: RepeatKind, every: Int, unit: RepeatUnit): String =
        if (kind != RepeatKind.CUSTOM) kind.label else everyPrefix(every) + " $every " + unitWord(unit, every)

    /** „Každý“ / „Každé“ / „Každých“ podľa čísla. */
    fun everyPrefix(n: Int): String = if (n == 1) "Každý" else if (n in 2..4) "Každé" else "Každých"

    /**
     * „Ďalšie možnosti“ sú otvorené hneď, ak ich udalosť používa: vybrané dni v týždni, dátum „do“
     * alebo „každých N“ inej jednotky ako dni (napr. udalosť z 1.69.5 „každé 2 týždne po, pi do …“).
     */
    fun repeatAdvanced(f: RepeatForm): Boolean = f.kind != RepeatKind.NONE &&
        (f.until != null || (isWeekly(f) && f.weekdays.isNotEmpty()) || (f.kind == RepeatKind.CUSTOM && f.unit != RepeatUnit.DAY))

    /** Týždenné opakovanie (dni v týždni majú zmysel). */
    fun isWeekly(f: RepeatForm): Boolean = f.kind == RepeatKind.WEEK || (f.kind == RepeatKind.CUSTOM && f.unit == RepeatUnit.WEEK)

    private val WD_ACC = listOf("pondelok", "utorok", "stredu", "štvrtok", "piatok", "sobotu", "nedeľu")

    private fun numDate(d: LocalDate) = "${d.dayOfMonth}. ${d.monthValue}. ${d.year}"

    /**
     * Jeden krátky riadok pod „Opakovať“ (len keď sa opakuje): „Pripomenie každý utorok od 1. 12. 2026“,
     * „Opakuje sa každú stredu a piatok od …“, „… každý mesiac 31. dňa (v kratšom mesiaci posledný deň) …“.
     * „Pripomenie“ len keď príde pripomienka v deň výskytu ([sameDayReminder]); inak „Opakuje sa“.
     * Starý „každý rok“ (bez rp) nemá „od“ – rok začiatku sa neukladá.
     */
    fun repeatSummary(f: RepeatForm, start: LocalDate, sameDayReminder: Boolean): String? {
        if (f.kind == RepeatKind.NONE) return null
        val rule = repeatFrom(f, start)
        val unit = rule?.unit ?: RepeatUnit.YEAR
        val n = rule?.every ?: 1
        val first = rule?.let { Recur.next(start, it, start) } ?: start
        val what = when (unit) {
            RepeatUnit.DAY -> if (n == 1) "každý deň" else everyPrefix(n).lowercase() + " $n " + unitWord(unit, n)
            RepeatUnit.WEEK -> {
                val days = rule!!.weekdays.ifEmpty { listOf(first.dayOfWeek.value) }.sorted()
                val names = days.map { WD_ACC[it - 1] }
                val list = if (names.size == 1) names[0] else names.dropLast(1).joinToString(", ") + " a " + names.last()
                if (n == 1) (if (days.first() in setOf(3, 6, 7)) "každú " else "každý ") + list
                else everyPrefix(n).lowercase() + " $n " + unitWord(unit, n) + " v " + list
            }
            RepeatUnit.MONTH -> (if (n == 1) "každý mesiac" else everyPrefix(n).lowercase() + " $n " + unitWord(unit, n)) +
                " ${start.dayOfMonth}. dňa" + if (start.dayOfMonth > 28) " (v kratšom mesiaci posledný deň)" else ""
            RepeatUnit.YEAR -> (if (n == 1) "každý rok" else everyPrefix(n).lowercase() + " $n " + unitWord(unit, n)) +
                " " + Events.dateText(start)
        }
        val from = if (rule != null) " od ${numDate(first)}" else ""
        val until = rule?.until?.let { " do ${numDate(it)}" } ?: ""
        return (if (sameDayReminder) "Pripomenie " else "Opakuje sa ") + what + from + until
    }

    /** Nadpis pripomienky: pri opakovaní je jasné, že platí pre každý výskyt. */
    fun remindTitle(repeating: Boolean): String = if (repeating) "Pripomienka (pri každom opakovaní)" else "Pripomienka"

    /** Text čipu dennej pripomienky: „V ten deň“, „1 deň vopred“, „1 týždeň vopred“. */
    fun offsetChip(off: Int): String = Events.offsetPhrase(off).replaceFirstChar { it.uppercase() }

    /** Jednotka pri „Vlastné“ v správnom tvare: „dní“, „týždne“, „mesiacov“… */
    fun unitWord(u: RepeatUnit, n: Int): String = when (u) {
        RepeatUnit.DAY -> if (n == 1) "deň" else if (n in 2..4) "dni" else "dní"
        RepeatUnit.WEEK -> if (n == 1) "týždeň" else if (n in 2..4) "týždne" else "týždňov"
        RepeatUnit.MONTH -> if (n == 1) "mesiac" else if (n in 2..4) "mesiace" else "mesiacov"
        RepeatUnit.YEAR -> if (n == 1) "rok" else if (n in 2..4) "roky" else "rokov"
    }

    /**
     * Najbližší čas pripomienky pre udalosť s konkrétnym časom ([remindMin] >= 0, nie celý deň).
     * Ročné udalosti po tohtoročnom výskyte skúšajú budúci rok.
     */
    fun nextTimedAt(e: EventItem, now: LocalDateTime): LocalDateTime? {
        if (e.deleted || e.startMin < 0 || e.remindMin < 0) return null
        fun at(occ: LocalDate): LocalDateTime {
            val start = occ.atTime(LocalTime.of((e.startMin / 60).coerceIn(0, 23), (e.startMin % 60).coerceIn(0, 59)))
            return start.minusMinutes(e.remindMin.toLong())
        }
        // opakovaná udalosť: prvý výskyt, ktorého pripomienka je ešte pred nami (pri dennom opakovaní a „1 deň vopred“
        // je to zajtrajší výskyt); jednorazová len jej jediný výskyt
        var from = now.toLocalDate()
        repeat(8) {
            val occ = Events.occurrence(e, from) ?: return null
            val t = at(occ)
            if (t.isAfter(now)) return t
            if (!Events.repeats(e)) return null
            from = occ.plusDays(1)
        }
        return null
    }

    fun nextTimed(events: List<EventItem>, now: LocalDateTime): LocalDateTime? =
        events.mapNotNull { nextTimedAt(it, now) }.minOrNull()

    /** Kľúč vypálenej časovanej pripomienky, aby neprišla znova. */
    fun timedKey(e: EventItem, occ: LocalDate): String = "${e.id}|t|${e.remindMin}|$occ"

    /** Splatná časovaná pripomienka s dátumom výskytu (aj včerajším po polnoci do 3:00). */
    data class TimedDue(val event: EventItem, val occurrence: LocalDate, val key: String)

    /**
     * Časované pripomienky, ktoré už mali prísť ([now] je po čase pripomienky) a ešte nie sú vo [fired].
     * Dočasné dobehnutie: do konca dňa výskytu + 3 hodiny.
     */
    fun dueTimed(events: List<EventItem>, now: LocalDateTime, fired: Set<String>): List<TimedDue> {
        val out = ArrayList<TimedDue>()
        for (e in events) {
            if (e.deleted || e.startMin < 0 || e.remindMin < 0) continue
            val today = now.toLocalDate()
            // výskyty od včera (dobehnutie do 3:00) po deň, na ktorý môže dnes pripadnúť pripomienka vopred
            val ahead = (e.remindMin / (24 * 60)).toLong() + 1
            val candidates = Events.occurrencesBetween(e, today.minusDays(1), today.plusDays(ahead), max = 16)
            for (occ in candidates) {
                val start = occ.atTime(LocalTime.of((e.startMin / 60).coerceIn(0, 23), (e.startMin % 60).coerceIn(0, 59)))
                val at = start.minusMinutes(e.remindMin.toLong())
                val until = occ.plusDays(1).atStartOfDay().plusHours(3)
                if (!at.isAfter(now) && now.isBefore(until)) {
                    val key = timedKey(e, occ)
                    if (key !in fired) out += TimedDue(e, occ, key)
                }
            }
        }
        return out
    }

    /** Ďalší budík: denný čas pripomienok alebo bližšia časovaná pripomienka. */
    fun nextAlarm(events: List<EventItem>, now: LocalDateTime, daily: LocalTime): LocalDateTime {
        val dailyAt = Events.nextCheck(now, daily)
        val timed = nextTimed(events, now) ?: return dailyAt
        return if (timed.isBefore(dailyAt)) timed else dailyAt
    }

    /** Prečo sa formulár ešte nemá zapísať. Iné polia (časy, pripomienka, skryté „pre koho“) uloženie neblokujú. */
    enum class EventFormIssue { NONE, NEED_NAME }

    /**
     * Druh vo formulári (1.69.7). Uložené typy sú len Udalosť a Narodeniny – Meniny nie sú samostatný záznam
     * (patria k narodeninám ako druhý dátum). Výročie ani iný typ v dátach nie je.
     */
    enum class EventType(val label: String) {
        EVENT("Udalosť"),
        BIRTHDAY("Narodeniny"),
    }

    fun eventType(e: EventItem?): EventType = if (e?.birthday == true) EventType.BIRTHDAY else EventType.EVENT

    /** Text v riadku Typ; pri odvodených meninách (neukladajú sa samy) „Meniny“. */
    fun typeLabel(e: EventItem?, type: EventType = eventType(e)): String =
        if (e?.isMeniny == true) "Meniny" else type.label

    /** Zmena typa pri úprave: odvodené meniny patria k narodeninám, typ sa nedá zmeniť. */
    fun typeLocked(e: EventItem?): Boolean = e?.isMeniny == true

    fun typeLockNote(e: EventItem?): String? =
        if (e?.isMeniny == true)
            "Tieto meniny patria k narodeninám. Typ sa tu meniť nedá — uprav narodeniny tejto osoby."
        else null

    /** Prepnúť typ: názov a dátum ostávajú. Pri narodeninách vždy celý deň a každý rok (opakovanie sa pri zápise ignoruje). */
    fun draftWithType(d: EventDraft, type: EventType): EventDraft = when (type) {
        EventType.BIRTHDAY -> d.copy(birthday = true, allDay = true, yearly = true)
        EventType.EVENT -> d.copy(birthday = false)
    }

    /** Stav formulára Nová / Upraviť udalosť (bez Androidu, testovateľné). */
    data class EventDraft(
        val name: String,
        val birthday: Boolean = false,
        val yearKnown: Boolean = false,
        val birthYear: Int = 0,
        val date: LocalDate,
        val yearly: Boolean = false,
        val allDay: Boolean = true,
        val startMin: Int = 14 * 60,
        val endMin: Int = 15 * 60,
        val offsets: List<Int> = listOf(0),
        val remindMin: Int = 60,
        val meninyOn: Boolean = false,
        val meninyMonth: Int = 0,
        val meninyDay: Int = 0,
        val color: String = "amber",
        val allAudience: Boolean = true,
        val selectedIds: Set<String> = emptySet(),
        val legacyPartner: Boolean = false,
        val existingOwnerId: String? = null,
        /** 1.69.5: opakovanie (pri narodeninách sa ignoruje – vždy každý rok). */
        val repeat: RepeatForm? = null,
    )

    fun formIssue(draft: EventDraft): EventFormIssue =
        if (Events.clean(draft.name).isEmpty()) EventFormIssue.NEED_NAME else EventFormIssue.NONE

    /** Text pre pole názvu / mena, keď uloženie ešte nie je možné. */
    fun formHint(draft: EventDraft): String? = when (formIssue(draft)) {
        EventFormIssue.NEED_NAME -> if (draft.birthday) "Zadaj meno" else "Zadaj názov"
        EventFormIssue.NONE -> null
    }

    /**
     * Zostaví [EventItem] z formulára. Pri jedinom členovi domácnosti (skryté „Pre koho“)
     * ostáva výber „všetci“ / both. Časovaná udalosť má prázdne denné offsety (platí len [EventItem.remindMin]).
     */
    fun buildEvent(draft: EventDraft, myId: String, people: List<HousePerson>, nowMs: Long, id: String): EventItem {
        val owner = draft.existingOwnerId?.ifBlank { myId } ?: myId
        val (aud, aids) = encodeAudience(
            AudienceSel(draft.allAudience, draft.selectedIds, draft.legacyPartner),
            owner,
            people,
        )
        // [EventDraft.repeat] null = starý formulár (len prepínač „každý rok“)
        val rule = if (draft.birthday) null else draft.repeat?.let { repeatFrom(it, draft.date) }
        val yearly = draft.birthday || if (draft.repeat != null) repeatYearly(draft.repeat) else draft.yearly
        // začiatok = prvý skutočný výskyt (napr. začiatok v stredu, opakovanie len v pondelok → najbližší pondelok),
        // aby starší telefón, ktorý vidí len jednorazovú udalosť, ukázal skutočný deň
        val date = rule?.let { Recur.next(draft.date, it, draft.date) } ?: draft.date
        return EventItem(
            id = id,
            name = Events.clean(draft.name),
            birthday = draft.birthday,
            year = when {
                draft.birthday && draft.yearKnown -> draft.birthYear
                draft.birthday -> 0
                rule != null -> date.year
                yearly -> 0
                else -> date.year
            },
            month = date.monthValue,
            day = date.dayOfMonth,
            yearly = yearly,
            offsets = if (draft.allDay || draft.birthday) draft.offsets.distinct().sortedDescending() else emptyList(),
            meninyMonth = if (draft.birthday && draft.meninyOn) draft.meninyMonth else 0,
            meninyDay = if (draft.birthday && draft.meninyOn) draft.meninyDay else 0,
            startMin = if (draft.allDay || draft.birthday) -1 else draft.startMin,
            endMin = if (draft.allDay || draft.birthday) -1 else draft.endMin.coerceAtLeast(draft.startMin),
            color = draft.color,
            audience = aud,
            ownerId = owner,
            updatedAt = nowMs,
            deleted = false,
            remindMin = if (draft.allDay || draft.birthday) -1 else draft.remindMin,
            deviceId = myId,
            audienceIds = aids,
            repeat = rule,
        )
    }
}
