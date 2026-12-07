@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package sk.domov.ovladanie

import android.os.Build
import android.os.CancellationSignal
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/*
 * Nastavenia › Heslá (1.69.11): vlastný trezor s hlavným heslom. Pravidlá a šifrovanie sú v Vault.kt.
 *
 * Do uloženého stavu (rememberSaveable) ide len to, čo nie je tajné: hľadaný text, ktorý záznam je otvorený, meno, názov, web
 * a voľby generátora. Heslo záznamu, poznámka a hlavné heslá sú len v `remember` – po otočení do pozadia, zmene témy
 * alebo zabití procesu sa nikde neuložia (trezor sa pri odchode do pozadia aj tak zamkne).
 */

private const val SETTINGS = "\u0000settings"
private const val NEW = "\u0000new"

private fun toast(context: android.content.Context, text: String) = Toast.makeText(context, text, Toast.LENGTH_SHORT).show()

@Composable
internal fun VaultScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val tick = VaultRuntime.tick // zmena = prekresliť (zamknutie, odomknutie, uloženie)
    val session = remember { VaultRuntime.session(context) }
    SecureWindow()
    // odchod z obrazovky (aj otočenie témy, ktoré obrazovku vytvorí znova) trezor zamkne
    DisposableEffect(Unit) { onDispose { VaultRuntime.lock() } }
    LaunchedEffect(Unit) {
        while (true) {
            delay(5_000)
            VaultRuntime.lockIfIdle()
        }
    }
    val exists = remember(tick) { session.exists() }
    val unlocked = remember(tick) { session.unlocked }
    // každé ťuknutie na obrazovke odsúva zamknutie po nečinnosti (písanie to robí zvlášť)
    Box(
        Modifier.fillMaxSize().pointerInput(Unit) {
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                VaultRuntime.touch()
            }
        },
    ) {
        when {
            !exists -> VaultSetup(session, onBack)
            !unlocked -> VaultUnlock(session, onBack)
            else -> VaultMain(session, onBack)
        }
    }
}

@Composable
private fun PasswordField(label: String, value: String, onChange: (String) -> Unit, error: Boolean = false, trailing: (@Composable () -> Unit)? = null) {
    DomovTextField(
        value = value,
        onValueChange = { VaultRuntime.touch(); onChange(it) },
        label = { Text(label) },
        singleLine = true,
        isError = error,
        trailingIcon = trailing,
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun ErrorText(text: String?) {
    if (text != null) Text(text, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
}

// ------------------------------------------------------------------ prvé nastavenie

@Composable
private fun VaultSetup(session: VaultSession, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    var pw by remember { mutableStateOf("") }
    var pw2 by remember { mutableStateOf("") }
    var understood by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    SettingsSubPage("Heslá", onBack, subtitle = "Trezor s vlastným hlavným heslom") {
        InfoHint(
            "Heslá sa ukladajú zašifrované hlavným heslom (PBKDF2 + AES-256, rovnako ako záloha). Trezor sa nesynchronizuje s ostatnými telefónmi " +
                "v domácnosti a nikto ho bez hlavného hesla neprečíta. Dostane sa do zálohy .domov, ale tiež len zašifrovaný.",
        )
        DomovCard(padding = 14.dp, spacing = 8.dp) {
            Text("Ak hlavné heslo zabudneš, trezor sa nedá obnoviť – nikto ti ho nevie otvoriť, ani appka.", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.error)
            Text("Hlavné heslo sa nikde neukladá. Odtlačok je len pohodlné odomknutie na tomto telefóne; na inom telefóne (aj po obnove zo zálohy) treba hlavné heslo.", style = MaterialTheme.typography.bodyMedium)
        }
        PasswordField("Hlavné heslo (aspoň ${VaultPolicy.MIN_MASTER} znakov)", pw, { pw = it; error = null })
        PasswordField("Hlavné heslo znova", pw2, { pw2 = it; error = null })
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(checked = understood, onCheckedChange = { understood = it })
            Text("Rozumiem, že pri zabudnutom hesle sa heslá stratia.", style = MaterialTheme.typography.bodyMedium)
        }
        ErrorText(error)
        Button(
            enabled = understood && !busy && pw.isNotEmpty(),
            onClick = {
                val a = pw.toCharArray()
                val b = pw2.toCharArray()
                val msg = VaultPolicy.checkNewMaster(a, b)
                if (msg != null) { error = msg; a.fill('\u0000'); b.fill('\u0000'); return@Button }
                busy = true
                scope.launch {
                    val r = runCatching { withContext(Dispatchers.Default) { session.create(a, VaultRuntime.now()) } }
                    a.fill('\u0000'); b.fill('\u0000')
                    busy = false
                    r.onFailure { error = it.message ?: "Trezor sa nepodarilo vytvoriť." }
                    if (r.isSuccess) { pw = ""; pw2 = "" }
                    VaultRuntime.bump()
                }
            },
            modifier = Modifier.fillMaxWidth(),
        ) { Text(if (busy) "Vytváram…" else "Vytvoriť trezor") }
    }
}

// ------------------------------------------------------------------ odomknutie

@Composable
private fun VaultUnlock(session: VaultSession, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var pw by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var info by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val quick = remember(VaultRuntime.tick) { VaultQuick.available(context) && VaultQuick.enabled(context) }
    val cancel = remember { arrayOfNulls<CancellationSignal>(1) }
    DisposableEffect(Unit) { onDispose { cancel[0]?.cancel() } }

    fun quickOff(message: String) {
        VaultQuick.disable(context)
        info = message
        VaultRuntime.bump()
    }

    fun unlockQuick() {
        val activity = context.findActivity() ?: return
        if (Build.VERSION.SDK_INT < 28) return
        val cipher = try {
            VaultQuick.unwrapCipher(context)
        } catch (e: Exception) {
            quickOff("Odtlačok alebo zámok obrazovky sa zmenil, odomknutie odtlačkom sa vypnulo. Zadaj hlavné heslo a v nastaveniach ho prípadne zapni znova.")
            return
        }
        cancel[0] = VaultQuick.authenticate(
            activity, cipher, "Odomknúť Heslá", "Prilož prst", "Hlavné heslo",
            onOk = { c ->
                scope.launch {
                    try {
                        val key = VaultQuick.unwrap(context, c)
                        try {
                            withContext(Dispatchers.Default) { session.unlockWithKey(key, VaultRuntime.now()) }
                        } finally {
                            key.fill(0)
                        }
                        VaultRuntime.bump()
                    } catch (e: Exception) {
                        quickOff("Odomknutie odtlačkom už k trezoru nepasuje (napr. po obnove zo zálohy alebo zmene hlavného hesla). Zadaj hlavné heslo.")
                    }
                }
            },
            onFail = { m -> if (m != null) error = m },
        )
    }

    // ponuka odtlačku hneď po otvorení (raz)
    LaunchedEffect(quick) { if (quick) unlockQuick() }

    SettingsSubPage("Heslá", onBack, subtitle = "Zamknuté") {
        InfoHint("Trezor je zamknutý. Zamyká sa pri odchode z appky aj po ${VaultTimer.DEFAULT_TIMEOUT_MS / 60_000} minútach nečinnosti.")
        PasswordField("Hlavné heslo", pw, { pw = it; error = null }, error = error != null)
        info?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
        ErrorText(error)
        Button(
            enabled = pw.isNotEmpty() && !busy,
            onClick = {
                val a = pw.toCharArray()
                busy = true
                scope.launch {
                    val r = runCatching { withContext(Dispatchers.Default) { session.unlock(a, VaultRuntime.now()) } }
                    a.fill('\u0000')
                    busy = false
                    r.onFailure { error = if (it is VaultException) it.message else "Trezor sa nepodarilo otvoriť." }
                    if (r.isSuccess) pw = ""
                    VaultRuntime.bump()
                }
            },
            modifier = Modifier.fillMaxWidth(),
        ) { Text(if (busy) "Odomykám…" else "Odomknúť") }
        if (quick) OutlinedButton(onClick = { unlockQuick() }, modifier = Modifier.fillMaxWidth()) { Text("Odomknúť odtlačkom") }
        Text(
            "Hlavné heslo je jediná cesta, ako sa k heslám dostať na inom telefóne alebo keď sa zmení odtlačok. Keď ho zabudneš, trezor sa nedá obnoviť.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

// ------------------------------------------------------------------ odomknutý trezor

@Composable
private fun VaultMain(session: VaultSession, onBack: () -> Unit) {
    var open by rememberSaveable { mutableStateOf("") }
    var query by rememberSaveable { mutableStateOf("") }
    val tick = VaultRuntime.tick
    val entries = remember(tick) { session.entries }
    BackHandler(enabled = open.isNotEmpty()) { open = "" }
    when {
        open == SETTINGS -> VaultSettings(session, onBack = { open = "" })
        open == NEW -> VaultEditor(session, null, onClose = { open = "" })
        open.isNotEmpty() -> {
            val e = entries.firstOrNull { it.id == open }
            if (e == null) open = "" else VaultEditor(session, e, onClose = { open = "" })
        }
        else -> VaultList(session, entries, query, { query = it }, onOpen = { open = it }, onAdd = { open = NEW }, onSettings = { open = SETTINGS }, onBack = onBack)
    }
}

@Composable
private fun VaultList(
    session: VaultSession,
    entries: List<VaultEntry>,
    query: String,
    onQuery: (String) -> Unit,
    onOpen: (String) -> Unit,
    onAdd: () -> Unit,
    onSettings: () -> Unit,
    onBack: () -> Unit,
) {
    val shown = remember(entries, query) { VaultEntries.search(entries, query) }
    SettingsSubPage("Heslá", onBack, subtitle = "Odomknuté · ${entries.size} ${SettingsPage.vaultCount(entries.size)}") {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Button(onClick = onAdd, modifier = Modifier.weight(1f)) { Icon(Sym.add, null); Spacer(Modifier.width(8.dp)); Text("Pridať") }
            OutlinedButton(onClick = { VaultRuntime.lock() }) { Icon(Sym.lock, null); Spacer(Modifier.width(8.dp)); Text("Zamknúť") }
        }
        if (entries.isNotEmpty()) {
            DomovTextField(
                value = query,
                onValueChange = { VaultRuntime.touch(); onQuery(it) },
                placeholder = { Text("Hľadať podľa názvu, mena alebo webu") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (entries.isEmpty()) {
            InfoHint("Zatiaľ tu nie je žiadne heslo. Ťukni na Pridať.")
        } else if (shown.isEmpty()) {
            InfoHint("Nič nenájdené.")
        } else {
            DomovCard(padding = 10.dp, spacing = 0.dp) {
                shown.take(MAX_SHOWN).forEach { e ->
                    SettingRow(
                        Sym.lock, e.name,
                        caption = listOf(e.username, VaultEntries.host(e.web)).filter { it.isNotBlank() }.joinToString(" · ").ifBlank { null },
                        onClick = { onOpen(e.id) },
                    )
                }
            }
            if (shown.size > MAX_SHOWN) InfoHint("Zobrazených $MAX_SHOWN z ${shown.size}. Spresni hľadanie.")
        }
        DomovCard(padding = 10.dp, spacing = 0.dp) {
            SettingRow(Sym.settings, "Nastavenia trezora", caption = "Odtlačok, zmena hlavného hesla, zmazanie", onClick = onSettings)
        }
    }
}

private const val MAX_SHOWN = 200

@Composable
private fun VaultEditor(session: VaultSession, entry: VaultEntry?, onClose: () -> Unit) {
    val context = LocalContext.current
    val key = entry?.id ?: NEW
    // meno, názov, web a voľby generátora prežijú otočenie; heslo a poznámka nie (nikdy sa neukladajú do uloženého stavu)
    var name by rememberSaveable(key) { mutableStateOf(entry?.name ?: "") }
    var username by rememberSaveable(key) { mutableStateOf(entry?.username ?: "") }
    var web by rememberSaveable(key) { mutableStateOf(entry?.web ?: "") }
    var password by remember(key) { mutableStateOf(entry?.password ?: "") }
    var note by remember(key) { mutableStateOf(entry?.note ?: "") }
    var reveal by remember(key) { mutableStateOf(false) }
    var length by rememberSaveable { mutableIntStateOf(PasswordGenerator.DEFAULT_LENGTH) }
    var letters by rememberSaveable { mutableStateOf(true) }
    var digits by rememberSaveable { mutableStateOf(true) }
    var symbols by rememberSaveable { mutableStateOf(true) }
    var confirmDelete by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    fun fail(e: Exception) {
        error = e.message ?: "Nepodarilo sa uložiť."
        VaultRuntime.bump()
    }

    SettingsSubPage(if (entry == null) "Nový záznam" else "Záznam", onClose) {
        DomovTextField(value = name, onValueChange = { VaultRuntime.touch(); name = it; error = null }, label = { Text("Názov") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        DomovTextField(
            value = username, onValueChange = { VaultRuntime.touch(); username = it }, label = { Text("Používateľské meno") }, singleLine = true,
            modifier = Modifier.fillMaxWidth(),
            trailingIcon = { TextButton(enabled = username.isNotEmpty(), onClick = { VaultClip.copyUsername(context, username); toast(context, "Meno skopírované") }) { Text("Kopírovať") } },
        )
        DomovTextField(
            value = password, onValueChange = { VaultRuntime.touch(); password = it }, label = { Text("Heslo") }, singleLine = true,
            visualTransformation = if (reveal) VisualTransformation.None else PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            modifier = Modifier.fillMaxWidth(),
            trailingIcon = { TextButton(onClick = { reveal = !reveal }) { Text(if (reveal) "Skryť" else "Ukázať") } },
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(enabled = password.isNotEmpty(), onClick = {
                VaultClip.copyPassword(context, password)
                toast(context, "Heslo skopírované")
            }) { Text("Kopírovať heslo") }
            OutlinedButton(onClick = {
                password = PasswordGenerator.generate(length, letters, digits, symbols)
                VaultRuntime.touch()
            }) { Text("Vygenerovať") }
        }
        DomovCard(padding = 14.dp, spacing = 6.dp) {
            Text("Generátor hesiel: dĺžka $length", style = MaterialTheme.typography.titleSmall)
            Slider(
                value = length.toFloat(),
                onValueChange = { VaultRuntime.touch(); length = it.roundToInt().coerceIn(PasswordGenerator.MIN_LENGTH, PasswordGenerator.MAX_LENGTH) },
                valueRange = PasswordGenerator.MIN_LENGTH.toFloat()..PasswordGenerator.MAX_LENGTH.toFloat(),
                steps = PasswordGenerator.MAX_LENGTH - PasswordGenerator.MIN_LENGTH - 1,
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = letters, onClick = { letters = !letters }, label = { Text("Písmená") })
                FilterChip(selected = digits, onClick = { digits = !digits }, label = { Text("Čísla") })
                FilterChip(selected = symbols, onClick = { symbols = !symbols }, label = { Text("Symboly") })
            }
            if (!letters && !digits && !symbols) Text("Nič nie je zvolené, použijú sa písmená.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        DomovTextField(value = web, onValueChange = { VaultRuntime.touch(); web = it }, label = { Text("Web") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri), modifier = Modifier.fillMaxWidth())
        DomovTextField(value = note, onValueChange = { VaultRuntime.touch(); note = it }, label = { Text("Poznámka") }, minLines = 3, modifier = Modifier.fillMaxWidth())
        ErrorText(error)
        Button(
            enabled = name.isNotBlank(),
            onClick = {
                try {
                    val e = VaultEntry(entry?.id ?: VaultEntries.newId(), name, username, password, web, note)
                    if (session.save(e, VaultRuntime.now())) { VaultRuntime.bump(); onClose() } else error = "Záznam sa nepodarilo uložiť (prázdny názov alebo plný trezor)."
                } catch (e: Exception) {
                    fail(e)
                }
            },
            modifier = Modifier.fillMaxWidth(),
        ) { Text("Uložiť") }
        if (entry != null) {
            OutlinedButton(onClick = { confirmDelete = true }, modifier = Modifier.fillMaxWidth()) { Icon(Sym.delete, null); Spacer(Modifier.width(8.dp)); Text("Zmazať záznam") }
        }
    }
    if (confirmDelete && entry != null) {
        DomovAlert(
            onDismissRequest = { confirmDelete = false },
            icon = { Icon(Sym.delete, null) },
            title = { Text("Zmazať „${entry.name}“?") },
            text = { Text("Záznam sa z trezora odstráni natrvalo.") },
            danger = true,
            confirmButton = {
                DialogPrimaryButton(onClick = {
                    confirmDelete = false
                    try { session.delete(entry.id, VaultRuntime.now()); VaultRuntime.bump(); onClose() } catch (e: Exception) { fail(e) }
                }) { Text("Zmazať") }
            },
            dismissButton = { DialogTextButton(onClick = { confirmDelete = false }) { Text("Zrušiť") } },
        )
    }
}

@Composable
private fun VaultSettings(session: VaultSession, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val available = remember { VaultQuick.available(context) }
    var quickOn by remember { mutableStateOf(VaultQuick.enabled(context)) }
    var message by remember { mutableStateOf<String?>(null) }
    var changing by remember { mutableStateOf(false) }
    var cur by remember { mutableStateOf("") }
    var new1 by remember { mutableStateOf("") }
    var new2 by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    val cancel = remember { arrayOfNulls<CancellationSignal>(1) }
    DisposableEffect(Unit) { onDispose { cancel[0]?.cancel() } }

    fun enableQuick() {
        val activity = context.findActivity() ?: return
        if (Build.VERSION.SDK_INT < 28) return
        val id = session.id() ?: return
        val key = session.exportKey()
        try {
            val cipher = VaultQuick.wrapCipher()
            cancel[0] = VaultQuick.authenticate(
                activity, cipher, "Zapnúť odomknutie odtlačkom", "Potvrď odtlačkom", "Zrušiť",
                onOk = { c ->
                    try {
                        VaultQuick.store(context, c, key, id)
                        quickOn = true
                        message = "Odomknutie odtlačkom je zapnuté."
                    } catch (e: Exception) {
                        VaultQuick.disable(context)
                        message = "Odtlačok sa nepodarilo zapnúť."
                    } finally {
                        key.fill(0)
                    }
                },
                onFail = { m ->
                    key.fill(0)
                    VaultQuick.disable(context)
                    quickOn = false
                    if (m != null) message = m
                },
            )
        } catch (e: Exception) {
            key.fill(0)
            VaultQuick.disable(context)
            message = "Odtlačok sa nepodarilo zapnúť."
        }
    }

    SettingsSubPage("Nastavenia trezora", onBack) {
        DomovCard(padding = 10.dp, spacing = 0.dp) {
            SettingRow(
                Sym.lock, "Odomknúť odtlačkom",
                caption = if (available) "Kľúč trezora zabalený kľúčom v Android Keystore, viazaný na odtlačok" else "Nedostupné: treba Android 9+ a zaregistrovaný odtlačok",
                enabled = available,
                trailing = {
                    Switch(checked = quickOn, enabled = available, onCheckedChange = { on ->
                        if (on) enableQuick() else { VaultQuick.disable(context); quickOn = false; message = "Odomknutie odtlačkom je vypnuté." }
                    })
                },
            )
        }
        InfoHint("Keď sa zmení odtlačok alebo zámok obrazovky, odomknutie odtlačkom sa samo vypne a ostane hlavné heslo. Kľúč sa nedá preniesť na iný telefón – tam (aj po obnove zo zálohy) vždy treba hlavné heslo.")
        message?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
        DomovCard(padding = 10.dp, spacing = 0.dp) {
            SettingRow(Sym.edit, "Zmeniť hlavné heslo", caption = "Trezor sa znova zašifruje", onClick = { changing = !changing })
        }
        if (changing) {
            PasswordField("Terajšie hlavné heslo", cur, { cur = it; message = null })
            PasswordField("Nové hlavné heslo (aspoň ${VaultPolicy.MIN_MASTER} znakov)", new1, { new1 = it; message = null })
            PasswordField("Nové hlavné heslo znova", new2, { new2 = it; message = null })
            Text("Ak nové heslo zabudneš, trezor sa nedá obnoviť. Odomknutie odtlačkom sa po zmene vypne.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            Button(
                enabled = !busy && cur.isNotEmpty() && new1.isNotEmpty(),
                onClick = {
                    val a = cur.toCharArray(); val b = new1.toCharArray(); val c = new2.toCharArray()
                    val bad = VaultPolicy.checkNewMaster(b, c)
                    if (bad != null) { message = bad; a.fill('\u0000'); b.fill('\u0000'); c.fill('\u0000'); return@Button }
                    busy = true
                    scope.launch {
                        val r = runCatching {
                            withContext(Dispatchers.Default) {
                                if (!session.verify(a)) throw VaultException(VaultException.Kind.WRONG_PASSWORD, "Terajšie hlavné heslo nie je správne.")
                                session.changeMaster(b, VaultRuntime.now())
                            }
                        }
                        a.fill('\u0000'); b.fill('\u0000'); c.fill('\u0000')
                        busy = false
                        if (r.isSuccess) {
                            VaultQuick.disable(context)
                            quickOn = false
                            cur = ""; new1 = ""; new2 = ""
                            changing = false
                            message = "Hlavné heslo je zmenené, trezor je znova zašifrovaný."
                        } else {
                            message = (r.exceptionOrNull() as? VaultException)?.message ?: "Heslo sa nepodarilo zmeniť."
                        }
                        VaultRuntime.bump()
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            ) { Text(if (busy) "Šifrujem…" else "Zmeniť heslo") }
        }
        DomovCard(padding = 10.dp, spacing = 0.dp) {
            SettingRow(Sym.lock, "Zamknúť teraz", onClick = { VaultRuntime.lock() })
            SettingRow(Sym.delete, "Zmazať trezor", caption = "Odstráni všetky heslá z tohto telefónu", onClick = { confirmDelete = true })
        }
        InfoHint("Trezor sa zamkne pri odchode z appky, pri odchode z tejto obrazovky a po ${VaultTimer.DEFAULT_TIMEOUT_MS / 60_000} minútach nečinnosti.")
    }
    if (confirmDelete) {
        DomovAlert(
            onDismissRequest = { confirmDelete = false },
            icon = { Icon(Sym.delete, null) },
            title = { Text("Zmazať trezor?") },
            text = { Text("Všetky heslá sa z tohto telefónu natrvalo zmažú. Ak je trezor aj v zálohe, dá sa obnoviť len z nej a s hlavným heslom.") },
            danger = true,
            confirmButton = {
                DialogPrimaryButton(onClick = {
                    confirmDelete = false
                    runCatching { session.deleteAll() }.onFailure { message = "Trezor sa nepodarilo zmazať." }
                    VaultQuick.disable(context)
                    VaultRuntime.bump()
                }) { Text("Zmazať") }
            },
            dismissButton = { DialogTextButton(onClick = { confirmDelete = false }) { Text("Zrušiť") } },
        )
    }
}
