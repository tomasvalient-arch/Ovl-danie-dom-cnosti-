package sk.domov.ovladanie

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/*
 * Miestnosti a pravidlá z Tuya (od 1.84.0 IBA ČÍTANIE). Domov do Tuya nezapisuje pravidlá ani scény – tie sa nastavujú v aplikácii
 * Smart Life. Tu je uloženie miestností v telefóne (domov_gwscenes/rooms = názov + zariadenia, je v zálohe) a stiahnutie pravidiel
 * z Tuya (GET). Logika je v GatewayScenes.kt, Rooms.kt, TuyaImport.kt a TuyaRulesView.kt.
 * domov_gwscenes_ids: od 1.84.0 sa používa len na uloženie čísla domova (space_id); staré prepojenia na pravidlá sa pri prechode
 * na 1.84.0 zmazali ([GwSceneStore.migrate]), aby sa nikdy nič staré neposielalo späť.
 */
object GwSceneStore {
    const val FILE = "domov_gwscenes"
    const val ROOMS = "rooms"
    const val IDS_FILE = "domov_gwscenes_ids"
    private const val MIGRATED = "migrated_1_84"

    private fun prefs(c: Context) = c.getSharedPreferences(FILE, Context.MODE_PRIVATE)
    private fun ids(c: Context) = c.getSharedPreferences(IDS_FILE, Context.MODE_PRIVATE)

    fun rooms(c: Context): List<SceneRoom> = GatewayScenes.fromJson(prefs(c).getString(ROOMS, null))
    fun saveRooms(c: Context, rooms: List<SceneRoom>) { prefs(c).edit().putString(ROOMS, GatewayScenes.toJson(rooms)).apply() }
    fun space(c: Context): String = ids(c).getString("space", "").orEmpty()
    fun saveSpace(c: Context, id: String) { ids(c).edit().putString("space", id.trim()).apply() }

    /**
     * Jednorazový prechod na 1.84.0: zahodí pravidlá Domova uložené v miestnostiach (ostanú názvy a zariadenia), všetky prepojenia
     * na pravidlá v Tuya (aj príznak „owned“) a údaje skúšobného pravidla. Nič z toho sa už nikdy nepošle do Tuya.
     */
    fun migrate(c: Context) {
        val done = ids(c).getBoolean(MIGRATED, false)
        if (done) return
        val old = prefs(c).getString(ROOMS, null)
        if (old != null) prefs(c).edit().putString(ROOMS, GatewayScenes.toJson(GatewayScenes.fromJson(old))).apply()
        ids(c).edit().remove("refs").putBoolean(MIGRATED, true).apply()
        c.getSharedPreferences("domov_ruletest", Context.MODE_PRIVATE).edit().clear().apply()
    }
}

/** Stav obrazovky Miestnosti. */
data class ScenesUi(
    val rooms: List<SceneRoom> = emptyList(),
    val space: String = "",
    val message: String? = null,
    /** Ladiaci záznam požiadaviek a odpovedí (na skopírovanie). */
    val log: String = "",
)

/** Stav stiahnutia pravidiel z Tuya: surové JSON pravidlá (text), chyba, čas posledného stiahnutia. */
data class TuyaFetch(
    val loading: Boolean = false,
    val loaded: Boolean = false,
    /** Surové pravidlá z Tuya (JSON ako text; detail, ak sa podarilo načítať). */
    val rules: List<String> = emptyList(),
    /** ID pravidiel, ktorým sa nepodarilo načítať detail. */
    val failed: List<String> = emptyList(),
    val error: String? = null,
    val at: Long = 0,
)

class SceneController(context: Context, private val scope: CoroutineScope, private val client: () -> TuyaCloudClient?) {
    private val app = context.applicationContext
    private val _ui = MutableStateFlow(ScenesUi())
    val ui: StateFlow<ScenesUi> = _ui

    private val _tuya = MutableStateFlow(TuyaFetch())
    val tuya: StateFlow<TuyaFetch> = _tuya

    init {
        GwSceneStore.migrate(app)
        reload()
    }

    /** Znova načíta z telefónu (napr. po obnovení zálohy). */
    fun reload() {
        _ui.value = _ui.value.copy(rooms = GwSceneStore.rooms(app), space = GwSceneStore.space(app))
    }

    fun clearMessage() { _ui.value = _ui.value.copy(message = null) }
    fun clearLog() { _ui.value = _ui.value.copy(log = "") }

    private fun log(line: String) {
        val cur = _ui.value.log
        val next = (if (cur.isEmpty()) "" else "$cur\n\n") + line
        _ui.value = _ui.value.copy(log = if (next.length > 60_000) next.takeLast(60_000) else next)
    }

    // ------------------------------------------------------------ miestnosti v telefóne

    fun saveRooms(rooms: List<SceneRoom>) {
        GwSceneStore.saveRooms(app, rooms)
        _ui.value = _ui.value.copy(rooms = rooms)
    }

    fun saveRoom(room: SceneRoom) = saveRooms(GatewayScenes.updateRoom(_ui.value.rooms, room))

    /** Zmaže miestnosť LEN v telefóne. Do Tuya sa nič nezapisuje; zariadenia ostanú v appke aj v iných miestnostiach. */
    fun deleteRoom(roomId: String, onDone: () -> Unit = {}) {
        saveRooms(_ui.value.rooms.filter { it.id != roomId })
        onDone()
    }

    fun setSpace(id: String) {
        GwSceneStore.saveSpace(app, id)
        _ui.value = _ui.value.copy(space = id.trim())
    }

    // ------------------------------------------------------------ čítanie z Tuya cloudu (GET)

    private fun friendly(e: Throwable): String = if (e is CloudException) GatewayRule.errorText(e) else CloudParse.describe(e)

    /** space_id: uložené, inak owner_id brány (ID domova v Smart Life), inak prvé z /v2.0/cloud/space/child (obe čítania). */
    private fun ensureSpace(c: TuyaCloudClient, gatewayDevId: String?): String {
        _ui.value.space.takeIf { it.isNotBlank() }?.let { return it }
        var id = ""
        if (!gatewayDevId.isNullOrBlank()) {
            log("→ GET /v1.0/devices/$gatewayDevId (owner_id = domov v Smart Life)")
            id = runCatching { c.ruleDeviceOwner(gatewayDevId).first }.onFailure { log("← CHYBA\n" + GatewayRule.errorText(it)) }.getOrDefault("")
            if (id.isNotBlank()) log("← owner_id = $id")
        }
        if (id.isBlank()) {
            log("→ GET /v2.0/cloud/space/child")
            id = runCatching { GatewayRule.spaceIds(c.ruleSpaces()).firstOrNull().orEmpty() }.onFailure { log("← CHYBA\n" + GatewayRule.errorText(it)) }.getOrDefault("")
        }
        if (id.isBlank()) throw IllegalStateException("Nepodarilo sa zistiť domov v Tuya (space_id). Zadaj ho ručne v Miestnosti › Pokročilé.")
        GwSceneStore.saveSpace(app, id)
        _ui.value = _ui.value.copy(space = id)
        return id
    }

    /**
     * Stiahne všetky pravidlá (automatizácie) domova z Tuya cloudu a ku každému detail – IBA ČÍTANIE.
     * [gatewayHint] = zariadenie, podľa ktorého sa zistí domov (space_id), ak ešte nie je uložený.
     */
    fun fetchTuya(gatewayHint: String?) {
        if (_tuya.value.loading) return
        _tuya.value = _tuya.value.copy(loading = true, error = null)
        scope.launch {
            try {
                val res = withContext(Dispatchers.IO) {
                    val c = client() ?: throw IllegalStateException("Tuya cloud nie je nastavený (Nastavenia › Prepojenia a účty › Tuya cloud).")
                    val space = ensureSpace(c, gatewayHint)
                    log("Čítam pravidlá z Tuya (domov $space)")
                    TuyaImport.fetchAll(CloudRuleReader(c, ::log), space, ::log)
                }
                log("Načítaných ${res.rules.size} pravidiel" + if (res.failed.isNotEmpty()) ", detail sa nepodarilo načítať pri ${res.failed.size}" else "")
                _tuya.value = TuyaFetch(loaded = true, rules = res.rules.map { it.toString(2) }, failed = res.failed, at = System.currentTimeMillis())
            } catch (e: Exception) {
                android.util.Log.w("Domov", "čítanie pravidiel z Tuya zlyhalo", e)
                log("Čítanie pravidiel z Tuya: CHYBA\n" + friendly(e))
                _tuya.value = _tuya.value.copy(loading = false, loaded = false, error = friendly(e))
            }
        }
    }
}
