package sk.domov.ovladanie

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import kotlin.math.roundToInt

/** Nastavenie (zálohuje sa) a posledná odpoveď (nezálohuje sa). */
object WeatherStore {
    private fun prefs(c: Context) = c.getSharedPreferences("domov_weather", Context.MODE_PRIVATE)
    fun settings(c: Context) = WeatherSettings.fromJson(prefs(c).getString("settings", null))
    fun saveSettings(c: Context, s: WeatherSettings) = prefs(c).edit().putString("settings", s.toJson()).apply()
    fun cache(c: Context) = WeatherCache.fromJson(prefs(c).getString("cache", null))
    fun saveCache(c: Context, w: WeatherCache) = prefs(c).edit().putString("cache", w.toJson()).apply()
    fun lastAttempt(c: Context) = prefs(c).getLong("attempt", 0L)
    fun setLastAttempt(c: Context, t: Long) = prefs(c).edit().putLong("attempt", t).apply()

    // 1.69.8: automatická poloha. Len v telefóne – do zálohy `.domov` ide naďalej iba „settings“ (Backup.kt).
    fun mode(c: Context) = WeatherAuto.mode(prefs(c).getString("mode", null), settings(c))
    fun setMode(c: Context, m: WeatherMode) = prefs(c).edit().putString("mode", m.name).apply()
    fun fix(c: Context) = AutoFix.fromJson(prefs(c).getString("autofix", null))
    fun saveFix(c: Context, f: AutoFix) = prefs(c).edit().putString("autofix", f.toJson()).apply()
    fun lastLocate(c: Context) = prefs(c).getLong("autotry", 0L)
    fun setLastLocate(c: Context, t: Long) = prefs(c).edit().putLong("autotry", t).apply()
    /** Appka už raz požiadala o povolenie polohy (karta sa potom už nepýta, v nastavení ostáva tlačidlo). */
    fun asked(c: Context) = prefs(c).getBoolean("autoasked", false)
    fun setAsked(c: Context) = prefs(c).edit().putBoolean("autoasked", true).apply()

    /** Nastavenie, podľa ktorého sa počasie ukáže (karta, ranný prehľad, slnko): v automatickom režime zistená poloha. */
    fun effective(c: Context): WeatherSettings = WeatherAuto.effective(settings(c), mode(c), fix(c))
}

data class WeatherUi(
    val settings: WeatherSettings = WeatherSettings(),
    val location: WeatherLocation? = null,
    val forecast: Forecast? = null,
    val fetchedAt: Long = 0L,
    val loading: Boolean = false,
    val error: String? = null,
    /** 1.69.8: automatická poloha – režim, posledná zistená poloha, práve sa zisťuje, už sa žiadalo o povolenie. */
    val mode: WeatherMode = WeatherMode.AUTO,
    val fix: AutoFix? = null,
    val locating: Boolean = false,
    val asked: Boolean = false,
)

/** Počasie na hlavnej obrazovke: cache, obnovenie najviac raz za 30 min, chyby ako text – nikdy nezhodí appku. */
class WeatherController(context: Context, private val scope: CoroutineScope) {
    private val app = context.applicationContext
    private val mutex = Mutex()
    private val handler = CoroutineExceptionHandler { _, e ->
        android.util.Log.w("Domov", "počasie: chyba", e)
        _ui.value = _ui.value.copy(loading = false, error = errorText(e, _ui.value.forecast != null))
    }
    private val _ui = MutableStateFlow(WeatherUi())
    val ui: StateFlow<WeatherUi> = _ui

    init {
        scope.launch(Dispatchers.IO + handler) { load() }
    }

    /**
     * Zmena siete (napr. WiFi → mobilné dáta): ak posledné načítanie zlyhalo, skúsiť to hneď znova na novej sieti
     * (predtým chyba ostala zobrazená, kým údaje nezostarli na 30 min).
     */
    private val cm = app.getSystemService(android.net.ConnectivityManager::class.java)
    private val netCallback = object : android.net.ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: android.net.Network) {
            if (_ui.value.error != null) scope.launch(Dispatchers.IO + handler) { delay(1500); refresh(force = true, afterError = true) }
        }
    }

    init {
        runCatching { cm?.registerDefaultNetworkCallback(netCallback) }
    }

    fun close() {
        runCatching { cm?.unregisterNetworkCallback(netCallback) }
    }

    /**
     * HTTPS cez aktuálnu predvolenú sieť (WiFi alebo mobilné dáta – nikdy nie natvrdo domácu WiFi). Každá sieť má
     * vlastné spojenia, takže sa nepoužije staré spojenie z WiFi, ktorá už zmizla. Pri chybe spojenia jeden nový pokus.
     */
    private suspend fun fetch(url: String): String {
        try {
            return get(url, cm?.activeNetwork)
        } catch (e: HttpError) {
            throw e
        } catch (e: java.io.IOException) {
            delay(2000)
            return get(url, cm?.activeNetwork, fresh = true)
        }
    }

    private fun homeLocation(): Pair<Double?, Double?> = runCatching { PresenceStore.config(app).let { it.lat to it.lon } }.getOrDefault(null to null)

    /** Načíta nastavenie a uložené údaje (bez siete). */
    private fun load() {
        val s = WeatherStore.settings(app)
        val mode = WeatherStore.mode(app)
        val fix = WeatherStore.fix(app)
        val (hl, ho) = homeLocation()
        val loc = WeatherPolicy.location(WeatherAuto.effective(s, mode, fix), hl, ho)
        val cache = WeatherStore.cache(app)?.takeIf { loc != null && WeatherPolicy.samePlace(it, loc) }
        val f = cache?.let { runCatching { WeatherApi.parseForecast(it.raw) }.getOrNull() }
        _ui.value = _ui.value.copy(settings = s, location = loc, forecast = f, fetchedAt = if (f != null) cache.fetchedAt else 0L,
            mode = mode, fix = fix, asked = WeatherStore.asked(app))
    }

    /**
     * Automatická poloha (1.69.8): zistí ju, len ak je načase (najviac raz za 45 min, pri potiahnutí nadol po 10 min)
     * a uloží ju. Poradie: sieť (mobilná sieť/WiFi, bez GPS) → odhad podľa IP → posledná uložená. Pri posune pod 5 km
     * ostanú súradnice rovnaké, takže sa počasie nesťahuje znova. Vráti true, ak sa zistila nová poloha.
     */
    private suspend fun locate(trigger: LocateTrigger): Boolean {
        val old = WeatherStore.fix(app)
        val now = System.currentTimeMillis()
        if (!WeatherAuto.shouldLocate(old, WeatherStore.lastLocate(app), now, trigger, canUpgrade = hasLocationPermission(app))) return false
        WeatherStore.setLastLocate(app, now)
        _ui.value = _ui.value.copy(locating = true)
        try {
            val net = WeatherLocator.network(app, now)
            val netUsable = WeatherAuto.choose(net, null, null, now)?.raw != null
            val network = cm?.activeNetwork
            val ip = if (netUsable) null else WeatherLocator.ip(network, now)
            val raw = WeatherAuto.choose(net, ip, old, now)?.raw ?: return false
            val name = if (WeatherAuto.needsName(old, raw)) WeatherLocator.name(app, raw.lat, raw.lon, network) else null
            WeatherStore.saveFix(app, WeatherAuto.merge(old, raw, name, now))
            return true
        } finally {
            _ui.value = _ui.value.copy(locating = false)
        }
    }

    /** Obnoví počasie, ak treba (otvorenie appky, návrat, potiahnutie nadol = force). */
    fun refresh(force: Boolean = false, afterError: Boolean = false) {
        scope.launch(Dispatchers.IO + handler) {
            mutex.withLock {
                load()
                var st = _ui.value
                if (!st.settings.visible) return@withLock
                // 1.69.8: v automatickom režime najprv poloha (ak je načase), potom počasie pre ňu
                if (st.mode == WeatherMode.AUTO && !(afterError && st.error == null) && locate(if (force || afterError) LocateTrigger.PULL else LocateTrigger.REGULAR)) {
                    load()
                    st = _ui.value
                }
                val loc = st.location ?: return@withLock
                val now = System.currentTimeMillis()
                val cache = WeatherStore.cache(app)
                // po chybe a zmene siete: znova hneď (len ak chyba stále trvá)
                if (afterError && st.error == null) return@withLock
                val due = WeatherPolicy.shouldFetch(cache, loc, now, force, WeatherStore.lastAttempt(app), outdated = cache != null && WeatherApi.isOldFormat(cache.raw)) ||
                    (afterError && now - WeatherStore.lastAttempt(app) >= 10_000L)
                if (!due) return@withLock
                _ui.value = st.copy(loading = true, error = null)
                WeatherStore.setLastAttempt(app, now)
                try {
                    val raw = fetch(WeatherApi.forecastUrl(loc.lat, loc.lon))
                    val f = WeatherApi.parseForecast(raw)
                    val at = System.currentTimeMillis()
                    WeatherStore.saveCache(app, WeatherCache(raw, at, loc.lat, loc.lon))
                    _ui.value = _ui.value.copy(forecast = f, fetchedAt = at, loading = false, error = null)
                } catch (e: Exception) {
                    _ui.value = _ui.value.copy(loading = false, error = errorText(e, _ui.value.forecast != null))
                }
            }
        }
    }

    fun setVisible(visible: Boolean) {
        WeatherStore.saveSettings(app, WeatherStore.settings(app).copy(visible = visible))
        refresh()
    }

    fun setPlace(p: Place) {
        WeatherStore.setMode(app, WeatherMode.MANUAL)
        WeatherStore.saveSettings(app, WeatherStore.settings(app).copy(source = WeatherSource.CITY, name = p.name, lat = round(p.lat), lon = round(p.lon), visible = true))
        refresh()
    }

    /** Hľadanie mesta. Vráti zoznam alebo chybu (slovenský text). */
    suspend fun search(query: String): Result<List<Place>> = withContext(Dispatchers.IO) {
        runCatching {
            if (query.trim().length < 2) throw IllegalArgumentException("Napíš aspoň 2 písmená názvu mesta.")
            WeatherApi.parsePlaces(fetch(WeatherApi.searchUrl(query)))
        }.recoverCatching { e -> throw IllegalArgumentException(errorText(e, false, search = true)) }
    }

    /** Appka už požiadala o povolenie polohy (po odpovedi v systémovom dialógu, aj keď ho používateľ odmietol). */
    fun markAsked() {
        WeatherStore.setAsked(app)
        _ui.value = _ui.value.copy(asked = true)
    }

    /**
     * Zapne automatickú polohu a hneď ju zistí (tlačidlá „Zistiť polohu“, „Automaticky“, po udelení povolenia).
     * Funguje aj bez povolenia (odhad podľa IP). Vráti text chyby alebo null.
     */
    suspend fun useAuto(): String? {
        val err = withContext(Dispatchers.IO) {
            mutex.withLock {
                WeatherStore.setMode(app, WeatherMode.AUTO)
                load()
                if (locate(LocateTrigger.MANUAL)) load()
                if (WeatherStore.fix(app) == null) "Polohu sa nepodarilo zistiť. Skontroluj internet, povoľ približnú polohu alebo vyber mesto." else null
            }
        }
        refresh()
        return err
    }

    /** Späť na ručne vybrané mesto (ak nejaké je uložené). Vráti false, ak žiadne mesto vybrané nebolo. */
    fun useManual(): Boolean {
        val s = WeatherStore.settings(app)
        if (s.source != WeatherSource.CITY || s.lat == null) return false
        WeatherStore.setMode(app, WeatherMode.MANUAL)
        refresh()
        return true
    }

    companion object {
        /** Na ~1 km (stačí na počasie a neukladá presnú polohu). */
        fun round(v: Double) = (v * 100).roundToInt() / 100.0

        fun errorText(e: Throwable, haveCache: Boolean, search: Boolean = false): String {
            val base = when (e) {
                is UnknownHostException, is java.net.ConnectException, is java.net.NoRouteToHostException -> "Bez internetu"
                is SocketTimeoutException -> "Server počasia neodpovedá"
                is HttpError -> "Server počasia hlási chybu ${e.code}"
                is IllegalArgumentException -> return e.message ?: "Chyba počasia"
                // presný druh chyby pomôže zistiť príčinu (napr. SSLHandshakeException, SocketException)
                is IOException -> "Chyba spojenia (${e.javaClass.simpleName})"
                else -> "Počasie sa nepodarilo načítať"
            }
            return when {
                search -> "$base – mesto sa nedá vyhľadať."
                haveCache -> "$base – zobrazujem uložené počasie."
                else -> "$base – počasie sa nedá načítať."
            }
        }

        class HttpError(val code: Int) : IOException("HTTP $code")

        fun get(url: String, network: android.net.Network? = null, fresh: Boolean = false): String {
            val headers = if (fresh) mapOf("User-Agent" to "Domov-Android", "Connection" to "close") else mapOf("User-Agent" to "Domov-Android")
            val r = Http.send("GET", url, headers) { u -> network?.let { runCatching { it.openConnection(u) }.getOrNull() } ?: u.openConnection() }
            if (r.code != 200) throw HttpError(r.code)
            return r.body
        }

        fun hasLocationPermission(ctx: Context) =
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
    }
}
