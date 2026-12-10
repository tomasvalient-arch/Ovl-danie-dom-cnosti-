package sk.domov.ovladanie

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/*
 * Pridať zariadenie (1.73.0): Zigbee cez bránu (zoznam podzariadení brány z Tuya cloudu, jedným ťuknutím do appky,
 * voliteľne do miestnosti) alebo WiFi zariadenie (hľadanie v sieti, synchronizácia, import, ručne).
 * Párovanie samotné robí Smart Life – Tuya API nové Zigbee zariadenie spárovať nevie.
 * Súbor nepoužíva Android, testuje sa v JVM (tools/DeviceAddTest.kt).
 */
object DeviceAdd {
    /** Balíky aplikácií, v ktorých sa zariadenia párujú (Smart Life, Tuya Smart). */
    val PAIRING_APPS = listOf("com.tuya.smartlife", "com.tuya.smart")

    /** Brány v appke: kategória brány (wg2, wfcon), alebo za ňou už sú podzariadenia. Zoradené podľa názvu. */
    fun gateways(devices: List<Device>): List<Device> = devices.filter { d ->
        !d.isSub && (d.category.trim().lowercase(Locale.ROOT) in Gateways.CATEGORIES || devices.any { it.isSub && it.gatewayId == d.devId })
    }.sortedBy { it.name.lowercase(Locale.ROOT) }

    /**
     * Podzariadenia z GET /v1.0/devices/{brána}/sub-devices s názvom, kategóriou a stavom. Tolerantné k tvaru
     * (pole v result alebo result.devices / list) a k názvom polí; bez ID alebo node_id sa položka preskočí.
     */
    fun parseSubDevices(res: JSONObject, gatewayDevId: String): List<CloudDevice> {
        val r = res.opt("result")
        val arr: JSONArray = when (r) {
            is JSONArray -> r
            is JSONObject -> r.optJSONArray("devices") ?: r.optJSONArray("list") ?: r.optJSONArray("sub_devices") ?: JSONArray()
            else -> JSONArray()
        }
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val id = CloudParse.firstText(o, "id", "device_id", "devId")
            val node = CloudParse.firstText(o, "node_id", "nodeId", "cid")
            val uuid = o.optString("uuid").trim()
            if (id.isEmpty() || (node.isEmpty() && uuid.isEmpty())) return@mapNotNull null
            CloudDevice(
                id = id,
                name = o.optString("name").trim().ifBlank { id },
                localKey = "",
                category = o.optString("category").trim(),
                productId = o.optString("product_id").trim(),
                productName = o.optString("product_name").trim(),
                online = o.optBoolean("online", false) || o.optBoolean("is_online", false),
                sub = true,
                nodeId = node,
                parentId = gatewayDevId,
                uuid = uuid,
            )
        }
    }

    /** Podzariadenia brány, ktoré v appke ešte nie sú (podľa Device ID); online navrchu, potom podľa názvu. */
    fun newOnes(subs: List<CloudDevice>, app: List<Device>): List<CloudDevice> {
        val mine = app.map { it.devId }.toSet()
        // zariadenie pridané len podľa brány (devId = cid) sa pozná aj podľa brány a cid
        val local = app.filter { it.isSub }.map { it.gatewayId + "|" + it.cid }.toSet()
        return subs.filter { it.id !in mine && it.cid.isNotBlank() && (it.parentId + "|" + it.cid) !in local }.distinctBy { it.id }
            .sortedWith(compareBy({ !it.online }, { it.name.lowercase(Locale.ROOT) }))
    }

    /** Koľko podzariadení brány už v appke je. */
    fun alreadyAdded(subs: List<CloudDevice>, app: List<Device>): Int {
        val mine = app.map { it.devId }.toSet()
        return subs.count { it.id in mine }
    }

    /** Nové podzariadenie v appke; [room] = skupina na karte Domov (prázdne = automaticky podľa typu). */
    fun toDevice(c: CloudDevice, schema: Map<String, DpSchema>, gatewayDevId: String, room: String = ""): Device =
        deviceFromCloudSub(c, schema, gatewayDevId, c.cid).copy(group = room.trim())

    /** Druh zariadenia pre zoznam (podľa kategórie Tuya). */
    fun kindText(c: CloudDevice): String = kindOf(c.category, c.productName)

    fun kindOf(category: String, productName: String = ""): String = when (category.trim().lowercase(Locale.ROOT)) {
        "dj", "dd", "fwd", "dc", "xdd", "tgq", "tgkg" -> "Svetlo / stmievač"
        "kg", "cz", "pc", "tdq", "clkg" -> "Vypínač / zásuvka"
        "wxkg", "cjkg" -> "Bezdrôtový vypínač (scénický)"
        "hps", "pir", "ywbj" -> "Senzor prítomnosti / pohybu"
        "mcs" -> "Senzor dverí"
        "wsdcg" -> "Teplota a vlhkosť"
        "" -> productName.ifBlank { "Zigbee zariadenie" }
        else -> productName.ifBlank { "Zigbee zariadenie ($category)" }
    }

    // ------------------------------------------------------------ zariadenie, ktoré pozná len brána (cid bez cloudu)

    /** Hodnoty, ktoré hlási senzor pohybu / prítomnosti (pir, presence_state: none, presence, small_move, large_move, peaceful). */
    val MOTION_VALUES = setOf("none", "pir", "presence", "small_move", "large_move", "peaceful", "motion", "move")

    private val MOTION_RANGE = listOf("none", "presence", "small_move", "large_move", "peaceful")

    /** Číslo DP, ktoré podľa hodnoty vyzerá ako pohyb / prítomnosť (napr. 101 = small_move), alebo null. */
    private fun motionDp(dps: Map<String, Any>): String? =
        dps.entries.firstOrNull { (it.value as? String)?.trim()?.lowercase(Locale.ROOT) in MOTION_VALUES }?.key

    /** Odhad druhu podľa posledných hodnôt (na zoznam): senzor pohybu, inak všeobecné Zigbee zariadenie. */
    fun guessKind(dps: Map<String, Any>): String = if (motionDp(dps) != null) kindOf("pir") else "Zigbee zariadenie"

    /**
     * Zariadenie, ktoré pozná len brána (cloud o ňom nevie): kategória a popis hodnôt sa odhadnú z posledných hlásení.
     * Senzor pohybu / prítomnosti (hodnota napr. small_move na DP 101) dostane kód presence_state (alebo pir), takže ho appka
     * zobrazí ako senzor. Ostatné ostanú všeobecné (zoznam hodnôt). Device ID = cid (cloud ho nepozná).
     */
    fun localDevice(gatewayDevId: String, cid: String, dps: Map<String, Any>, room: String = ""): Device {
        val dp = motionDp(dps)
        val short = cid.takeLast(4)
        val pirOnly = dp != null && (dps[dp] as? String)?.trim()?.lowercase(Locale.ROOT) == "pir"
        val schema = if (dp == null) emptyMap() else mapOf(
            dp to DpSchema(
                code = if (pirOnly) "pir" else "presence_state",
                type = DpType.ENUM,
                range = if (pirOnly) listOf("pir", "none") else MOTION_RANGE,
                rawType = "enum",
            ),
        )
        return Device(
            name = if (dp != null) "Senzor pohybu $short" else "Neznáme zariadenie $short",
            ip = "",
            devId = cid,
            localKey = "",
            version = "3.3",
            schema = schema,
            category = if (dp != null) "pir" else "",
            gatewayId = gatewayDevId,
            cid = cid,
            group = room.trim(),
        )
    }

    /** Miestnosti na výber pri pridaní: miestnosti Scén a vlastné skupiny zariadení, bez opakovania. */
    fun roomChoices(sceneRooms: List<String>, devices: List<Device>): List<String> =
        (sceneRooms + devices.map { it.group }).map { it.trim() }.filter { it.isNotEmpty() }.distinctBy { it.lowercase(Locale.ROOT) }
}
