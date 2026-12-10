package sk.domov.ovladanie

import java.io.IOException

/**
 * Prečo sa so zariadením nepodarilo spojiť, a čo s tým (od 1.84.1). Súbor nepoužíva Android ani Tuya triedy, testuje sa
 * v JVM (tools/ConnectivityTest.kt). Určenie druhu z výnimky je v Connectivity.kt.
 */

/** Zariadenie nemá nastavenú IP adresu (kým ju appka nenájde v sieti, nedá sa pripojiť). */
class NoIpException(message: String = "Zariadenie nemá nastavenú IP adresu") : IOException(message)

/** Zariadenie odpovedalo, ale nie stavom, aký čakáme (zlý kľúč, iná verzia, alebo iné zariadenie na tej istej IP). */
class UnexpectedReplyException(message: String) : IOException(message)

/** Druh zlyhania pripojenia. [reason] sa ukáže na dlaždici za slovom Offline. */
enum class ConnFailure(val reason: String) {
    /** Appka ešte nepozná IP adresu zariadenia. */
    NO_IP("chýba IP adresa"),

    /** Časový limit, žiadna cesta k zariadeniu: vypnuté, mimo WiFi, zmenená IP, alebo zaneprázdnené. */
    UNREACHABLE("neodpovedá"),

    /** Zariadenie spojenie odmietlo (často ho práve drží iná appka, lebo lacné čipy zvládnu len jedno spojenie). */
    REFUSED("odmieta spojenie"),

    /** Zariadenie spojenie prijalo a hneď zavrelo / prerušilo. */
    CLOSED("zavrelo spojenie"),

    /** Odpovedá, ale nerozumieme si: zlý local key, iná verzia protokolu, alebo je na tej IP iné zariadenie. */
    MISMATCH("nesedí kľúč alebo IP"),

    /** Zariadenie vrátilo chybový kód. */
    DEVICE("chyba zariadenia"),

    OTHER("chyba"),
}

/** Texty o zlyhaní pripojenia. */
object ConnText {
    /** Druhý riadok dlaždice offline zariadenia: „Offline · neodpovedá“. */
    fun tile(kind: ConnFailure?): String = if (kind == null) "Offline" else "Offline · " + kind.reason

    /** Vysvetlenie a rada v detaile zariadenia. */
    fun advice(kind: ConnFailure?): String = when (kind) {
        ConnFailure.NO_IP ->
            "Appka ešte nepozná IP adresu zariadenia. Hľadá ho v domácej sieti; ak sa nenájde, zadaj IP adresu v nastaveniach zariadenia (ikona vpravo hore)."
        ConnFailure.UNREACHABLE ->
            "Skontroluj, či je zariadenie zapnuté a pripojené k WiFi. Lacné Tuya čipy (LED pásy, žiarovky) zvládnu len jedno lokálne spojenie naraz – ak je otvorená " +
                "Tuya / Smart Life appka (aj na druhom telefóne), zavri ju. Appka to skúša sama znova a hľadá aj zmenenú IP adresu."
        ConnFailure.REFUSED ->
            "Zariadenie spojenie odmietlo – zvyčajne ho práve drží iná appka (Tuya / Smart Life, druhý telefón) alebo je na tejto IP adrese iné zariadenie. " +
                "Zavri Tuya appku a počkaj chvíľu, appka sa pripojí sama."
        ConnFailure.CLOSED ->
            "Zariadenie sa pripojilo, ale hneď spojenie zavrelo. Najčastejšie to znamená inú verziu protokolu alebo iný local key, než má appka " +
                "(zariadenie ich bez odpovede zahodí); menej často ho práve drží iná appka (Tuya / Smart Life, druhý telefón). " +
                "Appka skúša sama znova, hľadá novú IP a vyskúša ostatné verzie protokolu aj kľúč z Tuya cloudu. Môžeš skúsiť aj ručne zmeniť verziu " +
                "(3.3 / 3.4 / 3.5) v nastaveniach zariadenia."
        ConnFailure.MISMATCH ->
            "Zariadenie odpovedalo, ale appka mu nerozumie: nesedí local key alebo verzia protokolu, alebo je na tejto IP adrese iné zariadenie " +
                "(router mohol pôvodnú adresu prideliť inému). Appka skúša nájsť novú IP, verziu aj kľúč sama (kľúč berie z Tuya cloudu, ak je nastavený)."
        ConnFailure.DEVICE ->
            "Zariadenie vrátilo chybu. Býva dočasná – skús znova; ak sa opakuje, odpoj zariadenie na pár sekúnd od napájania."
        ConnFailure.OTHER, null ->
            "Skontroluj IP adresu, local key a verziu protokolu v nastaveniach zariadenia (ikona vpravo hore)."
    }
}

/** Kedy skúsiť offline zariadenie znova (kým je appka otvorená na domácej WiFi). */
object RetryPlan {
    private val STEPS = longArrayOf(4_000L, 8_000L, 15_000L, 30_000L)
    const val MAX_MS = 60_000L

    /** Pauza pred ďalším pokusom po [failures]-tom neúspechu po sebe: 4, 8, 15, 30 s, potom stále 60 s. */
    fun delayMs(failures: Int): Long = when {
        failures <= 0 -> STEPS[0]
        failures <= STEPS.size -> STEPS[failures - 1]
        else -> MAX_MS
    }

    /**
     * Má sa zariadenie teraz skúsiť znova? Len offline WiFi zariadenie (podzariadenia Zigbee hlási brána samá), len kým je
     * appka na popredí a na WiFi, a až keď uplynula pauza ([retryAt] null = hneď).
     */
    fun due(offline: Boolean, isSub: Boolean, retryAt: Long?, now: Long, foreground: Boolean, onWifi: Boolean): Boolean =
        offline && !isSub && foreground && onWifi && (retryAt == null || now >= retryAt)
}
