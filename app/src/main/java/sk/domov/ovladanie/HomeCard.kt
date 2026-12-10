package sk.domov.ovladanie

import org.json.JSONObject

/*
 * Čo je na karte Domov (1.69.9) – bez Androidu, testuje sa v tools/HomeCardTest.kt.
 *
 * Každá časť hlavnej obrazovky (záložka Domov) sa dá zapnúť alebo vypnúť. Predvolene je všetko
 * zapnuté, takže doterajší vzhľad ostane. Počasie a fáza mesiaca sa sem len skladajú: ukladajú sa
 * naďalej vo svojich nastaveniach (WeatherSettings.visible, MoonStore), aby ostali v súlade
 * s „Skryť počasie“ a existujúcou zálohou. Ostatné voľby sú v `domov_home` / `layout`.
 */

/** Časti karty Domov, v poradí zhora nadol. */
enum class HomeSection {
    GREET, COOK, ALL_OFF, WHO, SUN, WEATHER, MOON, TODAY, SHOP, REMIND, DEVICES,
}

/** Viditeľnosť častí na karte Domov. Chýbajúci kľúč = zapnuté (pôvodné správanie). */
data class HomeLayout(
    val greet: Boolean = true,
    val cook: Boolean = true,
    val allOff: Boolean = true,
    val who: Boolean = true,
    val sun: Boolean = true,
    val weather: Boolean = true,
    val moon: Boolean = true,
    val today: Boolean = true,
    val shop: Boolean = true,
    /** Karta Pripomienky pod Nákupom (od 1.74.0). */
    val remind: Boolean = true,
    val devices: Boolean = true,
) {
    fun on(s: HomeSection): Boolean = when (s) {
        HomeSection.GREET -> greet
        HomeSection.COOK -> cook
        HomeSection.ALL_OFF -> allOff
        HomeSection.WHO -> who
        HomeSection.SUN -> sun
        HomeSection.WEATHER -> weather
        HomeSection.MOON -> moon
        HomeSection.TODAY -> today
        HomeSection.SHOP -> shop
        HomeSection.REMIND -> remind
        HomeSection.DEVICES -> devices
    }

    fun set(s: HomeSection, v: Boolean): HomeLayout = when (s) {
        HomeSection.GREET -> copy(greet = v)
        HomeSection.COOK -> copy(cook = v)
        HomeSection.ALL_OFF -> copy(allOff = v)
        HomeSection.WHO -> copy(who = v)
        HomeSection.SUN -> copy(sun = v)
        HomeSection.WEATHER -> copy(weather = v)
        HomeSection.MOON -> copy(moon = v)
        HomeSection.TODAY -> copy(today = v)
        HomeSection.SHOP -> copy(shop = v)
        HomeSection.REMIND -> copy(remind = v)
        HomeSection.DEVICES -> copy(devices = v)
    }

    /** Zapnúť alebo vypnúť všetky časti naraz. */
    fun all(on: Boolean) = if (on) HomeLayout() else HomeLayout(
        greet = false, cook = false, allOff = false, who = false, sun = false,
        weather = false, moon = false, today = false, shop = false, remind = false, devices = false,
    )

    val onCount: Int get() = HomeSection.entries.count { on(it) }
    val anyOn: Boolean get() = HomeSection.entries.any { on(it) }
    val allOn: Boolean get() = onCount == SIZE

    /** Hlavička (pozdrav a tlačidlá) sa ukáže, ak je zapnutá aspoň jedna z jej častí. */
    val showHeader: Boolean get() = greet || cook || allOff

    /**
     * Pilulky pod hlavičkou: kto je doma a slnko podľa volieb, „Bez WiFi“ vždy, keď treba
     * (nie je to obsah na výber, ale upozornenie).
     */
    fun showChips(hasNames: Boolean, hasSun: Boolean, wifiOff: Boolean): Boolean =
        (who && hasNames) || (sun && hasSun) || wifiOff

    /**
     * Krátky popis pre riadok v Nastaveniach: „Všetko zobrazené“, „Nič na karte Domov“,
     * inak „7 z 10“. Ak je počasie zapnuté a miesto známe, pridá sa za to.
     */
    fun summary(place: String? = null): String {
        val base = when {
            !anyOn -> "Nič na karte Domov"
            allOn -> "Všetko zobrazené"
            else -> "$onCount z $SIZE"
        }
        val p = place?.trim()?.takeIf { weather && it.isNotEmpty() }
        return if (p != null) "$base · $p" else base
    }

    /**
     * Uložený JSON (len nové voľby). Počasie a fáza mesiaca sa tu neukladajú – ostávajú
     * v `domov_weather` / `domov_moon`, aby sa záloha a „Skryť počasie“ nemenili.
     */
    fun toPrefs(): String = JSONObject()
        .put("greet", greet).put("cook", cook).put("allOff", allOff)
        .put("who", who).put("sun", sun).put("today", today).put("shop", shop).put("remind", remind).put("devices", devices)
        .toString()

    companion object {
        val SIZE = HomeSection.entries.size
        const val EMPTY_HINT = "Na karte Domov nie je nič zobrazené. Vyber, čo tam chceš mať, v Nastavenia › Čo je na karte Domov."

        private fun flag(o: JSONObject, k: String) = if (o.has(k)) o.optBoolean(k, true) else true

        /** Načítanie uložených volieb; chýbajúci alebo poškodený JSON = všetko zapnuté. Počasie a mesiac sa doplnia zvonku. */
        fun fromPrefs(raw: String?, weather: Boolean = true, moon: Boolean = true): HomeLayout {
            if (raw.isNullOrBlank()) return HomeLayout(weather = weather, moon = moon)
            return try {
                val o = JSONObject(raw)
                HomeLayout(
                    greet = flag(o, "greet"), cook = flag(o, "cook"), allOff = flag(o, "allOff"),
                    who = flag(o, "who"), sun = flag(o, "sun"),
                    weather = weather, moon = moon,
                    today = flag(o, "today"), shop = flag(o, "shop"), remind = flag(o, "remind"), devices = flag(o, "devices"),
                )
            } catch (e: Exception) {
                HomeLayout(weather = weather, moon = moon)
            }
        }
    }
}
