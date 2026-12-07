package sk.domov.ovladanie

import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDateTime
import java.util.Locale
import java.util.UUID

/**
 * Nočný jas (od 1.71.0): pravidlo „od 23:00 do 6:00 nech svetlo svieti len na 10 %“. Na začiatku okna sa jas svetla
 * zníži (a zapamätá sa pôvodný), na konci okna sa vráti pôvodný jas alebo hodnota, ktorú si zvolíš. Zapnuté / vypnuté
 * sa nemení: svetlo, ktoré je v noci vypnuté, si len „zapamätá“ nižší jas, takže sa zapne tlmene.
 *
 * Čistý Kotlin bez Androidu (test: tools/NightDimTest.kt). Budíky, siet a ukladanie sú v NightDimAndroid.kt.
 *
 * Princíp je „hrana + doháňanie“, nie stály strážca: jas sa zníži raz za okno (a raz sa vráti), takže ručná zmena jasu
 * počas noci sa neruší. Keď telefón nebol doma, zmena sa dobehne, hneď ako je doma (alebo pri otvorení appky).
 */

/** Jedno svetlo (alebo jeden zdroj / okruh svetla) v pravidle. */
data class DimTarget(
    val deviceId: String,
    /** Device ID z Tuya: záloha pre prípad, že sa zariadenie v appke pridá znova s novým ID. */
    val devId: String = "",
    /** "" = celé svetlo (hlavný zdroj); inak kľúč zdroja (LightChannel.key). */
    val part: String = "",
) {
    val key: String get() = "$deviceId|$part"
}

data class DimRule(
    val id: String,
    val targets: List<DimTarget> = emptyList(),
    /** Začiatok okna v minútach od polnoci. */
    val fromMin: Int = 23 * 60,
    /** Koniec okna v minútach od polnoci (menší ako začiatok = cez polnoc). */
    val toMin: Int = 6 * 60,
    /** Jas v okne, 1–100 %. */
    val percent: Int = 10,
    /** Jas po okne; null = vrátiť pôvodný jas. */
    val dayPercent: Int? = null,
    val enabled: Boolean = true,
) {
    fun clean(): DimRule = copy(
        fromMin = fromMin.coerceIn(0, 1439), toMin = toMin.coerceIn(0, 1439),
        percent = percent.coerceIn(1, 100), dayPercent = dayPercent?.coerceIn(1, 100),
    )
}

/**
 * Čo si appka pamätá o jednom svetle v pravidle: [applied] = kľúč okna (dátum začiatku), v ktorom sa jas znížil a ešte
 * sa nevrátil; [saved] = jas, na ktorý sa má vrátiť (null = nič sa nezmenilo); [tries] = neúspešné pokusy za sebou.
 * [saved] sa zapisuje ešte pred odoslaním príkazu: aj keď odpoveď zariadenia stratíme, pôvodný jas sa nestratí.
 */
data class DimState(val saved: Int? = null, val applied: String? = null, val tries: Int = 0) {
    /** Čaká tu niečo na návrat? (jas sa znížil alebo sa o to pokúsil príkaz) */
    val pending: Boolean get() = applied != null || saved != null
}

/** Čo sa má s jedným svetlom urobiť: [cmd] null = nič poslať (len zapísať stav), [after] null = stav zmazať. */
data class DimPlan(val cmd: Map<String, Any>?, val after: DimState?, val from: Int?, val to: Int?)

object NightDim {
    const val MAX_RULES = 12
    const val RETRY_MIN = 15L

    /** Bez WiFi (telefón je preč) sa skúša znova po hodine (prvé tri pokusy po 10 minútach); pokusy sa vtedy nepočítajú. */
    const val NO_WIFI_RETRY_MIN = 60L

    /** Po toľkých neúspešných pokusoch o návrat jasu (8 × 15 min a potom po hodine ≈ 12 dní) sa návrat vzdá. */
    const val MAX_RESTORE_TRIES = 300

    /** Za ako dlho sa po neúspechu skúsi znova: prvých 8 pokusov po 15 minútach, potom po hodine. */
    fun retryMinutes(tries: Int): Long = if (tries < 8) RETRY_MIN else 60L

    enum class Step { NONE, APPLY, RESTORE, ABANDON }

    /** Značka v [DimState.applied] „jas treba v tomto okne znova znížiť“ (napr. po príchode, keď automatika svetlá zapla naplno). */
    const val REAPPLY = "?"

    fun newId(): String = UUID.randomUUID().toString()

    // ------------------------------------------------------------ čas

    /** Je minúta dňa v okne [from, to)? Okno cez polnoc (from > to) platí večer aj ráno; from == to = prázdne okno. */
    fun inWindow(from: Int, to: Int, minute: Int): Boolean = when {
        from == to -> false
        from < to -> minute in from until to
        else -> minute >= from || minute < to
    }

    /** Kľúč okna (dátum jeho začiatku), keď je [now] v okne pravidla; inak null. */
    fun windowKey(rule: DimRule, now: LocalDateTime): String? {
        val minute = now.hour * 60 + now.minute
        if (!inWindow(rule.fromMin, rule.toMin, minute)) return null
        val crossing = rule.fromMin > rule.toMin
        val date = if (crossing && minute < rule.toMin) now.toLocalDate().minusDays(1) else now.toLocalDate()
        return date.toString()
    }

    /**
     * Čo sa zapíše do [DimState.applied], keď sa jas v tomto okne zníži: dátum okna a jas, na ktorý sa znížilo. Zmena
     * jasu v pravidle (napr. z 10 % na 5 %) tak znova použije pravidlo aj v okne, ktoré už beží.
     */
    fun appliedKey(rule: DimRule, now: LocalDateTime): String? = windowKey(rule, now)?.let { "$it@${rule.percent}" }

    /** Najbližší začiatok alebo koniec okna po [now] spomedzi zapnutých pravidiel; null = nič nie je naplánované. */
    fun nextBoundary(rules: List<DimRule>, now: LocalDateTime): LocalDateTime? {
        var best: LocalDateTime? = null
        for (r in rules) {
            if (!r.enabled || r.fromMin == r.toMin || r.targets.isEmpty()) continue
            for (day in 0..1) {
                for (m in listOf(r.fromMin, r.toMin)) {
                    val t = now.toLocalDate().plusDays(day.toLong()).atTime(m / 60, m % 60)
                    if (t.isAfter(now) && (best == null || t.isBefore(best))) best = t
                }
            }
        }
        return best
    }

    // ------------------------------------------------------------ rozhodnutie

    /**
     * Čo treba s jedným svetlom urobiť práve teraz. [rule] null = pravidlo (alebo svetlo v ňom) už neexistuje:
     * ak je svetlo stlmené, vráti sa jeho pôvodný jas.
     */
    fun decide(rule: DimRule?, st: DimState, now: LocalDateTime): Step {
        if (rule == null || !rule.enabled || rule.targets.isEmpty()) return if (st.pending) restoreOrAbandon(st) else Step.NONE
        val key = appliedKey(rule, now)
        return if (key != null) {
            if (st.applied == key) Step.NONE else Step.APPLY
        } else {
            if (st.pending) restoreOrAbandon(st) else Step.NONE
        }
    }

    private fun restoreOrAbandon(st: DimState) = if (st.tries >= MAX_RESTORE_TRIES) Step.ABANDON else Step.RESTORE

    // ------------------------------------------------------------ jas svetla

    /** Časti zariadenia, ktoré sa dajú stlmiť (svetlo s jasom). Prázdne = nie je to svetlo s jasom, alebo stav ešte nepoznáme. */
    fun dimmable(d: Device, values: Map<String, Any>): List<ScenePart> = UserScenes.parts(d, values).filter { it.canDim }

    /** Je svetlo (táto časť) zapnuté? */
    fun isOn(d: Device, values: Map<String, Any>, part: String): Boolean = UserScenes.capture(d, values, part).on

    /**
     * Aktuálny jas v % (aj keď je svetlo vypnuté – zariadenie si jas pamätá), alebo null, keď sa nedá zistiť
     * (neznámy stav, svetlo v režime scéna / hudba, zariadenie bez jasu).
     */
    fun currentPercent(d: Device, values: Map<String, Any>, part: String): Int? {
        if (values.isEmpty() || !UserScenes.allowed(d, values)) return null
        LightChannels.detect(d, values)?.let { ml ->
            val ch = (if (part.isBlank()) ml.main else ml.channels.firstOrNull { it.key == part }) ?: return null
            return if (ch.hasBrightness) LightChannels.read(ml, ch, values).percent else null
        }
        Light.detect(values, d.schema)?.let { spec ->
            val st = Light.read(spec, values)
            return when {
                st.isColour && spec.color != null -> (st.color.v * 100).let { Math.round(it).coerceIn(1, 100) }
                st.isWhite -> st.whitePercent
                else -> null
            }
        }
        Light.detectDual(values, d.whiteSwitchDp, d.colourSwitchDp)?.let { spec -> return Light.readDual(spec, values).whitePercent }
        return null
    }

    /**
     * Príkaz, ktorý zmení len jas a nemení zapnuté / vypnuté ani režim (farebný pás ostane farebný, biela biela).
     * Null = jas sa nedá nastaviť (zariadenie bez jasu, režim scéna).
     */
    fun brightnessCommand(d: Device, values: Map<String, Any>, part: String, percent: Int): Map<String, Any>? {
        val p = percent.coerceIn(1, 100)
        if (values.isEmpty() || !UserScenes.allowed(d, values)) return null
        LightChannels.detect(d, values)?.let { ml ->
            val ch = (if (part.isBlank()) ml.main else ml.channels.firstOrNull { it.key == part }) ?: return null
            if (!ch.hasBrightness) return null
            return LightChannels.brightness(ml, ch, p, values).ifEmpty { null }
        }
        Light.detect(values, d.schema)?.let { spec ->
            val st = Light.read(spec, values)
            return when {
                st.isColour && spec.color != null -> Light.colour(spec, st.color.copy(v = p / 100f))
                st.isWhite -> mapOf(spec.bright to Bright.raw(p, spec.brightMin, spec.brightMax))
                else -> null
            }
        }
        Light.detectDual(values, d.whiteSwitchDp, d.colourSwitchDp)?.let { spec -> return Light.dualWhiteBrightness(spec, p) }
        return null
    }

    /** Príkaz na vypnutie tejto časti svetla (keď jas zapol aj vypnuté svetlo). */
    fun offCommand(d: Device, values: Map<String, Any>, part: String): Map<String, Any>? =
        UserScenes.command(d, values, SceneItem(deviceId = d.id, devId = d.devId, part = part, on = false))

    // ------------------------------------------------------------ plány

    /** Zníženie jasu na začiatku okna. Null = jas sa nepodarilo prečítať (skúsi sa znova). */
    fun planApply(d: Device, values: Map<String, Any>, part: String, rule: DimRule, st: DimState, windowKey: String): DimPlan? {
        val cur = currentPercent(d, values, part) ?: return null
        val keep = st.saved
        // svetlo už svieti rovnako alebo slabšie: nič sa nemení (v noci sa nikdy nezvyšuje)
        if (cur <= rule.percent) return DimPlan(null, DimState(saved = keep, applied = windowKey), cur, cur)
        val cmd = brightnessCommand(d, values, part, rule.percent)
            ?: return DimPlan(null, DimState(saved = keep, applied = windowKey), cur, cur)
        // predchádzajúce okno ešte nebolo vrátené (applied != null): zostáva starý pôvodný jas; inak je pôvodný jas ten
        // súčasný (aj po neúspešnom pokuse: svetlo je stále nad cieľom, takže príkaz neprešiel)
        val original = if (st.applied != null) (keep ?: cur) else cur
        return DimPlan(cmd, DimState(saved = original, applied = windowKey), cur, rule.percent)
    }

    /** Stav, ktorý sa zapíše ešte pred odoslaním príkazu zníženia (pôvodný jas sa tak nestratí, ani keď odpoveď zariadenia nepríde). */
    fun beforeSend(st: DimState, plan: DimPlan): DimState = DimState(saved = plan.after?.saved, applied = st.applied, tries = st.tries)

    /** Návrat jasu po okne. [rule] null alebo vypnuté = len pôvodný jas. Null = jas sa nepodarilo prečítať. */
    fun planRestore(d: Device, values: Map<String, Any>, part: String, rule: DimRule?, st: DimState): DimPlan? {
        val target = (if (rule != null && rule.enabled) rule.dayPercent else null) ?: st.saved
            ?: return DimPlan(null, null, null, null)
        val cur = currentPercent(d, values, part) ?: return null
        if (cur == target) return DimPlan(null, null, cur, cur)
        val cmd = brightnessCommand(d, values, part, target) ?: return DimPlan(null, null, cur, cur)
        return DimPlan(cmd, null, cur, target)
    }

    // ------------------------------------------------------------ zariadenia

    fun deviceOf(t: DimTarget, devices: List<Device>): Device? =
        devices.firstOrNull { it.id == t.deviceId } ?: t.devId.takeIf { it.isNotBlank() }?.let { dev -> devices.firstOrNull { it.devId == dev } }

    /** Ak sa zariadenie v appke pridalo znova (nové ID, rovnaké Device ID z Tuya), pravidlá sa napoja na nové ID. */
    fun relink(rules: List<DimRule>, devices: List<Device>): List<DimRule> {
        var changed = false
        val out = rules.map { r ->
            val targets = r.targets.map { t ->
                val d = deviceOf(t, devices)
                if (d != null && (d.id != t.deviceId || d.devId != t.devId)) {
                    changed = true
                    t.copy(deviceId = d.id, devId = d.devId)
                } else t
            }
            if (targets == r.targets) r else r.copy(targets = targets)
        }
        return if (changed) out else rules
    }

    // ------------------------------------------------------------ úpravy zoznamu

    fun upsert(list: List<DimRule>, rule: DimRule): List<DimRule> {
        val r = rule.clean()
        val i = list.indexOfFirst { it.id == r.id }
        return if (i < 0) list + r else list.toMutableList().also { it[i] = r }
    }

    fun withTarget(rule: DimRule, t: DimTarget): DimRule =
        if (rule.targets.any { it.key == t.key }) rule else rule.copy(targets = rule.targets + t)

    fun withoutTarget(rule: DimRule, key: String): DimRule = rule.copy(targets = rule.targets.filterNot { it.key == key })

    // ------------------------------------------------------------ texty

    fun clock(minutes: Int): String = String.format(Locale.ROOT, "%d:%02d", (minutes / 60).coerceIn(0, 23), (minutes % 60).coerceIn(0, 59))

    fun windowText(rule: DimRule): String = "${clock(rule.fromMin)} – ${clock(rule.toMin)}"

    /** Popis pravidla do zoznamu: „23:00 – 6:00 · 10 % · potom pôvodný jas“. */
    fun summary(rule: DimRule): String =
        windowText(rule) + " · ${rule.percent} % · " + (rule.dayPercent?.let { "potom $it %" } ?: "potom pôvodný jas")

    /** Čo sa stane najbližšie, do obrazovky pravidla: „Najbližšie sa jas zníži dnes o 23:00.“ (null = pravidlo nič nerobí). */
    fun statusText(rule: DimRule, now: LocalDateTime): String? {
        if (!rule.enabled || rule.targets.isEmpty() || rule.fromMin == rule.toMin) return null
        if (windowKey(rule, now) != null) return "Okno práve beží – svetlá sa vrátia o ${clock(rule.toMin)}."
        val todayStart = now.toLocalDate().atTime(rule.fromMin / 60, rule.fromMin % 60)
        return "Najbližšie sa jas zníži " + (if (todayStart.isAfter(now)) "dnes" else "zajtra") + " o ${clock(rule.fromMin)}."
    }

    fun lightsText(n: Int): String = when (n) {
        0 -> "bez svetiel"
        1 -> "1 svetlo"
        2, 3, 4 -> "$n svetlá"
        else -> "$n svetiel"
    }

    // ------------------------------------------------------------ uloženie

    fun toJson(list: List<DimRule>): String {
        val arr = JSONArray()
        for (r0 in list) {
            val r = r0.clean()
            val targets = JSONArray()
            for (t in r.targets) targets.put(JSONObject().put("dev", t.deviceId).put("tuya", t.devId).put("part", t.part))
            val o = JSONObject().put("id", r.id).put("from", r.fromMin).put("to", r.toMin).put("pct", r.percent)
                .put("on", r.enabled).put("targets", targets)
            r.dayPercent?.let { o.put("day", it) }
            arr.put(o)
        }
        return arr.toString()
    }

    /** Načíta pravidlá; poškodené sa vynechajú, hodnoty sa vrátia do rozsahu, ID a svetlá sú jedinečné. */
    fun fromJson(text: String?): List<DimRule> {
        if (text.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(text)
            val ids = HashSet<String>()
            val out = ArrayList<DimRule>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                var id = o.optString("id").ifBlank { newId() }
                if (!ids.add(id)) { id = newId(); ids.add(id) }
                val targets = ArrayList<DimTarget>()
                val ta = o.optJSONArray("targets")
                if (ta != null) for (k in 0 until ta.length()) {
                    val to = ta.optJSONObject(k) ?: continue
                    val dev = to.optString("dev")
                    val tuya = to.optString("tuya")
                    if (dev.isBlank() && tuya.isBlank()) continue
                    val t = DimTarget(dev, tuya, to.optString("part"))
                    if (targets.none { it.key == t.key }) targets += t
                }
                out += DimRule(
                    id = id, targets = targets,
                    fromMin = o.optInt("from", 23 * 60), toMin = o.optInt("to", 6 * 60), percent = o.optInt("pct", 10),
                    dayPercent = if (o.has("day") && !o.isNull("day")) o.optInt("day") else null,
                    enabled = o.optBoolean("on", true),
                ).clean()
                if (out.size >= MAX_RULES) break
            }
            out
        }.getOrDefault(emptyList())
    }

    fun stateKey(ruleId: String, target: DimTarget): String = "$ruleId|${target.key}"

    fun statesToJson(map: Map<String, DimState>): String {
        val o = JSONObject()
        for ((k, s) in map) {
            val v = JSONObject().put("tries", s.tries)
            s.saved?.let { v.put("saved", it) }
            s.applied?.let { v.put("applied", it) }
            o.put(k, v)
        }
        return o.toString()
    }

    fun statesFromJson(text: String?): Map<String, DimState> {
        if (text.isNullOrBlank()) return emptyMap()
        return runCatching {
            val o = JSONObject(text)
            val out = LinkedHashMap<String, DimState>()
            for (k in o.keys().asSequence().toList()) {
                val v = o.optJSONObject(k) ?: continue
                out[k] = DimState(
                    saved = if (v.has("saved") && !v.isNull("saved")) v.optInt("saved").coerceIn(1, 100) else null,
                    applied = v.optString("applied").ifBlank { null },
                    tries = v.optInt("tries", 0).coerceAtLeast(0),
                )
            }
            out
        }.getOrDefault(emptyMap())
    }
}
