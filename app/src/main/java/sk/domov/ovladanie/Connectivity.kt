package sk.domov.ovladanie

import sk.domov.ovladanie.tuya.TuyaDevice
import java.io.EOFException
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.Locale

/**
 * Určenie druhu zlyhania pripojenia z výnimky a samoopravy (od 1.84.1). Nepoužíva Android, testuje sa v JVM
 * (tools/ConnectivityTest.kt). Texty a plán opakovania sú v ConnFailure.kt.
 */
object Connectivity {
    /** Druh zlyhania podľa výnimky z komunikácie so zariadením. */
    fun classify(t: Throwable?): ConnFailure = when (t) {
        null -> ConnFailure.OTHER
        is NoIpException -> ConnFailure.NO_IP
        is SocketTimeoutException -> ConnFailure.UNREACHABLE
        is NoRouteToHostException -> ConnFailure.UNREACHABLE
        is UnknownHostException -> ConnFailure.UNREACHABLE
        // Android hlási aj „nedá sa dostať k zariadeniu“ ako ConnectException (EHOSTUNREACH, ETIMEDOUT); odmietnutie je ECONNREFUSED
        is ConnectException -> if (looksUnreachable(t.message)) ConnFailure.UNREACHABLE else ConnFailure.REFUSED
        is TuyaDevice.ProtocolException -> ConnFailure.MISMATCH
        is UnexpectedReplyException -> ConnFailure.MISMATCH
        is TuyaDevice.DeviceException -> ConnFailure.DEVICE
        is EOFException -> ConnFailure.CLOSED
        // spojenie prerušené (ECONNRESET, EPIPE…)
        is SocketException -> ConnFailure.CLOSED
        is IOException -> if (looksLikeNoIp(t.message)) ConnFailure.NO_IP else ConnFailure.OTHER
        else -> ConnFailure.OTHER
    }

    private fun looksUnreachable(message: String?): Boolean {
        val m = message?.lowercase(Locale.ROOT) ?: return false
        return listOf("ehostunreach", "enetunreach", "etimedout", "timed out", "no route to host", "network is unreachable").any { it in m }
    }

    private fun looksLikeNoIp(message: String?): Boolean {
        val m = message?.lowercase(Locale.ROOT) ?: return false
        return "nemá nastavenú ip" in m || "nemá ip adresu" in m
    }

    /**
     * Má zlyhanie spustiť hľadanie zariadenia v sieti (nová IP)? Áno pri všetkom, čo môže znamenať zlú adresu: nedostupné,
     * odmietnuté, zavreté a aj „nerozumieme si“ (na starej IP môže odpovedať iné zariadenie). Nie pri kóde chyby zariadenia.
     */
    /**
     * Má sa pre zlyhanie skúsiť samoopravy (iný local key, iná verzia protokolu)? Áno pri „nerozumieme si“ a pri „zavrelo spojenie“:
     * zariadenie s inou verziou protokolu alebo iným kľúčom, než má appka, často spojenie bez odpovede rovno zatvorí (najmä 3.4 / 3.5).
     * Pri nedostupnom zariadení alebo odmietnutom spojení to nepomôže, tam rieši problém nová IP a opakovanie.
     */
    fun shouldHeal(kind: ConnFailure?): Boolean = kind == ConnFailure.MISMATCH || kind == ConnFailure.CLOSED

    fun shouldRescan(t: Throwable?): Boolean = t != null && when (classify(t)) {
        ConnFailure.NO_IP, ConnFailure.UNREACHABLE, ConnFailure.REFUSED, ConnFailure.CLOSED, ConnFailure.MISMATCH -> true
        ConnFailure.DEVICE, ConnFailure.OTHER -> false
    }
}

/** Výsledok úspešnej samoopravy: nastavenie zariadenia, s ktorým sa dalo prečítať stav. */
data class Healed(val device: Device, val keyChanged: Boolean, val versionChanged: Boolean) {
    fun text(oldName: String): String {
        val what = buildList {
            if (keyChanged) add("nový local key z Tuya cloudu")
            if (versionChanged) add("verzia protokolu ${device.version}")
        }.joinToString(", ")
        return "$oldName: znova pripojené" + if (what.isNotEmpty()) " ($what)." else "."
    }
}

/**
 * Samoopravy zariadenia, s ktorým si appka „nerozumie“ (ConnFailure.MISMATCH): zmenený local key (po opätovnom spárovaní
 * v Tuya appke) a zmenená verzia protokolu (po aktualizácii firmvéru zariadenia). Nové nastavenie sa prijme len vtedy,
 * keď sa s ním zo zariadenia naozaj prečíta stav, takže funkčné nastavenie sa nikdy nepokazí.
 */
object Heal {
    /** Najčastejšie sa samoopravy zariadenia skúša raz za 10 minút (zariadenie ani cloud sa nezaťažujú). */
    const val MIN_INTERVAL_MS = 10 * 60_000L

    /** Cloud sa pre nový local key pýta najviac raz za 30 minút. */
    const val CLOUD_LOOKUP_MS = 30 * 60_000L

    fun due(lastHealAt: Long?, now: Long): Boolean = lastHealAt == null || now - lastHealAt >= MIN_INTERVAL_MS

    fun cloudLookupDue(lastLookupAt: Long, now: Long): Boolean = now - lastLookupAt >= CLOUD_LOOKUP_MS

    /**
     * Nastavenia na vyskúšanie, od najpravdepodobnejšieho: nový kľúč z cloudu s doterajšou verziou, doterajší kľúč s inými
     * verziami, nový kľúč s inými verziami. Doterajšia kombinácia (kľúč + verzia) už zlyhala, preto v zozname nie je.
     */
    fun candidates(d: Device, cloudKey: String?, supported: List<String> = SUPPORTED_VERSIONS): List<Device> {
        val newKey = cloudKey?.takeIf { it.length == 16 && it != d.localKey }
        val others = supported.filter { it != d.version }
        val out = ArrayList<Device>()
        if (newKey != null) out += d.copy(localKey = newKey)
        others.forEach { out += d.copy(version = it) }
        if (newKey != null) others.forEach { out += d.copy(localKey = newKey, version = it) }
        return out
    }

    /** Krátky popis skúšaného nastavenia do denníka (bez kľúča): „verzia 3.4“, „nový kľúč z cloudu“, „nový kľúč z cloudu + verzia 3.5“. */
    fun describe(old: Device, trial: Device): String = buildList {
        if (trial.localKey != old.localKey) add("nový kľúč z cloudu")
        if (trial.version != old.version) add("verzia ${trial.version}")
    }.joinToString(" + ").ifEmpty { "bez zmeny" }

    /** Prvé nastavenie, s ktorým [works] (skutočné čítanie stavu zo zariadenia) uspeje, alebo null. */
    fun firstWorking(d: Device, cloudKey: String?, works: (Device) -> Boolean): Healed? {
        val ok = candidates(d, cloudKey).firstOrNull { works(it) } ?: return null
        return Healed(ok, keyChanged = ok.localKey != d.localKey, versionChanged = ok.version != d.version)
    }
}
