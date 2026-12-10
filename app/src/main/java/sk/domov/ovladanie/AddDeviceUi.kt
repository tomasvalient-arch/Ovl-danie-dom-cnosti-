package sk.domov.ovladanie

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/*
 * Pridať zariadenie (1.73.0): Zigbee cez bránu alebo WiFi zariadenie. Logika v DeviceAdd.kt.
 */

/** Stránka „Pridať zariadenie“; s [gatewayDevId] rovno otvorí Zigbee zoznam tej brány (zo Scén). */
object AddPage {
    const val ROUTE = "add-device"
    fun zigbee(gatewayDevId: String) = "$ROUTE:$gatewayDevId"
    fun gatewayOf(route: String): String? = route.takeIf { it.startsWith("$ROUTE:") }?.removePrefix("$ROUTE:")
}

/** Otvorí Smart Life (alebo Tuya Smart); ak nie je nainštalovaná, Obchod Play. */
internal fun openPairingApp(context: Context) {
    val pm = context.packageManager
    for (pkg in DeviceAdd.PAIRING_APPS) {
        val intent = runCatching { pm.getLaunchIntentForPackage(pkg) }.getOrNull() ?: continue
        try {
            context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return
        } catch (_: Exception) {
        }
    }
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=${DeviceAdd.PAIRING_APPS.first()}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (_: Exception) {
        openUrl(context, "https://play.google.com/store/apps/details?id=${DeviceAdd.PAIRING_APPS.first()}")
    }
}

@Composable
fun AddDeviceScreen(
    vm: HomeViewModel,
    gatewayDevId: String?,
    wifiOn: Boolean,
    onBack: () -> Unit,
    onScan: () -> Unit,
    onSync: () -> Unit,
    onImport: () -> Unit,
    onManual: () -> Unit,
    onCloud: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val devices by vm.devices.collectAsState()
    val cloud by vm.cloud.collectAsState()
    val scenes by vm.scenes.ui.collectAsState()
    // 0 = výber, 1 = Zigbee, 2 = WiFi
    var mode by rememberSaveable { mutableStateOf(if (gatewayDevId != null) 1 else 0) }
    val gateways = DeviceAdd.gateways(devices)
    var gwId by rememberSaveable { mutableStateOf(gatewayDevId ?: gateways.singleOrNull()?.devId) }
    var room by rememberSaveable { mutableStateOf("") }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var subs by remember { mutableStateOf<List<CloudDevice>?>(null) }
    val adding = remember { mutableStateListOf<String>() }
    val added = remember { mutableStateListOf<String>() }
    val gw = gateways.find { it.devId == gwId }

    fun load() {
        val g = gw ?: return
        loading = true
        error = null
        scope.launch {
            try {
                subs = vm.gatewaySubs(g)
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                error = GatewayRule.errorText(e)
                subs = null
            } finally {
                loading = false
            }
        }
    }
    LaunchedEffect(gwId, mode, cloud != null) { if (mode == 1 && gw != null && cloud != null) load() }

    var tick by remember { mutableStateOf(0) }
    LaunchedEffect(gwId) {
        while (true) {
            kotlinx.coroutines.delay(3000)
            tick++
        }
    }
    val roomError = room.trim().takeIf { it.isNotEmpty() && scenes.rooms.none { r -> Rooms.same(r.name, it) } }?.let { Rooms.nameError(it, scenes.rooms) }

    fun add(c: CloudDevice) {
        val g = gw ?: return
        if (c.id in adding || roomError != null) return
        adding += c.id
        scope.launch {
            val err = vm.addSubDevice(c, g, room.trim())
            adding -= c.id
            if (err == null) {
                added += c.id
                Toast.makeText(context, "Pridané: ${c.name}", Toast.LENGTH_SHORT).show()
            } else error = "„${c.name}“: $err"
        }
    }

    PageScaffold("Pridať zariadenie", onBack = { if (mode != 0 && gatewayDevId == null) mode = 0 else onBack() }, subtitle = when (mode) {
        1 -> "Zigbee cez bránu"
        2 -> "WiFi zariadenie"
        else -> "Vyber druh zariadenia"
    }) {
        if (mode == 0) {
            DomovCard(padding = 10.dp, spacing = 0.dp) {
                SettingRow(Sym.lightbulb, "Zigbee cez bránu", caption = "Vypínače, stmievače, senzory spárované s bránou v Smart Life", onClick = { mode = 1 })
                SettingRow(Sym.outlet, "WiFi zariadenie", caption = "Zásuvky, svetlá, brána, fritéza… v domácej WiFi", onClick = { mode = 2 })
            }
            PairingHint(context)
            return@PageScaffold
        }

        if (mode == 2) {
            DomovCard(padding = 10.dp, spacing = 0.dp) {
                SettingRow(Sym.search, "Hľadať v sieti", caption = if (wifiOn) "Nájde zariadenia na tejto WiFi, s cloudom jedným ťuknutím" else "Len na domácej WiFi", enabled = wifiOn, onClick = onScan)
                SettingRow(Sym.sync, "Synchronizovať s Tuya cloudom", caption = if (cloud != null) "Doplní chýbajúce zariadenia z účtu Smart Life" else "Najprv nastav Tuya cloud", onClick = onSync)
                SettingRow(Sym.uploadFile, "Import zariadení", caption = "devices.json (tinytuya), iný telefón, záloha", onClick = onImport)
                SettingRow(Sym.edit, "Pridať ručne", caption = "IP adresa, Device ID, local key", onClick = onManual)
            }
            PairingHint(context)
            return@PageScaffold
        }

        // ------------------------------------------------ Zigbee cez bránu
        if (cloud == null) {
            NoticeCard("Názvy a typy zariadení brány appka berie z Tuya cloudu. Bez neho vidí len zariadenia, ktoré sa ozvali bráne.", NoticeKind.Warning)
            FilledTonalButton(onClick = onCloud, modifier = Modifier.fillMaxWidth()) { Text("Nastaviť Tuya cloud") }
        }
        SectionLabel("1. Brána")
        DomovCard(padding = 14.dp, spacing = 10.dp) {
            if (gateways.isEmpty()) {
                NoticeCard("V appke zatiaľ nie je žiadna Zigbee brána. Pridaj ju najprv ako WiFi zariadenie (Hľadať v sieti alebo Synchronizovať).", NoticeKind.Warning)
                OutlinedButton(onClick = { mode = 2 }, modifier = Modifier.fillMaxWidth()) { Text("Pridať bránu (WiFi)") }
            } else {
                ChipRow { gateways.forEach { g -> DomovChip(g.name, selected = gwId == g.devId, onClick = { gwId = g.devId; subs = null }) } }
                if (gw != null) Text("${Gateways.childCount(gw)} zariadení tejto brány už je v appke", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (gw == null) {
            PairingHint(context)
            return@PageScaffold
        }

        SectionLabel("2. Miestnosť (nepovinné)")
        DomovCard(padding = 14.dp, spacing = 10.dp) {
            val choices = DeviceAdd.roomChoices(scenes.rooms.map { it.name }, devices)
            ChipRow {
                DomovChip("Podľa typu", selected = room.isBlank(), onClick = { room = "" })
                choices.forEach { r -> DomovChip(r, selected = room == r, onClick = { room = r }) }
            }
            DomovTextField(value = room, onValueChange = { room = it }, label = { Text("Nová miestnosť (napr. Obývačka)") }, singleLine = true, isError = roomError != null, modifier = Modifier.fillMaxWidth())
            roomError?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
            InfoHint("Pridané zariadenie sa dá do tejto miestnosti (nová sa vytvorí) a na Domove je v skupine s jej názvom. Prázdne = bez miestnosti, na Domove podľa typu. Zoznam miestností a zaškrtávanie zariadení: Nastavenia › Miestnosti.")
        }

        SectionLabel("3. Zariadenia brány, ktoré v appke chýbajú")
        DomovCard(padding = 14.dp, spacing = 10.dp) {
            if (loading) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            error?.let { NoticeCard(it, NoticeKind.Warning) }
            val list = subs
            if (list != null) {
                val fresh = DeviceAdd.newOnes(list, devices).filterNot { it.id in added }
                val already = DeviceAdd.alreadyAdded(list, devices)
                if (fresh.isEmpty() && Rooms.entries(gw, devices, list, vm.seenCids(gw)).none { it.unknown }) {
                    NoticeCard(
                        if (list.isEmpty()) "Cloud pri tejto bráne nevrátil žiadne zariadenia. Spáruj ich najprv v Smart Life (Pridať zariadenie › Zigbee, cez túto bránu)."
                        else "Všetky zariadenia tejto brány ($already) už v appke sú.",
                        if (list.isEmpty()) NoticeKind.Info else NoticeKind.Good,
                    )
                } else {
                    fresh.forEach { c ->
                        DialogCard {
                            Text(c.name, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)
                            Text(DeviceAdd.kindText(c) + if (c.online) " · online" else " · offline", style = MaterialTheme.typography.bodySmall)
                            Button(enabled = c.id !in adding, onClick = { add(c) }) { Text(if (c.id in adding) "Pridávam…" else "Pridať" + if (room.isNotBlank()) " do „${room.trim()}“" else "") }
                        }
                    }
                    if (fresh.size > 1) FilledTonalButton(onClick = { fresh.forEach { add(it) } }, modifier = Modifier.fillMaxWidth()) { Text("Pridať všetky (${fresh.size})") }
                }
            }
            val seen = remember(tick, gwId) { vm.seenCids(gw) }
            val unknown = Rooms.entries(gw, devices, subs, seen).filter { it.unknown && it.cid !in added }
            unknown.forEach { e ->
                DialogCard {
                    Text(e.name, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)
                    Text(Rooms.caption(e, emptyList(), SceneRoom(name = room)), style = MaterialTheme.typography.bodySmall)
                    Button(enabled = e.cid !in adding && roomError == null, onClick = {
                        adding += e.cid
                        scope.launch {
                            val err = vm.addToRoom(e, gw, room.trim())
                            adding -= e.cid
                            if (err == null) added += e.cid else error = "„${e.name}“: $err"
                        }
                    }) { Text(if (e.cid in adding) "Pridávam…" else "Pridať" + if (room.isNotBlank()) " do „${room.trim()}“" else "") }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedButton(enabled = !loading, onClick = {
                    if (cloud != null) load()
                    scope.launch { vm.discoverGateway(gw)?.let { error = "Brána: $it" } }
                }, modifier = Modifier.weight(1f)) { Text("Načítať znova") }
                OutlinedButton(onClick = { openPairingApp(context) }, modifier = Modifier.weight(1f)) { Text("Otvoriť Smart Life") }
            }
        }
        PairingHint(context, showButton = false)
    }
}

/** Vysvetlenie párovania: samotné spárovanie robí Smart Life, Domov zariadenie potom len prevezme. */
@Composable
private fun PairingHint(context: Context, showButton: Boolean = true) {
    NoticeCard(
        "Nové zariadenie najprv spáruj v appke Smart Life (Pridať zariadenie). Tuya API nové Zigbee zariadenie spárovať nevie – " +
            "Domov ho potom len prevezme z cloudu a ovláda lokálne.",
        NoticeKind.Info,
    )
    if (showButton) OutlinedButton(onClick = { openPairingApp(context) }, modifier = Modifier.fillMaxWidth()) { Text("Otvoriť Smart Life") }
}
