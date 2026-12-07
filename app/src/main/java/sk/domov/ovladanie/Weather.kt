package sk.domov.ovladanie

import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.time.LocalDate
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/*
 * Jednoduché počasie z Open-Meteo (bez kľúča) – bez Androidu, testuje sa v tools/WeatherTest.kt.
 * Predpoveď: https://api.open-meteo.com/v1/forecast, hľadanie miest: https://geocoding-api.open-meteo.com/v1/search (language=sk).
 */

/** Ikona počasia (UI ju preloží na Material Symbols). */
enum class WeatherIcon { CLEAR_DAY, CLEAR_NIGHT, PARTLY_DAY, PARTLY_NIGHT, CLOUDY, FOG, DRIZZLE, RAIN, HEAVY_RAIN, FREEZING, SNOW, STORM, UNKNOWN }

data class WeatherKind(val text: String, val icon: WeatherIcon)

/** WMO kódy počasia (Open-Meteo `weather_code`) → slovenský popis a ikona. */
object Wmo {
    fun of(code: Int?, isDay: Boolean = true): WeatherKind = when (code) {
        0 -> WeatherKind("Jasno", if (isDay) WeatherIcon.CLEAR_DAY else WeatherIcon.CLEAR_NIGHT)
        1 -> WeatherKind("Prevažne jasno", if (isDay) WeatherIcon.PARTLY_DAY else WeatherIcon.PARTLY_NIGHT)
        2 -> WeatherKind("Polojasno", if (isDay) WeatherIcon.PARTLY_DAY else WeatherIcon.PARTLY_NIGHT)
        3 -> WeatherKind("Zamračené", WeatherIcon.CLOUDY)
        45 -> WeatherKind("Hmla", WeatherIcon.FOG)
        48 -> WeatherKind("Hmla s námrazou", WeatherIcon.FOG)
        51 -> WeatherKind("Slabé mrholenie", WeatherIcon.DRIZZLE)
        53 -> WeatherKind("Mrholenie", WeatherIcon.DRIZZLE)
        55 -> WeatherKind("Silné mrholenie", WeatherIcon.DRIZZLE)
        56 -> WeatherKind("Mrznúce mrholenie", WeatherIcon.FREEZING)
        57 -> WeatherKind("Silné mrznúce mrholenie", WeatherIcon.FREEZING)
        61 -> WeatherKind("Slabý dážď", WeatherIcon.RAIN)
        63 -> WeatherKind("Dážď", WeatherIcon.RAIN)
        65 -> WeatherKind("Silný dážď", WeatherIcon.HEAVY_RAIN)
        66 -> WeatherKind("Mrznúci dážď", WeatherIcon.FREEZING)
        67 -> WeatherKind("Silný mrznúci dážď", WeatherIcon.FREEZING)
        71 -> WeatherKind("Slabé sneženie", WeatherIcon.SNOW)
        73 -> WeatherKind("Sneženie", WeatherIcon.SNOW)
        75 -> WeatherKind("Silné sneženie", WeatherIcon.SNOW)
        77 -> WeatherKind("Snehové zrná", WeatherIcon.SNOW)
        80 -> WeatherKind("Slabé prehánky", WeatherIcon.RAIN)
        81 -> WeatherKind("Prehánky", WeatherIcon.RAIN)
        82 -> WeatherKind("Silné prehánky", WeatherIcon.HEAVY_RAIN)
        85 -> WeatherKind("Snehové prehánky", WeatherIcon.SNOW)
        86 -> WeatherKind("Silné snehové prehánky", WeatherIcon.SNOW)
        95 -> WeatherKind("Búrka", WeatherIcon.STORM)
        96 -> WeatherKind("Búrka s krúpami", WeatherIcon.STORM)
        99 -> WeatherKind("Silná búrka s krúpami", WeatherIcon.STORM)
        else -> WeatherKind("Neznáme počasie", WeatherIcon.UNKNOWN)
    }
}

data class WeatherNow(
    val time: String, val temp: Double, val feels: Double?, val code: Int?, val isDay: Boolean, val wind: Double?,
    /** Smer, odkiaľ fúka (°, 0 = sever); od 1.69.4, v starej cache chýba. */
    val windDir: Int? = null,
)
data class WeatherDay(
    val date: String, val code: Int?, val max: Double, val min: Double, val precip: Int?,
    /** Od 1.69.4 (v starej cache null): úhrn zrážok (mm), najväčší vietor a nárazy (km/h). */
    val rainSum: Double? = null, val windMax: Double? = null, val gustMax: Double? = null,
)
data class WeatherHour(
    val time: String, val temp: Double, val code: Int?, val precip: Int?, val isDay: Boolean,
    /** Od 1.69.4 (v starej cache null): zrážky za hodinu (mm), vietor a nárazy (km/h), smer odkiaľ fúka (°). */
    val rain: Double? = null, val wind: Double? = null, val windDir: Int? = null, val gust: Double? = null,
)
data class Forecast(val now: WeatherNow, val days: List<WeatherDay>, val hours: List<WeatherHour>, val timezone: String = "")

/** Miesto z hľadania. */
data class Place(val name: String, val admin: String, val country: String, val lat: Double, val lon: Double) {
    val label: String get() = listOf(name, admin, country).filter { it.isNotBlank() }.distinct().joinToString(", ")
}

object WeatherApi {
    const val FORECAST = "https://api.open-meteo.com/v1/forecast"
    const val GEOCODING = "https://geocoding-api.open-meteo.com/v1/search"

    private fun coord(v: Double) = String.format(Locale.US, "%.4f", v)

    fun forecastUrl(lat: Double, lon: Double): String = "$FORECAST?latitude=${coord(lat)}&longitude=${coord(lon)}" +
        "&current=temperature_2m,apparent_temperature,weather_code,wind_speed_10m,wind_direction_10m,is_day" +
        "&hourly=temperature_2m,weather_code,precipitation_probability,is_day,precipitation,wind_speed_10m,wind_direction_10m,wind_gusts_10m" +
        "&daily=weather_code,temperature_2m_max,temperature_2m_min,precipitation_probability_max,precipitation_sum,wind_speed_10m_max,wind_gusts_10m_max" +
        "&timezone=auto&forecast_days=6&wind_speed_unit=kmh"

    fun searchUrl(query: String): String = "$GEOCODING?name=${URLEncoder.encode(query.trim(), "UTF-8")}&count=8&language=sk&format=json"

    private fun num(a: JSONArray?, i: Int): Double? = if (a == null || i >= a.length() || a.isNull(i)) null else a.optDouble(i).takeIf { !it.isNaN() }
    private fun int(a: JSONArray?, i: Int): Int? = num(a, i)?.roundToInt()
    private fun numOf(o: JSONObject, k: String): Double? = if (!o.has(k) || o.isNull(k)) null else o.optDouble(k).takeIf { !it.isNaN() }

    /** Rozparsuje odpoveď predpovede. Chybná odpoveď → IllegalArgumentException so slovenskou správou. */
    fun parseForecast(raw: String): Forecast {
        val o = try { JSONObject(raw) } catch (e: Exception) { throw IllegalArgumentException("Nečitateľná odpoveď servera počasia.") }
        if (o.optBoolean("error", false)) throw IllegalArgumentException("Server počasia odmietol požiadavku: ${o.optString("reason")}")
        val c = o.optJSONObject("current") ?: throw IllegalArgumentException("V odpovedi chýba aktuálne počasie.")
        val temp = numOf(c, "temperature_2m") ?: throw IllegalArgumentException("V odpovedi chýba teplota.")
        val now = WeatherNow(
            time = c.optString("time"),
            temp = temp,
            feels = numOf(c, "apparent_temperature"),
            code = numOf(c, "weather_code")?.roundToInt(),
            isDay = (numOf(c, "is_day") ?: 1.0) >= 0.5,
            wind = numOf(c, "wind_speed_10m"),
            windDir = numOf(c, "wind_direction_10m")?.roundToInt(),
        )
        val days = ArrayList<WeatherDay>()
        o.optJSONObject("daily")?.let { d ->
            val t = d.optJSONArray("time") ?: JSONArray()
            for (i in 0 until t.length()) {
                val max = num(d.optJSONArray("temperature_2m_max"), i) ?: continue
                val min = num(d.optJSONArray("temperature_2m_min"), i) ?: continue
                days += WeatherDay(
                    t.optString(i), int(d.optJSONArray("weather_code"), i), max, min, int(d.optJSONArray("precipitation_probability_max"), i),
                    rainSum = num(d.optJSONArray("precipitation_sum"), i), windMax = num(d.optJSONArray("wind_speed_10m_max"), i),
                    gustMax = num(d.optJSONArray("wind_gusts_10m_max"), i),
                )
            }
        }
        val hours = ArrayList<WeatherHour>()
        o.optJSONObject("hourly")?.let { h ->
            val t = h.optJSONArray("time") ?: JSONArray()
            for (i in 0 until t.length()) {
                val tp = num(h.optJSONArray("temperature_2m"), i) ?: continue
                hours += WeatherHour(t.optString(i), tp, int(h.optJSONArray("weather_code"), i), int(h.optJSONArray("precipitation_probability"), i),
                    (num(h.optJSONArray("is_day"), i) ?: 1.0) >= 0.5,
                    rain = num(h.optJSONArray("precipitation"), i), wind = num(h.optJSONArray("wind_speed_10m"), i),
                    windDir = int(h.optJSONArray("wind_direction_10m"), i), gust = num(h.optJSONArray("wind_gusts_10m"), i))
            }
        }
        return Forecast(now, days, hours, o.optString("timezone"))
    }

    /**
     * Uložená odpoveď z verzie pred 1.69.4 (bez vetra a zrážok po hodinách) – stále sa dá prečítať (polia sú voliteľné),
     * len sa pri najbližšom otvorení stiahne nová (rovnaké pravidlá ako po 30 min, vrátane pauzy po chybe).
     */
    fun isOldFormat(raw: String): Boolean = runCatching {
        val h = JSONObject(raw).optJSONObject("hourly") ?: return@runCatching true
        !h.has("wind_speed_10m") || !h.has("precipitation")
    }.getOrDefault(true)

    fun parsePlaces(raw: String): List<Place> {
        val o = try { JSONObject(raw) } catch (e: Exception) { throw IllegalArgumentException("Nečitateľná odpoveď servera počasia.") }
        val a = o.optJSONArray("results") ?: return emptyList()
        return (0 until a.length()).mapNotNull { i ->
            val p = a.optJSONObject(i) ?: return@mapNotNull null
            val lat = numOf(p, "latitude") ?: return@mapNotNull null
            val lon = numOf(p, "longitude") ?: return@mapNotNull null
            val name = p.optString("name").takeIf { it.isNotBlank() } ?: return@mapNotNull null
            Place(name, p.optString("admin1"), p.optString("country"), lat, lon)
        }
    }
}

/** Nastavenie počasia (zálohuje sa). */
enum class WeatherSource { NONE, PHONE, CITY }

data class WeatherSettings(
    val visible: Boolean = true,
    val source: WeatherSource = WeatherSource.NONE,
    val name: String = "",
    val lat: Double? = null,
    val lon: Double? = null,
) {
    fun toJson(): String = JSONObject().put("visible", visible).put("source", source.name).put("name", name)
        .apply { if (lat != null && lon != null) { put("lat", lat); put("lon", lon) } }.toString()

    companion object {
        fun fromJson(raw: String?): WeatherSettings {
            if (raw.isNullOrBlank()) return WeatherSettings()
            return try {
                val o = JSONObject(raw)
                WeatherSettings(
                    visible = o.optBoolean("visible", true),
                    source = runCatching { WeatherSource.valueOf(o.optString("source")) }.getOrDefault(WeatherSource.NONE),
                    name = o.optString("name"),
                    lat = if (o.has("lat")) o.optDouble("lat").takeIf { !it.isNaN() } else null,
                    lon = if (o.has("lon")) o.optDouble("lon").takeIf { !it.isNaN() } else null,
                )
            } catch (e: Exception) {
                WeatherSettings()
            }
        }
    }
}

data class WeatherLocation(val name: String, val lat: Double, val lon: Double)

/** Uložená posledná odpoveď. */
data class WeatherCache(val raw: String, val fetchedAt: Long, val lat: Double, val lon: Double) {
    fun toJson(): String = JSONObject().put("raw", raw).put("at", fetchedAt).put("lat", lat).put("lon", lon).toString()

    companion object {
        fun fromJson(s: String?): WeatherCache? = runCatching {
            val o = JSONObject(s ?: return null)
            WeatherCache(o.getString("raw"), o.getLong("at"), o.getDouble("lat"), o.getDouble("lon"))
        }.getOrNull()
    }
}

object WeatherPolicy {
    const val MAX_AGE_MS = 30 * 60_000L
    /** Aj ručné obnovenie najviac raz za minútu. */
    const val FORCE_MIN_MS = 60_000L
    /** Po neúspechu to skúsiť znova najskôr o 2 minúty (pokiaľ nejde o ručné obnovenie). */
    const val RETRY_MS = 2 * 60_000L
    /** Staršie údaje sa stále ukazujú, len s poznámkou. */
    const val STALE_MS = 6 * 3600_000L

    /** Kde ukazovať počasie: vybrané miesto, inak poloha domu z nastavenia západu slnka, inak nikde (ukáže sa nastavenie). */
    fun location(s: WeatherSettings, homeLat: Double?, homeLon: Double?): WeatherLocation? = when {
        s.source != WeatherSource.NONE && s.lat != null && s.lon != null ->
            WeatherLocation(s.name.ifBlank { if (s.source == WeatherSource.PHONE) "Poloha telefónu" else "Vybrané miesto" }, s.lat, s.lon)
        homeLat != null && homeLon != null -> WeatherLocation("Domov", homeLat, homeLon)
        else -> null
    }

    fun samePlace(c: WeatherCache, l: WeatherLocation): Boolean = abs(c.lat - l.lat) < 0.01 && abs(c.lon - l.lon) < 0.01

    /** Treba stiahnuť nové údaje? */
    fun shouldFetch(cache: WeatherCache?, loc: WeatherLocation?, now: Long, force: Boolean, lastAttempt: Long = 0L, outdated: Boolean = false): Boolean {
        if (loc == null) return false
        if (cache == null || !samePlace(cache, loc)) return force || now - lastAttempt >= RETRY_MS || lastAttempt > now
        val age = now - cache.fetchedAt
        if (age < 0) return true // zmenený čas v telefóne
        if (force) return age >= FORCE_MIN_MS && now - lastAttempt >= FORCE_MIN_MS
        // outdated = cache v starom formáte (napr. bez vetra po hodinách) → ako keby mala 30 min
        return (age >= MAX_AGE_MS || outdated) && (now - lastAttempt >= RETRY_MS || lastAttempt > now)
    }

    fun ageText(fetchedAt: Long, now: Long): String {
        val min = ((now - fetchedAt) / 60_000L).coerceAtLeast(0)
        return when {
            min < 1 -> "aktualizované práve teraz"
            min < 60 -> "aktualizované pred $min min"
            min < 48 * 60 -> "aktualizované pred ${min / 60} h"
            else -> "aktualizované pred ${min / 1440} dňami"
        }
    }

    fun isStale(fetchedAt: Long, now: Long) = now - fetchedAt >= STALE_MS

    private val DAYS = listOf("Po", "Ut", "St", "Št", "Pi", "So", "Ne")

    /** Skratka dňa ("Po".."Ne"); dnes = "Dnes". */
    fun dayName(date: String, today: String): String = runCatching {
        if (date == today) "Dnes" else DAYS[LocalDate.parse(date).dayOfWeek.value - 1]
    }.getOrDefault(date.takeLast(5))

    /** Dni pre pás predpovede: nasledujúcich [n] dní po dnešku (podľa dátumu v aktuálnom čase miesta). */
    fun nextDays(f: Forecast, n: Int = 5): List<WeatherDay> {
        val today = f.now.time.take(10)
        val i = f.days.indexOfFirst { it.date == today }
        return if (i >= 0) f.days.drop(i + 1).take(n) else f.days.take(n)
    }

    fun today(f: Forecast): WeatherDay? = f.days.firstOrNull { it.date == f.now.time.take(10) } ?: f.days.firstOrNull()

    /** Hodiny od aktuálnej hodiny ďalej (podľa miestneho času miesta, napr. "2026-11-16T20:15" → od 20:00). */
    fun nextHours(f: Forecast, n: Int = 12): List<WeatherHour> {
        val hour = f.now.time.take(13)
        val i = f.hours.indexOfFirst { it.time.take(13) >= hour }
        return if (i < 0) emptyList() else f.hours.drop(i).take(n)
    }

    fun temp(t: Double): String = "${t.roundToInt().let { if (it == 0) 0 else it }}°"
}

/**
 * Vybraný deň v páse predpovede (1.69.3). Drží sa len v pamäti karty (nie rememberSaveable, nič sa neukladá),
 * spolu s dátumom „dnes“ v čase výberu – po polnoci už výber neplatí a karta je späť na dnešku.
 */
data class WeatherDayPick(val date: String, val pickedOn: String)

/** Dni a hodinový rozpis pre ľubovoľný deň predpovede – bez Androidu, testuje tools/WeatherTest.kt. */
object WeatherDays {
    /** Koľko dní je v páse (dnes + 5; Open-Meteo forecast_days=6). */
    const val STRIP = 6
    /** Rozpis na dnes: hodín od aktuálnej hodiny (ako doteraz). */
    const val TODAY_HOURS = 12

    private val NAMES = listOf("Pondelok", "Utorok", "Streda", "Štvrtok", "Piatok", "Sobota", "Nedeľa")

    fun zone(f: Forecast): java.time.ZoneId =
        runCatching { java.time.ZoneId.of(f.timezone) }.getOrNull() ?: java.time.ZoneId.systemDefault()

    /**
     * Dnešný dátum na mieste predpovede podľa hodín telefónu – nie podľa času v uložených údajoch
     * (pri starej cache by inak „Dnes“ ostalo na včerajšku).
     */
    fun today(f: Forecast, nowMs: Long): String =
        java.time.Instant.ofEpochMilli(nowMs).atZone(zone(f)).toLocalDate().toString()

    /** Aktuálna hodina na mieste ("yyyy-MM-ddTHH"). */
    fun hourKey(f: Forecast, nowMs: Long): String =
        java.time.Instant.ofEpochMilli(nowMs).atZone(zone(f)).toLocalDateTime().toString().take(13)

    /** Pás: dnes a nasledujúce dni (staršie dni z cache sa vynechajú). */
    fun strip(f: Forecast, today: String, n: Int = STRIP): List<WeatherDay> = f.days.filter { it.date >= today }.take(n)

    /** Hodiny rozdelené podľa dňa (kľúč = dátum "yyyy-MM-dd"), v poradí z odpovede. */
    fun hoursByDay(hours: List<WeatherHour>): Map<String, List<WeatherHour>> = hours.groupBy { it.time.take(10) }

    /** Najmenší krok medzi hodinami v hodinách (Open-Meteo hourly = 1). */
    fun stepHours(hours: List<WeatherHour>): Int? = hours.zipWithNext { a, b ->
        runCatching { java.time.Duration.between(java.time.LocalDateTime.parse(a.time), java.time.LocalDateTime.parse(b.time)).toHours().toInt() }.getOrNull()
    }.filterNotNull().filter { it > 0 }.minOrNull()

    /**
     * Rozpis pre deň [date]: dnes = [TODAY_HOURS] hodín od aktuálnej hodiny (môže prejsť cez polnoc, ako doteraz),
     * iný deň = všetky hodiny toho dňa (00:00–23:00).
     */
    fun detailHours(f: Forecast, date: String, today: String, hourKey: String): List<WeatherHour> =
        if (date == today) {
            val i = f.hours.indexOfFirst { it.time.take(13) >= hourKey }
            if (i < 0) emptyList() else f.hours.drop(i).take(TODAY_HOURS)
        } else {
            hoursByDay(f.hours)[date].orEmpty()
        }

    /**
     * Ktorý deň karta ukazuje. Výber platí len v ten istý deň, keď vznikol, len pre budúci deň a len ak ho predpoveď má –
     * inak (polnoc, zmena času, nové údaje bez toho dňa) je to vždy dnes.
     */
    fun effective(pick: WeatherDayPick?, today: String, available: Collection<String>): String =
        if (pick != null && pick.pickedOn == today && pick.date > today && pick.date in available) pick.date else today

    /** Stav karty: ktorý deň je vybraný (null = dnes) a či je rozpis otvorený. */
    data class Card(val pick: WeatherDayPick?, val expanded: Boolean)

    /**
     * Ťuknutie na deň v páse: deň, ktorý je práve otvorený → zavrieť rozpis a späť na dnes;
     * inak otvoriť rozpis toho dňa (dnes = bez výberu).
     */
    fun tap(c: Card, date: String, today: String, available: Collection<String>): Card =
        if (c.expanded && effective(c.pick, today, available) == date) Card(null, false)
        else Card(if (date <= today || date !in available) null else WeatherDayPick(date, today), true)

    /** Ťuknutie na kartu mimo pásu: otvoriť/zavrieť rozpis; zatvorenie vždy vráti výber na dnes. */
    fun toggle(c: Card): Card = if (c.expanded) Card(null, false) else Card(null, true)

    /** Návrat z pozadia, odchod z obrazovky, tlačidlo „Dnes“: rozpis ostane otvorený, deň = dnes. */
    fun reset(c: Card): Card = c.copy(pick = null)

    /** Nadpis rozpisu: "Dnes", "Zajtra", inak "Streda 3. 12.". */
    fun title(date: String, today: String): String = runCatching {
        val d = LocalDate.parse(date)
        when (d) {
            LocalDate.parse(today) -> "Dnes"
            LocalDate.parse(today).plusDays(1) -> "Zajtra ${d.dayOfMonth}. ${d.monthValue}."
            else -> "${NAMES[d.dayOfWeek.value - 1]} ${d.dayOfMonth}. ${d.monthValue}."
        }
    }.getOrDefault(date)

    /**
     * Súhrn dňa pod nadpisom: "Max 5° · Min -1° · Zrážky 40 %, 3,2 mm · Vietor do 25 km/h, nárazy 45".
     * Úhrn len ak > 0, nárazy len ak sú aspoň o 10 km/h silnejšie ako vietor; stará cache bez týchto údajov → ako v 1.69.3.
     */
    fun summary(d: WeatherDay): String {
        val rain = WeatherFmt.mm(d.rainSum)
        val precip = when {
            d.precip != null && rain != null -> "Zrážky ${d.precip} %, $rain"
            d.precip != null -> "Zrážky ${d.precip} %"
            rain != null -> "Zrážky $rain"
            else -> null
        }
        val wind = d.windMax?.let { w ->
            "Vietor do ${w.roundToInt()} km/h" + (d.gustMax?.takeIf { it - w >= WeatherFmt.GUST_GAP }?.let { ", nárazy ${it.roundToInt()}" } ?: "")
        }
        return listOfNotNull("Max ${WeatherPolicy.temp(d.max)}", "Min ${WeatherPolicy.temp(d.min)}", precip, wind).joinToString(" · ")
    }
}

/** Vietor a zrážky po slovensky (1.69.4) – bez Androidu. */
object WeatherFmt {
    /** Nárazy sa ukážu, len ak sú aspoň o toľko km/h silnejšie ako priemerný vietor. */
    const val GUST_GAP = 10.0

    private val DIRS = listOf("S", "SV", "V", "JV", "J", "JZ", "Z", "SZ")

    /** Smer, odkiaľ fúka (meteorologický, 0° = zo severu) → S, SV, V, JV, J, JZ, Z, SZ (po 45°). */
    fun dir(deg: Int?): String? {
        if (deg == null) return null
        val d = ((deg % 360) + 360) % 360
        return DIRS[((d + 22.5) / 45.0).toInt() % 8]
    }

    /** Zrážky: null/0 → null; < 10 mm s jedným desatinným miestom a čiarkou ("0,4 mm"), inak celé ("12 mm"). */
    fun mm(v: Double?): String? {
        if (v == null || v < 0.05) return null
        return if (v < 9.95) String.format(Locale.US, "%.1f mm", v).replace('.', ',') else "${v.roundToInt()} mm"
    }

    /** Hodinový vietor do stĺpca: "12 SV" (km/h a smer, odkiaľ fúka; bezvetrie "0"). */
    fun windShort(speed: Double?, deg: Int?): String? {
        val s = speed?.roundToInt() ?: return null
        val d = dir(deg)
        return if (d != null && s > 0) "$s $d" else "$s"
    }

    /** Nárazy do stĺpca, len keď sú výrazné: "n. 45". */
    fun gustShort(speed: Double?, gust: Double?): String? =
        gust?.takeIf { speed != null && it - speed >= GUST_GAP }?.let { "n. ${it.roundToInt()}" }

    /** Aktuálny vietor do riadku karty: "Vietor 12 km/h SV". */
    fun windNow(speed: Double?, deg: Int?): String? = speed?.let { s ->
        val r = s.roundToInt()
        "Vietor $r km/h" + (dir(deg)?.takeIf { r > 0 }?.let { " $it" } ?: "")
    }
}
