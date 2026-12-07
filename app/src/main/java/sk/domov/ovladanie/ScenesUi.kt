@file:OptIn(ExperimentalMaterial3Api::class)

package sk.domov.ovladanie

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

/**
 * Vlastné scény (od 1.70.0): zoznam scén a úprava jednej scény. Logika (príkazy, bezpečnosť, uloženie) je v UserScenes.kt,
 * spúšťanie vo ViewModeli (runScene). Obrazovky len zbierajú výber.
 */

/** Dole zobrazí správy z ViewModelu (výsledok spustenia scény) – na týchto stránkach nie je Domov, ktorý by ich ukázal. */
@Composable
private fun SceneMessages(vm: HomeViewModel, content: @Composable () -> Unit) {
    val snackbar = remember { SnackbarHostState() }
    val message by vm.message.collectAsState()
    LaunchedEffect(message) {
        message?.let { snackbar.showSnackbar(it); vm.clearMessage() }
    }
    Box(modifier = Modifier.fillMaxSize()) {
        content()
        SnackbarHost(snackbar, modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().imePadding().padding(12.dp))
    }
}

/** Text o súčasnom stave zariadenia pri výbere: „teraz vypnuté“, „teraz zapnuté · 40 % · teplá“. */
private fun nowText(item: SceneItem): String =
    if (!item.on) "teraz vypnuté" else "teraz " + UserScenes.describe(item).replaceFirst("Zapnúť", "zapnuté")

/** Ako sa položka scény ukáže v zozname. */
private class ItemView(val title: String, val caption: String, val broken: Boolean, val part: ScenePart?, val device: Device?, val values: Map<String, Any>)

private fun itemView(item: SceneItem, devices: List<Device>, values: (Device) -> Map<String, Any>): ItemView {
    val d = UserScenes.deviceOf(item, devices) ?: return ItemView("Zariadenie sa nenašlo", UserScenes.SKIP_MISSING, true, null, null, emptyMap())
    val v = values(d)
    // stav zariadenia je známy: skontroluj druh a časť; neznámy stav sa overí až pri spustení (appka sa opýta zariadenia)
    if (v.isNotEmpty() && !UserScenes.allowed(d, v)) return ItemView(d.name, UserScenes.SKIP_KIND, true, null, d, v)
    val part = UserScenes.partOf(d, v, item.part)
    if (v.isNotEmpty() && part == null) return ItemView(d.name, UserScenes.SKIP_PART, true, null, d, v)
    val partName = part?.name?.takeIf { it.isNotBlank() }
    val title = d.name + (partName?.let { " · $it" } ?: "")
    val extra = if (v.isEmpty()) " · stav zatiaľ neznámy" else ""
    return ItemView(title, UserScenes.describe(item) + extra, false, part, d, v)
}

// ------------------------------------------------------------------ zoznam scén

@Composable
internal fun ScenesScreen(vm: HomeViewModel, onBack: () -> Unit, onEdit: (String) -> Unit) {
    val scenes by vm.scenes.collectAsState()
    val devices by vm.devices.collectAsState()
    val running by vm.sceneRunning.collectAsState()
    val states by vm.states.collectAsState()
    val known by vm.known.collectAsState()
    fun values(d: Device): Map<String, Any> = deviceValues(d, states, known)

    SceneMessages(vm) {
        SettingsSubPage("Scény", onBack, subtitle = "Viac zariadení jedným ťuknutím") {
            InfoHint(
                "Scéna nastaví naraz viac svetiel a zásuviek: zapne, vypne, nastaví jas, teplotu bielej alebo farbu. " +
                    "Spúšťa sa ťuknutím na Domove (riadok Scény) a funguje na domácej WiFi. Zigbee zariadenia idú cez Zigbee bránu. " +
                    "Fritéza, ohrievač, termostat, rolety a senzory sa do scén nedajú – tie zostávajú len na ručné ovládanie.",
            )
            if (devices.isEmpty()) {
                NoticeCard("Najprv pridaj zariadenia (Nastavenia › Zariadenia), potom z nich zložíš scény.", NoticeKind.Info)
            }
            if (scenes.isEmpty()) {
                Text(
                    "Zatiaľ nemáš žiadnu scénu. Napríklad „Film“: lampa stlmená na 10 %, hlavné svetlo vypnuté.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            } else {
                DomovCard(padding = 10.dp, spacing = 0.dp) {
                    scenes.forEach { s ->
                        val caption = if (s.items.isEmpty()) "Zatiaľ bez zariadení – ťukni a pridaj" else {
                            val names = s.items.mapNotNull { UserScenes.deviceOf(it, devices)?.name }.distinct()
                            UserScenes.itemsText(s.items.size) + (if (names.isEmpty()) "" else " · " + names.take(3).joinToString(", ") + if (names.size > 3) "…" else "")
                        }
                        SettingRow(
                            icon = Sym.tune,
                            title = s.name,
                            caption = caption,
                            onClick = { onEdit(s.id) },
                            trailing = {
                                if (running == s.id) {
                                    CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.dp)
                                } else {
                                    IconButton(onClick = { vm.runScene(s.id) }, enabled = s.items.isNotEmpty() && running == null) {
                                        Icon(Sym.playArrow, contentDescription = "Spustiť scénu ${s.name}")
                                    }
                                }
                            },
                        )
                    }
                }
            }
            FilledTonalButton(
                onClick = {
                    val fresh = UserScene(UserScenes.newId(), UserScenes.defaultName(scenes), emptyList())
                    vm.saveScene(fresh)
                    // keď je scén príliš veľa, ViewModel napíše správu a scéna sa nevytvorí – nikam nepôjdeme
                    if (vm.scenes.value.any { it.id == fresh.id }) onEdit(fresh.id)
                },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(Sym.add, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Nová scéna")
            }
        }
    }
}

// ------------------------------------------------------------------ úprava scény

/** Položka výberu zariadení pri pridávaní do scény. */
private class PickEntry(val key: String, val title: String, val caption: String, val enabled: Boolean, val item: SceneItem?)

@Composable
internal fun SceneEditScreen(vm: HomeViewModel, sceneId: String, onBack: () -> Unit) {
    val scenes by vm.scenes.collectAsState()
    val scene = scenes.firstOrNull { it.id == sceneId }
    if (scene == null) {
        SettingsSubPage("Scéna", onBack) {
            Text("Táto scéna sa nenašla (možno bola zmazaná).", style = MaterialTheme.typography.bodyMedium)
        }
        return
    }
    SceneEditBody(vm, scene, scenes, onBack)
}

@Composable
private fun SceneEditBody(vm: HomeViewModel, scene: UserScene, scenes: List<UserScene>, onBack: () -> Unit) {
    val devices by vm.devices.collectAsState()
    val states by vm.states.collectAsState()
    val known by vm.known.collectAsState()
    val running by vm.sceneRunning.collectAsState()
    fun values(d: Device): Map<String, Any> = deviceValues(d, states, known)

    var name by rememberSaveable(scene.id) { mutableStateOf(scene.name) }
    val latest by rememberUpdatedState(scene)
    // názov sa ukladá hneď pri písaní (prázdny sa neukladá); pole si ponechá presný text aj s koncovou medzerou
    LaunchedEffect(name) {
        val clean = UserScenes.cleanName(name)
        if (clean.isNotBlank() && clean != latest.name) vm.saveScene(latest.copy(name = clean))
    }

    var picking by remember { mutableStateOf(false) }
    var editKey by rememberSaveable(scene.id) { mutableStateOf<String?>(null) }
    var confirmDelete by remember { mutableStateOf(false) }
    var confirmCapture by remember { mutableStateOf(false) }

    val index = scenes.indexOfFirst { it.id == scene.id }

    SceneMessages(vm) {
        SettingsSubPage(scene.name, onBack, subtitle = UserScenes.itemsText(scene.items.size)) {
            val isRunning = running == scene.id
            Button(
                onClick = { vm.runScene(scene.id) },
                enabled = scene.items.isNotEmpty() && running == null,
                modifier = Modifier.fillMaxWidth(),
            ) {
                if (isRunning) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
                } else {
                    Icon(Sym.playArrow, contentDescription = null, modifier = Modifier.size(20.dp))
                }
                Spacer(Modifier.width(8.dp))
                Text(if (isRunning) "Spúšťam…" else "Spustiť scénu")
            }

            DomovTextField(
                value = name,
                onValueChange = { name = it.take(UserScenes.MAX_NAME) },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Názov scény") },
                singleLine = true,
            )

            SectionLabel("Zariadenia v scéne")
            if (scene.items.isEmpty()) {
                Text(
                    "Zatiaľ nič. Pridaj svetlá alebo zásuvky – pri každom si zvolíš, či sa zapne alebo vypne, a pri svetle jas, teplotu alebo farbu.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            } else {
                DomovCard(padding = 10.dp, spacing = 0.dp) {
                    scene.items.forEach { item ->
                        val view = itemView(item, devices, ::values)
                        SettingRow(
                            icon = view.device?.let { kindIcon(it, view.values, item.on) } ?: Sym.warning,
                            title = view.title,
                            caption = view.caption,
                            enabled = true,
                            onClick = if (view.broken) null else ({ editKey = item.key }),
                            trailing = {
                                IconButton(onClick = { vm.saveScene(UserScenes.withoutItem(scene, item.deviceId, item.part)) }) {
                                    Icon(Sym.close, contentDescription = "Odobrať zo scény")
                                }
                            },
                        )
                    }
                }
                if (scene.items.any { itemView(it, devices, ::values).broken }) {
                    NoticeCard("Niektoré položky sa nedajú spustiť – takéto zariadenie sa pri spustení preskočí. Odober ich krížikom.", NoticeKind.Warning)
                }
            }

            FilledTonalButton(onClick = { picking = true }, modifier = Modifier.fillMaxWidth()) {
                Icon(Sym.add, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Pridať zariadenie")
            }
            if (scene.items.isNotEmpty()) {
                TextButton(onClick = { confirmCapture = true }, modifier = Modifier.fillMaxWidth()) {
                    Text("Nastaviť podľa toho, ako to svieti teraz")
                }
            }

            if (scenes.size > 1) {
                SectionLabel("Poradie na Domove")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    TextButton(onClick = { vm.moveScene(scene.id, -1) }, enabled = index > 0, modifier = Modifier.weight(1f)) {
                        Icon(Sym.arrowUpward, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Vyššie")
                    }
                    TextButton(onClick = { vm.moveScene(scene.id, 1) }, enabled = index in 0 until scenes.size - 1, modifier = Modifier.weight(1f)) {
                        Icon(Sym.arrowDownward, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Nižšie")
                    }
                }
            }

            TextButton(onClick = { confirmDelete = true }, modifier = Modifier.fillMaxWidth()) {
                Icon(Sym.delete, contentDescription = null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Zmazať scénu", color = MaterialTheme.colorScheme.error)
            }
        }
    }

    // ---- výber zariadení
    if (picking) {
        val entries = pickEntries(scene, devices, ::values)
        PickDialog(
            entries = entries,
            onDismiss = { picking = false },
            onAdd = { chosen ->
                picking = false
                var next = scene
                chosen.forEach { e -> e.item?.let { next = UserScenes.withItem(next, it) } }
                if (next !== scene) vm.saveScene(next)
            },
        )
    }

    // ---- úprava jednej položky
    editKey?.let { key ->
        val item = scene.items.firstOrNull { it.key == key }
        val view = item?.let { itemView(it, devices, ::values) }
        val dev = view?.device
        if (item != null && view != null && dev != null && !view.broken) {
            val now = if (view.values.isNotEmpty()) UserScenes.capture(dev, view.values, item.part) else null
            ItemDialog(
                title = view.title,
                part = view.part ?: ScenePart(item.part, "", canDim = false, canTemp = false, canColour = false),
                item = item,
                now = now,
                onSave = { saved -> editKey = null; vm.saveScene(UserScenes.withItem(scene, saved)) },
                onDismiss = { editKey = null },
            )
        }
    }

    if (confirmCapture) {
        DomovAlert(
            onDismissRequest = { confirmCapture = false },
            icon = { Icon(Sym.tune, null) },
            title = { Text("Prepísať nastavenia?") },
            text = { Text("Každá položka sa nastaví podľa toho, ako zariadenie svieti alebo je zapnuté práve teraz (jas, teplota, farba, zapnuté / vypnuté). Zariadenia, ktoré neodpovedajú, ostanú tak, ako sú.") },
            confirmButton = {
                DialogPrimaryButton(onClick = {
                    confirmCapture = false
                    val items = scene.items.map { it0 ->
                        val view = itemView(it0, devices, ::values)
                        val dev = view.device
                        if (view.broken || dev == null || view.values.isEmpty()) it0 else UserScenes.capture(dev, view.values, it0.part)
                    }
                    vm.saveScene(scene.copy(items = items))
                }) { Text("Prepísať") }
            },
            dismissButton = { DialogTextButton(onClick = { confirmCapture = false }) { Text("Zrušiť") } },
        )
    }

    if (confirmDelete) {
        DomovAlert(
            onDismissRequest = { confirmDelete = false },
            icon = { Icon(Sym.delete, null) },
            title = { Text("Zmazať scénu?") },
            text = { Text("Scéna „${scene.name}“ sa zmaže. Zariadenia ostanú, ako sú.") },
            danger = true,
            confirmButton = {
                DialogPrimaryButton(onClick = { confirmDelete = false; vm.deleteScene(scene.id); onBack() }) { Text("Zmazať") }
            },
            dismissButton = { DialogTextButton(onClick = { confirmDelete = false }) { Text("Zrušiť") } },
        )
    }
}

/** Čo sa dá do scény pridať: časti zariadení so známym stavom; zariadenia, ktoré ešte neodpovedali, ako nedostupné. */
private fun pickEntries(scene: UserScene, devices: List<Device>, values: (Device) -> Map<String, Any>): List<PickEntry> {
    val out = ArrayList<PickEntry>()
    for (d in devices) {
        val v = values(d)
        val parts = UserScenes.parts(d, v)
        if (parts.isNotEmpty()) {
            for (p in parts) {
                val taken = scene.items.any { it.deviceId == d.id && it.part == p.key }
                if (taken) continue
                val cap = UserScenes.capture(d, v, p.key)
                val title = d.name + (p.name.takeIf { it.isNotBlank() }?.let { " · $it" } ?: "")
                out += PickEntry("${d.id}|${p.key}", title, nowText(cap), true, cap)
            }
        } else if (v.isEmpty()) {
            // zariadenie ešte nikdy neodpovedalo (napr. Zigbee zariadenie, kým nemá bránu): druh sa nedá určiť
            val kind = AutoDevices.kind(d, v)
            if (kind in setOf(AutoKind.LIGHT, AutoKind.SOCKET, AutoKind.OTHER, AutoKind.UNKNOWN) && !SafeOff.risky(d, v)) {
                out += PickEntry("${d.id}|", d.name, "stav zatiaľ neznámy – pridá sa, keď zariadenie odpovie", false, null)
            }
        }
    }
    return out
}

@Composable
private fun PickDialog(entries: List<PickEntry>, onDismiss: () -> Unit, onAdd: (List<PickEntry>) -> Unit) {
    val picked = remember { mutableStateListOf<String>() }
    DomovDialog(
        onDismiss = onDismiss,
        title = { Text("Pridať do scény") },
        icon = { Icon(Sym.add, null) },
        confirmButton = {
            DialogPrimaryButton(onClick = { onAdd(entries.filter { it.key in picked }) }, enabled = picked.isNotEmpty()) {
                Text(if (picked.isEmpty()) "Pridať" else "Pridať (${picked.size})")
            }
        },
        dismissButton = { DialogTextButton(onClick = onDismiss) { Text("Zrušiť") } },
    ) {
        if (entries.isEmpty()) {
            Text(
                "Nie je čo pridať. Do scén sa dajú svetlá a zásuvky, ktoré už odpovedali aspoň raz, a ešte nie sú v tejto scéne.",
                style = MaterialTheme.typography.bodyMedium,
            )
        } else {
            entries.forEach { e ->
                CheckRow(
                    title = e.title,
                    caption = e.caption,
                    checked = e.key in picked,
                    enabled = e.enabled,
                    onChange = { on -> if (on) picked.add(e.key) else picked.remove(e.key) },
                )
            }
        }
    }
}

@Composable
private fun ItemDialog(title: String, part: ScenePart, item: SceneItem, now: SceneItem?, onSave: (SceneItem) -> Unit, onDismiss: () -> Unit) {
    var draft by remember { mutableStateOf(item) }
    DomovDialog(
        onDismiss = onDismiss,
        title = { Text(title) },
        icon = { Icon(Sym.tune, null) },
        confirmButton = { DialogPrimaryButton(onClick = { onSave(draft.clean()) }) { Text("Hotovo") } },
        dismissButton = { DialogTextButton(onClick = onDismiss) { Text("Zrušiť") } },
    ) {
        Segmented(
            options = listOf<Pair<String, ImageVector?>>("Zapnúť" to null, "Vypnúť" to null),
            selected = if (draft.on) 0 else 1,
            onSelect = { draft = draft.copy(on = it == 0) },
        )
        if (draft.on) {
            if (part.canDim) {
                CheckRow(
                    title = "Nastaviť jas",
                    caption = if (draft.percent == null) "Svetlo si nechá jas, aký malo" else null,
                    checked = draft.percent != null,
                    onChange = { on -> draft = draft.copy(percent = if (on) (draft.percent ?: 100) else null) },
                )
                draft.percent?.let { p ->
                    LabeledSlider(
                        title = "Jas",
                        value = p.toFloat(),
                        range = 1f..100f,
                        enabled = true,
                        valueText = { "${it.roundToInt()} %" },
                        onFinished = { draft = draft.copy(percent = it.roundToInt().coerceIn(1, 100)) },
                    )
                }
            }
            val modes = buildList {
                add("Nemeniť")
                if (part.canTemp) add("Biela")
                if (part.canColour) add("Farba")
            }
            if (modes.size > 1) {
                val mode = when {
                    draft.hue != null && "Farba" in modes -> modes.indexOf("Farba")
                    draft.temp != null && "Biela" in modes -> modes.indexOf("Biela")
                    else -> 0
                }
                Text("Farba svetla", style = MaterialTheme.typography.titleSmall)
                Segmented(
                    options = modes.map { it to null as ImageVector? },
                    selected = mode,
                    onSelect = { i ->
                        draft = when (modes[i]) {
                            "Biela" -> draft.copy(temp = draft.temp ?: 30, hue = null, sat = null)
                            "Farba" -> draft.copy(hue = draft.hue ?: 25, sat = draft.sat ?: 100, temp = null)
                            else -> draft.copy(temp = null, hue = null, sat = null)
                        }
                    },
                )
            }
            val temp = draft.temp
            if (part.canTemp && temp != null && draft.hue == null) {
                LabeledSlider(
                    title = "Teplota bielej",
                    value = temp.toFloat(),
                    range = 0f..100f,
                    enabled = true,
                    valueText = { UserScenes.tempName(it.roundToInt()) },
                    onFinished = { draft = draft.copy(temp = it.roundToInt().coerceIn(0, 100)) },
                )
            }
            val hue = draft.hue
            if (part.canColour && hue != null) {
                ChipRow {
                    UserScenes.COLOURS.forEach { (colourName, h) ->
                        DomovChip(label = colourName, selected = hue == h, onClick = { draft = draft.copy(hue = h, sat = 100) })
                    }
                }
                if (UserScenes.COLOURS.none { it.second == hue }) {
                    Text(
                        "Odtieň z aktuálneho stavu svetla (${UserScenes.colourName(hue).lowercase()}). Ťuknutím na farbu ho nahradíš.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                LabeledSlider(
                    title = "Sýtosť",
                    value = (draft.sat ?: 100).toFloat(),
                    range = 0f..100f,
                    enabled = true,
                    valueText = { "${it.roundToInt()} %" },
                    onFinished = { draft = draft.copy(sat = it.roundToInt().coerceIn(0, 100)) },
                )
            }
            if (!part.canDim && !part.canTemp && !part.canColour) {
                Text(
                    "Tomuto zariadeniu sa dá nastaviť len zapnutie alebo vypnutie.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (now != null) {
            TextButton(onClick = { draft = now }) { Text("Použiť aktuálny stav (${nowText(now).removePrefix("teraz ")})") }
        }
    }
}

// ------------------------------------------------------------------ riadok na Domove

/** Riadok Scény na Domove: ťuknutím sa scéna spustí, posledné tlačidlo otvorí správu scén. */
@Composable
internal fun ScenesRow(scenes: List<UserScene>, running: String?, onRun: (String) -> Unit, onManage: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            "Scény",
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.padding(top = 10.dp, start = 4.dp, end = 4.dp),
        )
        ChipRow {
            scenes.forEach { s ->
                Surface(
                    onClick = { onRun(s.id) },
                    enabled = running == null,
                    shape = RoundedCornerShape(22.dp),
                    color = if (running == s.id) scheme.primaryContainer else scheme.surfaceContainerLow,
                    border = BorderStroke(1.dp, scheme.surfaceVariant),
                ) {
                    Row(
                        modifier = Modifier.height(44.dp).padding(horizontal = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (running == s.id) CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        else Icon(Sym.playArrow, contentDescription = null, modifier = Modifier.size(20.dp))
                        Text(s.name, style = MaterialTheme.typography.labelLarge, maxLines = 1)
                    }
                }
            }
            Surface(
                onClick = onManage,
                shape = RoundedCornerShape(22.dp),
                color = scheme.surfaceContainerLow,
                border = BorderStroke(1.dp, scheme.surfaceVariant),
            ) {
                Box(modifier = Modifier.height(44.dp).width(44.dp), contentAlignment = Alignment.Center) {
                    Icon(Sym.edit, contentDescription = "Upraviť scény", modifier = Modifier.size(20.dp))
                }
            }
        }
    }
}

private fun Modifier.height(44.dp): Modifier = this.then(Modifier.height(44.dp))
