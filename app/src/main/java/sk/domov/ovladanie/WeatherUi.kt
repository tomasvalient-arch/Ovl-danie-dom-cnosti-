@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)

package sk.domov.ovladanie

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.AssistChip
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.key
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

fun weatherIcon(i: WeatherIcon): ImageVector = when (i) {
    WeatherIcon.CLEAR_DAY -> Sym.sunny
    WeatherIcon.CLEAR_NIGHT -> Sym.clearNight
    WeatherIcon.PARTLY_DAY -> Sym.partlyCloudyDay
    WeatherIcon.PARTLY_NIGHT -> Sym.partlyCloudyNight
    WeatherIcon.CLOUDY, WeatherIcon.UNKNOWN -> Sym.cloud
    WeatherIcon.FOG -> Sym.foggy
    WeatherIcon.DRIZZLE -> Sym.rainyLight
    WeatherIcon.RAIN -> Sym.rainy
    WeatherIcon.HEAVY_RAIN -> Sym.rainyHeavy
    WeatherIcon.FREEZING -> Sym.weatherMix
    WeatherIcon.SNOW -> Sym.weatherSnowy
    WeatherIcon.STORM -> Sym.thunderstorm
}

/** Kompaktná karta počasia na hlavnej obrazovke. Ťuknutie = hodiny, ťuknutie na deň = rozpis toho dňa, podržanie = nastavenie. */
@Composable
fun WeatherCard(weather: WeatherController, onSettings: () -> Unit, moon: MoonInfo? = null) {
    val ui by weather.ui.collectAsState()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // 1.69.3: otvorený rozpis a vybraný deň – len v pamäti (nie rememberSaveable). Po odchode z Domova (iná stránka
    // alebo karta) sa stav zahodí, pri odchode z appky/zhasnutí obrazovky (ON_STOP) a pri návrate (ON_START) sa deň vráti
    // na dnes a po polnoci výber neplatí (WeatherDays.effective) – karta nikdy neostane „o 3 dni dopredu“.
    var card by remember { mutableStateOf(WeatherDays.Card(pick = null, expanded = false)) }
    val expanded = card.expanded
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val obs = LifecycleEventObserver { _, e ->
            if (e == Lifecycle.Event.ON_STOP || e == Lifecycle.Event.ON_START) card = WeatherDays.reset(card)
        }
        lifecycle.addObserver(obs)
        onDispose { lifecycle.removeObserver(obs) }
    }
    // text „aktualizované pred X min“: obnoviť pri návrate do appky a potom raz za minútu, len kým je appka na obrazovke
    val now = rememberNow(60_000)
    var locError by remember { mutableStateOf<String?>(null) }
    var locating by remember { mutableStateOf(false) }
    // 1.69.8: povolenie sa pýta až tu (nie pri štarte appky). Aj po odmietnutí sa poloha odhadne podľa IP adresy.
    val askLocation = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { _ ->
        weather.markAsked()
        locating = true
        scope.launch(LogOnError) { locError = weather.useAuto(); locating = false }
    }
    if (!ui.settings.visible) return
    val muted = MaterialTheme.colorScheme.onSurfaceVariant

    val f = ui.forecast
    if (ui.location == null) {
        DomovCard(padding = 14.dp, spacing = 8.dp) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Sym.partlyCloudyDay, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(28.dp))
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text("Počasie", style = MaterialTheme.typography.titleMedium)
                    Text("Poloha sa zistí automaticky (približne, bez GPS), alebo vyber mesto.", style = MaterialTheme.typography.bodySmall, color = muted)
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {
                    locError = null
                    if (WeatherController.hasLocationPermission(context)) {
                        locating = true
                        scope.launch(LogOnError) { locError = weather.useAuto(); locating = false }
                    } else {
                        askLocation.launch(Manifest.permission.ACCESS_COARSE_LOCATION)
                    }
                }, enabled = !locating && !ui.locating, modifier = Modifier.weight(1f)) { Text(if (locating || ui.locating) "Zisťujem…" else "Zistiť polohu", maxLines = 1) }
                FilledTonalButton(onClick = onSettings, modifier = Modifier.weight(1f)) { Text("Vybrať mesto", maxLines = 1) }
            }
            locError?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
            moon?.let { MoonLine(it, compact = true) }
            TextButton(onClick = { weather.setVisible(false) }) { Text("Skryť počasie") }
        }
        return
    }

    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.surfaceVariant),
        modifier = Modifier.fillMaxWidth().clip(MaterialTheme.shapes.large).combinedClickable(onClick = { card = WeatherDays.toggle(card) }, onLongClick = onSettings),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (f == null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (ui.loading) CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp) else Icon(Sym.cloudOff, null, tint = muted)
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(ui.location?.name ?: "Počasie", style = MaterialTheme.typography.titleSmall)
                        Text(if (ui.loading) "Načítavam počasie…" else ui.error ?: "Počasie zatiaľ nie je načítané.", style = MaterialTheme.typography.bodySmall,
                            color = if (ui.error != null && !ui.loading) MaterialTheme.colorScheme.error else muted)
                    }
                    if (!ui.loading) TextButton(onClick = { weather.refresh(force = true) }) { Text("Skúsiť znova") }
                }
                moon?.let { MoonLine(it, compact = true) }
                return@Column
            }
            val kind = Wmo.of(f.now.code, f.now.isDay)
            val todayDate = WeatherDays.today(f, now)
            val today = f.days.firstOrNull { it.date == todayDate } ?: WeatherPolicy.today(f)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(weatherIcon(kind.icon), contentDescription = kind.text, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(44.dp))
                Spacer(Modifier.width(10.dp))
                Text(WeatherPolicy.temp(f.now.temp), style = MaterialTheme.typography.displaySmall.copy(fontWeight = FontWeight.Medium))
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(kind.text, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (today != null) Text("Max ${WeatherPolicy.temp(today.max)} · Min ${WeatherPolicy.temp(today.min)}", style = MaterialTheme.typography.bodySmall, color = muted)
                }
                Column(horizontalAlignment = Alignment.End) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Sym.locationOn, null, tint = muted, modifier = Modifier.size(14.dp))
                        Text(ui.location?.name ?: "", style = MaterialTheme.typography.labelMedium, color = muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    if (ui.loading) CircularProgressIndicator(modifier = Modifier.padding(top = 4.dp).size(14.dp), strokeWidth = 2.dp)
                }
            }
            val extra = listOfNotNull(
                f.now.feels?.let { "Pocitovo ${WeatherPolicy.temp(it)}" },
                WeatherFmt.windNow(f.now.wind, f.now.windDir),
                today?.precip?.let { "Zrážky $it %" },
            )
            if (extra.isNotEmpty()) Text(extra.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = muted)
            moon?.let { MoonLine(it, compact = true) }

            // pás: dnes + 5 dní; ťuknutie na deň otvorí jeho hodinový rozpis (1.69.3)
            val days = WeatherDays.strip(f, todayDate)
            val dates = days.map { it.date }
            val shown = WeatherDays.effective(card.pick, todayDate, dates)
            if (days.isNotEmpty()) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    days.forEach { d ->
                        val sel = expanded && d.date == shown
                        Column(
                            Modifier.weight(1f).clip(MaterialTheme.shapes.medium)
                                .background(if (sel) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
                                .combinedClickable(onClickLabel = "Rozpis dňa", onLongClick = onSettings) {
                                    card = WeatherDays.tap(card, d.date, todayDate, dates)
                                }
                                .semantics { selected = sel }
                                .padding(vertical = 4.dp),
                            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(WeatherPolicy.dayName(d.date, todayDate), style = MaterialTheme.typography.labelMedium,
                                color = if (sel) MaterialTheme.colorScheme.onSecondaryContainer else muted,
                                fontWeight = if (sel) FontWeight.Bold else null)
                            val k = Wmo.of(d.code)
                            Icon(weatherIcon(k.icon), contentDescription = k.text, tint = MaterialTheme.colorScheme.onSurface, modifier = Modifier.size(22.dp))
                            Text(WeatherPolicy.temp(d.max), style = MaterialTheme.typography.labelLarge)
                            Text(WeatherPolicy.temp(d.min), style = MaterialTheme.typography.labelMedium, color = muted)
                        }
                    }
                }
            }
            if (expanded) {
                HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant)
                val isToday = shown == todayDate
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(WeatherDays.title(shown, todayDate), style = MaterialTheme.typography.titleSmall)
                        val sub = if (isToday) "Najbližších ${WeatherDays.TODAY_HOURS} hodín" else days.firstOrNull { it.date == shown }?.let { WeatherDays.summary(it) }
                        sub?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = muted) }
                    }
                    if (!isToday) AssistChip(onClick = { card = WeatherDays.reset(card) }, label = { Text("Dnes") })
                }
                val hours = WeatherDays.detailHours(f, shown, todayDate, WeatherDays.hourKey(f, now))
                if (hours.isEmpty()) {
                    Text("Pre tento deň nie sú hodinové údaje.", style = MaterialTheme.typography.bodySmall, color = muted)
                } else key(shown) {
                    val hasRain = hours.any { WeatherFmt.mm(it.rain) != null }
                    val hasWind = hours.any { it.wind != null }
                    val hasGust = hours.any { WeatherFmt.gustShort(it.wind, it.gust) != null }
                    // iný deň: celý deň po hodinách, posunuté na 6:00 (noc je naľavo)
                    val list = rememberLazyListState(initialFirstVisibleItemIndex = if (isToday) 0 else minOf(6, hours.lastIndex))
                    LazyRow(state = list, horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
                        items(hours, key = { it.time }) { h ->
                            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(h.time.drop(11).take(5), style = MaterialTheme.typography.labelSmall, color = muted)
                                val k = Wmo.of(h.code, h.isDay)
                                Icon(weatherIcon(k.icon), contentDescription = k.text, modifier = Modifier.size(20.dp))
                                Text(WeatherPolicy.temp(h.temp), style = MaterialTheme.typography.labelLarge)
                                Text(h.precip?.takeIf { it > 0 }?.let { "$it %" } ?: " ", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                                // 1.69.4: zrážky v mm (len > 0), vietor km/h + smer, nárazy len výrazné; prázdne riadky drží výšku stĺpcov rovnakú
                                if (hasRain) Text(WeatherFmt.mm(h.rain) ?: " ", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary, maxLines = 1)
                                if (hasWind) Text(WeatherFmt.windShort(h.wind, h.windDir) ?: " ", style = MaterialTheme.typography.labelSmall, color = muted, maxLines = 1)
                                if (hasGust) Text(WeatherFmt.gustShort(h.wind, h.gust) ?: " ", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.tertiary, maxLines = 1)
                            }
                        }
                    }
                    if (hasWind || hasRain) Text(
                        listOfNotNull("% = pravdepodobnosť zrážok", "mm = zrážky za hodinu".takeIf { hasRain },
                            "vietor v km/h a odkiaľ fúka".takeIf { hasWind }, "n. = nárazy".takeIf { hasGust }).joinToString(" · "),
                        style = MaterialTheme.typography.labelSmall, color = muted,
                    )
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                val stale = WeatherPolicy.isStale(ui.fetchedAt, now)
                Text(
                    WeatherPolicy.ageText(ui.fetchedAt, now) + if (stale) " (staré údaje)" else "",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (stale) MaterialTheme.colorScheme.error else muted,
                    modifier = Modifier.weight(1f),
                )
                Text(if (expanded) "menej" else "po hodinách", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
            }
            ui.error?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error) }
            // 1.69.8: odhad podľa IP adresy môže byť väčšie mesto – jemná ponuka presnejšej polohy (raz, potom už len v nastavení)
            if (ui.mode == WeatherMode.AUTO && ui.fix?.source == FixSource.IP && !ui.asked && !WeatherController.hasLocationPermission(context)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Poloha je odhad podľa IP adresy.", style = MaterialTheme.typography.labelSmall, color = muted, modifier = Modifier.weight(1f))
                    TextButton(onClick = { askLocation.launch(Manifest.permission.ACCESS_COARSE_LOCATION) }) { Text("Presnejšie", style = MaterialTheme.typography.labelMedium) }
                }
            }
            locError?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error) }
        }
    }
}


/** Nastavenie počasia: miesto (automatická približná poloha alebo ručne vybrané mesto), zobrazenie karty. */
@Composable
fun WeatherSettingsScreen(weather: WeatherController, onBack: () -> Unit) {
    val ui by weather.ui.collectAsState()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var query by rememberSaveable { mutableStateOf("") }
    var results by remember { mutableStateOf<List<Place>?>(null) }
    var searching by remember { mutableStateOf(false) }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    var locating by remember { mutableStateOf(false) }

    fun auto() {
        locating = true
        error = null
        scope.launch(LogOnError) { error = weather.useAuto(); locating = false }
    }
    // povolenie na približnú polohu: pýta sa len po ťuknutí na tlačidlo; aj po odmietnutí ostane odhad podľa IP adresy
    val askLocation = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { _ ->
        weather.markAsked()
        auto()
    }
    fun search() {
        if (searching) return
        searching = true
        error = null
        scope.launch(LogOnError) {
            weather.search(query).onSuccess { results = it; if (it.isEmpty()) error = "Mesto „${query.trim()}“ sa nenašlo." }.onFailure { error = it.message; results = null }
            searching = false
        }
    }

    SettingsSubPage("Počasie", onBack, subtitle = "Automatická poloha alebo vybrané mesto") {
            DomovCard {
                SettingRow(
                    icon = Sym.partlyCloudyDay,
                    title = "Zobraziť počasie na hlavnej obrazovke",
                    trailing = { DomovSwitch(checked = ui.settings.visible, onCheckedChange = { weather.setVisible(it) }) },
                )
                Text(
                    "Miesto: " + when {
                        ui.location == null -> "nevybraté"
                        ui.mode == WeatherMode.MANUAL -> ui.location!!.name
                        ui.fix == null && ui.settings.source == WeatherSource.NONE -> "Domov (poloha zo západu slnka v Automatike)"
                        else -> ui.location!!.name
                    },
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text("Teplota v °C, vietor v km/h.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            SectionLabel("Poloha")
            DomovCard {
                val hasPermission = WeatherController.hasLocationPermission(context)
                DialogOption(
                    title = "Automaticky",
                    selected = ui.mode == WeatherMode.AUTO,
                    caption = if (ui.locating || locating) "Zisťujem polohu…" else WeatherAuto.status(ui.mode, ui.fix, hasPermission),
                ) { if (ui.mode != WeatherMode.AUTO && !locating) auto() }
                DialogOption(
                    title = "Vybrané mesto",
                    selected = ui.mode == WeatherMode.MANUAL,
                    caption = if (ui.settings.source == WeatherSource.CITY && ui.settings.name.isNotBlank()) ui.settings.name else "Vyhľadaj mesto nižšie",
                ) { if (ui.mode != WeatherMode.MANUAL && !weather.useManual()) error = "Najprv vyhľadaj mesto nižšie." }
                InfoHint(
                    "Appka zistí len približnú polohu – mesto alebo obec – podľa mobilnej siete a WiFi. GPS sa nepoužíva a poloha " +
                        "sa nesleduje na pozadí; obnovuje sa najviac raz za 45 minút, spolu s počasím. Ak ti Android 12 alebo novší " +
                        "ponúkne „Presná“ a „Približná“, stačí „Približná“. Bez povolenia sa poloha odhadne podľa IP adresy – cez " +
                        "mobilné dáta to môže byť väčšie mesto v okolí; vtedy radšej vyber mesto ručne."
                )
                if (ui.mode == WeatherMode.AUTO) {
                    FilledTonalButton(onClick = {
                        if (hasPermission) auto() else askLocation.launch(Manifest.permission.ACCESS_COARSE_LOCATION)
                    }, enabled = !locating && !ui.locating, modifier = Modifier.fillMaxWidth()) {
                        Icon(Sym.myLocation, null, modifier = Modifier.size(18.dp)); Spacer(Modifier.width(8.dp))
                        Text(if (locating || ui.locating) "Zisťujem polohu…" else if (hasPermission) "Zistiť polohu znova" else "Povoliť približnú polohu")
                    }
                    if (!hasPermission && ui.asked) {
                        Text(
                            "Ak sa okno s povolením neukáže, zapni polohu v telefóne: Nastavenia → Aplikácie → Domov → Povolenia → Poloha → Približná.",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            SectionLabel("Mesto ručne")
            DomovCard {
                DomovTextField(
                    value = query,
                    onValueChange = { query = it },
                    label = { Text("Názov mesta alebo obce") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { search() }),
                    modifier = Modifier.fillMaxWidth(),
                )
                FilledTonalButton(onClick = { search() }, enabled = !searching && query.isNotBlank(), modifier = Modifier.fillMaxWidth()) {
                    Text(if (searching) "Hľadám…" else "Hľadať")
                }
                results?.forEach { p ->
                    Row(
                        Modifier.fillMaxWidth().clickable { weather.setPlace(p); results = null; query = ""; onBack() }.padding(vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Sym.locationOn, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(10.dp))
                        Text(p.label, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
            error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
            InfoHint("Údaje o počasí: Open-Meteo.com (CC BY 4.0), bez registrácie. Obnovujú sa najviac raz za 30 minút; bez internetu sa ukáže posledné uložené počasie. " +
                "Odhad polohy podľa IP adresy: ipwho.is (záložne geojs.io, ipapi.co); názov mesta, ak ho telefón nevie určiť: OpenStreetMap Nominatim (posiela sa len poloha na ~1 km).")
    }
}
