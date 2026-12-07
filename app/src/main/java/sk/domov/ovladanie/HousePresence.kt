package sk.domov.ovladanie

import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/*
 * 1.69.14: „som doma / nie som doma“ aj cez internet – doplnok k UDP správam v domácej WiFi (Household.kt).
 *
 * Telefón pri príchode a odchode (a kým je doma, asi raz za 30 min) pošle do šifrovanej témy synchronizácie
 * domácnosti (HouseSync: ntfy, AES-GCM z kľúča domácnosti) obálku typu [TYPE] s jedným záznamom [KIND].
 * Staršie verzie (1.68.x – 1.69.13) obálku iného typu ako „items“ / „want“ preskočia (nezobudí ich ani živý stream)
 * a druh [KIND] nie je v HouseSync.KINDS, takže by ho preskočili aj v zozname položiek.
 *
 * Čistá logika bez Androidu (tools/HousePresenceTest.kt).
 */

/** Posledná správa „doma / nie doma“ od iného telefónu cez internet. [sentAt] = hodiny odosielateľa, [gotAt] = prijatie u nás. */
data class NetPresence(val id: String, val name: String, val home: Boolean, val sentAt: Long, val gotAt: Long) {
    fun toJson(): JSONObject = JSONObject().put("id", id).put("name", name).put("home", home).put("sent", sentAt).put("got", gotAt)

    companion object {
        fun fromJson(o: JSONObject): NetPresence =
            NetPresence(o.optString("id"), o.optString("name"), o.optBoolean("home"), o.optLong("sent"), o.optLong("got"))
    }
}

/** Kde je člen podľa toho, čo vieme. UNKNOWN = nevieme (stará alebo žiadna správa) – nikdy sa netvári ako „nikto doma“. */
enum class Whereabouts { HOME, AWAY, UNKNOWN }

/**
 * Stav jedného člena. [at] = čas poslednej správy (0 = žiadna), [viaNet] = rozhodla správa cez internet,
 * [lastHome] = posledná známa správa hovorila „doma“ (pri UNKNOWN: bol naposledy doma).
 */
data class MemberStatus(val id: String, val name: String, val where: Whereabouts, val at: Long, val viaNet: Boolean, val lastHome: Boolean)

/** Výsledok pri odchode: kto je určite doma, o kom nevieme, kto je podľa správy preč. */
data class DepartView(val stay: List<MemberStatus>, val unknown: List<MemberStatus>, val away: List<MemberStatus>)

object HousePresence {
    const val TYPE = "here"
    const val KIND = "presence"

    /** Kým je telefón doma, zopakuje „doma“ cez internet najviac raz za tento čas (šetrí batériu aj ntfy). */
    const val HEARTBEAT_MS = 30L * 60_000
    /** Správa „doma“ cez internet platí ako čerstvá ešte takto dlho (2 opakovania + rezerva na spiaci telefón). */
    const val FRESH_MS = 75L * 60_000
    /** Staršie správy sa už nepoužívajú vôbec (člen je „nevieme“). */
    const val MAX_AGE_MS = 12L * 60 * 60_000
    /** Max. rozdiel hodín (správa „z budúcnosti“ sa zahodí). */
    const val FUTURE_SKEW_MS = 10L * 60_000
    /** 1.69.15: tento telefón je mimo domu aspoň takto dlho = prestane ukazovať stav ostatných členov (pevných 12 h, bez prepínača). */
    const val HIDE_AFTER_AWAY_MS = 12L * 60 * 60_000

    // ------------------------------------------------------------------ 1.69.15: skrytie stavu ostatných

    /**
     * Má tento telefón skryť pred používateľom stav ostatných členov (doma / mimo domu)? Rozhoduje len vlastný stav tohto telefónu
     * podľa jeho domácej WiFi: [active] = Príchod a odchod zapnutý a domáca WiFi uložená, stav je [PresenceState.AWAY]
     * a trvá aspoň [HIDE_AFTER_AWAY_MS] od [since]. LEAVING (krátky výpadok WiFi) a UNKNOWN neskrývajú; hodiny „dozadu“ tiež nie.
     * Čisto zobrazovacie pravidlo: správy sa ďalej prijímajú aj ukladajú a automatika (odchod, fritéza) ich používa ako doteraz.
     */
    fun othersHidden(active: Boolean, state: PresenceState, since: Long, now: Long): Boolean =
        active && state == PresenceState.AWAY && since > 0L && now - since >= HIDE_AFTER_AWAY_MS

    private val OTHERS_LINES = listOf(
        // changeText: „Jana je doma (správa cez internet o 18:05).“ / „Jana už nie je doma (…).“
        Regex("^.+ (je doma|už nie je doma) \\(správa cez internet o [^)]*\\)\\.$", RegexOption.DOT_MATCHES_ALL),
        // odchod: „Doma je ešte Jana (správa cez internet o 17:40) – nezhasínam.“
        Regex("^Doma (je|sú) ešte .+ – nezhasínam\\.$", RegexOption.DOT_MATCHES_ALL),
        // príchod: „Príchod domov – doma už je Jana, nič nezapínam.“
        Regex("^Príchod domov – doma už (je|sú) .+, nič nezapínam\\.$", RegexOption.DOT_MATCHES_ALL),
    )

    /** Je zápis v histórii len o tom, či je niekto iný doma? Takéto riadky sa pri skrytí stavu ostatných nezobrazujú. */
    fun isOthersLine(text: String): Boolean = OTHERS_LINES.any { it.matches(text) }

    // ------------------------------------------------------------------ správa

    /** Otvorený text obálky (zašifruje ho HouseSync): {"v":1,"t":"here","f":id,"i":[{"k":"presence",…,"p":{"n":meno,"h":doma}}]}. */
    fun envelope(selfId: String, name: String, home: Boolean, sentAt: Long): String {
        val rec = JSONObject().put("k", KIND).put("i", selfId).put("u", sentAt).put("d", selfId).put("x", false)
            .put("p", JSONObject().put("n", name.take(40)).put("h", home))
        return JSONObject().put("v", 1).put("t", TYPE).put("f", selfId).put("i", JSONArray().put(rec)).toString()
    }

    /** Správa z rozbalenej obálky, alebo null (iný typ, vlastná, poškodená, stará, z budúcnosti, záznam za iný telefón). */
    fun parse(env: JSONObject, selfId: String, now: Long): NetPresence? {
        if (env.optInt("v") != 1 || env.optString("t") != TYPE) return null
        val from = env.optString("f")
        if (from.isBlank() || from == selfId) return null
        val rec = env.optJSONArray("i")?.optJSONObject(0) ?: return null
        if (rec.optString("k") != KIND || rec.optString("i") != from || rec.optString("d") != from) return null
        val p = rec.optJSONObject("p") ?: return null
        if (!p.has("h")) return null
        val sentAt = rec.optLong("u")
        if (sentAt <= 0L || sentAt > now + FUTURE_SKEW_MS || now - sentAt > MAX_AGE_MS) return null
        val name = p.optString("n").trim().take(40).ifBlank { from }
        return NetPresence(from, name, p.optBoolean("h"), sentAt, now)
    }

    /** Uloží správu, ak je novšia ako posledná od toho istého telefónu. Vráti nový zoznam a predchádzajúcu správu (alebo null = nič nové). */
    fun receive(list: List<NetPresence>, inc: NetPresence): Pair<List<NetPresence>, NetPresence?>? {
        val prev = list.firstOrNull { it.id == inc.id }
        if (prev != null && inc.sentAt <= prev.sentAt) return null
        return (list.filter { it.id != inc.id } + inc) to prev
    }

    /** Poslať teraz „doma / nie doma“? Áno pri zmene, inak doma raz za [HEARTBEAT_MS]. „Nie doma“ sa neopakuje. */
    fun shouldPublish(home: Boolean, lastHome: Boolean?, lastAt: Long, now: Long): Boolean {
        if (lastHome == null || lastHome != home) return true
        return home && (now - lastAt >= HEARTBEAT_MS || now < lastAt)
    }

    fun toJson(list: List<NetPresence>): String = JSONArray().apply { list.forEach { put(it.toJson()) } }.toString()

    fun fromJson(text: String?): List<NetPresence> = try {
        val a = JSONArray(text ?: "[]")
        (0 until a.length()).map { NetPresence.fromJson(a.getJSONObject(it)) }.filter { it.id.isNotBlank() }
    } catch (e: Exception) {
        emptyList()
    }

    // ------------------------------------------------------------------ kto je doma

    /**
     * Stav člena z UDP (domáca WiFi) a z internetu. Rozhoduje najnovšia správa:
     * - UDP „som doma“ v okne ([udpFresh]) = doma, ak ju neprekonala novšia správa „nie som doma“ cez internet;
     * - internet „doma“ do [FRESH_MS] = doma; staršia „doma“ = nevieme (bol naposledy doma); „nie doma“ do [MAX_AGE_MS] = preč;
     * - bez platnej správy: [selfHome] (tento telefón je / bol doma, UDP by ho počul) = preč, inak nevieme.
     */
    fun status(id: String, member: Member?, net: NetPresence?, now: Long, udpFresh: Boolean, selfHome: Boolean): MemberStatus {
        val name = net?.takeIf { member == null || it.sentAt >= member.lastSeen }?.name ?: member?.name ?: net?.name ?: id
        val seen = member?.lastSeen ?: 0L
        val validNet = net?.takeIf { now - it.sentAt <= MAX_AGE_MS && it.sentAt <= now + FUTURE_SKEW_MS }
        if (member != null && udpFresh && (validNet == null || validNet.home || validNet.sentAt <= seen)) {
            return MemberStatus(id, name, Whereabouts.HOME, maxOf(seen, if (validNet?.home == true) validNet.sentAt else 0L), false, true)
        }
        if (validNet != null && validNet.sentAt >= seen) {
            return when {
                validNet.home && now - validNet.sentAt <= FRESH_MS -> MemberStatus(id, name, Whereabouts.HOME, validNet.sentAt, true, true)
                validNet.home -> MemberStatus(id, name, Whereabouts.UNKNOWN, validNet.sentAt, true, true)
                else -> MemberStatus(id, name, Whereabouts.AWAY, validNet.sentAt, true, false)
            }
        }
        val at = maxOf(seen, net?.sentAt ?: 0L)
        val lastHome = if (net != null && net.sentAt > seen) net.home else member != null
        return MemberStatus(id, name, if (selfHome) Whereabouts.AWAY else Whereabouts.UNKNOWN, at, net != null && net.sentAt > seen, lastHome)
    }

    /** Všetci ostatní členovia (z UDP aj z internetu) – pre zoznam Kto je doma. */
    fun statuses(members: List<Member>, net: List<NetPresence>, selfId: String, now: Long, windowMs: Long, selfHome: Boolean): List<MemberStatus> {
        val ids = (members.map { it.id } + net.map { it.id }).filter { it.isNotBlank() && it != selfId }.distinct()
        return ids.map { id ->
            val m = members.firstOrNull { it.id == id }
            status(id, m, net.firstOrNull { it.id == id }, now, m != null && HouseDecision.isHome(m, now, windowMs), selfHome)
        }.sortedBy { it.name.lowercase() }
    }

    /**
     * Odchod: UDP podľa doterajšieho pravidla (správa najviac [windowMs] pred odpojením [leftAt]) + internet.
     * Kto nie je ani doma, ani preukázateľne preč (správa „nie doma“), je „nevieme“ – text potom netvrdí, že doma nikto nie je.
     */
    fun departure(members: List<Member>, net: List<NetPresence>, selfId: String, leftAt: Long, windowMs: Long, now: Long): DepartView {
        val ids = (members.map { it.id } + net.map { it.id }).filter { it.isNotBlank() && it != selfId }.distinct()
        val all = ids.map { id ->
            val m = members.firstOrNull { it.id == id }
            status(id, m, net.firstOrNull { it.id == id }, now, m != null && m.lastSeen >= leftAt - windowMs, selfHome = false)
        }.sortedBy { it.name.lowercase() }
        return DepartView(all.filter { it.where == Whereabouts.HOME }, all.filter { it.where == Whereabouts.UNKNOWN }, all.filter { it.where == Whereabouts.AWAY })
    }

    // ------------------------------------------------------------------ texty

    fun clock(t: Long, now: Long, zone: ZoneId = ZoneId.systemDefault()): String {
        val a = Instant.ofEpochMilli(t).atZone(zone)
        val b = Instant.ofEpochMilli(now).atZone(zone)
        val f = if (a.toLocalDate() == b.toLocalDate()) "H:mm" else "d.M. H:mm"
        return a.format(DateTimeFormatter.ofPattern(f))
    }

    private fun names(list: List<MemberStatus>): String = list.joinToString(", ") { it.name }

    /** „Doma je ešte Jana“ / „Doma sú ešte Jano, Jana“ + odkiaľ to vieme, ak cez internet („správa cez internet o 17:40“). */
    fun stayText(stay: List<MemberStatus>, now: Long, zone: ZoneId = ZoneId.systemDefault()): String {
        val base = if (stay.size == 1) "Doma je ešte ${stay[0].name}" else "Doma sú ešte ${names(stay)}"
        val net = stay.filter { it.viaNet }
        if (net.isEmpty()) return base
        return base + " (" + net.joinToString(", ") { (if (stay.size > 1) "${it.name}: " else "") + "správa cez internet o ${clock(it.at, now, zone)}" } + ")"
    }

    /**
     * Doplnok k správe o odchode, keď sa zhasína (nikto nie je určite doma). null = domácnosť nemá ďalších členov.
     * Nikdy netvrdí, že doma nikto nie je, ak to nevieme.
     */
    fun departNote(view: DepartView, now: Long, zone: ZoneId = ZoneId.systemDefault()): String? {
        if (view.stay.isEmpty() && view.unknown.isEmpty() && view.away.isEmpty()) return null
        val parts = ArrayList<String>()
        if (view.away.isNotEmpty()) {
            parts += view.away.joinToString(" ") { "${it.name} nie je doma (správa o ${clock(it.at, now, zone)})." }
        }
        if (view.unknown.isNotEmpty()) {
            parts += view.unknown.joinToString(" ") { m ->
                val last = when {
                    m.at <= 0L -> "zatiaľ žiadna správa"
                    m.lastHome -> "naposledy doma o ${clock(m.at, now, zone)}"
                    else -> "posledná správa o ${clock(m.at, now, zone)}"
                }
                "Či je doma ${m.name}, neviem ($last)."
            }
        }
        return parts.joinToString(" ")
    }

    /** Pilulka Kto je doma: doma cez internet so starším potvrdením „Jana (17:40)“, naposledy doma „Jana? (naposledy 14:05)“. */
    fun chipNames(list: List<MemberStatus>, now: Long, zone: ZoneId = ZoneId.systemDefault()): List<String> = list.mapNotNull { m ->
        when {
            m.where == Whereabouts.HOME && m.viaNet && now - m.at > 15L * 60_000 -> "${m.name} (${clock(m.at, now, zone)})"
            m.where == Whereabouts.HOME -> m.name
            m.where == Whereabouts.UNKNOWN && m.viaNet && m.lastHome -> "${m.name}? (naposledy doma ${clock(m.at, now, zone)})"
            else -> null
        }
    }

    /** Riadok v Nastaveniach: stav a popis („Doma“, „cez internet · pred 20 min“). */
    fun rowStatus(m: MemberStatus): String = when (m.where) {
        Whereabouts.HOME -> "Doma"
        Whereabouts.AWAY -> "Mimo domu"
        Whereabouts.UNKNOWN -> if (m.lastHome && m.at > 0L) "Asi doma?" else "Nevie sa"
    }

    /** Zápis do denníka, keď sa cez internet zmení (alebo prvýkrát dozvieme) stav člena. Opakovanie bez zmeny = null. */
    fun changeText(prev: NetPresence?, inc: NetPresence, now: Long, zone: ZoneId = ZoneId.systemDefault()): String? {
        if (prev != null && prev.home == inc.home) return null
        val at = clock(inc.sentAt, now, zone)
        return if (inc.home) "${inc.name} je doma (správa cez internet o $at)." else "${inc.name} už nie je doma (správa cez internet o $at)."
    }
}
