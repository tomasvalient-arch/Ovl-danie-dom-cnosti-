import org.json.JSONArray
import org.json.JSONObject
import sk.domov.ovladanie.*

// Čítanie pravidiel Tuya (od 1.84.0 iba čítanie): výber DP, space_id, slová o tom, kto pravidlo vykonáva, volania cez falošný HTTP
// (len GET, cesty a parametre, chyba Tuya doslovne). Zápisy testuje TuyaWriteGuardTest.kt. Bez Androidu.

fun check(name: String, cond: Boolean) {
    println((if (cond) "OK   " else "FAIL ") + name)
    if (!cond) throw RuntimeException("FAIL: $name")
}

fun b(code: String) = DpSchema(code, DpType.BOOLEAN, rawType = "Boolean")
fun e(code: String, vararg r: String) = DpSchema(code, DpType.ENUM, range = r.toList(), rawType = "Enum")
fun i(code: String, min: Long, max: Long) = DpSchema(code, DpType.INTEGER, min = min, max = max, rawType = "Integer")

val SWITCH = Device(name = "Vypínač obývačka", ip = "", devId = "bf_switch", localKey = "", category = "kg", gatewayId = "gw1", cid = "a1",
    schema = mapOf("1" to b("switch_1"), "2" to b("switch_2"), "101" to e("presence_state", "none", "presence"), "102" to i("sensitivity", 0, 10)))
val DIMMER = Device(name = "Stmievač", ip = "", devId = "bf_dimmer", localKey = "", category = "tgq", gatewayId = "gw1", cid = "b2",
    schema = mapOf("1" to b("switch_led_1"), "2" to i("bright_value_1", 10, 1000), "3" to i("brightness_min_1", 10, 1000), "4" to e("led_type_1", "led", "halogen")))
val OTHER_GW = DIMMER.copy(devId = "bf_far", gatewayId = "gw2", cid = "c3")
val WIFI = DIMMER.copy(devId = "bf_wifi", gatewayId = "", cid = "")

fun main() {
    // výber DP
    check("spúšťač: boolean + enum, bez čísel", GatewayRule.triggerDps(SWITCH).map { it.code } == listOf("presence_state", "switch_1", "switch_2"))
    check("vypínač svetla: switch_led_1", GatewayRule.switchDps(DIMMER).map { it.code } == listOf("switch_led_1"))
    check("jas: len bright_*, nie brightness_min", GatewayRule.brightDps(DIMMER).map { it.code } == listOf("bright_value_1"))
    check("čas HH:mm", GatewayRule.validTime("06:00") && GatewayRule.validTime("23:59") && !GatewayRule.validTime("24:00") && !GatewayRule.validTime("6:00"))

    // odpovede
    check("space/child: čísla z result.data", GatewayRule.spaceIds(JSONObject("""{"result":{"data":[15000002,15000003],"last_row_key":1},"success":true}""")) == listOf("15000002", "15000003"))
    check("space/child: objekty a duplicity", GatewayRule.spaceIds(JSONObject("""{"result":[{"space_id":"7"},{"id":"8"},{"id":"7"}]}""")) == listOf("7", "8"))
    check("space/child: prázdne", GatewayRule.spaceIds(JSONObject("""{"result":{},"success":true}""")).isEmpty())
    check("kto pravidlo vykonáva: slová bez kódov", GatewayRule.modeWord("local") == "V bráne" && GatewayRule.modeWord("LAN") == "V domácej sieti" &&
        GatewayRule.modeWord("cloud") == "Cez internet" && GatewayRule.modeWord("") == "Zatiaľ neznáme")
    check("vysvetlenie: bez odkazu na zrušené Synchronizovať", GatewayRule.explainPlain("").let { it.contains("Zatiaľ neviem") && !it.contains("Synchronizovať") })
    check("chyba Tuya doslovne", GatewayRule.errorText(CloudException(1106, "permission deny")).startsWith("Tuya kód 1106: permission deny\n"))

    // volania cez falošný HTTP: len GET
    val calls = ArrayList<Triple<String, String, String?>>()
    val transport = HttpTransport { method, url, _, body ->
        calls += Triple(method, url, body)
        when {
            url.contains("/v1.0/token") -> HttpResult(200, """{"success":true,"result":{"access_token":"tok"}}""")
            url.contains("/v2.0/cloud/space/child") -> HttpResult(200, """{"success":true,"result":{"data":[42]}}""")
            url.contains("/v1.0/devices/bf_switch") -> HttpResult(200, """{"success":true,"result":{"id":"bf_switch","owner_id":"99"}}""")
            method == "GET" && url.contains("/v2.0/cloud/scene/rule/R1") -> HttpResult(200, """{"success":true,"result":{"id":"R1","name":"Domov test","running_mode":"cloud"}}""")
            method == "GET" && url.contains("/v2.0/cloud/scene/rule?") -> HttpResult(200, """{"success":true,"result":{"list":[],"has_more":false}}""")
            else -> HttpResult(404, "nie")
        }
    }
    val client = TuyaCloudClient(CloudConfig("id", "secret"), transport, clock = { 1700000000000 })
    check("space/child → 42", GatewayRule.spaceIds(client.ruleSpaces()) == listOf("42"))
    check("owner_id zariadenia → 99", client.ruleDeviceOwner("bf_switch").first == "99")
    check("GET detail pravidla → cloud", client.ruleGet("R1").getJSONObject("result").getString("running_mode") == "cloud")
    client.ruleListPage("42", 1)
    check("GET zoznam: space_id a type v adrese", calls.any { it.first == "GET" && it.second.contains("/v2.0/cloud/scene/rule?") && it.second.contains("space_id=42") && it.second.contains("type=automation") })
    check("všetky volania pravidiel boli GET bez tela", calls.filter { it.second.contains("/scene/") || it.second.contains("/space/") }.all { it.first == "GET" && it.third == null })
    check("čítanie cez CloudRuleReader: len GET", run {
        val n = calls.size
        val rd = CloudRuleReader(client) {}
        rd.get("R1"); rd.list("42", 1, 100)
        calls.drop(n).all { it.first == "GET" }
    })
    println("GatewayRuleTest: všetko OK")
}
