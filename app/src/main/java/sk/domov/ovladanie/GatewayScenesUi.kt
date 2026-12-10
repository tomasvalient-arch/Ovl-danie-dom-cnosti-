package sk.domov.ovladanie

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONObject

/*
 * Nastavenia › Miestnosti (od 1.84.0 IBA NA ČÍTANIE pravidiel): zoznam miestností › miestnosť (zariadenia, + Pridať zariadenie,
 * pravidlá zo Smart Life, ktoré sa jej týkajú) › zariadenie (pravidlá, ktoré ho spúšťajú alebo ovládajú). Domov pravidlá
 * nevytvára, neupravuje ani nemaže – nastavujú sa v aplikácii Smart Life. Logika v Rooms.kt, TuyaImport.kt, TuyaRulesView.kt.
 */

object ScenePage {
    const val LIST = "scenes"
    fun room(roomId: String) = "scene-room:$roomId"
    fun device(roomId: String, devId: String) = "scene-trigger:$roomId:$devId"

    /** Rozloží cestu na (druh, ID…), alebo null. */
    fun parse(route: String): Pair<String, List<String>>? {
        val kind = route.substringBefore(':')
        if (kind !in setOf("scene-room", "scene-trigger") || !route.contains(':')) return null
        return kind to route.substringAfter(':').split(':')
    }
}

// ------------------------------------------------------------ spoločné časti

@Composable
internal fun ScenesStatus(vm: HomeViewModel) {
    val ui by vm.scenes.ui.collectAsState()
    ui.message?.let { NoticeCard(it, NoticeKind.Info) }
}

/** Ladiaci záznam požiadaviek a odpovedí (na skopírovanie a poslanie pri chybe). */
@Composable
internal fun DebugLog(vm: HomeViewModel) {
    val ui by vm.scenes.ui.collectAsState()
    if (ui.log.isEmpty()) return
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    var open by remember { mutableStateOf(false) }
    SectionLabel("Ladiaci záznam")
    DomovCard(padding = 12.dp, spacing = 6.dp) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = { open = !open }) { Text(if (open) "Skryť" else "Zobraziť") }
            TextButton(onClick = {
                clipboard.setText(AnnotatedString(ui.log))
                Toast.makeText(context, "Skopírované", Toast.LENGTH_SHORT).show()
            }) { Text("Kopírovať") }
            TextButton(onClick = { vm.scenes.clearLog() }) { Text("Vymazať") }
        }
        if (open) SelectionContainer { Text(ui.log, fontFamily = FontFamily.Monospace, fontSize = 11.sp, lineHeight = 15.sp) }
    }
}

@Composable
private fun ConfirmDelete(title: String, text: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    DomovAlert(
        onDismissRequest = onDismiss,
        icon = { Icon(Sym.delete, null) },
        title = { Text(title) },
        text = { Text(text) },
        danger = true,
        confirmButton = { DialogPrimaryButton(onClick = { onDismiss(); onConfirm() }) { Text("Zmazať") } },
        dismissButton = { DialogTextButton(onClick = onDismiss) { Text("Zrušiť") } },
    )
}

private fun deviceName(devices: List<Device>, devId: String) = devices.find { it.devId == devId }?.name ?: "Chýba v appke (${devId.takeLast(6)})"

/**
 * Pravidlá zo Smart Life preložené po slovensky; sťahujú sa raz po otvorení obrazovky (ak je Tuya cloud nastavený) a potom na
 * „Obnoviť z Tuya“. Iba čítanie.
 */
@Composable
private fun rememberTuyaRules(vm: HomeViewModel, hint: String?): List<TuyaImport.Imported> {
    val fetch by vm.scenes.tuya.collectAsState()
    val devices by vm.devices.collectAsState()
    val cloud by vm.cloud.collectAsState()
    LaunchedEffect(cloud != null) {
        if (cloud != null && !fetch.loaded && !fetch.loading && fetch.error == null) vm.scenes.fetchTuya(hint)
    }
    val raw = remember(fetch.rules) { fetch.rules.mapNotNull { runCatching { JSONObject(it) }.getOrNull() } }
    var cloudDevs by remember { mutableStateOf(emptyList<CloudDevice>()) }
    val first = remember(raw, devices) { TuyaImport.analyze(raw, devices) }
    val needCloud = first.any { it.unresolved.isNotEmpty() }
    LaunchedEffect(needCloud, fetch.loaded) { if (needCloud && fetch.loaded && cloudDevs.isEmpty()) cloudDevs = vm.cloudDeviceList() }
    return remember(raw, devices, cloudDevs) { if (cloudDevs.isEmpty()) first else TuyaImport.analyze(raw, devices, cloud = cloudDevs) }
}

/** Sekcia „Pravidlá zo Smart Life“ s tlačidlom Obnoviť z Tuya a zoznamom [rows] (len na čítanie). */
@Composable
private fun RulesSection(vm: HomeViewModel, hint: String?, onPage: (String) -> Unit, emptyText: String, rows: (List<TuyaImport.Imported>) -> List<TuyaRulesView.Row>) {
    val fetch by vm.scenes.tuya.collectAsState()
    val cloud by vm.cloud.collectAsState()
    val rules = rememberTuyaRules(vm, hint)
    val shown = rows(rules)

    SectionLabel("Pravidlá zo Smart Life")
    if (cloud == null) {
        NoticeCard("Na zobrazenie pravidiel treba prepojiť Tuya cloud (Access ID a Secret). Pravidlá sa v Domove len čítajú.", NoticeKind.Warning)
        FilledTonalButton(onClick = { onPage("cloud") }, modifier = Modifier.fillMaxWidth()) { Text("Nastaviť Tuya cloud") }
    } else {
        if (fetch.loading) {
            Text("Čítam pravidlá z Tuya…", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }
        fetch.error?.let { NoticeCard(it, NoticeKind.Warning) }
        if (fetch.loaded && fetch.failed.isNotEmpty()) {
            NoticeCard("U ${fetch.failed.size} ${BackupSummary.plural(fetch.failed.size, "pravidla", "pravidiel", "pravidiel")} sa nepodarilo načítať podrobnosti – ukážu sa len skrátene.", NoticeKind.Info)
        }
        if (fetch.loaded && shown.isEmpty()) {
            Text(emptyText, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        shown.forEach { r ->
            DomovCard(padding = 14.dp, spacing = 4.dp) {
                Text(r.title, style = MaterialTheme.typography.titleSmall)
                Text(r.text, style = MaterialTheme.typography.bodyMedium)
                TuyaRulesView.partText(r.part)?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                if (r.note.isNotBlank()) Text(r.note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        OutlinedButton(enabled = !fetch.loading, onClick = { vm.scenes.fetchTuya(hint) }, modifier = Modifier.fillMaxWidth()) {
            Text(if (fetch.loading) "Obnovujem…" else "Obnoviť z Tuya")
        }
    }
    InfoHint(TuyaRulesView.NOTE + " Zmeny, ktoré urobíš v Smart Life, sa tu ukážu po ťuknutí na „Obnoviť z Tuya“.")
}

// ------------------------------------------------------------ zoznam miestností

@Composable
fun ScenesScreen(vm: HomeViewModel, onBack: () -> Unit, onPage: (String) -> Unit) {
    val ui by vm.scenes.ui.collectAsState()
    val devices by vm.devices.collectAsState()
    var adding by rememberSaveable { mutableStateOf(false) }
    DisposableEffect(Unit) { onDispose { vm.scenes.clearMessage() } }

    PageScaffold("Miestnosti", onBack, subtitle = if (ui.rooms.isEmpty()) "Zariadenia podľa miestností" else "${ui.rooms.size} ${BackupSummary.plural(ui.rooms.size, "miestnosť", "miestnosti", "miestností")}") {
        DomovCard(padding = 10.dp, spacing = 0.dp) {
            if (ui.rooms.isEmpty()) {
                Text(
                    "Zatiaľ žiadna miestnosť. Miestnosť je skupina zariadení (napr. Chodba: senzor pohybu a svetlo). Pri každom zariadení uvidíš pravidlá zo Smart Life, ktoré sa ho týkajú.",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.fillMaxWidth(),
                )
            }
            ui.rooms.forEach { r ->
                val members = Rooms.members(r, devices).size
                SettingRow(
                    Sym.home, r.name,
                    caption = "$members ${BackupSummary.plural(members, "zariadenie", "zariadenia", "zariadení")}",
                    onClick = { onPage(ScenePage.room(r.id)) },
                )
            }
        }
        Button(onClick = { adding = true }, modifier = Modifier.fillMaxWidth()) { Text("Pridať miestnosť") }
        InfoHint(TuyaRulesView.NOTE)
    }
    if (adding) NewRoomDialog(vm, onDismiss = { adding = false }, onCreated = { adding = false; onPage(ScenePage.room(it.id)) })
}

@Composable
private fun NewRoomDialog(vm: HomeViewModel, onDismiss: () -> Unit, onCreated: (SceneRoom) -> Unit) {
    var name by rememberSaveable { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    DomovAlert(
        onDismissRequest = onDismiss,
        icon = { Icon(Sym.home, null) },
        title = { Text("Nová miestnosť") },
        text = {
            androidx.compose.foundation.layout.Column {
                DomovTextField(value = name, onValueChange = { name = it; error = null }, label = { Text("Názov (napr. Chodba)") }, singleLine = true, isError = error != null, modifier = Modifier.fillMaxWidth())
                error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            DialogPrimaryButton(onClick = { vm.createRoom(name).fold(onSuccess = onCreated, onFailure = { error = it.message }) }) { Text("Vytvoriť") }
        },
        dismissButton = { DialogTextButton(onClick = onDismiss) { Text("Zrušiť") } },
    )
}

// ------------------------------------------------------------ miestnosť

/** Popis zariadenia v miestnosti: druh (senzor, svetlo…), ako je pripojené, počet pravidiel zo Smart Life, v ktorých ďalších miestnostiach je. */
private fun memberCaption(room: SceneRoom, rooms: List<SceneRoom>, devices: List<Device>, d: Device, rules: List<TuyaImport.Imported>?): String = listOfNotNull(
    when {
        Gateways.isGateway(d) -> "Zigbee brána"
        else -> DeviceAdd.kindOf(d.category, d.model).takeIf { d.category.isNotBlank() }
    },
    when {
        Gateways.isGateway(d) -> null
        d.isSub -> "cez ${deviceName(devices, d.gatewayId)}"
        else -> "WiFi"
    },
    rules?.let { TuyaRulesView.forDevice(it, d).size.takeIf { n -> n > 0 }?.let { n -> TuyaRulesView.countText(n) } },
    Rooms.otherRooms(rooms, d, room),
).joinToString(" · ")

@Composable
fun SceneRoomScreen(vm: HomeViewModel, roomId: String, onBack: () -> Unit, onPage: (String) -> Unit) {
    val ui by vm.scenes.ui.collectAsState()
    val devices by vm.devices.collectAsState()
    val fetch by vm.scenes.tuya.collectAsState()
    val room = ui.rooms.find { it.id == roomId }
    var name by remember(room?.id) { mutableStateOf(room?.name.orEmpty()) }
    var picking by rememberSaveable { mutableStateOf(false) }
    var advanced by rememberSaveable { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(false) }
    var renameError by remember { mutableStateOf<String?>(null) }
    var space by remember(ui.space) { mutableStateOf(ui.space) }

    PageScaffold(room?.name ?: "Miestnosť", onBack, subtitle = "Zariadenia a pravidlá zo Smart Life") {
        if (room == null) {
            NoticeCard("Miestnosť sa nenašla (zmazaná).", NoticeKind.Info)
            return@PageScaffold
        }
        val members = Rooms.members(room, devices)
        val missing = room.devices.filter { id -> devices.none { it.devId == id } }
        val hint = members.firstOrNull()?.let { d -> d.gatewayId.ifBlank { d.devId } }
        val loadedRules = if (fetch.loaded) rememberTuyaRules(vm, hint) else null
        ScenesStatus(vm)

        SectionLabel("Zariadenia")
        DomovCard(padding = 10.dp, spacing = 0.dp) {
            if (members.isEmpty() && missing.isEmpty()) {
                Text(
                    "Miestnosť je prázdna. Pridaj zariadenia, ktoré sem patria – napr. Zigbee bránu, senzor pohybu a stmievač.",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.fillMaxWidth(),
                )
            }
            members.forEach { d ->
                SettingRow(
                    if (Gateways.isGateway(d)) Sym.devicesOther else Sym.lightbulb,
                    d.name,
                    caption = memberCaption(room, ui.rooms, devices, d, loadedRules),
                    onClick = { onPage(ScenePage.device(room.id, d.devId)) },
                )
            }
            missing.forEach { id ->
                SettingRow(Sym.warning, "Chýba v appke (${id.takeLast(6)})", caption = "Zariadenie už v appke nie je – ťukni a odober ho z miestnosti", onClick = { onPage(ScenePage.device(room.id, id)) })
            }
        }
        OutlinedButton(onClick = { picking = !picking }, modifier = Modifier.fillMaxWidth()) { Text(if (picking) "Zavrieť" else "+ Pridať zariadenie") }
        if (picking) AddToRoomPicker(vm, room, onPage)
        if (members.isNotEmpty() && !picking) InfoHint("Ťukni na zariadenie a uvidíš pravidlá zo Smart Life, ktoré ho spúšťajú alebo ovládajú.")

        // pravidlá zo Smart Life, ktoré sa týkajú miestnosti (len čítanie)
        RulesSection(vm, hint, onPage, "V Smart Life nie je žiadne pravidlo, ktoré by sa týkalo zariadení tejto miestnosti.") { rules ->
            TuyaRulesView.forRoom(rules, room, devices)
        }

        SectionLabel("Miestnosť")
        DomovCard(padding = 14.dp, spacing = 8.dp) {
            DomovTextField(value = name, onValueChange = { name = it; renameError = null }, label = { Text("Názov miestnosti") }, singleLine = true, isError = renameError != null, modifier = Modifier.fillMaxWidth())
            renameError?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
            if (name.isNotBlank() && name.trim() != room.name) TextButton(onClick = { renameError = vm.renameRoom(room.id, name) }) { Text("Uložiť názov") }
            InfoHint("Názov miestnosti je len v Domove. V Smart Life sa nemení.")
        }
        OutlinedButton(onClick = { confirm = true }, modifier = Modifier.fillMaxWidth()) { Text("Zmazať miestnosť") }

        TextButton(onClick = { advanced = !advanced }) { Text(if (advanced) "Skryť pokročilé" else "Pokročilé: číslo domova, ladiaci záznam") }
        if (advanced) {
            DomovCard(padding = 10.dp, spacing = 0.dp) {
                SettingRow(Sym.add, "Pridať zariadenie do appky", caption = "Nové Zigbee zariadenie z brány alebo WiFi zariadenie", onClick = { onPage(AddPage.ROUTE) })
            }
            DomovCard(padding = 14.dp, spacing = 8.dp) {
                DomovTextField(value = space, onValueChange = { space = it.trim() }, label = { Text("Číslo domova v Tuya (space_id)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                TextButton(enabled = space != ui.space, onClick = { vm.scenes.setSpace(space) }) { Text("Uložiť") }
                InfoHint("Zistí sa samo. Meň ho len vtedy, ak máš v Smart Life viac domovov a zobrazujú sa pravidlá zo zlého.")
            }
        }
        DebugLog(vm)
    }
    if (confirm && room != null) {
        ConfirmDelete(
            "Zmazať ${room.name}?",
            "Miestnosť sa zmaže len z Domova. Zariadenia ostanú v appke aj v iných miestnostiach a v Smart Life sa nič nezmení.",
            onConfirm = { vm.deleteRoom(room.id, onDone = onBack) },
            onDismiss = { confirm = false },
        )
    }
}

// ------------------------------------------------------------ zariadenie v miestnosti

@Composable
fun SceneDeviceScreen(vm: HomeViewModel, roomId: String, devId: String, onBack: () -> Unit, onPage: (String) -> Unit) {
    val ui by vm.scenes.ui.collectAsState()
    val devices by vm.devices.collectAsState()
    val room = ui.rooms.find { it.id == roomId }
    val dev = devices.find { it.devId == devId }
    var confirm by remember { mutableStateOf(false) }
    // po odobratí z miestnosti späť na miestnosť
    val inRoom = room != null && devId in room.devices
    LaunchedEffect(inRoom) { if (room != null && !inRoom) onBack() }

    PageScaffold(dev?.name ?: "Zariadenie", onBack, subtitle = room?.name.orEmpty()) {
        if (room == null) {
            NoticeCard("Miestnosť sa nenašla (zmazaná).", NoticeKind.Info)
            return@PageScaffold
        }
        ScenesStatus(vm)
        if (dev == null) {
            NoticeCard("Zariadenie už v appke nie je. Môžeš ho odobrať z miestnosti.", NoticeKind.Warning)
        } else {
            DomovCard(padding = 14.dp, spacing = 4.dp) {
                Text(
                    listOfNotNull(
                        if (Gateways.isGateway(dev)) "Zigbee brána" else DeviceAdd.kindOf(dev.category, dev.model).takeIf { dev.category.isNotBlank() },
                        if (Gateways.isGateway(dev)) null else if (dev.isSub) "cez ${deviceName(devices, dev.gatewayId)}" else "WiFi",
                    ).joinToString(" · ").ifBlank { dev.name },
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            RulesSection(vm, dev.gatewayId.ifBlank { dev.devId }, onPage, "V Smart Life nie je žiadne pravidlo, ktoré by sa týkalo tohto zariadenia.") { rules ->
                TuyaRulesView.forDevice(rules, dev)
            }
        }
        OutlinedButton(onClick = { confirm = true }, modifier = Modifier.fillMaxWidth()) { Text("Odobrať z miestnosti") }
    }
    if (confirm && room != null) {
        ConfirmDelete(
            "Odobrať z miestnosti ${room.name}?",
            "Zariadenie ostane v appke aj v iných miestnostiach. Pravidlá v Smart Life sa nezmenia.",
            onConfirm = { vm.removeFromRoom(room.id, devId) },
            onDismiss = { confirm = false },
        )
    }
}
