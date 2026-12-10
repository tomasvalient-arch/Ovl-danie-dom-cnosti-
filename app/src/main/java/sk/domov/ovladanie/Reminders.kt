package sk.domov.ovladanie

import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

/*
 * Pripomienky (od 1.74.0) – „nezabudni urobiť X“ medzi členmi domácnosti, mimo kalendára. Čistý Kotlin bez Androidu
 * (tools/RemindersTest.kt). Spoločné pripomienky sa synchronizujú ako nákup (HouseSync, druh „remind“, LWW + tombstone),
 * súkromné ([Reminder.mine]) ostávajú len v tomto telefóne. Opakovanie zámerne nie je (na to je kalendár).
 *
 * Od 1.75.0 jedna voľba „Pre koho“ s tromi významami (dáta ostali rovnaké, staršie verzie appky im rozumejú):
 *  - Pre mňa      = [Reminder.mine] – súkromná, len tento telefón, nesynchronizuje sa;
 *  - Pre [člena]  = [Reminder.forIds] = [id člena] – synchronizuje sa, upozorní a odškrtne ju len on, autor vidí stav;
 *  - Pre oboch / Pre všetkých = [Reminder.forIds] prázdne – synchronizuje sa, upozorní všetkých, odškrtne ktokoľvek.
 * Obrazovka: „Moje úlohy“ ([isForMe]), „Zadané pre …“ ([assignedByMe]) a „Hotové“. Spoločná pripomienka „pre seba“
 * z 1.74.0 sa pri prvom spustení zmení na súkromnú ([migrate]).
 */

/** Kedy pripomenúť: bez termínu, v konkrétny čas, alebo keď domov príde ktokoľvek z domácnosti. */
enum class RemindWhen(val code: String, val title: String) {
    NONE("", "Bez termínu"),
    TIME("t", "Čas"),
    HOME("h", "Keď niekto príde domov");

    companion object {
        fun from(raw: String?): RemindWhen = entries.firstOrNull { it.code == raw && it != NONE } ?: NONE
    }
}

/** Sekcie obrazovky Pripomienky (od 1.75.0). [assigned] = pre koho (id členov) → pripomienky, ktoré som im zadal(a). */
data class RemindSections(
    val mine: List<Reminder>,
    val assigned: List<Pair<List<String>, List<Reminder>>>,
    val done: List<Reminder>,
) {
    val isEmpty: Boolean get() = mine.isEmpty() && assigned.isEmpty() && done.isEmpty()
    val all: List<Reminder> get() = mine + assigned.flatMap { it.second } + done
}

/**
 * Jedna pripomienka. [forIds] prázdne = pre všetkých v domácnosti, inak konkrétni členovia (id telefónov).
 * [mine] = súkromná, len v tomto telefóne (nesynchronizuje sa, ako „Môj“ nákup). [dueAt] platí pri [RemindWhen.TIME].
 */
data class Reminder(
    val id: String,
    val text: String,
    val done: Boolean = false,
    val addedAt: Long = 0L,
    val doneAt: Long = 0L,
    val byId: String = "",
    val byName: String = "",
    val forIds: List<String> = emptyList(),
    val whenKind: RemindWhen = RemindWhen.NONE,
    val dueAt: Long = 0L,
    val important: Boolean = false,
    val doneById: String = "",
    val doneByName: String = "",
    val updatedAt: Long = 0L,
    val deleted: Boolean = false,
    val deviceId: String = "",
    val mine: Boolean = false,
)

/** Zmena od iného telefónu, z ktorej sa robí upozornenie alebo banner. */
data class RemindChange(val kind: Kind, val id: String, val text: String, val actorId: String, val actorName: String, val at: Long) {
    enum class Kind(val code: String) { ADDED("a"), DONE("d") }
}

object Reminders {
    const val MAX_ITEMS = 200
    const val MAX_TEXT = 120
    /** Ako dlho po termíne sa zmeškaná pripomienka ešte pošle (napr. vypnutý telefón). Staršie sa ticho preskočia. */
    const val LATE_MS = 24L * 60 * 60 * 1000

    fun clean(text: String): String =
        text.trim().replace(Regex("\\s+"), " ").take(MAX_TEXT).trim().replaceFirstChar { it.uppercase() }

    // ------------------------------------------------------------------ pre koho (od 1.75.0)

    /** Voľba v okne: [ME] súkromná, [ALL] pre oboch / všetkých, inak id člena. */
    const val FOR_ME = "m"
    const val FOR_ALL = "*"

    /**
     * Je to moja úloha (sekcia „Moje úlohy“, karta Domov, Dnes, widget, upozornenia v čase a pri príchode)?
     * Súkromná, pre všetkých, alebo zadaná mne.
     */
    fun isForMe(r: Reminder, selfId: String): Boolean = r.mine || r.forIds.isEmpty() || selfId in r.forIds

    /** Zadal(a) som ju niekomu inému (sekcia „Zadané pre …“) – vidím stav, ale odškrtne ju on. */
    fun assignedByMe(r: Reminder, selfId: String): Boolean =
        !r.mine && r.byId.isNotBlank() && r.byId == selfId && r.forIds.isNotEmpty() && selfId !in r.forIds

    /** Odškrtnúť smie len ten, pre koho je (pri „pre oboch“ ktokoľvek, súkromnú ja). */
    fun canTick(r: Reminder, selfId: String): Boolean = isForMe(r, selfId)

    /**
     * Odstrániť smie autor (a súkromnú ja), pri „pre oboch / všetkých“ ktokoľvek (spoločný zoznam). Pripomienku, ktorú mi
     * zadal iný, neodstránim – odškrtnem ju (hotovú už áno, napr. Vymazať hotové).
     */
    fun canDelete(r: Reminder, selfId: String): Boolean = canChangeFor(r, selfId) || r.forIds.isEmpty() || r.done

    /** Pre koho mení len autor (súkromnú vždy ja). Ostatné (text, kedy, dôležitosť) môže upraviť aj ten, komu je určená. */
    fun canChangeFor(r: Reminder, selfId: String): Boolean = r.mine || r.byId.isBlank() || r.byId == selfId

    /** Voľba „Pre koho“ uloženej pripomienky (pre okno). Spoločná „pre seba“ z 1.74.0 = Pre mňa. */
    fun targetOf(r: Reminder, selfId: String): String = when {
        r.mine -> FOR_ME
        r.forIds.isEmpty() -> FOR_ALL
        r.forIds.size == 1 && r.forIds[0] == selfId && r.byId == selfId -> FOR_ME
        else -> r.forIds.firstOrNull { it != selfId } ?: r.forIds.first()
    }

    /** Nastaví voľbu „Pre koho“ do pripomienky (nič iné nemení). */
    fun withTarget(r: Reminder, target: String): Reminder = when (target) {
        FOR_ME -> r.copy(mine = true, forIds = emptyList())
        FOR_ALL, "" -> r.copy(mine = false, forIds = emptyList())
        else -> r.copy(mine = false, forIds = listOf(target))
    }

    /** „Pre oboch“ pri jednom ďalšom členovi, inak „Pre všetkých“. [people] vrátane mňa. */
    fun everyoneLabel(people: List<Calendar.HousePerson>): String =
        if (people.count { !it.self } == 1) "Pre oboch" else "Pre všetkých"

    /** Všetky viditeľné pripomienky rozdelené do sekcií; prázdne sekcie sa nevrátia. */
    fun sections(items: List<Reminder>, selfId: String): RemindSections {
        val live = items.filter { !it.deleted }
        val mineAll = live.filter { isForMe(it, selfId) }
        val assigned = live.filter { assignedByMe(it, selfId) }
            .groupBy { it.forIds.sorted() }
            .map { (ids, list) -> ids to (arrange(list.filter { !it.done }) + arrange(list.filter { it.done })) }
            .sortedBy { it.first.joinToString(",") }
        return RemindSections(
            mine = arrange(mineAll.filter { !it.done }),
            assigned = assigned,
            done = arrange(mineAll.filter { it.done }),
        )
    }

    /**
     * Úlohy pre kartu Dnes a widget Dnes (od 1.75.1) – moje otvorené úlohy (súkromné, pre oboch, zadané mne):
     * najprv s termínom dnes alebo zmeškaným, potom bez termínu (aj „keď niekto príde domov“). Úlohy s termínom po dnešku
     * a tie, čo som zadal(a) iným, tu nie sú. V každej skupine je dôležité hore (s termínom potom podľa času,
     * bez termínu podľa toho, čo pribudlo naposledy).
     */
    fun dnesTasks(items: List<Reminder>, selfId: String, today: LocalDate, zone: ZoneId = ZoneId.systemDefault()): List<Reminder> {
        val open = items.filter { !it.deleted && !it.done && isForMe(it, selfId) }
        val timed = open.filter { it.whenKind == RemindWhen.TIME && it.dueAt > 0L }
        val due = timed.filter { dueToday(it, today, zone) }
            .sortedWith(compareByDescending<Reminder> { it.important }.thenBy { it.dueAt })
        val undated = open.filter { it !in timed }
            .sortedWith(compareByDescending<Reminder> { it.important }.thenByDescending { it.addedAt })
        return due + undated
    }

    /** Riadky sekcie Pripomienky vo widgete: nadpis s počtom a najviac [slots] riadkov (posledný „+N ďalších“, ak sa nezmestia). */
    data class WidgetRemind(val header: String, val lines: List<String>)

    fun widgetRows(items: List<Reminder>, selfId: String, today: LocalDate, now: Long, slots: Int, zone: ZoneId = ZoneId.systemDefault()): WidgetRemind? {
        val tasks = dnesTasks(items, selfId, today, zone)
        if (tasks.isEmpty()) return null
        val n = slots.coerceAtLeast(1)
        fun line(r: Reminder): String {
            val w = whenText(r, now, zone)?.removePrefix("dnes ")
            return if (w == null) r.text else "${r.text} · $w"
        }
        val lines = when {
            tasks.size <= n -> tasks.map(::line)
            n == 1 -> listOf(line(tasks[0]) + " · +${tasks.size - 1}")
            else -> tasks.take(n - 1).map(::line) + "+${tasks.size - (n - 1)} ďalších"
        }
        return WidgetRemind("Pripomienky · ${tasks.size}", lines)
    }

    /**
     * Rozdelenie riadkov widgetu: (riadky kalendára, riadky sekcie Pripomienky vrátane nadpisu). Pripomienky majú prednosť
     * (nadpis a aspoň 1 úloha), kalendáru zostane aspoň 1 riadok; čo kalendár nevyužije, dostanú pripomienky.
     * Najviac 4 riadky kalendára a nadpis + 4 úlohy.
     */
    fun widgetSplit(budget: Int, calendarLines: Int, tasks: Int): Pair<Int, Int> {
        val b = budget.coerceAtLeast(3)
        val calMax = calendarLines.coerceIn(0, 4)
        if (tasks <= 0) return minOf(calMax, b) to 0
        val want = minOf(1 + tasks, 5)
        var rem = minOf(want, maxOf(2, (b + 1) / 2))
        var cal = minOf(calMax, b - rem)
        if (calMax > 0 && cal < 1) { cal = 1; rem = b - 1 }
        rem = minOf(want, rem + (b - cal - rem))
        return cal to maxOf(rem, 2)
    }

    /** „pre oboch“, „pre všetkých“, „pre teba“, „pre Janu“, „súkromná“. */
    fun forText(r: Reminder, selfId: String, people: List<Calendar.HousePerson>): String {
        if (r.mine) return "súkromná · len v tomto telefóne"
        if (r.forIds.isEmpty()) return everyoneLabel(people).replaceFirstChar { it.lowercase() }
        if (r.forIds.size == 1 && r.forIds[0] == selfId) return "pre teba"
        val names = r.forIds.map { id -> if (id == selfId) "teba" else accusative(people.firstOrNull { it.id == id }?.name ?: "člena") }
        return "pre " + names.joinToString(", ")
    }

    /** Ženské mená na spoluhlásku – v 2. a 4. páde sa nemenia. */
    private val FEMININE_CONSONANT = setOf(
        "ester", "dagmar", "miriam", "ingrid", "karin", "edit", "judit", "ruth", "noemi", "agnes", "beatrix", "ivett", "nikol", "rachel",
    )
    private val IRREGULAR = mapOf("peter" to "Petra", "pavel" to "Pavla", "karel" to "Karla", "alexander" to "Alexandra")
    private val SOFT = "cčďjľňšťžiíCČĎJĽŇŠŤŽ"

    private fun declinable(n: String): Boolean = n.length > 1 && n.first().isUpperCase() && n.all { it.isLetter() }

    /** 4. pád mena: „Jana“ → „Janu“, „Tomáš“ → „Tomáša“, „Marek“ → „Marka“; viacslovné a neznáme ostanú. */
    fun accusative(name: String): String {
        val n = name.trim()
        if (!declinable(n)) return n
        val low = n.lowercase()
        IRREGULAR[low]?.let { return it }
        if (low in FEMININE_CONSONANT) return n
        return when {
            low.endsWith("a") -> n.dropLast(1) + "u"
            low.endsWith("o") -> n.dropLast(1) + "a"
            low.endsWith("ek") -> n.dropLast(2) + "ka"
            low.last() in "bcčdďfghjklľmnňpqrsštťvwxzž" -> n + "a"
            else -> n
        }
    }

    /** 2. pád mena: „Jana“ → „Jany“, „Lucia“ → „Lucie“, „Tomáš“ → „Tomáša“. */
    fun genitive(name: String): String {
        val n = name.trim()
        if (!declinable(n)) return n
        val low = n.lowercase()
        if (low.endsWith("a")) {
            val prev = n.getOrNull(n.length - 2)
            return n.dropLast(1) + if (prev != null && prev in SOFT) "e" else "y"
        }
        return accusative(n)
    }

    /** „od teba“ / „od Jany“ / „od Tomáša“. */
    fun byText(r: Reminder, selfId: String): String {
        if (r.mine || r.byId == selfId) return "od teba"
        val n = r.byName.trim()
        if (n.isEmpty()) return ""
        return "od " + genitive(n)
    }

    /**
     * Riadok pod textom v sekcii Moje úlohy: súkromná „súkromná · len v tomto telefóne“, pre oboch „pre oboch · od Jany“,
     * zadaná mne „od Jany“.
     */
    fun metaText(r: Reminder, selfId: String, people: List<Calendar.HousePerson>): String {
        if (r.mine) return forText(r, selfId, people)
        if (r.forIds.isNotEmpty() && selfId in r.forIds) {
            return if (r.byId == selfId) "pre teba" else byText(r, selfId)
        }
        return listOf(forText(r, selfId, people), byText(r, selfId)).filter { it.isNotEmpty() }.joinToString(" · ")
    }

    /** Stav pripomienky, ktorú som zadal(a) inému: bez rodu, appka nepozná pohlavie členov. */
    fun assignedStatus(r: Reminder, now: Long, zone: ZoneId = ZoneId.systemDefault()): String =
        if (r.done) "✓ splnené" + (if (r.doneAt > 0) " " + dueText(r.doneAt, now, zone) else "") else "ešte nesplnené"

    /** Nadpis sekcie „Zadané pre Janu“ (viac ľudí: „Zadané pre Janu, Petra“). */
    fun assignedTitle(ids: List<String>, people: List<Calendar.HousePerson>): String =
        "Zadané pre " + Calendar.namesFor(ids, people).joinToString(", ") { accusative(it) }

    // ------------------------------------------------------------------ termín

    /** Čip termínu: „dnes 18:00“, „zajtra 7:30“, „po 12.12. 9:00“, „keď niekto príde domov“, null = bez termínu. */
    fun whenText(r: Reminder, now: Long, zone: ZoneId = ZoneId.systemDefault()): String? = when (r.whenKind) {
        RemindWhen.NONE -> null
        RemindWhen.HOME -> "keď niekto príde domov"
        RemindWhen.TIME -> if (r.dueAt <= 0L) null else dueText(r.dueAt, now, zone)
    }

    fun dueText(at: Long, now: Long, zone: ZoneId = ZoneId.systemDefault()): String {
        val t = Instant.ofEpochMilli(at).atZone(zone)
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        val d = t.toLocalDate()
        val clock = String.format(java.util.Locale.ROOT, "%d:%02d", t.hour, t.minute)
        val day = when (d) {
            today -> "dnes"
            today.plusDays(1) -> "zajtra"
            today.minusDays(1) -> "včera"
            else -> "${WEEKDAYS[d.dayOfWeek.value - 1]} ${d.dayOfMonth}.${d.monthValue}."
        }
        return "$day $clock"
    }

    private val WEEKDAYS = listOf("po", "ut", "st", "št", "pi", "so", "ne")

    /** Termín už prešiel (a pripomienka nie je hotová)? */
    fun overdue(r: Reminder, now: Long): Boolean = !r.done && r.whenKind == RemindWhen.TIME && r.dueAt in 1..now

    /** Termín je dnes alebo už prešiel – pre kartu Dnes a widget. */
    fun dueToday(r: Reminder, today: LocalDate, zone: ZoneId = ZoneId.systemDefault()): Boolean {
        if (r.done || r.deleted || r.whenKind != RemindWhen.TIME || r.dueAt <= 0L) return false
        return !Instant.ofEpochMilli(r.dueAt).atZone(zone).toLocalDate().isAfter(today)
    }

    // ------------------------------------------------------------------ zmeny zoznamu

    fun add(items: List<Reminder>, r: Reminder): List<Reminder> {
        val text = clean(r.text)
        if (text.isEmpty()) return items
        if (items.count { !it.deleted && it.mine == r.mine } >= MAX_ITEMS) return items
        return items.filter { it.id != r.id } + r.copy(text = text)
    }

    fun newReminder(
        text: String,
        now: Long,
        byId: String,
        byName: String,
        mine: Boolean = false,
        forIds: List<String> = emptyList(),
        whenKind: RemindWhen = RemindWhen.NONE,
        dueAt: Long = 0L,
        important: Boolean = false,
        id: String = UUID.randomUUID().toString(),
    ): Reminder = Reminder(
        id = id, text = clean(text), addedAt = now, byId = byId, byName = byName,
        forIds = if (mine) emptyList() else forIds.filter { it.isNotBlank() }.distinct().sorted(),
        whenKind = whenKind, dueAt = if (whenKind == RemindWhen.TIME) dueAt else 0L,
        important = important, updatedAt = now, deviceId = byId, mine = mine,
    )

    /**
     * Uloženie z okna „Upraviť“ (od 1.75.0): text, kedy, dôležitosť a – len autor – pre koho. Zmena súkromná ↔ spoločná
     * ide cez [move] ([newId] = id súkromnej kópie). [selfId] = tento telefón (autor úpravy).
     */
    fun save(items: List<Reminder>, updated: Reminder, now: Long, selfId: String, newId: () -> String = { UUID.randomUUID().toString() }): List<Reminder> {
        val before = items.firstOrNull { it.id == updated.id && !it.deleted } ?: return items
        val target = if (canChangeFor(before, selfId)) updated else updated.copy(mine = before.mine, forIds = before.forIds)
        // byId / byName / pridané ostávajú pôvodné (autor sa úpravou nemení)
        val next = target.copy(byId = before.byId, byName = before.byName, addedAt = before.addedAt)
        if (before.mine == next.mine) return edit(items, next, now, selfId)
        val nid = if (before.mine) before.id else newId()
        return edit(move(items, before.id, now, selfId) { nid }, next.copy(id = nid), now, selfId)
    }

    /** Uloží úpravu (text, pre koho, termín, dôležitosť). Súkromná ↔ spoločná: pozri [move]. */
    fun edit(items: List<Reminder>, updated: Reminder, now: Long, deviceId: String): List<Reminder> {
        val text = clean(updated.text)
        if (text.isEmpty()) return items
        return items.map {
            if (it.id == updated.id && !it.deleted) updated.copy(
                text = text,
                forIds = if (updated.mine) emptyList() else updated.forIds.filter { f -> f.isNotBlank() }.distinct().sorted(),
                dueAt = if (updated.whenKind == RemindWhen.TIME) updated.dueAt else 0L,
                updatedAt = now, deviceId = deviceId,
            ) else it
        }
    }

    /** Odškrtnutie / vrátenie; [byId] je ten, kto ťuká – pripomienku zadanú inému nezmení (pozri [canTick]). */
    fun toggle(items: List<Reminder>, id: String, now: Long, deviceId: String, byId: String, byName: String): List<Reminder> =
        items.map {
            if (it.id == id && !it.deleted && canTick(it, byId)) {
                if (it.done) it.copy(done = false, doneAt = 0L, doneById = "", doneByName = "", updatedAt = now, deviceId = deviceId)
                else it.copy(done = true, doneAt = now, doneById = byId, doneByName = byName, updatedAt = now, deviceId = deviceId)
            } else it
        }

    fun tombstone(items: List<Reminder>, id: String, now: Long, deviceId: String): List<Reminder> =
        items.map { if (it.id == id && !it.deleted) it.copy(deleted = true, updatedAt = now, deviceId = deviceId) else it }

    /** „Vymazať hotové“ v zobrazených pripomienkach ([ids]). */
    fun tombstoneDone(items: List<Reminder>, ids: Set<String>, now: Long, deviceId: String): List<Reminder> =
        items.map { if (!it.deleted && it.done && it.id in ids) it.copy(deleted = true, updatedAt = now, deviceId = deviceId) else it }

    /** „Späť“ po odstránení. */
    fun restore(items: List<Reminder>, r: Reminder, now: Long, deviceId: String): List<Reminder> = when {
        items.any { it.id == r.id && !it.deleted } -> items
        items.any { it.id == r.id } -> items.map { if (it.id == r.id) r.copy(deleted = false, updatedAt = now, deviceId = deviceId) else it }
        else -> items + r.copy(deleted = false, updatedAt = now, deviceId = deviceId)
    }

    /**
     * Súkromná → spoločná: to isté id, odteraz sa synchronizuje (pre všetkých). Spoločná → súkromná: pôvodné id dostane
     * tombstone (zmizne aj druhým) a v telefóne vznikne súkromná kópia s novým id.
     */
    fun move(items: List<Reminder>, id: String, now: Long, deviceId: String, newId: () -> String = { UUID.randomUUID().toString() }): List<Reminder> {
        val r = items.firstOrNull { it.id == id && !it.deleted } ?: return items
        return if (r.mine) items.map { if (it.id == id) it.copy(mine = false, forIds = emptyList(), updatedAt = now, deviceId = deviceId) else it }
        else tombstone(items, id, now, deviceId) + r.copy(id = newId(), mine = true, forIds = emptyList(), updatedAt = now, deviceId = deviceId)
    }

    /** Poradie: otvorené (dôležité, potom podľa termínu, potom najnovšie), za nimi hotové (naposledy hotové hore). */
    fun arrange(items: List<Reminder>): List<Reminder> {
        val open = items.filter { !it.deleted && !it.done }.sortedWith(
            compareByDescending<Reminder> { it.important }
                .thenBy { if (it.whenKind == RemindWhen.TIME && it.dueAt > 0) it.dueAt else Long.MAX_VALUE }
                .thenByDescending { it.addedAt },
        )
        return open + items.filter { !it.deleted && it.done }.sortedByDescending { it.doneAt }
    }

    fun openCount(items: List<Reminder>): Int = items.count { !it.deleted && !it.done }

    /** 1 pripomienka, 2–4 pripomienky, 5 a viac pripomienok. */
    fun countText(n: Int): String = when {
        n == 1 -> "1 pripomienka"
        n in 2..4 -> "$n pripomienky"
        else -> "$n pripomienok"
    }

    /** Podnadpis obrazovky: „3 otvorené · 1 hotová“. */
    fun subtitle(items: List<Reminder>): String {
        val live = items.filter { !it.deleted }
        if (live.isEmpty()) return "Nič na pripomenutie"
        val open = live.count { !it.done }
        val done = live.size - open
        val o = when (open) { 0 -> "Všetko hotové"; 1 -> "1 otvorená"; in 2..4 -> "$open otvorené"; else -> "$open otvorených" }
        val d = when (done) { 0 -> ""; 1 -> " · 1 hotová"; in 2..4 -> " · $done hotové"; else -> " · $done hotových" }
        return o + d
    }

    /** Text na karte Domov vpravo: „2 pre teba“ / „Nič“. */
    fun homeText(items: List<Reminder>, selfId: String): String {
        val mine = myOpen(items, selfId).size
        return if (mine == 0) "Nič netreba" else "$mine pre teba"
    }

    /** Moje otvorené úlohy v poradí obrazovky (karta Domov, súčet) – bez tých, ktoré som zadal(a) iným. */
    fun myOpen(items: List<Reminder>, selfId: String): List<Reminder> =
        arrange(items.filter { !it.deleted && !it.done && isForMe(it, selfId) })

    /** Spoločné pripomienky (aj tombstone) do synchronizácie; súkromné nikdy. */
    fun forSync(items: List<Reminder>): List<Reminder> = items.filter { !it.mine }

    /** Výsledok zlúčenia: nový zoznam, zmeny na upozornenie, či sa niečo zmenilo. */
    data class Merge(val items: List<Reminder>, val changes: List<RemindChange>, val changed: Boolean)

    /**
     * Last-writer-wins zlúčenie príchodzích spoločných pripomienok (HouseSync). Súkromná s rovnakým id sa neprepisuje,
     * príchodzia je vždy spoločná. Tombstone staršie ako [HouseSync.TOMBSTONE_MS] sa odpratajú. Vráti aj zmeny od iných
     * telefónov, z ktorých sa robí upozornenie ([change]).
     */
    fun mergeIncoming(local: List<Reminder>, incoming: List<Reminder>, selfId: String, now: Long): Merge {
        val keep = LinkedHashMap<String, Reminder>()
        local.forEach { keep[it.id] = it }
        val changes = ArrayList<RemindChange>()
        var changed = false
        for (raw in incoming) {
            if (raw.id.isBlank()) continue
            val item = raw.copy(mine = false)
            val existing = keep[item.id]
            if (existing != null && existing.mine) continue
            if (existing == null || HouseSync.incomingWins(existing.updatedAt, existing.deviceId, item.updatedAt, item.deviceId)) {
                if (existing != item) {
                    keep[item.id] = item
                    changed = true
                    change(existing, item, selfId, now)?.let { changes += it }
                }
            }
        }
        if (!changed) return Merge(local, emptyList(), false)
        val pruned = keep.values.filter { !it.deleted || now - it.updatedAt < HouseSync.TOMBSTONE_MS }
        return Merge(pruned, changes, true)
    }

    // ------------------------------------------------------------------ prechod z 1.74.0

    /** Id súkromnej kópie po prechode (stále rovnaké – opakovaný prechod nevytvorí druhú kópiu). */
    fun migratedId(id: String): String = "m-$id"

    /** Spoločná pripomienka „pre seba“ z 1.74.0, ktorú som pridal(a) ja – od 1.75.0 je to „Pre mňa“ (súkromná). */
    fun needsMigration(r: Reminder, selfId: String): Boolean =
        !r.deleted && !r.mine && selfId.isNotBlank() && r.byId == selfId && r.forIds == listOf(selfId)

    /**
     * Prechod na 1.75.0 (aj opakovane, napr. keď ju starší telefón znova pošle): spoločná „pre seba“ dostane tombstone
     * (zmizne aj z druhého telefónu – čas tombstone je vždy novší ako posledná zmena, aby vyhral LWW) a v telefóne vznikne
     * súkromná kópia s id [migratedId]. Ak kópia už je (aj odstránená), druhá nevznikne. Ostatné sa nemenia:
     * pre iného člena = „Pre [meno]“, pre všetkých = „Pre oboch“, súkromná = „Pre mňa“.
     */
    fun migrate(items: List<Reminder>, selfId: String, now: Long): List<Reminder> {
        val todo = items.filter { needsMigration(it, selfId) }
        if (todo.isEmpty()) return items
        val out = items.map { r ->
            if (needsMigration(r, selfId)) r.copy(deleted = true, updatedAt = maxOf(now, r.updatedAt + 1), deviceId = selfId) else r
        }.toMutableList()
        for (r in todo) {
            val pid = migratedId(r.id)
            if (out.none { it.id == pid }) {
                out += r.copy(id = pid, mine = true, forIds = emptyList(), updatedAt = now, deviceId = selfId, deleted = false)
            }
        }
        return out
    }

    /** Už poslané upozornenia sa prenesú na nové id (aby termín neprišiel druhýkrát). */
    fun carryFired(fired: Set<String>, idMap: Map<String, String>): Set<String> {
        if (idMap.isEmpty()) return fired
        val extra = fired.mapNotNull { key ->
            val id = key.substringBefore('|')
            idMap[id]?.let { it + key.removePrefix(id) }
        }
        return fired + extra
    }

    // ------------------------------------------------------------------ upozornenia

    /** Pripomienky, ktorým práve nastal čas (a ešte sa neposlali – [fired] sú kľúče „id|dueAt“). */
    fun dueNow(items: List<Reminder>, selfId: String, fired: Set<String>, now: Long): List<Reminder> = items.filter {
        !it.deleted && !it.done && it.whenKind == RemindWhen.TIME && it.dueAt in 1..now && now - it.dueAt <= LATE_MS &&
            isForMe(it, selfId) && dueKey(it) !in fired
    }

    fun dueKey(r: Reminder): String = "${r.id}|${r.dueAt}"
    fun homeKey(r: Reminder): String = "${r.id}|h"

    /** Najbližší budúci termín (pre budík), null = žiadny. */
    fun nextDue(items: List<Reminder>, selfId: String, fired: Set<String>, now: Long): Long? = items.filter {
        !it.deleted && !it.done && it.whenKind == RemindWhen.TIME && it.dueAt > now && isForMe(it, selfId) && dueKey(it) !in fired
    }.minOfOrNull { it.dueAt }

    /**
     * Niekto z domácnosti prišiel domov o [arrivedAt]: pripomienky „keď niekto príde domov“ pre tento telefón, pridané
     * pred príchodom a ešte neoznámené.
     */
    fun onArrival(items: List<Reminder>, selfId: String, fired: Set<String>, arrivedAt: Long): List<Reminder> = items.filter {
        !it.deleted && !it.done && it.whenKind == RemindWhen.HOME && it.addedAt <= arrivedAt && isForMe(it, selfId) && homeKey(it) !in fired
    }

    /** Odpáli upozornenia, ktoré už nepatria k žiadnej živej pripomienke (aby zoznam nerástol). */
    fun pruneFired(fired: Set<String>, items: List<Reminder>): Set<String> {
        val live = items.filter { !it.deleted && !it.done }.flatMap { listOf(dueKey(it), homeKey(it)) }.toSet()
        return fired.filter { it in live }.toSet()
    }

    /**
     * Čo z prichádzajúcej zmeny stojí za upozornenie na tomto telefóne: nová pripomienka pre mňa od iného člena,
     * alebo iný člen splnil pripomienku, ktorú som pridal ja.
     */
    fun change(before: Reminder?, after: Reminder, selfId: String, now: Long): RemindChange? {
        if (after.deleted || after.mine) return null
        // nová pre mňa, alebo práve presunutá na mňa (napr. autor zmenil „pre koho“ z Petra na mňa)
        val wasForMe = before != null && !before.deleted && isForMe(before, selfId)
        val added = !wasForMe && !after.done
        if (added && after.byId != selfId && isForMe(after, selfId)) {
            return RemindChange(RemindChange.Kind.ADDED, after.id, after.text, after.byId, after.byName, now)
        }
        val nowDone = after.done && (before == null || !before.done)
        if (nowDone && after.doneById.isNotBlank() && after.doneById != selfId && after.byId == selfId) {
            return RemindChange(RemindChange.Kind.DONE, after.id, after.text, after.doneById, after.doneByName, now)
        }
        return null
    }

    /** Pridá nové zmeny k neprečítaným (rovnaká pripomienka a druh len raz, najnovšie na konci, najviac 20). */
    fun accumulate(old: List<RemindChange>, fresh: List<RemindChange>): List<RemindChange> =
        (old.filter { o -> fresh.none { it.id == o.id && it.kind == o.kind } } + fresh).takeLast(20)

    fun notifyTitle(all: List<RemindChange>): String {
        val names = all.map { it.actorName.trim().ifBlank { "Člen domácnosti" } }.distinct()
        val who = names.joinToString(", ")
        return when {
            all.all { it.kind == RemindChange.Kind.ADDED } -> if (all.size == 1) "$who ti pripomína" else "$who: ${countText(all.size)} pre teba"
            all.all { it.kind == RemindChange.Kind.DONE } -> if (all.size == 1) "$who splnil(a) pripomienku" else "$who splnil(a) ${countText(all.size)}"
            else -> "Pripomienky: zmeny od $who"
        }
    }

    fun lineText(ch: RemindChange): String = when (ch.kind) {
        RemindChange.Kind.ADDED -> ch.text
        RemindChange.Kind.DONE -> "Hotovo: ${ch.text}"
    }

    fun notifySummary(all: List<RemindChange>): String = all.joinToString(", ") { lineText(it) }

    fun changesToJson(list: List<RemindChange>): String = JSONArray().apply {
        list.forEach { put(JSONObject().put("k", it.kind.code).put("i", it.id).put("n", it.text).put("a", it.actorId).put("p", it.actorName).put("t", it.at)) }
    }.toString()

    fun changesFromJson(raw: String?): List<RemindChange> {
        if (raw.isNullOrBlank()) return emptyList()
        return try {
            val a = JSONArray(raw)
            (0 until a.length()).mapNotNull { i ->
                val o = a.optJSONObject(i) ?: return@mapNotNull null
                val kind = RemindChange.Kind.entries.firstOrNull { it.code == o.optString("k") } ?: return@mapNotNull null
                RemindChange(kind, o.optString("i"), o.optString("n"), o.optString("a"), o.optString("p"), o.optLong("t"))
            }
        } catch (e: Exception) {
            emptyList()
        }
    }

    // ------------------------------------------------------------------ uloženie

    fun toJson(items: List<Reminder>): String {
        val a = JSONArray()
        items.forEach { a.put(toObj(it)) }
        return a.toString()
    }

    fun toObj(r: Reminder): JSONObject {
        val o = JSONObject().put("i", r.id).put("n", r.text).put("a", r.addedAt)
        if (r.done) o.put("d", true).put("t", r.doneAt)
        if (r.byId.isNotBlank()) o.put("b", r.byId)
        if (r.byName.isNotBlank()) o.put("p", r.byName)
        if (r.forIds.isNotEmpty()) o.put("f", JSONArray(r.forIds))
        if (r.whenKind != RemindWhen.NONE) o.put("w", r.whenKind.code)
        if (r.dueAt > 0) o.put("due", r.dueAt)
        if (r.important) o.put("imp", true)
        if (r.doneById.isNotBlank()) o.put("db", r.doneById)
        if (r.doneByName.isNotBlank()) o.put("dp", r.doneByName)
        if (r.updatedAt != 0L) o.put("u", r.updatedAt)
        if (r.deleted) o.put("x", true)
        if (r.deviceId.isNotBlank()) o.put("dv", r.deviceId)
        if (r.mine) o.put("m", true)
        return o
    }

    fun fromObj(o: JSONObject): Reminder? {
        val text = o.optString("n").trim()
        val deleted = o.optBoolean("x", false)
        if (text.isEmpty() && !deleted) return null
        val f = o.optJSONArray("f")
        val forIds = if (f == null) emptyList() else (0 until f.length()).map { f.optString(it) }.filter { it.isNotBlank() }
        return Reminder(
            id = o.optString("i").ifBlank { UUID.randomUUID().toString() },
            text = text,
            done = o.optBoolean("d", false),
            addedAt = o.optLong("a"),
            doneAt = o.optLong("t"),
            byId = o.optString("b"),
            byName = o.optString("p"),
            forIds = forIds,
            whenKind = RemindWhen.from(o.optString("w")),
            dueAt = o.optLong("due"),
            important = o.optBoolean("imp", false),
            doneById = o.optString("db"),
            doneByName = o.optString("dp"),
            updatedAt = o.optLong("u"),
            deleted = deleted,
            deviceId = o.optString("dv"),
            mine = o.optBoolean("m", false),
        )
    }

    /** Poškodený alebo prázdny záznam = prázdny zoznam (nikdy výnimka). */
    fun fromJson(raw: String?): List<Reminder> {
        if (raw.isNullOrBlank()) return emptyList()
        return try {
            val a = JSONArray(raw)
            (0 until a.length()).mapNotNull { i -> a.optJSONObject(i)?.let { fromObj(it) } }
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun firedToJson(fired: Set<String>): String = JSONArray(fired.toList()).toString()

    fun firedFromJson(raw: String?): Set<String> = try {
        val a = JSONArray(raw ?: "[]")
        (0 until a.length()).map { a.optString(it) }.filter { it.isNotBlank() }.toSet()
    } catch (e: Exception) {
        emptySet()
    }
}
