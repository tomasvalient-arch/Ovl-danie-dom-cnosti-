import sk.domov.ovladanie.*

// Karta Domov (1.69.9): viditeľnosť častí, predvolené všetko zapnuté, JSON bez počasia a mesiaca, súhrn a prázdna karta.

fun check(name: String, cond: Boolean) {
    println((if (cond) "OK   " else "FAIL ") + name)
    if (!cond) throw RuntimeException("FAIL: $name")
}

fun main() {
    val all = HomeLayout()
    check("predvolene všetko zapnuté (11 častí)", all.allOn && all.anyOn && all.onCount == 11 && HomeLayout.SIZE == 11)
    check("predvolené = doterajší vzhľad", all.greet && all.cook && all.allOff && all.who && all.sun && all.weather && all.moon && all.today && all.shop && all.remind && all.devices)
    check("všetky časti v poradí zhora nadol", HomeSection.entries.toList() == listOf(
        HomeSection.GREET, HomeSection.COOK, HomeSection.ALL_OFF, HomeSection.WHO, HomeSection.SUN,
        HomeSection.WEATHER, HomeSection.MOON, HomeSection.TODAY, HomeSection.SHOP, HomeSection.REMIND, HomeSection.DEVICES,
    ))
    HomeSection.entries.forEach { check("predvolene zapnuté: $it", all.on(it)) }

    val none = all.all(false)
    check("vypnúť všetko: nič nezostane", !none.anyOn && none.onCount == 0 && none.all(true).allOn)
    check("prázdna karta: žiadna hlavička ani pilulky obsahu", !none.showHeader && !none.showChips(hasNames = true, hasSun = true, wifiOff = false))
    check("upozornenie Bez WiFi ostane aj pri vypnutom všetkom", none.showChips(hasNames = false, hasSun = false, wifiOff = true))
    check("prázdny text odkazuje na nastavenie", HomeLayout.EMPTY_HINT.contains("Čo je na karte Domov") && HomeLayout.EMPTY_HINT.contains("nička").not() && HomeLayout.EMPTY_HINT.startsWith("Na karte Domov nie je nič"))

    check("hlavička: stačí pozdrav", all.copy(greet = true, cook = false, allOff = false).showHeader)
    check("hlavička: stačí Varíme", all.copy(greet = false, cook = true, allOff = false).showHeader)
    check("hlavička: stačí Všetko vypnúť", all.copy(greet = false, cook = false, allOff = true).showHeader)
    check("hlavička: všetky tri vypnuté", !all.copy(greet = false, cook = false, allOff = false).showHeader)

    check("pilulky: kto je doma", all.copy(who = true, sun = false).showChips(hasNames = true, hasSun = true, wifiOff = false) &&
        !all.copy(who = true, sun = false).showChips(hasNames = false, hasSun = true, wifiOff = false))
    check("pilulky: slnko", all.copy(who = false, sun = true).showChips(hasNames = true, hasSun = true, wifiOff = false) &&
        !all.copy(who = false, sun = true).showChips(hasNames = true, hasSun = false, wifiOff = false))
    check("pilulky: vypnuté a nie je WiFi výpadok → nič", !all.copy(who = false, sun = false).showChips(true, true, false))

    val hiddenWeather = all.set(HomeSection.WEATHER, false)
    check("set/on: skryť počasie, ostatné ostane", !hiddenWeather.on(HomeSection.WEATHER) && hiddenWeather.on(HomeSection.MOON) && hiddenWeather.onCount == 10)
    check("set je nemenné (pôvodné ostane)", all.weather && hiddenWeather != all)

    check("súhrn: všetko", all.summary() == "Všetko zobrazené" && all.summary("Žilina") == "Všetko zobrazené · Žilina")
    check("súhrn: nič", none.summary() == "Nič na karte Domov" && none.summary("Žilina") == "Nič na karte Domov")
    check("súhrn: časť, miesto len keď je počasie zapnuté", hiddenWeather.summary("Žilina") == "10 z 11" && all.copy(shop = false).summary("Žilina") == "10 z 11 · Žilina")
    check("súhrn: prázdne alebo biele miesto sa nepridá", all.summary("  ") == "Všetko zobrazené" && all.summary(null) == "Všetko zobrazené")

    val stored = all.copy(today = false, shop = false, weather = false, moon = false)
    val json = stored.toPrefs()
    check("uložený JSON neobsahuje počasie ani mesiac (tie ostávajú vo svojich súboroch)", !json.contains("weather") && !json.contains("moon") && !json.contains("WEATHER") && json.contains("\"today\":false") && json.contains("\"shop\":false"))
    val loaded = HomeLayout.fromPrefs(json, weather = false, moon = true)
    check("načítanie: nové voľby z JSON, počasie a mesiac zvonku", !loaded.today && !loaded.shop && loaded.devices && !loaded.weather && loaded.moon && loaded.greet)
    check("načítanie bez JSON → predvolené + vonkajšie počasie/mesiac", HomeLayout.fromPrefs(null, weather = false, moon = false).let { !it.weather && !it.moon && it.today && it.allOn.not() && it.onCount == 9 })
    check("načítanie: chýbajúci kľúč = zapnuté", HomeLayout.fromPrefs("""{"today":false}""").let { !it.today && it.shop && it.devices && it.greet && it.weather })
    check("načítanie: poškodený JSON → predvolené", HomeLayout.fromPrefs("{x", weather = true, moon = false).let { it.today && it.greet && it.weather && !it.moon })
    check("načítanie: prázdny reťazec → predvolené", HomeLayout.fromPrefs("  ") == HomeLayout())
    check("kľúče weather/moon v JSON sa ignorujú (zdroj pravdy sú existujúce uloženia)", HomeLayout.fromPrefs("""{"weather":false,"moon":false,"today":false}""", weather = true, moon = true).let { it.weather && it.moon && !it.today })
    check("tam a späť: vypnuté Dnes a Nákup", HomeLayout.fromPrefs(HomeLayout(today = false, shop = false).toPrefs()) == HomeLayout(today = false, shop = false))
    check("záloha berie len kľúč layout (nie dočasné)", BackupSpec.included("domov_home", "layout") && !BackupSpec.included("domov_home", "tmp") && !BackupSpec.included("domov_home", "cache"))
}
