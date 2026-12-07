import org.json.JSONObject
import sk.domov.ovladanie.*
import java.io.File

// Počasie: WMO kódy, parsovanie odpovede Open-Meteo (skutočná odpoveď v tools/testdata/weather), cache a obmedzenie obnovovania.

fun check(name: String, cond: Boolean) {
    println((if (cond) "OK   " else "FAIL ") + name)
    if (!cond) throw RuntimeException("FAIL: $name")
}

fun main() {
    // ---- WMO
    val codes = listOf(0, 1, 2, 3, 45, 48, 51, 53, 55, 56, 57, 61, 63, 65, 66, 67, 71, 73, 75, 77, 80, 81, 82, 85, 86, 95, 96, 99)
    check("všetky WMO kódy majú slovenský text a ikonu", codes.all { Wmo.of(it).icon != WeatherIcon.UNKNOWN && Wmo.of(it).text.isNotBlank() })
    check("texty sa neopakujú", codes.map { Wmo.of(it).text }.toSet().size == codes.size)
    check("jasno cez deň / v noci", Wmo.of(0).let { it.text == "Jasno" && it.icon == WeatherIcon.CLEAR_DAY } && Wmo.of(0, isDay = false).icon == WeatherIcon.CLEAR_NIGHT)
    check("polojasno v noci", Wmo.of(2, false) == WeatherKind("Polojasno", WeatherIcon.PARTLY_NIGHT))
    check("dážď, silný dážď, búrka, sneženie, hmla", Wmo.of(61).text == "Slabý dážď" && Wmo.of(65).icon == WeatherIcon.HEAVY_RAIN &&
        Wmo.of(95).text == "Búrka" && Wmo.of(73).icon == WeatherIcon.SNOW && Wmo.of(45).icon == WeatherIcon.FOG && Wmo.of(66).icon == WeatherIcon.FREEZING)
    check("neznámy / chýbajúci kód", Wmo.of(42).icon == WeatherIcon.UNKNOWN && Wmo.of(null).text == "Neznáme počasie")

    // ---- parsovanie skutočnej odpovede
    val raw = File("tools/testdata/weather/forecast-bratislava.json").readText()
    val f = WeatherApi.parseForecast(raw)
    val src = JSONObject(raw)
    check("aktuálne: teplota, pocitová, vietor, kód, deň/noc", f.now.temp == src.getJSONObject("current").getDouble("temperature_2m") &&
        f.now.feels == src.getJSONObject("current").getDouble("apparent_temperature") && f.now.wind != null && f.now.code != null &&
        f.now.isDay == (src.getJSONObject("current").getInt("is_day") == 1))
    check("6 dní a 144 hodín", f.days.size == 6 && f.hours.size == 144 && f.timezone == "Europe/Bratislava")
    // východ a západ slnka sa z Open-Meteo už neberú (jediný zdroj je výpočet SunTimes v telefóne)
    check("adresa API nežiada sunrise/sunset", !WeatherApi.forecastUrl(48.7, 18.2).contains("sunrise"))
    check("dnes = prvý deň", WeatherPolicy.today(f)?.date == f.now.time.take(10))
    val next = WeatherPolicy.nextDays(f)
    check("pás predpovede: 5 nasledujúcich dní", next.size == 5 && next.first().date > f.now.time.take(10))
    val hrs = WeatherPolicy.nextHours(f)
    check("12 hodín od aktuálnej hodiny", hrs.size == 12 && hrs.first().time.take(13) == f.now.time.take(13))
    check("adresa API: všetky parametre, °C, km/h, auto časové pásmo", WeatherApi.forecastUrl(48.14816, 17.10674).let {
        it.startsWith("https://api.open-meteo.com/v1/forecast?latitude=48.1482&longitude=17.1067") && it.contains("timezone=auto") &&
            it.contains("daily=weather_code,temperature_2m_max,temperature_2m_min,precipitation_probability_max") && it.contains("wind_speed_unit=kmh") && !it.contains("fahrenheit")
    })
    // chýbajúce hodnoty (null) a chybné odpovede
    val partial = """{"current":{"time":"2026-11-16T10:00","temperature_2m":-0.4,"weather_code":null},
        "daily":{"time":["2026-11-16","2026-11-17"],"weather_code":[3,null],"temperature_2m_max":[2.0,null],"temperature_2m_min":[-3.0,1.0]},
        "hourly":{"time":["2026-11-16T09:00","2026-11-16T10:00","2026-11-16T11:00"],"temperature_2m":[0.1,null,0.5]}}"""
    val p = WeatherApi.parseForecast(partial)
    check("chýbajúce hodnoty sa preskočia", p.now.feels == null && p.now.code == null && p.now.isDay && p.days.size == 1 && p.hours.size == 2 && p.days[0].precip == null)
    check("-0,4 ° → 0°, -3 → -3°", WeatherPolicy.temp(-0.4) == "0°" && WeatherPolicy.temp(-3.0) == "-3°" && WeatherPolicy.temp(14.5) == "15°")
    check("hodiny po chýbajúcej hodnote", WeatherPolicy.nextHours(p).first().time == "2026-11-16T11:00")
    fun err(s: String) = runCatching { WeatherApi.parseForecast(s) }.exceptionOrNull()?.message
    check("chybná odpoveď → slovenská chyba", err("<html>") == "Nečitateľná odpoveď servera počasia." && err("{}") == "V odpovedi chýba aktuálne počasie." &&
        err("""{"error":true,"reason":"Latitude must be in range"}""")!!.startsWith("Server počasia odmietol"))

    // ---- hľadanie miest
    val places = WeatherApi.parsePlaces(File("tools/testdata/weather/geocoding-bratislava.json").readText())
    check("hľadanie: Bratislava, Bratislavský, Slovensko", places.first().label == "Bratislava, Bratislavský, Slovensko" && places.first().lat in 48.0..48.3)
    check("hľadanie: nič nenájdené", WeatherApi.parsePlaces(File("tools/testdata/weather/geocoding-none.json").readText()).isEmpty())
    check("hľadanie: adresa s diakritikou, language=sk", WeatherApi.searchUrl(" Žilina ") == "https://geocoding-api.open-meteo.com/v1/search?name=%C5%BDilina&count=8&language=sk&format=json")

    // ---- nastavenie a poloha
    check("bez nastavenia a bez polohy domu → nastaviť (žiadna Bratislava)", WeatherPolicy.location(WeatherSettings(), null, null) == null)
    check("bez nastavenia, poloha domu zo západu slnka", WeatherPolicy.location(WeatherSettings(), 48.7, 21.2) == WeatherLocation("Domov", 48.7, 21.2))
    val city = WeatherSettings(source = WeatherSource.CITY, name = "Žilina", lat = 49.22, lon = 18.74)
    check("vybrané mesto má prednosť", WeatherPolicy.location(city, 48.7, 21.2) == WeatherLocation("Žilina", 49.22, 18.74))
    check("poloha telefónu", WeatherPolicy.location(WeatherSettings(source = WeatherSource.PHONE, lat = 48.1, lon = 17.1), null, null)?.name == "Poloha telefónu")
    check("nastavenie tam a späť", WeatherSettings.fromJson(city.copy(visible = false).toJson()) == city.copy(visible = false))
    check("poškodené nastavenie → predvolené", WeatherSettings.fromJson("{x") == WeatherSettings() && WeatherSettings.fromJson(null).visible)

    // ---- cache a obmedzenie
    val loc = WeatherLocation("Žilina", 49.22, 18.74)
    val t0 = 1_800_000_000_000L
    val c = WeatherCache(raw, t0, 49.22, 18.74)
    check("cache tam a späť", WeatherCache.fromJson(c.toJson()) == c && WeatherCache.fromJson("zlé") == null)
    check("bez cache → stiahnuť", WeatherPolicy.shouldFetch(null, loc, t0, false))
    check("bez polohy → nič", !WeatherPolicy.shouldFetch(null, null, t0, true))
    check("29 min → nie, 30 min → áno", !WeatherPolicy.shouldFetch(c, loc, t0 + 29 * 60_000, false) && WeatherPolicy.shouldFetch(c, loc, t0 + 30 * 60_000, false))
    check("otvorenie appky hneď po stiahnutí → nie", !WeatherPolicy.shouldFetch(c, loc, t0 + 5_000, false))
    check("ručné obnovenie: po minúte áno, skôr nie", WeatherPolicy.shouldFetch(c, loc, t0 + 61_000, true) && !WeatherPolicy.shouldFetch(c, loc, t0 + 30_000, true))
    check("iné miesto → hneď", WeatherPolicy.shouldFetch(c, loc.copy(lat = 48.1), t0 + 5_000, false))
    check("po neúspechu nie hneď znova", !WeatherPolicy.shouldFetch(c, loc, t0 + 40 * 60_000, false, lastAttempt = t0 + 39 * 60_000) &&
        WeatherPolicy.shouldFetch(c, loc, t0 + 42 * 60_000, false, lastAttempt = t0 + 39 * 60_000))
    check("bez cache, po neúspechu 2 min pauza", !WeatherPolicy.shouldFetch(null, loc, t0 + 60_000, false, lastAttempt = t0) && WeatherPolicy.shouldFetch(null, loc, t0 + 60_000, true, lastAttempt = t0))
    check("čas v telefóne posunutý dozadu → stiahnuť", WeatherPolicy.shouldFetch(c, loc, t0 - 3600_000, false))
    check("text: práve teraz / pred 5 min / pred 2 h / pred 3 dňami", WeatherPolicy.ageText(t0, t0 + 20_000) == "aktualizované práve teraz" &&
        WeatherPolicy.ageText(t0, t0 + 5 * 60_000) == "aktualizované pred 5 min" && WeatherPolicy.ageText(t0, t0 + 2 * 3600_000 + 1) == "aktualizované pred 2 h" &&
        WeatherPolicy.ageText(t0, t0 + 3 * 86_400_000L) == "aktualizované pred 3 dňami")
    check("staré údaje po 6 h", !WeatherPolicy.isStale(t0, t0 + 5 * 3600_000) && WeatherPolicy.isStale(t0, t0 + 6 * 3600_000))
    check("dni po slovensky", WeatherPolicy.dayName("2026-11-16", "2026-11-16") == "Dnes" && WeatherPolicy.dayName("2026-11-17", "2026-11-16") == "Ut" &&
        WeatherPolicy.dayName("2026-11-19", "x") == "Št" && WeatherPolicy.dayName("2026-11-22", "x") == "Ne")


    // ---- 1.69.3: rozpis pre každý deň a návrat na dnes
    val zone = java.time.ZoneId.of("Europe/Bratislava")
    fun ms(t: String) = java.time.LocalDateTime.parse(t).atZone(zone).toInstant().toEpochMilli()
    val at = ms("2026-11-16T20:15")
    val td = WeatherDays.today(f, at)
    check("dnes podľa hodín telefónu v pásme miesta", td == "2026-11-16" && WeatherDays.hourKey(f, at) == "2026-11-16T20")
    check("polnoc v Bratislave, nie v UTC", WeatherDays.today(f, ms("2026-11-17T00:30")) == "2026-11-17" && WeatherDays.today(f, ms("2026-11-16T23:59")) == "2026-11-16")
    check("neznáme pásmo → pásmo telefónu, nespadne", WeatherDays.today(f.copy(timezone = "Mars/Olymp"), at).length == 10 && WeatherDays.today(f.copy(timezone = ""), at).length == 10)
    val strip = WeatherDays.strip(f, td)
    check("pás: dnes + 5 dní", strip.map { it.date } == listOf("2026-11-16", "2026-11-17", "2026-11-18", "2026-11-19", "2026-11-20", "2026-11-21"))
    check("stará cache cez polnoc: včerajšok vypadne, Dnes = skutočný dnešok",
        WeatherDays.strip(f, "2026-11-17").first().date == "2026-11-17" && WeatherDays.strip(f, "2026-11-17").size == 5 &&
            WeatherPolicy.dayName(WeatherDays.strip(f, "2026-11-17").first().date, "2026-11-17") == "Dnes")
    val byDay = WeatherDays.hoursByDay(f.hours)
    check("hodiny podľa dní: 6 dní po 24 hodín, v poradí", byDay.keys.toList() == f.days.map { it.date } && byDay.values.all { it.size == 24 } &&
        byDay.getValue("2026-11-18").first().time == "2026-11-18T00:00" && byDay.getValue("2026-11-18").last().time == "2026-11-18T23:00")
    check("hodinový krok = 1 h (Open-Meteo hourly)", WeatherDays.stepHours(f.hours) == 1 &&
        WeatherDays.stepHours(listOf(WeatherHour("2026-11-16T00:00", 1.0, 0, 0, false), WeatherHour("2026-11-16T03:00", 1.0, 0, 0, false))) == 3)
    val hk = WeatherDays.hourKey(f, at)
    check("rozpis dnes = 12 h od aktuálnej hodiny (ako doteraz)", WeatherDays.detailHours(f, td, td, hk) == WeatherPolicy.nextHours(f))
    check("rozpis iného dňa = celý deň 00–23", WeatherDays.detailHours(f, "2026-11-19", td, hk).let { it.size == 24 && it.all { h -> h.time.startsWith("2026-11-19") } })
    check("posledný deň predpovede má tiež celý rozpis", WeatherDays.detailHours(f, "2026-11-21", td, hk).size == 24)
    check("deň mimo predpovede → prázdny rozpis", WeatherDays.detailHours(f, "2026-11-25", td, hk).isEmpty())
    check("rozpis po chýbajúcej hodnote", WeatherDays.hoursByDay(p.hours).getValue("2026-11-16").map { it.time } == listOf("2026-11-16T09:00", "2026-11-16T11:00"))

    val av = strip.map { it.date }
    var card = WeatherDays.Card(null, false)
    check("na začiatku dnes, zavreté", WeatherDays.effective(card.pick, td, av) == td && !card.expanded)
    card = WeatherDays.tap(card, "2026-11-19", td, av)
    check("ťuknutie na štvrtok → rozpis štvrtka", card.expanded && WeatherDays.effective(card.pick, td, av) == "2026-11-19")
    card = WeatherDays.tap(card, "2026-11-20", td, av)
    check("ťuknutie na piatok → piatok", card.expanded && WeatherDays.effective(card.pick, td, av) == "2026-11-20")
    check("ťuknutie na otvorený deň → zavrieť a späť na dnes", WeatherDays.tap(card, "2026-11-20", td, av) == WeatherDays.Card(null, false))
    check("ťuknutie na Dnes → dnes, rozpis ostane", WeatherDays.tap(card, td, td, av) == WeatherDays.Card(null, true))
    check("tlačidlo Dnes / návrat z pozadia → dnes, rozpis ostane", WeatherDays.reset(card) == WeatherDays.Card(null, true))
    check("zatvorenie karty → dnes", WeatherDays.toggle(card) == WeatherDays.Card(null, false) && WeatherDays.toggle(WeatherDays.Card(null, false)) == WeatherDays.Card(null, true))
    check("zatvorená karta + ťuknutie na dnes → otvorí dnes", WeatherDays.tap(WeatherDays.Card(null, false), td, td, av) == WeatherDays.Card(null, true))
    check("deň mimo pásu sa nevyberie", WeatherDays.tap(WeatherDays.Card(null, false), "2026-11-30", td, av).pick == null)
    val pick = WeatherDayPick("2026-11-19", td)
    check("po polnoci výber neplatí (vybraný včera)", WeatherDays.effective(pick, "2026-11-17", strip.drop(1).map { it.date }) == "2026-11-17")
    check("vybraný zajtrajšok sa po polnoci nezmení na „zajtra“ – je to dnes", WeatherDays.effective(WeatherDayPick("2026-11-17", td), "2026-11-17", av) == "2026-11-17")
    check("výber v minulosti alebo dnes → dnes", WeatherDays.effective(WeatherDayPick("2026-11-15", td), td, av) == td && WeatherDays.effective(WeatherDayPick(td, td), td, av) == td)
    check("nové údaje bez vybraného dňa → dnes", WeatherDays.effective(pick, td, listOf(td, "2026-11-17")) == td)
    check("čas v telefóne posunutý dozadu → dnes", WeatherDays.effective(pick, "2026-11-15", av) == "2026-11-15")
    check("nadpis: Dnes / Zajtra 17. 11. / Štvrtok 19. 11.", WeatherDays.title(td, td) == "Dnes" && WeatherDays.title("2026-11-17", td) == "Zajtra 17. 11." &&
        WeatherDays.title("2026-11-19", td) == "Štvrtok 19. 11." && WeatherDays.title("x", td) == "x")
    check("súhrn dňa", WeatherDays.summary(WeatherDay("2026-11-19", 3, 5.4, -1.2, 40)) == "Max 5° · Min -1° · Zrážky 40 %" &&
        WeatherDays.summary(WeatherDay("2026-11-19", 3, 5.0, 1.0, null)) == "Max 5° · Min 1°")


    // ---- 1.69.4: vietor a zrážky po hodinách
    check("adresa API: hodinové zrážky, vietor, smer, nárazy; denný úhrn a max vietor", WeatherApi.forecastUrl(48.1, 17.1).let {
        it.contains("hourly=temperature_2m,weather_code,precipitation_probability,is_day,precipitation,wind_speed_10m,wind_direction_10m,wind_gusts_10m") &&
            it.contains("precipitation_sum,wind_speed_10m_max,wind_gusts_10m_max") && it.contains("current=temperature_2m,apparent_temperature,weather_code,wind_speed_10m,wind_direction_10m,is_day")
    })
    // stará cache (odpoveď z 1.69.3 a skôr) – stále sa prečíta, nové polia sú null
    check("stará odpoveď: všetko sa prečíta, vietor/zrážky po hodinách null", f.hours.size == 144 && f.hours.all { it.rain == null && it.wind == null && it.windDir == null && it.gust == null } &&
        f.days.all { it.rainSum == null && it.windMax == null && it.gustMax == null } && f.now.windDir == null && f.now.wind != null)
    check("stará odpoveď sa pozná, nová nie", WeatherApi.isOldFormat(raw) && WeatherApi.isOldFormat("{x") && WeatherApi.isOldFormat("""{"current":{}}"""))
    val rawW = File("tools/testdata/weather/forecast-bratislava-wind.json").readText()
    val fw = WeatherApi.parseForecast(rawW)
    val srcW = JSONObject(rawW)
    check("nová odpoveď (skutočná, 1. 12. 2026): nie je starý formát", !WeatherApi.isOldFormat(rawW))
    check("nová odpoveď: 144 hodín s vetrom, smerom, nárazmi a zrážkami", fw.hours.size == 144 &&
        fw.hours.all { it.wind != null && it.windDir != null && it.gust != null && it.rain != null })
    check("nová odpoveď: hodnoty sedia", fw.hours[10].wind == srcW.getJSONObject("hourly").getJSONArray("wind_speed_10m").getDouble(10) &&
        fw.hours[10].windDir == srcW.getJSONObject("hourly").getJSONArray("wind_direction_10m").getInt(10) &&
        fw.days[0].gustMax == srcW.getJSONObject("daily").getJSONArray("wind_gusts_10m_max").getDouble(0) &&
        fw.days[0].windMax == srcW.getJSONObject("daily").getJSONArray("wind_speed_10m_max").getDouble(0) && fw.days[0].rainSum == 0.0 &&
        fw.now.windDir == srcW.getJSONObject("current").getInt("wind_direction_10m"))
    val rainy = """{"current":{"time":"2026-11-16T10:00","temperature_2m":4.0,"wind_speed_10m":20.4,"wind_direction_10m":225},
        "daily":{"time":["2026-11-16"],"temperature_2m_max":[6.0],"temperature_2m_min":[2.0],"precipitation_probability_max":[90],"precipitation_sum":[12.34],"wind_speed_10m_max":[31.0],"wind_gusts_10m_max":[58.6]},
        "hourly":{"time":["2026-11-16T10:00","2026-11-16T11:00","2026-11-16T12:00"],"temperature_2m":[4.0,4.2,4.5],"precipitation":[0.0,0.4,null],
        "wind_speed_10m":[20.4,null,8.0],"wind_direction_10m":[225,180,null],"wind_gusts_10m":[41.0,30.0,9.0]}}"""
    val r = WeatherApi.parseForecast(rainy)
    check("chýbajúce hodnoty v nových poliach → null, hodina ostane", r.hours.size == 3 && r.hours[1].wind == null && r.hours[2].rain == null && r.hours[2].windDir == null &&
        r.hours[1].rain == 0.4 && r.now.windDir == 225)
    check("smer po 45°: S SV V JV J JZ Z SZ", listOf(0, 45, 90, 135, 180, 225, 270, 315).map { WeatherFmt.dir(it) } == listOf("S", "SV", "V", "JV", "J", "JZ", "Z", "SZ"))
    check("smer: hranice a pretečenie", WeatherFmt.dir(22) == "S" && WeatherFmt.dir(23) == "SV" && WeatherFmt.dir(337) == "SZ" && WeatherFmt.dir(338) == "S" &&
        WeatherFmt.dir(360) == "S" && WeatherFmt.dir(-90) == "Z" && WeatherFmt.dir(720 + 90) == "V" && WeatherFmt.dir(null) == null)
    check("mm: 0 a null nič, 0,4 mm, 9,9 mm, 12 mm", WeatherFmt.mm(0.0) == null && WeatherFmt.mm(null) == null && WeatherFmt.mm(0.04) == null &&
        WeatherFmt.mm(0.4) == "0,4 mm" && WeatherFmt.mm(0.1) == "0,1 mm" && WeatherFmt.mm(9.9) == "9,9 mm" && WeatherFmt.mm(12.34) == "12 mm" && WeatherFmt.mm(9.96) == "10 mm")
    check("vietor do stĺpca: 20 JZ, bezvetrie 0, bez smeru len číslo", WeatherFmt.windShort(20.4, 225) == "20 JZ" && WeatherFmt.windShort(0.3, 90) == "0" &&
        WeatherFmt.windShort(8.0, null) == "8" && WeatherFmt.windShort(null, 90) == null)
    check("nárazy len o 10+ km/h silnejšie", WeatherFmt.gustShort(20.4, 41.0) == "n. 41" && WeatherFmt.gustShort(8.0, 9.0) == null &&
        WeatherFmt.gustShort(null, 30.0) == null && WeatherFmt.gustShort(20.0, null) == null && WeatherFmt.gustShort(20.0, 30.0) == "n. 30")
    check("vietor teraz: Vietor 20 km/h JZ / bez smeru (stará cache)", WeatherFmt.windNow(20.4, 225) == "Vietor 20 km/h JZ" && WeatherFmt.windNow(14.0, null) == "Vietor 14 km/h" &&
        WeatherFmt.windNow(null, 90) == null && WeatherFmt.windNow(0.2, 90) == "Vietor 0 km/h")
    check("súhrn dňa s úhrnom, vetrom a nárazmi", WeatherDays.summary(r.days[0]) == "Max 6° · Min 2° · Zrážky 90 %, 12 mm · Vietor do 31 km/h, nárazy 59")
    check("súhrn: 0 mm sa neukáže, slabé nárazy tiež nie", WeatherDays.summary(WeatherDay("x", 3, 0.0, -7.0, 3, rainSum = 0.0, windMax = 6.8, gustMax = 14.4)) ==
        "Max 0° · Min -7° · Zrážky 3 % · Vietor do 7 km/h")
    check("súhrn: len úhrn bez pravdepodobnosti", WeatherDays.summary(WeatherDay("x", 0, 1.0, 0.0, null, rainSum = 2.5)) == "Max 1° · Min 0° · Zrážky 2,5 mm")
    // stará cache → stiahnuť pri najbližšom otvorení (bez čakania 30 min), ale s pauzou po chybe a ručným limitom
    check("stará cache → stiahnuť hneď", WeatherPolicy.shouldFetch(c, loc, t0 + 5_000, false, outdated = true) && !WeatherPolicy.shouldFetch(c, loc, t0 + 5_000, false))
    check("stará cache, práve zlyhalo → pauza 2 min", !WeatherPolicy.shouldFetch(c, loc, t0 + 60_000, false, lastAttempt = t0 + 30_000, outdated = true) &&
        WeatherPolicy.shouldFetch(c, loc, t0 + 200_000, false, lastAttempt = t0 + 30_000, outdated = true))

    // ---- záloha: nastavenie počasia áno, stiahnuté údaje nie; staršia záloha bez počasia
    check("záloha obsahuje nastavenie počasia, nie cache", BackupSpec.included("domov_weather", "settings") && !BackupSpec.included("domov_weather", "cache"))
    println("Weather: všetko OK")
}
