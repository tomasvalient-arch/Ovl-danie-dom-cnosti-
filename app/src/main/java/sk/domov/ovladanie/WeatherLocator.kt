package sk.domov.ovladanie

import android.annotation.SuppressLint
import android.content.Context
import android.location.Geocoder
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Looper
import androidx.core.content.ContextCompat
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import kotlin.coroutines.resume

/**
 * Zisťovanie polohy pre počasie (1.69.8) – len približné, na úrovni mesta, nikdy GPS:
 *  - sieť: LocationManager.NETWORK_PROVIDER (mobilná sieť a WiFi) s povolením ACCESS_COARSE_LOCATION; GPS poskytovateľa
 *    appka nikdy nežiada a povolenie na presnú polohu ani nemá,
 *  - IP odhad cez HTTPS bez kľúča a bez povolenia,
 *  - názov mesta: Android Geocoder, inak Nominatim (OpenStreetMap).
 * Všetko sa volá len pri obnovení počasia (nie na pozadí) a výsledok sa ukladá (WeatherStore.fix).
 */
object WeatherLocator {
    /** Posledná známa poloha zo siete mladšia ako toto sa berie hneď, bez nového zisťovania. */
    private const val LAST_KNOWN_FRESH_MS = 15 * 60_000L
    private const val NETWORK_WAIT_MS = 10_000L
    private const val GEOCODER_WAIT_MS = 6_000L
    private const val USER_AGENT = "Domov-Android/1.69.8 (sk.domov.ovladanie)"

    /** Približná poloha zo siete, alebo null (bez povolenia, vypnutá poloha, nič nie je). */
    @SuppressLint("MissingPermission")
    suspend fun network(ctx: Context, now: Long): RawFix? {
        if (!WeatherController.hasLocationPermission(ctx)) return null
        return try {
            val lm = ctx.getSystemService(LocationManager::class.java) ?: return null
            val p = LocationManager.NETWORK_PROVIDER
            if (p !in lm.allProviders) return null
            val last = runCatching { lm.getLastKnownLocation(p) }.getOrNull()
            if (last != null && now - last.time in -60_000..LAST_KNOWN_FRESH_MS) return RawFix(last.latitude, last.longitude, last.time, FixSource.NETWORK)
            val fresh = if (lm.isProviderEnabled(p)) current(ctx, lm, p) else null
            val l = fresh ?: last ?: return null
            RawFix(l.latitude, l.longitude, if (fresh != null) now else l.time, FixSource.NETWORK)
        } catch (e: SecurityException) {
            null
        } catch (e: Exception) {
            android.util.Log.w("Domov", "poloha zo siete", e)
            null
        }
    }

    /** Jedno čerstvé zistenie od siete (do [NETWORK_WAIT_MS]). */
    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    private suspend fun current(ctx: Context, lm: LocationManager, provider: String): android.location.Location? =
        withTimeoutOrNull(NETWORK_WAIT_MS) {
            suspendCancellableCoroutine { cont ->
                if (Build.VERSION.SDK_INT >= 30) {
                    val signal = android.os.CancellationSignal()
                    cont.invokeOnCancellation { runCatching { signal.cancel() } }
                    lm.getCurrentLocation(provider, signal, ContextCompat.getMainExecutor(ctx)) { l -> if (cont.isActive) cont.resume(l) }
                } else {
                    val listener = object : LocationListener {
                        override fun onLocationChanged(location: android.location.Location) { if (cont.isActive) cont.resume(location) }
                        @Deprecated("pre staršie Androidy") override fun onStatusChanged(provider: String?, status: Int, extras: android.os.Bundle?) {}
                        override fun onProviderEnabled(provider: String) {}
                        override fun onProviderDisabled(provider: String) { if (cont.isActive) cont.resume(null) }
                    }
                    cont.invokeOnCancellation { runCatching { lm.removeUpdates(listener) } }
                    lm.requestSingleUpdate(provider, listener, Looper.getMainLooper())
                }
            }
        }

    /** Odhad podľa IP adresy: služby po poradí, prvá platná odpoveď vyhráva. Žiadna → null. */
    fun ip(network: android.net.Network?, now: Long): RawFix? {
        for (url in WeatherAuto.IP_URLS) {
            val fix = runCatching {
                val r = Http.send("GET", url, mapOf("User-Agent" to USER_AGENT), connectMs = 5_000, readMs = 6_000) { u ->
                    network?.let { runCatching { it.openConnection(u) }.getOrNull() } ?: u.openConnection()
                }
                if (r.code == 200) WeatherAuto.parseIp(r.body, now) else null
            }.getOrNull()
            if (fix != null) return fix
        }
        return null
    }

    /** Názov mesta alebo obce pre súradnice (zaokrúhlené na ~1 km): Geocoder telefónu, inak Nominatim. */
    suspend fun name(ctx: Context, lat: Double, lon: Double, network: android.net.Network?): String? {
        val rl = WeatherAuto.round(lat)
        val ro = WeatherAuto.round(lon)
        geocoder(ctx, rl, ro)?.let { return it }
        return runCatching {
            val r = Http.send("GET", WeatherAuto.reverseUrl(rl, ro), mapOf("User-Agent" to USER_AGENT, "Accept-Language" to "sk"), connectMs = 5_000, readMs = 6_000) { u ->
                network?.let { runCatching { it.openConnection(u) }.getOrNull() } ?: u.openConnection()
            }
            if (r.code == 200) WeatherAuto.parseReverse(r.body) else null
        }.getOrNull()
    }

    /** Geocoder je blokujúci a môže visieť – beží vo vlastnom vlákne a čaká sa najviac [GEOCODER_WAIT_MS]. */
    @Suppress("DEPRECATION")
    private suspend fun geocoder(ctx: Context, lat: Double, lon: Double): String? {
        if (!runCatching { Geocoder.isPresent() }.getOrDefault(false)) return null
        return withTimeoutOrNull(GEOCODER_WAIT_MS) {
            suspendCancellableCoroutine { cont ->
                Thread {
                    val name = runCatching {
                        Geocoder(ctx, Locale("sk", "SK")).getFromLocation(lat, lon, 1)?.firstOrNull()
                            ?.let { WeatherAuto.pickName(it.locality, it.subAdminArea, it.adminArea) }
                    }.getOrNull()
                    if (cont.isActive) cont.resume(name)
                }.apply { isDaemon = true }.start()
            }
        }
    }
}
