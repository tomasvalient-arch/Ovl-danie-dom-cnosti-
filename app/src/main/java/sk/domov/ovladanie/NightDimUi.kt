@file:OptIn(ExperimentalMaterial3Api::class)

package sk.domov.ovladanie

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

/**
 * Nočný jas (od 1.71.0): pravidlá „od – do svetlo svieti len na X %“. Obrazovky len zbierajú výber; logika je v NightDim.kt,
 * budík a posielanie príkazov v NightDimAndroid.kt, ukladanie vo ViewModeli.
 */

// ------------------------------------------------------------------ zoznam pravidiel

@Composable
internal fun NightDimScreen(vm: HomeViewModel, onBack: () -> Unit, onEdit: (String) -> Unit) {
    val rules by vm.dimRules.collectAsState()
    val devices by vm.devices.collectAsState()
    val dimStates by vm.dimStates.collectAsState()
    LaunchedEffect(Unit) { vm.refreshDimStates() }

    SceneMessages(vm) {
        SettingsSubPage("Nočný jas", onBack, subtitle = "Svetlo v noci len na slabý jas") {
            InfoHint(
                "V nastavenom čase (napr. 23:00 – 6:00) sa vybraté svetlá stlmia na zvolený jas a po skončení sa vrátia na pôvodný jas " +
                    "alebo na hodnotu, ktorú zadáš. Deje sa to samo, bez ťukania, na domácej WiFi. " +
                    "Zapnuté / vypnuté sa nemení: vypnuté svetlo ostane vypnuté a zapne sa až tlmene. " +
                    "Jas sa zmení len na začiatku a na konci, takže ručná zmena jasu počas noci ostane. V noci sa jas nikdy nezvyšuje.",
            )
            if (devices.isEmpty()) {
                NoticeCard("Najprv pridaj zariadenia (Nastavenia › Zariadenia), potom k nim nastavíš nočný jas.", NoticeKind.Info)
            }
            if (rules.isEmpty()) {
                Text(
                    "Zatiaľ nemáš žiadne pravidlo. Napríklad: LED pás na chodbe od 23:00 do 6:00 na 10 %, potom späť na pôvodný jas.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            } else {
                DomovCard(padding = 10.dp, spacing = 0.dp) {
                    rules.forEach { r ->
                        val names = r.targets.mapNotNull { NightDim.deviceOf(it, devices)?.name }.distinct()
                        val title = when {
                            names.isEmpty() -> "Bez svetiel"
                            names.size <= 2 -> names.joinToString(", ")
                            else -> names.take(2).joinToString(", ") + " +${names.size - 2}"
                        }
                        val dimmedNow = r.targets.any { dimStates[NightDim.stateKey(r.id, it)]?.pending == true }
                        val extra = when {
                            !r.enabled -> " · vypnuté"
                            dimmedNow -> " · teraz stlmené"
                            else -> ""
                        }
                        SettingRow(
                            icon = Sym.bedtime,
                            title = title,
                            caption = NightDim.summary(r) + extra,
                            onClick = { onEdit(r.id) },
                            trailing = {
                                DomovSwitch(checked = r.enabled, onCheckedChange = { on -> vm.saveDimRule(r.copy(enabled = on)) })
                            },
                        )
                    }
                }
            }
            FilledTonalButton(
                onClick = {
                    val fresh = DimRule(NightDim.newId())
                    vm.saveDimRule(fresh)
                    // keď je pravidiel príliš veľa, ViewModel napíše správu a pravidlo sa nevytvorí – nikam nepôjdeme
                    if (vm.dimRules.value.any { it.id == fresh.id }) onEdit(fresh.id)
                },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(Sym.add, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Nové pravidlo")
            }
        }
    }
}

// ------------------------------------------------------------------ úprava pravidla

/** Svetlo, ktoré sa dá pridať do pravidla (časť zariadenia s jasom). */
private class DimPick(val key: String, val target: DimTarget, val title: String, val caption: String)

@Composable
internal fun NightDimEditScreen(vm: HomeViewModel, ruleId: String, onBack: () -> Unit) {
    val rules by vm.dimRules.collectAsState()
    val rule = rules.firstOrNull { it.id == ruleId }
    if (rule == null) {
        SettingsSubPage("Nočný jas", onBack) {
            Text("Toto pravidlo sa nenašlo (možno bolo zmazané).", style = MaterialTheme.typography.bodyMedium)
        }
        return
    }
    NightDimEditBody(vm, rule, onBack)
}

@Composable
private fun NightDimEditBody(vm: HomeViewModel, rule: DimRule, onBack: () -> Unit) {
    val devices by vm.devices.collectAsState()
    val states by vm.states.collectAsState()
    val known by vm.known.collectAsState()
    val dimStates by vm.dimStates.collectAsState()
    fun values(d: Device): Map<String, Any> = deviceValues(d, states, known)
    LaunchedEffect(Unit) { vm.refreshDimStates() }

    var pickFrom by remember { mutableStateOf(false) }
    var pickTo by remember { mutableStateOf(false) }
    var picking by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }

    SceneMessages(vm) {
        SettingsSubPage("Nočný jas", onBack, subtitle = NightDim.lightsText(rule.targets.size) + " · " + NightDim.windowText(rule)) {
            CheckRow(
                title = "Zapnuté",
                caption = if (rule.enabled) "Pravidlo platí každú noc" else "Pravidlo nič nerobí; svetlá, ktoré sú teraz stlmené, sa vrátia na pôvodný jas",
                checked = rule.enabled,
                onChange = { on -> vm.saveDimRule(rule.copy(enabled = on)) },
            )

            SectionLabel("Kedy")
            DomovCard(padding = 10.dp, spacing = 0.dp) {
                DialogPickRow(Sym.schedule, "Od", NightDim.clock(rule.fromMin)) { pickFrom = true }
                DialogPickRow(Sym.schedule, "Do", NightDim.clock(rule.toMin)) { pickTo = true }
            }
            val status = NightDim.statusText(rule, java.time.LocalDateTime.now())
            if (status != null) {
                Text(
                    status,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            }
            if (rule.fromMin == rule.toMin) {
                NoticeCard("Začiatok a koniec sú rovnaké – pravidlo sa nikdy nespustí.", NoticeKind.Warning)
            } else if (rule.fromMin > rule.toMin) {
                Text(
                    "Okno ide cez polnoc: od ${NightDim.clock(rule.fromMin)} večer do ${NightDim.clock(rule.toMin)} ráno.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            }

            SectionLabel("Jas")
            LabeledSlider(
                title = "Jas v noci",
                value = rule.percent.toFloat(),
                range = 1f..100f,
                enabled = true,
                valueText = { "${it.roundToInt()} %" },
                onFinished = { vm.saveDimRule(rule.copy(percent = it.roundToInt().coerceIn(1, 100))) },
            )
            Text("Po skončení", style = MaterialTheme.typography.titleSmall)
            Segmented(
                options = listOf<Pair<String, ImageVector?>>("Pôvodný jas" to null, "Pevný jas" to null),
                selected = if (rule.dayPercent == null) 0 else 1,
                onSelect = { i -> vm.saveDimRule(rule.copy(dayPercent = if (i == 0) null else (rule.dayPercent ?: 100))) },
            )
            val day = rule.dayPercent
            if (day != null) {
                LabeledSlider(
                    title = "Jas po skončení",
                    value = day.toFloat(),
                    range = 1f..100f,
                    enabled = true,
                    valueText = { "${it.roundToInt()} %" },
                    onFinished = { vm.saveDimRule(rule.copy(dayPercent = it.roundToInt().coerceIn(1, 100))) },
                )
            } else {
                Text(
                    "Svetlo sa vráti na jas, aký malo pred stlmením.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            }

            SectionLabel("Svetlá")
            if (rule.targets.isEmpty()) {
                Text(
                    "Zatiaľ žiadne. Pridaj svetlo, ktorému sa má v noci znížiť jas (LED pás, lampa, stmievač…).",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            } else {
                DomovCard(padding = 10.dp, spacing = 0.dp) {
                    rule.targets.forEach { t ->
                        val d = NightDim.deviceOf(t, devices)
                        val v = if (d != null) values(d) else emptyMap()
                        val st = dimStates[NightDim.stateKey(rule.id, t)]
                        val title: String
                        val caption: String
                        val icon: ImageVector
                        if (d == null) {
                            title = "Zariadenie sa nenašlo"
                            caption = "Odober ho krížikom"
                            icon = Sym.warning
                        } else {
                            val part = UserScenes.parts(d, v).firstOrNull { it.key == t.part }
                            title = d.name + (part?.name?.takeIf { it.isNotBlank() }?.let { " · $it" } ?: "")
                            val now = if (v.isEmpty()) null else NightDim.currentPercent(d, v, t.part)
                            caption = when {
                                st != null && st.pending -> "teraz stlmené" + (st.saved?.let { " · pôvodne $it %" } ?: "")
                                v.isEmpty() -> "stav zatiaľ neznámy"
                                part != null && !part.canDim -> "toto svetlo nemá jas"
                                now != null -> "jas teraz $now %"
                                else -> "jas sa teraz nedá zistiť (napr. režim scéna)"
                            }
                            icon = kindIcon(d, v, NightDim.isOn(d, v, t.part))
                        }
                        SettingRow(
                            icon = icon,
                            title = title,
                            caption = caption,
                            trailing = {
                                IconButton(onClick = { vm.saveDimRule(NightDim.withoutTarget(rule, t.key)) }) {
                                    Icon(Sym.close, contentDescription = "Odobrať svetlo")
                                }
                            },
                        )
                    }
                }
            }
            FilledTonalButton(onClick = { picking = true }, modifier = Modifier.fillMaxWidth()) {
                Icon(Sym.add, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Pridať svetlo")
            }

            TextButton(onClick = { confirmDelete = true }, modifier = Modifier.fillMaxWidth()) {
                Icon(Sym.delete, contentDescription = null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Zmazať pravidlo", color = MaterialTheme.colorScheme.error)
            }
        }
    }

    if (pickFrom) {
        WheelTimeDialog(
            title = "Nočný jas od",
            initialMinutes = rule.fromMin,
            preview = { m -> "Od ${NightDim.clock(m)}" },
            onConfirm = { m -> pickFrom = false; vm.saveDimRule(rule.copy(fromMin = m)) },
            onDismiss = { pickFrom = false },
        )
    }
    if (pickTo) {
        WheelTimeDialog(
            title = "Nočný jas do",
            initialMinutes = rule.toMin,
            preview = { m -> "Do ${NightDim.clock(m)}" },
            onConfirm = { m -> pickTo = false; vm.saveDimRule(rule.copy(toMin = m)) },
            onDismiss = { pickTo = false },
        )
    }

    if (picking) {
        val entries = dimPicks(rule, devices, ::values)
        DimPickDialog(
            entries = entries,
            onDismiss = { picking = false },
            onAdd = { chosen ->
                picking = false
                var next = rule
                chosen.forEach { e -> next = NightDim.withTarget(next, e.target) }
                if (next !== rule) vm.saveDimRule(next)
            },
        )
    }

    if (confirmDelete) {
        DomovAlert(
            onDismissRequest = { confirmDelete = false },
            icon = { Icon(Sym.delete, null) },
            title = { Text("Zmazať pravidlo?") },
            text = { Text("Pravidlo sa zmaže. Ak sú svetlá práve stlmené, vrátia sa na pôvodný jas.") },
            danger = true,
            confirmButton = {
                DialogPrimaryButton(onClick = { confirmDelete = false; vm.deleteDimRule(rule.id); onBack() }) { Text("Zmazať") }
            },
            dismissButton = { DialogTextButton(onClick = { confirmDelete = false }) { Text("Zrušiť") } },
        )
    }
}

/** Svetlá, ktoré sa dajú pridať: časti zariadení s jasom, ktoré už aspoň raz odpovedali a ešte nie sú v pravidle. */
private fun dimPicks(rule: DimRule, devices: List<Device>, values: (Device) -> Map<String, Any>): List<DimPick> {
    val out = ArrayList<DimPick>()
    for (d in devices) {
        val v = values(d)
        if (v.isEmpty()) continue
        for (p in NightDim.dimmable(d, v)) {
            val t = DimTarget(d.id, d.devId, p.key)
            if (rule.targets.any { it.key == t.key }) continue
            val now = NightDim.currentPercent(d, v, p.key)
            val state = when {
                !NightDim.isOn(d, v, p.key) -> "vypnuté" + (now?.let { " · jas $it %" } ?: "")
                now != null -> "jas teraz $now %"
                else -> "jas sa teraz nedá zistiť"
            }
            out += DimPick(t.key, t, d.name + (p.name.takeIf { it.isNotBlank() }?.let { " · $it" } ?: ""), state)
        }
    }
    return out
}

@Composable
private fun DimPickDialog(entries: List<DimPick>, onDismiss: () -> Unit, onAdd: (List<DimPick>) -> Unit) {
    val picked = remember { mutableStateListOf<String>() }
    DomovDialog(
        onDismiss = onDismiss,
        title = { Text("Pridať svetlo") },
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
                "Nie je čo pridať. Dajú sa pridať svetlá s jasom (aj Zigbee stmievače), ktoré už aspoň raz odpovedali a ešte nie sú v tomto pravidle.",
                style = MaterialTheme.typography.bodyMedium,
            )
        } else {
            entries.forEach { e ->
                CheckRow(
                    title = e.title,
                    caption = e.caption,
                    checked = e.key in picked,
                    onChange = { on -> if (on) picked.add(e.key) else picked.remove(e.key) },
                )
            }
        }
    }
}
