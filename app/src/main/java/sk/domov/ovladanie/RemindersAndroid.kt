package sk.domov.ovladanie

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/**
 * Uloženie pripomienok (od 1.74.0): v tomto telefóne (SharedPreferences `domov_reminders`), súčasť zálohy.
 * Spoločné sa synchronizujú s domácnosťou (HouseSync, druh „remind“), súkromné ([Reminder.mine]) nikdy.
 */
object RemindersStore {
    const val PREFS = "domov_reminders"
    private const val KEY = "items"
    /** Naposledy zvolené „Pre koho“ v okne Nová pripomienka (od 1.75.0, nie je v zálohe). */
    private const val LAST_FOR = "last_for"
    /** Už poslané upozornenia „id|termín“ a „id|h“ – len tento telefón, nie je v zálohe. */
    private const val FIRED = "fired"

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Všetky vrátane tombstone (pre synchronizáciu). */
    fun all(c: Context): List<Reminder> = Reminders.fromJson(prefs(c).getString(KEY, null))

    fun items(c: Context): List<Reminder> = all(c).filter { !it.deleted }

    fun listen(c: Context, l: SharedPreferences.OnSharedPreferenceChangeListener) = prefs(c).registerOnSharedPreferenceChangeListener(l)
    fun unlisten(c: Context, l: SharedPreferences.OnSharedPreferenceChangeListener) = prefs(c).unregisterOnSharedPreferenceChangeListener(l)

    /** „m“ = pre mňa, „*“ = pre oboch / všetkých, inak id člena. */
    fun lastFor(c: Context): String = prefs(c).getString(LAST_FOR, null) ?: Reminders.FOR_ME
    fun setLastFor(c: Context, target: String) = prefs(c).edit().putString(LAST_FOR, target).apply()

    fun fired(c: Context): Set<String> = Reminders.firedFromJson(prefs(c).getString(FIRED, null))
    fun saveFired(c: Context, fired: Set<String>) = prefs(c).edit().putString(FIRED, Reminders.firedToJson(fired)).apply()

    private fun redraw(c: Context) {
        runCatching { DnesWidget.redrawAll(c) }
    }

    @Synchronized
    private fun update(c: Context, change: (List<Reminder>) -> List<Reminder>): List<Reminder> {
        val before = all(c)
        val next = change(before)
        prefs(c).edit().putString(KEY, Reminders.toJson(next)).apply()
        redraw(c)
        if (!HouseSyncEngine.applying) {
            val ids = next.filter { n -> before.find { it.id == n.id } != n }.map { it.id } +
                before.filter { b -> next.none { it.id == b.id } }.map { it.id }
            for (id in ids.distinct()) {
                val n = next.find { it.id == id }
                val b = before.find { it.id == id }
                // súkromné sa nikdy neposielajú; tombstone spoločnej áno
                if ((n != null && !n.mine) || (b != null && !b.mine)) HouseSyncEngine.onLocalChange(c, HouseSync.KIND_REMIND, id)
            }
        }
        runCatching { RemindersAlarm.schedule(c) }
        return next.filter { !it.deleted }
    }

    private fun me(c: Context) = HouseholdStore.phoneId(c)

    fun add(c: Context, r: Reminder): List<Reminder> = update(c) { Reminders.add(it, r) }

    /**
     * Uloží úpravu z okna. Pre koho mení len autor; zmena súkromná ↔ spoločná ide cez presun (spoločná → súkromná pošle
     * druhým tombstone). Už poslané upozornenia sa prenesú na nové id.
     */
    fun edit(c: Context, r: Reminder): List<Reminder> {
        val now = System.currentTimeMillis()
        val dev = me(c)
        var moved: Pair<String, String>? = null
        val out = update(c) { list ->
            val nid = java.util.UUID.randomUUID().toString()
            val next = Reminders.save(list, r, now, dev) { nid }
            if (next.any { it.id == nid }) moved = r.id to nid
            next
        }
        moved?.let { (from, to) -> saveFired(c, Reminders.carryFired(fired(c), mapOf(from to to))) }
        return out
    }

    /**
     * Prechod z 1.74.0 (spoločná „pre seba“ → súkromná, druhým tombstone). Opakovateľný a lacný: volá sa pri otvorení
     * appky, po štarte telefónu, pri budíku, pri otvorení obrazovky a po zlúčení zmien z iného telefónu.
     */
    fun migrate(c: Context) {
        val self = me(c)
        if (self.isBlank() || all(c).none { Reminders.needsMigration(it, self) }) return
        var ids: Map<String, String> = emptyMap()
        update(c) { list ->
            ids = list.filter { Reminders.needsMigration(it, self) }.associate { it.id to Reminders.migratedId(it.id) }
            Reminders.migrate(list, self, System.currentTimeMillis())
        }
        if (ids.isNotEmpty()) saveFired(c, Reminders.carryFired(fired(c), ids))
    }

    fun toggle(c: Context, id: String): List<Reminder> =
        update(c) { Reminders.toggle(it, id, System.currentTimeMillis(), me(c), me(c), HouseholdStore.name(c)) }

    fun remove(c: Context, r: Reminder): List<Reminder> = update(c) { list ->
        val cur = list.firstOrNull { it.id == r.id && !it.deleted }
        if (cur == null || !Reminders.canDelete(cur, me(c))) list else Reminders.tombstone(list, r.id, System.currentTimeMillis(), me(c))
    }

    fun restore(c: Context, r: Reminder): List<Reminder> = update(c) { Reminders.restore(it, r, System.currentTimeMillis(), me(c)) }

    fun clearDone(c: Context, ids: Set<String>): List<Reminder> =
        update(c) { Reminders.tombstoneDone(it, ids, System.currentTimeMillis(), me(c)) }

    /**
     * Last-writer-wins zlúčenie príchodzích spoločných pripomienok v jednom zámku. Súkromná s rovnakým id sa neprepisuje.
     * Vráti zmeny od iných telefónov, z ktorých sa robí upozornenie.
     */
    @Synchronized
    fun mergeIncomingChanges(c: Context, incoming: List<Reminder>): List<RemindChange> {
        if (incoming.isEmpty()) return emptyList()
        val now = System.currentTimeMillis()
        val (next, changes, changed) = Reminders.mergeIncoming(all(c), incoming, me(c), now)
        if (!changed) return emptyList()
        prefs(c).edit().putString(KEY, Reminders.toJson(next)).apply()
        redraw(c)
        runCatching { RemindersAlarm.schedule(c) }
        return changes
    }
}

/**
 * Upozornenia pripomienok: nová pripomienka od iného člena (a splnená moja), termín a príchod domov.
 * Kým je obrazovka Pripomienky otvorená, zmeny od druhého telefónu idú ako malý banner (bez systémovej notifikácie).
 */
object RemindersNotify {
    const val CHANNEL_CHANGES = "domov_reminders_changes"
    const val CHANNEL_DUE = "domov_reminders_due"
    const val ACTION_DISMISS = "sk.domov.ovladanie.REMIND_NOTIFY_DISMISS"
    private const val NOTIFY_ID = 7640
    private const val REQ_OPEN = 7641
    private const val REQ_DISMISS = 7642
    private const val PREFS = "domov_remind_notify"
    private const val QUIET_REPEAT_MS = 25_000L

    @Volatile var screenOpen: Boolean = false

    private val lock = Any()
    private val liveFlow = MutableSharedFlow<List<RemindChange>>(extraBufferCapacity = 16, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val liveChanges: SharedFlow<List<RemindChange>> = liveFlow.asSharedFlow()

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Nové pripomienky od ostatných (zapnuté predvolene). */
    fun changesEnabled(c: Context): Boolean = prefs(c).getBoolean("changes", true)
    fun setChangesEnabled(c: Context, on: Boolean) {
        prefs(c).edit().putBoolean("changes", on).apply()
        if (!on) markSeen(c)
    }

    /** V čase termínu a pri príchode domov (zapnuté predvolene). */
    fun dueEnabled(c: Context): Boolean = prefs(c).getBoolean("due", true)
    fun setDueEnabled(c: Context, on: Boolean) {
        prefs(c).edit().putBoolean("due", on).apply()
        runCatching { RemindersAlarm.schedule(c) }
    }

    fun unseen(c: Context): List<RemindChange> = Reminders.changesFromJson(prefs(c).getString("unseen", null))

    fun markSeen(c: Context) {
        synchronized(lock) { prefs(c).edit().remove("unseen").apply() }
        runCatching { c.getSystemService(NotificationManager::class.java)?.cancel(NOTIFY_ID) }
    }

    internal fun clearUnseen(c: Context) {
        synchronized(lock) { prefs(c).edit().remove("unseen").apply() }
    }

    private fun withName(c: Context, ch: RemindChange): RemindChange {
        val member = HouseholdStore.members(c).firstOrNull { it.id == ch.actorId }?.name?.trim().orEmpty()
        return if (member.isNotEmpty()) ch.copy(actorName = member) else ch
    }

    private fun channels(nm: NotificationManager) {
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_CHANGES, "Pripomienky od ostatných", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Keď ti člen domácnosti pridá pripomienku alebo splní tú tvoju."
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                setShowBadge(true)
            },
        )
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_DUE, "Pripomienky v čase a pri príchode", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "V čase termínu pripomienky a keď niekto z domácnosti príde domov."
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                setShowBadge(true)
            },
        )
    }

    private fun openIntent(c: Context, req: Int): PendingIntent = PendingIntent.getActivity(
        c, req,
        Intent(c, MainActivity::class.java)
            .setData(MainActivity.openUri("reminders", req.toString()))
            .putExtra(MainActivity.EXTRA_PAGE, "reminders")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    /** Po zlúčení zmien z iného telefónu (vlákno synchronizácie). */
    fun onRemoteChanges(c: Context, changes: List<RemindChange>) {
        if (changes.isEmpty() || !changesEnabled(c)) return
        val named = changes.map { withName(c, it) }
        if (ShoppingNotify.appForeground && screenOpen) {
            liveFlow.tryEmit(named)
            return
        }
        if (!NotificationManagerCompat.from(c).areNotificationsEnabled()) return
        val now = System.currentTimeMillis()
        val all: List<RemindChange>
        synchronized(lock) {
            all = Reminders.accumulate(unseen(c), named)
            prefs(c).edit().putString("unseen", Reminders.changesToJson(all)).apply()
        }
        if (all.isEmpty()) return
        val nm = c.getSystemService(NotificationManager::class.java) ?: return
        try {
            channels(nm)
            val p = prefs(c)
            val showing = runCatching { nm.activeNotifications.any { it.id == NOTIFY_ID } }.getOrDefault(false)
            val quietUpdate = showing && now - p.getLong("alert_at", 0L) < QUIET_REPEAT_MS
            if (!quietUpdate) p.edit().putLong("alert_at", now).apply()
            val dismiss = PendingIntent.getBroadcast(
                c, REQ_DISMISS, Intent(c, RemindersReceiver::class.java).setAction(ACTION_DISMISS),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val title = Reminders.notifyTitle(all)
            val style = NotificationCompat.InboxStyle().setBigContentTitle(title)
            all.takeLast(6).forEach { style.addLine(Reminders.lineText(it)) }
            if (all.size > 6) style.setSummaryText("+${all.size - 6} ďalších")
            val n = NotificationCompat.Builder(c, CHANNEL_CHANGES)
                .setSmallIcon(R.drawable.ic_remind)
                .setColor(ContextCompat.getColor(c, R.color.shop_widget_accent))
                .setContentTitle(title)
                .setContentText(Reminders.notifySummary(all))
                .setStyle(style)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setDefaults(NotificationCompat.DEFAULT_ALL)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setOnlyAlertOnce(quietUpdate)
                .setShowWhen(true)
                .setAutoCancel(true)
                .setContentIntent(openIntent(c, REQ_OPEN))
                .setDeleteIntent(dismiss)
                .build()
            nm.notify(NOTIFY_ID, n)
        } catch (_: SecurityException) {
        } catch (_: Exception) {
        }
    }

    /** Jedna notifikácia na pripomienku (termín alebo príchod domov). */
    fun notifyReminder(c: Context, r: Reminder, text: String) {
        val nm = c.getSystemService(NotificationManager::class.java) ?: return
        try {
            channels(nm)
            val req = 7650 + (r.id.hashCode() and 0x3ff)
            val n = NotificationCompat.Builder(c, CHANNEL_DUE)
                .setSmallIcon(R.drawable.ic_remind)
                .setColor(ContextCompat.getColor(c, R.color.shop_widget_accent))
                .setContentTitle(if (r.important) "Dôležité: ${r.text}" else r.text)
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setCategory(NotificationCompat.CATEGORY_REMINDER)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setDefaults(NotificationCompat.DEFAULT_ALL)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setAutoCancel(true)
                .setContentIntent(openIntent(c, req))
                .build()
            nm.notify(("rm|" + r.id).hashCode(), n)
        } catch (_: SecurityException) {
        } catch (_: Exception) {
        }
    }
}

/**
 * Budík na najbližší termín pripomienky a upozornenie pri príchode domov. Kontrola beží aj po štarte telefónu,
 * po aktualizácii appky a pri otvorení appky – zmeškaný termín (do 24 h) príde najneskôr vtedy.
 */
object RemindersAlarm {
    const val ACTION_CHECK = "sk.domov.ovladanie.REMIND_CHECK"
    private const val REQ = 7660

    fun check(c: Context) {
        runCatching { RemindersStore.migrate(c) }
        runCatching { sendDue(c) }
        runCatching { schedule(c) }
        // widget Dnes: nový deň, termín dnes už prešiel, štart telefónu / appky
        runCatching { DnesWidget.redrawAll(c) }
    }

    private fun sendDue(c: Context) {
        val items = RemindersStore.all(c)
        val fired = RemindersStore.fired(c)
        val now = System.currentTimeMillis()
        val due = Reminders.dueNow(items, HouseholdStore.phoneId(c), fired, now)
        val next = fired.toMutableSet()
        if (due.isNotEmpty() && RemindersNotify.dueEnabled(c) && NotificationManagerCompat.from(c).areNotificationsEnabled()) {
            for (r in due) {
                RemindersNotify.notifyReminder(c, r, dueBody(c, r, now))
                next += Reminders.dueKey(r)
            }
        }
        val pruned = Reminders.pruneFired(next, items)
        if (pruned != fired) RemindersStore.saveFired(c, pruned)
    }

    private fun dueBody(c: Context, r: Reminder, now: Long): String {
        val people = Calendar.people(HouseholdStore.phoneId(c), HouseholdStore.name(c), HouseholdStore.members(c))
        val meta = if (r.mine) "" else Reminders.metaText(r, HouseholdStore.phoneId(c), people)
        return "Pripomienka na ${Reminders.dueText(r.dueAt, now)}" + if (meta.isNotEmpty()) " · $meta" else ""
    }

    private fun pending(c: Context): PendingIntent = PendingIntent.getBroadcast(
        c, REQ, Intent(c, RemindersReceiver::class.java).setAction(ACTION_CHECK),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    fun schedule(c: Context) {
        val am = c.getSystemService(AlarmManager::class.java) ?: return
        val pi = pending(c)
        val at = if (RemindersNotify.dueEnabled(c))
            Reminders.nextDue(RemindersStore.all(c), HouseholdStore.phoneId(c), RemindersStore.fired(c), System.currentTimeMillis())
        else null
        if (at == null) {
            am.cancel(pi)
            return
        }
        val exactOk = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || am.canScheduleExactAlarms()
        try {
            if (exactOk) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
            else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        } catch (_: SecurityException) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        }
    }

    /**
     * Niekto z domácnosti (aj tento telefón) prišiel domov: pošle pripomienky „keď niekto príde domov“, ktoré sú pre
     * tento telefón. [who] = meno do textu („Jana prišla domov“), null = tento telefón.
     */
    fun onArrival(c: Context, who: String?) {
        runCatching {
            if (!RemindersNotify.dueEnabled(c)) return
            val items = RemindersStore.all(c)
            val fired = RemindersStore.fired(c)
            val now = System.currentTimeMillis()
            val list = Reminders.onArrival(items, HouseholdStore.phoneId(c), fired, now)
            if (list.isEmpty() || !NotificationManagerCompat.from(c).areNotificationsEnabled()) return
            val people = Calendar.people(HouseholdStore.phoneId(c), HouseholdStore.name(c), HouseholdStore.members(c))
            val head = if (who.isNullOrBlank()) "Si doma" else "${who.trim()} je doma"
            for (r in list) {
                val meta = if (r.mine) "" else Reminders.metaText(r, HouseholdStore.phoneId(c), people)
                RemindersNotify.notifyReminder(c, r, head + if (meta.isNotEmpty()) " · $meta" else "")
            }
            RemindersStore.saveFired(c, Reminders.pruneFired(fired + list.map { Reminders.homeKey(it) }, items))
        }.onFailure { android.util.Log.w("Domov", "reminders arrival", it) }
    }
}

class RemindersReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        when (intent.action) {
            RemindersNotify.ACTION_DISMISS -> RemindersNotify.clearUnseen(app)
            RemindersAlarm.ACTION_CHECK -> Bg.receiver(goAsync()) { RemindersAlarm.check(app) }
        }
    }
}
