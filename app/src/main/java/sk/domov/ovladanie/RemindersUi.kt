@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)

package sk.domov.ovladanie

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.RadioButton
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.NotificationManagerCompat
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/*
 * Pripomienky (od 1.74.0, sekcie od 1.75.0): Moje úlohy, Zadané pre [člena] (so stavom) a Hotové; prázdne sekcie sa
 * nezobrazia. Tlačidlo Pridať otvorí okno (pre koho, kedy, dôležitosť). Ťuknutím sa moja pripomienka odškrtne,
 * podržaním sa otvorí menu, potiahnutím do strany sa odstráni. Pripomienku zadanú inému odškrtne len on.
 */

/** Karta „Pripomienky“ na Domove (pod Nákupom): súčet a prvé otvorené pripomienky pre tento telefón. */
@Composable
internal fun RemindersRow(items: List<Reminder>, onClick: () -> Unit, onAdd: () -> Unit) {
    val context = LocalContext.current
    val scheme = MaterialTheme.colorScheme
    val self = remember { HouseholdStore.phoneId(context) }
    val now = System.currentTimeMillis()
    // len moje úlohy (nie tie, ktoré som zadal(a) iným) – rovnako ako súčet vpravo, karta Dnes a widget
    val mine = Reminders.myOpen(items, self).take(3)
    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(if (mine.isEmpty()) 26.dp else 24.dp),
        color = scheme.surfaceContainerLow,
        border = BorderStroke(1.dp, scheme.surfaceVariant),
    ) {
        Column {
            Row(
                modifier = Modifier.fillMaxWidth().height(52.dp).padding(start = 16.dp, end = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Sym.notifications, contentDescription = null, tint = scheme.primary, modifier = Modifier.size(22.dp))
                Spacer(Modifier.width(12.dp))
                Text("Pripomienky", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Text(
                    Reminders.homeText(items, self),
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = androidx.compose.ui.text.style.TextAlign.End,
                    modifier = Modifier.weight(1f).padding(start = 12.dp, end = 4.dp),
                )
                Surface(
                    onClick = onAdd,
                    shape = RoundedCornerShape(16.dp),
                    color = scheme.surfaceContainerHigh,
                    border = BorderStroke(1.dp, scheme.surfaceVariant),
                    modifier = Modifier.size(32.dp),
                ) {
                    Icon(Sym.add, contentDescription = "Pridať pripomienku", modifier = Modifier.padding(7.dp).size(18.dp))
                }
                Icon(Sym.chevronRight, contentDescription = null, tint = scheme.outline, modifier = Modifier.padding(start = 4.dp).size(20.dp))
            }
            mine.forEach { r ->
                HorizontalDivider(color = scheme.surfaceVariant)
                ReminderShortLine(r, now)
            }
        }
    }
}

/** Krátky riadok pripomienky (karta Domov, karta Dnes): bodka dôležitosti, text a termín vpravo. */
@Composable
internal fun ReminderShortLine(r: Reminder, now: Long) {
    val scheme = MaterialTheme.colorScheme
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp).padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(8.dp).clip(CircleShape).background(if (r.important) scheme.primary else scheme.outlineVariant))
        Spacer(Modifier.width(12.dp))
        Text(
            r.text,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Reminders.whenText(r, now)?.let { w ->
            Text(
                w,
                style = MaterialTheme.typography.bodySmall,
                color = if (Reminders.overdue(r, now)) scheme.error else scheme.onSurfaceVariant,
                maxLines = 1,
                modifier = Modifier.padding(start = 8.dp),
            )
        }
    }
}

@Composable
internal fun RemindersScreen(onBack: () -> Unit, startAdd: Boolean = false) {
    val context = LocalContext.current
    val scheme = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val self = remember { HouseholdStore.phoneId(context) }
    val people = remember { Calendar.people(self, HouseholdStore.name(context), HouseholdStore.members(context)) }
    var items by remember { mutableStateOf(RemindersStore.items(context)) }
    var adding by rememberSaveable { mutableStateOf(startAdd) }
    var editing by rememberSaveable(stateSaver = Saveables.reminder) { mutableStateOf<Reminder?>(null) }
    var menuFor by remember { mutableStateOf<Reminder?>(null) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }

    LaunchedEffect(Unit) {
        // prechod z 1.74.0 aj tu (keby appka bola otvorená priamo na tejto obrazovke)
        runCatching { RemindersStore.migrate(context) }
        items = RemindersStore.items(context)
        while (true) { delay(60_000); now = System.currentTimeMillis() }
    }

    DisposableEffect(Unit) {
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> items = RemindersStore.items(context) }
        RemindersStore.listen(context, listener)
        RemindersNotify.screenOpen = true
        RemindersNotify.markSeen(context)
        onDispose {
            RemindersStore.unlisten(context, listener)
            RemindersNotify.screenOpen = false
        }
    }

    // malý banner o zmene od druhého telefónu, kým je obrazovka otvorená
    var banner by remember { mutableStateOf<List<RemindChange>>(emptyList()) }
    var lastBanner by remember { mutableStateOf<List<RemindChange>>(emptyList()) }
    var bannerTick by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        RemindersNotify.liveChanges.collect { fresh ->
            banner = Reminders.accumulate(banner, fresh)
            if (banner.isNotEmpty()) lastBanner = banner
            bannerTick++
        }
    }
    LaunchedEffect(bannerTick) {
        if (banner.isNotEmpty()) {
            delay(4500)
            banner = emptyList()
        }
    }
    val hot = remember(banner) { banner.map { it.id }.toSet() }

    fun askPermission() {
        if (Build.VERSION.SDK_INT >= 33 && !NotificationManagerCompat.from(context).areNotificationsEnabled()) {
            permission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    fun delete(r: Reminder) {
        items = RemindersStore.remove(context, r)
        scope.launch {
            snackbar.currentSnackbarData?.dismiss()
            val res = snackbar.showSnackbar("Odstránené: ${r.text}", actionLabel = "Späť", duration = SnackbarDuration.Short)
            if (res == SnackbarResult.ActionPerformed) items = RemindersStore.restore(context, r)
        }
    }

    fun toggle(r: Reminder) {
        if (!Reminders.canTick(r, self)) {
            menuFor = r
            return
        }
        items = RemindersStore.toggle(context, r.id)
    }

    val sections = Reminders.sections(items, self)
    val shown = sections.all
    val doneIds = shown.filter { it.done }.map { it.id }.toSet()

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("Pripomienky", style = MaterialTheme.typography.titleLarge)
                        Text(Reminders.subtitle(shown), style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Sym.arrowBack, contentDescription = "Späť") } },
                actions = {
                    if (doneIds.isNotEmpty()) {
                        TextButton(onClick = { items = RemindersStore.clearDone(context, doneIds) }) {
                            Text("Vymazať hotové", fontWeight = FontWeight.SemiBold)
                        }
                    }
                },
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = { adding = true },
                icon = { Icon(Sym.add, contentDescription = null) },
                text = { Text("Pridať", fontWeight = FontWeight.SemiBold) },
                containerColor = scheme.primaryContainer,
                contentColor = scheme.onPrimaryContainer,
            )
        },
        snackbarHost = {
            SnackbarHost(snackbar) { data ->
                Snackbar(
                    snackbarData = data,
                    shape = RoundedCornerShape(16.dp),
                    containerColor = scheme.surfaceContainerHighest,
                    contentColor = scheme.onSurface,
                    actionColor = scheme.primary,
                )
            }
        },
    ) { padding ->
        Box(Modifier.fillMaxSize()) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .consumeWindowInsets(padding)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                SyncStatusRow()
                if (sections.isEmpty) {
                    Text(
                        "Nič na pripomenutie. Ťukni na Pridať a vyber, pre koho to je: pre teba (len v tvojom telefóne), " +
                            "pre člena domácnosti, alebo ${Reminders.everyoneLabel(people).lowercase()}.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = scheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp),
                    )
                } else {
                    if (sections.mine.isNotEmpty()) {
                        RemindSectionLabel("Moje úlohy", sections.mine.size, "mám urobiť ja")
                        ReminderCard(sections.mine, self, people, now, hot, assigned = false, onToggle = { toggle(it) }, onMenu = { menuFor = it }, onDelete = { delete(it) })
                    }
                    sections.assigned.forEach { (ids, list) ->
                        val waiting = list.count { !it.done }
                        RemindSectionLabel(
                            Reminders.assignedTitle(ids, people),
                            list.size,
                            if (waiting > 0) "$waiting nesplnené" else "všetko splnené",
                        )
                        ReminderCard(list, self, people, now, hot, assigned = true, onToggle = { toggle(it) }, onMenu = { menuFor = it }, onDelete = { delete(it) })
                    }
                    if (sections.done.isNotEmpty()) {
                        RemindSectionLabel("Hotové", null, null, muted = true)
                        ReminderCard(sections.done, self, people, now, hot, assigned = false, onToggle = { toggle(it) }, onMenu = { menuFor = it }, onDelete = { delete(it) })
                    }
                    Text(
                        "Ťuknutím pripomienku splníš, podržaním ju upravíš, potiahnutím do strany odstrániš. " +
                            "Pripomienku pre iného odškrtne ten, pre koho je – ty vidíš, či je splnená.",
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.outline,
                        modifier = Modifier.padding(horizontal = 4.dp),
                    )
                }
                // miesto pod tlačidlom Pridať
                Spacer(Modifier.height(88.dp))
            }
            AnimatedVisibility(
                visible = banner.isNotEmpty(),
                modifier = Modifier.align(Alignment.TopCenter).padding(padding).padding(horizontal = 12.dp, vertical = 8.dp),
                enter = fadeIn() + slideInVertically { -it / 2 },
                exit = fadeOut() + slideOutVertically { -it / 2 },
            ) {
                RemindChangeBanner(lastBanner)
            }
        }
    }

    if (adding) {
        ReminderDialog(
            initial = null,
            people = people,
            onDismiss = { adding = false },
            onSave = { r ->
                items = RemindersStore.add(context, r)
                RemindersStore.setLastFor(context, Reminders.targetOf(r, self))
                adding = false
                askPermission()
            },
        )
    }
    editing?.let { r ->
        ReminderDialog(
            initial = r,
            people = people,
            onDismiss = { editing = null },
            onSave = { next ->
                items = RemindersStore.edit(context, next)
                editing = null
                askPermission()
            },
        )
    }
    menuFor?.let { r ->
        ModalBottomSheet(
            onDismissRequest = { menuFor = null },
            containerColor = scheme.surfaceContainerHigh,
            shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        ) {
            Text(r.text, style = MaterialTheme.typography.labelLarge, color = scheme.onSurfaceVariant, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp))
            if (!Reminders.canTick(r, self)) {
                Text(
                    Reminders.assignedStatus(r, now).replaceFirstChar { it.uppercase() } + " · odškrtne ten, pre koho je",
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 24.dp).padding(bottom = 6.dp),
                )
            }
            RemindMenuRow(Sym.edit, "Upraviť") { menuFor = null; editing = r }
            if (Reminders.canDelete(r, self)) {
                RemindMenuRow(Sym.delete, "Odstrániť", danger = true) { menuFor = null; delete(r) }
            } else {
                Text(
                    "Pripomienku, ktorú ti zadal(a) ${r.byName.trim().ifBlank { "iný člen" }}, neodstrániš – keď je hotová, odškrtni ju.",
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
                )
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

/** Nadpis sekcie: „MOJE ÚLOHY · 3“ a vpravo krátke vysvetlenie. */
@Composable
private fun RemindSectionLabel(title: String, count: Int?, hint: String?, muted: Boolean = false) {
    val scheme = MaterialTheme.colorScheme
    Row(
        modifier = Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, top = 6.dp),
        verticalAlignment = Alignment.Bottom,
    ) {
        // nadpis má prednosť; krátke vysvetlenie vpravo dostane len zvyšné miesto
        Row(Modifier.weight(1f), verticalAlignment = Alignment.Bottom) {
            Text(
                title.uppercase(),
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = if (muted) scheme.onSurfaceVariant else scheme.primary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            if (count != null) {
                Text(" · $count", style = MaterialTheme.typography.labelMedium, color = scheme.onSurfaceVariant, maxLines = 1)
            }
        }
        if (hint != null) {
            Spacer(Modifier.width(8.dp))
            Text(hint, style = MaterialTheme.typography.labelSmall, color = scheme.onSurfaceVariant, maxLines = 1)
        }
    }
}

@Composable
private fun RemindMenuRow(icon: ImageVector, label: String, danger: Boolean = false, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(onClick = onClick).padding(horizontal = 24.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(icon, contentDescription = null, tint = if (danger) scheme.error else scheme.onSurface)
        Text(label, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium, color = if (danger) scheme.error else scheme.onSurface)
    }
}

@Composable
private fun ReminderCard(
    rows: List<Reminder>,
    self: String,
    people: List<Calendar.HousePerson>,
    now: Long,
    hot: Set<String>,
    assigned: Boolean,
    onToggle: (Reminder) -> Unit,
    onMenu: (Reminder) -> Unit,
    onDelete: (Reminder) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = scheme.surfaceContainerLow,
        border = BorderStroke(1.dp, scheme.surfaceVariant),
    ) {
        Column {
            rows.forEachIndexed { index, r ->
                key(r.id) {
                    if (index > 0) HorizontalDivider(color = scheme.surfaceVariant)
                    RemindSwipeToDelete(enabled = Reminders.canDelete(r, self), onDelete = { onDelete(r) }) {
                        ReminderItemRow(r, self, people, now, hot = r.id in hot, assigned = assigned, onToggle = { onToggle(r) }, onMenu = { onMenu(r) })
                    }
                }
            }
        }
    }
}

@Composable
private fun RemindSwipeToDelete(enabled: Boolean = true, onDelete: () -> Unit, content: @Composable () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    var gone by remember { mutableStateOf(false) }
    val state = rememberSwipeToDismissBoxState(
        confirmValueChange = { value ->
            if (value != SwipeToDismissBoxValue.Settled) {
                if (!gone) {
                    gone = true
                    onDelete()
                }
                true
            } else {
                false
            }
        },
        positionalThreshold = { total -> total * 0.4f },
    )
    SwipeToDismissBox(
        state = state,
        enableDismissFromStartToEnd = enabled,
        enableDismissFromEndToStart = enabled,
        backgroundContent = {
            val active = state.targetValue != SwipeToDismissBoxValue.Settled
            val bg by animateColorAsState(if (active) scheme.errorContainer else scheme.surfaceContainerHigh, label = "remindSwipe")
            val toStart = state.dismissDirection == SwipeToDismissBoxValue.EndToStart
            Box(
                modifier = Modifier.fillMaxSize().background(bg).padding(horizontal = 22.dp),
                contentAlignment = if (toStart) Alignment.CenterEnd else Alignment.CenterStart,
            ) {
                Icon(Sym.delete, contentDescription = null, tint = if (active) scheme.onErrorContainer else scheme.onSurfaceVariant)
            }
        },
    ) {
        Box(Modifier.background(scheme.surfaceContainerLow)) { content() }
    }
}

/**
 * Riadok pripomienky: krúžok, text, pod ním od koho / pre koho a čip termínu; vpravo písmeno autora (súkromná: zámok).
 * [assigned] = sekcia „Zadané pre …“: namiesto krúžku stav (odškrtne ho ten, pre koho je), ťuk otvorí menu.
 */
@Composable
private fun ReminderItemRow(
    r: Reminder,
    self: String,
    people: List<Calendar.HousePerson>,
    now: Long,
    hot: Boolean,
    assigned: Boolean,
    onToggle: () -> Unit,
    onMenu: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val tint by animateColorAsState(scheme.primary.copy(alpha = if (hot) 0.2f else 0f), label = "remindHot")
    val tickable = !assigned && Reminders.canTick(r, self)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .background(tint)
            .combinedClickable(
                role = if (tickable) Role.Checkbox else Role.Button,
                onClickLabel = if (!tickable) "Možnosti" else if (r.done) "Vrátiť medzi otvorené" else "Označiť ako hotové",
                onLongClickLabel = "Upraviť",
                onLongClick = onMenu,
                onClick = if (tickable) onToggle else onMenu,
            )
            .semantics { stateDescription = if (r.done) "Hotové" else if (assigned) "Ešte nesplnené" else "Otvorené" }
            .padding(horizontal = 18.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(26.dp)
                .clip(CircleShape)
                .then(
                    when {
                        r.done -> Modifier.background(if (assigned) Domov.colors.goodContainer else scheme.primaryContainer)
                        assigned -> Modifier.border(2.dp, scheme.outlineVariant, CircleShape)
                        else -> Modifier.border(2.dp, scheme.onSurfaceVariant, CircleShape)
                    },
                ),
            contentAlignment = Alignment.Center,
        ) {
            when {
                r.done -> Icon(Sym.check, contentDescription = null, tint = if (assigned) Domov.colors.good else scheme.onPrimaryContainer, modifier = Modifier.size(16.dp))
                assigned -> Icon(Sym.schedule, contentDescription = null, tint = scheme.onSurfaceVariant, modifier = Modifier.size(15.dp))
            }
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                r.text,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                fontSize = 17.sp,
                fontWeight = FontWeight.Medium,
                color = if (r.done) scheme.onSurfaceVariant else scheme.onSurface,
                textDecoration = if (r.done && !assigned) TextDecoration.LineThrough else TextDecoration.None,
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                if (r.important && !r.done) {
                    Box(Modifier.align(Alignment.CenterVertically).size(7.dp).clip(CircleShape).background(scheme.primary))
                }
                val meta = if (assigned) Reminders.assignedStatus(r, now) else Reminders.metaText(r, self, people)
                if (meta.isNotEmpty()) {
                    Text(
                        meta,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (assigned && r.done) Domov.colors.good else scheme.onSurfaceVariant,
                        modifier = Modifier.align(Alignment.CenterVertically),
                    )
                }
                if (!r.done) Reminders.whenText(r, now)?.let { w -> RemindChip(r, w, now) }
                if (!assigned && r.done && r.doneByName.isNotBlank() && r.doneById != self) {
                    Text("splnil(a) ${r.doneByName}", style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant, modifier = Modifier.align(Alignment.CenterVertically))
                }
            }
        }
        if (!r.mine) {
            val letter = r.byName.trim().firstOrNull()?.uppercase()
            if (letter != null) {
                val pal = listOf(Color(0xFF5C4033), Color(0xFF3A4A6B), Color(0xFF3D4F3A))
                val col = pal[(r.byId.ifBlank { r.byName }.hashCode() and 0x7fffffff) % pal.size]
                Spacer(Modifier.width(10.dp))
                Surface(shape = CircleShape, color = col, modifier = Modifier.size(22.dp)) {
                    Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                        Text(letter, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        } else {
            Spacer(Modifier.width(10.dp))
            Icon(Sym.lock, contentDescription = "Súkromné", tint = scheme.outline, modifier = Modifier.size(16.dp))
        }
    }
}

/** Malý čip termínu: jantárový pri čase (červený po termíne), zelený pri „keď niekto príde domov“. */
@Composable
private fun RemindChip(r: Reminder, text: String, now: Long) {
    val scheme = MaterialTheme.colorScheme
    val home = r.whenKind == RemindWhen.HOME
    val late = Reminders.overdue(r, now)
    val bg = when {
        home -> Domov.colors.goodContainer
        late -> scheme.errorContainer
        else -> scheme.secondaryContainer
    }
    val fg = when {
        home -> Domov.colors.good
        late -> scheme.onErrorContainer
        else -> scheme.primary
    }
    Surface(shape = RoundedCornerShape(9.dp), color = bg) {
        Row(modifier = Modifier.height(18.dp).padding(horizontal = 7.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Icon(if (home) Sym.homeFill else Sym.schedule, contentDescription = null, tint = fg, modifier = Modifier.size(11.dp))
            Text(text, fontSize = 11.sp, fontWeight = FontWeight.Medium, color = fg, maxLines = 1)
        }
    }
}

@Composable
private fun RemindChangeBanner(changes: List<RemindChange>) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = scheme.surfaceContainerHighest,
        border = BorderStroke(1.dp, scheme.primary.copy(alpha = 0.55f)),
        shadowElevation = 6.dp,
    ) {
        Row(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(Sym.notifications, contentDescription = null, tint = scheme.primary, modifier = Modifier.size(22.dp))
            Column(Modifier.weight(1f)) {
                Text(Reminders.notifyTitle(changes), style = MaterialTheme.typography.labelMedium, color = scheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(Reminders.notifySummary(changes), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, color = scheme.onSurface, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun RemindPill(label: String, on: Boolean, icon: ImageVector? = null, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(16.dp),
        color = if (on) scheme.primaryContainer else scheme.surfaceContainerLow,
        border = BorderStroke(1.dp, if (on) scheme.primaryContainer else scheme.surfaceVariant),
    ) {
        Row(modifier = Modifier.height(32.dp).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            if (icon != null) Icon(icon, null, tint = if (on) scheme.onPrimaryContainer else scheme.onSurface, modifier = Modifier.size(14.dp))
            Text(label, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, color = if (on) scheme.onPrimaryContainer else scheme.onSurface)
        }
    }
}

@Composable
private fun RemindGroupLabel(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelMedium,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 12.dp, bottom = 6.dp),
    )
}

/** Jedna voľba „Pre koho“: ikona v krúžku, nadpis, krátke vysvetlenie a prepínač vpravo. */
@Composable
private fun RemindForOption(icon: ImageVector, title: String, caption: String, on: Boolean, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().semantics { stateDescription = if (on) "Vybrané" else "Nevybrané" },
        shape = RoundedCornerShape(16.dp),
        color = if (on) scheme.primary.copy(alpha = 0.10f) else scheme.surfaceContainerLow,
        border = BorderStroke(1.dp, if (on) scheme.primary else scheme.surfaceVariant),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Surface(shape = CircleShape, color = if (on) scheme.primaryContainer else scheme.surfaceContainerHighest, modifier = Modifier.size(34.dp)) {
                Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                    Icon(icon, contentDescription = null, tint = if (on) scheme.onPrimaryContainer else scheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
                }
            }
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = scheme.onSurface)
                Text(caption, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
            }
            RadioButton(selected = on, onClick = onClick)
        }
    }
}

/** Predvolený termín novej pripomienky: najbližšia celá hodina (po 21:00 zajtra o 9:00). */
private fun defaultDue(now: LocalDateTime = LocalDateTime.now()): LocalDateTime {
    val next = now.withMinute(0).withSecond(0).withNano(0).plusHours(1)
    return if (next.hour >= 22 || next.toLocalDate() != now.toLocalDate()) now.toLocalDate().plusDays(1).atTime(9, 0) else next
}

/**
 * Okno „Nová pripomienka“ / „Upraviť pripomienku“ (od 1.75.0): text, pre koho (Pre mňa / Pre [člena] / Pre oboch –
 * pod sebou s krátkym vysvetlením), kedy (deň a čas na bubnoch), dôležitosť. Pre koho mení len autor.
 */
@Composable
private fun ReminderDialog(
    initial: Reminder?,
    people: List<Calendar.HousePerson>,
    onDismiss: () -> Unit,
    onSave: (Reminder) -> Unit,
) {
    val context = LocalContext.current
    val zone = ZoneId.systemDefault()
    val self = people.firstOrNull { it.self }?.id ?: HouseholdStore.phoneId(context)
    val others = people.filter { !it.self }
    var text by rememberSaveable(initial?.id) { mutableStateOf(initial?.text.orEmpty()) }
    // „m“ = pre mňa, „*“ = pre oboch / všetkých, inak id člena; nová pripomienka začne naposledy zvolenou voľbou
    var target by rememberSaveable(initial?.id) {
        mutableStateOf(
            if (initial != null) Reminders.targetOf(initial, self)
            else RemindersStore.lastFor(context).let { last ->
                if (last == Reminders.FOR_ME || last == Reminders.FOR_ALL || others.any { it.id == last }) last else Reminders.FOR_ME
            },
        )
    }
    var whenKind by rememberSaveable(initial?.id) { mutableStateOf((initial?.whenKind ?: RemindWhen.NONE).code) }
    val startDue = remember(initial?.id) {
        initial?.dueAt?.takeIf { it > 0 }?.let { Instant.ofEpochMilli(it).atZone(zone).toLocalDateTime() } ?: defaultDue()
    }
    var dueDay by rememberSaveable(initial?.id) { mutableStateOf(startDue.toLocalDate().toEpochDay()) }
    var dueMin by rememberSaveable(initial?.id) { mutableIntStateOf(startDue.hour * 60 + startDue.minute) }
    var important by rememberSaveable(initial?.id) { mutableStateOf(initial?.important ?: false) }
    var pickDate by remember { mutableStateOf(false) }
    var pickTime by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { if (initial == null) runCatching { focus.requestFocus() } }

    val kind = RemindWhen.from(whenKind)
    val dueAt = LocalDate.ofEpochDay(dueDay).atTime(dueMin / 60, dueMin % 60).atZone(zone).toInstant().toEpochMilli()
    val ok = Reminders.clean(text).isNotEmpty()
    val canChangeFor = initial == null || Reminders.canChangeFor(initial, self)
    // člen z pôvodnej pripomienky, ktorý už nie je v zozname, ostane ako „Člen N“
    val shownOthers = Calendar.peopleWithAudience(people, if (target == Reminders.FOR_ME || target == Reminders.FOR_ALL) emptySet() else setOf(target))
        .filter { !it.self }
    val everyone = Reminders.everyoneLabel(people)

    fun save() {
        if (!ok) return
        val now = System.currentTimeMillis()
        val base = if (initial == null) {
            Reminders.newReminder(text, now, self, HouseholdStore.name(context), whenKind = kind, dueAt = dueAt, important = important)
        } else {
            initial.copy(text = text, whenKind = kind, dueAt = if (kind == RemindWhen.TIME) dueAt else 0L, important = important)
        }
        onSave(if (canChangeFor) Reminders.withTarget(base, target) else base)
    }

    DomovDialog(
        onDismiss = onDismiss,
        title = { Text(if (initial == null) "Nová pripomienka" else "Upraviť pripomienku") },
        icon = { Icon(Sym.notifications, null) },
        confirmButton = { DialogPrimaryButton(onClick = { save() }, enabled = ok) { Text(if (initial == null) "Pridať" else "Uložiť") } },
        dismissButton = { DialogTextButton(onClick = onDismiss) { Text("Zrušiť") } },
    ) {
        DomovTextField(
            value = text,
            onValueChange = { text = it.take(Reminders.MAX_TEXT) },
            modifier = Modifier.fillMaxWidth().focusRequester(focus),
            label = { Text("Čo nezabudnúť") },
            maxLines = 3,
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { save() }),
        )
        RemindGroupLabel("Pre koho")
        if (canChangeFor) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                RemindForOption(Sym.lock, "Pre mňa", "Súkromné – len v tvojom telefóne", target == Reminders.FOR_ME) { target = Reminders.FOR_ME }
                shownOthers.forEach { p ->
                    RemindForOption(
                        Sym.person,
                        "Pre " + Reminders.accusative(p.name),
                        "${p.name.trim()} dostane upozornenie a odškrtne to – ty vidíš, či je splnené",
                        target == p.id,
                    ) { target = p.id }
                }
                RemindForOption(
                    Sym.groups,
                    everyone,
                    if (others.size == 1) "Vidíte to obaja, upozornenie príde obom, odškrtne ktokoľvek"
                    else "Vidia to všetci, upozornenie príde všetkým, odškrtne ktokoľvek",
                    target == Reminders.FOR_ALL,
                ) { target = Reminders.FOR_ALL }
            }
            if (others.isEmpty()) {
                Text(
                    "V domácnosti zatiaľ nie je iný telefón. Keď sa pridá, ponúkne sa aj „Pre [meno]“.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
        } else {
            // pripomienku od iného člena: pre koho mení len ten, kto ju zadal
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.surfaceVariant),
            ) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp)) {
                    Text(
                        Reminders.metaText(initial, self, people).replaceFirstChar { it.uppercase() },
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        "Pre koho mení len ten, kto pripomienku zadal.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        RemindGroupLabel("Kedy")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            RemindPill(RemindWhen.NONE.title, kind == RemindWhen.NONE) { whenKind = RemindWhen.NONE.code }
            RemindPill(RemindWhen.TIME.title, kind == RemindWhen.TIME, Sym.schedule) { whenKind = RemindWhen.TIME.code }
            RemindPill(RemindWhen.HOME.title, kind == RemindWhen.HOME, Sym.homeFill) { whenKind = RemindWhen.HOME.code }
        }
        if (kind == RemindWhen.TIME) {
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                RemindPill(Events.dateText(LocalDate.ofEpochDay(dueDay), weekday = true), false, Sym.calendarToday) { pickDate = true }
                RemindPill(clockMinutes(dueMin), false, Sym.schedule) { pickTime = true }
            }
            if (dueAt < System.currentTimeMillis()) {
                Text("Tento čas už prešiel – upozornenie nepríde.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 6.dp))
            }
        }
        if (kind == RemindWhen.HOME) {
            Text(
                when (target) {
                    Reminders.FOR_ME -> "Upozorní ťa, keď domov príde ktokoľvek z domácnosti (aj ty)."
                    Reminders.FOR_ALL -> "Upozorní " + (if (others.size == 1) "oboch" else "všetkých") + ", keď domov príde ktokoľvek z domácnosti."
                    else -> "Upozorní " + Reminders.accusative(shownOthers.firstOrNull { it.id == target }?.name ?: "člena") + ", keď domov príde ktokoľvek z domácnosti."
                } + " Potrebuje zapnutú automatiku Príchod a odchod.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 6.dp),
            )
        }
        RemindGroupLabel("Dôležitosť")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            RemindPill("Bežná", !important) { important = false }
            RemindPill("Dôležitá", important) { important = true }
        }
    }

    if (pickDate) {
        WheelDateDialog(
            title = "Deň",
            withYear = true,
            initial = LocalDate.ofEpochDay(dueDay),
            yearRange = LocalDate.now().year..(LocalDate.now().year + 5),
            minDate = LocalDate.now(),
            maxDate = null,
            preview = { Events.dateText(it, weekday = true, year = true) },
            hint = null,
            onConfirm = { dueDay = it.toEpochDay(); pickDate = false },
            onDismiss = { pickDate = false },
        )
    }
    if (pickTime) {
        WheelTimeDialog(
            title = "Čas",
            initialMinutes = dueMin,
            preview = { clockMinutes(it) },
            onConfirm = { dueMin = it; pickTime = false },
            onDismiss = { pickTime = false },
        )
    }
}
