package sk.domov.ovladanie

import android.content.Context
import android.net.Network
import android.os.Handler
import android.os.Looper
import sk.domov.ovladanie.tuya.TuyaDevice
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.ConcurrentHashMap

/**
 * Trvalé spojenie s Tuya bránou (Zigbee), kým je appka na popredí. Hlásenia podzariadení (niekto zapol vypínač
 * rukou, radar zachytil prítomnosť, stmievač zmenil jas) sa hneď zapíšu do posledného známeho stavu (StateCache),
 * takže ich vidí obrazovka aj widgety. Príkazy a dotazy podzariadení idú tým istým spojením, takže telefón drží
 * u brány najviac jedno spojenie (brána ich zvláda len pár: Smart Life, druhý telefón).
 *
 * Na pozadí sa spojenie po [LINGER_MS] zavrie a appka sa vráti ku krátkym spojeniam (ako doteraz). Ak brána
 * spojenie odmietne alebo spadne, skúša sa znova s rastúcim odstupom (2 s … 60 s) a dovtedy sa používajú krátke
 * spojenia. Dá sa vypnúť pri bráne (Trvalé spojenie s bránou).
 */
@android.annotation.SuppressLint("StaticFieldLeak") // drží len applicationContext (žije ako proces), nie Activity
object GatewayHub {
    private class Entry(val key: String, val link: TuyaDevice.Link)

    private const val LINGER_MS = 20_000L
    private const val READ_TIMEOUT_MS = 3_000L
    /** Ako dlho čakať na potvrdenie príkazu od brány (bežne do 100 ms). */
    private const val ACK_TIMEOUT_MS = 2_000L
    private val links = ConcurrentHashMap<String, Entry>()
    private val handler = Handler(Looper.getMainLooper())
    @android.annotation.SuppressLint("StaticFieldLeak")
    @Volatile private var appCtx: Context? = null
    /** Posledný stav spojenia brány na zobrazenie (devId brány -> text). */
    private val status = ConcurrentHashMap<String, String>()

    /** Sledovanie zmien v Technickom info cez trvalé spojenie ("devId brány|cid" -> poslucháči hodnôt). */
    private val watchers = ConcurrentHashMap<String, java.util.concurrent.CopyOnWriteArrayList<(Map<String, Any>) -> Unit>>()

    private val stopTask = Runnable { closeAll() }
    private val redrawTask = Runnable {
        appCtx?.let { c ->
            runCatching { DomovWidgetProvider.redrawAll(c) }
            runCatching { DnesWidget.redrawAll(c) } // senzory (poplach, otvorené, teplota)
        }
    }

    private fun prefs(c: Context) = c.getSharedPreferences("domov_gateway", Context.MODE_PRIVATE)

    // podzariadenia, ktoré sa ozvali bráne, ale appka ich nepozná (Nastavenia › Miestnosti ich ponúkne ako „neznáme zariadenie“)
    private val seenLock = Any()
    private var seenMap: Map<String, List<SeenCid>>? = null

    private fun loadSeen(c: Context): Map<String, List<SeenCid>> = seenMap ?: SeenCids.parse(prefs(c).getString("seen", null)).also { seenMap = it }

    /** Cid podzariadení brány, ktoré brána hlásila a v appke nie sú (najnovšie prvé). */
    fun seen(c: Context, gatewayDevId: String): List<SeenCid> =
        synchronized(seenLock) { loadSeen(c)[gatewayDevId].orEmpty().sortedByDescending { it.at } }

    /** Zapíše cid a hodnoty videné bránou (z hlásenia alebo zo zoznamu podzariadení). Rovnaké hodnoty sa pri každom hlásení nezapisujú. */
    fun recordSeen(c: Context, gatewayDevId: String, found: Map<String, Map<String, Any>>, now: Long = System.currentTimeMillis()) {
        if (found.isEmpty()) return
        synchronized(seenLock) {
            var map = loadSeen(c)
            var changed = false
            for ((cid, dps) in found) {
                val old = map[gatewayDevId]?.find { it.cid == cid }
                if (old != null && old.dps == Gateways.mergePush(old.dps, dps) && now - old.at < 60_000) continue
                map = SeenCids.record(map, gatewayDevId, cid, dps, now)
                changed = true
            }
            if (!changed) return
            seenMap = map
            prefs(c).edit().putString("seen", SeenCids.toJson(map)).apply()
        }
    }

    fun enabled(c: Context): Boolean = prefs(c).getBoolean("link", true)

    fun setEnabled(c: Context, on: Boolean) {
        prefs(c).edit().putBoolean("link", on).apply()
        if (!on) closeAll()
    }

    /** Appka je na popredí a na WiFi: drží spojenie s každou bránou, ktorá má v appke podzariadenia. Hlavné vlákno. */
    @Synchronized
    fun foreground(context: Context, network: Network, devices: List<Device>, extra: Set<String> = emptySet()) {
        handler.removeCallbacks(stopTask)
        appCtx = context.applicationContext
        if (!enabled(context)) {
            closeAll()
            return
        }
        val targets = Gateways.linkTargets(devices, extra).associateBy { it.devId }
        for (id in links.keys.toList()) if (id !in targets) close(id)
        for (g in targets.values) {
            val key = listOf(g.ip, g.localKey, g.version, network.toString()).joinToString("|")
            if (links[g.devId]?.key == key) continue
            close(g.devId)
            val dev = runCatching {
                TuyaDevice(g.ip, TuyaDevice.DEFAULT_PORT, g.devId, g.localKey, g.version, network.socketFactory, "")
            }.getOrNull() ?: continue
            status[g.devId] = "pripája sa…"
            links[g.devId] = Entry(key, dev.openLink(listener(g.devId)))
        }
    }

    /** Appka odišla na pozadie alebo stratila WiFi: spojenia sa zavrú o chvíľu (krátke prepnutie appky ich nezruší). */
    fun background() {
        handler.removeCallbacks(stopTask)
        handler.postDelayed(stopTask, LINGER_MS)
    }

    @Synchronized
    fun closeAll() {
        handler.removeCallbacks(stopTask)
        for (id in links.keys.toList()) close(id)
    }

    private fun close(gwId: String) {
        links.remove(gwId)?.let { runCatching { it.link.close() } }
        status.remove(gwId)
    }

    /** Otvorené trvalé spojenie brány (pre podzariadenie alebo bránu samotnú), alebo null. */
    fun link(d: Device): TuyaDevice.Link? = links[if (d.isSub) d.gatewayId else d.devId]?.link?.takeIf { it.isUp }

    /** Text stavu spojenia pri bráne, alebo null, ak spojenie nebeží. */
    fun statusText(gw: Device): String? = status[gw.devId]

    /**
     * Stav cez trvalé spojenie: brána = prázdne hodnoty (spojenie žije), podzariadenie = posledný známy stav doplnený
     * o odpoveď. Null = spojenie nie je, použi krátke spojenie. Spiace podzariadenie vyhodí SocketTimeoutException
     * (bez ďalšieho spojenia, ktoré by aj tak neodpovedalo).
     */
    fun read(d: Device): Map<String, Any>? {
        val l = link(d) ?: return null
        if (!d.isSub) return if (Gateways.isGateway(d)) emptyMap() else null
        val text = try {
            l.queryAwait(d.cid, READ_TIMEOUT_MS)
        } catch (e: SocketTimeoutException) {
            throw e
        } catch (e: IOException) {
            return null
        }
        val dps = LocalDps.parse(text) ?: throw IOException("Brána neposlala hodnoty podzariadenia: ${text.take(160)}")
        val old = appCtx?.let { StateCache.load(it, d.id) } ?: emptyMap()
        return Gateways.mergePush(old, dps)
    }

    /**
     * Príkaz cez trvalé spojenie. true = hotovo (brána príkaz potvrdila, alebo ohlásila požadované hodnoty, alebo
     * neodpovedala vôbec: niektoré brány príkazy nepotvrdzujú, vtedy sa správame ako doteraz). false = použi krátke
     * spojenie: spojenie nie je, prerušilo sa počas príkazu, alebo brána príkaz odmietla (krátke spojenie vráti
     * presnú chybu alebo to zvládne, a zlyhanie sa tak dostane k obrazovke aj k hromadnému vypnutiu). Príkazy sú
     * absolútne hodnoty (zapnuté, jas 40 %), takže zopakovanie nič nepokazí.
     */
    fun send(d: Device, dpsJson: String): Boolean {
        if (!d.isSub) return false
        val l = link(d) ?: return false
        return try {
            when (val ack = l.setAwait(d.cid, dpsJson, ACK_TIMEOUT_MS)) {
                null -> {
                    CommandLog.addThrottled(d.devId, "no-ack", "brána príkaz nepotvrdila (spojenie beží, beriem ako odoslané)", 60_000)
                    true
                }
                0 -> true
                else -> {
                    CommandLog.add(d.devId, "brána príkaz odmietla (kód $ack), skúšam krátke spojenie")
                    false
                }
            }
        } catch (e: IOException) {
            CommandLog.addThrottled(d.devId, "ack-io", "príkaz cez trvalé spojenie zlyhal (${e.message}), skúšam krátke spojenie", 5_000)
            false
        }
    }

    /**
     * Sledovanie zmien podzariadenia cez otvorené trvalé spojenie (bez ďalšieho spojenia s bránou). Blokuje
     * [durationMs] alebo kým [cancelled]. false = spojenie nie je otvorené (použi bežné sledovanie).
     */
    fun watch(d: Device, durationMs: Long, cancelled: () -> Boolean, onDps: (Map<String, Any>) -> Unit, onInfo: (String) -> Unit): Boolean {
        if (!d.isSub) return false
        val l = link(d) ?: return false
        val key = d.gatewayId + "|" + d.cid
        val cb: (Map<String, Any>) -> Unit = { runCatching { onDps(it) } }
        watchers.computeIfAbsent(key) { java.util.concurrent.CopyOnWriteArrayList() }.add(cb)
        try {
            onInfo("sledujem cez trvalé spojenie s bránou")
            runCatching { l.query(d.cid) }
            val end = System.currentTimeMillis() + durationMs
            while (!cancelled() && System.currentTimeMillis() < end) Thread.sleep(200)
        } finally {
            watchers[key]?.remove(cb)
        }
        return true
    }

    private fun listener(gwId: String) = object : TuyaDevice.LinkListener {
        override fun onFrame(cid: String, cmd: Int, retcode: Int, text: String) {
            // chybový kód od brány mimo potvrdenia nášho príkazu (napr. dotaz na offline podzariadenie): do denníka
            if (retcode != 0) CommandLog.addThrottled(gwId, "gw-retcode", "← brána vrátila kód $retcode (príkaz $cmd) ${text.take(120)}", 2000)
            val ctx = appCtx ?: return
            val dps = LocalDps.parse(text)?.takeIf { it.isNotEmpty() } ?: return
            val child = Gateways.childOf(gwId, cid)
            if (child == null) {
                // neznáme podzariadenie (napr. čerstvo spárovaný senzor): zapamätať si cid a hodnoty
                if (cid.isNotBlank() && cid != gwId) recordSeen(ctx, gwId, mapOf(cid to dps))
                return
            }
            watchers["$gwId|$cid"]?.forEach { it(dps) }
            val old = StateCache.load(ctx, child.id) ?: emptyMap()
            val merged = Gateways.mergePush(old, dps)
            if (merged == old) return
            StateCache.save(ctx, child.id, merged, StateCache.SRC_PUSH)
            CommandLog.addThrottled(child.devId, "push", "← hlásenie brány: " + dps.entries.joinToString(", ") { "${it.key}=${it.value}" }, 1000)
            handler.removeCallbacks(redrawTask)
            handler.postDelayed(redrawTask, 500)
        }

        override fun onLink(up: Boolean, info: String) {
            status[gwId] = if (up) "pripojené – zmeny chodia hneď" else info
            CommandLog.add(gwId, "trvalé spojenie s bránou: $info")
            if (!up) return
            // po pripojení si vyžiadať stav všetkých podzariadení (odpovede prídu ako hlásenia)
            Thread {
                for (c in Gateways.childrenOf(gwId)) {
                    val l = links[gwId]?.link?.takeIf { it.isUp } ?: break
                    runCatching { l.query(c.cid) }
                    Thread.sleep(250)
                }
            }.apply { isDaemon = true }.start()
        }
    }
}
