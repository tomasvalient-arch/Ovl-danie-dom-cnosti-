package sk.domov.ovladanie

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import java.io.File
import java.security.KeyStore

/**
 * 1.42.0: funkcia „Výdavky z bankových notifikácií“ (1.41.0) a tlačidlo Shizuku (1.41.1) boli zrušené.
 * Po aktualizácii z 1.41.x sa zmažú ich zvyšky: uložené platby a pravidlá (domov_expenses), zachytené notifikácie
 * (domov_expenses_log) a kľúč v Android Keystore, ktorým boli šifrované. Ostatné údaje sa nedotknú.
 * Beží pri každom štarte, ale keď nič z toho neexistuje, len skontroluje dva súbory.
 *
 * 1.72.0: scéna Noc, vlastné scény (chipy na Domove) a Nočný jas boli zrušené (nahradí ich nová sekcia Scény).
 * Zmaže sa ich uložené nastavenie (domov_scenes: night / list / dim, domov_nightdim: čo bolo stlmené) a zruší sa budík
 * nočného jasu, ktorý mohol ostať naplánovaný, aby už nič nespúšťal. Zariadenia, skupiny, príchod a odchod sa nedotknú.
 * Jas svetiel, ktoré boli v čase aktualizácie stlmené, sa nevracia – ostanú také, aké sú.
 */
object LegacyCleanup {
    private val PREFS = listOf("domov_expenses", "domov_expenses_log")
    private const val KEY_ALIAS = "domov_expenses"

    private val SCENE_PREFS = listOf("domov_scenes", "domov_nightdim")
    private const val NIGHT_DIM_REQUEST = 7420
    private const val NIGHT_DIM_ACTION = "sk.domov.ovladanie.NIGHT_DIM"
    private const val NIGHT_DIM_RECEIVER = "sk.domov.ovladanie.NightDimReceiver"

    fun run(c: Context) {
        val app = c.applicationContext
        runCatching { removeScenes(app) }
        val dir = File(app.applicationInfo.dataDir, "shared_prefs")
        var found = false
        for (name in PREFS) {
            if (File(dir, "$name.xml").exists()) {
                found = true
                runCatching { app.deleteSharedPreferences(name) }
            }
        }
        if (found) {
            runCatching {
                val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
                if (ks.containsAlias(KEY_ALIAS)) ks.deleteEntry(KEY_ALIAS)
            }
        }
    }

    /** Zmaže uložené scény a nočný jas a zruší budík nočného jasu (rovnaký PendingIntent ako pôvodná trieda). */
    private fun removeScenes(app: Context) {
        val dir = File(app.applicationInfo.dataDir, "shared_prefs")
        if (SCENE_PREFS.any { File(dir, "$it.xml").exists() }) {
            SCENE_PREFS.forEach { runCatching { app.deleteSharedPreferences(it) } }
        }
        // budík: trieda už neexistuje, preto sa komponent zadá názvom; FLAG_NO_CREATE nevytvorí nový, len nájde starý
        val intent = Intent().setComponent(ComponentName(app.packageName, NIGHT_DIM_RECEIVER)).setAction(NIGHT_DIM_ACTION)
        val pi = PendingIntent.getBroadcast(app, NIGHT_DIM_REQUEST, intent, PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE)
        if (pi != null) {
            app.getSystemService(AlarmManager::class.java)?.cancel(pi)
            pi.cancel()
        }
    }
}
