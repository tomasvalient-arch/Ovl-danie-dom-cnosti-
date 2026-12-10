import sk.domov.ovladanie.ConnFailure
import sk.domov.ovladanie.ConnText
import sk.domov.ovladanie.Connectivity
import sk.domov.ovladanie.Device
import sk.domov.ovladanie.Heal
import sk.domov.ovladanie.NoIpException
import sk.domov.ovladanie.RetryPlan
import sk.domov.ovladanie.SUPPORTED_VERSIONS
import sk.domov.ovladanie.UnexpectedReplyException
import sk.domov.ovladanie.tuya.TuyaDevice
import java.io.EOFException
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

/** Zlyhanie pripojenia (1.84.1): druh podľa výnimky, texty, kedy hľadať IP, plán opakovania a samoopravy. */
var failures = 0

fun check(name: String, ok: Boolean) {
    println((if (ok) "OK     " else "CHYBA  ") + name)
    if (!ok) failures++
}

/** Konštruktor DeviceException je len v balíku tuya, preto cez reflexiu. */
fun deviceException(code: Int): TuyaDevice.DeviceException {
    val c = TuyaDevice.DeviceException::class.java.getDeclaredConstructor(Int::class.javaPrimitiveType)
    c.isAccessible = true
    return c.newInstance(code)
}

fun dev(name: String = "LED pas kuchyňa -LT11", key: String = "0123456789abcdef", ver: String = "3.3") =
    Device(id = "1", name = name, ip = "192.168.1.50", devId = "bflt11strip00001", localKey = key, version = ver)

fun main() {
    // ---------------------------------------------------------------- druh zlyhania
    fun kind(t: Throwable?) = Connectivity.classify(t)
    check("časový limit = neodpovedá", kind(SocketTimeoutException("failed to connect after 3000ms")) == ConnFailure.UNREACHABLE)
    check("žiadna cesta / neznámy hostiteľ = neodpovedá", kind(NoRouteToHostException("No route to host")) == ConnFailure.UNREACHABLE && kind(UnknownHostException("x")) == ConnFailure.UNREACHABLE)
    check("ConnectException s ECONNREFUSED = odmieta spojenie", kind(ConnectException("failed to connect to /192.168.1.50 (port 6668): isConnectionFailed: ECONNREFUSED (Connection refused)")) == ConnFailure.REFUSED)
    check("ConnectException bez dôvodu = odmieta spojenie", kind(ConnectException("Connection refused")) == ConnFailure.REFUSED)
    check("ConnectException s EHOSTUNREACH = neodpovedá", kind(ConnectException("isConnectionFailed: EHOSTUNREACH (No route to host)")) == ConnFailure.UNREACHABLE)
    check("ConnectException s ETIMEDOUT = neodpovedá", kind(ConnectException("isConnectionFailed: ETIMEDOUT (Connection timed out)")) == ConnFailure.UNREACHABLE)
    check("zavreté / prerušené spojenie", kind(EOFException("Zariadenie zavrelo spojenie")) == ConnFailure.CLOSED && kind(SocketException("Connection reset by peer")) == ConnFailure.CLOSED)
    check("ProtocolException (zlý kľúč / verzia / iné zariadenie) = nesedí", kind(TuyaDevice.ProtocolException("Neplatný kontrolný súčet rámca – skontroluj local key")) == ConnFailure.MISMATCH)
    check("neočakávaná odpoveď = nesedí", kind(UnexpectedReplyException("Neočakávaná odpoveď zariadenia: {\"Err\":\"914\"}")) == ConnFailure.MISMATCH)
    check("chybový kód zariadenia", kind(deviceException(1)) == ConnFailure.DEVICE)
    check("chýba IP (typovaná aj podľa textu z brány)",
        kind(NoIpException()) == ConnFailure.NO_IP && kind(IOException("Zariadenie nemá nastavenú IP adresu")) == ConnFailure.NO_IP &&
            kind(IOException("Brána „Zigbee“ nemá IP adresu. Nájdi ju v sieti.")) == ConnFailure.NO_IP)
    check("iná IOException a nevedomá chyba = chyba", kind(IOException("Zariadenie neodpovedalo na príkaz")) == ConnFailure.OTHER && kind(IllegalArgumentException("Local key musí mať presne 16 znakov")) == ConnFailure.OTHER && kind(null) == ConnFailure.OTHER)

    // ---------------------------------------------------------------- kedy hľadať v sieti
    check("hľadať IP pri nedostupnom, odmietnutom, zavretom, chýbajúcej IP aj pri „nesedí“",
        listOf(SocketTimeoutException(), ConnectException("Connection refused"), EOFException(), NoIpException(), TuyaDevice.ProtocolException("x"), UnexpectedReplyException("x"))
            .all { Connectivity.shouldRescan(it) })
    check("nehľadať pri kóde chyby zariadenia ani pri iných chybách ani bez chyby",
        !Connectivity.shouldRescan(deviceException(1)) && !Connectivity.shouldRescan(IOException("x")) && !Connectivity.shouldRescan(null))

    // ---------------------------------------------------------------- texty
    check("dlaždica: bez dôvodu len Offline, s dôvodom „Offline · …“", ConnText.tile(null) == "Offline" && ConnText.tile(ConnFailure.UNREACHABLE) == "Offline · neodpovedá" && ConnText.tile(ConnFailure.MISMATCH) == "Offline · nesedí kľúč alebo IP")
    check("každý druh má radu a žiadna nie je prázdna", ConnFailure.values().all { ConnText.advice(it).length > 30 } && ConnText.advice(null).isNotBlank())
    check("rada pri neodpovedaní spomína jedno spojenie a Tuya appku", ConnText.advice(ConnFailure.UNREACHABLE).contains("jedno lokálne spojenie") && ConnText.advice(ConnFailure.UNREACHABLE).contains("Tuya"))
    check("rada pri „nesedí“ spomína IP, kľúč aj verziu", ConnText.advice(ConnFailure.MISMATCH).let { it.contains("local key") && it.contains("verzi") && it.contains("IP") })

    check("samoopravy sa skúšajú pri „nesedí“ aj „zavrelo spojenie“, inak nie",
        Connectivity.shouldHeal(ConnFailure.MISMATCH) && Connectivity.shouldHeal(ConnFailure.CLOSED) &&
            listOf(ConnFailure.UNREACHABLE, ConnFailure.REFUSED, ConnFailure.NO_IP, ConnFailure.DEVICE, ConnFailure.OTHER, null).none { Connectivity.shouldHeal(it) })
    check("rada pri „zavrelo spojenie“ spomína verziu protokolu, kľúč a inú appku",
        ConnText.advice(ConnFailure.CLOSED).let { it.contains("verziu protokolu") && it.contains("local key") && it.contains("Tuya") })
    check("popis skúšaného nastavenia do denníka neobsahuje kľúč",
        run {
            val d0 = dev(); val newKey = "NEWKEY0123456789"
            val texts = Heal.candidates(d0, newKey).map { Heal.describe(d0, it) }
            texts == listOf("nový kľúč z cloudu", "verzia 3.4", "verzia 3.5", "nový kľúč z cloudu + verzia 3.4", "nový kľúč z cloudu + verzia 3.5") && texts.none { it.contains(newKey) || it.contains(d0.localKey) }
        })

    // ---------------------------------------------------------------- plán opakovania
    check("pauzy 4, 8, 15, 30 s a potom 60 s", (1..7).map { RetryPlan.delayMs(it) } == listOf(4_000L, 8_000L, 15_000L, 30_000L, 60_000L, 60_000L, 60_000L))
    check("pauza pred prvým neúspechom (0) je 4 s, nikdy menej", RetryPlan.delayMs(0) == 4_000L && RetryPlan.delayMs(-3) == 4_000L)
    val now = 100_000L
    check("offline zariadenie na popredí a WiFi: skúsi sa, keď pauza uplynula", RetryPlan.due(true, false, now - 1, now, true, true) && RetryPlan.due(true, false, now, now, true, true))
    check("pred uplynutím pauzy sa nič nerobí", !RetryPlan.due(true, false, now + 1, now, true, true))
    check("bez zapamätaného času sa skúsi hneď", RetryPlan.due(true, false, null, now, true, true))
    check("online zariadenie sa nikdy nepýta navyše", !RetryPlan.due(false, false, null, now, true, true))
    check("na pozadí ani bez WiFi sa nepýta", !RetryPlan.due(true, false, null, now, false, true) && !RetryPlan.due(true, false, null, now, true, false))
    check("podzariadenie Zigbee sa neopakuje (hlási ho brána)", !RetryPlan.due(true, true, null, now, true, true))

    // ---------------------------------------------------------------- samoopravy
    val d = dev()
    check("bez cloudu: len iné verzie (3.4, 3.5) s doterajším kľúčom", Heal.candidates(d, null).map { it.version to it.localKey } == listOf("3.4" to d.localKey, "3.5" to d.localKey))
    check("s novým kľúčom z cloudu: nový kľúč + doterajšia verzia, potom iné verzie s doterajším a s novým kľúčom",
        Heal.candidates(d, "NEWKEY0123456789").map { it.version to it.localKey } ==
            listOf("3.3" to "NEWKEY0123456789", "3.4" to d.localKey, "3.5" to d.localKey, "3.4" to "NEWKEY0123456789", "3.5" to "NEWKEY0123456789"))
    check("rovnaký kľúč z cloudu ako uložený sa neskúša znova", Heal.candidates(d, d.localKey).all { it.localKey == d.localKey })
    check("kľúč z cloudu s nesprávnou dĺžkou sa ignoruje", Heal.candidates(d, "kratky").all { it.localKey == d.localKey } && Heal.candidates(d, "").all { it.localKey == d.localKey })
    check("doterajšia kombinácia (kľúč + verzia) sa nikdy neskúša", Heal.candidates(d, "NEWKEY0123456789").none { it.localKey == d.localKey && it.version == d.version })
    check("zariadenie s verziou 3.5: skúsi 3.3 a 3.4", Heal.candidates(dev(ver = "3.5"), null).map { it.version } == listOf("3.3", "3.4"))
    check("zachová ostatné nastavenia (názov, IP, id, devId)", Heal.candidates(d, "NEWKEY0123456789").all { it.name == d.name && it.ip == d.ip && it.id == d.id && it.devId == d.devId })

    val tried = ArrayList<String>()
    val fixedVersion = Heal.firstWorking(d, null) { t -> tried += t.version; t.version == "3.4" }
    check("opraví verziu a skúša len po prvý úspech", fixedVersion != null && fixedVersion.versionChanged && !fixedVersion.keyChanged && fixedVersion.device.version == "3.4" && tried == listOf("3.4"))
    val fixedKey = Heal.firstWorking(d, "NEWKEY0123456789") { t -> t.localKey == "NEWKEY0123456789" && t.version == "3.3" }
    check("opraví kľúč pri doterajšej verzii", fixedKey != null && fixedKey.keyChanged && !fixedKey.versionChanged && fixedKey.device.localKey == "NEWKEY0123456789")
    val fixedBoth = Heal.firstWorking(d, "NEWKEY0123456789") { t -> t.localKey == "NEWKEY0123456789" && t.version == "3.5" }
    check("opraví kľúč aj verziu naraz", fixedBoth != null && fixedBoth.keyChanged && fixedBoth.versionChanged && fixedBoth.device.version == "3.5")
    var attempts = 0
    check("keď nič nefunguje, vráti null a zariadenie ostane nezmenené", Heal.firstWorking(d, "NEWKEY0123456789") { attempts++; false } == null && attempts == 5)
    check("text oznámenia", fixedBoth!!.text("LED pas") == "LED pas: znova pripojené (nový local key z Tuya cloudu, verzia protokolu 3.5)." && fixedVersion!!.text("LED pas") == "LED pas: znova pripojené (verzia protokolu 3.4).")
    check("podporované verzie sú 3.3, 3.4, 3.5", SUPPORTED_VERSIONS == listOf("3.3", "3.4", "3.5"))

    val t0 = 1_000_000L
    check("samoopravy: prvýkrát hneď, potom najskôr po 10 minútach", Heal.due(null, t0) && !Heal.due(t0, t0 + 9 * 60_000L) && Heal.due(t0, t0 + 10 * 60_000L))
    check("cloud sa pre kľúč pýta najviac raz za 30 minút", !Heal.cloudLookupDue(t0, t0 + 29 * 60_000L) && Heal.cloudLookupDue(t0, t0 + 30 * 60_000L) && Heal.cloudLookupDue(0L, 1_800_000_000_000L))

    println(if (failures == 0) "\nVšetko v poriadku." else "\nCHYBY: $failures")
    kotlin.system.exitProcess(if (failures == 0) 0 else 1)
}
