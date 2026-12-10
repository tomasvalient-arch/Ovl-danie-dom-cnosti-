package sk.domov.ovladanie

import org.json.JSONArray
import org.json.JSONObject

/*
 * Pomocné veci okolo pravidiel Tuya. Od 1.84.0 IBA ČÍTANIE: Domov nevytvára, neupravuje, nemaže ani nezapína pravidlá a scény
 * v Tuya (všetko sa nastavuje v aplikácii Smart Life). Zápisy odmietne aj TuyaWriteGuard v TuyaCloudClient.request.
 * Súbor nepoužíva Android, testuje sa v JVM (tools/GatewayRuleTest.kt).
 */
object GatewayRule {
    // ------------------------------------------------------------ výber DP

    /** DP vhodné ako spúšťač pravidla: zapnuté / vypnuté a výbery (klik, dvojklik, prítomnosť…). */
    fun triggerDps(d: Device): List<DpSchema> =
        d.schema.values.filter { it.type == DpType.BOOLEAN || it.type == DpType.ENUM }.distinctBy { it.code }.sortedBy { it.code }

    /** Vypínače svetla (boolean DP), hlavný vypínač podľa kódu dopredu. */
    fun switchDps(d: Device): List<DpSchema> =
        d.schema.values.filter { it.type == DpType.BOOLEAN }.distinctBy { it.code }
            .sortedWith(compareBy({ !it.code.startsWith("switch") }, { it.code }))

    /** Jas: číselné DP bright_value… (bright_value, bright_value_1, bright_value_v2), nie brightness_min / max. */
    fun brightDps(d: Device): List<DpSchema> =
        d.schema.values.filter { it.type == DpType.INTEGER && it.code.startsWith("bright_value") }.distinctBy { it.code }.sortedBy { it.code }

    /** Čas HH:mm (00:00 – 23:59). */
    fun validTime(t: String): Boolean = Regex("""([01]\d|2[0-3]):[0-5]\d""").matches(t.trim())

    // ------------------------------------------------------------ odpovede

    /** ID priestorov (domov) z /v2.0/cloud/space/child: result.data = [čísla] (alebo objekty s id). */
    fun spaceIds(res: JSONObject): List<String> {
        val result = res.opt("result")
        val arr: JSONArray? = when (result) {
            is JSONArray -> result
            is JSONObject -> result.optJSONArray("data") ?: result.optJSONArray("list") ?: result.optJSONArray("spaces")
            else -> null
        }
        val out = ArrayList<String>()
        if (arr != null) for (i in 0 until arr.length()) {
            val v = arr.opt(i)
            val id = when (v) {
                is JSONObject -> v.optString("space_id").ifBlank { v.optString("id") }
                null, JSONObject.NULL -> ""
                else -> v.toString()
            }
            if (id.isNotBlank() && id !in out) out += id
        }
        return out
    }

    /** Kto pravidlo vykonáva, po slovensky a bez kódov (obrazovky Miestností; technická obrazovka používa [explain]). */
    fun modeWord(mode: String): String = when (mode.trim().lowercase()) {
        "local" -> "V bráne"
        "lan" -> "V domácej sieti"
        "cloud" -> "Cez internet"
        else -> "Zatiaľ neznáme"
    }

    fun explainPlain(mode: String): String = when (mode.trim().lowercase()) {
        "local" -> "Pravidlo vykonáva brána sama, takže funguje aj bez internetu."
        "lan" -> "Pravidlo vykonáva brána v domácej sieti, lebo zariadenia sú na rôznych bránach. Bez internetu funguje, ak sú brány v jednej sieti."
        "cloud" -> "Pravidlo vykonáva Tuya cez internet. Bez internetu nefunguje a je pomalšie. Do brány sa dostane, keď sú senzor aj svetlo za tou istou bránou a pravidlo je jednoduché."
        "" -> "Zatiaľ neviem, kto pravidlo vykonáva."
        else -> "Neznámy spôsob vykonávania („$mode“)."
    }

    /** Chyba Tuya doslovne (kód + správa) a pod ňou vysvetlenie appky. */
    fun errorText(e: Throwable): String =
        if (e is CloudException) "Tuya kód ${e.code}: ${e.msg}\n${CloudParse.describe(e)}" else (e.message ?: e.toString())
}

// ------------------------------------------------------------ volania cloudu – iba ČÍTANIE (GET); Domov nič nezapisuje

/** Priestory (domovy) projektu: GET /v2.0/cloud/space/child. */
fun TuyaCloudClient.ruleSpaces(): JSONObject = request("GET", "/v2.0/cloud/space/child")

/** Detail zariadenia (owner_id = ID domova v Smart Life): GET /v1.0/devices/{id}. */
fun TuyaCloudClient.ruleDeviceOwner(devId: String): Pair<String, JSONObject> {
    val res = request("GET", "/v1.0/devices/$devId")
    return res.optJSONObject("result")?.optString("owner_id").orEmpty() to res
}

/** Detail jedného pravidla: GET /v2.0/cloud/scene/rule/{id}. */
fun TuyaCloudClient.ruleGet(id: String): JSONObject = request("GET", "/v2.0/cloud/scene/rule/$id")

/** Zoznam pravidiel jednej strany (page_no od 1, page_size najviac 100): GET. */
fun TuyaCloudClient.ruleListPage(spaceId: String, page: Int, size: Int = 100): JSONObject =
    request("GET", "/v2.0/cloud/scene/rule", mapOf("space_id" to spaceId, "page_no" to page.toString(), "page_size" to size.toString(), "type" to "automation"))

/** Podzariadenia brány s detailmi: GET /v1.0/devices/{brána}/sub-devices. */
fun TuyaCloudClient.gatewaySubDevices(gatewayDevId: String): JSONObject = request("GET", "/v1.0/devices/$gatewayDevId/sub-devices")
