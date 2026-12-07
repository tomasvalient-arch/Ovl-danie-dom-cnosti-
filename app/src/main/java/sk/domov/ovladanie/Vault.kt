package sk.domov.ovladanie

import org.json.JSONArray
import org.json.JSONObject
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.SecureRandom
import java.text.Normalizer
import java.util.Random
import java.util.UUID
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/*
 * Trezor Heslá (od 1.69.11) – bez Androidu, testuje sa v tools/VaultTest.kt.
 *
 * Trezor je jeden šifrovaný blok („blob“), ktorý sa ukladá ako String (base64) v SharedPreferences `domov_vault` / `blob`.
 * Nie je súčasťou synchronizácie domácnosti (HouseSync pre neho nemá žiadny druh). Do zálohy .domov ide ako
 * nepriehľadný blob (BackupSpec), nikdy sa do JSON zálohy nerozbaľuje.
 *
 * Formát (rovnaká schéma ako BackupCrypto): "DOMOVHES" | verzia (1 B) | KDF (1 B, 1 = PBKDF2-HMAC-SHA256) | iterácie (4 B)
 *   | soľ (16 B) | nonce (12 B) | kontrola hesla (16 B) | AES-256-GCM(gzip(JSON)) s tagom 128 bitov; celá hlavička je AAD.
 * Z hlavného hesla sa odvodí 64 B (BackupCrypto.derive): prvých 32 = kľúč AES, ďalších 32 = kontrola hesla.
 * Rozdiel oproti zálohe: soľ a kľúč sa pri jednom trezore nemenia (kľúč zostáva v pamäti, kým je odomknutý), pri každom
 * uložení sa generuje nový nonce, takže sa nemusí pri každej zmene znova počítať PBKDF2. Zmena hlavného hesla = nová soľ.
 * Hlavné heslo sa nikde neukladá.
 */

class VaultException(val kind: Kind, message: String) : Exception(message) {
    enum class Kind { NOT_VAULT, NEWER, WRONG_PASSWORD, CORRUPTED, CHANGED }
}

/** Kľúč odomknutého trezora (odvodený z hlavného hesla). */
class VaultKey(val salt: ByteArray, val iterations: Int, val check: ByteArray, val key: ByteArray) {
    /** Krátky identifikátor trezora (z soli) – na kontrolu, že uložený trezor je ten istý, čo je odomknutý. */
    val id: String get() = VaultCrypto.hex(salt)

    fun wipe() { key.fill(0) }
}

object VaultCrypto {
    val MAGIC = "DOMOVHES".toByteArray(Charsets.US_ASCII)
    const val VERSION = 1
    const val KDF_PBKDF2 = 1
    private const val SALT = 16
    private const val NONCE = 12
    private const val CHECK = 16
    val HEADER = MAGIC.size + 1 + 1 + 4 + SALT + NONCE + CHECK
    const val MAX_SIZE = 8 * 1024 * 1024
    private val random = SecureRandom()

    fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }

    /** Nový trezor: nová soľ a kľúč z hesla. Pomalé (PBKDF2) – nevolať na hlavnom vlákne. */
    fun newKey(password: CharArray, iterations: Int = BackupCrypto.ITERATIONS): VaultKey {
        require(password.isNotEmpty())
        require(iterations >= BackupCrypto.MIN_ITERATIONS)
        val salt = ByteArray(SALT).also { random.nextBytes(it) }
        val (key, check) = BackupCrypto.derive(password, salt, iterations)
        return VaultKey(salt, iterations, check, key)
    }

    fun looksLikeVault(data: ByteArray): Boolean = data.size >= MAGIC.size && data.copyOf(MAGIC.size).contentEquals(MAGIC)

    /** Zašifruje obsah kľúčom (nový nonce pri každom volaní). */
    fun seal(vk: VaultKey, plain: ByteArray): ByteArray {
        val nonce = ByteArray(NONCE).also { random.nextBytes(it) }
        val header = ByteBuffer.allocate(HEADER).put(MAGIC).put(VERSION.toByte()).put(KDF_PBKDF2.toByte()).putInt(vk.iterations)
            .put(vk.salt).put(nonce).put(vk.check).array()
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(vk.key, "AES"), GCMParameterSpec(128, nonce))
        c.updateAAD(header)
        return header + c.doFinal(BackupCrypto.gzip(plain))
    }

    private class Parsed(val iterations: Int, val salt: ByteArray, val nonce: ByteArray, val check: ByteArray)

    private fun parse(data: ByteArray): Parsed {
        if (!looksLikeVault(data)) throw VaultException(VaultException.Kind.NOT_VAULT, "Toto nie je trezor Heslá.")
        if (data.size > MAX_SIZE || data.size < MAGIC.size + 1) throw corrupted()
        val version = data[MAGIC.size].toInt() and 0xff
        if (version > VERSION) throw VaultException(VaultException.Kind.NEWER, "Trezor je z novšej verzie appky Domov. Najprv si appku aktualizuj.")
        if (version < 1 || data.size < HEADER + 16) throw corrupted()
        val b = ByteBuffer.wrap(data)
        b.position(MAGIC.size + 1)
        val kdf = b.get().toInt() and 0xff
        val iterations = b.int
        if (kdf != KDF_PBKDF2 || iterations !in BackupCrypto.MIN_ITERATIONS..BackupCrypto.MAX_ITERATIONS) throw corrupted()
        val salt = ByteArray(SALT).also { b.get(it) }
        val nonce = ByteArray(NONCE).also { b.get(it) }
        val check = ByteArray(CHECK).also { b.get(it) }
        return Parsed(iterations, salt, nonce, check)
    }

    fun corrupted() = VaultException(VaultException.Kind.CORRUPTED, "Trezor Heslá je poškodený alebo upravený.")

    /** Id trezora (soľ v hlavičke) bez hesla; null, ak to nie je platný blob. */
    fun idOf(data: ByteArray): String? = try { hex(parse(data).salt) } catch (e: VaultException) { null }

    private fun decryptWith(data: ByteArray, p: Parsed, key: ByteArray): ByteArray {
        val plain = try {
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, p.nonce))
            c.updateAAD(data, 0, HEADER)
            c.doFinal(data, HEADER, data.size - HEADER)
        } catch (e: AEADBadTagException) {
            throw corrupted()
        } catch (e: Exception) {
            throw corrupted()
        }
        return try { BackupCrypto.gunzip(plain) } catch (e: Exception) { throw corrupted() }
    }

    /** Otvorí trezor hlavným heslom. Zlé heslo = [VaultException.Kind.WRONG_PASSWORD] (rozlíši sa od poškodeného súboru). */
    fun open(data: ByteArray, password: CharArray): Pair<VaultKey, ByteArray> {
        val p = parse(data)
        val (key, expected) = BackupCrypto.derive(password, p.salt, p.iterations)
        if (!MessageDigest.isEqual(p.check, expected)) {
            key.fill(0)
            throw VaultException(VaultException.Kind.WRONG_PASSWORD, "Nesprávne hlavné heslo.")
        }
        return VaultKey(p.salt, p.iterations, p.check, key) to decryptWith(data, p, key)
    }

    /** Otvorí trezor už odvodeným kľúčom (rýchle odomknutie odtlačkom). Nesedí kľúč = [VaultException.Kind.WRONG_PASSWORD]. */
    fun openWithKey(data: ByteArray, key: ByteArray): Pair<VaultKey, ByteArray> {
        val p = parse(data)
        if (key.size != 32) throw VaultException(VaultException.Kind.WRONG_PASSWORD, "Nesprávny kľúč.")
        val plain = try {
            decryptWith(data, p, key)
        } catch (e: VaultException) {
            throw VaultException(VaultException.Kind.WRONG_PASSWORD, "Uložený kľúč už k trezoru nepasuje.")
        }
        return VaultKey(p.salt, p.iterations, p.check, key.copyOf()) to plain
    }
}

/** Jeden záznam v trezore. */
data class VaultEntry(
    val id: String,
    val name: String,
    val username: String = "",
    val password: String = "",
    val web: String = "",
    val note: String = "",
    val updated: Long = 0L,
)

object VaultEntries {
    const val MAX_ENTRIES = 2000

    fun newId(): String = UUID.randomUUID().toString()

    fun toJson(list: List<VaultEntry>): String {
        val a = JSONArray()
        list.forEach {
            a.put(JSONObject().put("id", it.id).put("n", it.name).put("u", it.username).put("p", it.password).put("w", it.web).put("m", it.note).put("t", it.updated))
        }
        return JSONObject().put("v", 1).put("entries", a).toString()
    }

    /** Poškodený JSON = chyba (trezor sa nesmie potichu vyprázdniť). Neznáme polia sa ignorujú. */
    fun fromJson(raw: String): List<VaultEntry> {
        val a = try {
            JSONObject(raw).getJSONArray("entries")
        } catch (e: Exception) {
            throw VaultCrypto.corrupted()
        }
        val out = ArrayList<VaultEntry>()
        val seen = HashSet<String>()
        for (i in 0 until a.length()) {
            val o = a.optJSONObject(i) ?: continue
            val id = o.optString("id").ifBlank { newId() }
            if (!seen.add(id)) continue
            out += VaultEntry(id, o.optString("n"), o.optString("u"), o.optString("p"), o.optString("w"), o.optString("m"), o.optLong("t"))
        }
        return out
    }

    private fun fold(s: String): String =
        Normalizer.normalize(s.trim().lowercase(), Normalizer.Form.NFD).replace(Regex("\\p{Mn}+"), "").replace(Regex("\\s+"), " ")

    /** Zoradené podľa názvu (bez ohľadu na diakritiku a veľkosť písmen). */
    fun sorted(list: List<VaultEntry>): List<VaultEntry> = list.sortedWith(compareBy({ fold(it.name) }, { it.id }))

    /** Hľadanie v názve, mene, webe (poznámka a heslo sa nehľadajú – heslo nikdy). Prázdny dotaz = všetko. */
    fun search(list: List<VaultEntry>, query: String): List<VaultEntry> {
        val q = fold(query)
        if (q.isEmpty()) return sorted(list)
        val parts = q.split(' ')
        return sorted(list.filter { e ->
            val hay = fold(e.name + " " + e.username + " " + e.web + " " + e.note)
            parts.all { hay.contains(it) }
        })
    }

    /** Pridá alebo nahradí podľa id. Názov nesmie byť prázdny (null = neplatné). */
    fun upsert(list: List<VaultEntry>, e: VaultEntry, now: Long): List<VaultEntry>? {
        if (e.name.isBlank()) return null
        val clean = e.copy(name = e.name.trim(), username = e.username.trim(), web = e.web.trim(), updated = now)
        val i = list.indexOfFirst { it.id == e.id }
        return when {
            i >= 0 -> list.toMutableList().also { it[i] = clean }
            list.size >= MAX_ENTRIES -> null
            else -> list + clean
        }
    }

    fun delete(list: List<VaultEntry>, id: String): List<VaultEntry> = list.filter { it.id != id }

    /** Meno stránky z adresy na zobrazenie (bez schémy a cesty). */
    fun host(web: String): String = web.trim().removePrefix("https://").removePrefix("http://").substringBefore('/').removePrefix("www.")
}

/** Generátor hesiel (SecureRandom). Každá zvolená trieda znakov je v hesle aspoň raz. */
object PasswordGenerator {
    const val MIN_LENGTH = 8
    const val MAX_LENGTH = 64
    const val DEFAULT_LENGTH = 20
    // bez zameniteľných znakov (I l 1 O 0 o) – heslo sa dá aj prepísať ručne
    const val LETTERS = "abcdefghijkmnpqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ"
    const val DIGITS = "23456789"
    const val SYMBOLS = "!@#\$%&*?-_+=.,;:"

    private val secure = SecureRandom()

    fun clampLength(n: Int) = n.coerceIn(MIN_LENGTH, MAX_LENGTH)

    fun generate(length: Int, letters: Boolean, digits: Boolean, symbols: Boolean, random: Random = secure): String {
        val classes = buildList {
            if (letters) add(LETTERS)
            if (digits) add(DIGITS)
            if (symbols) add(SYMBOLS)
        }.ifEmpty { listOf(LETTERS) } // nič nezvolené = písmená
        val n = clampLength(length)
        val all = classes.joinToString("")
        val chars = CharArray(n)
        // z každej triedy aspoň jeden znak, zvyšok z celej množiny; potom zamiešať
        var i = 0
        for (c in classes) chars[i++] = c[random.nextInt(c.length)]
        while (i < n) chars[i++] = all[random.nextInt(all.length)]
        for (k in n - 1 downTo 1) {
            val j = random.nextInt(k + 1)
            val t = chars[k]; chars[k] = chars[j]; chars[j] = t
        }
        return String(chars)
    }
}

/** Pravidlá hlavného hesla. */
object VaultPolicy {
    const val MIN_MASTER = 8

    /** Chyba pre používateľa, alebo null, ak je v poriadku. */
    fun checkNewMaster(password: CharArray, confirm: CharArray): String? = when {
        password.size < MIN_MASTER -> "Hlavné heslo musí mať aspoň $MIN_MASTER znakov."
        !password.contentEquals(confirm) -> "Heslá sa nezhodujú."
        else -> null
    }
}

/** Čas nečinnosti: po [timeoutMs] bez ťuknutia sa trezor zamkne (bez Androidu, čas sa dodáva zvonku). */
class VaultTimer(val timeoutMs: Long = DEFAULT_TIMEOUT_MS) {
    private var last = -1L

    val running: Boolean get() = last >= 0

    fun start(now: Long) { last = now }

    /** Aktivita používateľa (ťuknutie, písanie) odsúva zamknutie. */
    fun touch(now: Long) { if (running) last = now }

    fun stop() { last = -1L }

    /** Uplynul čas nečinnosti? (Zastavený časovač nikdy.) */
    fun expired(now: Long): Boolean = running && now - last >= timeoutMs

    /** Zostáva do zamknutia (ms); null, ak nebeží. */
    fun remaining(now: Long): Long? = if (running) (timeoutMs - (now - last)).coerceAtLeast(0) else null

    companion object {
        const val DEFAULT_TIMEOUT_MS = 3 * 60 * 1000L
    }
}

/** Úložisko blobu trezora (Android: SharedPreferences `domov_vault`; testy: pamäť). */
interface VaultStorage {
    fun read(): String?
    fun write(blob: String)
    fun clear()
}

/**
 * Odomknutý (alebo zamknutý) trezor v pamäti. Kľúč a záznamy sú len tu; [lock] ich vymaže.
 * Každé uloženie overí, že uložený blob je stále ten istý trezor (soľ) – ak ho medzitým nahradila obnova zo zálohy,
 * trezor sa zamkne a uloženie sa nevykoná (nikdy neprepíše obnovený trezor).
 */
class VaultSession(private val storage: VaultStorage, val timer: VaultTimer = VaultTimer()) {
    private var vk: VaultKey? = null
    private var items: List<VaultEntry> = emptyList()

    val unlocked: Boolean get() = vk != null
    val entries: List<VaultEntry> get() = items
    fun exists(): Boolean = !storage.read().isNullOrEmpty()

    private fun decode(s: String): ByteArray = try { java.util.Base64.getDecoder().decode(s) } catch (e: IllegalArgumentException) { throw VaultCrypto.corrupted() }

    private fun persist(key: VaultKey, list: List<VaultEntry>) {
        val blob = VaultCrypto.seal(key, VaultEntries.toJson(list).toByteArray(Charsets.UTF_8))
        storage.write(java.util.Base64.getEncoder().encodeToString(blob))
    }

    /** Overí, že v úložisku je stále trezor, ktorý je odomknutý; inak zamkne a vyhodí [VaultException.Kind.CHANGED]. */
    private fun requireSame(key: VaultKey) {
        val raw = storage.read()
        val id = raw?.let { runCatching { VaultCrypto.idOf(decode(it)) }.getOrNull() }
        if (id != key.id) {
            lock()
            throw VaultException(VaultException.Kind.CHANGED, "Trezor sa medzitým zmenil (napr. obnova zo zálohy). Odomkni ho znova.")
        }
    }

    /** Prvé nastavenie: vytvorí prázdny trezor s hlavným heslom (nesmie už existovať). */
    fun create(password: CharArray, now: Long, iterations: Int = BackupCrypto.ITERATIONS) {
        check(!exists()) { "Trezor už existuje" }
        val key = VaultCrypto.newKey(password, iterations)
        persist(key, emptyList())
        vk = key
        items = emptyList()
        timer.start(now)
    }

    fun unlock(password: CharArray, now: Long) {
        val raw = storage.read() ?: throw VaultException(VaultException.Kind.NOT_VAULT, "Trezor ešte nie je vytvorený.")
        val (key, plain) = VaultCrypto.open(decode(raw), password)
        finishUnlock(key, plain, now)
    }

    /** Odomknutie kľúčom (odtlačok): kľúč odvodený z hlavného hesla a rozbalený z Keystore. */
    fun unlockWithKey(key: ByteArray, now: Long) {
        val raw = storage.read() ?: throw VaultException(VaultException.Kind.NOT_VAULT, "Trezor ešte nie je vytvorený.")
        val (k, plain) = VaultCrypto.openWithKey(decode(raw), key)
        finishUnlock(k, plain, now)
    }

    private fun finishUnlock(key: VaultKey, plain: ByteArray, now: Long) {
        val list = try { VaultEntries.fromJson(plain.toString(Charsets.UTF_8)) } catch (e: VaultException) { key.wipe(); throw e }
        vk?.wipe()
        vk = key
        items = list
        timer.start(now)
    }

    /** Kópia kľúča na zabalenie do Keystore (rýchle odomknutie). Volajúci ju po použití vynuluje. */
    fun exportKey(): ByteArray = (vk ?: throw IllegalStateException("zamknuté")).key.copyOf()

    fun id(): String? = vk?.id

    fun lock() {
        vk?.wipe()
        vk = null
        items = emptyList()
        timer.stop()
    }

    /** Zamkne, ak uplynul čas nečinnosti. Vráti true, ak zamkol. */
    fun lockIfIdle(now: Long): Boolean {
        if (unlocked && timer.expired(now)) { lock(); return true }
        return false
    }

    private fun change(now: Long, f: (List<VaultEntry>) -> List<VaultEntry>?): Boolean {
        val key = vk ?: throw IllegalStateException("zamknuté")
        requireSame(key)
        val next = f(items) ?: return false
        persist(key, next)
        items = next
        timer.touch(now)
        return true
    }

    /** Pridá alebo upraví záznam; false = neplatný (prázdny názov, plno). */
    fun save(e: VaultEntry, now: Long): Boolean = change(now) { VaultEntries.upsert(it, e, now) }

    fun delete(id: String, now: Long): Boolean = change(now) { VaultEntries.delete(it, id) }

    /** Je to správne hlavné heslo tohto (odomknutého) trezora? (Pomalé – PBKDF2.) */
    fun verify(password: CharArray): Boolean {
        val key = vk ?: return false
        val (k, check) = BackupCrypto.derive(password, key.salt, key.iterations)
        k.fill(0)
        return MessageDigest.isEqual(check, key.check)
    }

    /** Zmena hlavného hesla: nová soľ a kľúč, trezor sa znova zašifruje. Po zmene je potrebné znova zapnúť odtlačok. */
    fun changeMaster(newPassword: CharArray, now: Long, iterations: Int = BackupCrypto.ITERATIONS) {
        val old = vk ?: throw IllegalStateException("zamknuté")
        requireSame(old)
        val key = VaultCrypto.newKey(newPassword, iterations)
        persist(key, items)
        old.wipe()
        vk = key
        timer.touch(now)
    }

    /** Zmaže trezor (aj blob v úložisku). */
    fun deleteAll() {
        lock()
        storage.clear()
    }
}
