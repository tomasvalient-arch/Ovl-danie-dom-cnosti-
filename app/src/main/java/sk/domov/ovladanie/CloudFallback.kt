package sk.domov.ovladanie

/**
 * 1.84.3: záloha cez Tuya cloud pre zariadenie, s ktorým sa lokálne nedá spojiť (napr. LED pás, ktorého jediné lokálne spojenie
 * drží iná appka alebo brána). Čistá logika bez Androidu (tools/CloudFallbackTest.kt).
 *
 * Pravidlá:
 * - Lokálne spojenie ostáva hlavná cesta. Cloud sa použije len po zlyhaní lokálneho spojenia a len keď je cloud nastavený
 *   a záloha zapnutá (Nastavenia › Tuya cloud).
 * - Čítanie: posledné hodnoty z cloudu (shadow) a údaj, či je zariadenie podľa Tuya online. Offline zariadenie sa nikdy
 *   neukáže ako online so starým stavom.
 * - Príkazy: len bežný príkaz zariadeniu (jediný zápis, ktorý poistka TuyaWriteGuard od 1.84.0 pustí). Žiadne pravidlá ani scény.
 * - Volania cloudu sa šetria: čítanie najviac raz za 90 s (po chybe 5 min), na požiadanie používateľa najviac raz za 15 s.
 *   Cloud sa nepýta zariadenie, ktoré sa dá čítať lokálne.
 * - Po obnovení lokálneho spojenia sa appka sama vráti k lokálnemu čítaniu aj ovládaniu.
 */
object CloudFallback {
    /** Najkratší odstup čítaní z cloudu pre jedno zariadenie, keď predošlé čítanie uspelo. */
    const val OK_INTERVAL_MS = 90_000L

    /** Najkratší odstup po zlyhanom čítaní (cloud nedostupný, zariadenie offline, chyba oprávnení). */
    const val FAIL_INTERVAL_MS = 5 * 60_000L

    /** Najkratší odstup, keď to používateľ vyžiadal sám (potiahnutie nadol, otvorenie zariadenia). */
    const val FORCE_INTERVAL_MS = 15_000L

    /** Dodatok k popisu zariadenia, ktoré sa práve zobrazuje a ovláda cez cloud. */
    const val SUFFIX = "cez cloud"

    /** Vysvetlenie na obrazovke zariadenia. */
    const val NOTE = "Zariadenie sa teraz zobrazuje a ovláda cez Tuya cloud, lebo lokálne spojenie nejde (zrejme ho drží iná appka alebo brána). " +
        "Appka ho skúša znova a keď sa lokálne spojenie obnoví, vráti sa k nemu sama."

    /** Pri ktorých lokálnych zlyhaniach má cloud zmysel (zariadenie je inak v poriadku, len sa k nemu nedá dostať lokálne). */
    fun applicable(kind: ConnFailure?): Boolean = when (kind) {
        ConnFailure.NO_IP, ConnFailure.UNREACHABLE, ConnFailure.REFUSED, ConnFailure.CLOSED, ConnFailure.MISMATCH -> true
        ConnFailure.DEVICE, ConnFailure.OTHER, null -> false
    }

    /** Zariadenie, pre ktoré sa záloha používa: samostatné WiFi zariadenie (nie podzariadenie za bránou ani samotná brána). */
    fun eligible(d: Device, isGateway: Boolean): Boolean = !d.isSub && !isGateway && d.devId.isNotBlank()

    /** Má sa teraz čítať z cloudu? [lastAt] = čas posledného pokusu, [lastOk] = či uspel, [force] = vyžiadal to používateľ. */
    fun readDue(lastAt: Long?, lastOk: Boolean, now: Long, force: Boolean): Boolean {
        if (lastAt == null) return true
        val gap = now - lastAt
        if (gap < 0) return true // hodiny sa posunuli späť
        return gap >= if (force) FORCE_INTERVAL_MS else if (lastOk) OK_INTERVAL_MS else FAIL_INTERVAL_MS
    }

    /** Hodnoty z cloudu len ako Boolean / číslo / text (tak ich appka používa); iné typy (napr. JSON) ako text. */
    fun sanitize(values: Map<String, Any?>): Map<String, Any> {
        val out = LinkedHashMap<String, Any>()
        for ((k, v) in values) {
            if (v == null) continue
            out[k] = when (v) {
                is Boolean, is Number, is String -> v
                else -> v.toString()
            }
        }
        return out
    }

    /**
     * Príkaz pre cloud: čísla DP → kódy funkcií. Kód sa berie z popisu hodnôt zariadenia ([schemaCodes], z /v1.1 – to sú kódy,
     * ktoré príkazové API pozná) a ak tam chýba, z kódov vlastností z cloudu ([shadowCodes]). Null = pre niektorú hodnotu kód
     * nie je (príkaz sa nedá poslať). Desatinné čísla bez desatinnej časti idú ako celé.
     */
    fun commands(values: Map<String, Any>, schemaCodes: Map<String, String>, shadowCodes: Map<String, String>): List<Pair<String, Any>>? {
        if (values.isEmpty()) return null
        val out = ArrayList<Pair<String, Any>>()
        for ((dp, v) in values) {
            val code = schemaCodes[dp]?.takeIf { it.isNotBlank() } ?: shadowCodes[dp]?.takeIf { it.isNotBlank() } ?: return null
            out += code to normalize(v)
        }
        return out
    }

    /** Druhý pokus s kódmi z cloudu (vlastnosti), keď príkazové API kód z popisu hodnôt nepozná. Null = nie je iný kód na skúšku. */
    fun alternativeCommands(values: Map<String, Any>, schemaCodes: Map<String, String>, shadowCodes: Map<String, String>): List<Pair<String, Any>>? {
        val first = commands(values, schemaCodes, shadowCodes) ?: return null
        val second = commands(values, emptyMap(), shadowCodes) ?: return null
        return second.takeIf { it != first }
    }

    private fun normalize(v: Any): Any = when {
        v is Double && v.isFinite() && v == Math.rint(v) && Math.abs(v) < 1e15 -> v.toLong()
        v is Float && v.isFinite() && v == Math.rint(v.toDouble()).toFloat() && Math.abs(v) < 1e7f -> v.toLong()
        else -> v
    }

    /** Text chyby príkazu: lokálna chyba a, ak sa skúšal, aj dôvod, prečo nepomohol cloud. */
    fun failureText(local: String, cloud: String?): String =
        if (cloud.isNullOrBlank()) local else "$local Cez Tuya cloud to tiež nešlo: $cloud"

    /** Popis zariadenia na dlaždici: pri zobrazení cez cloud sa pridá „cez cloud“. */
    fun tileText(base: String, viaCloud: Boolean): String = if (viaCloud && base.isNotBlank()) "$base · $SUFFIX" else base
}
