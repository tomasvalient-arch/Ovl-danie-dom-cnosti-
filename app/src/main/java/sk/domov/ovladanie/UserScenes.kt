package sk.domov.ovladanie

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Vlastné scény (od 1.70.0): pomenovaná skupina zariadení, ktorým sa jedným ťuknutím pošle zapnutie / vypnutie
 * (a svetlám jas, teplota alebo farba). Funguje na domácej WiFi, aj pre Zigbee podzariadenia cez bránu.
 * Čistý Kotlin bez Androidu, aby sa dal otestovať aj mimo telefónu.
 *
 * Bezpečnosť: do scén sa dostanú len svetlá a zásuvky / vypínače. Fritéza, ohrievač, termostat, rolety, senzory a brány
 * nie (rovnaké pravidlá ako Všetko vypnúť – pozri SafeOff).
 */

/**
 * Čo sa má stať s jedným zariadením (alebo s jeho jedným okruhom / zdrojom svetla).
 * [part] "" = celé zariadenie (hlavné svetlo, všetky okruhy); inak kľúč zdroja svetla (LightChannel.key) alebo číslo hodnoty okruhu.
 * [percent], [temp], [hue], [sat] sú len pri zapnutí; null = nemeniť (zariadenie si nechá, čo mal).
 */
data class SceneItem(
    val deviceId: String,
    /** Device ID z Tuya: záloha pre prípad, že sa zariadenie v appke pridá znova s novým ID. */
    val devId: String = "",
    val part: String = "",
    val on: Boolean = true,
    /** Jas 1–100 %. */
    val percent: Int? = null,
    /** Teplota bielej: 0 = teplá, 100 = studená. */
    val temp: Int? = null,
    /** Farba: odtieň 0–359 a sýtosť 0–100. Ak je odtieň zadaný, svetlo svieti farebne (a [temp] sa ignoruje). */
    val hue: Int? = null,
    val sat: Int? = null,
) {
    /** Hodnoty v rozsahu; pri vypnutí sa jas, teplota ani farba nepamätajú. */
    fun clean(): SceneItem {
        if (!on) return copy(percent = null, temp = null, hue = null, sat = null)
        return copy(
            percent = percent?.coerceIn(1, 100),
            temp = temp?.coerceIn(0, 100),
            hue = hue?.let { ((it % 360) + 360) % 360 },
            sat = if (hue != null) (sat ?: 100).coerceIn(0, 100) else null,
        )
    }

    val key: String get() = "$deviceId|$part"
}

data class UserScene(val id: String, val name: String, val items: List<SceneItem> = emptyList())

/** Časť zariadenia, ktorú scéna vie ovládať (celé zariadenie, jeden okruh alebo jeden zdroj svetla). */
data class ScenePart(
    val key: String,
    /** Názov časti (prázdny = jediná časť zariadenia). */
    val name: String,
    val canDim: Boolean,
    val canTemp: Boolean,
    val canColour: Boolean,
)

/** Príkaz pre jedno zariadenie (všetky jeho položky scény spojené do jedného príkazu). */
data class PlanSend(val device: Device, val cmd: Map<String, Any>)

data class PlanSkip(val label: String, val reason: String)

data class ScenePlan(val sends: List<PlanSend>, val skips: List<PlanSkip>)

object UserScenes {
    const val MAX_SCENES = 40
    const val MAX_NAME = 30

    const val SKIP_MISSING = "zariadenie už v appke nie je"
    const val SKIP_KIND = "scény podporujú len svetlá a zásuvky"
    const val SKIP_UNKNOWN = "stav zariadenia zatiaľ nie je známy"
    const val SKIP_PART = "okruh alebo zdroj svetla už zariadenie nemá"

    /** Farby na výber: názov a odtieň. */
    val COLOURS: List<Pair<String, Int>> = listOf(
        "Červená" to 0, "Oranžová" to 25, "Žltá" to 55, "Zelená" to 120,
        "Tyrkysová" to 175, "Modrá" to 220, "Fialová" to 275, "Ružová" to 320,
    )

    fun newId(): String = UUID.randomUUID().toString()

    /** Názov scény: bez medzier na okraji, najviac [MAX_NAME] znakov. */
    fun cleanName(text: String): String = text.trim().replace(Regex("\\s+"), " ").take(MAX_NAME).trim()

    // ------------------------------------------------------------ čo sa dá do scény

    /** Dá sa zariadenie dať do scény (svetlo, zásuvka, vypínač; nikdy fritéza, ohrievač, senzor, brána)? */
    fun allowed(d: Device, values: Map<String, Any>): Boolean {
        val kind = AutoDevices.kind(d, values)
        if (kind != AutoKind.LIGHT && kind != AutoKind.SOCKET) return false
        return !SafeOff.risky(d, values)
    }

    /**
     * Časti zariadenia, ktoré scéna vie ovládať. Prázdne = zariadenie sa do scény dať nedá (alebo appka zatiaľ nepozná
     * jeho hodnoty, napr. Zigbee zariadenie, ktoré ešte neodpovedalo).
     */
    fun parts(d: Device, values: Map<String, Any>): List<ScenePart> {
        if (!allowed(d, values)) return emptyList()
        LightChannels.detect(d, values)?.let { ml ->
            val single = ml.channels.size == 1
            return ml.channels.map { ch -> ScenePart(if (single) "" else ch.key, if (single) "" else ch.name, ch.hasBrightness, ch.hasTemp, ch.hasColour) }
        }
        Light.detect(values, d.schema)?.let { spec ->
            return listOf(ScenePart("", "", canDim = true, canTemp = spec.temp != null, canColour = spec.color != null))
        }
        if (Light.detectDual(values, d.whiteSwitchDp, d.colourSwitchDp) != null) {
            return listOf(ScenePart("", "", canDim = true, canTemp = true, canColour = false))
        }
        val circuits = widgetChannels(d, values)
        if (circuits.isNotEmpty()) return circuits.map { (dp, name) -> ScenePart(dp, name, false, false, false) }
        return if (powerDpOf(d, values) != null) listOf(ScenePart("", "", false, false, false)) else emptyList()
    }

    fun partOf(d: Device, values: Map<String, Any>, key: String): ScenePart? = parts(d, values).firstOrNull { it.key == key }

    // ------------------------------------------------------------ príkazy

    /** Postupné skladanie príkazov: každý nasledujúci sa počíta zo stavu, ktorý po predchádzajúcich vznikne (kvôli mix_rgbcw). */
    private class Chain(var values: Map<String, Any>) {
        val out = LinkedHashMap<String, Any>()
        fun add(c: Map<String, Any>) {
            out.putAll(c)
            values = values + c
        }
    }

    private fun hsvOf(item: SceneItem): Hsv =
        Hsv((item.hue ?: 0).toFloat().coerceIn(0f, 360f), (item.sat ?: 100).coerceIn(0, 100) / 100f, (item.percent ?: 100).coerceIn(1, 100) / 100f)

    /**
     * Príkaz pre jednu položku scény podľa [values] (posledný známy stav zariadenia). Null = príkaz sa nedá zostaviť
     * (zariadenie nemá takú časť, nepozná sa jeho stav).
     */
    fun command(d: Device, values: Map<String, Any>, item0: SceneItem): Map<String, Any>? {
        val item = item0.clean()
        if (!allowed(d, values)) return null
        LightChannels.detect(d, values)?.let { ml -> return channelCommand(ml, values, item) }
        Light.detect(values, d.schema)?.let { spec ->
            val out = LinkedHashMap<String, Any>()
            out[spec.power] = item.on
            if (!item.on) return out
            if (item.hue != null && spec.color != null) {
                out.putAll(Light.colour(spec, hsvOf(item)))
            } else {
                item.percent?.let { out.putAll(Light.whiteBrightness(spec, it)) }
                if (item.temp != null) out.putAll(Light.whiteTemp(spec, item.temp / 100f))
            }
            return out
        }
        Light.detectDual(values, d.whiteSwitchDp, d.colourSwitchDp)?.let { spec ->
            if (!item.on) return Scenes.offCommand(d, values)
            val out = LinkedHashMap<String, Any>()
            powerDpOf(d, values)?.let { out[it] = true }
            spec.whiteSwitch?.let { out[it] = true }
            item.percent?.let { out.putAll(Light.dualWhiteBrightness(spec, it)) }
            item.temp?.let { out.putAll(Light.dualTemp(spec, it / 100f)) }
            return out.ifEmpty { null }
        }
        // zásuvka, vypínač (aj viacokruhový), svetlo len s vypínačom
        if (item.part.isNotBlank()) {
            if (parts(d, values).none { it.key == item.part }) return null
            return mapOf(item.part to item.on)
        }
        val socket = Templates.detect(values, d.schema, d.category) as? SocketTemplate
        val switches = socket?.switches?.filter { values[it] is Boolean }.orEmpty()
        if (switches.isNotEmpty()) return switches.associateWith { item.on }
        val dp = powerDpOf(d, values) ?: return null
        return mapOf(dp to item.on)
    }

    private fun channelCommand(ml: MultiLight, values: Map<String, Any>, item: SceneItem): Map<String, Any>? {
        val ch = if (item.part.isBlank()) ml.main else ml.channels.firstOrNull { it.key == item.part } ?: return null
        val c = Chain(values)
        c.add(LightChannels.setOn(ml, ch, item.on, c.values))
        if (!item.on) return c.out.ifEmpty { null }
        if (item.hue != null && ch.hasColour) {
            c.add(LightChannels.colour(ml, ch, hsvOf(item), c.values))
        } else {
            // zdroj, ktorý vie bielu aj farbu a práve svieti farebne: najprv späť na bielu, inak by jas zmenil farbu
            if ((item.percent != null || item.temp != null) && ch.hasWhite && ch.hasColour) c.add(LightChannels.mode(ch, false))
            item.percent?.let { c.add(LightChannels.brightness(ml, ch, it, c.values)) }
            if (item.temp != null && ch.hasTemp) c.add(LightChannels.temp(ml, ch, item.temp / 100f, c.values))
        }
        return c.out.ifEmpty { null }
    }

    // ------------------------------------------------------------ zachytenie aktuálneho stavu

    /**
     * Položka podľa toho, aké je zariadenie práve teraz (zapnuté / vypnuté, jas, teplota alebo farba).
     * Keď stav nepoznáme, je to len „zapnúť“.
     */
    fun capture(d: Device, values: Map<String, Any>, part: String): SceneItem {
        val base = SceneItem(deviceId = d.id, devId = d.devId, part = part, on = true)
        if (values.isEmpty()) return base
        LightChannels.detect(d, values)?.let { ml ->
            val ch = (if (part.isBlank()) ml.main else ml.channels.firstOrNull { it.key == part }) ?: return base
            val st = LightChannels.read(ml, ch, values)
            if (!st.on) return base.copy(on = false)
            return when {
                st.colourMode && ch.hasColour -> base.copy(percent = st.percent, hue = st.colour.h.roundToInt() % 360, sat = (st.colour.s * 100).roundToInt()).clean()
                else -> base.copy(percent = if (ch.hasBrightness) st.percent else null, temp = if (ch.hasTemp) (st.temp * 100).roundToInt() else null).clean()
            }
        }
        Light.detect(values, d.schema)?.let { spec ->
            val st = Light.read(spec, values)
            if (!st.on) return base.copy(on = false)
            return if (st.isColour && spec.color != null) {
                base.copy(percent = (st.color.v * 100).roundToInt(), hue = st.color.h.roundToInt() % 360, sat = (st.color.s * 100).roundToInt()).clean()
            } else {
                base.copy(percent = st.whitePercent, temp = if (spec.temp != null) (st.temp * 100).roundToInt() else null).clean()
            }
        }
        if (part.isNotBlank()) return base.copy(on = values[part] == true)
        val socket = Templates.detect(values, d.schema, d.category) as? SocketTemplate
        val switches = socket?.switches?.filter { values[it] is Boolean }.orEmpty()
        if (switches.isNotEmpty()) return base.copy(on = switches.any { values[it] == true })
        val dp = powerDpOf(d, values) ?: return base
        return base.copy(on = values[dp] == true)
    }

    // ------------------------------------------------------------ texty

    fun colourName(hue: Int): String {
        val h = ((hue % 360) + 360) % 360
        return COLOURS.minByOrNull { (_, ph) -> val diff = abs(h - ph); minOf(diff, 360 - diff) }?.first ?: "Farba"
    }

    fun tempName(t: Int): String = when {
        t <= 25 -> "teplá"
        t >= 75 -> "studená"
        else -> "neutrálna"
    }

    /** Stručný popis položky: „Vypnúť“, „Zapnúť · 40 % · teplá“, „Zapnúť · 80 % · modrá“. */
    fun describe(item0: SceneItem): String {
        val item = item0.clean()
        if (!item.on) return "Vypnúť"
        return listOfNotNull(
            "Zapnúť",
            item.percent?.let { "$it %" },
            if (item.hue != null) colourName(item.hue).lowercase() else item.temp?.let { tempName(it) },
        ).joinToString(" · ")
    }

    fun itemsText(n: Int): String = when (n) {
        0 -> "bez zariadení"
        1 -> "1 zariadenie"
        2, 3, 4 -> "$n zariadenia"
        else -> "$n zariadení"
    }

    // ------------------------------------------------------------ plán scény

    /** Zariadenie položky: podľa ID v appke, inak podľa Device ID z Tuya (po novom pridaní zariadenia). */
    fun deviceOf(item: SceneItem, devices: List<Device>): Device? =
        devices.firstOrNull { it.id == item.deviceId } ?: item.devId.takeIf { it.isNotBlank() }?.let { dev -> devices.firstOrNull { it.devId == dev } }

    /**
     * Zostaví príkazy scény. Položky jedného zariadenia sa spoja do jedného príkazu. Čo sa nedá poslať (zariadenie
     * chýba, nepozná sa jeho stav, nepodporovaný druh), ide do [ScenePlan.skips] s dôvodom.
     */
    fun plan(scene: UserScene, devices: List<Device>, values: (Device) -> Map<String, Any>): ScenePlan {
        val sends = ArrayList<PlanSend>()
        val skips = ArrayList<PlanSkip>()
        val byDevice = LinkedHashMap<String, MutableList<SceneItem>>()
        val devOf = HashMap<String, Device?>()
        for (item in scene.items) {
            val d = deviceOf(item, devices)
            val key = d?.id ?: "?${item.deviceId}"
            devOf[key] = d
            byDevice.getOrPut(key) { mutableListOf() } += item
        }
        for ((key, items) in byDevice) {
            val d = devOf[key]
            if (d == null) {
                skips += PlanSkip("zariadenie", SKIP_MISSING)
                continue
            }
            val vals = values(d)
            if (!allowed(d, vals)) {
                // neznáme zariadenie (nikdy neodpovedalo) nie je „nepodporovaný druh“, len zatiaľ neznáme
                skips += PlanSkip(d.name, if (vals.isEmpty() && AutoDevices.kind(d, vals) == AutoKind.UNKNOWN) SKIP_UNKNOWN else SKIP_KIND)
                continue
            }
            if (vals.isEmpty()) {
                skips += PlanSkip(d.name, SKIP_UNKNOWN)
                continue
            }
            val c = Chain(vals)
            var broken: String? = null
            for (item in items) {
                if (item.part.isNotBlank() && parts(d, c.values).none { it.key == item.part }) { broken = SKIP_PART; break }
                val cmd = command(d, c.values, item)
                if (cmd == null) { broken = SKIP_UNKNOWN; break }
                c.add(cmd)
            }
            if (broken != null) skips += PlanSkip(d.name, broken)
            else if (c.out.isEmpty()) skips += PlanSkip(d.name, SKIP_UNKNOWN)
            else sends += PlanSend(d, c.out)
        }
        return ScenePlan(sends, skips)
    }

    /**
     * Rozdelí príkazy do dráh: v jednej dráhe idú zariadenia po jednom (podzariadenia jednej brány zdieľajú spojenie),
     * dráhy môžu bežať naraz. Poradie v dráhe je poradie scény.
     */
    fun lanes(sends: List<PlanSend>): List<List<PlanSend>> {
        val map = LinkedHashMap<String, MutableList<PlanSend>>()
        for (s in sends) map.getOrPut(Gateways.lockKey(s.device)) { mutableListOf() } += s
        return map.values.map { it.toList() }
    }

    /** Text výsledku: „Scéna Film – hotovo: A, B. Nepodarilo sa: C (neodpovedá). Preskočené: D (stav neznámy).“ */
    fun resultText(name: String, ok: List<String>, failed: List<String>, skipped: List<String>): String {
        if (ok.isEmpty() && failed.isEmpty() && skipped.isEmpty()) return "Scéna $name je prázdna – pridaj do nej zariadenia."
        return buildString {
            append("Scéna ").append(name)
            if (ok.isNotEmpty()) append(" – hotovo: ").append(ok.joinToString())
            if (failed.isNotEmpty()) append(if (ok.isEmpty()) " – nepodarilo sa: " else ". Nepodarilo sa: ").append(failed.joinToString())
            if (skipped.isNotEmpty()) append(if (ok.isEmpty() && failed.isEmpty()) " – preskočené: " else ". Preskočené: ").append(skipped.joinToString())
            append('.')
        }
    }

    // ------------------------------------------------------------ úpravy zoznamu scén

    /** Pridá alebo nahradí položku (rovnaké zariadenie a časť = jedna položka). */
    fun withItem(scene: UserScene, item: SceneItem): UserScene {
        val clean = item.clean()
        val i = scene.items.indexOfFirst { it.deviceId == clean.deviceId && it.part == clean.part }
        return scene.copy(items = if (i < 0) scene.items + clean else scene.items.toMutableList().also { it[i] = clean })
    }

    fun withoutItem(scene: UserScene, deviceId: String, part: String): UserScene =
        scene.copy(items = scene.items.filterNot { it.deviceId == deviceId && it.part == part })

    fun upsert(list: List<UserScene>, scene: UserScene): List<UserScene> {
        val i = list.indexOfFirst { it.id == scene.id }
        return if (i < 0) list + scene else list.toMutableList().also { it[i] = scene }
    }

    /** Posunie scénu v zozname (-1 dopredu, +1 dozadu). */
    fun move(list: List<UserScene>, id: String, delta: Int): List<UserScene> {
        val i = list.indexOfFirst { it.id == id }
        val j = i + delta
        if (i < 0 || delta == 0 || j !in list.indices) return list
        val out = list.toMutableList()
        out[i] = list[j]
        out[j] = list[i]
        return out
    }

    /** Predvolený názov novej scény: „Scéna 1“, „Scéna 2“… (nikdy rovnaký ako existujúca). */
    fun defaultName(list: List<UserScene>): String {
        val names = list.map { it.name.lowercase() }.toSet()
        var n = list.size + 1
        while ("scéna $n" in names) n++
        return "Scéna $n"
    }

    /**
     * Ak sa zariadenie v appke pridalo znova (nové ID, rovnaké Device ID z Tuya), položky scén sa napoja na nové ID.
     * Ak sa nič nezmenilo, vráti ten istý zoznam.
     */
    fun relink(scenes: List<UserScene>, devices: List<Device>): List<UserScene> {
        var changed = false
        val out = scenes.map { s ->
            val items = s.items.map { it ->
                val d = deviceOf(it, devices)
                if (d != null && (d.id != it.deviceId || (d.devId != it.devId))) {
                    changed = true
                    it.copy(deviceId = d.id, devId = d.devId)
                } else it
            }
            if (items == s.items) s else s.copy(items = items)
        }
        return if (changed) out else scenes
    }

    // ------------------------------------------------------------ uloženie

    fun toJson(list: List<UserScene>): String {
        val arr = JSONArray()
        for (s in list) {
            val items = JSONArray()
            for (it in s.items) {
                val c = it.clean()
                items.put(
                    JSONObject().put("dev", c.deviceId).put("tuya", c.devId).put("part", c.part).put("on", c.on)
                        .apply {
                            c.percent?.let { v -> put("pct", v) }
                            c.temp?.let { v -> put("temp", v) }
                            c.hue?.let { v -> put("hue", v) }
                            c.sat?.let { v -> put("sat", v) }
                        },
                )
            }
            arr.put(JSONObject().put("id", s.id).put("name", s.name).put("items", items))
        }
        return arr.toString()
    }

    /** Načíta scény; poškodené položky sa vynechajú, hodnoty sa vrátia do rozsahu, ID sú jedinečné. */
    fun fromJson(text: String?): List<UserScene> {
        if (text.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(text)
            val ids = HashSet<String>()
            val out = ArrayList<UserScene>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                var id = o.optString("id").ifBlank { newId() }
                if (!ids.add(id)) { id = newId(); ids.add(id) }
                val name = cleanName(o.optString("name")).ifBlank { "Scéna ${i + 1}" }
                val items = ArrayList<SceneItem>()
                val ia = o.optJSONArray("items")
                if (ia != null) for (k in 0 until ia.length()) {
                    val io = ia.optJSONObject(k) ?: continue
                    val dev = io.optString("dev")
                    val tuya = io.optString("tuya")
                    if (dev.isBlank() && tuya.isBlank()) continue
                    fun num(key: String): Int? = if (io.has(key) && !io.isNull(key)) io.optInt(key) else null
                    val item = SceneItem(
                        deviceId = dev, devId = tuya, part = io.optString("part"),
                        on = io.optBoolean("on", true),
                        percent = num("pct"), temp = num("temp"), hue = num("hue"), sat = num("sat"),
                    ).clean()
                    if (items.none { it.key == item.key }) items += item
                }
                out += UserScene(id, name, items)
                if (out.size >= MAX_SCENES) break
            }
            out
        }.getOrDefault(emptyList())
    }
}
