package sk.domov.ovladanie

import android.app.AlarmManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.view.View
import android.widget.RemoteViews
import java.time.LocalDate
import java.time.ZoneId

/**
 * Widget „Dnes“ na plochu (od 1.46): dnešný program (udalosti a meniny), počet položiek v nákupe
 * a rýchle pridanie udalosti. Ťuknutím na hlavičku sa otvorí kalendár, na nákup sa otvorí zoznam.
 */
class DnesWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        val app = context.applicationContext
        Bg.receiver(goAsync()) {
            for (id in appWidgetIds) DnesWidget.render(app, appWidgetManager, id)
            DnesWidget.scheduleMidnight(app)
        }
    }

    /** Zmena veľkosti widgetu: znova spočítať, koľko riadkov sa zmestí. */
    override fun onAppWidgetOptionsChanged(context: Context, appWidgetManager: AppWidgetManager, appWidgetId: Int, newOptions: android.os.Bundle?) {
        super.onAppWidgetOptionsChanged(context, appWidgetManager, appWidgetId, newOptions)
        val app = context.applicationContext
        Bg.widgets { DnesWidget.render(app, appWidgetManager, appWidgetId) }
    }
}

object DnesWidget {
    const val ACTION_MIDNIGHT = "sk.domov.ovladanie.DNES_MIDNIGHT"
    private const val MIDNIGHT_REQ = 7410
    private val LINE_IDS = intArrayOf(R.id.dnes_line1, R.id.dnes_line2, R.id.dnes_line3, R.id.dnes_line4)
    private val REM_IDS = intArrayOf(R.id.dnes_rem1, R.id.dnes_rem2, R.id.dnes_rem3, R.id.dnes_rem4)

    /**
     * Koľko textových riadkov (13 sp) sa do widgetu zmestí podľa jeho výšky. Pevná časť: okraje, hlavička Dnes, riadok
     * Nákup (≈ 100 dp). RemoteViews nevie zmerať obsah, preto sa počíta z výšky, ktorú dá launcher (najmenšia, teda bezpečná).
     */
    fun lineBudget(heightDp: Int, fontScale: Float): Int {
        val perLine = 20f * fontScale.coerceIn(0.85f, 1.6f)
        return ((heightDp - 100) / perLine).toInt().coerceIn(3, 9)
    }


    /** Prekreslí všetky widgety Dnes na pozadí (čítanie udalostí a nákupu neblokuje obrazovku). */
    fun redrawAll(context: Context) {
        val app = context.applicationContext
        Bg.widgets { redrawAllNow(app) }
    }

    private fun redrawAllNow(context: Context) {
        runCatching {
            val app = context.applicationContext
            val manager = AppWidgetManager.getInstance(app) ?: return
            for (id in manager.getAppWidgetIds(ComponentName(app, DnesWidgetProvider::class.java))) {
                render(app, manager, id)
            }
        }.onFailure { android.util.Log.w("Domov", "dnes widget", it) }
        scheduleMidnight(context)
    }

    /** Budík tesne o polnoci, aby widget ukázal nový deň aj bez otvorenia appky (inexaktný, ako ostatné budíky). */
    fun scheduleMidnight(context: Context) {
        runCatching {
            val app = context.applicationContext
            val am = app.getSystemService(AlarmManager::class.java) ?: return
            val pi = PendingIntent.getBroadcast(
                app, MIDNIGHT_REQ,
                Intent(app, MorningBriefReceiver::class.java).setAction(ACTION_MIDNIGHT),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val at = LocalDate.now().plusDays(1).atStartOfDay()
                .atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        }.onFailure { android.util.Log.w("Domov", "dnes midnight", it) }
    }

    fun render(context: Context, manager: AppWidgetManager, widgetId: Int) {
        val views = RemoteViews(context.packageName, R.layout.widget_dnes)
        val today = LocalDate.now()
        views.setTextViewText(R.id.dnes_date, Calendar.dayTitle(today, today).removePrefix("Dnes · "))

        val myId = runCatching { HouseholdStore.phoneId(context) }.getOrDefault("")
        val events = runCatching { EventsStore.events(context) }.getOrDefault(emptyList())
        val lines = ArrayList<String>()
        // senzory z posledného známeho stavu (Zigbee): poplach a otvorené okná hore, teplota doma
        val sensors = runCatching { MorningBriefAlarm.sensorSummary(context) }.getOrNull()
        sensors?.let { s ->
            if (s.alarms.isNotEmpty()) lines += "Pozor: " + s.alarms.joinToString(", ")
            lines += MorningBrief.sensorLines(BriefSensors(open = s.open))
        }
        for (e in Calendar.onDay(events, today, myId)) {
            val time = Events.timeRange(e)
            lines += if (time.isEmpty()) Events.title(e) else "${Events.title(e)}  $time"
        }
        val shownMeniny = Calendar.onDay(events, today, myId).filter { it.isMeniny }.map { Events.displayName(it).lowercase() }.toSet()
        for (n in Meniny.zoznam(today)) {
            if (n.lowercase() !in shownMeniny) lines += "Meniny: $n"
        }
        val myTasks = runCatching { Reminders.dnesTasks(RemindersStore.items(context), myId, today) }.getOrDefault(emptyList())
        if (lines.isEmpty() && myTasks.isEmpty()) lines += "Dnes nič v kalendári"
        sensors?.let { s -> lines += MorningBrief.sensorLines(BriefSensors(climate = s.climate)) }
        val opts = runCatching { manager.getAppWidgetOptions(widgetId) }.getOrNull()
        val heightDp = opts?.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 0) ?: 0
        val budget = if (heightDp <= 0) 6 else lineBudget(heightDp, context.resources.configuration.fontScale)
        val (calLines, remLines) = Reminders.widgetSplit(budget, lines.size, myTasks.size)
        for (i in LINE_IDS.indices) {
            if (i < calLines) {
                views.setViewVisibility(LINE_IDS[i], View.VISIBLE)
                views.setTextViewText(LINE_IDS[i], lines[i])
            } else {
                views.setViewVisibility(LINE_IDS[i], View.GONE)
            }
        }

        // 1.75.1: moje úlohy – dnešné a zmeškané, potom bez termínu (pravidlo Reminders.dnesTasks, rovnaké ako karta Dnes)
        val remind = if (remLines >= 2) Reminders.widgetRows(myTasks, myId, today, System.currentTimeMillis(), remLines - 1) else null
        if (remind == null) {
            views.setViewVisibility(R.id.dnes_remind, View.GONE)
        } else {
            views.setViewVisibility(R.id.dnes_remind, View.VISIBLE)
            views.setTextViewText(R.id.dnes_remind, remind.header)
        }
        for (i in REM_IDS.indices) {
            val text = remind?.lines?.getOrNull(i)
            if (text == null) {
                views.setViewVisibility(REM_IDS[i], View.GONE)
            } else {
                views.setViewVisibility(REM_IDS[i], View.VISIBLE)
                views.setTextViewText(REM_IDS[i], text)
            }
        }

        val shop = runCatching { ShoppingStore.items(context) }.getOrDefault(emptyList())
        val mine = ShoppingList.left(shop, ShopListKind.MINE)
        val shared = ShoppingList.left(shop, ShopListKind.SHARED)
        views.setTextViewText(
            R.id.dnes_shop,
            MorningBrief.shopLine(mine, shared) ?: "Nákup: nič nezostáva",
        )

        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        views.setOnClickPendingIntent(
            R.id.dnes_header,
            PendingIntent.getActivity(
                context, 7401,
                Intent(context, MainActivity::class.java)
                    .setData(MainActivity.openUri("widget-dnes", "events"))
                    .putExtra(MainActivity.EXTRA_PAGE, "events")
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                flags,
            ),
        )
        views.setOnClickPendingIntent(
            R.id.dnes_add,
            PendingIntent.getActivity(
                context, 7402,
                Intent(context, MainActivity::class.java)
                    .setData(MainActivity.openUri("widget-dnes", "events-add"))
                    .putExtra(MainActivity.EXTRA_PAGE, "events-add")
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                flags,
            ),
        )
        views.setOnClickPendingIntent(
            R.id.dnes_shop,
            PendingIntent.getActivity(
                context, 7403,
                Intent(context, MainActivity::class.java)
                    .setData(MainActivity.openUri("widget-dnes", "shopping"))
                    .putExtra(MainActivity.EXTRA_PAGE, "shopping")
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                flags,
            ),
        )
        val remindClick = PendingIntent.getActivity(
            context, 7404,
            Intent(context, MainActivity::class.java)
                .setData(MainActivity.openUri("widget-dnes", "reminders"))
                .putExtra(MainActivity.EXTRA_PAGE, "reminders")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            flags,
        )
        for (id in REM_IDS + R.id.dnes_remind) views.setOnClickPendingIntent(id, remindClick)
        manager.updateAppWidget(widgetId, views)
    }
}
