package sk.domov.ovladanie

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/*
 * Miestnosti (1.77.0): miestnosť = názov + zariadenia (SceneRoom.devices, Device ID). Od 1.84.0 bez vlastných pravidiel (tie sú v Smart Life).
 * Do miestnosti sa dá pridať hocijaké zariadenie z appky (brána, vypínač, senzor, svetlo, WiFi zásuvka…) a jedno zariadenie
 * môže byť vo viacerých miestnostiach (dvojitý vypínač: tlačidlo 1 v Obývačke, tlačidlo 2 v Kuchyni). Členstvo je vlastný
 * zoznam, nie Device.group; Device.group s názvom miestnosti sa pri zosúladení prenesie do miestnosti (migrácia 1.73–1.76,
 * staré zálohy, „skupina“ v nastavení zariadenia). Súbor nepoužíva Android, testuje sa v JVM (tools/RoomsTest.kt).
 */
object Rooms {
    fun same(a: String, b: String): Boolean = a.trim().lowercase(Locale.ROOT) == b.trim().lowercase(Locale.ROOT)

    /** Text chyby, ak názov miestnosti nejde použiť (prázdny, názov automatickej skupiny, už existuje), inak null. */
    fun nameError(name: String, rooms: List<SceneRoom>, exceptId: String? = null): String? {
        val n = name.trim()
        return when {
            n.isEmpty() -> "Zadaj názov miestnosti."
            Groups.AUTO.any { same(it, n) } -> "Názov „$n“ používa automatická skupina na Domove. Zvoľ iný."
            rooms.any { it.id != exceptId && same(it.name, n) } -> "Miestnosť „$n“ už existuje."
            else -> null
        }
    }

    /** Zariadenia v miestnosti v poradí zoznamu zariadení (chýbajúce v appke sa vynechajú). */
    fun members(room: SceneRoom, devices: List<Device>): List<Device> {
        val ids = room.devices.toSet()
        return devices.filter { it.devId in ids }
    }

    fun contains(room: SceneRoom, d: Device): Boolean = d.devId in room.devices

    /** Všetky miestnosti, v ktorých zariadenie je. */
    fun roomsOf(rooms: List<SceneRoom>, d: Device): List<SceneRoom> = rooms.filter { contains(it, d) }

    /** Miestnosti s názvom a zariadeniami na Domov (Groups.arrange). */
    fun layout(rooms: List<SceneRoom>): List<Pair<String, Set<String>>> = rooms.map { it.name to it.devices.toSet() }

    /**
     * Zosúladí miestnosti so zariadeniami: (1) vlastná skupina zariadení bez miestnosti dostane miestnosť, (2) zariadenia so
     * skupinou s názvom miestnosti sa stanú jej členmi a skupinu stratia (ostanú len v miestnosti), (3) členmi sú aj
     * (od 1.84.0 už nie zo starých pravidiel). Nič nemaže, opakovanie nič nezmení.
     */
    fun migrate(rooms: List<SceneRoom>, devices: List<Device>): Pair<List<SceneRoom>, List<Device>> {
        val out = rooms.toMutableList()
        for (g in Groups.customGroups(devices)) if (out.none { same(it.name, g) }) out += SceneRoom(name = g)
        val moved = HashSet<String>()
        val next = out.map { r ->
            val byGroup = devices.filter { it.group.isNotBlank() && same(it.group, r.name) }
            moved += byGroup.map { it.id }
            val wanted = byGroup.map { it.devId }.filter { it.isNotBlank() }
            val add = wanted.distinct().filter { it !in r.devices }
            if (add.isEmpty()) r else r.copy(devices = r.devices + add)
        }
        val devs = if (moved.isEmpty()) devices else devices.map { if (it.id in moved) it.copy(group = "") else it }
        return next to devs
    }

    /** Názvy miestností v poradí miestností. */
    fun order(rooms: List<SceneRoom>): List<String> = rooms.map { it.name }

    /** Pridá zariadenia (Device ID) do miestnosti; poradie: doterajšie, potom nové. */
    fun add(room: SceneRoom, devIds: Collection<String>): SceneRoom {
        val add = devIds.filter { it.isNotBlank() && it !in room.devices }.distinct()
        return if (add.isEmpty()) room else room.copy(devices = room.devices + add)
    }

    /** Odoberie zariadenie z miestnosti; v appke ani v iných miestnostiach sa nemení. */
    fun remove(room: SceneRoom, devId: String): SceneRoom = room.copy(devices = room.devices - devId)

    /** Premenuje miestnosť. Chybu (zlý názov) vráti ako text. */
    fun rename(rooms: List<SceneRoom>, roomId: String, newName: String): Result<List<SceneRoom>> {
        if (rooms.none { it.id == roomId }) return Result.failure(IllegalArgumentException("Miestnosť sa nenašla."))
        nameError(newName, rooms, roomId)?.let { return Result.failure(IllegalArgumentException(it)) }
        return Result.success(rooms.map { if (it.id == roomId) it.copy(name = newName.trim()) else it })
    }

    /**
     * Brány, s ktorými sa drží trvalé spojenie kvôli miestnostiam: brány v miestnostiach a brány podzariadení v nich
     * (aby sa zachytili hlásenia aj zariadení, ktoré appka ešte nepozná).
     */
    fun gateways(rooms: List<SceneRoom>, devices: List<Device>): Set<String> {
        val ids = rooms.flatMap { it.devices }.toSet()
        return devices.filter { it.devId in ids }.mapNotNull { d ->
            when {
                d.isSub -> d.gatewayId
                Gateways.isGateway(d) -> d.devId
                else -> null
            }
        }.filter { it.isNotBlank() }.toSet()
    }

    // ------------------------------------------------------------ pridanie zariadenia do miestnosti

    /** Jedno podzariadenie brány: v appke, z cloudu, alebo len videné bránou (cid). */
    data class SubEntry(
        val cid: String,
        val name: String,
        val kind: String,
        val online: Boolean?,
        val device: Device?,
        val cloud: CloudDevice?,
        val seen: SeenCid?,
    ) {
        val inApp: Boolean get() = device != null
        /** Cloud ho nepozná a v appke nie je – vidno ho len podľa hlásenia brány. */
        val unknown: Boolean get() = device == null && cloud == null
    }

    /** Popis riadku: druh, stav, v ktorých (iných) miestnostiach je, alebo že sa pridá do appky. */
    fun caption(e: SubEntry, rooms: List<SceneRoom>, room: SceneRoom): String {
        val parts = ArrayList<String>()
        parts += e.kind
        when (e.online) { true -> parts += "online"; false -> parts += "offline"; null -> Unit }
        when {
            e.device != null -> otherRooms(rooms, e.device, room)?.let { parts += it }
            e.unknown -> {
                parts += "nie je v Tuya cloude, ale brána ho zachytila"
                e.seen?.dps?.takeIf { it.isNotEmpty() }?.let { d ->
                    val motion = d.values.firstOrNull { (it as? String)?.trim()?.lowercase(Locale.ROOT) in DeviceAdd.MOTION_VALUES }
                    parts += if (motion != null) "naposledy hlásilo: " + SceneDps.valueLabel("presence_state", motion) else "brána hlásila ${d.size} ${BackupSummary.plural(d.size, "hodnotu", "hodnoty", "hodnôt")}"
                }
                parts += "pridá sa aj do appky"
            }
            else -> parts += "nie je v appke – pridá sa aj do appky"
        }
        return parts.joinToString(" · ")
    }

    /** „aj v Kuchyňa, Chodba“ (miestnosti okrem [room]), alebo null. */
    fun otherRooms(rooms: List<SceneRoom>, d: Device, room: SceneRoom?): String? =
        roomsOf(rooms, d).filter { it.id != room?.id }.takeIf { it.isNotEmpty() }?.joinToString(", ", prefix = "aj v ") { it.name }

    /** Zariadenia z appky, ktoré sa dajú pridať do miestnosti (ešte v nej nie sú): brány navrchu, potom podľa názvu. */
    fun candidates(room: SceneRoom, devices: List<Device>): List<Device> =
        devices.filter { !contains(room, it) }.sortedWith(compareBy({ !Gateways.isGateway(it) }, { it.name.lowercase(Locale.ROOT) }))

    /** Nové zariadenia brány (z cloudu alebo len videné bránou), ktoré v appke ešte nie sú – pridajú sa do appky aj miestnosti. */
    fun newFromGateway(gateway: Device, app: List<Device>, cloud: List<CloudDevice>?, seen: List<SeenCid>): List<SubEntry> =
        entries(gateway, app, cloud, seen).filter { it.device == null }

    fun unknownName(cid: String) = "neznáme zariadenie $cid"

    /**
     * Podzariadenia brány z troch zdrojov, spojené podľa cid (v appke aj podľa Device ID): v appke, z cloudu
     * ([cloud] null = cloud nie je k dispozícii) a videné bránou ([seen]). Poradie: v appke, potom z cloudu
     * (online navrchu), potom neznáme.
     */
    fun entries(gateway: Device, app: List<Device>, cloud: List<CloudDevice>?, seen: List<SeenCid>): List<SubEntry> {
        val subs = app.filter { it.isSub && it.gatewayId == gateway.devId }
        val used = HashSet<String>()
        val inApp = subs.map { d ->
            used += d.cid
            val c = cloud?.find { it.id == d.devId || (it.cid.isNotBlank() && it.cid == d.cid) }
            SubEntry(d.cid, d.name, DeviceAdd.kindOf(d.category, d.model), c?.online, d, c, seen.find { it.cid == d.cid })
        }.sortedBy { it.name.lowercase(Locale.ROOT) }
        val fromCloud = cloud.orEmpty().filter { it.cid.isNotBlank() && it.cid !in used && subs.none { d -> d.devId == it.id } }
            .distinctBy { it.cid }
            .sortedWith(compareBy({ !it.online }, { it.name.lowercase(Locale.ROOT) }))
            .map { c ->
                used += c.cid
                SubEntry(c.cid, c.name, DeviceAdd.kindText(c), c.online, null, c, seen.find { it.cid == c.cid })
            }
        val unknown = seen.filter { it.cid !in used }.sortedBy { it.cid }.map {
            SubEntry(it.cid, unknownName(it.cid), DeviceAdd.guessKind(it.dps), null, null, null, it)
        }
        return inApp + fromCloud + unknown
    }
}

// ------------------------------------------------------------ podzariadenia videné bránou (cid bez cloudu)

/** Podzariadenie, ktoré sa ozvalo bráne (hlásenie alebo zoznam podzariadení): cid, posledné hodnoty a čas (ms). */
data class SeenCid(val cid: String, val dps: Map<String, Any>, val at: Long)

/**
 * Zoznam cid, ktoré brána hlásila, ale appka ich nepozná (cloud o nich nevie, alebo nie je nastavený): brána -> cid.
 * Ukladá sa v telefóne (prefs domov_gateway/seen), pri každej bráne najviac [MAX] záznamov.
 */
object SeenCids {
    const val MAX = 40

    fun parse(text: String?): Map<String, List<SeenCid>> {
        val o = runCatching { JSONObject(text ?: return emptyMap()) }.getOrNull() ?: return emptyMap()
        val out = LinkedHashMap<String, List<SeenCid>>()
        for (gw in o.keys()) {
            val arr = o.optJSONObject(gw) ?: continue
            out[gw] = arr.keys().asSequence().mapNotNull { cid ->
                val e = arr.optJSONObject(cid) ?: return@mapNotNull null
                val dps = LinkedHashMap<String, Any>()
                e.optJSONObject("dps")?.let { d -> for (k in d.keys()) d.opt(k).let { v -> if (v is Boolean || v is Number || v is String) dps[k] = v } }
                SeenCid(cid, dps, e.optLong("at"))
            }.sortedWith(compareByDescending<SeenCid> { it.at }.thenBy { it.cid }).toList()
        }
        return out
    }

    fun toJson(map: Map<String, List<SeenCid>>): String = JSONObject().apply {
        map.forEach { (gw, list) ->
            put(gw, JSONObject().apply {
                list.forEach { s -> put(s.cid, JSONObject().put("at", s.at).put("dps", JSONObject().apply { s.dps.forEach { (k, v) -> put(k, v) } })) }
            })
        }
    }.toString()

    /** Zapíše hlásenie: hodnoty sa doplnia do posledných známych; najstaršie záznamy nad [MAX] sa zahodia. */
    fun record(map: Map<String, List<SeenCid>>, gateway: String, cid: String, dps: Map<String, Any>, now: Long): Map<String, List<SeenCid>> {
        if (gateway.isBlank() || cid.isBlank() || cid == gateway) return map
        val list = map[gateway].orEmpty()
        val old = list.find { it.cid == cid }
        val merged = SeenCid(cid, Gateways.mergePush(old?.dps.orEmpty(), dps), now)
        val next = (list.filterNot { it.cid == cid } + merged).sortedWith(compareByDescending<SeenCid> { it.at }.thenBy { it.cid }).take(MAX)
        return map + (gateway to next)
    }

    /** Hodnoty a cid z hlásenia brány {"protocol":4,"data":{"dps":{…},"cid":"…"}} (alebo bez „data“). */
    fun fromReport(text: String?): Pair<String, Map<String, Any>>? {
        if (text.isNullOrBlank()) return null
        val json = runCatching { JSONObject(text) }.getOrNull() ?: return null
        val cid = json.optJSONObject("data")?.optString("cid").orEmpty().ifBlank { json.optString("cid") }.trim()
        if (cid.isEmpty()) return null
        return cid to (LocalDps.parse(text) ?: emptyMap())
    }

    /** Všetko, čo sa dá vyčítať z odpovedí brány (hlásenia aj zoznam podzariadení): cid -> hodnoty (môžu byť prázdne). */
    fun fromTexts(texts: List<String>): Map<String, Map<String, Any>> {
        val out = LinkedHashMap<String, Map<String, Any>>()
        texts.forEach { t -> fromReport(t)?.let { (cid, dps) -> out[cid] = Gateways.mergePush(out[cid].orEmpty(), dps) } }
        Gateways.parseSubdevs(texts)?.all?.forEach { cid -> if (cid !in out) out[cid] = emptyMap() }
        return out
    }
}
