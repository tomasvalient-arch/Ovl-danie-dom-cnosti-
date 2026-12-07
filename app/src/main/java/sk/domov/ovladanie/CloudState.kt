package sk.domov.ovladanie

/**
 * 1.69.14: stav zariadení načítaný z Tuya cloudu (len čítanie, žiadny príkaz) – keď telefón nie je na domácej WiFi.
 * Čistá logika bez Androidu (tools/CloudStateTest.kt): zlúčenie s posledným známym stavom a popis na dlaždici.
 *
 * Predtým ranný prehľad čítal stav z cloudu, ale neuložil ho, a appka mimo WiFi ukazovala starý uložený stav
 * („Naposledy: vypnuté“), hoci prehľad hlásil, že svetlo svieti.
 */
object CloudState {
    /** Zdroj posledného známeho stavu (ukáže sa na dlaždici). Rovnaký text používa [StateCache.SRC_CLOUD]. */
    const val SRC_CLOUD = "z cloudu"

    /** Toľko po načítaní z cloudu je stav na dlaždici „Z cloudu“; potom už len „Naposledy“. */
    const val FRESH_MS = 10L * 60_000

    /** Dlaždice sa z cloudu obnovujú najviac raz za tento čas (otvorenie appky, návrat do nej); potiahnutie nadol hneď. */
    const val MIN_INTERVAL_MS = 5L * 60_000

    /**
     * Hodnoty na uloženie po čítaní z cloudu, alebo null = nič neukladať.
     *
     * - [cachedAt] po [startedAt]: kým sa čítalo z cloudu, zapísal sa novší stav (WiFi, brána, automatika) – cloud ho neprepíše.
     * - [cachedObserved] = posledný stav bol naozaj prečítaný zo zariadenia (WiFi, hlásenie brány), nie len predpokladaný po
     *   príkaze. Vtedy DP, ktoré cloud hlási s iným obsahom a so starším časom zmeny, než je ten zápis, ostane miestne
     *   (cloud zaostáva). Po príkaze cez cloud (stav len predpokladaný) má prednosť to, čo hlási cloud.
     * - DP, ktoré cloud neposlal (alebo poslal bez hodnoty), ostanú z posledného stavu.
     * Aj nezmenený stav sa uloží – posunie sa tým čas a zdroj („z cloudu“), takže je vidno, že je overený.
     */
    fun merge(
        cached: Map<String, Any>?,
        cachedAt: Long,
        cachedObserved: Boolean,
        props: List<ShadowProp>,
        startedAt: Long,
    ): Map<String, Any>? {
        if (cachedAt > startedAt) return null
        val incoming = props.filter { it.value != null }
        if (incoming.isEmpty()) return null
        val out = LinkedHashMap<String, Any>()
        cached?.let { out.putAll(it) }
        for (p in incoming) {
            val key = p.dp.toString()
            val v = p.value ?: continue
            val local = cached?.get(key)
            if (local != null && local != v && cachedObserved && p.time > 0L && p.time < cachedAt) continue
            out[key] = v
        }
        return out
    }

    /** Začiatok popisu na dlaždici mimo WiFi: čerstvý stav z cloudu „Z cloudu“, inak „Naposledy“. */
    fun tilePrefix(source: String?, at: Long?, now: Long): String =
        if (source == SRC_CLOUD && at != null && now - at in 0..FRESH_MS) "Z cloudu" else "Naposledy"

    /** Treba teraz čítať z cloudu? (mimo WiFi, cloud nastavený, nebeží iné čítanie, neprebehlo pred chvíľou) */
    fun shouldRefresh(onWifi: Boolean, cloudReady: Boolean, running: Boolean, lastAt: Long, now: Long, force: Boolean): Boolean {
        if (onWifi || !cloudReady || running) return false
        return force || lastAt <= 0L || now - lastAt >= MIN_INTERVAL_MS
    }
}
