package sk.domov.ovladanie

import android.content.BroadcastReceiver
import android.util.Log
import java.util.concurrent.Executors

/**
 * Práca mimo hlavného vlákna (M12, 1.69.1): prekreslenie widgetov a krátke úlohy z prijímačov vysielaní.
 * Jedno vlákno v poradí – widgety sa kreslia v tom istom poradí ako predtým, len neblokujú obrazovku.
 */
object Bg {
    private val widgets = Executors.newSingleThreadExecutor { r -> Thread(r, "domov-widgets").apply { isDaemon = true } }

    /** Úloha pre widgety (čítanie zoznamov z úložiska + RemoteViews). */
    fun widgets(block: () -> Unit) {
        widgets.execute { runCatching(block).onFailure { Log.w("Domov", "widget", it) } }
    }

    /**
     * Prijímač vysielania: [block] beží na pozadí a goAsync sa uvoľní až po prekreslení widgetov, ktoré [block]
     * zaradil (inak by Android mohol proces ukončiť skôr, než sa widget prekreslí).
     */
    fun receiver(pending: BroadcastReceiver.PendingResult, block: () -> Unit) {
        widgets.execute {
            try {
                runCatching(block).onFailure { Log.w("Domov", "prijímač", it) }
            } finally {
                widgets.execute { pending.finish() }
            }
        }
    }

    /** Spustí [done] až po všetkých doteraz zaradených prekresleniach widgetov. */
    fun afterWidgets(done: () -> Unit) {
        widgets.execute { runCatching(done) }
    }
}
