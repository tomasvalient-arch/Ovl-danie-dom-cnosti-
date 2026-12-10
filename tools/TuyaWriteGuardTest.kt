import org.json.JSONObject
import sk.domov.ovladanie.*
import java.io.File

// Od 1.84.0 Domov NIKDY nezapisuje pravidlá ani scény do Tuya (všetko sa nastavuje v Smart Life). Tento test to stráži dvomi spôsobmi:
// (1) za behu: TuyaCloudClient odmietne každý zápis okrem príkazu zariadeniu (zapnúť / vypnúť svetlo) ešte pred odoslaním,
// (2) staticky: v zdrojákoch nie je žiadne volanie POST / PUT / DELETE na Tuya okrem príkazu zariadeniu a nezostali v nich metódy zápisu pravidiel.

fun check(name: String, cond: Boolean) {
    println((if (cond) "OK   " else "FAIL ") + name)
    if (!cond) throw RuntimeException("FAIL: $name")
}

fun main() {
    // ---- poistka sama
    val rulePaths = listOf(
        "/v2.0/cloud/scene/rule", "/v2.0/cloud/scene/rule/R1", "/v2.0/cloud/scene/rule/state", "/v2.0/cloud/scene/rule?ids=1&space_id=2",
        "/v2.0/cloud/scene", "/v2.0/cloud/scene/rule/R1/trigger", "/v1.0/homes/1/scenes", "/v1.0/linkage/rules", "/v1.1/devices/x/linkage",
    )
    for (m in listOf("POST", "PUT", "DELETE", "PATCH", "post", "put", "delete")) {
        for (p in rulePaths) check("poistka odmietne $m $p", !TuyaWriteGuard.allowed(m, p) && runCatching { TuyaWriteGuard.check(m, p) }.exceptionOrNull() is IllegalStateException)
    }
    check("poistka povolí čítanie (GET) čohokoľvek", rulePaths.all { TuyaWriteGuard.allowed("GET", it) } && TuyaWriteGuard.allowed("get", "/v1.0/token"))
    check("poistka povolí príkaz zariadeniu (zapnúť / vypnúť svetlo)", TuyaWriteGuard.allowed("POST", "/v1.0/iot-03/devices/bf123abc/commands"))
    check("poistka odmietne iné zápisy aj na zariadenie", !TuyaWriteGuard.allowed("PUT", "/v1.0/iot-03/devices/bf123abc/commands") &&
        !TuyaWriteGuard.allowed("DELETE", "/v1.0/devices/bf123abc") && !TuyaWriteGuard.allowed("POST", "/v1.0/devices/bf123abc/sub-devices") &&
        !TuyaWriteGuard.allowed("POST", "/v1.0/iot-03/devices/bf123abc/commands/../../x"))

    // ---- klient: zápis pravidla nikdy nedôjde na sieť
    val sent = ArrayList<Pair<String, String>>()
    val transport = HttpTransport { method, url, _, _ ->
        sent += method to url
        if (url.contains("/v1.0/token")) HttpResult(200, """{"success":true,"result":{"access_token":"tok"}}""")
        else HttpResult(200, """{"success":true,"result":{}}""")
    }
    val client = TuyaCloudClient(CloudConfig("id", "secret"), transport, clock = { 1700000000000 })
    for ((m, p) in listOf("POST" to "/v2.0/cloud/scene/rule", "PUT" to "/v2.0/cloud/scene/rule/R1", "DELETE" to "/v2.0/cloud/scene/rule", "PUT" to "/v2.0/cloud/scene/rule/state")) {
        val err = runCatching { client.request(m, p, mapOf("space_id" to "1"), "{}") }.exceptionOrNull()
        check("klient: $m $p vyhodí výnimku", err is IllegalStateException && err.message!!.contains("Smart Life"))
    }
    check("klient: na sieť nešiel žiadny zápis", sent.none { it.first != "GET" })
    runCatching { client.request("POST", "/v1.0/iot-03/devices/bf1/commands", body = """{"commands":[{"code":"switch_led","value":true}]}""") }
    check("klient: príkaz zariadeniu (zapnúť svetlo) ide", sent.any { it.first == "POST" && it.second.endsWith("/v1.0/iot-03/devices/bf1/commands") })

    // ---- statická kontrola zdrojákov
    val dir = File("app/src/main/java/sk/domov/ovladanie")
    val files = dir.listFiles { f -> f.extension == "kt" }!!.sortedBy { it.name }
    check("nájdené zdrojáky appky", files.size > 50)
    val writeCall = Regex("""request\(\s*"(POST|PUT|DELETE|PATCH)"\s*,\s*([^,)]*)""")
    val bad = ArrayList<String>()
    for (f in files) for ((n, line) in f.readLines().withIndex()) {
        if (line.trimStart().startsWith("//") || line.trimStart().startsWith("*") || line.trimStart().startsWith("/*")) continue
        for (m in writeCall.findAll(line)) {
            if (!m.groupValues[2].contains("iot-03/devices/") || !m.groupValues[2].contains("/commands")) bad += "${f.name}:${n + 1}: ${line.trim()}"
        }
    }
    check("zdrojáky: jediné volanie cez klienta Tuya, ktoré nie je GET, je príkaz zariadeniu" + (if (bad.isEmpty()) "" else " – ${bad.joinToString(" | ")}"), bad.isEmpty())
    val all = files.joinToString("\n") { f -> f.readLines().filter { l -> !l.trimStart().startsWith("//") && !l.trimStart().startsWith("*") && !l.trimStart().startsWith("/*") }.joinToString("\n") }
    val gone = listOf("ruleCreate", "ruleUpdate", "ruleDelete", "ruleDeleteMany", "ruleSetState", "SceneApplier", "CloudRuleApi", "interface RuleApi", "applyLights", "deleteOrphans", "deleteInTuya")
    for (g in gone) check("zdrojáky: neostalo „$g“", !all.contains(g))
    check("zdrojáky: žiadny zápis na /scene/ cez HTTP", !Regex("""(POST|PUT|DELETE)\s*/v2\.0/cloud/scene""").containsMatchIn(all))
    // jediný zápis v TuyaCloud.kt je príkaz zariadeniu
    val tuyaCalls = Regex("""request\("(POST|PUT|DELETE|PATCH)"""").findAll(File(dir, "TuyaCloud.kt").readText()).count()
    check("TuyaCloud.kt: práve jeden zápis (príkaz zariadeniu)", tuyaCalls == 1)
    // rozhranie čítania pravidiel nemá žiadnu metódu zápisu
    val iface = TuyaImportReaderMethods()
    check("RuleReader má len get a list", iface == setOf("get", "list"))
    println("TuyaWriteGuardTest: všetko OK")
}

private fun TuyaImportReaderMethods(): Set<String> = RuleReader::class.java.declaredMethods.map { it.name }.toSet()
