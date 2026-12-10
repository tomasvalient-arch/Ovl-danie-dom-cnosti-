package sk.domov.ovladanie

import android.app.Application
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

class HomeViewModel(private val app: Application) : AndroidViewModel(app) {
    private val store = DeviceStore(app)
    private val cm: ConnectivityManager? = app.getSystemService(ConnectivityManager::class.java)
    private var wifiCallbackRegistered = false

    private val _devices = MutableStateFlow(store.load())
    val devices: StateFlow<List<Device>> = _devices

    private val _states = MutableStateFlow<Map<String, DeviceState>>(emptyMap())
    val states: StateFlow<Map<String, DeviceState>> = _states

    /** Posledný známy stav každého zariadenia (aj keď je práve offline) – podľa neho sa triedia skupiny. */
    private val _known = MutableStateFlow(_devices.value.associate { it.id to (StateCache.load(app, it.id) ?: emptyMap()) })
    val known: StateFlow<Map<String, Map<String, Any>>> = _known

    /** Krátka informácia o výsledku (Všetko vypnúť, Príchod) – zobrazí sa dole ako snackbar. */
    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message

    fun clearMessage() {
        _message.value = null
    }

    /** Ukážkový režim pre snímky obrazovky (spustí sa len cez adb, nič neukladá). */
    private val _demo = MutableStateFlow(false)
    val demo: StateFlow<Boolean> = _demo

    /** Zapisuje zoznam do úložiska: nikdy rekurzívne a rovnaký zoznam len raz (v ukážkovom režime nič). */
    private val saver = DeviceSaver { store.save(it) }.also { it.markSaved(_devices.value) }

    private fun saveDevices(list: List<Device>) {
        if (_demo.value) return
        if (!saver.save(list)) {
            _notice.value = if (store.isBroken) "Zoznam zariadení je poškodený a zmeny sa neukladajú – vyrieš to v Nastaveniach › Pozor – zoznam zariadení."
            else "Zariadenia sa nepodarilo uložiť."
        }
    }

    /** true = uložený zoznam zariadení sa nedal prečítať; ukladanie je zablokované, kým sa používateľ nerozhodne. */
    private val _devicesBroken = MutableStateFlow(store.isBroken)
    val devicesBroken: StateFlow<Boolean> = _devicesBroken

    /** Pôvodné dáta poškodeného zoznamu (na poslanie / skopírovanie). */
    fun brokenDevicesRaw(): String? = store.brokenRaw()

    /** Skúsi obnoviť zoznam z odloženej kópie. Zariadenia pridané medzitým (len v pamäti) sa doplnia. Vráti text výsledku. */
    fun rescueDevices(): String {
        val rescued = try {
            store.rescue()
        } catch (e: Exception) {
            return "Obnovenie sa nepodarilo: " + (e.message ?: e.javaClass.simpleName)
        } ?: return "Uložené dáta sa nedajú prečítať ani teraz. Môžeš ich poslať na kontrolu, alebo začať s prázdnym zoznamom."
        _devicesBroken.value = false
        val list = if (_devices.value.isEmpty()) rescued else mergeImported(rescued, _devices.value)
        _devices.value = list
        saver.markSaved(rescued)
        saveDevices(list)
        refreshAll()
        DomovWidgetProvider.redrawAll(app)
        return "Obnovené: ${list.size} ${BackupSummary.plural(list.size, "zariadenie", "zariadenia", "zariadení")}."
    }

    /** Začať odznova: zruší blokovanie (pôvodné dáta ostanú odložené) a uloží aktuálny zoznam v pamäti. */
    fun discardBrokenDevices() {
        store.discardBroken()
        _devicesBroken.value = false
        saver.markSaved(emptyList())
        saveDevices(_devices.value)
    }

    /** Chyba v pozadí (sieť, cloud, nečakané dáta) nesmie zhodiť appku – zobrazí sa ako upozornenie. */
    private val safe = CoroutineExceptionHandler { _, e ->
        android.util.Log.w("Domov", "chyba v pozadí", e)
        _notice.value = "Niečo sa nepodarilo: " + (e.message ?: e.javaClass.simpleName)
    }

    /** Krátka správa o neúspešnom príkaze, ktorú UI ukáže ako upozornenie (null = žiadna). */
    private val _notice = MutableStateFlow<String?>(null)
    val notice: StateFlow<String?> = _notice

    init {
        if (store.isBroken) _notice.value = "Zoznam zariadení sa nepodarilo načítať – pozri Nastavenia › Pozor – zoznam zariadení."
    }

    fun dismissNotice() {
        _notice.value = null
    }

    /** Aktuálna WiFi sieť, alebo null ak telefón nie je pripojený na WiFi. */
    private val _wifi = MutableStateFlow<Network?>(null)
    val wifi: StateFlow<Network?> = _wifi

    private val wifiCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            val first = _wifi.value == null
            _wifi.value = network
            if (first) refreshAll()
        }

        override fun onLost(network: Network) {
            if (_wifi.value == network) _wifi.value = null
        }
    }

    init {
        // kým je appka otvorená a služba Príchod a odchod nebeží: fritézy obnovovať podľa stavu varenia
        // (počas varenia každých 20 s, pred koncom častejšie, inak 90 s), aby notifikácie sedeli
        viewModelScope.launch(Dispatchers.IO + LogOnError) {
            delay(10_000)
            while (true) {
                var next = 90_000L
                try {
                    if (!_demo.value && !PresenceService.isRunning && _wifi.value != null) {
                        val now = System.currentTimeMillis()
                        for (d in _devices.value) {
                            val v = _known.value[d.id] ?: continue
                            if (Fryer.detect(v) == null) continue
                            withContext(Dispatchers.Main) { refresh(d, quiet = true) }
                            next = minOf(next, FryerWatch.nextPollMs(FryerStore.watch(app, d.id), now, true))
                        }
                    }
                } catch (e: Exception) {
                    next = 60_000L
                }
                delay(next.coerceIn(5_000L, 90_000L))
            }
        }
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .build()
        // Callback na hlavnom vlákne: spustí sa až po dokončení konštruktora (inak by mohol siahnuť na ešte
        // nevytvorené polia, napr. zoznam práve obnovovaných zariadení) a nebije sa s UI.
        // Android môže registráciu odmietnuť (napr. TooManyRequestsException) – appka sa potom len správa ako bez WiFi, nespadne.
        wifiCallbackRegistered = runCatching {
            cm?.registerNetworkCallback(request, wifiCallback, android.os.Handler(android.os.Looper.getMainLooper()))
        }.isSuccess && cm != null
    }

    /**
     * Stav zapísaný mimo obrazovky (automatika príchod/odchod, poistka, fritéza, test odchodu) sa hneď premietne
     * do appky. Predtým appka ukazovala starý stav: po odchode cez cloud zapnuté, po príchode vypnuté (o krok pozadu).
     */
    private val cacheListener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { prefs, key ->
        if (ownCacheWrite) return@OnSharedPreferenceChangeListener
        val id = key?.removePrefix("values_")?.takeIf { key.startsWith("values_") } ?: return@OnSharedPreferenceChangeListener
        if (_demo.value || _devices.value.none { it.id == id }) return@OnSharedPreferenceChangeListener
        if (dragGuard.active(id) || liveThrottles[id]?.busy == true) return@OnSharedPreferenceChangeListener
        val values = StateCache.load(app, id) ?: return@OnSharedPreferenceChangeListener
        if (_known.value[id] == values && (_states.value[id] as? DeviceState.Online)?.values == values) return@OnSharedPreferenceChangeListener
        _known.value = _known.value + (id to values)
        // aj keď je zariadenie offline / telefón bez WiFi: ukázať posledný známy stav z automatiky
        setState(id, DeviceState.Online(values))
    }
    /** Zápis do cache z tejto obrazovky (apply) – listener ho nemá spracovať druhýkrát. Volá sa na hlavnom vlákne. */
    private var ownCacheWrite = false
    private val cachePrefs = StateCache.prefs(app)

    init {
        cachePrefs.registerOnSharedPreferenceChangeListener(cacheListener)
    }

    /** Appka je na popredí (MainActivity onResume / onPause): len vtedy drží trvalé spojenie s bránami. */
    private val _foreground = MutableStateFlow(false)
    fun setForeground(on: Boolean) {
        _foreground.value = on
        // po návrate do appky sa pauzy pred ďalším pokusom o offline zariadenia začnú odznova (hneď po 4 s)
        if (on) {
            failures.clear()
            retryAt.clear()
        }
    }

    /** Offline zariadenia (od 1.84.1): koľkokrát po sebe zlyhali a kedy ich skúsiť znova (RetryPlan). */
    private val failures = java.util.concurrent.ConcurrentHashMap<String, Int>()
    private val retryAt = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /** Druh posledného lokálneho zlyhania zariadenia (samoopravy ho potrebujú aj vtedy, keď zariadenie ide cez cloud a jeho stav je „online“). */
    private val lastFailKind = java.util.concurrent.ConcurrentHashMap<String, ConnFailure>()

    private fun noteFailure(id: String, kind: ConnFailure? = null) {
        val n = (failures[id] ?: 0) + 1
        failures[id] = n
        retryAt[id] = System.currentTimeMillis() + RetryPlan.delayMs(n)
        if (kind != null) lastFailKind[id] = kind
    }

    private fun noteSuccess(id: String) {
        failures.remove(id)
        retryAt.remove(id)
        lastFailKind.remove(id)
    }

    private fun failKind(id: String): ConnFailure? = (_states.value[id] as? DeviceState.Error)?.kind ?: lastFailKind[id]

    // ---- záloha cez Tuya cloud (1.84.3), pozri CloudFallback.kt

    private val fbPrefs = app.getSharedPreferences("domov_cloud_fallback", android.content.Context.MODE_PRIVATE)
    private val _cloudFallback = MutableStateFlow(fbPrefs.getBoolean("enabled", true))

    /** Záloha cez Tuya cloud zapnutá? (Nastavenia › Tuya cloud; predvolene áno, použije sa len s nastaveným cloudom.) */
    val cloudFallback: StateFlow<Boolean> = _cloudFallback

    /** Zariadenia (id), ktoré sa práve zobrazujú a ovládajú cez cloud, lebo lokálne spojenie nejde. */
    private val _viaCloud = MutableStateFlow<Set<String>>(emptySet())
    val viaCloud: StateFlow<Set<String>> = _viaCloud

    /** Kedy sa naposledy čítalo z cloudu pre zariadenie a či to uspelo (šetrenie volaní). */
    private val fbReadAt = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val fbReadOk = java.util.concurrent.ConcurrentHashMap<String, Boolean>()

    /** Kódy vlastností z cloudu (devId -> DP -> kód); príkaz cez cloud ich použije, keď zariadenie nemá popis hodnôt. */
    private val fbCodes = java.util.concurrent.ConcurrentHashMap<String, Map<String, String>>()

    /** Posledný stav zariadenia zobrazený cez cloud (po neúspešnom príkaze sa UI vráti k nemu). */
    private val fbLast = java.util.concurrent.ConcurrentHashMap<String, Map<String, Any>>()

    init {
        // Offline zariadenie sa kým je appka otvorená na WiFi samo skúša znova (po 4, 8, 15, 30 a potom každých 60 s).
        // Dôvod: lacné Tuya čipy (LED pásy) zvládnu jedno lokálne spojenie naraz a práve ho môže držať Tuya appka; predtým
        // sa zariadenie, ktoré raz zlyhalo, obnovilo až pri ďalšom otvorení appky alebo potiahnutí obrazovky.
        viewModelScope.launch(Dispatchers.Default + LogOnError) {
            while (true) {
                delay(2_000)
                try {
                    val now = System.currentTimeMillis()
                    val onWifi = _wifi.value != null && !_demo.value
                    val due = _devices.value.filter { d ->
                        RetryPlan.due(_states.value[d.id] is DeviceState.Error || d.id in _viaCloud.value, d.isSub, retryAt[d.id], now, _foreground.value, onWifi)
                    }
                    if (due.isNotEmpty()) withContext(Dispatchers.Main) { due.forEach { refresh(it, quiet = true) } }
                } catch (e: Exception) {
                    // chyba pri jednom kole slučku nikdy nezastaví
                }
            }
        }
    }

    /** Brány miestností (1.76.0, od 1.77.0 Rooms.gateways): trvalé spojenie sa drží aj s bránou bez podzariadení v appke, aby sa dalo zistiť, čo hlási. */
    private val _roomGateways = MutableStateFlow(Rooms.gateways(GwSceneStore.rooms(app), _devices.value))

    init {
        // trvalé spojenie s Zigbee bránou: len na popredí, na WiFi a mimo ukážky; inak sa o chvíľu zavrie
        viewModelScope.launch {
            kotlinx.coroutines.flow.combine(_foreground, _wifi, _demo, _devices, _roomGateways) { fg, net, demo, list, extra ->
                if (fg && net != null && !demo) Triple(net, list, extra) else null
            }.collect { target ->
                runCatching {
                    if (target != null) GatewayHub.foreground(app, target.first, target.second, target.third) else GatewayHub.background()
                }
            }
        }
    }

    /** Trvalé spojenie s bránami (pri bráne sa dá vypnúť). */
    fun setGatewayLink(on: Boolean) {
        GatewayHub.setEnabled(app, on)
        if (on && _foreground.value) _wifi.value?.let { n -> if (!_demo.value) GatewayHub.foreground(app, n, _devices.value, _roomGateways.value) }
    }

    override fun onCleared() {
        GatewayHub.background()
        cachePrefs.unregisterOnSharedPreferenceChangeListener(cacheListener)
        if (wifiCallbackRegistered) runCatching { cm?.unregisterNetworkCallback(wifiCallback) }
        weather.close()
    }

    // ------------------------------------------------------------ zoznam zariadení

    /** Uloží nové alebo upravené zariadenie. [reload] = hneď znova načítať jeho stav. */
    fun addOrUpdate(device: Device, reload: Boolean = true) {
        _devices.value = DeviceList.upsert(_devices.value, device)
        saveDevices(_devices.value)
        DomovWidgetProvider.redrawAll(app)
        if (reload) refresh(device)
    }

    fun importDevices(imported: List<Device>) {
        val list = mergeImported(_devices.value, imported)
        _devices.value = list
        saveDevices(list)
        refreshAll()
    }

    fun remove(device: Device) {
        _devices.value = _devices.value.filterNot { it.id == device.id }
        _states.value = _states.value - device.id
        saveDevices(_devices.value)
        StateCache.remove(app, device.id)
        DomovWidgetProvider.redrawAll(app)
    }

    // ------------------------------------------------------------ komunikácia

    fun refreshAll() {
        _devices.value.forEach { refresh(it) }
        // 1.69.14: mimo domácej WiFi (a s nastaveným cloudom) aspoň prečítať stav z cloudu
        if (_wifi.value == null) refreshFromCloud()
    }

    private var cloudReadAt = 0L
    private var cloudReading = false

    /**
     * Mimo domácej WiFi obnoví dlaždice z Tuya cloudu – len čítanie (shadow), žiadny príkaz zariadeniam. Výsledok sa
     * uloží ako posledný známy stav so zdrojom „z cloudu“ (dlaždica: „Z cloudu: zapnuté · 7:12“). Novší miestny zápis
     * neprepíše (CloudState.merge). Bez cloudu alebo pri chybe ostane posledný známy stav s popisom „Naposledy“.
     */
    fun refreshFromCloud(force: Boolean = false) {
        if (_demo.value) return
        val cfg = _cloud.value?.takeIf { it.isComplete }
        if (!CloudState.shouldRefresh(_wifi.value != null, cfg != null, cloudReading, cloudReadAt, System.currentTimeMillis(), force)) return
        val list = _devices.value.filter { it.devId.isNotBlank() }
        if (cfg == null || list.isEmpty()) return
        cloudReading = true
        cloudReadAt = System.currentTimeMillis()
        viewModelScope.launch(safe) {
            try {
                // po otvorení appky ohlási Android domácu WiFi o chvíľu – vtedy sa číta lokálne, cloud netreba
                if (!force) delay(2_500)
                val client = TuyaCloudClient(cfg)
                var saved = 0
                for (d in list) {
                    if (_wifi.value != null || _demo.value) break
                    val started = System.currentTimeMillis()
                    val props = withContext(Dispatchers.IO) { runCatching { client.shadow(d.devId) }.getOrNull() } ?: continue
                    if (_wifi.value != null) break
                    if (dragGuard.active(d.id)) continue
                    val meta = StateCache.meta(app, d.id)
                    val merged = CloudState.merge(StateCache.load(app, d.id), meta?.time ?: 0L, StateCache.observed(meta), props, started) ?: continue
                    _known.value = _known.value + (d.id to merged)
                    ownCacheWrite = true
                    try { StateCache.save(app, d.id, merged, StateCache.SRC_CLOUD) } finally { ownCacheWrite = false }
                    setState(d.id, DeviceState.Online(merged))
                    saved++
                }
                if (saved > 0) DomovWidgetProvider.redrawAll(app)
            } finally {
                cloudReading = false
            }
        }
    }

    // ------------------------------------------------------------ skupiny a scény

    /** Posledné známe hodnoty zariadenia (aktuálny stav, inak uložený). */
    fun valuesOf(d: Device): Map<String, Any> =
        (_states.value[d.id] as? DeviceState.Online)?.values ?: _known.value[d.id] ?: emptyMap()

    /** Posunie zariadenie v jeho skupine (-1 dopredu, +1 dozadu). */
    fun moveDevice(id: String, delta: Int) {
        val list = Groups.move(_devices.value, id, delta, ::valuesOf)
        if (list == _devices.value) return
        _devices.value = list
        saveDevices(list)
    }

    /** Presunie zariadenie do skupiny ("" = automatická podľa typu). */
    fun setGroup(id: String, group: String) {
        val list = Groups.setGroup(_devices.value, id, group)
        _devices.value = list
        saveDevices(list)
        reconcileRooms() // skupina s názvom miestnosti = člen miestnosti (od 1.77.0 aj vo viacerých)
    }

    /**
     * Všetko vypnúť: na WiFi lokálne (rovnaký výber ako pri odchode), bez WiFi cez Tuya cloud, ak je nastavený.
     */
    fun allOff() {
        if (_wifi.value == null && !_demo.value) {
            viewModelScope.launch(safe) { _message.value = PresenceActions.depart(app, manual = true, prefix = "Všetko vypnúť (cez cloud)") }
            return
        }
        runPlan("Všetko vypnúť") { devices, values, fresh -> AllOff.allOffSteps(PresenceStore.config(app), devices, values, fresh) }
    }

    /** Príchod ručne: zapne zariadenia vybrané pre príchod (bez ohľadu na zotmenie). */
    fun arriveNow() {
        if (_demo.value) {
            _message.value = "Príchod – zaplo sa 2 svetlá."
            return
        }
        viewModelScope.launch(safe) { _message.value = PresenceActions.arrive(app, _wifi.value, manual = true, prefix = "Príchod") }
    }

    /**
     * Hromadná akcia (Všetko vypnúť) podľa bezpečných pravidiel SafeOff: rizikové zariadenia (fritéza, ohrievač,
     * neznáme) sa pred akciou čerstvo prečítajú; bez čerstvého stavu sa preskočia. Po odoslaní sa ich stav overí a ak
     * sa niečo zaplo (fritéza varí), hneď sa pošle Stop a zobrazí varovanie.
     */
    private fun runPlan(
        title: String,
        build: (List<Device>, (Device) -> Map<String, Any>, (Device) -> Boolean) -> List<OffStep>,
    ) {
        val network = if (_demo.value) null else _wifi.value
        if (network == null && !_demo.value) {
            _message.value = "$title – nie si na WiFi, ovládanie funguje len v domácej sieti."
            return
        }
        viewModelScope.launch(safe) {
            val devices = _devices.value
            val values = HashMap<String, Map<String, Any>>()
            val fresh = HashSet<String>()
            for (d in devices) {
                val cur = (_states.value[d.id] as? DeviceState.Online)?.values
                val known = cur ?: valuesOf(d)
                // rizikové zariadenia vždy čerstvo zo zariadenia; ostatné z obrazovky (ak chýba, opýtať sa)
                val mustRead = network != null && (SafeOff.risky(d, known) || cur == null)
                if (mustRead) {
                    val read = withContext(Dispatchers.IO) { runCatching { DeviceClient.readState(network!!, d) }.getOrNull() }
                    if (read != null) {
                        values[d.id] = read
                        fresh += d.id
                        continue
                    }
                }
                values[d.id] = known
                if (_demo.value && cur != null) fresh += d.id
            }
            val steps = build(devices, { values[it.id] ?: emptyMap() }, { it.id in fresh })
            val sends = steps.filterIsInstance<OffStep.Send>()
            val skippedText = SafeOff.skippedText(steps)
            if (sends.isEmpty()) {
                _message.value = "$title – nie je čo vypnúť ani stlmiť" + (skippedText?.let { "; $it" } ?: "") + "."
                if (!_demo.value && skippedText != null) PresenceStore.log(app, _message.value ?: "")
                return@launch
            }
            val ok = mutableListOf<String>()
            val failed = mutableListOf<String>()
            for (step in sends) {
                val d = step.device
                val cmd = step.cmd
                if (network == null) {
                    setState(d.id, DeviceState.Online((values[d.id] ?: emptyMap()) + cmd)); ok += d.name; continue
                }
                val sent = withContext(Dispatchers.IO) { runCatching { DeviceClient.setValues(network, d, cmd, "hromadná akcia") } }
                if (sent.isSuccess) {
                    ok += d.name
                    apply(d, Result.success((values[d.id] ?: emptyMap()) + cmd))
                } else {
                    failed += "${d.name} (${DeviceClient.shortError(sent.exceptionOrNull() ?: Exception()).lowercase()})"
                }
            }
            // overenie rizikových zariadení (aj tých, ktorým sme nič neposlali)
            val warnings = mutableListOf<String>()
            if (network != null) {
                val toCheck = steps.filter { it !is OffStep.Skip && SafeOff.risky(it.device, values[it.device.id] ?: emptyMap()) && it.device.id in fresh }
                if (toCheck.isNotEmpty()) {
                    delay(1500)
                    for (step in toCheck) {
                        val d = step.device
                        val after = withContext(Dispatchers.IO) { runCatching { DeviceClient.readState(network, d) }.getOrNull() } ?: continue
                        val sentCmd = (step as? OffStep.Send)?.cmd ?: emptyMap()
                        val rescue = SafeOff.verify(d, sentCmd, values[d.id] ?: emptyMap(), after)
                        if (rescue == null) {
                            apply(d, Result.success(after))
                            continue
                        }
                        val r = withContext(Dispatchers.IO) { runCatching { DeviceClient.setValues(network, d, rescue.cmd, "náprava po akcii") } }
                        warnings += if (r.isSuccess) rescue.warning else "${d.name}: zariadenie je zapnuté a nepodarilo sa ho zastaviť – vypni ho ručne!"
                        refresh(d, quiet = true)
                    }
                }
            }
            val msg = buildString {
                append(title)
                if (ok.isNotEmpty()) append(" – hotovo: ").append(ok.joinToString())
                if (failed.isNotEmpty()) append(if (ok.isEmpty()) " – nepodarilo sa: " else ". Nepodarilo sa: ").append(failed.joinToString())
                skippedText?.let { append(". ").append(it.replaceFirstChar { c -> c.uppercase() }) }
                append('.')
                warnings.forEach { append(" POZOR: ").append(it) }
            }
            if (!_demo.value) PresenceStore.log(app, msg)
            _message.value = msg
            if (network != null) {
                delay(800)
                sends.forEach { refresh(it.device, quiet = true) }
            }
        }
    }

    /** Ukážkové zariadenia a stavy (len v pamäti) – na snímky obrazovky cez `adb shell am start … --ez demo true`. */
    fun startDemo() {
        val (devices, values) = DemoData.build()
        _demo.value = true
        _devices.value = devices
        _known.value = values
        _states.value = devices.associate { d -> d.id to (values[d.id]?.let { DeviceState.Online(it) } ?: DeviceState.Error("Zariadenie neodpovedá (časový limit).")) }
        DemoData.seedPower(devices)
        heat.startDemo()
    }

    /** Zariadenia, ktorých stav sa práve načítava (aby sa dotazy nehromadili). */
    private val refreshing = HashSet<String>()

    /**
     * Načíta stav zariadenia. [quiet] = pravidelné obnovovanie na pozadí: ak zlyhá a zariadenie bolo
     * dovtedy v poriadku, obrazovka sa nemení (nezmizne ovládanie uprostred ťahania posuvníka).
     */
    fun refresh(device: Device, quiet: Boolean = false) {
        if (_demo.value) return
        // počas ťahania posuvníka a chvíľu po ňom sa pravidelne neobnovuje (staré hlásenie by posuvník vrátilo späť)
        if (quiet && (dragGuard.active(device.id) || liveThrottles[device.id]?.busy == true)) return
        val network = _wifi.value ?: return // bez WiFi nemá zmysel pripájať sa
        if (!refreshing.add(device.id)) return
        viewModelScope.launch(safe) {
            try {
                readAndApply(device, network, quiet)
            } finally {
                refreshing.remove(device.id)
            }
        }
    }

    /**
     * Prečíta stav lokálne a premietne ho do appky. Keď lokálne spojenie zlyhá a je zapnutá záloha cez Tuya cloud (CloudFallback),
     * zariadenie sa zobrazí so stavom z cloudu („cez cloud“), kým sa lokálne spojenie neobnoví; samoopravy a hľadanie novej IP
     * bežia ďalej. Zariadenie, ktoré Tuya hlási offline, ostane offline.
     */
    private suspend fun readAndApply(device: Device, network: Network, quiet: Boolean) {
        val result = withContext(Dispatchers.IO) { runCatching { DeviceClient.readState(network, device) } }
        val failure = result.exceptionOrNull()
        val inCloud = device.id in _viaCloud.value
        // pravidelné obnovovanie na pozadí: ojedinelé zlyhanie zariadenia, ktoré bolo lokálne v poriadku, sa ignoruje
        val wasLocalOnline = _states.value[device.id] is DeviceState.Online && !inCloud
        if (quiet && failure != null && wasLocalOnline) return
        if (failure != null && CloudFallback.applicable(Connectivity.classify(failure))) {
            when (val fb = cloudFallbackRead(device, force = !quiet)) {
                is FbRead.Values -> {
                    onLocalFailure(device, failure)
                    applyCloud(device, fb.values)
                    return
                }
                FbRead.Throttled -> {
                    if (inCloud) {
                        // cloud sa práve pýtal: ostáva posledný stav z cloudu, lokálne sa skúša ďalej;
                        // po (neúspešnom) príkaze sa vráti posledný potvrdený stav, nie zobrazená „nádej“
                        onLocalFailure(device, failure)
                        if (!quiet) fbLast[device.id]?.let { applyCloud(device, it) }
                        return
                    }
                }
                is FbRead.None -> {}
            }
        }
        // lokálne zlyhalo a cloud nepomohol (alebo nie je zapnutý): už sa nezobrazuje „cez cloud“
        if (failure != null && inCloud) _viaCloud.value = _viaCloud.value - device.id
        apply(device, result)
    }

    /** Nastaví jednu hodnotu (Boolean, číslo alebo text) a potom znova načíta stav zariadenia. */
    fun setValue(device: Device, dp: String, value: Any) = setValues(device, mapOf(dp to value))

    /**
     * Nastaví viac hodnôt naraz (napr. režim aj farbu svetla) a potom znova načíta stav zariadenia.
     * Ak príkaz zlyhá, zariadenie zostane zobrazené s jeho skutočným stavom a ukáže sa upozornenie.
     */
    fun setValues(device: Device, values: Map<String, Any>) {
        if (values.isEmpty()) return
        if (_demo.value) {
            val cur = (_states.value[device.id] as? DeviceState.Online)?.values ?: emptyMap()
            setState(device.id, DeviceState.Online(cur + values))
            return
        }
        val network = _wifi.value ?: return
        // koniec ťahania posuvníka: konečná hodnota ide cez ten istý obmedzovač (vždy po poslednej priebežnej)
        val throttle = liveThrottles[device.id]
        if (throttle != null && (throttle.busy || System.currentTimeMillis() - throttle.lastActivity < 3000)) {
            finishLive(device, network, throttle, values)
            return
        }
        val current = (_states.value[device.id] as? DeviceState.Online)?.values ?: emptyMap()
        // pomalé zariadenie (BW-CLT1 ~1 s na príkaz) po 400 ms ešte hlási starý stav; krátko ho nenecháme prepísať to, čo sme poslali
        // (inak by sa vypnuté hlavné svetlo v appke znova ukázalo ako zapnuté a ďalší príkaz by ho naozaj zapol)
        dragGuard.release(device.id, values)
        apply(device, Result.success(current + values), optimistic = true) // okamžitá odozva v UI
        viewModelScope.launch(safe) {
            // zariadenie, ktoré sa už zobrazuje cez cloud: príkaz ide rovno cez cloud (lokálne by zlyhal až po ~1 s); ak zlyhá aj cloud, skúsi sa lokálne
            var cloudErr: Throwable? = null
            if (device.id in _viaCloud.value && cloudFallbackEligible(device)) {
                val c = withContext(Dispatchers.IO) { runCatching { sendViaCloud(device, values) } }
                if (c.isSuccess) {
                    applyCloud(device, valuesOf(device) + values)
                    return@launch
                }
                cloudErr = c.exceptionOrNull()
            }
            val sent = withContext(Dispatchers.IO) {
                runCatching { DeviceClient.setValues(network, device, values) }
            }
            val err = sent.exceptionOrNull()
            if (err != null) {
                if (cloudErr != null) {
                    _notice.value = "Príkaz sa nepodaril. " + CloudFallback.failureText(DeviceClient.describe(err), CloudParse.describe(cloudErr))
                } else if (commandAfterLocalFailure(device, values, err)) {
                    return@launch
                }
            }
            delay(400) // zariadenie potrebuje chvíľu, kým zmenu premietne do stavu
            readAndApply(device, network, quiet = false)
        }
    }

    // ------------------------------------------------------------ plynulé posuvníky

    private val liveThrottles = java.util.concurrent.ConcurrentHashMap<String, LiveThrottle<Map<String, Any>>>()
    private val dragGuard = DragGuard()

    private fun throttleFor(device: Device, network: android.net.Network): LiveThrottle<Map<String, Any>> =
        liveThrottles.getOrPut(device.id) {
            LiveThrottle(merge = { old, new -> old + new }) { cmd ->
                // vždy aktuálne nastavenia zariadenia (IP sa mohla zmeniť)
                val d = _devices.value.find { it.id == device.id } ?: device
                DeviceClient.liveSend(_wifi.value ?: network, d, cmd)
            }
        }

    /**
     * Priebežná hodnota počas ťahania posuvníka (jas, teplota, farba, číselná hodnota). Pošle sa najviac raz za
     * ~130 ms a stále len najnovšia. Mimo domácej WiFi (cloud) sa nič neposiela – len konečná hodnota po pustení.
     */
    fun liveValues(device: Device, values: Map<String, Any>) {
        if (values.isEmpty()) return
        runCatching {
            val cur = (_states.value[device.id] as? DeviceState.Online)?.values
            if (_demo.value) {
                setState(device.id, DeviceState.Online((cur ?: emptyMap()) + values))
                return
            }
            val network = _wifi.value ?: return
            if (cur == null) return
            dragGuard.drag(device.id, values)
            setState(device.id, DeviceState.Online(cur + values)) // obrazovka hneď ukazuje novú hodnotu
            // cez cloud sa priebežné hodnoty neposielajú (limity volaní, ~1 s na príkaz); ide len konečná hodnota po pustení
            if (device.id !in _viaCloud.value) throttleFor(device, network).offer(values)
        }
    }

    private fun finishLive(device: Device, network: android.net.Network, throttle: LiveThrottle<Map<String, Any>>, values: Map<String, Any>) {
        dragGuard.release(device.id, values)
        val current = (_states.value[device.id] as? DeviceState.Online)?.values ?: emptyMap()
        apply(device, Result.success(current + values), optimistic = true)
        throttle.finish(values) { err ->
            viewModelScope.launch(safe) {
                if (err != null && commandAfterLocalFailure(device, values, err)) return@launch
                delay(400)
                if (throttle.busy) return@launch // medzitým začalo ďalšie ťahanie
                readAndApply(device, network, quiet = false)
            }
        }
    }

    // ------------------------------------------------------------ technické info

    /** Vyžiada zo zariadenia všetky DP (1–255) a pridá ich do stavu. Vráti výsledok alebo chybu po slovensky. */
    suspend fun techProbe(device: Device): Result<Map<String, Any>> {
        if (_demo.value) {
            val cur = (_states.value[device.id] as? DeviceState.Online)?.values ?: emptyMap()
            return Result.success(cur)
        }
        val network = _wifi.value ?: return Result.failure(java.io.IOException("Telefón nie je na WiFi"))
        val res = withContext(Dispatchers.IO) { runCatching { DeviceClient.probeAll(network, device) } }
        res.onSuccess { all ->
            val cur = (_states.value[device.id] as? DeviceState.Online)?.values ?: emptyMap()
            if (all.isNotEmpty()) setState(device.id, DeviceState.Online((cur + all).toSortedMap(compareBy<String>({ it.toIntOrNull() ?: Int.MAX_VALUE }, { it }))))
        }
        return res.recoverCatching { throw java.io.IOException(DeviceClient.describe(it)) }
    }

    /** Brána: surové odpovede na dotaz na podzariadenia (diagnostika). Chyba po slovensky. */
    suspend fun gatewayInfo(device: Device): Result<List<String>> {
        if (_demo.value) return Result.success(emptyList())
        val network = _wifi.value ?: return Result.failure(java.io.IOException("Telefón nie je na WiFi"))
        val res = withContext(Dispatchers.IO) { runCatching { DeviceClient.gatewayInfo(network, device) } }
        // cid podzariadení, ktoré brána spomenie (aj tie, čo appka nepozná), si zapamätá – ponúknu sa v Miestnostiach
        res.onSuccess { list -> runCatching { GatewayHub.recordSeen(app, device.devId, SeenCids.fromTexts(list)) } }
        return res.map { list -> list.map { TechInfo.redact(it, device) } }
            .recoverCatching { throw java.io.IOException(DeviceClient.describe(it)) }
    }

    /**
     * Jedna požiadavka na Tuya cloud (Scény, Diagnostika, Pridať zariadenie) s rovnakým klientom (podpis, token).
     * Vyhodí IllegalStateException, ak cloud nie je nastavený, inak chybu z [block] (CloudException s kódom Tuya).
     */
    suspend fun <T> cloudCall(block: (TuyaCloudClient) -> T): T {
        val config = _cloud.value ?: throw IllegalStateException("Tuya cloud nie je nastavený")
        return withContext(Dispatchers.IO) {
            val client = cloudClient ?: TuyaCloudClient(config).also { cloudClient = it }
            block(client)
        }
    }

    /** Model vecí a posledné hodnoty z Tuya cloudu; null = cloud nie je nastavený. */
    suspend fun techCloud(device: Device): CloudTech? {
        val config = _cloud.value ?: return null
        return withContext(Dispatchers.IO) {
            val client = cloudClient ?: TuyaCloudClient(config).also { cloudClient = it }
            val model = runCatching { client.thingModel(device.devId) }
            val shadow = runCatching { client.shadow(device.devId) }
            CloudTech(
                props = model.getOrDefault(emptyList()),
                shadow = shadow.getOrDefault(emptyList()),
                modelError = model.exceptionOrNull()?.let { CloudParse.describe(it) },
                shadowError = shadow.exceptionOrNull()?.let { CloudParse.describe(it) },
            )
        }
    }

    /**
     * Sledovanie zmien: [seconds] drží spojenie so zariadením a každú zmenu pošle do [onLine] (riadok so
     * zmenenými DP). Zmeny sa premietnu aj do stavu na obrazovke. Skončí aj pri zrušení korutiny.
     */
    suspend fun techMonitor(device: Device, seconds: Int, onLine: (String) -> Unit) {
        val network = _wifi.value
        if (network == null || _demo.value) {
            onLine(if (_demo.value) "ukážkový režim – sledovanie nie je k dispozícii" else "telefón nie je na WiFi")
            return
        }
        val fmt = java.text.SimpleDateFormat("HH:mm:ss.SSS", java.util.Locale.ROOT)
        val job = kotlin.coroutines.coroutineContext[kotlinx.coroutines.Job]
        withContext(Dispatchers.IO) {
            DeviceClient.monitor(
                network, device, seconds * 1000L,
                cancelled = { job?.isActive == false },
                onDps = { dps ->
                    val line = LocalDps.logLine(fmt.format(java.util.Date()), dps, device.schema)
                    viewModelScope.launch(safe) {
                        onLine(line)
                        val cur = (_states.value[device.id] as? DeviceState.Online)?.values
                        if (cur != null) setState(device.id, DeviceState.Online(cur + dps))
                    }
                },
                onInfo = { msg ->
                    val line = fmt.format(java.util.Date()) + "  (" + msg + ")"
                    viewModelScope.launch(safe) { onLine(line) }
                },
            )
        }
    }

    // ------------------------------------------------------------ hľadanie zariadení v sieti

    /** Stav hľadania zariadení v sieti (menu ⋮ → Hľadať zariadenia v sieti). */
    data class ScanState(
        val running: Boolean = false,
        val found: List<FoundDevice> = emptyList(),
        /** devId zariadení, ktorým appka pri hľadaní sama opravila IP adresu. */
        val ipUpdated: Set<String> = emptySet(),
        val error: String? = null,
    )

    private val _scan = MutableStateFlow(ScanState())
    val scan: StateFlow<ScanState> = _scan

    /** Naraz môže počúvať len jedno hľadanie (porty 6666/6667 sa nedajú otvoriť dvakrát). */
    private val scanMutex = Mutex()
    private var lastAutoScan = 0L

    /** Ručné hľadanie: počúva 12 sekúnd a nájdené zariadenia ukazuje priebežne. */
    fun startScan() {
        if (_scan.value.running) return
        val network = _wifi.value
        if (network == null) {
            _scan.value = ScanState(error = "Nie si pripojený na WiFi.")
            return
        }
        _scan.value = ScanState(running = true)
        viewModelScope.launch(safe) {
            val result = runCatching {
                scanMutex.withLock {
                    Scanner.scan(app, network, SCAN_MS) { found ->
                        viewModelScope.launch(safe) { onFound(found, manual = true) }
                    }
                }
            }
            _scan.value = _scan.value.copy(
                running = false,
                error = result.exceptionOrNull()?.let { it.message ?: "Hľadanie zlyhalo" },
            )
        }
    }

    /** Zapíše nájdené zariadenie; známemu zariadeniu so zmenenou IP adresou ju hneď opraví. */
    private fun onFound(found: FoundDevice, manual: Boolean) {
        if (manual) {
            val list = _scan.value.found
            val updated = if (list.any { it.devId == found.devId }) {
                list.map { if (it.devId == found.devId) found else it }
            } else {
                list + found
            }
            _scan.value = _scan.value.copy(found = updated)
        }
        val fixed = DeviceList.ipFix(_devices.value, found) ?: return
        run {
            addOrUpdate(fixed)
            if (manual) _scan.value = _scan.value.copy(ipUpdated = _scan.value.ipUpdated + found.devId)
        }
    }

    /** Známemu zariadeniu nastaví verziu protokolu a IP adresu podľa toho, čo hlási v sieti. */
    fun applyFound(found: FoundDevice) {
        val known = _devices.value.find { it.devId == found.devId } ?: return
        addOrUpdate(
            known.copy(
                ip = found.ip.ifBlank { known.ip },
                version = if (found.version in SUPPORTED_VERSIONS) found.version else known.version,
            )
        )
    }

    fun clearScan() {
        if (!_scan.value.running) _scan.value = ScanState()
    }

    /**
     * Keď zariadenie neodpovedá (napr. router mu pridelil inú IP adresu), appka potichu na 8 sekúnd
     * počúva v sieti a ak zariadenie nájde na novej adrese, IP opraví a znova sa pripojí. Najviac raz za minútu.
     */
    private fun autoFixIp() {
        val network = _wifi.value ?: return
        val now = System.currentTimeMillis()
        if (now - lastAutoScan < 60_000 || scanMutex.isLocked) return
        lastAutoScan = now
        viewModelScope.launch(safe) {
            runCatching {
                scanMutex.withLock {
                    Scanner.scan(app, network, AUTO_SCAN_MS) { found ->
                        viewModelScope.launch(safe) { onFound(found, manual = false) }
                    }
                }
            }
        }
    }

    /** Beží samoopravy len raz naraz (spúšťa ich každé zlyhanie čítania, ďalšie sa pripoja k bežiacim). */
    private val healing = java.util.concurrent.atomic.AtomicBoolean(false)

    /**
     * Po zlyhaní „nerozumieme si“ / „zavrelo spojenie“ spustí samoopravy (iný kľúč / verzia). Najprv počká, kým skončí prípadné hľadanie
     * novej IP (aby sa skúšalo na správnej adrese), a potom skúsi zariadenia, na ktoré je rad (každé najviac raz za 10 minút).
     */
    private fun healSoon() {
        val network = _wifi.value ?: return
        if (!healing.compareAndSet(false, true)) return
        viewModelScope.launch(safe) {
            try {
                delay(1_000)
                scanMutex.withLock { } // počká na dokončenie hľadania v sieti
                delay(500)
                runCatching { healMismatched(network) }
            } finally {
                healing.set(false)
            }
        }
    }

    /** Local keys z posledného pýtania sa Tuya cloudu (devId -> kľúč) a kedy sa cloud naposledy pýtal. */
    private var cloudKeys: Map<String, String> = emptyMap()
    private var lastKeyLookup = 0L

    /** Kedy sa naposledy skúšali samoopravy jednotlivých zariadení (najviac raz za 10 minút). */
    private val lastHeal = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /**
     * Zariadenia, ktoré odpovedajú, ale appka im nerozumie (zlý local key alebo verzia protokolu; napr. po opätovnom spárovaní
     * v Tuya appke alebo po aktualizácii firmvéru zariadenia): skúsi nový local key z Tuya cloudu (ak je nastavený) a ostatné
     * verzie protokolu. Nové nastavenie sa uloží len vtedy, keď sa s ním zo zariadenia naozaj prečíta stav, takže funkčné
     * nastavenie sa nikdy nepokazí. Najviac raz za 10 minút na zariadenie, cloud sa pýta najviac raz za 30 minút.
     */
    private suspend fun healMismatched(network: Network) {
        val now = System.currentTimeMillis()
        val ids = _devices.value
            .filter { d ->
                !d.isSub && !Gateways.isGateway(d) &&
                    Connectivity.shouldHeal(failKind(d.id)) &&
                    Heal.due(lastHeal[d.id], now)
            }
            .map { it.id }
        if (ids.isEmpty()) return
        if (_cloud.value?.isComplete == true && Heal.cloudLookupDue(lastKeyLookup, now)) {
            lastKeyLookup = now
            cloudKeys = withContext(Dispatchers.IO) {
                runCatching { cloudDevices().second.associate { it.id to it.localKey } }.getOrDefault(emptyMap())
            }
        }
        for (id in ids) {
            if (_wifi.value == null || _demo.value) return
            // aktuálne nastavenia; medzitým sa zariadenie mohlo pripojiť (napr. po oprave IP) alebo zmeniť
            val d = _devices.value.firstOrNull { it.id == id } ?: continue
            if (!Connectivity.shouldHeal(failKind(id))) continue
            lastHeal[id] = System.currentTimeMillis()
            val cloudKey = cloudKeys[d.devId]
            val healed = withContext(Dispatchers.IO) {
                Heal.firstWorking(d, cloudKey) { trial ->
                    val ok = DeviceClient.tryRead(network, trial)
                    // do denníka zariadenia (bez kľúča): čo sa skúšalo a či to pomohlo
                    CommandLog.add(d.devId, "samoopravy: " + Heal.describe(d, trial) + if (ok) " – funguje" else " – nepomohlo")
                    ok
                }
            }
            if (healed == null) {
                CommandLog.add(d.devId, "samoopravy: iná verzia ani kľúč nepomohli (skús zavrieť Tuya appku alebo ručne zmeniť verziu v nastaveniach zariadenia)")
                continue
            }
            // medzitým sa mohla zmeniť IP adresa (hľadanie v sieti): prepíšu sa len kľúč a verzia, nie celé zariadenie
            val cur = _devices.value.firstOrNull { it.id == id } ?: continue
            addOrUpdate(cur.copy(localKey = healed.device.localKey, version = healed.device.version))
            _message.value = healed.text(d.name)
        }
    }

    /** Zapíše výsledok do stavu appky, do cache pre widgety a prekreslí widgety. */
    private fun apply(device: Device, rawResult: Result<Map<String, Any>>, optimistic: Boolean = false) {
        val failure = rawResult.exceptionOrNull()
        if (Connectivity.shouldRescan(failure)) autoFixIp()
        if (failure != null && Connectivity.shouldHeal(Connectivity.classify(failure))) healSoon()
        // skryté DP (51 mix_rgbcw), ktoré zariadenie tentoraz neposlalo, ostanú z predchádzajúceho stavu
        val previous = (_states.value[device.id] as? DeviceState.Online)?.values
        val result = rawResult.map { fresh ->
            val kept = runCatching { LightChannels.keepHidden(device, previous, fresh) }.getOrDefault(fresh)
            // počas ťahania a krátko po ňom: hlásenie so starou hodnotou posuvníka ignorovať
            runCatching { dragGuard.filter(device.id, previous, kept) }.getOrDefault(kept)
        }
        result.onSuccess {
            // okamžitá odozva po príkaze (optimistic) nič nehovorí o spojení: nemení pauzy pred ďalším pokusom ani „cez cloud“
            if (!optimistic) {
                noteSuccess(device.id)
                if (device.id in _viaCloud.value) _viaCloud.value = _viaCloud.value - device.id // lokálne spojenie je späť
            }
            // denník: zmena zapnuté/vypnuté, ktorú appka vidí (po príkaze alebo pri čítaní stavu)
            runCatching {
                val dp = powerDpOf(device, it)
                val now = dp?.let { k -> it[k] as? Boolean }
                val was = previous?.let { p -> dp?.let { k -> p[k] as? Boolean } }
                if (now != null && now != was) CommandLog.add(device.devId, "stav v appke: " + if (now) "ZAPNUTÉ" else "VYPNUTÉ")
            }
            _known.value = _known.value + (device.id to it)
            ownCacheWrite = true
            try {
                StateCache.save(app, device.id, it, if (optimistic && device.id in _viaCloud.value) StateCache.SRC_CLOUD else StateCache.SRC_WIFI)
            } finally { ownCacheWrite = false }
            Fryer.detect(it)?.let { f -> (it[f.mode] as? String)?.let { m -> ModeMemory.remember(app, device.id, m) } }
            // upozornenia fritézy (aj keď služba na pozadí nebeží, kým je appka otvorená)
            if (!_demo.value && Fryer.detect(it) != null) {
                val values = it
                viewModelScope.launch(Dispatchers.IO + LogOnError) { FryerMonitor.onValues(app, device, values) }
            }
            DomovWidgetProvider.redrawAll(app)
        }
        setState(
            device.id,
            result.fold(
                onSuccess = { DeviceState.Online(it) },
                onFailure = {
                    noteFailure(device.id, Connectivity.classify(it))
                    DeviceState.Error(DeviceClient.describe(it), Connectivity.classify(it))
                },
            ),
        )
    }

    private fun setState(id: String, state: DeviceState) {
        _states.value = _states.value + (id to state)
    }

    // ------------------------------------------------------------ záloha cez Tuya cloud (1.84.3)

    /** Výsledok pokusu prečítať zariadenie z cloudu, keď lokálne spojenie nejde. */
    private sealed interface FbRead {
        data class Values(val values: Map<String, Any>) : FbRead
        /** Cloud sa nepýtal (príliš skoro po predošlom čítaní). */
        data object Throttled : FbRead
        /** Cloud nepomôže (vypnutý, zariadenie offline aj podľa Tuya, chyba). */
        data class None(val why: String) : FbRead
    }

    fun setCloudFallback(on: Boolean) {
        fbPrefs.edit().putBoolean("enabled", on).apply()
        _cloudFallback.value = on
        if (!on) _viaCloud.value = emptySet()
        refreshAll() // zapnuté: offline zariadenia hneď skúsia cloud; vypnuté: vrátia sa k lokálnemu stavu (alebo „offline“)
    }

    /** Pre toto zariadenie sa môže použiť záloha cez cloud (zapnutá, cloud nastavený, nie ukážka, nie podzariadenie/brána)? */
    private fun cloudFallbackEligible(d: Device): Boolean =
        _cloudFallback.value && !_demo.value && _cloud.value?.isComplete == true && CloudFallback.eligible(d, Gateways.isGateway(d))

    private fun fbClient(): TuyaCloudClient {
        val config = _cloud.value?.takeIf { it.isComplete } ?: throw IllegalStateException("Tuya cloud nie je nastavený")
        return cloudClient ?: TuyaCloudClient(config).also { cloudClient = it }
    }

    private fun rememberCodes(device: Device, props: List<ShadowProp>) {
        val codes = props.filter { it.code.isNotBlank() }.associate { it.dp.toString() to it.code }
        if (codes.isNotEmpty()) fbCodes[device.id] = codes
    }

    /** Lokálne čítanie/príkaz zlyhalo: samoopravy a hľadanie novej IP bežia ďalej, pauzy pred ďalším pokusom rastú. */
    private fun onLocalFailure(device: Device, failure: Throwable) {
        val kind = Connectivity.classify(failure)
        noteFailure(device.id, kind)
        if (Connectivity.shouldRescan(failure)) autoFixIp()
        if (Connectivity.shouldHeal(kind)) healSoon()
    }

    /**
     * Prečíta zariadenie z Tuya cloudu (poslať appka sama, keď lokálne spojenie nejde). Zariadenie, ktoré je podľa Tuya offline
     * (vytiahnuté zo zásuvky), ostane offline. Volania cloudu sa šetria (CloudFallback.readDue).
     */
    private suspend fun cloudFallbackRead(device: Device, force: Boolean): FbRead {
        if (!cloudFallbackEligible(device)) return FbRead.None("záloha cez cloud nie je zapnutá")
        val now = System.currentTimeMillis()
        val due = synchronized(fbReadAt) {
            val ok = CloudFallback.readDue(fbReadAt[device.id], fbReadOk[device.id] == true, now, force)
            if (ok) { fbReadAt[device.id] = now; fbReadOk[device.id] = false }
            ok
        }
        if (!due) return FbRead.Throttled
        val outcome = withContext(Dispatchers.IO) {
            runCatching<FbRead> {
                val client = fbClient()
                val online = client.isOnline(device.devId)
                if (online == false) return@runCatching FbRead.None("Tuya hlási zariadenie ako offline")
                val props = client.shadow(device.devId)
                rememberCodes(device, props)
                if (props.none { it.value != null }) return@runCatching FbRead.None("cloud nemá hodnoty zariadenia")
                val meta = StateCache.meta(app, device.id)
                val merged = CloudState.merge(StateCache.load(app, device.id), meta?.time ?: 0L, StateCache.observed(meta), props, now)
                    ?: return@runCatching FbRead.Throttled // medzitým sa zapísal novší stav
                FbRead.Values(CloudFallback.sanitize(merged))
            }
        }
        val r = outcome.getOrElse { e ->
            if (e is kotlinx.coroutines.CancellationException) throw e
            val text = CloudParse.describe(e)
            CommandLog.addThrottled(device.devId, "cloud-read", "záloha cez cloud: čítanie nejde – $text", 60_000)
            return FbRead.None(text)
        }
        if (r is FbRead.Values) fbReadOk[device.id] = true
        else if (r is FbRead.None) CommandLog.addThrottled(device.devId, "cloud-none", "záloha cez cloud: ${r.why}", 60_000)
        return r
    }

    /** Zobrazí stav prečítaný z cloudu; zariadenie sa označí „cez cloud“, kým sa lokálne spojenie neobnoví. */
    private fun applyCloud(device: Device, values: Map<String, Any>) {
        if (dragGuard.active(device.id)) return
        if (device.id !in _viaCloud.value) {
            _viaCloud.value = _viaCloud.value + device.id
            CommandLog.add(device.devId, "lokálne spojenie nejde – zobrazené a ovládané cez Tuya cloud (lokálne sa skúša ďalej)")
        }
        fbLast[device.id] = values
        _known.value = _known.value + (device.id to values)
        ownCacheWrite = true
        try { StateCache.save(app, device.id, values, StateCache.SRC_CLOUD) } finally { ownCacheWrite = false }
        setState(device.id, DeviceState.Online(values))
        DomovWidgetProvider.redrawAll(app)
    }

    /**
     * Príkaz cez Tuya cloud (jediný zápis, ktorý poistka TuyaWriteGuard pustí). Kódy funkcií: najprv z popisu hodnôt zariadenia,
     * ak ich cloud nepozná, druhý pokus s kódmi z cloudu. Blokuje – volať mimo hlavného vlákna.
     */
    private fun sendViaCloud(device: Device, values: Map<String, Any>) {
        val client = fbClient()
        val schemaCodes = device.schema.mapValues { it.value.code }
        var shadow = fbCodes[device.id] ?: emptyMap()
        var cmds = CloudFallback.commands(values, schemaCodes, shadow)
        if (cmds == null && shadow.isEmpty()) {
            rememberCodes(device, client.shadow(device.devId))
            shadow = fbCodes[device.id] ?: emptyMap()
            cmds = CloudFallback.commands(values, schemaCodes, shadow)
        }
        if (cmds == null) throw IllegalStateException("cloud nepozná kódy funkcií tohto zariadenia")
        try {
            client.sendCommands(device.devId, cmds)
        } catch (e: CloudException) {
            if (e.code in TuyaCloudClient.AUTH_ERRORS) throw e
            val alt = CloudFallback.alternativeCommands(values, schemaCodes, shadow) ?: throw e
            try { client.sendCommands(device.devId, alt) } catch (e2: CloudException) { throw e }
        }
    }

    /**
     * Lokálny príkaz zlyhal: skúsi ho cez cloud, ak sa dá. True = príkaz prešiel cez cloud (stav je už premietnutý);
     * false = nepodarilo sa (upozornenie je zobrazené) a treba stav prečítať znova.
     */
    private suspend fun commandAfterLocalFailure(device: Device, values: Map<String, Any>, err: Throwable): Boolean {
        val localText = DeviceClient.describe(err)
        if (!CloudFallback.applicable(Connectivity.classify(err)) || !cloudFallbackEligible(device)) {
            _notice.value = "Príkaz sa nepodaril. $localText"
            return false
        }
        onLocalFailure(device, err)
        val c = withContext(Dispatchers.IO) { runCatching { sendViaCloud(device, values) } }
        val cloudErr = c.exceptionOrNull()
        if (cloudErr == null) {
            applyCloud(device, valuesOf(device) + values)
            return true
        }
        if (cloudErr is kotlinx.coroutines.CancellationException) throw cloudErr
        _notice.value = "Príkaz sa nepodaril. " + CloudFallback.failureText(localText, CloudParse.describe(cloudErr))
        return false
    }

    // ------------------------------------------------------------ Tuya cloud (voliteľný)

    private val cloudStore = CloudStore(app)
    private val _cloud = MutableStateFlow(cloudStore.load())

    /** Uložené prístupové údaje k Tuya cloudu, alebo null (cloud nie je nastavený – appka funguje aj tak). */
    val cloud: StateFlow<CloudConfig?> = _cloud

    sealed interface CloudTest {
        data object Idle : CloudTest
        data object Running : CloudTest
        data class Done(val ok: Boolean, val message: String) : CloudTest
    }

    private val _cloudTest = MutableStateFlow<CloudTest>(CloudTest.Idle)
    val cloudTest: StateFlow<CloudTest> = _cloudTest

    /** Klient a naposledy stiahnutý zoznam (aby sa pri pridávaní viacerých zariadení nesťahoval stále znova). */
    private var cloudClient: TuyaCloudClient? = null
    private var cloudList: Pair<Long, List<CloudDevice>>? = null
    private val cloudMutex = Mutex()

    fun saveCloud(config: CloudConfig) {
        val clean = config.copy(accessId = config.accessId.trim(), accessSecret = config.accessSecret.trim())
        cloudStore.save(clean)
        _cloud.value = clean
        resetCloudCache()
    }

    fun clearCloud() {
        cloudStore.clear()
        _cloud.value = null
        _viaCloud.value = emptySet()
        refreshAll() // zariadenia zobrazené cez cloud sa vrátia k lokálnemu stavu (alebo „offline“)
        _cloudTest.value = CloudTest.Idle
        resetCloudCache()
    }

    fun clearCloudTest() {
        if (_cloudTest.value !is CloudTest.Running) _cloudTest.value = CloudTest.Idle
    }

    private fun resetCloudCache() {
        cloudClient = null
        cloudList = null
    }

    /** Otestuje údaje (ešte neuložené): prihlásenie a stiahnutie zoznamu zariadení. */
    fun testCloud(config: CloudConfig) {
        if (_cloudTest.value is CloudTest.Running) return
        _cloudTest.value = CloudTest.Running
        viewModelScope.launch(safe) {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val client = TuyaCloudClient(config.copy(accessId = config.accessId.trim(), accessSecret = config.accessSecret.trim()))
                    client.connect()
                    client.devices(_devices.value.map { it.devId })
                }
            }
            _cloudTest.value = result.fold(
                onSuccess = { list ->
                    if (list.isEmpty()) {
                        CloudTest.Done(
                            false,
                            "Prihlásenie funguje, ale v projekte nie sú žiadne zariadenia. Prepoj účet Tuya / Smart Life " +
                                "appky: na iot.tuya.com v projekte Devices → Link App Account (pozri návod). Skontroluj aj " +
                                "dátové centrum – musí byť to, v ktorom je tvoj účet.",
                        )
                    } else {
                        val local = list.count { !it.sub }
                        CloudTest.Done(true, "Pripojenie funguje. V účte je ${list.size} zariadení" +
                            (if (local < list.size) " (z toho ${list.size - local} cez bránu – Zigbee zariadenia appka ovláda cez bránu v domácej sieti)." else "."))
                    }
                },
                onFailure = { CloudTest.Done(false, CloudParse.describe(it)) },
            )
        }
    }

    /** Zoznam zariadení z cloudu (najviac 5 minút starý). Blokuje – volaj na Dispatchers.IO. */
    private suspend fun cloudDevices(force: Boolean = false): Pair<TuyaCloudClient, List<CloudDevice>> = cloudMutex.withLock {
        val config = _cloud.value ?: throw IllegalStateException("Tuya cloud nie je nastavený")
        val client = cloudClient ?: TuyaCloudClient(config).also { cloudClient = it }
        val cached = cloudList
        if (!force && cached != null && System.currentTimeMillis() - cached.first < 5 * 60_000) return client to cached.second
        val list = client.devices(_devices.value.map { it.devId })
        cloudList = System.currentTimeMillis() to list
        client to list
    }

    /**
     * Pridanie nájdeného zariadenia jedným ťuknutím: z cloudu dotiahne local key, názov a popis hodnôt.
     * Vráti null pri úspechu, inak text chyby (UI potom ponúkne ručné zadanie).
     */
    suspend fun addFromCloud(found: FoundDevice): String? = withContext(Dispatchers.IO) {
        try {
            var (client, list) = cloudDevices()
            var c = list.find { it.id == found.devId }
            if (c == null) {
                // zariadenie mohlo pribudnúť do účtu len teraz
                val fresh = cloudDevices(force = true)
                client = fresh.first
                c = fresh.second.find { it.id == found.devId }
            }
            if (c == null) return@withContext "Zariadenie s Device ID ${found.devId} nie je v Tuya účte prepojenom s projektom."
            if (c.localKey.length != 16) return@withContext "Tuya cloud neposlal local key pre toto zariadenie."
            val schema = client.mapping(c)?.let { Schema.parseMapping(it) } ?: emptyMap()
            withContext(Dispatchers.Main) {
                addOrUpdate(deviceFromCloud(c, schema, found))
            }
            null
        } catch (e: Exception) {
            CloudParse.describe(e)
        }
    }

    data class SyncState(
        val running: Boolean = false,
        val error: String? = null,
        /** Názvy zariadení, ktorým sa aktualizoval local key alebo popis hodnôt. */
        val updated: List<String> = emptyList(),
        /** Zariadenia z účtu, ktoré v appke chýbajú (len tie, ktoré sa dajú ovládať lokálne). */
        val missing: List<CloudDevice> = emptyList(),
        /** Zariadenia cez bránu (Zigbee), ktoré v appke chýbajú a vieme, cez ktorú bránu sa ovládajú. */
        val zigbee: List<CloudDevice> = emptyList(),
        /** Zariadenia cez bránu, pri ktorých sa nepodarilo zistiť bránu alebo ich ID (appka ich nevie pridať). */
        val subCount: Int = 0,
        val done: Boolean = false,
    )

    private val _sync = MutableStateFlow(SyncState())
    val sync: StateFlow<SyncState> = _sync

    /** Popisy hodnôt a IP z poslednej synchronizácie (na pridanie chýbajúcich zariadení). */
    private val syncMappings = HashMap<String, Map<String, DpSchema>>()
    private val syncFound = HashMap<String, FoundDevice>()
    /** Celý zoznam zariadení z poslednej synchronizácie (na dohľadanie brány pri pridaní Zigbee zariadenia). */
    @Volatile private var syncCloudList: List<CloudDevice> = emptyList()

    /**
     * Synchronizácia s Tuya cloudom: aktualizuje local keys a popisy existujúcich zariadení (bez straty vlastných
     * nastavení) a nájde zariadenia z účtu, ktoré v appke chýbajú. Zároveň krátko hľadá v sieti, aby mali IP adresu.
     */
    fun startSync() {
        if (_sync.value.running || _cloud.value == null) return
        _sync.value = SyncState(running = true)
        syncFound.clear()
        _scan.value.found.forEach { syncFound[it.devId] = it }
        val network = _wifi.value
        viewModelScope.launch(safe) {
            // hľadanie v sieti beží súčasne so sťahovaním z cloudu
            val scanJob = if (network != null) launch {
                runCatching {
                    if (scanMutex.tryLock()) {
                        try {
                            Scanner.scan(app, network, AUTO_SCAN_MS) { found ->
                                viewModelScope.launch(safe) { syncFound[found.devId] = found; onFound(found, manual = false) }
                            }
                        } finally {
                            scanMutex.unlock()
                        }
                    }
                }
            } else null
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val (client, list) = cloudDevices(force = true)
                    val mine = _devices.value.map { it.devId }.toSet()
                    val usable = list.filter { !it.sub }
                    usable.filter { it.id in mine || it.localKey.length == 16 }.forEach { c ->
                        client.mapping(c)?.let { syncMappings[c.id] = Schema.parseMapping(it) }
                    }
                    // Zigbee podzariadenia: popis hodnôt sa potrebuje na rozpoznanie senzorov a prepočet hodnôt
                    list.filter { it.sub && (it.id in mine || (it.parentId.isNotBlank() && it.cid.isNotBlank())) }.forEach { c ->
                        client.mapping(c)?.let { syncMappings[c.id] = Schema.parseMapping(it) }
                    }
                    syncCloudList = list
                    list
                }
            }
            scanJob?.join()
            result.onSuccess { list ->
                val (merged, changed) = mergeCloud(_devices.value, list, syncMappings)
                if (changed.isNotEmpty()) {
                    _devices.value = merged
                    saveDevices(merged)
                    DomovWidgetProvider.redrawAll(app)
                    refreshAll()
                }
                val mine = merged.map { it.devId }.toSet()
                val zigbee = list.filter { it.sub && it.id !in mine && it.parentId.isNotBlank() && it.cid.isNotBlank() }
                _sync.value = SyncState(
                    updated = changed,
                    missing = list.filter { !it.sub && it.id !in mine && it.localKey.length == 16 },
                    zigbee = zigbee,
                    subCount = list.count { it.sub && it.id !in mine } - zigbee.size,
                    done = true,
                )
            }.onFailure {
                _sync.value = SyncState(error = CloudParse.describe(it), done = true)
            }
        }
    }

    /** Pridá zariadenie z poslednej synchronizácie (s IP z hľadania v sieti, ak sa našlo). */
    fun addFromSync(c: CloudDevice) {
        addOrUpdate(deviceFromCloud(c, syncMappings[c.id] ?: emptyMap(), syncFound[c.id]))
        _sync.value = _sync.value.copy(missing = _sync.value.missing.filterNot { it.id == c.id })
    }

    /**
     * Pridá Zigbee zariadenie z poslednej synchronizácie. Ak v appke ešte nie je jeho brána, pridá sa spolu s ním
     * (potrebuje ju na komunikáciu). Vráti text upozornenia, ak sa niečo nepodarilo (napr. brána nemá local key).
     */
    fun addZigbeeFromSync(c: CloudDevice): String? {
        val gwId = c.parentId
        if (gwId.isBlank() || c.cid.isBlank()) return "Pri zariadení „${c.name}“ sa nepodarilo zistiť bránu."
        var warning: String? = null
        if (_devices.value.none { it.devId == gwId }) {
            val gw = syncCloudList.firstOrNull { it.id == gwId }
            if (gw == null || gw.localKey.length != 16) {
                warning = "Bránu zariadenia „${c.name}“ sa nepodarilo načítať z cloudu (chýba local key). Pridaj ju v zozname chýbajúcich zariadení."
            } else {
                addOrUpdate(deviceFromCloud(gw, syncMappings[gw.id] ?: emptyMap(), syncFound[gw.id]))
            }
        }
        addOrUpdate(deviceFromCloudSub(c, syncMappings[c.id] ?: emptyMap(), gwId, c.cid))
        _sync.value = _sync.value.copy(
            zigbee = _sync.value.zigbee.filterNot { it.id == c.id },
            missing = _sync.value.missing.filterNot { it.id == gwId },
        )
        return warning
    }

    // ------------------------------------------------------------ Pridať zariadenie › Zigbee cez bránu (1.73.0)

    /** Podzariadenia brány z Tuya cloudu (GET /v1.0/devices/{brána}/sub-devices). Chyba = výnimka s kódom Tuya. */
    suspend fun gatewaySubs(gw: Device): List<CloudDevice> =
        cloudCall { DeviceAdd.parseSubDevices(it.gatewaySubDevices(gw.devId), gw.devId) }

    /**
     * Pridá podzariadenie brány: z cloudu dotiahne popis hodnôt (spec + model vecí), voliteľne ho dá do miestnosti
     * [room] (skupina na karte Domov). Vráti null pri úspechu, inak text chyby.
     */
    suspend fun addSubDevice(c: CloudDevice, gw: Device, room: String): String? = try {
        val schema = cloudCall { it.mapping(c) }?.let { Schema.parseMapping(it) } ?: emptyMap()
        addOrUpdate(DeviceAdd.toDevice(c, schema, gw.devId, room))
        cloudList = null
        reconcileRooms()
        null
    } catch (e: Exception) {
        if (e is kotlinx.coroutines.CancellationException) throw e
        CloudParse.describe(e)
    }

    /** Znova načíta popis hodnôt zariadenia z cloudu (napr. vypínač bez známych tlačidiel). Vráti chybu alebo null. */
    suspend fun reloadSchema(d: Device): String? = try {
        val mapping = cloudCall { it.mapping(CloudDevice(id = d.devId, name = d.name, localKey = "")) }
        if (mapping == null) "Tuya cloud popis hodnôt neposlal." else {
            val schema = Schema.parseMapping(mapping)
            if (schema.isEmpty()) "Popis hodnôt je prázdny." else { addOrUpdate(d.copy(schema = schema), reload = false); null }
        }
    } catch (e: Exception) {
        if (e is kotlinx.coroutines.CancellationException) throw e
        CloudParse.describe(e)
    }

    // ------------------------------------------------------------ miestnosti (1.77.0)

    private fun setRooms(rooms: List<SceneRoom>) {
        scenes.saveRooms(rooms)
        _roomGateways.value = Rooms.gateways(rooms, _devices.value)
    }

    private fun setDevices(list: List<Device>) {
        if (list == _devices.value) return
        _devices.value = list
        saveDevices(list)
        DomovWidgetProvider.redrawAll(app)
    }

    private fun roomList() = scenes.ui.value.rooms

    private fun roomById(id: String) = roomList().find { it.id == id }

    private fun saveRoom(room: SceneRoom) = setRooms(GatewayScenes.updateRoom(roomList(), room))

    /**
     * Zosúladí miestnosti so zariadeniami (migrácia z 1.73–1.76, obnova staršej zálohy, skupina v nastavení zariadenia):
     * skupina s názvom miestnosti → člen miestnosti, staré Scény → členovia (brána, vypínač, svetlá).
     */
    fun reconcileRooms() {
        if (_demo.value) return // ukážkové zariadenia sú len v pamäti – nič neukladať
        val (rooms, devs) = Rooms.migrate(roomList(), _devices.value)
        if (rooms != roomList()) setRooms(rooms)
        setDevices(devs)
        _roomGateways.value = Rooms.gateways(roomList(), _devices.value)
    }

    /** Zoznam zariadení z Tuya cloudu (názvy a ID na priradenie pravidiel z Tuya zariadeniam v appke); prázdny, ak sa nedá. */
    suspend fun cloudDeviceList(): List<CloudDevice> = withContext(Dispatchers.IO) {
        runCatching { cloudDevices().second }.getOrDefault(emptyList())
    }

    /** Nová miestnosť; chyba (prázdny alebo obsadený názov) ako text. */
    fun createRoom(name: String): Result<SceneRoom> {
        Rooms.nameError(name, roomList())?.let { return Result.failure(IllegalArgumentException(it)) }
        val room = SceneRoom(name = name.trim())
        setRooms(roomList() + room)
        return Result.success(room)
    }

    /** Premenuje miestnosť. Vráti text chyby, alebo null. */
    fun renameRoom(roomId: String, name: String): String? = Rooms.rename(roomList(), roomId, name).fold(
        onSuccess = { setRooms(it); null },
        onFailure = { it.message },
    )

    /** Zmaže miestnosť LEN v telefóne (do Tuya sa nič nezapisuje); zariadenia ostanú v appke aj v iných miestnostiach. */
    fun deleteRoom(roomId: String, onDone: () -> Unit = {}) {
        scenes.deleteRoom(roomId) {
            _roomGateways.value = Rooms.gateways(roomList(), _devices.value)
            onDone()
        }
    }

    /** Pridá zariadenia z appky (Device ID) do miestnosti. */
    fun addDevicesToRoom(roomId: String, devIds: Collection<String>) {
        val room = roomById(roomId) ?: return
        saveRoom(Rooms.add(room, devIds))
    }

    /** Odoberie zariadenie z miestnosti (LEN v telefóne; v appke a v iných miestnostiach ostane, v Tuya sa nič nemení). */
    fun removeFromRoom(roomId: String, devId: String) {
        val room = roomById(roomId) ?: return
        saveRoom(Rooms.remove(room, devId))
        _roomGateways.value = Rooms.gateways(roomList(), _devices.value)
    }

    /** Cid podzariadení, ktoré brána hlásila a appka ich nepozná. */
    fun seenCids(gw: Device): List<SeenCid> = GatewayHub.seen(app, gw.devId)

    /** Opýta sa brány na jej podzariadenia (zapamätá si aj cid, ktoré cloud nepozná). Vráti text chyby, alebo null. */
    suspend fun discoverGateway(gw: Device): String? = gatewayInfo(gw).exceptionOrNull()?.message

    /**
     * Nové zariadenie brány do miestnosti: pridá sa do appky (z cloudu s popisom hodnôt, alebo len podľa brány – senzor
     * pohybu sa pozná podľa hodnôt) a do miestnosti [room] (názov). Null = hotovo, inak text chyby.
     */
    suspend fun addToRoom(e: Rooms.SubEntry, gw: Device, room: String): String? {
        val target = roomList().find { Rooms.same(it.name, room) }
        e.device?.let { d -> if (target != null) addDevicesToRoom(target.id, listOf(d.devId)) else if (room.isNotBlank()) { setGroup(d.id, room) }; return null }
        val err = e.cloud?.let { addSubDevice(it, gw, room) } ?: run {
            val d = DeviceAdd.localDevice(gw.devId, e.cid, e.seen?.dps.orEmpty(), room)
            addOrUpdate(d)
            e.seen?.dps?.takeIf { it.isNotEmpty() }?.let { StateCache.save(app, d.id, it, StateCache.SRC_PUSH) }
            null
        }
        reconcileRooms()
        return err
    }

    /** IP adresa zariadenia z posledného hľadania v sieti (na zobrazenie v zozname chýbajúcich). */
    fun syncIp(devId: String): String? = syncFound[devId]?.ip

    fun clearSync() {
        if (!_sync.value.running) _sync.value = SyncState()
    }

    private companion object {
        const val SCAN_MS = 12_000L
        const val AUTO_SCAN_MS = 8_000L
    }

    // ------------------------------------------------------------ kúrenie Honeywell evohome (nepovinné)

    /**
     * Kúrenie cez Honeywell cloud – úplne oddelené od zoznamu Tuya zariadení, takže ho automatika príchod/odchod,
     * Všetko vypnúť nikdy nezmení. Deklarované na konci triedy (po všetkých ostatných poliach).
     */
    val heat = HeatController(app, viewModelScope)
    /** Miestnosti a pravidlá z Tuya len na čítanie (od 1.84.0); používa ten istý klient Tuya cloudu. */
    val scenes = SceneController(app, viewModelScope) { _cloud.value?.let { cfg -> cloudClient ?: TuyaCloudClient(cfg).also { cloudClient = it } } }
    val weather = WeatherController(app, viewModelScope)

    init {
        // migrácia z 1.73–1.76: skupiny zariadení a staré Scény sa stanú členmi miestností; potom pri každej novej skupine
        // (pridanie do miestnosti z Pridať zariadenie, skupina v nastavení zariadenia, obnova zálohy)
        reconcileRooms()
        viewModelScope.launch {
            _devices.collect { list -> if (list.any { it.group.isNotBlank() && it.group.trim() !in Groups.AUTO }) reconcileRooms() }
        }
    }
}
