import org.json.JSONObject
import sk.domov.ovladanie.CloudFallback
import sk.domov.ovladanie.CloudParse
import sk.domov.ovladanie.ConnFailure
import sk.domov.ovladanie.Device

/** Záloha cez Tuya cloud (1.84.3): kedy sa použije, šetrenie volaní, mapovanie príkazov na kódy funkcií. */
var failures = 0

fun check(name: String, ok: Boolean) {
    println((if (ok) "OK     " else "CHYBA  ") + name)
    if (!ok) failures++
}

fun dev(sub: Boolean = false, devId: String = "28331328c45bbe64c68e") =
    Device(id = "1", name = "LED pas kuchyňa -LT11", ip = "192.168.100.27", devId = devId, localKey = "0123456789abcdef", version = "3.3", gatewayId = if (sub) "gw1" else "", cid = if (sub) "abc123" else "")

fun main() {
    // ---------------------------------------------------------------- kedy má cloud zmysel
    for (k in listOf(ConnFailure.NO_IP, ConnFailure.UNREACHABLE, ConnFailure.REFUSED, ConnFailure.CLOSED, ConnFailure.MISMATCH))
        check("cloud sa skúsi pri $k", CloudFallback.applicable(k))
    check("cloud sa nepýta pri chybe zariadenia", !CloudFallback.applicable(ConnFailure.DEVICE))
    check("cloud sa nepýta pri neznámej chybe", !CloudFallback.applicable(ConnFailure.OTHER))
    check("cloud sa nepýta bez druhu chyby", !CloudFallback.applicable(null))

    // ---------------------------------------------------------------- ktoré zariadenia
    check("samostatné WiFi zariadenie je vhodné", CloudFallback.eligible(dev(), isGateway = false))
    check("brána nie", !CloudFallback.eligible(dev(), isGateway = true))
    check("podzariadenie nie", !CloudFallback.eligible(dev(sub = true), isGateway = false))
    check("bez devId nie", !CloudFallback.eligible(dev(devId = ""), isGateway = false))

    // ---------------------------------------------------------------- šetrenie volaní
    val t0 = 1_000_000L
    check("prvé čítanie hneď", CloudFallback.readDue(null, false, t0, false))
    check("po úspechu pred 90 s nie", !CloudFallback.readDue(t0, true, t0 + 89_000, false))
    check("po úspechu po 90 s áno", CloudFallback.readDue(t0, true, t0 + 90_000, false))
    check("po chybe pred 5 min nie", !CloudFallback.readDue(t0, false, t0 + 299_000, false))
    check("po chybe po 5 min áno", CloudFallback.readDue(t0, false, t0 + 300_000, false))
    check("na požiadanie pred 15 s nie", !CloudFallback.readDue(t0, true, t0 + 14_000, true))
    check("na požiadanie po 15 s áno (aj po chybe)", CloudFallback.readDue(t0, false, t0 + 15_000, true))
    check("hodiny späť = čítať", CloudFallback.readDue(t0, true, t0 - 5_000, false))

    // ---------------------------------------------------------------- hodnoty z cloudu
    val raw = mapOf<String, Any?>("1" to true, "2" to 500L, "3" to "white", "4" to null, "5" to 1.5, "6" to listOf(1, 2))
    val clean = CloudFallback.sanitize(raw)
    check("sanitize: null sa vynechá", "4" !in clean)
    check("sanitize: Boolean, číslo, text ostanú", clean["1"] == true && clean["2"] == 500L && clean["3"] == "white" && clean["5"] == 1.5)
    check("sanitize: iný typ ako text", clean["6"] == "[1, 2]")

    // ---------------------------------------------------------------- príkazy: DP -> kód funkcie
    val schemaCodes = mapOf("1" to "switch_led", "3" to "bright_value_v2")
    val shadowCodes = mapOf("1" to "led_switch", "3" to "bright_value", "101" to "music_mode")
    val c1 = CloudFallback.commands(mapOf("1" to false), schemaCodes, shadowCodes)
    check("príkaz používa kód z popisu hodnôt", c1 == listOf("switch_led" to false))
    val c2 = CloudFallback.commands(mapOf("101" to true), schemaCodes, shadowCodes)
    check("chýbajúci kód sa doplní z cloudu", c2 == listOf("music_mode" to true))
    check("neznámy DP = nedá sa poslať", CloudFallback.commands(mapOf("9" to 1), schemaCodes, shadowCodes) == null)
    check("prázdny príkaz = null", CloudFallback.commands(emptyMap(), schemaCodes, shadowCodes) == null)
    val c3 = CloudFallback.commands(mapOf("3" to 600.0), schemaCodes, shadowCodes)
    check("celé desatinné číslo ide ako celé", c3 == listOf("bright_value_v2" to 600L) && c3!![0].second is Long)
    val c4 = CloudFallback.commands(mapOf("3" to 60.5), schemaCodes, shadowCodes)
    check("skutočné desatinné číslo ostane", c4 == listOf("bright_value_v2" to 60.5))
    val c5 = CloudFallback.commands(mapOf("1" to true, "3" to 100), schemaCodes, shadowCodes)
    check("viac hodnôt naraz", c5 == listOf("switch_led" to true, "bright_value_v2" to 100))
    check("prázdny kód v popise = kód z cloudu", CloudFallback.commands(mapOf("1" to true), mapOf("1" to ""), shadowCodes) == listOf("led_switch" to true))

    val alt = CloudFallback.alternativeCommands(mapOf("1" to false), schemaCodes, shadowCodes)
    check("druhý pokus s kódmi z cloudu", alt == listOf("led_switch" to false))
    check("druhý pokus nie je, keď sú kódy rovnaké", CloudFallback.alternativeCommands(mapOf("1" to false), mapOf("1" to "x"), mapOf("1" to "x")) == null)
    check("druhý pokus nie je bez kódu z cloudu", CloudFallback.alternativeCommands(mapOf("1" to false), schemaCodes, emptyMap()) == null)

    // ---------------------------------------------------------------- texty
    check("chyba príkazu: len lokálna", CloudFallback.failureText("Connection reset", null) == "Connection reset")
    check("chyba príkazu: aj cloud", CloudFallback.failureText("Connection reset.", "Tuya cloud 2008: nepodporované").let { it.startsWith("Connection reset.") && it.contains("cloud") && it.contains("2008") })
    check("dlaždica: cez cloud", CloudFallback.tileText("zapnuté", true) == "zapnuté · cez cloud")
    check("dlaždica: lokálne bez dodatku", CloudFallback.tileText("zapnuté", false) == "zapnuté")
    check("dlaždica: prázdny text ostane prázdny", CloudFallback.tileText("", true) == "")
    check("vysvetlenie spomína cloud aj lokálne spojenie", CloudFallback.NOTE.contains("cloud") && CloudFallback.NOTE.contains("lokálne"))

    // ---------------------------------------------------------------- online z podrobností zariadenia
    check("online = true", CloudParse.online(JSONObject("""{"online":true,"id":"x"}""")) == true)
    check("online = false", CloudParse.online(JSONObject("""{"online":false}""")) == false)
    check("is_online ako záloha", CloudParse.online(JSONObject("""{"is_online":false}""")) == false)
    check("chýbajúci údaj = null", CloudParse.online(JSONObject("""{"id":"x"}""")) == null)
    check("text namiesto boolean = null", CloudParse.online(JSONObject("""{"online":"yes"}""")) == null)
    check("bez result = null", CloudParse.online(null) == null)

    println(if (failures == 0) "\nVšetko v poriadku." else "\nCHYBY: $failures")
    kotlin.system.exitProcess(if (failures == 0) 0 else 1)
}
