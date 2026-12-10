import org.json.JSONObject
import sk.domov.ovladanie.*

// Pridať zariadenie (1.73.0): brány v appke, podzariadenia brány z /v1.0/devices/{gw}/sub-devices, ktoré v appke chýbajú,
// nové zariadenie s bránou, node_id a miestnosťou, výber miestností. Bez Androidu.

fun check(name: String, cond: Boolean) {
    println((if (cond) "OK   " else "FAIL ") + name)
    if (!cond) throw RuntimeException("FAIL: $name")
}

fun main() {
    val gw = Device(name = "Brána", ip = "192.168.1.5", devId = "gw1", localKey = "0123456789abcdef", category = "wg2")
    val gwUnknown = Device(name = "Hub bez kategórie", ip = "192.168.1.6", devId = "gw2", localKey = "0123456789abcdef")
    val plug = Device(name = "Zásuvka", ip = "192.168.1.7", devId = "plug", localKey = "0123456789abcdef", category = "cz")
    val child = Device(name = "Vypínač", ip = "", devId = "sub1", localKey = "", gatewayId = "gw2", cid = "n1")
    val app = listOf(plug, gw, gwUnknown, child)
    check("brány: podľa kategórie aj podľa podzariadení, bez zásuvky", DeviceAdd.gateways(app).map { it.devId } == listOf("gw1", "gw2"))

    val res = JSONObject(
        """{"success":true,"result":[
            {"id":"sub1","name":"Vypínač","node_id":"n1","category":"kg","online":true},
            {"id":"sub2","name":"Stmievač","node_id":"n2","category":"tgq","product_id":"p2","online":false},
            {"id":"sub3","name":"Radar","nodeId":"n3","category":"hps","online":true},
            {"id":"","name":"bez ID","node_id":"n4"},
            {"id":"sub5","name":"bez node_id"},
            {"id":"sub6","name":"len uuid","uuid":"u6","category":"wxkg","online":true}
        ]}""",
    )
    val subs = DeviceAdd.parseSubDevices(res, "gw2")
    check("podzariadenia: 4 platné (bez ID / bez node_id preskočené)", subs.map { it.id } == listOf("sub1", "sub2", "sub3", "sub6"))
    check("podzariadenia: brána, node_id, kategória, online", subs[1].parentId == "gw2" && subs[1].cid == "n2" && subs[1].category == "tgq" && !subs[1].online && subs[1].sub && subs[2].cid == "n3")
    check("podzariadenie len s uuid: cid = uuid", subs[3].cid == "u6")
    check("tvar result.devices", DeviceAdd.parseSubDevices(JSONObject("""{"result":{"devices":[{"id":"a","node_id":"x"}]}}"""), "g").single().id == "a")
    check("prázdna / zlá odpoveď → nič", DeviceAdd.parseSubDevices(JSONObject("""{"result":null}"""), "g").isEmpty())

    val fresh = DeviceAdd.newOnes(subs, app)
    check("chýbajúce: bez už pridaného, online navrchu", fresh.map { it.id } == listOf("sub6", "sub3", "sub2"))
    check("už pridané: 1", DeviceAdd.alreadyAdded(subs, app) == 1)
    val schema = mapOf("1" to DpSchema("switch_led_1", DpType.BOOLEAN, rawType = "Boolean"))
    val d = DeviceAdd.toDevice(subs[1], schema, "gw2", " Obývačka ")
    check("nové zariadenie: za bránou, cid, bez IP a kľúča, miestnosť", d.isSub && d.gatewayId == "gw2" && d.cid == "n2" && d.ip.isEmpty() && d.localKey.isEmpty() &&
        d.group == "Obývačka" && d.devId == "sub2" && d.schema == schema && d.category == "tgq")
    check("bez miestnosti: skupina automaticky", DeviceAdd.toDevice(subs[1], emptyMap(), "gw2").group.isEmpty())
    check("druh podľa kategórie", DeviceAdd.kindText(subs[1]) == "Svetlo / stmievač" && DeviceAdd.kindText(subs[2]).startsWith("Senzor") && DeviceAdd.kindText(subs[3]).startsWith("Bezdrôtový"))
    check("miestnosti: scény + skupiny, bez opakovania", DeviceAdd.roomChoices(listOf("Obývačka", "Kuchyňa"), listOf(plug.copy(group = "obývačka"), plug.copy(group = "Spálňa"), plug)) == listOf("Obývačka", "Kuchyňa", "Spálňa"))
    check("Smart Life balík", DeviceAdd.PAIRING_APPS.first() == "com.tuya.smartlife")
    println("DeviceAddTest: všetko OK")
}
