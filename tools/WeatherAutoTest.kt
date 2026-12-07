import sk.domov.ovladanie.*
import java.io.File

// Automatická poloha počasia (1.69.8): výber zdroja, vzdialenosť 5 km, cache a obnovovanie, odpovede IP služieb a Nominatim.

fun check(name: String, cond: Boolean) {
    println((if (cond) "OK   " else "FAIL ") + name)
    if (!cond) throw RuntimeException("FAIL: $name")
}

fun main() {
    val t0 = 1_800_000_000_000L
    val min = 60_000L
    val D = "tools/testdata/weather/"
    fun net(lat: Double, lon: Double, age: Long = 0) = RawFix(lat, lon, t0 - age, FixSource.NETWORK)
    fun ip(lat: Double, lon: Double, city: String = "Bratislava") = RawFix(lat, lon, t0, FixSource.IP, city)
    val ba = AutoFix(48.15, 17.11, "Bratislava", FixSource.NETWORK, t0 - 50 * min)

    // ---- režim: nikoho s mestom nemeníme
    val none = WeatherSettings()
    val city = WeatherSettings(source = WeatherSource.CITY, name = "Žilina", lat = 49.22, lon = 18.74)
    val phone = WeatherSettings(source = WeatherSource.PHONE, name = "Poloha telefónu", lat = 48.1, lon = 17.1)
    check("režim: bez uloženia a bez mesta → automaticky", WeatherAuto.mode(null, none) == WeatherMode.AUTO)
    check("režim: používateľ s vybraným mestom ostáva na ručnom", WeatherAuto.mode(null, city) == WeatherMode.MANUAL)
    check("režim: stará poloha telefónu → automaticky", WeatherAuto.mode(null, phone) == WeatherMode.AUTO)
    check("režim: uložená voľba má prednosť", WeatherAuto.mode("MANUAL", none) == WeatherMode.MANUAL && WeatherAuto.mode("AUTO", city) == WeatherMode.AUTO)
    check("režim: poškodená voľba → podľa nastavenia", WeatherAuto.mode("x", city) == WeatherMode.MANUAL && WeatherAuto.mode("", none) == WeatherMode.AUTO)

    // ---- effective: ručné mesto sa nemení, automatika podstrčí zistenú polohu
    check("ručne: nastavenie bez zmeny", WeatherAuto.effective(city, WeatherMode.MANUAL, ba) == city)
    val eff = WeatherAuto.effective(city, WeatherMode.AUTO, ba)
    check("automaticky s polohou: Bratislava (približne)", eff.lat == 48.15 && eff.lon == 17.11 && eff.name == "Bratislava (približne)" && eff.source == WeatherSource.PHONE)
    check("automaticky bez polohy: ostáva pôvodné (mesto / Domov)", WeatherAuto.effective(city, WeatherMode.AUTO, null) == city && WeatherAuto.effective(none, WeatherMode.AUTO, null) == none)
    check("výsledná poloha pre počasie", WeatherPolicy.location(eff, null, null) == WeatherLocation("Bratislava (približne)", 48.15, 17.11))
    check("názov bez (približne) pre slnko", WeatherAuto.plainName(eff.name) == "Bratislava" && WeatherAuto.plainName("Žilina") == "Žilina")
    check("poloha bez názvu → Približná poloha", AutoFix(48.0, 17.0, "", FixSource.IP, t0).label() == "Približná poloha")
    check("nastavenie (záloha) sa pri automatike nemení – tvar JSON rovnaký", WeatherAuto.effective(city, WeatherMode.AUTO, null).toJson() == city.toJson() &&
        !city.toJson().contains("AUTO") && !city.toJson().contains("IP"))

    // ---- vzdialenosť a prah 5 km
    check("vzdialenosť Bratislava – Žilina ~ 160–175 km", WeatherAuto.distanceKm(48.15, 17.11, 49.22, 18.74).let { it in 150.0..180.0 })
    check("vzdialenosť rovnakého miesta = 0", WeatherAuto.distanceKm(48.15, 17.11, 48.15, 17.11) < 0.001)
    check("posun 3 km nie je presun", !WeatherAuto.moved(ba, 48.15 + 0.027, 17.11))
    check("posun 6 km je presun", WeatherAuto.moved(ba, 48.15 + 0.055, 17.11))
    check("bez starej polohy = presun", WeatherAuto.moved(null, 48.0, 17.0))
    check("prah je presne 5 km", WeatherAuto.MOVE_KM == 5.0)

    // ---- zlúčenie: malý posun nemení súradnice (počasie sa nestiahne znova)
    val small = WeatherAuto.merge(ba, net(48.165, 17.12), null, t0)
    check("malý posun: súradnice a názov ostanú, čas sa obnoví", small.lat == 48.15 && small.lon == 17.11 && small.name == "Bratislava" && small.at == t0)
    check("malý posun: rovnaké miesto pre cache počasia", WeatherPolicy.samePlace(WeatherCache("{}", t0, ba.lat, ba.lon), WeatherLocation("x", small.lat, small.lon)))
    check("malý posun: zdroj sa aktualizuje (IP → sieť)", WeatherAuto.merge(ba.copy(source = FixSource.IP), net(48.15, 17.11), null, t0).source == FixSource.NETWORK)
    val big = WeatherAuto.merge(ba, net(49.2234, 18.7393), "Žilina", t0)
    check("veľký posun: nové súradnice na ~1 km a nový názov", big.lat == 49.22 && big.lon == 18.74 && big.name == "Žilina" && big.at == t0)
    check("veľký posun: počasie sa znova stiahne (iné miesto)", !WeatherPolicy.samePlace(WeatherCache("{}", t0, ba.lat, ba.lon), WeatherLocation("x", big.lat, big.lon)))
    check("názov sa zisťuje len po presune / bez názvu", !WeatherAuto.needsName(ba, net(48.151, 17.111)) && WeatherAuto.needsName(ba, net(49.2, 18.7)) &&
        WeatherAuto.needsName(null, net(48.1, 17.1)) && WeatherAuto.needsName(ba.copy(name = ""), net(48.15, 17.11)))
    check("IP služba názov dá sama – nehľadá sa", !WeatherAuto.needsName(null, ip(48.15, 17.11)))
    check("IP: názov mesta z odpovede", WeatherAuto.merge(null, ip(48.1481, 17.1067), null, t0).let { it.name == "Bratislava" && it.lat == 48.15 && it.source == FixSource.IP })
    check("nový bez názvu (hľadanie zlyhalo) → prázdny názov, label Približná poloha", WeatherAuto.merge(null, net(48.1, 17.1), null, t0).label() == "Približná poloha")
    check("stará poloha bez názvu sa doplní", WeatherAuto.merge(ba.copy(name = ""), net(48.15, 17.11), "Bratislava", t0).name == "Bratislava")

    // ---- výber zdroja
    check("sieť má prednosť pred IP", WeatherAuto.choose(net(48.1, 17.1), ip(49.0, 18.0), null, t0)?.raw?.source == FixSource.NETWORK)
    check("bez povolenia / bez siete → IP", WeatherAuto.choose(null, ip(49.0, 18.0), null, t0)?.raw?.source == FixSource.IP)
    check("sieť staršia ako deň → IP", WeatherAuto.choose(net(48.1, 17.1, 25 * 3600_000L), ip(49.0, 18.0), null, t0)?.raw?.source == FixSource.IP)
    check("sieť 23 h stará je ešte platná", WeatherAuto.choose(net(48.1, 17.1, 23 * 3600_000L), null, null, t0)?.raw?.source == FixSource.NETWORK)
    check("bez siete a bez IP → uložená poloha", WeatherAuto.choose(null, null, ba, t0)?.fromCache == ba && WeatherAuto.choose(null, null, ba, t0)?.raw == null)
    check("uložená poloha staršia ako 14 dní sa nepoužije", WeatherAuto.choose(null, null, ba.copy(at = t0 - 15 * 86_400_000L), t0) == null)
    check("nič nie je → null", WeatherAuto.choose(null, null, null, t0) == null)
    check("neplatné súradnice (0,0) sa nepoužijú", WeatherAuto.choose(net(0.0, 0.0), ip(0.0, 0.0), null, t0) == null)
    check("poloha zo siete z budúcnosti (zlé hodiny) do minúty ešte ide, viac nie", WeatherAuto.choose(net(48.1, 17.1, -30_000), null, null, t0) != null &&
        WeatherAuto.choose(net(48.1, 17.1, -10 * min), null, null, t0) == null)

    // ---- kedy zisťovať polohu (cache a obmedzenie)
    check("bez polohy: hneď", WeatherAuto.shouldLocate(null, 0L, t0, LocateTrigger.REGULAR))
    check("bez polohy po neúspechu: až po 5 min", !WeatherAuto.shouldLocate(null, t0 - 4 * min, t0, LocateTrigger.REGULAR) && WeatherAuto.shouldLocate(null, t0 - 5 * min, t0, LocateTrigger.REGULAR))
    val fresh = ba.copy(at = t0 - 20 * min)
    check("20 min stará poloha: nie", !WeatherAuto.shouldLocate(fresh, t0 - 20 * min, t0, LocateTrigger.REGULAR))
    check("44 min: nie, 45 min: áno", !WeatherAuto.shouldLocate(ba.copy(at = t0 - 44 * min), t0 - 44 * min, t0, LocateTrigger.REGULAR) &&
        WeatherAuto.shouldLocate(ba.copy(at = t0 - 45 * min), t0 - 45 * min, t0, LocateTrigger.REGULAR))
    check("po neúspechu pri starej polohe: nie hneď znova", !WeatherAuto.shouldLocate(ba.copy(at = t0 - 90 * min), t0 - 2 * min, t0, LocateTrigger.REGULAR) &&
        WeatherAuto.shouldLocate(ba.copy(at = t0 - 90 * min), t0 - 6 * min, t0, LocateTrigger.REGULAR))
    check("potiahnutie nadol: po 10 min áno, skôr nie", !WeatherAuto.shouldLocate(ba.copy(at = t0 - 9 * min), t0 - 9 * min, t0, LocateTrigger.PULL) &&
        WeatherAuto.shouldLocate(ba.copy(at = t0 - 11 * min), t0 - 11 * min, t0, LocateTrigger.PULL))
    val viaIp = ba.copy(source = FixSource.IP, at = t0 - 10 * min)
    check("odhad podľa IP + povolenie: výmena za sieť po 5 min, bez povolenia nie", WeatherAuto.shouldLocate(viaIp, t0 - 6 * min, t0, LocateTrigger.REGULAR, canUpgrade = true) &&
        !WeatherAuto.shouldLocate(viaIp, t0 - 6 * min, t0, LocateTrigger.REGULAR) && !WeatherAuto.shouldLocate(viaIp, t0 - 2 * min, t0, LocateTrigger.REGULAR, canUpgrade = true) &&
        !WeatherAuto.shouldLocate(ba.copy(at = t0 - 10 * min), t0 - 6 * min, t0, LocateTrigger.REGULAR, canUpgrade = true))
    check("tlačidlo v nastavení: vždy", WeatherAuto.shouldLocate(ba.copy(at = t0), t0, t0, LocateTrigger.MANUAL))
    check("čas posunutý dozadu → zistiť znova", WeatherAuto.shouldLocate(ba.copy(at = t0 + 5 * 3600_000L), t0, t0, LocateTrigger.REGULAR))
    check("otvorenie appky hneď po zistení → nie", !WeatherAuto.shouldLocate(ba.copy(at = t0 - 5_000), t0 - 5_000, t0, LocateTrigger.REGULAR))

    // ---- uložená poloha tam a späť
    check("poloha tam a späť", AutoFix.fromJson(ba.toJson()) == ba && AutoFix.fromJson("zlé") == null && AutoFix.fromJson(null) == null &&
        AutoFix.fromJson("""{"lat":0,"lon":0,"name":"x","src":"IP","at":1}""") == null)
    check("neznámy zdroj v uloženej polohe → IP (opatrnejšie)", AutoFix.fromJson("""{"lat":48.1,"lon":17.1,"name":"x","src":"GPS","at":1}""")?.source == FixSource.IP)

    // ---- skutočné odpovede IP služieb
    val a = WeatherAuto.parseIp(File(D + "ip-ipwhois.json").readText(), t0)!!
    check("ipwho.is: Bratislava, súradnice, zdroj IP", a.name == "Bratislava" && a.lat in 48.0..48.3 && a.lon in 17.0..17.3 && a.source == FixSource.IP)
    val b = WeatherAuto.parseIp(File(D + "ip-geojs.json").readText(), t0)!!
    check("geojs.io: súradnice sú text", b.name == "Bratislava" && b.lat in 48.0..48.3 && b.lon in 17.0..17.3)
    val c = WeatherAuto.parseIp(File(D + "ip-ipapi.json").readText(), t0)!!
    check("ipapi.co: Bratislava", c.name == "Bratislava" && c.lat in 48.0..48.3)
    check("ipinfo.io: loc „lat,lon“", WeatherAuto.parseIp("""{"city":"Žilina","loc":"49.2231,18.7394"}""", t0)?.let { it.name == "Žilina" && it.lat == 49.2231 && it.lon == 18.7394 } == true)
    check("IP služba hlási chybu → null", WeatherAuto.parseIp("""{"success":false,"message":"Invalid IP address"}""", t0) == null &&
        WeatherAuto.parseIp("""{"error":true,"reason":"RateLimited"}""", t0) == null)
    check("IP: zlý JSON, chýbajúce alebo nulové súradnice → null", WeatherAuto.parseIp("<html>", t0) == null && WeatherAuto.parseIp("{}", t0) == null &&
        WeatherAuto.parseIp("""{"latitude":0,"longitude":0,"city":"x"}""", t0) == null && WeatherAuto.parseIp("""{"latitude":"abc","longitude":"1"}""", t0) == null &&
        WeatherAuto.parseIp("""{"latitude":95,"longitude":10}""", t0) == null)
    check("IP: mesto chýba → prázdny názov (názov sa potom hľadá)", WeatherAuto.parseIp("""{"latitude":48.1,"longitude":17.1}""", t0)?.name == "")
    check("IP adresy sú HTTPS a bez kľúča", WeatherAuto.IP_URLS.size >= 2 && WeatherAuto.IP_URLS.all { it.startsWith("https://") && !it.contains("key") && !it.contains("token") })

    // ---- názov mesta (Nominatim, Geocoder)
    check("Nominatim: Bratislava (mesto, nie okres)", WeatherAuto.parseReverse(File(D + "reverse-bratislava.json").readText()) == "Bratislava")
    check("Nominatim: Žilina (town)", WeatherAuto.parseReverse(File(D + "reverse-zilina.json").readText()) == "Žilina")
    check("Nominatim: obec, inak okres", WeatherAuto.parseReverse("""{"address":{"village":"Čierny Balog","county":"okres Brezno"}}""") == "Čierny Balog" &&
        WeatherAuto.parseReverse("""{"address":{"county":"okres Brezno"}}""") == "okres Brezno")
    check("Nominatim: chyba / bez adresy → null", WeatherAuto.parseReverse("""{"error":"Unable to geocode"}""") == null && WeatherAuto.parseReverse("x") == null && WeatherAuto.parseReverse("""{"address":{}}""") == null)
    check("Nominatim: adresa s 2 desatinnými miestami (neposiela presnú polohu)", WeatherAuto.reverseUrl(48.14816, 17.10674).let {
        it.startsWith("https://nominatim.openstreetmap.org/reverse?") && it.contains("lat=48.15&lon=17.11") && it.contains("accept-language=sk") && it.contains("zoom=10") })
    check("Geocoder: obec, potom okres, potom kraj", WeatherAuto.pickName("Nitra", "okres Nitra", "Nitriansky kraj") == "Nitra" && WeatherAuto.pickName(null, " ", "Nitriansky kraj") == "Nitriansky kraj" &&
        WeatherAuto.pickName(null, null, null) == null)

    // ---- texty
    check("stav: ručne", WeatherAuto.status(WeatherMode.MANUAL, ba, true) == "Mesto je vybrané ručne.")
    check("stav: ešte nezistená", WeatherAuto.status(WeatherMode.AUTO, null, false) == "Poloha sa ešte nezistila.")
    check("stav: sieť", WeatherAuto.status(WeatherMode.AUTO, ba, true) == "Bratislava (približne) · podľa mobilnej siete alebo WiFi")
    check("stav: IP bez povolenia spomína väčšie mesto a povolenie", WeatherAuto.status(WeatherMode.AUTO, ba.copy(source = FixSource.IP), false).let { it.contains("IP adresy") && it.contains("väčšie mesto") && it.endsWith("bez povolenia polohy") })
}
