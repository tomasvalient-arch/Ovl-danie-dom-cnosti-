package sk.domov.ovladanie

import org.json.JSONObject
import java.util.Locale
import kotlin.math.roundToInt

/*
 * Automatická poloha pre počasie (1.69.8) – bez Androidu, testuje sa v tools/WeatherAutoTest.kt.
 *
 * Poloha sa zisťuje len na úrovni mesta alebo obce a nikdy cez GPS:
 *   1. približná poloha z mobilnej siete a WiFi (LocationManager.NETWORK_PROVIDER, povolenie ACCESS_COARSE_LOCATION),
 *   2. inak odhad podľa IP adresy cez HTTPS (bez kľúča a bez povolenia),
 *   3. inak posledná uložená poloha.
 * Režim (automaticky / ručne) a posledná poloha sa ukladajú len v telefóne, do zálohy `.domov` nejdú
 * (v zálohe ostáva len pôvodné `settings`, takže formát je bez zmeny).
 */

/** AUTO = poloha sa zisťuje sama; MANUAL = vybrané mesto z nastavenia. */
enum class WeatherMode { AUTO, MANUAL }

/** Odkiaľ je poloha: sieť (mobilná sieť/WiFi) alebo odhad podľa IP adresy. */
enum class FixSource { NETWORK, IP }

/** Surová poloha zo zdroja (čas v ms, ako ho hlási zdroj). [name] = mesto, ak ho zdroj vie (IP služba). */
data class RawFix(val lat: Double, val lon: Double, val time: Long, val source: FixSource, val name: String = "")

/** Posledná zistená poloha (súradnice na ~1 km) s názvom mesta. */
data class AutoFix(val lat: Double, val lon: Double, val name: String, val source: FixSource, val at: Long) {
    /** Text na kartu: „Bratislava (približne)“. */
    fun label(): String = if (name.isBlank()) WeatherAuto.UNKNOWN_NAME else name + WeatherAuto.SUFFIX

    fun toJson(): String = JSONObject().put("lat", lat).put("lon", lon).put("name", name).put("src", source.name).put("at", at).toString()

    companion object {
        fun fromJson(s: String?): AutoFix? = runCatching {
            val o = JSONObject(s ?: return null)
            val lat = o.getDouble("lat")
            val lon = o.getDouble("lon")
            if (!WeatherAuto.valid(lat, lon)) return null
            AutoFix(lat, lon, o.optString("name"), runCatching { FixSource.valueOf(o.optString("src")) }.getOrDefault(FixSource.IP), o.optLong("at"))
        }.getOrNull()
    }
}

/** Kto žiada zistenie polohy: pravidelné obnovenie počasia, potiahnutie nadol, tlačidlo v nastavení. */
enum class LocateTrigger { REGULAR, PULL, MANUAL }

object WeatherAuto {
    const val SUFFIX = " (približne)"
    const val UNKNOWN_NAME = "Približná poloha"

    /** Poloha sa obnovuje najviac raz za 45 min (so stiahnutím počasia, nie častejšie). */
    const val REFRESH_MS = 45 * 60_000L
    /** Potiahnutie nadol: najskôr po 10 min od poslednej polohy. */
    const val PULL_MIN_MS = 10 * 60_000L
    /** Po neúspechu (bez siete) znova najskôr o 5 min; pri potiahnutí nadol o 1 min. */
    const val RETRY_MS = 5 * 60_000L
    const val PULL_RETRY_MS = 60_000L
    /** Pri posune pod 5 km sa súradnice (a teda ani počasie) nemenia. */
    const val MOVE_KM = 5.0
    /** Poloha zo siete staršia ako deň sa nepovažuje za aktuálnu (telefón sa mohol presunúť). */
    const val NETWORK_MAX_AGE_MS = 24 * 3600_000L
    /** Uložená poloha sa ako poslednú záchranu použije najviac 14 dní. */
    const val CACHE_MAX_AGE_MS = 14 * 86_400_000L

    /** Adresy IP služieb (HTTPS, bez kľúča) – skúšajú sa po poradí, kým jedna neodpovie. */
    val IP_URLS = listOf("https://ipwho.is/", "https://get.geojs.io/v1/ip/geo.json", "https://ipapi.co/json/")

    fun valid(lat: Double, lon: Double) = lat in -90.0..90.0 && lon in -180.0..180.0 && !(lat == 0.0 && lon == 0.0)

    /** Na ~1 km (stačí na počasie a neukladá presnú polohu). */
    fun round(v: Double) = (v * 100).roundToInt() / 100.0

    fun distanceKm(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double = SunTimes.distanceKm(lat1, lon1, lat2, lon2)

    /** Uložený režim; bez neho: vybrané mesto = ručne, inak (nič / poloha telefónu z verzie pred 1.69.8) = automaticky. */
    fun mode(stored: String?, s: WeatherSettings): WeatherMode =
        runCatching { WeatherMode.valueOf(stored ?: "") }.getOrNull()
            ?: if (s.source == WeatherSource.CITY) WeatherMode.MANUAL else WeatherMode.AUTO

    /**
     * Nastavenie, podľa ktorého sa počasie ukáže (karta, ranný prehľad, slnko): v automatickom režime s polohou
     * to je zistená poloha, bez nej (zatiaľ) pôvodné nastavenie – posledné mesto, uložená poloha alebo Domov.
     */
    fun effective(s: WeatherSettings, mode: WeatherMode, fix: AutoFix?): WeatherSettings =
        if (mode == WeatherMode.AUTO && fix != null) s.copy(source = WeatherSource.PHONE, name = fix.label(), lat = fix.lat, lon = fix.lon) else s

    /** Názov bez „(približne)“ (napr. pre popis polohy slnka). */
    fun plainName(n: String) = n.removeSuffix(SUFFIX)

    /**
     * Treba teraz zistiť polohu? Čistá funkcia: [lastTry] = posledný pokus (aj neúspešný), 0 = nikdy.
     * [canUpgrade] = appka má povolenie na približnú polohu: odhad podľa IP sa vtedy vymení za polohu zo siete
     * hneď pri najbližšej príležitosti (po 5 min od posledného pokusu), nečaká sa 45 min.
     */
    fun shouldLocate(fix: AutoFix?, lastTry: Long, now: Long, trigger: LocateTrigger, canUpgrade: Boolean = false): Boolean {
        if (trigger == LocateTrigger.MANUAL) return true
        if (lastTry > now || (fix != null && fix.at > now)) return true // čas v telefóne posunutý dozadu
        val sinceTry = now - lastTry
        val retry = if (trigger == LocateTrigger.PULL) PULL_RETRY_MS else RETRY_MS
        if (fix == null) return sinceTry >= retry
        if (canUpgrade && fix.source == FixSource.IP && sinceTry >= RETRY_MS) return true
        val age = now - fix.at
        val min = if (trigger == LocateTrigger.PULL) PULL_MIN_MS else REFRESH_MS
        return age >= min && sinceTry >= retry
    }

    /** Presunul sa telefón o viac ako [MOVE_KM]? */
    fun moved(old: AutoFix?, lat: Double, lon: Double): Boolean =
        old == null || distanceKm(old.lat, old.lon, lat, lon) > MOVE_KM

    /** Treba zistiť názov mesta (nová poloha, presun nad 5 km alebo uložená poloha bez názvu)? IP služba názov dá sama. */
    fun needsName(old: AutoFix?, raw: RawFix): Boolean =
        raw.name.isBlank() && (moved(old, raw.lat, raw.lon) || old?.name.isNullOrBlank())

    /**
     * Výber zdroja: poloha zo siete (ak je čerstvá), inak IP odhad, inak posledná uložená poloha.
     * Vráti surovú polohu, alebo null (potom ostáva stará poloha); [Pick.fromCache] = nič nové sa nezistilo.
     */
    data class Pick(val raw: RawFix?, val fromCache: AutoFix?)

    fun choose(network: RawFix?, ip: RawFix?, cached: AutoFix?, now: Long): Pick? = when {
        network != null && now - network.time in -60_000..NETWORK_MAX_AGE_MS && valid(network.lat, network.lon) -> Pick(network, null)
        ip != null && valid(ip.lat, ip.lon) -> Pick(ip, null)
        cached != null && now - cached.at in 0..CACHE_MAX_AGE_MS -> Pick(null, cached)
        else -> null
    }

    /**
     * Nová uložená poloha. Pri posune do 5 km ostanú pôvodné súradnice aj názov (počasie sa nestiahne znova),
     * aktualizuje sa len čas a zdroj. Inak nové súradnice (na ~1 km) a názov [name] (alebo z IP služby).
     */
    fun merge(old: AutoFix?, raw: RawFix, name: String?, now: Long): AutoFix {
        if (old != null && old.name.isNotBlank() && !moved(old, raw.lat, raw.lon)) return old.copy(source = raw.source, at = now)
        val n = raw.name.ifBlank { name.orEmpty() }.ifBlank { old?.takeIf { !moved(it, raw.lat, raw.lon) }?.name.orEmpty() }
        return AutoFix(round(raw.lat), round(raw.lon), n.trim(), raw.source, now)
    }

    /** Popis zdroja pre nastavenie. */
    fun sourceText(f: AutoFix): String = when (f.source) {
        FixSource.NETWORK -> "podľa mobilnej siete alebo WiFi"
        FixSource.IP -> "podľa IP adresy – cez mobilné dáta to môže byť väčšie mesto v okolí"
    }

    // ------------------------------------------------------------------ odpovede služieb

    private fun num(o: JSONObject, k: String): Double? {
        if (!o.has(k) || o.isNull(k)) return null
        val v = o.opt(k)
        return when (v) {
            is Number -> v.toDouble()
            is String -> v.trim().toDoubleOrNull()
            else -> null
        }?.takeIf { !it.isNaN() }
    }

    /**
     * Odpoveď IP služby (ipwho.is, geojs.io, ipapi.co, ipinfo.io) → poloha a mesto. Chyba služby, zlý JSON alebo
     * súradnice 0,0 → null.
     */
    fun parseIp(raw: String, now: Long): RawFix? {
        val o = runCatching { JSONObject(raw) }.getOrNull() ?: return null
        if (o.optBoolean("error", false) || (o.has("success") && !o.optBoolean("success", true))) return null
        var lat = num(o, "latitude")
        var lon = num(o, "longitude")
        if ((lat == null || lon == null) && o.has("loc")) {
            val p = o.optString("loc").split(',')
            lat = p.getOrNull(0)?.trim()?.toDoubleOrNull()
            lon = p.getOrNull(1)?.trim()?.toDoubleOrNull()
        }
        if (lat == null || lon == null || !valid(lat, lon)) return null
        return RawFix(lat, lon, now, FixSource.IP, o.optString("city").trim())
    }

    fun reverseUrl(lat: Double, lon: Double): String =
        "https://nominatim.openstreetmap.org/reverse?format=jsonv2&zoom=10&accept-language=sk&lat=" +
            String.format(Locale.US, "%.2f", lat) + "&lon=" + String.format(Locale.US, "%.2f", lon)

    /** Odpoveď Nominatim → mesto/obec (nie okres ani kraj, ak je mesto známe). */
    fun parseReverse(raw: String): String? {
        val a = runCatching { JSONObject(raw).optJSONObject("address") }.getOrNull() ?: return null
        return listOf("city", "town", "village", "municipality", "hamlet", "suburb", "county")
            .firstNotNullOfOrNull { a.optString(it).trim().takeIf { v -> v.isNotEmpty() } }
    }

    /** Názov z Android Geocoder: obec/mesto, inak okres, inak kraj. */
    fun pickName(locality: String?, subAdmin: String?, admin: String?): String? =
        listOf(locality, subAdmin, admin).firstNotNullOfOrNull { it?.trim()?.takeIf { v -> v.isNotEmpty() } }

    // ------------------------------------------------------------------ text pre používateľa

    /** Krátky popis stavu pre nastavenie. */
    fun status(mode: WeatherMode, fix: AutoFix?, hasPermission: Boolean): String = when {
        mode == WeatherMode.MANUAL -> "Mesto je vybrané ručne."
        fix == null -> "Poloha sa ešte nezistila."
        else -> fix.label() + " · " + sourceText(fix) + if (!hasPermission && fix.source == FixSource.IP) " · bez povolenia polohy" else ""
    }
}
