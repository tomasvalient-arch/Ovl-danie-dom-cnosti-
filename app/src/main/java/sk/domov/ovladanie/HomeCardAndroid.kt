package sk.domov.ovladanie

import android.content.Context

/** Uložené voľby karty Domov (1.69.9). Počasie a fáza mesiaca sa sem neukladajú. */
object HomeStore {
    const val PREFS = "domov_home"
    private const val KEY = "layout"

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Len nové voľby (počasie a mesiac predvolene zapnuté – doplnia sa v [layout]). */
    fun stored(c: Context): HomeLayout = HomeLayout.fromPrefs(prefs(c).getString(KEY, null))

    /** Kompletné rozloženie: uložené voľby + aktuálne počasie a fáza mesiaca. */
    fun layout(c: Context, weatherVisible: Boolean, moonVisible: Boolean): HomeLayout =
        HomeLayout.fromPrefs(prefs(c).getString(KEY, null), weatherVisible, moonVisible)

    fun save(c: Context, layout: HomeLayout) = prefs(c).edit().putString(KEY, layout.toPrefs()).apply()
}
