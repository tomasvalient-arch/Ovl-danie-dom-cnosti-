package sk.domov.ovladanie

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/*
 * Pravidlá z Tuya len na čítanie (od 1.84.0). Z cloudu (GET /v2.0/cloud/scene/rule) sa stiahnu všetky automatizácie vrátane tých
 * z aplikácie Smart Life a preložia sa na slovenský popis („Keď veľký pohyb, 23:00–7:00 → stmievač chodba zapnúť na 10 %“).
 * Domov ich nikdy nemení ani nezapisuje späť – pravidlá sa nastavujú v aplikácii Smart Life (do 1.83.0 sa dali „prevziať“ a upravovať).
 * Parser je zhovievavý: neznámy tvar podmienky alebo akcie nikdy nevyhodí chybu. Bez Androidu (tools/TuyaImportTest.kt).
 */
object TuyaImport {
    // ------------------------------------------------------------ rovnaké zariadenie pod rôznymi ID

    /**
     * Zariadenie sa v Tuya volá Device ID (entity_id), no v appke môže byť uložené aj pod cid (node_id podzariadenia za bránou –
     * napr. pridané len podľa brány) alebo pod interným id. Tá istá vec tak môže byť v appke dvakrát (cid aj cloud ID).
     */
    object DeviceMatch {
        fun ids(d: Device): Set<String> = setOf(d.devId, d.cid, d.id).filter { it.isNotBlank() }.toSet()

        /** Sú to to isté fyzické zariadenie? (rovnaké Device ID / cid / interné id, alebo ID jedného je cid druhého). */
        fun same(a: Device, b: Device): Boolean {
            if (a === b) return true
            if (ids(a).intersect(ids(b)).isNotEmpty()) return true
            return false
        }

        /** Všetky ID, pod ktorými je miestnosť pozná zariadenia (členovia miestnosti). */
        fun roomKeys(room: SceneRoom, devices: List<Device>): Set<String> {
            val direct = HashSet<String>(room.devices)
            val members = devices.filter { ids(it).any { id -> id in direct } }
            return direct.filter { it.isNotBlank() }.toSet() + members.flatMap { ids(it) }
        }

        /** Je zariadenie (alebo jeho „dvojča“ pod iným ID) v miestnosti? */
        fun inRoom(room: SceneRoom, devices: List<Device>, d: Device): Boolean {
            val keys = roomKeys(room, devices)
            return ids(d).any { it in keys } || devices.any { o -> same(o, d) && ids(o).any { it in keys } }
        }

        /** Je zariadenie priamo v zozname zariadení miestnosti (pod svojím devId alebo id)? */
        fun listed(room: SceneRoom, d: Device): Boolean = d.devId in room.devices || d.id in room.devices

        /**
         * Zariadenie v appke podľa ID z Tuya: najprv podľa akéhokoľvek známeho ID (Device ID, cid, id), potom cez zoznam zariadení
         * z Tuya cloudu ([cloud]) – podľa jeho ID, node_id, uuid a nakoniec podľa názvu. Z viacerých zhôd sa berie to, ktoré má
         * Device ID rovné ID z Tuya (to pozná cloud), potom to, čo je v miestnosti.
         */
        fun resolve(devices: List<Device>, entity: String, cloud: List<CloudDevice> = emptyList(), room: SceneRoom? = null): Device? {
            if (entity.isBlank()) return null
            var found = devices.filter { entity in ids(it) }
            if (found.isEmpty()) {
                val c = cloud.firstOrNull { entity == it.id || entity == it.nodeId || entity == it.uuid }
                if (c != null) {
                    found = devices.filter { d ->
                        d.devId == c.id || (c.nodeId.isNotBlank() && (d.cid == c.nodeId || d.devId == c.nodeId)) ||
                            (c.uuid.isNotBlank() && (d.cid == c.uuid || d.devId == c.uuid))
                    }
                    if (found.isEmpty()) found = devices.filter { it.name.trim().equals(c.name.trim(), ignoreCase = true) }
                }
            }
            if (found.isEmpty()) return null
            val more = (found + devices.filter { o -> found.any { same(o, it) } }).distinct()
            return more.firstOrNull { it.devId == entity }
                ?: more.firstOrNull { room != null && inRoom(room, devices, it) }
                ?: more.first()
        }
    }

    // ------------------------------------------------------------ prečítané pravidlo

    /** Podmienka. [device] = podmienka „zariadenie nahlási hodnotu“; inak [other] = popis druhu podmienky po slovensky. */
    data class Cond(val entity: String = "", val code: String = "", val comparator: String = "==", val value: Any? = null, val other: String? = null) {
        val device get() = other == null
    }

    /** Akcia. [kind]: "issue" (príkaz zariadeniu), "delay" (oneskorenie, [seconds]), "other" ([other] = popis po slovensky). */
    data class Act(val kind: String, val entity: String = "", val code: String = "", val value: Any? = null, val seconds: Int = 0, val other: String? = null)

    data class Parsed(
        val id: String,
        val name: String,
        val enabled: Boolean,
        val mode: String,
        /** "and" / "or" / "" (neuvedené). */
        val decision: String,
        val conds: List<Cond>,
        val acts: List<Act>,
        val window: SceneWindow?,
        /** Dni (1111111 = každý deň), null = neuvedené. */
        val loops: String?,
        /** Čo v pravidle Domov nevie prečítať vôbec (zlý tvar) – dôvod po slovensky. */
        val shape: List<String>,
        val raw: JSONObject,
        val spaceId: String = "",
    )

    private fun JSONObject.str(key: String): String {
        val v = opt(key)
        return if (v == null || v == JSONObject.NULL) "" else v.toString()
    }

    private fun JSONObject.obj(key: String): JSONObject? = opt(key) as? JSONObject

    private fun norm(v: Any?): Any? = when (v) {
        null, JSONObject.NULL -> null
        is Number -> if (v.toDouble() == v.toLong().toDouble()) v.toLong() else v.toDouble()
        else -> v
    }

    private fun conditionOther(type: String): String = when (type.lowercase()) {
        "timer", "3" -> "časová podmienka (čas, východ alebo západ slnka)"
        "weather", "6", "weather_report" -> "počasie"
        "device_status", "2" -> "stav zariadenia"
        "scene", "rule" -> "stav inej scény"
        "" -> "podmienka neznámeho tvaru"
        else -> "podmienka druhu „$type“"
    }

    private fun parseCond(c: Any?): Cond {
        if (c !is JSONObject) return Cond(other = "podmienka neznámeho tvaru")
        val type = c.str("entity_type").ifBlank { c.str("type") }
        val isDevice = type.lowercase() in setOf("device_report", "1", "device") || (type.isBlank() && c.has("entity_id") && (c.has("expr") || c.has("display")))
        if (!isDevice) return Cond(other = conditionOther(type))
        val expr = c.obj("expr")
        val disp = c.obj("display")
        val code = expr?.str("status_code").orEmpty().ifBlank { disp?.str("code").orEmpty() }
        if (code.isBlank()) return Cond(other = "podmienka zariadenia bez hodnoty")
        val cmp = expr?.str("comparator").orEmpty().ifBlank { disp?.str("operator").orEmpty() }.ifBlank { "==" }
        val value = when {
            expr?.has("status_value") == true -> norm(expr.opt("status_value"))
            disp?.has("value") == true -> norm(disp.opt("value"))
            else -> null
        }
        return Cond(entity = c.str("entity_id"), code = code, comparator = cmp, value = value)
    }

    private fun actionOther(executor: String): String = when (executor) {
        "ruleTrigger" -> "spustenie inej scény"
        "ruleEnable" -> "zapnutie iného pravidla"
        "ruleDisable" -> "vypnutie iného pravidla"
        "mobile_push", "push", "mobile" -> "oznámenie do telefónu"
        "sms", "voice", "mail" -> "správa (SMS, hovor alebo e-mail)"
        "irIssue", "irIssueVii" -> "infračervený príkaz"
        "dpIssue" -> "príkaz zariadeniu podľa čísla hodnoty"
        "toggle" -> "prepnutie zariadenia"
        "" -> "akcia neznámeho tvaru"
        else -> "akcia druhu „$executor“"
    }

    private fun parseAct(a: Any?): Act {
        if (a !is JSONObject) return Act("other", other = "akcia neznámeho tvaru")
        val ex = a.str("action_executor")
        val p = a.obj("executor_property")
        when (ex) {
            "device_issue" -> {
                var code = p?.str("function_code").orEmpty()
                var value: Any? = p?.let { if (it.has("function_value")) norm(it.opt("function_value")) else null }
                if (code.isBlank() && p != null && p.length() == 1) { // starší tvar: {"switch_1": true}
                    code = p.keys().next(); value = norm(p.opt(code))
                }
                if (code.isBlank()) return Act("other", other = "príkaz zariadeniu neznámeho tvaru")
                return Act("issue", entity = a.str("entity_id"), code = code, value = value)
            }
            // skutočný tvar: {"entity_id":"delay","executor_property":{"delay_seconds":30}}; starší tvar Domova 1.77 – 1.79: hours / minutes / seconds
            "delay" -> return Act("delay", seconds = p?.let { GatewayScenes.delaySeconds(it) } ?: 0)
        }
        return Act("other", entity = a.str("entity_id"), other = actionOther(ex))
    }

    private fun parseWindow(t: JSONObject?): Triple<SceneWindow?, String?, List<String>> {
        if (t == null) return Triple(null, null, emptyList())
        fun hm(s: String): String? = s.trim().let { if (it.length >= 5 && GatewayRule.validTime(it.take(5))) it.take(5) else null }
        val s = hm(t.str("start"))
        val e = hm(t.str("end"))
        val loops = t.str("loops").ifBlank { null }
        if (s == null && e == null) return Triple(null, loops, emptyList())
        if (s == null || e == null) return Triple(null, loops, listOf("Čas platnosti pravidla má neznámy tvar."))
        if (s == "00:00" && e == "23:59") return Triple(null, loops, emptyList())
        return Triple(SceneWindow(s, e), loops, emptyList())
    }

    /** Prečíta jedno pravidlo (detail alebo položku zo zoznamu). Nikdy nevyhodí chybu. */
    fun parse(o: JSONObject): Parsed {
        val shape = ArrayList<String>()
        val conds = (o.opt("conditions") as? JSONArray)?.let { a -> (0 until a.length()).map { parseCond(a.opt(it)) } }.orEmpty()
        val acts = (o.opt("actions") as? JSONArray)?.let { a -> (0 until a.length()).map { parseAct(a.opt(it)) } }.orEmpty()
        if (!o.has("conditions") && !o.has("actions")) shape += "Odpoveď neobsahuje podmienky ani akcie (načítal sa len zoznam)."
        val (w, loops, wProblems) = parseWindow(o.obj("effective_time"))
        shape += wProblems
        val status = o.str("status").ifBlank { o.str("enabled") }.ifBlank { o.str("is_enable") }
        // pravidlo bez uvedeného stavu berieme ako zapnuté
        val enabled = status.isBlank() || GatewayScenes.isEnabled(status)
        return Parsed(
            id = o.str("id"), name = o.str("name"), enabled = enabled, mode = o.str("running_mode").lowercase(Locale.ROOT),
            decision = o.str("decision_expr").lowercase(Locale.ROOT), conds = conds, acts = acts, window = w, loops = loops, shape = shape, raw = o,
            spaceId = o.str("space_id"),
        )
    }

    // ------------------------------------------------------------ preklad do modelu Domova

    /** Jedna preložená časť (jedno pravidlo v Tuya). Použiteľná, ak [problems] je prázdne. */
    data class Single(
        val p: Parsed,
        /** Device ID zariadenia v appke (rozpoznaného podľa ID z Tuya), prázdne = nenájdené. */
        val trigDev: String = "",
        val trigCode: String = "",
        val trigValue: Any? = null,
        val targetDev: String = "",
        /** ID spúšťača a cieľa tak, ako sú v pravidle v Tuya (entity_id). */
        val trigEntity: String = "",
        val targetEntity: String = "",
        /** Príkazy (kód → hodnota) pred oneskorením, alebo všetky, ak oneskorenie nie je. */
        val issues: List<Pair<String, Any?>> = emptyList(),
        /** Oneskorenie na začiatku (pred príkazmi), v sekundách. */
        val delaySec: Int = 0,
        /** Oneskorenie po prvých príkazoch a príkazy po ňom (napr. zapnúť, po 30 s vypnúť). */
        val thenSec: Int = 0,
        val thenIssues: List<Pair<String, Any?>> = emptyList(),
        val problems: List<String> = emptyList(),
    )

    private val MOTION = DeviceAdd.MOTION_VALUES

    private fun devName(devices: List<Device>, id: String): String = devices.find { id in DeviceMatch.ids(it) }?.name ?: "zariadenie ${id.takeLast(6)}"

    /** Kód spúšťača: číslo DP bez popisu (napr. 101 = small_move) sa nahradí kódom radaru zo schémy zariadenia. */
    fun triggerCode(dev: Device?, code: String, value: Any?): String {
        if (dev == null) return code
        if (code.all { it.isDigit() }) {
            dev.schema[code]?.let { return it.code }
            if (value?.toString()?.lowercase(Locale.ROOT) in MOTION) {
                dev.schema.values.firstOrNull { it.code == "human_motion_state" }?.let { return it.code }
                dev.schema.values.firstOrNull { it.code == "presence_state" }?.let { return it.code }
                dev.schema.values.firstOrNull { it.code == "pir" || it.code == "pir_state" }?.let { return it.code }
            }
        }
        return code
    }

    private fun convert(p: Parsed, devices: List<Device>, cloud: List<CloudDevice>, room: SceneRoom?): Single {
        val problems = ArrayList<String>(p.shape)
        val devConds = p.conds.filter { it.device }
        val others = p.conds.filter { !it.device }
        if (p.conds.isEmpty() && p.shape.isEmpty()) problems += "Pravidlo nemá žiadnu podmienku."
        if (others.isNotEmpty()) problems += "Nepodporované – len na zobrazenie: " + others.mapNotNull { it.other }.distinct().joinToString(", ") + "."
        if (p.conds.size > 1 && others.isEmpty()) problems += "Pravidlo má ${p.conds.size} podmienok" + (if (p.decision == "or") " (alebo)" else " naraz") + " – Domov vie len jednu."
        val c = devConds.singleOrNull()
        if (c != null && c.comparator != "==") problems += "Podmienka nie je „rovná sa“ (${c.comparator}) – Domov vie len presnú hodnotu."
        if (c != null && c.value == null) problems += "Podmienka nemá hodnotu."
        val trigDev = c?.let { DeviceMatch.resolve(devices, it.entity, cloud, room) }
        if (c != null && trigDev == null) problems += "Spúšťač „${devName(devices, c.entity)}“ nie je v appke Domov."
        val code = if (c != null) triggerCode(trigDev, c.code, c.value) else ""
        // akcie: [oneskorenie] príkazy, alebo príkazy + oneskorenie + príkazy jednému zariadeniu
        var lead = 0
        var then = 0
        val first = ArrayList<Pair<String, Any?>>()
        val after = ArrayList<Pair<String, Any?>>()
        var target = ""
        var delays = 0
        if (p.acts.isEmpty() && p.shape.isEmpty()) problems += "Pravidlo nemá žiadnu akciu."
        p.acts.forEachIndexed { i, a ->
            when (a.kind) {
                "delay" -> {
                    delays++
                    when {
                        delays > 1 -> problems += "Pravidlo má viac oneskorení – Domov vie jedno."
                        i == 0 && p.acts.size > 1 -> lead = a.seconds
                        i > 0 && i < p.acts.size - 1 -> then = a.seconds
                        else -> problems += "Oneskorenie na konci pravidla nič nerobí – nedá sa previesť."
                    }
                }
                "issue" -> {
                    if (target.isBlank()) target = a.entity
                    if (a.entity != target) problems += "Pravidlo ovláda viac zariadení naraz – Domov vie jedno (rozdeľ ho v Smart Life)."
                    if (then > 0) after += a.code to a.value else first += a.code to a.value
                }
                else -> problems += "Nepodporované – len na zobrazenie: ${a.other}."
            }
        }
        val targetDev = DeviceMatch.resolve(devices, target, cloud, room)
        if (target.isNotBlank() && targetDev == null) problems += "Cieľ „${devName(devices, target)}“ nie je v appke Domov."
        if (p.loops != null && p.loops != "1111111") problems += "Pravidlo platí len v niektoré dni týždňa – Domov pozná len každý deň."
        return Single(
            p, trigDev?.devId.orEmpty(), code, c?.value, targetDev?.devId.orEmpty(), c?.entity.orEmpty(), target,
            first, lead, then, after, problems.distinct(),
        )
    }

    /**
     * Jas zariadenia v % z hodnoty v pravidle – rovnako ako Smart Life: pri rozsahu do 1000 (bright_value 10–1000) percent = raw / 10,
     * takže 110 = 11 %, 1000 = 100 %. Pri inom rozsahu (0–255, 0–100) lineárne podľa maxima.
     */
    fun percentOf(raw: Number, min: Long?, max: Long?): Int {
        val hi = max ?: 1000L
        if (hi in 1..999) return Math.round(raw.toDouble() * 100.0 / hi).toInt().coerceIn(1, 100)
        return Math.round(raw.toDouble() / 10.0).toInt().coerceIn(1, 100)
    }

    /** Teplota farby v % (0 = teplá, 100 = studená) z hodnoty v rozsahu zariadenia (bez popisu 0–1000). */
    fun tempPercent(raw: Number, min: Long?, max: Long?): Int {
        val lo = min ?: 0L
        val hi = max ?: 1000L
        return if (hi > lo) Math.round((raw.toDouble() - lo) * 100.0 / (hi - lo)).toInt().coerceIn(0, 100) else 0
    }

    /**
     * Príkazy cieľa → akcia Domova. Vráti akciu a kódy vypínača / jasu / teploty, alebo dôvod, prečo to nejde.
     */
    data class ActionConv(val action: SceneAction?, val switchCode: String = "", val brightCode: String = "", val tempCode: String = "", val problem: String? = null)

    fun convertAction(target: Device, issues: List<Pair<String, Any?>>): ActionConv {
        var on: Boolean? = null
        var sw = ""
        var bright: Int? = null
        var temp: Int? = null
        var bc = ""
        var tc = ""
        var brightRaw: Long? = null
        val switches = SceneDps.lightSwitchCodes(target).toSet()
        for ((code, v) in issues) {
            val dp = target.schema.values.firstOrNull { it.code == code }
            when {
                code == "work_mode" && v?.toString() == "white" -> {}
                v is Boolean && (code in switches || code.startsWith("switch")) && on == null -> { on = v; sw = code }
                code.startsWith("bright_value") && v is Number -> { bc = code; bright = percentOf(v, dp?.min, dp?.max); brightRaw = v.toLong() }
                code.startsWith("temp_value") && v is Number -> { tc = code; temp = tempPercent(v, dp?.min, dp?.max) }
                else -> return ActionConv(null, problem = "Nepodporované – len na zobrazenie: príkaz „${DpNames.name(target, code)}“ " +
                    "(${v?.let { if (v is Boolean) (if (v) "zapnuté" else "vypnuté") else SceneDps.valueLabel(code, v) } ?: "?"}) sa v pravidlách Domova nepoužíva.")
            }
        }
        if (on == null) return ActionConv(null, problem = "Pravidlo nezapína ani nevypína cieľ (chýba príkaz vypínača).")
        if (!on && (bright != null || temp != null)) return ActionConv(null, problem = "Pravidlo vypína a zároveň mení jas – Domov to nepozná.")
        return ActionConv(SceneAction(on, bright, temp, brightRaw = brightRaw), sw, bc, tc)
    }

    // ------------------------------------------------------------ zlúčenie polovíc cez polnoc

    /** Jedno pravidlo na zobrazenie a prevzatie: jedno alebo dve pravidlá Tuya (polnoc: 23:00–23:59 + 00:00–06:00 = 23:00–6:00). */
    data class Imported(
        val parts: List<Single>,
        val window: SceneWindow?,
        val action: SceneAction?,
        val switchCode: String,
        val brightCode: String,
        val tempCode: String,
        /** Vypnúť po X min bez pohybu (pravidlo „nikto → počkať → vypnúť“, celé minúty). */
        val offAfter: Int?,
        val problems: List<String>,
        val summary: String,
        /** Všetky ID zariadení pravidla (z Tuya aj z appky: Device ID, cid, id) na porovnanie s miestnosťou. */
        val devices: Set<String>,
        val triggerName: String = "",
        val targetName: String = "",
        /** ID z Tuya, ktoré sa nepodarilo priradiť zariadeniu v appke. */
        val unresolved: List<String> = emptyList(),
    ) {
        val ids get() = parts.map { it.p.id }
        val first get() = parts.first()
        val enabled get() = parts.all { it.p.enabled }
        val mode: String get() = GatewayScenes.worstMode(parts.map { it.p.mode })
        val convertible get() = problems.isEmpty()
    }

    private fun sameCore(a: Single, b: Single) =
        a.trigDev == b.trigDev && a.trigCode == b.trigCode && a.trigValue?.toString() == b.trigValue?.toString() && a.targetDev == b.targetDev &&
            a.issues == b.issues && a.delaySec == b.delaySec && a.thenSec == b.thenSec && a.thenIssues == b.thenIssues &&
            a.p.enabled == b.p.enabled && a.problems.isEmpty() && b.problems.isEmpty() && a.targetDev.isNotBlank()

    /** Zlúči páry „začiatok–23:59“ + „00:00–koniec“ (rovnaký spúšťač, cieľ a akcia) späť na jedno okno cez polnoc. */
    private fun mergeHalves(singles: List<Single>): List<List<Single>> {
        val used = HashSet<String>()
        val out = ArrayList<List<Single>>()
        for (a in singles) {
            if (a.p.id in used) continue
            val aw = a.p.window
            if (aw != null && aw.end == "23:59" && aw.start != "00:00" && a.problems.isEmpty()) {
                val b = singles.firstOrNull { b ->
                    b.p.id !in used && b.p.id != a.p.id && b.p.window?.start == "00:00" && sameCore(a, b) &&
                        (b.p.window?.end ?: "99") < aw.start
                }
                if (b != null) { used += a.p.id; used += b.p.id; out += listOf(a, b); continue }
            }
            used += a.p.id
            out += listOf(a)
        }
        return out
    }

    private fun windowOf(parts: List<Single>): SceneWindow? =
        if (parts.size == 2) SceneWindow(parts[0].p.window!!.start, parts[1].p.window!!.end) else parts[0].p.window

    /**
     * Prečíta a preloží pravidlá z Tuya (surové JSON) podľa zariadení v appke. [room] a [cloud] (zoznam zariadení z Tuya cloudu)
     * len pomáhajú priradiť ID z Tuya zariadeniu v appke.
     */
    fun analyze(raw: List<JSONObject>, devices: List<Device>, room: SceneRoom? = null, cloud: List<CloudDevice> = emptyList()): List<Imported> {
        val singles = raw.map { convert(parse(it), devices, cloud, room) }
        return mergeHalves(singles).map { build(it, devices, cloud) }
    }

    private fun build(parts: List<Single>, devices: List<Device>, cloud: List<CloudDevice>): Imported {
        val s = parts.first()
        val problems = ArrayList(parts.flatMap { it.problems }.distinct())
        val window = windowOf(parts)
        val target = devices.find { it.devId == s.targetDev }
        val trig = devices.find { it.devId == s.trigDev }
        var action: SceneAction? = null
        var sw = ""; var bc = ""; var tc = ""
        var off: Int? = null
        if (problems.isEmpty() && target != null && trig != null) {
            val conv = convertAction(target, s.issues)
            if (conv.problem != null) problems += conv.problem
            else {
                action = conv.action; sw = conv.switchCode; bc = conv.brightCode; tc = conv.tempCode
                val a = action!!
                if (s.thenSec > 0) {
                    // zapnúť, po N s vypnúť
                    val offs = s.thenIssues.singleOrNull()
                    when {
                        !a.on -> problems += "Po vypnutí nasleduje ďalší príkaz – Domov to nepozná."
                        offs == null || offs.second != false || (sw.isNotBlank() && offs.first != sw && !offs.first.startsWith("switch")) ->
                            problems += "Po oneskorení Domov vie len vypnúť cieľ."
                        s.thenSec !in 1..GatewayScenes.MAX_DELAY_SEC -> problems += "Oneskorenie ${RuleText.duration(s.thenSec)} je mimo rozsahu 1 s – 12 h."
                        else -> action = a.copy(offAfterSec = s.thenSec)
                    }
                }
                if (s.delaySec > 0) {
                    val isNone = s.trigValue?.toString()?.lowercase(Locale.ROOT) == "none"
                    when {
                        a.on -> problems += "Oneskorenie pred zapnutím sa v Domove nedá (je len „zapnúť, po N vypnúť“ a „po N vypnúť“)."
                        s.delaySec !in 1..GatewayScenes.MAX_DELAY_SEC -> problems += "Oneskorenie ${RuleText.duration(s.delaySec)} je mimo rozsahu 1 s – 12 h."
                        isNone && window == null && s.p.enabled && s.delaySec % 60 == 0 && s.delaySec / 60 in 1..720 -> off = s.delaySec / 60
                        else -> action = a.copy(offAfterSec = s.delaySec)
                    }
                }
            }
        }
        val resolved = listOfNotNull(trig, target)
        val entities = parts.flatMap { it.p.conds.map { c -> c.entity } + it.p.acts.filter { a -> a.kind == "issue" }.map { a -> a.entity } }.filter { it.isNotBlank() }.toSet()
        val devs = resolved.flatMap { DeviceMatch.ids(it) }.toSet() + entities
        val unresolved = entities.filter { e -> DeviceMatch.resolve(devices, e, cloud) == null }
        return Imported(
            parts, window, action, sw, bc, tc, off, problems.distinct(), summary(parts, window, action, off, devices, target), devs,
            triggerName = trig?.name ?: parts.firstNotNullOfOrNull { p -> p.p.conds.firstOrNull { it.device }?.let { devName(devices, it.entity) } }.orEmpty(),
            targetName = target?.name ?: s.targetEntity.takeIf { it.isNotBlank() }?.let { devName(devices, it) }.orEmpty(),
            unresolved = unresolved,
        )
    }

    // ------------------------------------------------------------ slovenský popis

    private val PRESS_WORDS = setOf("click", "single_click", "single", "press", "double_click", "double", "long_press", "long", "hold")

    /** Čo spúšťač nahlási po „Keď“: „veľký pohyb“, „sa zapne“, „dvojklik“; ostatné s názvom hodnoty („Teplota: 25“). */
    private fun condText(c: Cond, devices: List<Device>): String {
        if (!c.device) return "nepodporované (${c.other})"
        val dev = devices.find { c.entity in DeviceMatch.ids(it) }
        val code = triggerCode(dev, c.code, c.value)
        val rel = if (c.comparator == "==") "" else " (${c.comparator})"
        val v = c.value
        val plain = v == null || (v is Boolean && code.startsWith("switch")) || v.toString().lowercase(Locale.ROOT).let { it in MOTION || it in PRESS_WORDS }
        val what = if (v == null) DpNames.name(dev, code) else if (plain) RuleText.trigger(code, v) else "${DpNames.name(dev, code)}: ${SceneDps.valueLabel(code, v)}"
        return what + rel
    }

    /** Príkazy cieľa po ľudsky: „zapnúť na 100 %“, „vypnúť“, „teplota 30 %“, inak „Názov: hodnota“ – nikdy surový kód ani „Jas 1000“. */
    private fun issuesText(dev: Device?, issues: List<Pair<String, Any?>>): String {
        var on: Boolean? = null
        val extra = ArrayList<String>()
        val rest = ArrayList<String>()
        for ((code, v) in issues) {
            val dp = dev?.schema?.values?.firstOrNull { it.code == code }
            when {
                code == "work_mode" && v?.toString() == "white" -> {}
                v is Boolean && (code.startsWith("switch") || code in (dev?.let { SceneDps.lightSwitchCodes(it) }.orEmpty())) && on == null -> on = v
                code.startsWith("bright_value") && v is Number -> extra += "na ${percentOf(v, dp?.min, dp?.max)} %"
                code.startsWith("temp_value") && v is Number -> extra += "teplota ${tempPercent(v, dp?.min, dp?.max)} %"
                else -> rest += "${DpNames.name(dev, code)}: " + (v?.let { if (it is Boolean) (if (it) "áno" else "nie") else SceneDps.valueLabel(code, it) } ?: "?")
            }
        }
        val head = when (on) { true -> "zapnúť"; false -> "vypnúť"; null -> "" }
        return (listOf((head + (if (extra.isNotEmpty()) " " + extra.joinToString(", ") else "")).trim()).filter { it.isNotBlank() } + rest).joinToString(", ")
    }

    /** „Keď veľký pohyb, 23:00–7:00 → stmievač chodba zapnúť na 10 %, po 30 s vypnúť“ (spúšťač sa uvádza zvlášť, nie v riadku). */
    fun summary(parts: List<Single>, window: SceneWindow?, action: SceneAction?, off: Int?, devices: List<Device>, target: Device?): String {
        val s = parts.first()
        val p = s.p
        val sb = StringBuilder("Keď ")
        sb.append(if (p.conds.isEmpty()) "(bez podmienky)" else p.conds.joinToString(if (p.decision == "or") " alebo " else " a ") { condText(it, devices) })
        (window ?: p.window)?.let { sb.append(", ").append(RuleText.window(it)) }
        sb.append(" → ")
        val targetName = target?.name ?: s.targetEntity.takeIf { it.isNotBlank() }?.let { devName(devices, it) }
        val prefix = targetName?.let { "$it " }.orEmpty()
        when {
            p.acts.isEmpty() -> sb.append("(bez akcie)")
            action != null || off != null -> sb.append(prefix).append(if (off != null) "vypnúť po ${RuleText.duration(off * 60)} bez pohybu" else RuleText.action(action!!))
            else -> {
                val items = ArrayList<String>()
                val t = devices.find { it.devId == s.targetDev }
                if (s.delaySec > 0) items += "po ${RuleText.duration(s.delaySec)}"
                if (s.issues.isNotEmpty()) items += issuesText(t, s.issues)
                if (s.thenSec > 0) items += "po ${RuleText.duration(s.thenSec)}"
                if (s.thenIssues.isNotEmpty()) items += issuesText(t, s.thenIssues)
                p.acts.filter { it.kind == "other" }.forEach { items += "nepodporované (${it.other})" }
                if (s.issues.isEmpty() && s.thenIssues.isEmpty() && items.isEmpty()) p.acts.filter { it.kind == "delay" }.forEach { items += "po ${RuleText.duration(it.seconds)}" }
                sb.append(prefix).append(items.joinToString(", "))
            }
        }
        if (!parts.all { it.p.enabled }) sb.append(" (vypnuté)")
        return sb.toString()
    }

    // ------------------------------------------------------------ označenia v zozname

    fun modeText(mode: String): String = when (mode.lowercase(Locale.ROOT)) {
        "local" -> "Vykonáva brána sama, aj bez internetu"
        "lan" -> "Vykonáva brána v domácej sieti"
        "cloud" -> "Vykonáva Tuya cez internet (bez internetu nefunguje)"
        "" -> "Neznáme, kto ho vykonáva"
        else -> "Spôsob vykonávania: $mode"
    }

    /** Týka sa pravidlo zariadení tejto miestnosti? Zhoda podľa Device ID, cid aj interného id (zariadenie môže byť v appke pod cid). */
    fun touchesRoom(r: Imported, room: SceneRoom, devices: List<Device> = emptyList()): Boolean {
        val keys = DeviceMatch.roomKeys(room, devices)
        return r.devices.any { it in keys }
    }

    /** Text na ladenie: aké ID má miestnosť a ako sa ID z pravidiel priradili zariadeniam appky (pre Pokročilé). */
    fun diagnose(rules: List<Imported>, devices: List<Device>, room: SceneRoom, cloud: List<CloudDevice> = emptyList()): String = buildString {
        appendLine("Miestnosť „${room.name}“: zariadenia v zozname = ${room.devices.joinToString(", ").ifBlank { "žiadne" }}")
        val keys = DeviceMatch.roomKeys(room, devices)
        appendLine("Všetky ID miestnosti: ${keys.joinToString(", ").ifBlank { "žiadne" }}")
        devices.filter { DeviceMatch.ids(it).any { id -> id in keys } }.forEach { appendLine("  v miestnosti: ${it.name} · devId=${it.devId} cid=${it.cid.ifBlank { "-" }} id=${it.id.take(8)}") }
        rules.forEach { r ->
            appendLine("Pravidlo ${r.ids.joinToString("+")}: " + r.first.p.name)
            r.first.p.conds.filter { it.device }.forEach { c -> appendLine("  spúšťač ${c.entity} → " + (DeviceMatch.resolve(devices, c.entity, cloud, room)?.let { "${it.name} (devId=${it.devId}, cid=${it.cid.ifBlank { "-" }})" } ?: "nenájdené v appke")) }
            r.first.p.acts.filter { it.kind == "issue" }.map { it.entity }.distinct().forEach { e -> appendLine("  cieľ $e → " + (DeviceMatch.resolve(devices, e, cloud, room)?.let { "${it.name} (devId=${it.devId}, cid=${it.cid.ifBlank { "-" }})" } ?: "nenájdené v appke")) }
            appendLine("  týka sa miestnosti: " + touchesRoom(r, room, devices))
        }
    }.trimEnd()

    // ------------------------------------------------------------ zoznam z cloudu

    /** Položky zo zoznamu (GET /v2.0/cloud/scene/rule): result.list / result.data / result ako pole. */
    fun listItems(res: JSONObject): List<JSONObject> {
        val r = res.opt("result")
        val arr = when (r) {
            is JSONArray -> r
            is JSONObject -> r.optJSONArray("list") ?: r.optJSONArray("data") ?: r.optJSONArray("rules") ?: JSONArray()
            else -> JSONArray()
        }
        return (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }
    }

    /** Detail pravidla z odpovede GET /v2.0/cloud/scene/rule/{id} (result), inak null. */
    fun detailOf(res: JSONObject): JSONObject? = res.optJSONObject("result")?.takeIf { it.length() > 0 }

    /**
     * Stiahne všetky automatizácie domova ([space]) a ku každej jej detail. Chyby jedného detailu nezastavia ostatné –
     * také pravidlo ostane s tým, čo bolo v zozname (a dôvodom v [failed]).
     */
    fun fetchAll(api: RuleReader, space: String, log: (String) -> Unit = {}): Fetched {
        val items = ArrayList<JSONObject>()
        var page = 1
        while (page <= 5) {
            val res = api.list(space, page, 100)
            items += listItems(res)
            if (!GatewayScenes.hasMore(res, 100)) break
            page++
        }
        val unique = items.filter { it.str("id").isNotBlank() }.distinctBy { it.str("id") }
        val failed = ArrayList<String>()
        val out = unique.map { item ->
            val id = item.str("id")
            try {
                detailOf(api.get(id))?.let { d -> if (!d.has("id")) d.put("id", id); d } ?: item.also { failed += id }
            } catch (e: Exception) {
                failed += id
                log("Detail pravidla $id sa nenačítal: ${e.message}")
                item
            }
        }
        return Fetched(out, failed)
    }

    data class Fetched(val rules: List<JSONObject>, val failed: List<String>)
}

/** Čítanie pravidiel Tuya (v appke TuyaCloudClient, v testoch falošné). Zámerne len GET – žiadne zápisy. Chyba = CloudException. */
interface RuleReader {
    fun get(id: String): JSONObject
    fun list(spaceId: String, page: Int, size: Int): JSONObject
}

/** Skutočné čítanie cez Tuya cloud; [log] dostane každú požiadavku a odpoveď (ladiaci záznam). */
class CloudRuleReader(private val client: TuyaCloudClient, private val log: (String) -> Unit) : RuleReader {
    private fun pretty(o: JSONObject) = runCatching { o.toString(2) }.getOrDefault(o.toString())

    private fun <T : JSONObject> call(what: String, block: () -> T): T {
        log("→ $what")
        try {
            return block().also { log("← " + pretty(it)) }
        } catch (e: Exception) {
            log("← CHYBA\n" + GatewayRule.errorText(e))
            throw e
        }
    }

    override fun get(id: String) = call("GET /v2.0/cloud/scene/rule/$id") { client.ruleGet(id) }
    override fun list(spaceId: String, page: Int, size: Int) =
        call("GET /v2.0/cloud/scene/rule?space_id=$spaceId&page_no=$page&type=automation") { client.ruleListPage(spaceId, page, size) }
}
