package sk.domov.ovladanie

import android.content.Context
import android.net.Network
import org.json.JSONArray
import org.json.JSONObject
import sk.domov.ovladanie.tuya.TuyaDevice
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/**
 * Komunikácia so zariadením, spoločná pre appku aj widgety.
 * Všetky metódy blokujú (sieť), preto ich volaj mimo hlavného vlákna.
 */
object DeviceClient {
    /** Na jedno zariadenie naraz len jedno spojenie (lacné Tuya čipy viac spojení nezvládajú). */
    private val locks = ConcurrentHashMap<String, Any>()

    private fun isTransient(e: Exception): Boolean =
        e is TuyaDevice.DeviceException ||
            e is java.io.EOFException ||
            (e is java.net.SocketException &&
                e !is java.net.ConnectException &&
                e !is java.net.NoRouteToHostException) ||
            // odmietnuté spojenie príde hneď (nečaká sa na časový limit): zariadenie môže byť len na chvíľu zaneprázdnené
            // (lacné čipy zvládnu jedno spojenie naraz), preto sa skúsi ešte dvakrát
            (e is java.net.ConnectException && Connectivity.classify(e) == ConnFailure.REFUSED)

    /**
     * Vykoná operáciu so zariadením tak, aby sa dve operácie na tom istom zariadení nikdy neprekrývali,
     * a pri dočasnej chybe (kód od zariadenia, prerušené spojenie) ju skúsi ešte dvakrát.
     * Ak zariadenie vôbec neodpovedá (timeout), neopakuje sa, aby užívateľ zbytočne nečakal.
     */
    private fun <T> exclusive(d: Device, block: () -> T): T {
        // podzariadenia jednej brány idú po jednom (brána zvláda málo spojení naraz)
        val lock = locks.getOrPut(Gateways.lockKey(d)) { Any() }
        synchronized(lock) {
            for (attempt in 1..3) {
                try {
                    return block()
                } catch (e: Exception) {
                    if (attempt == 3 || !isTransient(e)) throw e
                    Thread.sleep(300L * attempt)
                }
            }
        }
        throw IllegalStateException("nedosiahnuteľné")
    }

    private fun client(network: Network, d: Device): TuyaDevice {
        // Sockety viažeme priamo na WiFi sieť, aby sa nepoužilo mobilné dáta ani keď WiFi nemá internet.
        // Podzariadenie (Zigbee) ide cez bránu: pripojí sa k jej IP s jej kľúčom a v príkaze uvedie svoje cid.
        val r = Gateways.route(d)
        return TuyaDevice(r.ip, TuyaDevice.DEFAULT_PORT, r.devId, r.localKey, r.version, network.socketFactory, r.cid)
    }

    /**
     * Skúška nastavenia zariadenia pre samoopravy (iná verzia protokolu, nový local key z cloudu): prečíta stav s IP, kľúčom
     * a verziou z [d]. Bez opakovania, nič neukladá a výnimku von nepustí – len true (stav sa prečítal) alebo false.
     */
    fun tryRead(network: Network, d: Device): Boolean {
        if (d.isSub || Gateways.isGateway(d) || d.ip.isBlank()) return false
        val lock = locks.getOrPut(Gateways.lockKey(d)) { Any() }
        return synchronized(lock) {
            runCatching {
                closeLive(d)
                readStateOnce(network, d)
            }.isSuccess
        }
    }

    /** Načíta všetky hodnoty (DP) zariadenia, zoradené podľa čísla DP. */
    fun readState(network: Network, d: Device): Map<String, Any> = try {
        // brána a jej podzariadenia: cez trvalé spojenie, ak je otvorené (žiadne ďalšie spojenie s bránou)
        GatewayHub.read(d) ?: exclusive(d) { closeLive(d); readStateOnce(network, d) }
    } catch (e: Exception) {
        CommandLog.addThrottled(d.devId, "read-fail", "✗ čítanie stavu zlyhalo: ${describe(e)}", 5000)
        throw e
    }

    /** Koľkokrát po sebe zariadenie neposlalo vyžiadané skryté DP (po 3 razoch sa ďalej nepýtame). */
    private val hiddenMisses = ConcurrentHashMap<String, Int>()

    private fun readStateOnce(network: Network, d: Device): Map<String, Any> {
        if (Gateways.route(d).ip.isBlank()) throw NoIpException()
        if (Gateways.isGateway(d)) {
            // brána nemá vlastné hodnoty: stačí, že sa s ňou dá spojiť a odpovie (zoznam jej podzariadení)
            client(network, d).subdevQuery(1200)
            return emptyMap()
        }
        val hidden = if (d.isSub) emptyList<Int>() else LightChannels.hiddenDps(d).mapNotNull { it.toIntOrNull() }
        if (hidden.isNotEmpty() && (hiddenMisses[d.devId] ?: 0) < 3) {
            // skryté DP (napr. 51 mix_rgbcw) zariadenie v bežnom stave neposiela – vyžiadame ich v tom istom spojení
            val texts = try {
                client(network, d).queryWithExtra(arrayOf(hidden.toIntArray()), 900, true)
            } catch (e: IOException) {
                // niektoré zariadenia po vyžiadaní skrytých DP (UPDATEDPS) spojenie zavrú; bežný dotaz pritom zvládnu.
                // Keď bežný dotaz hneď po tom uspeje, je podozrivé vyžiadanie skrytých DP, nie zariadenie: po 3 takých prípadoch po sebe sa už nežiada.
                if (Connectivity.classify(e) != ConnFailure.CLOSED) throw e
                val plain = readPlain(network, d)
                hiddenMisses.merge(d.devId, 1, Int::plus)
                CommandLog.addThrottled(d.devId, "hidden-closed", "zariadenie zavrelo spojenie pri vyžiadaní skrytých hodnôt; bežný dotaz prebehol", 60_000)
                return plain
            }
            val first = texts.firstOrNull().orEmpty()
            if (first.isBlank()) throw badReply(d, "Zariadenie neposlalo žiadne dáta")
            if (LocalDps.parse(first) == null) throw badReply(d, "Neočakávaná odpoveď zariadenia: $first")
            val merged = LocalDps.merge(texts)
            if (hidden.any { merged.containsKey(it.toString()) }) hiddenMisses.remove(d.devId) else hiddenMisses.merge(d.devId, 1, Int::plus)
            return merged
        }
        return readPlain(network, d)
    }

    /** Bežný dotaz na stav (DP_QUERY) bez vyžiadania skrytých DP. */
    private fun readPlain(network: Network, d: Device): Map<String, Any> {
        val text = client(network, d).query()
        if (text.isBlank()) throw badReply(d, "Zariadenie neposlalo žiadne dáta")
        val json = try {
            JSONObject(text)
        } catch (e: Exception) {
            throw badReply(d, unexpected(d, text))
        }
        val dps = json.optJSONObject("dps")
            ?: json.optJSONObject("data")?.optJSONObject("dps")
            ?: throw badReply(d, unexpected(d, text))
        val out = HashMap<String, Any>()
        for (key in dps.keys()) {
            val v = dps.get(key)
            if (v is Boolean || v is Number || v is String) out[key] = v
        }
        return out.toSortedMap(compareBy<String>({ it.toIntOrNull() ?: Int.MAX_VALUE }, { it }))
    }

    /**
     * Chyba pri odpovedi, ktorá nie je stav. Samostatné zariadenie: nesúlad (zlý local key, iná verzia protokolu, alebo je
     * na tej IP iné zariadenie), appka potom skúša nájsť novú IP, kľúč aj verziu sama. Podzariadenie za bránou: len
     * offline, vybité alebo mimo dosahu, to nie je nesúlad.
     */
    private fun badReply(d: Device, message: String): IOException =
        if (d.isSub) IOException(message) else UnexpectedReplyException(message)

    /** Text chyby pri odpovedi bez hodnôt; podzariadenie za bránou býva offline, vybité alebo mimo dosahu. */
    private fun unexpected(d: Device, text: String): String =
        if (d.isSub) "Brána neposlala hodnoty podzariadenia (býva vybité, mimo dosahu alebo offline): ${text.take(160)}"
        else "Neočakávaná odpoveď zariadenia: $text"

    /**
     * Brána: surové odpovede na dotaz na podzariadenia (zoznam online/offline). Na technické info a ladenie;
     * vráti texty odpovedí (môže byť prázdny zoznam, ak brána mlčí).
     */
    fun gatewayInfo(network: Network, d: Device): List<String> = exclusive(d) {
        if (Gateways.route(d).ip.isBlank()) throw NoIpException("Brána nemá nastavenú IP adresu")
        client(network, d).subdevQuery(1500)
    }

    /**
     * Technické info: stav a potom vyžiada všetky DP 1–255 (UPDATEDPS po skupinách). Vráti všetko, čo zariadenie
     * poslalo, aj DP mimo popisu z cloudu.
     */
    fun probeAll(network: Network, d: Device): Map<String, Any> = exclusive(d) {
        if (Gateways.route(d).ip.isBlank()) throw NoIpException()
        val groups = LocalDps.PROBE_GROUPS.map { it.toIntArray() }.toTypedArray()
        LocalDps.merge(client(network, d).queryWithExtra(groups, 1200, false))
    }

    /**
     * Sledovanie zmien: drží spojenie otvorené [durationMs] a každé prijaté hlásenie pošle do [onDps].
     * Výnimky von nepúšťa; [onInfo] dostane stav spojenia.
     */
    fun monitor(network: Network, d: Device, durationMs: Long, cancelled: () -> Boolean, onDps: (Map<String, Any>) -> Unit, onInfo: (String) -> Unit) {
        try {
            if (Gateways.route(d).ip.isBlank()) {
                onInfo("Zariadenie nemá nastavenú IP adresu")
                return
            }
            if (GatewayHub.watch(d, durationMs, cancelled, onDps, onInfo)) return
            val extra = if (d.isSub) IntArray(0) else LightChannels.hiddenDps(d).mapNotNull { it.toIntOrNull() }.toIntArray()
            client(network, d).monitor(extra, durationMs, object : TuyaDevice.MonitorListener {
                override fun onFrame(cmd: Int, retcode: Int, text: String) {
                    runCatching {
                        val dps = LocalDps.parse(text)
                        if (dps != null && dps.isNotEmpty()) onDps(dps) else if (retcode != 0) onInfo("zariadenie vrátilo kód $retcode")
                    }
                }

                override fun onInfo(message: String) {
                    runCatching { onInfo(message) }
                }
            }) { cancelled() }
        } catch (e: Exception) {
            runCatching { onInfo("chyba: " + describe(e)) }
        }
    }

    /** Nastaví jednu alebo viac hodnôt naraz (Boolean, číslo alebo text). */
    fun setValues(network: Network, d: Device, values: Map<String, Any>, src: String = "appka") {
        if (values.isEmpty()) return
        val json = JSONObject()
        for ((k, v) in values) json.put(k, v)
        CommandLog.add(d.devId, "→ $json  [$src]")
        if (GatewayHub.send(d, json.toString())) return
        try {
            exclusive(d) { closeLive(d); client(network, d).setDps(json.toString()) }
        } catch (e: Exception) {
            CommandLog.add(d.devId, "✗ príkaz zlyhal: ${describe(e)}")
            throw e
        }
    }

    /** Trvalé spojenia pre posuvníky (devId → spojenie, čas posledného použitia). Zatvoria sa po 3 s nečinnosti. */
    private class LiveConn(val conn: TuyaDevice.Live, @Volatile var used: Long)

    private val liveConns = ConcurrentHashMap<String, LiveConn>()
    /** Časovač zatvárania nečinných spojení beží len kým je nejaké spojenie otvorené (predtým tikal každú sekundu navždy). */
    private val timerLock = Any()
    private var liveTimer: java.util.Timer? = null

    private fun ensureLiveTimer() = synchronized(timerLock) {
        if (liveTimer != null) return@synchronized
        liveTimer = java.util.Timer("domov-live-close", true).also { t ->
            runCatching {
                t.schedule(object : java.util.TimerTask() {
                    override fun run() {
                        runCatching { closeIdleLive() }
                        stopLiveTimerIfIdle()
                    }
                }, 1000, 1000)
            }
        }
    }

    private fun stopLiveTimerIfIdle() = synchronized(timerLock) {
        if (liveConns.isEmpty()) {
            liveTimer?.cancel()
            liveTimer = null
        }
    }

    private fun closeIdleLive() {
        val now = System.currentTimeMillis()
        liveConns.entries.toList().forEach { (id, c) ->
            if (now - c.used > 3000) {
                val lock = locks.getOrPut(id) { Any() }
                synchronized(lock) {
                    if (liveConns[id] === c && System.currentTimeMillis() - c.used > 3000) {
                        liveConns.remove(id)
                        runCatching { c.conn.close() }
                    }
                }
            }
        }
    }

    /**
     * Príkaz počas ťahania posuvníka: cez trvalé spojenie (pri 3.4/3.5 bez nového vyjednávania kľúča). Pri chybe sa
     * spojenie zavrie a príkaz sa skúsi ešte raz bežným spôsobom. Výnimku vyhodí len vtedy, keď zlyhá aj to.
     */
    fun liveSend(network: Network, d: Device, values: Map<String, Any>) {
        if (values.isEmpty()) return
        if (Gateways.route(d).ip.isBlank()) throw NoIpException()
        val json = JSONObject()
        for ((k, v) in values) json.put(k, v)
        CommandLog.addThrottled(d.devId, "live", "→ $json  [posuvník]", 1000)
        if (d.isSub) {
            if (GatewayHub.send(d, json.toString())) return
            // cez bránu bez trvalého spojenia: každé spojenie je krátke a po jednom (zámok brány)
            exclusive(d) { client(network, d).setDps(json.toString()) }
            return
        }
        val lock = locks.getOrPut(d.devId) { Any() }
        synchronized(lock) {
            try {
                val c = liveConns[d.devId] ?: LiveConn(client(network, d).openLive(), 0L).also { liveConns[d.devId] = it }
                c.conn.set(json.toString())
                c.used = System.currentTimeMillis()
                ensureLiveTimer()
                return
            } catch (e: Exception) {
                liveConns.remove(d.devId)?.let { runCatching { it.conn.close() } }
            }
            client(network, d).setDps(json.toString())
        }
    }

    /** Zavrie trvalé spojenie zariadenia (pred bežným čítaním stavu, aby lacné čipy nemali dve spojenia). */
    fun closeLive(d: Device) {
        liveConns.remove(d.devId)?.let { runCatching { it.conn.close() } }
    }

    /** Dlhší popis chyby pre obrazovku zariadenia. */
    fun describe(t: Throwable): String = when (t) {
        is java.net.SocketTimeoutException ->
            "Zariadenie neodpovedá (je vypnuté, odpojené od WiFi, má inú IP adresu alebo ho drží iná appka)."
        is java.net.ConnectException ->
            if (Connectivity.classify(t) == ConnFailure.REFUSED) "Zariadenie spojenie odmietlo (zrejme ho práve drží iná appka, napr. Tuya)."
            else "Zariadenie nie je dostupné (skontroluj IP adresu a WiFi)."
        is java.net.NoRouteToHostException, is java.net.UnknownHostException -> "Zariadenie nie je dostupné (skontroluj IP adresu a WiFi)."
        is TuyaDevice.DeviceException ->
            "Zariadenie vrátilo chybu (kód ${t.code}). Býva to dočasné, skús znova. " +
                "Ak sa to opakuje, vypni zariadenie zo zásuvky na pár sekúnd."
        is java.io.EOFException -> "Zariadenie zavrelo spojenie. Skús znova."
        is IllegalArgumentException -> t.message ?: "Neplatné nastavenia zariadenia"
        else -> t.message ?: t.javaClass.simpleName
    }

    /** Veľmi krátky popis chyby do dlaždice alebo widgetu. */
    fun shortError(t: Throwable): String = when (t) {
        is java.net.SocketTimeoutException, is java.net.ConnectException -> "Nedostupné"
        else -> "Chyba"
    }
}

/** Naposledy známe hodnoty zariadení, aby widgety vedeli ukázať stav aj bez pripojenia. */
object StateCache {
    fun prefs(context: Context): android.content.SharedPreferences =
        context.getSharedPreferences("domov_cache", Context.MODE_PRIVATE)

    /** Odkiaľ je posledný známy stav (zobrazí sa na dlaždici, keď telefón nie je na WiFi). */
    const val SRC_WIFI = "cez WiFi"
    const val SRC_AUTO_WIFI = "automatika cez WiFi"
    const val SRC_AUTO_CLOUD = "automatika cez cloud"
    const val SRC_MANUAL_WIFI = "ručne cez WiFi"
    const val SRC_MANUAL_CLOUD = "ručne cez cloud"
    const val SRC_PUSH = "hlásenie brány"
    /** 1.69.14: stav prečítaný z Tuya cloudu mimo domácej WiFi (len čítanie, bez príkazu). */
    const val SRC_CLOUD = CloudState.SRC_CLOUD

    /** Bol stav naozaj prečítaný zo zariadenia (nie len predpokladaný po príkaze)? Taký cloud so starším časom neprepíše. */
    fun observed(meta: Meta?): Boolean = meta == null || meta.source == SRC_WIFI || meta.source == SRC_PUSH

    data class Meta(val time: Long, val source: String)

    fun save(context: Context, deviceId: String, values: Map<String, Any>, source: String = SRC_WIFI) {
        val json = JSONObject()
        for ((k, v) in values) json.put(k, v)
        // čas a zdroj v tom istom zápise, aby ich listener (HomeViewModel) videl spolu s hodnotami
        prefs(context).edit()
            .putLong("at_$deviceId", System.currentTimeMillis())
            .putString("src_$deviceId", source)
            .putString("values_$deviceId", json.toString())
            .apply()
    }

    /** Kedy a odkiaľ bol uložený posledný stav (null = zatiaľ nikdy, napr. stav spred verzie 1.17). */
    fun meta(context: Context, deviceId: String): Meta? {
        val p = prefs(context)
        val t = p.getLong("at_$deviceId", 0L)
        if (t <= 0L) return null
        return Meta(t, p.getString("src_$deviceId", null) ?: SRC_WIFI)
    }

    fun load(context: Context, deviceId: String): Map<String, Any>? {
        val raw = prefs(context).getString("values_$deviceId", null) ?: return null
        return try {
            val json = JSONObject(raw)
            val out = HashMap<String, Any>()
            for (key in json.keys()) {
                val v = json.get(key)
                if (v is Boolean || v is Number || v is String) out[key] = v
            }
            out.toSortedMap(compareBy<String>({ it.toIntOrNull() ?: Int.MAX_VALUE }, { it }))
        } catch (e: Exception) {
            null
        }
    }

    fun remove(context: Context, deviceId: String) {
        prefs(context).edit().remove("values_$deviceId").remove("at_$deviceId").remove("src_$deviceId").apply()
    }
}

/**
 * Režimy fritézy, ktoré appka už videla (napr. „Chips“). Zariadenie ich neposiela ako zoznam, takže sa appka
 * naučí každú hodnotu, keď sa raz objaví (aj po prepnutí režimu v Tuya appke).
 */
object ModeMemory {
    private fun prefs(context: Context) =
        context.getSharedPreferences("domov_modes", Context.MODE_PRIVATE)

    fun remember(context: Context, deviceId: String, mode: String) {
        if (mode.isBlank()) return
        val known = list(context, deviceId)
        if (mode in known) return
        prefs(context).edit().putString("modes_$deviceId", JSONArray(known + mode).toString()).apply()
    }

    fun list(context: Context, deviceId: String): List<String> {
        val raw = prefs(context).getString("modes_$deviceId", null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { arr.getString(it) }
        } catch (e: Exception) {
            emptyList()
        }
    }
}

/** Ktoré zariadenie patrí ktorému widgetu na ploche. */
object WidgetPrefs {
    private fun prefs(context: Context) =
        context.getSharedPreferences("domov_widgets", Context.MODE_PRIVATE)

    fun set(context: Context, widgetId: Int, deviceId: String) {
        prefs(context).edit().putString("w_$widgetId", deviceId).apply()
    }

    fun deviceId(context: Context, widgetId: Int): String? =
        prefs(context).getString("w_$widgetId", null)

    /** Widget pre jeden okruh viacnásobného vypínača: DP a názov okruhu (bez nich = hlavný vypínač). */
    fun setChannel(context: Context, widgetId: Int, dp: String?, label: String?) {
        val e = prefs(context).edit()
        if (dp.isNullOrBlank()) e.remove("wdp_$widgetId").remove("wlabel_$widgetId")
        else e.putString("wdp_$widgetId", dp).putString("wlabel_$widgetId", label.orEmpty())
        e.apply()
    }

    fun channelDp(context: Context, widgetId: Int): String? = prefs(context).getString("wdp_$widgetId", null)?.takeIf { it.isNotBlank() }

    fun channelLabel(context: Context, widgetId: Int): String? = prefs(context).getString("wlabel_$widgetId", null)?.takeIf { it.isNotBlank() }

    fun remove(context: Context, widgetId: Int) {
        prefs(context).edit().remove("w_$widgetId").remove("wdp_$widgetId").remove("wlabel_$widgetId").apply()
    }
}
