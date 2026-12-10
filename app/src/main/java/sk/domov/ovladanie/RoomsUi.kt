package sk.domov.ovladanie

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/*
 * Miestnosť › + Pridať zariadenie (1.77.0): hocijaké zariadenie z appky (aj také, ktoré už je v inej miestnosti) a nové
 * Zigbee zariadenia brán – z Tuya cloudu aj cid, ktoré brána hlásila a cloud nepozná (objavovanie z 1.76). Nové sa pridajú
 * do appky aj do miestnosti. Logika je v Rooms.kt.
 */

@Composable
fun AddToRoomPicker(vm: HomeViewModel, room: SceneRoom, onPage: (String) -> Unit) {
    val context = LocalContext.current
    val devices by vm.devices.collectAsState()
    val ui by vm.scenes.ui.collectAsState()
    val selected = remember(room.id) { mutableStateListOf<String>() }
    val candidates = Rooms.candidates(room, devices)

    SectionLabel("Zariadenia v appke")
    DomovCard(padding = 14.dp, spacing = 6.dp) {
        if (candidates.isEmpty()) {
            Text("Všetky zariadenia z appky už v tejto miestnosti sú.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        candidates.forEach { d ->
            val kind = when {
                Gateways.isGateway(d) -> "Zigbee brána"
                d.isSub -> DeviceAdd.kindOf(d.category, d.model) + " · cez " + (devices.find { it.devId == d.gatewayId }?.name ?: "bránu")
                else -> "WiFi"
            }
            CheckRow(
                title = d.name,
                caption = listOfNotNull(kind, Rooms.otherRooms(ui.rooms, d, room)).joinToString(" · "),
                checked = d.devId in selected,
                verticalPadding = 4.dp,
                onChange = { on -> if (on) selected += d.devId else selected -= d.devId },
            )
        }
        if (candidates.isNotEmpty()) Button(enabled = selected.isNotEmpty(), onClick = {
            vm.addDevicesToRoom(room.id, selected.toList())
            selected.clear()
        }, modifier = Modifier.fillMaxWidth()) { Text(if (selected.isEmpty()) "Pridať vybrané" else "Pridať vybrané (${selected.size})") }
        InfoHint("Jedno zariadenie môže byť vo viacerých miestnostiach – napr. dvojitý vypínač v Obývačke aj v Kuchyni.")
    }

    val gateways = DeviceAdd.gateways(devices)
    SectionLabel("Nové zariadenia z brány")
    if (gateways.isEmpty()) {
        DomovCard(padding = 14.dp, spacing = 8.dp) {
            Text("V appke nie je žiadna Zigbee brána. WiFi zariadenia a bránu pridáš v Pridať zariadenie.", style = MaterialTheme.typography.bodySmall)
            OutlinedButton(onClick = { onPage(AddPage.ROUTE) }, modifier = Modifier.fillMaxWidth()) { Text("Pridať zariadenie do appky") }
        }
    }
    gateways.forEach { gw -> NewFromGatewayCard(vm, room, gw) }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        OutlinedButton(onClick = { openPairingApp(context) }, modifier = Modifier.weight(1f)) { Text("Otvoriť Smart Life") }
        OutlinedButton(onClick = { onPage(AddPage.ROUTE) }, modifier = Modifier.weight(1f)) { Text("WiFi zariadenie") }
    }
    InfoHint("Nové zariadenie najprv spáruj v Smart Life (do brány alebo cez WiFi), potom sa vráť sem a ťukni na „Obnoviť zoznam z brány“.")
}

/** Zariadenia jednej brány, ktoré ešte nie sú v appke (cloud + cid videné bránou), s tlačidlom Pridať. */
@Composable
private fun NewFromGatewayCard(vm: HomeViewModel, room: SceneRoom, gw: Device) {
    val scope = rememberCoroutineScope()
    val devices by vm.devices.collectAsState()
    val cloud by vm.cloud.collectAsState()
    val wifi by vm.wifi.collectAsState()
    var subs by remember(gw.devId) { mutableStateOf<List<CloudDevice>?>(null) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var tick by remember { mutableStateOf(0) }
    val busy = remember { mutableStateListOf<String>() }

    // hlásenia brány sa objavujú samy (trvalé spojenie), preto sa zoznam každé 3 s prečíta znova
    LaunchedEffect(gw.devId) {
        while (true) {
            kotlinx.coroutines.delay(3000)
            tick++
        }
    }
    val seen = remember(tick, gw.devId, devices.size) { vm.seenCids(gw) }
    val fresh = Rooms.newFromGateway(gw, devices, subs, seen)

    fun refresh(askGateway: Boolean = true) {
        loading = true
        error = null
        scope.launch {
            val problems = ArrayList<String>()
            if (cloud != null) {
                try {
                    subs = vm.gatewaySubs(gw)
                } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    problems += "Tuya cloud: " + GatewayRule.errorText(e)
                }
            }
            if (askGateway) {
                if (wifi != null) vm.discoverGateway(gw)?.let { problems += "Brána: $it" } else problems += "Telefón nie je na domácej WiFi – brána sa nepýtala."
            }
            error = problems.joinToString("\n").ifBlank { null }
            loading = false
        }
    }
    LaunchedEffect(gw.devId, cloud != null) { if (cloud != null) refresh(askGateway = false) }

    DomovCard(padding = 14.dp, spacing = 8.dp) {
        Text(gw.name, style = MaterialTheme.typography.titleSmall)
        Text(
            (if (fresh.isEmpty()) "Žiadne nové zariadenie" else "${fresh.size} ${BackupSummary.plural(fresh.size, "nové zariadenie", "nové zariadenia", "nových zariadení")}") +
                (GatewayHub.statusText(gw)?.let { " · $it" } ?: ""),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (loading) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        error?.let { NoticeCard(it, NoticeKind.Warning) }
        fresh.forEach { e ->
            Text(e.name, style = MaterialTheme.typography.bodyLarge)
            Text(Rooms.caption(e, emptyList(), room), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            TextButton(enabled = e.cid !in busy, onClick = {
                busy += e.cid
                scope.launch {
                    val err = vm.addToRoom(e, gw, room.name)
                    busy -= e.cid
                    if (err != null) error = "„${e.name}“: $err"
                }
            }) { Text(if (e.cid in busy) "Pridávam…" else "Pridať do „${room.name}“") }
        }
        OutlinedButton(enabled = !loading, onClick = { refresh() }, modifier = Modifier.fillMaxWidth()) { Text(if (loading) "Načítavam…" else "Obnoviť zoznam z brány") }
        if (cloud == null) InfoHint("Bez Tuya cloudu appka vidí len zariadenia, ktoré sa ozvali bráne. Ťukni na senzor alebo stlač tlačidlo – objaví sa tu.")
    }
}
