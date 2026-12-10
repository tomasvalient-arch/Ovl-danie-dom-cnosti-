package sk.domov.ovladanie

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/*
 * Miestnosti a čítanie pravidiel z Tuya (od 1.84.0 len na čítanie). Domov už NIKDY nezapisuje pravidlá ani scény do Tuya:
 * pravidlá sa nastavujú v aplikácii Smart Life a Domov ich iba zobrazuje (TuyaImport.analyze → TuyaRulesView).
 * Súbor nepoužíva Android, testuje sa v JVM (tools/GatewayScenesTest.kt).
 */

// ------------------------------------------------------------ popis (zobrazenie pravidiel z Tuya)

/** Čo vypínač nahlási: kód DP a hodnota (switch_1 = true, switch1_value = "double_click", presence_state = "presence"). */
data class SceneTrigger(val code: String, val value: Any)

/**
 * Čo urobí svetlo: zapnúť / vypnúť, pri zapnutí voliteľne jas a teplota farby v % (null = nemeniť).
 * [offAfterSec] (od 1.80.0, v sekundách): pri zapnutí „po N s vypnúť“ (zapnúť, počkať, vypnúť), pri vypnutí „počkať N s a vypnúť“.
 */
data class SceneAction(
    val on: Boolean,
    val bright: Int? = null,
    val temp: Int? = null,
    val offAfterSec: Int? = null,
    /**
     * Od 1.81.0: pôvodná hodnota jasu v pravidle Tuya (napr. 110), uložená spolu s [bright] v %. Ak ju používateľ nezmenil
     * (posuvník jasu), pošle sa späť presne táto hodnota, nie prepočítaná z % (10 % = 109).
     */
    val brightRaw: Long? = null,
)

/** Časové okno HH:mm – HH:mm každý deň; začiatok neskôr ako koniec = cez polnoc (22:00 – 06:00). */
data class SceneWindow(val start: String, val end: String)

/**
 * Miestnosť: názov + [devices] (Device ID zariadení v miestnosti; jedno zariadenie môže byť vo viacerých miestnostiach).
 * Od 1.84.0 miestnosť nemá žiadne vlastné pravidlá: pravidlá sa nastavujú v aplikácii Smart Life a Domov ich len číta.
 */
data class SceneRoom(
    val id: String = newSceneId(),
    val name: String,
    val devices: List<String> = emptyList(),
)

fun newSceneId(): String = UUID.randomUUID().toString().replace("-", "").take(12)

// ------------------------------------------------------------ výber DP zo schémy (spec + model vecí)

/** Jedna možnosť spúšťača: kód, hodnota a slovenský popis. */
data class TriggerOption(val code: String, val value: Any, val label: String)

/** Tlačidlo / okruh vypínača ([key] = číslo z kódu, "" = bez čísla, "presence" = radar). [guessed] = schéma chýba. */
data class SwitchChannel(val key: String, val label: String, val options: List<TriggerOption>, val guessed: Boolean = false, val advanced: Boolean = false)

object SceneDps {
    /** Hodnoty výberu, ktoré znamenajú stlačenie tlačidla (bezdrôtové scénické vypínače). */
    private val PRESS = setOf("click", "single_click", "double_click", "long_press", "press", "single", "double", "long", "hold")
    private val PRESENCE_CODES = setOf("presence_state", "pir_state", "presence", "occupancy", "human_state", "human_motion_state", "motion_state")
    private val NOT_TRIGGER = listOf("backlight", "inching", "child", "relay_status", "light_mode", "countdown", "random", "cycle", "led", "indicator", "do_not_disturb")

    private fun channelOf(code: String): String = Regex("""\d+""").find(code)?.value?.trimStart('0')?.ifEmpty { "0" } ?: ""

    private fun isPresence(dp: DpSchema) = dp.type == DpType.ENUM &&
        (dp.code in PRESENCE_CODES || dp.range.any { it == "presence" || it == "pir" || it == "small_move" || it == "large_move" })
    private fun isPress(dp: DpSchema) = dp.type == DpType.ENUM && dp.range.any { it.lowercase() in PRESS }
    private fun isSwitch(dp: DpSchema) = dp.type == DpType.BOOLEAN && dp.code.startsWith("switch") && NOT_TRIGGER.none { dp.code.contains(it) }

    /** Kódy senzora pohybu, pri ktorých „none“ znamená „žiadny pohyb“ (pri radare presence_state ostáva „nikto“). */
    private val MOTION_CODES = setOf("human_motion_state", "motion_state", "pir", "pir_state")
    val MOTION_CODE_SET: Set<String> get() = MOTION_CODES

    /** Vedľajšie hodnoty vypínača, ktoré nie sú zapnutie / vypnutie zariadenia (podsvietenie, odpočet, detská poistka…). */
    private val AUX_SWITCH = listOf("backlight", "inching", "child", "countdown", "random", "cycle", "relay_status", "light_mode", "do_not_disturb", "indicator")

    /** Kód boolean hodnoty, ktorá zariadenie zapína / vypína (switch, switch_1, switch_led…), nie vedľajšie nastavenie. */
    fun isTargetSwitchCode(code: String): Boolean = code.lowercase().let { c -> c.startsWith("switch") && AUX_SWITCH.none { c.contains(it) } }

    private fun isContact(dp: DpSchema) = dp.type == DpType.BOOLEAN && TriggerText.isContact(dp.code)
    private fun isAlarm(dp: DpSchema) = dp.type == DpType.ENUM && dp.range.any { it.lowercase() == "alarm" }

    fun valueLabel(code: String, v: Any): String = when (v) {
        true -> if (code.startsWith("switch")) "zapnutie" else if (TriggerText.isContact(code)) "otvorené" else "${DpNames.generic(code).lowercase()}: áno"
        false -> if (code.startsWith("switch")) "vypnutie" else if (TriggerText.isContact(code)) "zatvorené" else "${DpNames.generic(code).lowercase()}: nie"
        else -> when (v.toString().lowercase()) {
            "click", "single_click", "single", "press" -> "krátke stlačenie"
            "double_click", "double" -> "dvojité stlačenie"
            "long_press", "long", "hold" -> "dlhé stlačenie"
            "alarm" -> "poplach"
            "normal" -> "v poriadku"
            "presence", "pir" -> "niekto je tu"
            "none" -> if (code in MOTION_CODES) "žiadny pohyb" else "nikto"
            "peaceful" -> "pokoj (niekto sedí)"
            "motion", "move" -> "pohyb"
            "small_move" -> "malý pohyb"
            "large_move" -> "veľký pohyb"
            "on" -> "zapnuté"
            "off" -> "vypnuté"
            "memory" -> "posledný stav"
            "open", "opened" -> "otvorené"
            "close", "closed" -> "zatvorené"
            "white" -> "biela"
            "colour", "color" -> "farebná"
            else -> v.toString().replace('_', ' ')
        }
    }

    private fun options(dp: DpSchema): List<TriggerOption> = when (dp.type) {
        DpType.BOOLEAN -> listOf(true, false)
        DpType.ENUM -> dp.range
        else -> emptyList()
    }.map { TriggerOption(dp.code, it, valueLabel(dp.code, it)) }

    /**
     * Tlačidlá a okruhy vypínača: boolean switch_N (zapnutie / vypnutie), výbery s klik / dvojklik / dlhé stlačenie
     * (switchN_value…) zoskupené podľa čísla v kóde a radar (presence_state). Bez vhodných DP: všetky boolean a výbery;
     * bez schémy odhad switch_1 (true / false) s [SwitchChannel.guessed].
     */
    fun channels(d: Device): List<SwitchChannel> {
        val dps = d.schema.values.distinctBy { it.code }.sortedBy { it.code }
        val presence = dps.filter(::isPresence)
        val buttons = dps.filter { (isSwitch(it) || isPress(it)) && !isPresence(it) }
        val out = ArrayList<SwitchChannel>()
        val byChannel = buttons.groupBy { channelOf(it.code) }.toSortedMap(compareBy({ it.toIntOrNull() ?: Int.MAX_VALUE }, { it }))
        val numbered = byChannel.keys.count { it.isNotEmpty() }
        for ((key, list) in byChannel) {
            // boolean (zapnutie / vypnutie) pred výbermi
            val opts = list.sortedBy { it.type != DpType.BOOLEAN }.flatMap(::options)
            val label = when {
                key.isEmpty() -> if (numbered == 0) "Vypínač" else "Hlavný"
                numbered == 1 && byChannel.size == 1 -> "Vypínač"
                else -> "Tlačidlo $key"
            }
            out += SwitchChannel(key, label, opts)
        }
        if (presence.isNotEmpty()) out += SwitchChannel("presence", "Radar (prítomnosť)", presence.flatMap(::options))
        val contacts = dps.filter(::isContact)
        if (contacts.isNotEmpty()) out += SwitchChannel("contact", "Dvere / okno", contacts.flatMap(::options))
        val alarms = dps.filter { isAlarm(it) && !isPresence(it) }
        if (alarms.isNotEmpty()) out += SwitchChannel("alarm", "Poplachový senzor", alarms.flatMap(::options))
        if (out.isNotEmpty()) return out
        // od 1.83.0: ostatné hodnoty (napr. stav samotného svetla) sú „Pokročilé“, nie hlavný spúšťač
        val any = dps.filter { it.type == DpType.BOOLEAN || it.type == DpType.ENUM }
        if (any.isNotEmpty()) return listOf(SwitchChannel("", "Všetky hodnoty", any.flatMap(::options), advanced = true))
        return listOf(SwitchChannel("1", "Vypínač (odhad)", options(DpSchema("switch_1", DpType.BOOLEAN)), guessed = true))
    }

    fun channel(d: Device, key: String): SwitchChannel? = channels(d).find { it.key == key }

    /** Vypínač svetla: switch_led…, potom switch…, potom iné boolean; bez schémy switch_led. */
    fun lightSwitchCodes(d: Device): List<String> {
        val b = d.schema.values.filter { it.type == DpType.BOOLEAN }.map { it.code }.distinct()
            .filter { c -> NOT_TRIGGER.none { c.contains(it) && it != "led" } }
            .sortedWith(compareBy({ !it.startsWith("switch_led") }, { !it.startsWith("switch") }, { it }))
        return b.ifEmpty { listOf("switch_led") }
    }

    fun lightBrightCodes(d: Device): List<String> = GatewayRule.brightDps(d).map { it.code }

    fun lightTempCodes(d: Device): List<String> =
        d.schema.values.filter { it.type == DpType.INTEGER && it.code.startsWith("temp_value") }.map { it.code }.distinct().sorted()

    /** Poradie vypínača svetla: switch_led… (0), switch… (1), iný boolean (2). */
    private fun switchRank(c: String) = if (c.startsWith("switch_led")) 0 else if (c.startsWith("switch")) 1 else 2
}

object GatewayScenes {
    /** Najdlhšie oneskorenie „vypnúť po“ v pravidle z Tuya: 12 hodín (v sekundách). */
    const val MAX_DELAY_SEC = 12 * 3600

    /** Oneskorenie z executor_property v sekundách: delay_seconds, alebo starší tvar hours / minutes / seconds (do 1.79). */
    fun delaySeconds(p: JSONObject): Int {
        fun n(k: String) = p.opt(k)?.toString()?.toDoubleOrNull()?.toInt() ?: 0
        return if (p.has("delay_seconds")) n("delay_seconds") else n("hours") * 3600 + n("minutes") * 60 + n("seconds")
    }

    /** Má zoznam ďalšiu stranu? (has_more, alebo celá strana) */
    fun hasMore(res: JSONObject, size: Int): Boolean {
        val r = res.optJSONObject("result") ?: return false
        if (r.has("has_more")) return r.optBoolean("has_more")
        val total = r.optInt("total", -1)
        val page = r.optInt("page_no", -1)
        if (total >= 0 && page > 0) return page * size < total
        return (r.optJSONArray("list")?.length() ?: 0) >= size
    }

    /** Stav pravidla zapnuté? (status enable / true / 1) */
    fun isEnabled(status: String): Boolean = status.trim().lowercase() in setOf("enable", "enabled", "true", "1", "on", "valid")

    // ------------------------------------------------------------ úpravy zoznamu

    fun updateRoom(rooms: List<SceneRoom>, room: SceneRoom): List<SceneRoom> =
        if (rooms.any { it.id == room.id }) rooms.map { if (it.id == room.id) room else it } else rooms + room

    // ------------------------------------------------------------ JSON (ukladanie a záloha)

    private fun JSONArray?.objects(): List<JSONObject> = if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }

    /** Ukladá sa len id, názov a zariadenia; pravidlá z 1.73 – 1.83 (switches) sa zámerne zahodia. */
    fun toJson(rooms: List<SceneRoom>): String = JSONArray(rooms.map { r ->
        JSONObject().put("id", r.id).put("name", r.name).put("devices", JSONArray(r.devices))
    }).toString()

    /** Načíta miestnosti; neplatný text → prázdny zoznam, neplatné položky sa preskočia. Staré „switches“ (pravidlá Domova) sa ignorujú. */
    fun fromJson(text: String?): List<SceneRoom> {
        if (text.isNullOrBlank()) return emptyList()
        val arr = runCatching { JSONArray(text) }.getOrNull() ?: return emptyList()
        return arr.objects().mapNotNull { r ->
            val id = r.optString("id").ifBlank { return@mapNotNull null }
            fun ids(key: String) = r.optJSONArray(key)?.let { a -> (0 until a.length()).map { a.optString(it).trim() }.filter { it.isNotBlank() } } ?: emptyList()
            // 1.76: „gateways“ = brány miestnosti → od 1.77 členovia miestnosti
            SceneRoom(id, r.optString("name").ifBlank { "Miestnosť" }, devices = (ids("devices") + ids("gateways")).distinct())
        }
    }

    /** Platný text nastavenia miestností? (kontrola zálohy pred obnovením) */
    fun isValidJson(text: String): Boolean = runCatching { JSONArray(text) }.isSuccess

    /** Zlúčenie zálohy: existujúce miestnosti ostanú (podľa ID alebo názvu), chýbajúce sa doplnia zo zálohy. */
    fun merge(current: List<SceneRoom>, backup: List<SceneRoom>): List<SceneRoom> {
        val out = current.toMutableList()
        for (b in backup) {
            val i = out.indexOfFirst { it.id == b.id }.takeIf { it >= 0 } ?: out.indexOfFirst { Rooms.same(it.name, b.name) }
            if (i < 0) { out += b; continue }
            out[i] = out[i].copy(devices = (out[i].devices + b.devices).distinct())
        }
        return out
    }

    /** Súhrnný režim pravidla z jeho častí: najhorší (cloud > lan > local), "" = neznámy. */
    fun worstMode(modesIn: Collection<String>): String {
        val modes = modesIn.map { it.trim().lowercase() }
        return when {
            modes.isEmpty() -> ""
            "cloud" in modes -> "cloud"
            modes.any { it.isBlank() } -> ""
            "lan" in modes -> "lan"
            modes.all { it == "local" } -> "local"
            else -> modes.firstOrNull { it != "local" }.orEmpty()
        }
    }
}
