package sk.domov.ovladanie

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Network
import android.os.Build
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.math.abs

/**
 * Nočný jas – časť pre Android (pravidlá sú v SceneStore pod kľúčom "dim", logika v NightDim.kt).
 * Stav „čo je práve stlmené a na čo sa má vrátiť“ je v samostatnom súbore, ktorý sa nezálohuje: patrí k tomuto telefónu
 * a svetlám v tejto chvíli, nie k záloze.
 */
object NightDimStore {
    private fun prefs(c: Context) = c.getSharedPreferences("domov_nightdim", Context.MODE_PRIVATE)

    fun states(c: Context): Map<String, DimState> = NightDim.statesFromJson(prefs(c).getString("state", null))

    /** Koľko behov po sebe nenašlo WiFi (po troch sa neúspešný pokus odkladá na hodinu). */
    fun bumpNoWifi(c: Context): Int {
        val n = prefs(c).getInt("nowifi", 0) + 1
        prefs(c).edit().putInt("nowifi", n).apply()
        return n
    }

    fun resetNoWifi(c: Context) {
        if (prefs(c).getInt("nowifi", 0) != 0) prefs(c).edit().putInt("nowifi", 0).apply()
    }

    /** Zapisuje sa hneď (commit): príkaz na svetlo sa posiela až po zápise, aby sa pôvodný jas nestratil ani pri páde procesu. */
    fun saveStates(c: Context, map: Map<String, DimState>) {
        val e = prefs(c).edit()
        if (map.isEmpty()) e.remove("state") else e.putString("state", NightDim.statesToJson(map))
        e.commit()
    }
}

/** Výsledok jedného behu: koľko svetiel sa upravilo, koľko zlyhalo a za koľko minút sa má skúsiť znova (null = nie je treba). */
data class NightDimRun(val done: Int, val failed: Int, val retryMin: Long?, val noWifi: Boolean)

object NightDimEngine {
    private val mutex = Mutex()
    private const val VERIFY_DELAY_MS = 700L
    private const val TOLERANCE = 4
    private const val TIMEOUT_RETRY_MIN = 2L

    private class Job(val key: String, val rule: DimRule?, val target: DimTarget, val state: DimState, val step: NightDim.Step)
    private class Ready(val job: Job, val device: Device)
    private class Outcome(val ok: Boolean, val retryMin: Long?)

    /**
     * Jeden beh: zistí, ktoré svetlá treba stlmiť alebo vrátiť, a urobí to. Beží najviac jeden naraz.
     * [budgetMs] je čas, po ktorom sa ďalšie svetlá nezačnú (prijímač vysielania má len pár sekúnd).
     */
    suspend fun run(c: Context, budgetMs: Long = 60_000L, now: LocalDateTime = LocalDateTime.now()): NightDimRun =
        mutex.withLock { withContext(Dispatchers.IO) { runLocked(c.applicationContext, budgetMs, now) } }

    /** Po príchode domov: automatika príchodu mohla svetlá znova zapnúť naplno, takže sa v noci stlmia ešte raz. */
    suspend fun forgetApplied(c: Context) {
        mutex.withLock {
            withContext(Dispatchers.IO) {
                val states = LinkedHashMap(NightDimStore.states(c))
                var dirty = false
                for ((k, st) in states.toList()) if (st.applied != null && st.applied != NightDim.REAPPLY) { states[k] = st.copy(applied = NightDim.REAPPLY); dirty = true }
                if (dirty) NightDimStore.saveStates(c, states)
            }
        }
    }

    private suspend fun runLocked(c: Context, budgetMs: Long, now: LocalDateTime): NightDimRun {
        val sceneStore = SceneStore(c)
        val devices = DeviceStore(c).load()
        val stored = sceneStore.dimRules()
        // zoznam zariadení sa nedá prečítať: nič nemeníme (stav na návrat jasu sa nesmie stratiť)
        if (devices.isEmpty()) return NightDimRun(0, 0, if (stored.isEmpty() && NightDimStore.states(c).isEmpty()) null else NightDim.NO_WIFI_RETRY_MIN, false)
        val rules = NightDim.relink(stored, devices)
        if (rules !== stored) sceneStore.saveDimRules(rules)

        val states = LinkedHashMap(NightDimStore.states(c))
        val valid = HashSet<String>()
        val jobs = ArrayList<Job>()
        var dirty = false
        for (rule in rules) for (t in rule.targets) {
            val key = NightDim.stateKey(rule.id, t)
            valid += key
            val st = states[key] ?: DimState()
            val step = NightDim.decide(rule, st, now)
            if (step != NightDim.Step.NONE) jobs += Job(key, rule, t, st, step)
            else if (key in states && !st.pending) { states.remove(key); dirty = true }
        }
        // stav pravidla alebo svetla, ktoré už neexistuje: svetlo sa vráti na pôvodný jas
        for ((key, st) in states.toList()) {
            if (key in valid) continue
            val parts = key.split("|", limit = 3)
            if (parts.size < 3 || !st.pending) { states.remove(key); dirty = true; continue }
            val step = NightDim.decide(null, st, now)
            if (step != NightDim.Step.NONE) jobs += Job(key, null, DimTarget(parts[1], "", parts[2]), st, step)
        }
        if (jobs.isEmpty()) {
            if (dirty) NightDimStore.saveStates(c, states)
            return NightDimRun(0, 0, null, false)
        }

        val network = wifiNetwork(c)
        if (network == null) {
            if (dirty) NightDimStore.saveStates(c, states)
            return NightDimRun(0, 0, NightDim.NO_WIFI_RETRY_MIN, true)
        }

        val ready = ArrayList<Ready>()
        for (job in jobs) {
            val d = NightDim.deviceOf(job.target, devices)
            if (d == null) {
                // svetlo už v appke nie je: nie je čo vracať
                if (job.step != NightDim.Step.APPLY) { states.remove(job.key); dirty = true }
                continue
            }
            if (job.step == NightDim.Step.ABANDON) {
                PresenceStore.log(c, "Nočný jas: ${d.name} – jas sa nepodarilo vrátiť ani po opakovaných pokusoch, vzdávam to.")
                states.remove(job.key); dirty = true
                continue
            }
            ready += Ready(job, d)
        }
        if (dirty) NightDimStore.saveStates(c, states)
        if (ready.isEmpty()) return NightDimRun(0, 0, null, false)

        // svetlá jednej brány po jednom, ostatné naraz
        val lanes = ready.groupBy { Gateways.lockKey(it.device) }.values
        val outcomes = java.util.Collections.synchronizedList(ArrayList<Outcome>())
        val finished = withTimeoutOrNull(budgetMs) {
            coroutineScope {
                lanes.map { lane ->
                    async(Dispatchers.IO) {
                        for (r in lane) outcomes += process(c, network, r, states, now)
                    }
                }.awaitAll()
            }
            true
        }
        var retry: Long? = null
        var done = 0
        var failed = 0
        synchronized(outcomes) {
            for (o in outcomes) {
                if (o.ok) done++ else failed++
                o.retryMin?.let { retry = minOf(retry ?: it, it) }
            }
        }
        // nestihlo sa všetko (čas vypršal): zvyšok sa dokončí čoskoro
        if (finished == null || outcomes.size < ready.size) retry = minOf(retry ?: TIMEOUT_RETRY_MIN, TIMEOUT_RETRY_MIN)
        return NightDimRun(done, failed, retry, false)
    }

    private fun put(c: Context, states: MutableMap<String, DimState>, key: String, st: DimState) {
        synchronized(states) { states[key] = st; NightDimStore.saveStates(c, states) }
    }

    private fun drop(c: Context, states: MutableMap<String, DimState>, key: String) {
        synchronized(states) { states.remove(key); NightDimStore.saveStates(c, states) }
    }

    private fun label(d: Device, part: String, values: Map<String, Any>): String {
        if (part.isBlank()) return d.name
        val name = UserScenes.parts(d, values).firstOrNull { it.key == part }?.name ?: part
        return "${d.name} ($name)"
    }

    private suspend fun process(c: Context, network: Network, r: Ready, states: MutableMap<String, DimState>, now: LocalDateTime): Outcome {
        val job = r.job
        val d = r.device
        val part = job.target.part

        fun fail(why: String, values: Map<String, Any> = emptyMap()): Outcome {
            val st = synchronized(states) { states[job.key] ?: job.state }
            val next = st.copy(tries = st.tries + 1)
            // v zozname histórie sa prvé zlyhanie ukáže, ďalšie opakovania nie
            if (st.tries == 0) PresenceStore.log(c, "Nočný jas: ${label(d, part, values)} – nepodarilo sa ($why), skúsim znova.")
            put(c, states, job.key, next)
            return Outcome(false, NightDim.retryMinutes(next.tries))
        }

        val values = try {
            DeviceClient.readState(network, d).also { StateCache.save(c, d.id, it) }
        } catch (e: Exception) {
            return fail(DeviceClient.describe(e).lowercase())
        }
        val name = label(d, part, values)

        if (job.step == NightDim.Step.APPLY) {
            val rule = job.rule ?: return Outcome(true, null)
            val windowKey = NightDim.appliedKey(rule, now) ?: return Outcome(true, null)
            val plan = NightDim.planApply(d, values, part, rule, job.state, windowKey) ?: return fail("jas sa nedá zistiť", values)
            val cmd = plan.cmd
            if (cmd == null) {
                // už svieti rovnako alebo slabšie (alebo sa jas nedá nastaviť): len sa označí, že okno je vybavené
                put(c, states, job.key, (plan.after ?: DimState()).copy(tries = 0))
                return Outcome(true, null)
            }
            // pôvodný jas sa zapíše skôr, než sa pošle príkaz
            put(c, states, job.key, NightDim.beforeSend(job.state, plan))
            val wasOn = NightDim.isOn(d, values, part)
            try {
                DeviceClient.setValues(network, d, cmd, "nočný jas")
            } catch (e: Exception) {
                return fail(DeviceClient.describe(e).lowercase(), values)
            }
            if (verify(c, network, d, part, plan.to ?: rule.percent, wasOn, values) == false) return fail("zariadenie jas nepotvrdilo", values)
            put(c, states, job.key, (plan.after ?: DimState()).copy(tries = 0))
            PresenceStore.log(c, "Nočný jas: $name – ${plan.to} % (bolo ${plan.from} %).")
            return Outcome(true, null)
        }

        // RESTORE
        val plan = NightDim.planRestore(d, values, part, job.rule, job.state) ?: return fail("jas sa nedá zistiť", values)
        val cmd = plan.cmd
        if (cmd == null) {
            drop(c, states, job.key)
            return Outcome(true, null)
        }
        val wasOn = NightDim.isOn(d, values, part)
        try {
            DeviceClient.setValues(network, d, cmd, "nočný jas – návrat")
        } catch (e: Exception) {
            return fail(DeviceClient.describe(e).lowercase(), values)
        }
        if (verify(c, network, d, part, plan.to ?: 100, wasOn, values) == false) return fail("zariadenie jas nepotvrdilo", values)
        drop(c, states, job.key)
        PresenceStore.log(c, "Nočný jas: $name – späť na ${plan.to} %.")
        return Outcome(true, null)
    }

    /**
     * Po príkaze na jas: prečíta stav späť a skontroluje jas. Svetlo, ktoré bolo vypnuté, ale príkaz na jas ho zapol
     * (niektoré svetlá to robia), sa znova vypne. Vráti true = jas sedí, false = nesedí, null = nedalo sa overiť.
     */
    private suspend fun verify(c: Context, network: Network, d: Device, part: String, target: Int, wasOn: Boolean, before: Map<String, Any>): Boolean? {
        delay(VERIFY_DELAY_MS)
        var after = runCatching { DeviceClient.readState(network, d) }.getOrNull()
        fun matches(v: Map<String, Any>?): Boolean? = v?.let { NightDim.currentPercent(d, it, part) }?.let { abs(it - target) <= TOLERANCE }
        var verdict = matches(after)
        if (verdict == false) {
            // zariadenie (najmä Zigbee cez bránu) niekedy hlási nový jas o chvíľu neskôr
            delay(1200)
            after = runCatching { DeviceClient.readState(network, d) }.getOrNull() ?: after
            verdict = matches(after)
        }
        if (after != null) StateCache.save(c, d.id, after)
        if (!wasOn) {
            val onNow = after?.let { NightDim.isOn(d, it, part) } ?: true
            if (onNow) {
                val off = NightDim.offCommand(d, after ?: before, part)
                if (off != null) {
                    runCatching { DeviceClient.setValues(network, d, off, "nočný jas – ostáva vypnuté") }
                        .onSuccess { StateCache.save(c, d.id, (after ?: before) + off) }
                }
            }
        }
        return verdict
    }
}

/** Budík na začiatky a konce okien a spúšťače (otvorenie appky, zapnutie telefónu, príchod domov, uloženie pravidla). */
object NightDimAlarm {
    const val ACTION = "sk.domov.ovladanie.NIGHT_DIM"
    private const val REQUEST = 7420
    private const val RECEIVER_BUDGET_MS = 9_000L
    private const val APP_BUDGET_MS = 40_000L

    private fun pending(c: Context): PendingIntent = PendingIntent.getBroadcast(
        c, REQUEST, Intent(c, NightDimReceiver::class.java).setAction(ACTION),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    /** Nastaví (alebo zruší) budík: najbližšia hranica okna, alebo skorší opakovaný pokus, ak niečo nevyšlo. */
    fun schedule(c: Context, retryMin: Long? = null, now: LocalDateTime = LocalDateTime.now()) {
        val am = c.getSystemService(AlarmManager::class.java) ?: return
        val pi = pending(c)
        val rules = runCatching { SceneStore(c).dimRules() }.getOrDefault(emptyList())
        val boundary = NightDim.nextBoundary(rules, now)
        val retry = retryMin?.let { now.plusMinutes(it) }
        val next = listOfNotNull(boundary, retry).minOrNull()
        if (next == null) {
            am.cancel(pi)
            return
        }
        val at = next.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val exactOk = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || am.canScheduleExactAlarms()
        try {
            if (exactOk) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
            else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        } catch (_: SecurityException) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        }
    }

    /** Jeden beh (blokuje, volať mimo hlavného vlákna): vykoná, čo treba, a nastaví ďalší budík. */
    fun fire(c: Context, budgetMs: Long = APP_BUDGET_MS, afterArrival: Boolean = false): NightDimRun? {
        val app = c.applicationContext
        val run = runCatching {
            runBlocking {
                if (afterArrival) {
                    // automatika príchodu práve zapla svetlá: chvíľu počkáme, kým dobehnú, a okno sa použije znova
                    delay(2500)
                    NightDimEngine.forgetApplied(app)
                }
                NightDimEngine.run(app, budgetMs)
            }
        }.onFailure { Log.w("Domov", "nočný jas", it) }.getOrNull()
        // pri páde behu sa skúsi znova o 15 minút; bez WiFi najprv po 10 minútach (telefón sa mohol práve zobudiť), potom po hodine
        val retry = when {
            run == null -> NightDim.RETRY_MIN
            run.noWifi -> if (NightDimStore.bumpNoWifi(app) <= 3) 10L else NightDim.NO_WIFI_RETRY_MIN
            else -> { NightDimStore.resetNoWifi(app); run.retryMin }
        }
        runCatching { schedule(app, retry) }
        return run
    }

    /** Spustí beh na pozadí (otvorenie appky, zapnutie telefónu, uloženie pravidla, návrat WiFi). */
    fun check(c: Context, afterArrival: Boolean = false, then: ((NightDimRun?) -> Unit)? = null) {
        val app = c.applicationContext
        Thread({
            val run = fire(app, APP_BUDGET_MS, afterArrival)
            runCatching { then?.invoke(run) }
        }, "domov-nightdim").start()
    }

    /** Po príchode domov (z automatiky prítomnosti). */
    fun afterArrival(c: Context) = check(c, afterArrival = true)
}

class NightDimReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        val pending = goAsync()
        Thread({
            try {
                if (intent.action == NightDimAlarm.ACTION) NightDimAlarm.fire(app, 9_000L)
                else runCatching { NightDimAlarm.schedule(app) }   // zmena času / pásma: len prepočítať budík
            } finally {
                pending.finish()
            }
        }, "domov-nightdim").start()
    }
}
