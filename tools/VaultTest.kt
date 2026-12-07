import org.json.JSONObject
import sk.domov.ovladanie.*
import java.io.File
import java.nio.file.Files
import java.util.Base64
import java.util.Random

// Trezor Heslá (1.69.11, od 1.69.12 bez automatického mazania schránky): šifrovanie, zlé heslo, záznamy, generátor, časovač, zamykanie, záloha (zahrnutie, zlúčenie, staré verzie).

fun check(name: String, cond: Boolean) {
    println((if (cond) "OK   " else "FAIL ") + name)
    if (!cond) throw RuntimeException("FAIL: $name")
}

inline fun <reified T : Throwable> fails(block: () -> Unit): T? = try { block(); null } catch (e: Throwable) { e as? T ?: throw e }

fun kind(block: () -> Unit): VaultException.Kind? = try { block(); null } catch (e: VaultException) { e.kind }

class MemStorage : VaultStorage {
    var blob: String? = null
    var writes = 0
    override fun read() = blob
    override fun write(blob: String) { this.blob = blob; writes++ }
    override fun clear() { blob = null }
}

class VMemSink : PrefsSink {
    val files = HashMap<String, MutableMap<String, Any>>()
    override fun read(file: String): Map<String, Any> = files[file]?.toMap() ?: emptyMap()
    override fun write(file: String, values: Map<String, Any>) {
        val m = files.getOrPut(file) { HashMap() }
        m.keys.filter { BackupSpec.included(file, it) && it !in values }.forEach { m.remove(it) }
        m.putAll(values)
    }
    override fun discard(file: String) {
        val m = files[file] ?: return
        m.keys.filter { BackupSpec.included(file, it) }.forEach { m.remove(it) }
        if (m.isEmpty()) files.remove(file)
    }
    override fun readSecrets(): Pair<JSONObject?, JSONObject?> = null to null
    override fun writeSecrets(cloud: JSONObject?, evohome: JSONObject?) {}
}

object XorSealer : Sealer {
    override fun seal(data: ByteArray) = data.map { (it.toInt() xor 0x5a).toByte() }.toByteArray()
    override fun open(data: ByteArray) = seal(data)
}

const val IT = BackupCrypto.MIN_ITERATIONS // v testoch stačí minimum (PBKDF2 je pomalé)

fun entry(name: String, user: String = "", pw: String = "", web: String = "", note: String = "") = VaultEntry(VaultEntries.newId(), name, user, pw, web, note)

fun main() {
    // ---------------------------------------------------------------- šifrovanie
    val master = "Hlavné-heslo-123".toCharArray()
    val vk = VaultCrypto.newKey(master, IT)
    val plain = VaultEntries.toJson(listOf(entry("Banka", "tomas", "tajne-heslo-xyz", "https://banka.sk"))).toByteArray()
    val blob = VaultCrypto.seal(vk, plain)
    check("blob má magic DOMOVHES", VaultCrypto.looksLikeVault(blob) && String(blob.copyOf(8)) == "DOMOVHES")
    check("hlavička: verzia 1, KDF PBKDF2, iterácie", blob[8].toInt() == 1 && blob[9].toInt() == 1 && java.nio.ByteBuffer.wrap(blob, 10, 4).int == IT)
    check("hlavička je rovnako dlhá ako pri zálohe", VaultCrypto.HEADER == BackupCrypto.HEADER)
    check("v blobe nie je čitateľný text hesla ani názvu", String(blob, Charsets.ISO_8859_1).let { !it.contains("tajne-heslo-xyz") && !it.contains("Banka") && !it.contains("banka.sk") })
    val (vk2, opened) = VaultCrypto.open(blob, master)
    check("správne heslo otvorí a vráti obsah", opened.contentEquals(plain) && vk2.id == vk.id)
    check("zlé heslo = WRONG_PASSWORD", kind { VaultCrypto.open(blob, "Iné-heslo-123".toCharArray()) } == VaultException.Kind.WRONG_PASSWORD)
    check("prázdne heslo = WRONG_PASSWORD", kind { VaultCrypto.open(blob, "x".toCharArray()) } == VaultException.Kind.WRONG_PASSWORD)
    check("rozlišuje veľkosť písmen", kind { VaultCrypto.open(blob, "hlavné-heslo-123".toCharArray()) } == VaultException.Kind.WRONG_PASSWORD)
    check("heslo s diakritikou a emoji funguje", "Žluťoučký🔑kůň#1".toCharArray().let { pw ->
        val k = VaultCrypto.newKey(pw, IT); VaultCrypto.open(VaultCrypto.seal(k, plain), pw).second.contentEquals(plain)
    })
    val b2 = VaultCrypto.seal(vk, plain)
    check("každé uloženie má nový nonce (rovnaký obsah = iný blob)", !b2.contentEquals(blob) && VaultCrypto.open(b2, master).second.contentEquals(plain))
    check("nonce sa mení, soľ ostáva", !b2.copyOfRange(30, 42).contentEquals(blob.copyOfRange(30, 42)) && b2.copyOfRange(14, 30).contentEquals(blob.copyOfRange(14, 30)))
    val flip = blob.copyOf().also { it[it.size - 3] = (it[it.size - 3].toInt() xor 1).toByte() }
    check("zmenený šifrový text = CORRUPTED", kind { VaultCrypto.open(flip, master) } == VaultException.Kind.CORRUPTED)
    val flipHeader = blob.copyOf().also { it[32] = (it[32].toInt() xor 1).toByte() } // nonce v hlavičke (AAD aj GCM)
    check("zmenená hlavička = CORRUPTED", kind { VaultCrypto.open(flipHeader, master) } == VaultException.Kind.CORRUPTED)
    val badIter = blob.copyOf().also { it[13] = 1 } // iterácie mimo rozsahu
    check("iterácie mimo rozsahu = CORRUPTED", kind { VaultCrypto.open(badIter, master) } == VaultException.Kind.CORRUPTED)
    check("orezaný blob = CORRUPTED", kind { VaultCrypto.open(blob.copyOf(blob.size - 20).copyOf(VaultCrypto.HEADER + 5), master) } == VaultException.Kind.CORRUPTED)
    check("cudzí súbor = NOT_VAULT", kind { VaultCrypto.open("DOMOVZAL-niečo-iné-dlhé-dlhé-dlhé-dlhé-dlhé-dlhé-dlhé".toByteArray(), master) } == VaultException.Kind.NOT_VAULT)
    check("novšia verzia formátu = NEWER", kind { VaultCrypto.open(blob.copyOf().also { it[8] = 2 }, master) } == VaultException.Kind.NEWER)
    check("zálohový súbor sa nezamení za trezor", !VaultCrypto.looksLikeVault(BackupCrypto.encrypt("x".toByteArray(), master, IT)))
    check("trezor sa nezamení za zálohu", !BackupCrypto.looksLikeBackup(blob))
    check("idOf blobu = soľ", VaultCrypto.idOf(blob) == vk.id && VaultCrypto.idOf("zle".toByteArray()) == null)
    check("iterácie pod minimom sa odmietnu", fails<IllegalArgumentException> { VaultCrypto.newKey(master, 1000) } != null)
    check("predvolené iterácie = ako záloha (310 000)", BackupCrypto.ITERATIONS == 310_000)
    val (_, viaKey) = VaultCrypto.openWithKey(blob, vk.key)
    check("otvorenie odvodeným kľúčom (odtlačok) funguje", viaKey.contentEquals(plain))
    check("zlý kľúč = WRONG_PASSWORD", kind { VaultCrypto.openWithKey(blob, ByteArray(32) { 7 }) } == VaultException.Kind.WRONG_PASSWORD)
    check("kľúč inej dĺžky = WRONG_PASSWORD", kind { VaultCrypto.openWithKey(blob, ByteArray(16)) } == VaultException.Kind.WRONG_PASSWORD)
    check("kľúč iného trezora nepasuje", kind { VaultCrypto.openWithKey(blob, VaultCrypto.newKey(master, IT).key) } == VaultException.Kind.WRONG_PASSWORD)

    // ---------------------------------------------------------------- záznamy (CRUD, hľadanie, JSON)
    var list = emptyList<VaultEntry>()
    val gmail = VaultEntry("1", "Gmail", "tomas@gmail.com", "pw-gmail", "https://www.gmail.com/inbox", "pracovný účet")
    list = VaultEntries.upsert(list, gmail, 100)!!
    check("pridanie záznamu", list.size == 1 && list[0].updated == 100L)
    list = VaultEntries.upsert(list, VaultEntry("2", "  Šetrovňa  ", " jozo ", "pw2", " sporitelna.sk "), 200)!!
    check("názov a meno sa orežú", list.last().name == "Šetrovňa" && list.last().username == "jozo" && list.last().web == "sporitelna.sk")
    list = VaultEntries.upsert(list, gmail.copy(password = "nové"), 300)!!
    check("úprava podľa id nepridá nový", list.size == 2 && list.first { it.id == "1" }.password == "nové" && list.first { it.id == "1" }.updated == 300L)
    check("prázdny názov sa nepridá", VaultEntries.upsert(list, entry("   "), 1) == null)
    check("zmazanie záznamu", VaultEntries.delete(list, "1").map { it.id } == listOf("2") && VaultEntries.delete(list, "x").size == 2)
    check("hľadanie bez diakritiky a veľkosti písmen", VaultEntries.search(list, "SETROVNA").map { it.id } == listOf("2"))
    check("hľadanie podľa mena a webu", VaultEntries.search(list, "gmail.com").map { it.id } == listOf("1") && VaultEntries.search(list, "jozo").map { it.id } == listOf("2"))
    check("hľadanie viac slov (všetky musia sedieť)", VaultEntries.search(list, "gmail pracovny").size == 1 && VaultEntries.search(list, "gmail jozo").isEmpty())
    check("heslo sa nehľadá", VaultEntries.search(list, "pw2").isEmpty() && VaultEntries.search(list, "nové").isEmpty())
    check("prázdny dotaz = všetko zoradené podľa názvu", VaultEntries.search(list, " ").map { it.name } == listOf("Gmail", "Šetrovňa"))
    check("zoradenie ignoruje diakritiku", VaultEntries.sorted(listOf(entry("Zeta"), entry("Ábel"), entry("beta"))).map { it.name } == listOf("Ábel", "beta", "Zeta"))
    check("host z adresy", VaultEntries.host("https://www.gmail.com/inbox") == "gmail.com" && VaultEntries.host("sporitelna.sk") == "sporitelna.sk")
    val round = VaultEntries.fromJson(VaultEntries.toJson(list))
    check("JSON tam a späť", round == list)
    check("neznáme polia a duplicitné id sa ignorujú", VaultEntries.fromJson("""{"v":1,"entries":[{"id":"a","n":"A","future":1},{"id":"a","n":"B"}],"extra":true}""").let { it.size == 1 && it[0].name == "A" })
    check("poškodený JSON = CORRUPTED (trezor sa nevyprázdni potichu)", kind { VaultEntries.fromJson("nie json") } == VaultException.Kind.CORRUPTED && kind { VaultEntries.fromJson("{}") } == VaultException.Kind.CORRUPTED)
    val many = (1..VaultEntries.MAX_ENTRIES).map { VaultEntry("id$it", "n$it") }
    check("limit záznamov", VaultEntries.upsert(many, entry("navyše"), 1) == null && VaultEntries.upsert(many, many[0].copy(name = "zmena"), 1) != null)

    // ---------------------------------------------------------------- generátor hesiel
    val rnd = Random(42)
    fun gen(len: Int, l: Boolean, d: Boolean, s: Boolean) = PasswordGenerator.generate(len, l, d, s, rnd)
    check("dĺžka sa dodrží", (PasswordGenerator.MIN_LENGTH..PasswordGenerator.MAX_LENGTH).all { gen(it, true, true, true).length == it })
    check("dĺžka sa obmedzí na 8..64", gen(1, true, true, true).length == 8 && gen(500, true, true, true).length == 64 && gen(-5, true, false, false).length == 8)
    check("len písmená", (1..200).all { gen(20, true, false, false).all { c -> c in PasswordGenerator.LETTERS } })
    check("len čísla", (1..200).all { gen(20, false, true, false).all { c -> c in PasswordGenerator.DIGITS } })
    check("len symboly", (1..200).all { gen(20, false, false, true).all { c -> c in PasswordGenerator.SYMBOLS } })
    check("písmená + čísla: nič iné", (1..200).all { gen(16, true, true, false).all { c -> c in PasswordGenerator.LETTERS + PasswordGenerator.DIGITS } })
    check("každá zvolená trieda je aspoň raz (aj pri minimálnej dĺžke)", (1..500).all {
        val p = gen(8, true, true, true)
        p.any { c -> c in PasswordGenerator.LETTERS } && p.any { c -> c in PasswordGenerator.DIGITS } && p.any { c -> c in PasswordGenerator.SYMBOLS }
    })
    check("nič nezvolené = písmená", gen(20, false, false, false).all { c -> c in PasswordGenerator.LETTERS })
    check("bez zameniteľných znakov", (1..200).all { gen(32, true, true, true).none { c -> c in "Il1O0o" } })
    check("rovnaký seed = rovnaké heslo, iný seed = iné", PasswordGenerator.generate(24, true, true, true, Random(1)) == PasswordGenerator.generate(24, true, true, true, Random(1)) &&
        PasswordGenerator.generate(24, true, true, true, Random(1)) != PasswordGenerator.generate(24, true, true, true, Random(2)))
    check("SecureRandom: dve heslá sa líšia", PasswordGenerator.generate(24, true, true, true) != PasswordGenerator.generate(24, true, true, true))
    check("symboly nepadajú len na začiatok (zamiešané)", (1..200).any { gen(20, true, true, true).last() in PasswordGenerator.SYMBOLS })

    // ---------------------------------------------------------------- časovač nečinnosti
    val t = VaultTimer()
    check("predvolený čas nečinnosti je 3 minúty", VaultTimer.DEFAULT_TIMEOUT_MS == 180_000L && t.timeoutMs == 180_000L)
    check("zastavený časovač nikdy nevyprší", !t.running && !t.expired(1_000_000_000L) && t.remaining(0) == null)
    t.start(1000)
    check("po štarte beží, nevypršal", t.running && !t.expired(1000) && !t.expired(1000 + 179_999))
    check("vyprší presne po čase", t.expired(1000 + 180_000) && t.expired(1000 + 999_999))
    t.touch(100_000)
    check("aktivita odsunie zamknutie", !t.expired(100_000 + 179_999) && t.expired(100_000 + 180_000) && t.remaining(100_000 + 60_000) == 120_000L)
    t.stop(); t.touch(5)
    check("po zastavení touch časovač nespustí", !t.running && !t.expired(10_000_000))
    check("vlastný čas", VaultTimer(1000).let { it.start(0); !it.expired(999) && it.expired(1000) })

    // ---------------------------------------------------------------- relácia (odomknutie, zamknutie, uloženie)
    val store = MemStorage()
    val s = VaultSession(store)
    check("na začiatku trezor neexistuje a je zamknutý", !s.exists() && !s.unlocked)
    check("odomknúť neexistujúci trezor = chyba", kind { s.unlock(master, 0) } == VaultException.Kind.NOT_VAULT)
    s.create(master, 1000, IT)
    check("vytvorenie: existuje, odomknutý, prázdny, uložený blob je platný", s.exists() && s.unlocked && s.entries.isEmpty() && store.blob != null && VaultCrypto.idOf(Base64.getDecoder().decode(store.blob!!)) == s.id())
    check("hlavné heslo sa nikde neukladá (v úložisku ani vo forme textu)", store.blob!!.let { b -> !b.contains("Hlavné") && !String(Base64.getDecoder().decode(b), Charsets.ISO_8859_1).contains("Hlavné") })
    check("druhé vytvorenie nad existujúcim zlyhá", fails<IllegalStateException> { s.create(master, 0, IT) } != null)
    val w0 = store.writes
    check("uloženie záznamu", s.save(gmail, 2000) && s.entries.size == 1 && store.writes == w0 + 1)
    check("neplatný záznam sa neuloží ani nezapíše", !s.save(entry(" "), 2100) && store.writes == w0 + 1)
    s.save(VaultEntry("2", "Banka", "u", "p", "banka.sk", "poznámka"), 2200)
    check("zmazanie záznamu sa zapíše", s.delete("1", 2300) && s.entries.map { it.id } == listOf("2"))
    s.lock()
    check("zamknutie: kľúč a záznamy preč", !s.unlocked && s.entries.isEmpty() && s.id() == null && !s.timer.running)
    check("exportKey na zamknutom trezore zlyhá", fails<IllegalStateException> { s.exportKey() } != null)
    check("save na zamknutom trezore zlyhá", fails<IllegalStateException> { s.save(gmail, 3000) } != null)
    check("zlé heslo neodomkne", kind { s.unlock("zle-zle-zle".toCharArray(), 3000) } == VaultException.Kind.WRONG_PASSWORD && !s.unlocked)
    val other = VaultSession(store) // „druhý štart appky“: nové objekty, rovnaké úložisko
    other.unlock(master, 4000)
    check("po novom štarte sa záznamy načítajú (aj poznámka a web)", other.entries.size == 1 && other.entries[0].let { it.name == "Banka" && it.note == "poznámka" && it.web == "banka.sk" && it.password == "p" })
    check("odomknutie spustí časovač", other.timer.running)
    check("nečinnosť: pred časom nezamkne", !other.lockIfIdle(4000 + 179_999) && other.unlocked)
    check("nečinnosť: po čase zamkne", other.lockIfIdle(4000 + 180_000) && !other.unlocked && other.entries.isEmpty())
    check("lockIfIdle na zamknutom nič nerobí", !other.lockIfIdle(Long.MAX_VALUE / 2))
    other.unlock(master, 10_000)
    check("uloženie odsunie zamknutie", other.save(entry("Nový"), 10_000 + 100_000) && !other.lockIfIdle(10_000 + 100_000 + 179_999))
    // odtlačok: kľúč sa exportuje a otvára trezor bez hesla
    val exported = other.exportKey()
    other.lock()
    other.unlockWithKey(exported, 20_000)
    check("odomknutie kľúčom (odtlačok) načíta záznamy", other.unlocked && other.entries.size == 2)
    check("zlý kľúč neodomkne", kind { other.lock(); other.unlockWithKey(ByteArray(32), 0) } == VaultException.Kind.WRONG_PASSWORD && !other.unlocked)
    // zmena hlavného hesla
    other.unlock(master, 30_000)
    val idBefore = other.id()
    check("verify: správne a zlé heslo", other.verify(master) && !other.verify("zle-zle-zle".toCharArray()))
    val newMaster = "Nové-hlavné-456".toCharArray()
    other.changeMaster(newMaster, 31_000, IT)
    check("zmena hesla: nová soľ, záznamy ostali", other.id() != idBefore && other.entries.size == 2 && other.unlocked)
    other.lock()
    check("staré heslo už nefunguje", kind { other.unlock(master, 0) } == VaultException.Kind.WRONG_PASSWORD)
    other.unlock(newMaster, 32_000)
    check("nové heslo otvorí, záznamy sú nezmenené", other.entries.map { it.name }.sorted() == listOf("Banka", "Nový"))
    check("starý exportovaný kľúč po zmene hesla nepasuje", kind { other.lock(); other.unlockWithKey(exported, 0) } == VaultException.Kind.WRONG_PASSWORD)
    // trezor nahradený zvonku (obnova zo zálohy) – uloženie ho neprepíše
    other.unlock(newMaster, 40_000)
    val replBlob = MemStorage().let { f -> VaultSession(f).create("Cudzie-heslo-789".toCharArray(), 0, IT); f.blob!! }
    store.blob = replBlob
    check("uloženie po nahradení trezora = CHANGED, zamkne a neprepíše", kind { other.save(entry("Zle"), 41_000) } == VaultException.Kind.CHANGED && !other.unlocked && store.blob == replBlob)
    check("po nahradení trezora ho staré heslo už neotvorí", kind { other.unlock(newMaster, 0) } == VaultException.Kind.WRONG_PASSWORD)
    // zmazanie trezora
    val s3 = VaultSession(MemStorage()).also { it.create(master, 0, IT); it.save(entry("A"), 1) }
    s3.deleteAll()
    check("zmazanie trezora: nič nezostane", !s3.exists() && !s3.unlocked && s3.entries.isEmpty())
    check("poškodený blob v úložisku = CORRUPTED, nie pád", MemStorage().also { it.blob = "!!!nie-base64!!!" }.let { VaultSession(it) }.let { kind { it.unlock(master, 0) } } == VaultException.Kind.CORRUPTED)
    check("pravidlá hlavného hesla", VaultPolicy.checkNewMaster("krátke".toCharArray(), "krátke".toCharArray()) != null &&
        VaultPolicy.checkNewMaster("dostatocne-dlhe".toCharArray(), "ine-ine-ine-ine".toCharArray()) != null &&
        VaultPolicy.checkNewMaster("dostatocne-dlhe".toCharArray(), "dostatocne-dlhe".toCharArray()) == null)

    // ---------------------------------------------------------------- záloha
    check("BackupSpec: súbor domov_vault, len kľúč blob", "domov_vault" in BackupSpec.files && BackupSpec.included("domov_vault", "blob") && !BackupSpec.included("domov_vault", "quick") && !BackupSpec.included("domov_vault", "iné"))
    check("lokálne rýchle odomknutie (domov_vault_local) nie je v zálohe", "domov_vault_local" !in BackupSpec.files)
    val dir = Files.createTempDirectory("vault-test").toFile()
    fun phoneWithVault(pw: String, name: String): Pair<VMemSink, String> {
        val st = MemStorage()
        val ses = VaultSession(st)
        ses.create(pw.toCharArray(), 0, IT)
        ses.save(VaultEntry("v1", name, "user", "tajné-$name", "web.sk", "poznámka-$name"), 1)
        val sink = VMemSink()
        sink.files["domov_vault"] = hashMapOf("blob" to st.blob!!)
        sink.files["domov_ui"] = hashMapOf("theme" to "dark")
        return sink to st.blob!!
    }
    val (phoneA, blobA) = phoneWithVault("Master-A-111", "A")
    val applierA = BackupApplier(File(dir, "a"), phoneA, XorSealer)
    val snap = applierA.snapshot(includeSecrets = false)
    check("záloha obsahuje blob trezora aj bez prihlasovacích údajov", snap.prefs["domov_vault"]?.get("blob") == blobA && !snap.secretsIncluded)
    val json = snap.toJson().toString()
    check("JSON zálohy obsahuje len šifrovaný blob (nie heslá ani poznámky)", json.contains(blobA) && !json.contains("tajné-A") && !json.contains("poznámka-A") && !json.contains("web.sk"))
    check("zálohu s trezorom sa dá zašifrovať a otvoriť zálohovým heslom", BackupPayload.open(BackupPayload.seal(snap, "Zalohove-heslo-1".toCharArray(), IT), "Zalohove-heslo-1".toCharArray()).prefs["domov_vault"]?.get("blob") == blobA)
    val file = BackupPayload.seal(snap, "Zalohove-heslo-1".toCharArray(), IT)
    check("záloha s trezorom: súbor zálohy vo vnútri nemá čitateľný text hesla", !String(file, Charsets.ISO_8859_1).contains("tajné-A"))
    check("zhrnutie zálohy ohlási trezor", Backup.summary(snap).vault && Backup.summary(snap).lines().any { it.startsWith("Heslá: trezor v zálohe") })
    check("zhrnutie bez trezora nehlási nič", !Backup.summary(BackupPayload(emptyMap())).vault && Backup.summary(BackupPayload(emptyMap())).lines().none { it.startsWith("Heslá") })

    // obnova na inom telefóne (nahradiť): trezor sa otvorí hlavným heslom, nie zálohovým
    val phoneB = VMemSink().also { it.files["domov_ui"] = hashMapOf("theme" to "light") }
    BackupApplier(File(dir, "b"), phoneB, XorSealer).restore(BackupPayload.open(file, "Zalohove-heslo-1".toCharArray()), RestoreMode.REPLACE)
    check("obnova: blob je na novom telefóne", phoneB.files["domov_vault"]?.get("blob") == blobA)
    val stB = MemStorage().also { it.blob = phoneB.files["domov_vault"]!!["blob"] as String }
    check("na novom telefóne treba hlavné heslo (zálohové nestačí)", kind { VaultSession(stB).unlock("Zalohove-heslo-1".toCharArray(), 0) } == VaultException.Kind.WRONG_PASSWORD)
    val sB = VaultSession(stB).also { it.unlock("Master-A-111".toCharArray(), 0) }
    check("hlavné heslo otvorí obnovený trezor so všetkými údajmi", sB.entries.single().let { it.password == "tajné-A" && it.note == "poznámka-A" && it.web == "web.sk" })

    // stará záloha (bez trezora) nesmie trezor v telefóne zmazať ani pri „Nahradiť“
    val oldBackup = BackupPayload(mapOf("domov_ui" to mapOf("theme" to "dark")))
    val (phoneC, blobC) = phoneWithVault("Master-C-333", "C")
    BackupApplier(File(dir, "c"), phoneC, XorSealer).restore(oldBackup, RestoreMode.REPLACE)
    check("nahradiť starou zálohou bez trezora: trezor ostane", phoneC.files["domov_vault"]?.get("blob") == blobC)
    val (phoneC2, _) = phoneWithVault("Master-C-333", "C")
    BackupApplier(File(dir, "c2"), phoneC2, XorSealer).restore(oldBackup, RestoreMode.MERGE)
    check("zlúčiť so zálohou bez trezora: trezor ostane", phoneC2.files["domov_vault"]?.get("blob") != null)

    // zlúčenie: existujúci trezor ostane, zo zálohy sa vezme, len keď v telefóne nie je
    val (phoneD, blobD) = phoneWithVault("Master-D-444", "D")
    val appD = BackupApplier(File(dir, "d"), phoneD, XorSealer)
    appD.restore(snap, RestoreMode.MERGE)
    check("zlúčenie: trezor v telefóne má prednosť pred trezorom v zálohe", phoneD.files["domov_vault"]?.get("blob") == blobD)
    val phoneE = VMemSink().also { it.files["domov_ui"] = hashMapOf("theme" to "light") }
    BackupApplier(File(dir, "e"), phoneE, XorSealer).restore(snap, RestoreMode.MERGE)
    check("zlúčenie: telefón bez trezora dostane trezor zo zálohy", phoneE.files["domov_vault"]?.get("blob") == blobA)

    // nahradiť: trezor zo zálohy nahradí telefónny; Vrátiť späť obnoví pôvodný
    val (phoneF, blobF) = phoneWithVault("Master-F-555", "F")
    val appF = BackupApplier(File(dir, "f"), phoneF, XorSealer)
    appF.restore(snap, RestoreMode.REPLACE)
    check("nahradiť: trezor zo zálohy nahradí trezor v telefóne", phoneF.files["domov_vault"]?.get("blob") == blobA)
    check("Vrátiť späť: pôvodný trezor je naspäť", appF.undo() && phoneF.files["domov_vault"]?.get("blob") == blobF)
    // Vrátiť späť po obnove do telefónu bez trezora ho zase odstráni (nič iné sa nemení)
    val phoneG = VMemSink().also { it.files["domov_ui"] = hashMapOf("theme" to "light") }
    val appG = BackupApplier(File(dir, "g"), phoneG, XorSealer)
    appG.restore(snap, RestoreMode.REPLACE)
    check("obnova do telefónu bez trezora ho vytvorí", phoneG.files["domov_vault"]?.get("blob") == blobA)
    check("Vrátiť späť: telefón je zase bez trezora", appG.undo() && phoneG.files["domov_vault"] == null)

    // uložená session po obnove: otvorený starý trezor sa po nahradení neprepíše
    val stH = MemStorage().also { it.blob = blobF }
    val sH = VaultSession(stH).also { it.unlock("Master-F-555".toCharArray(), 0) }
    stH.blob = blobA // obnova zo zálohy medzitým
    check("po obnove zo zálohy stará relácia nič neprepíše", kind { sH.save(entry("X"), 1) } == VaultException.Kind.CHANGED && stH.blob == blobA)

    // validácia: poškodený blob v zálohe by prepísal dobrý trezor → záloha sa odmietne
    val badPayload = BackupPayload(mapOf("domov_vault" to mapOf("blob" to "toto-nie-je-trezor")))
    check("záloha s poškodeným blobom sa odmietne (INVALID)", fails<BackupException> { Backup.validate(badPayload) }?.kind == BackupException.Kind.INVALID)
    check("záloha s blobom, ktorý nie je base64, sa odmietne", fails<BackupException> { Backup.validate(BackupPayload(mapOf("domov_vault" to mapOf("blob" to "@@@")))) } != null)
    check("záloha s platným blobom prejde validáciou", fails<BackupException> { Backup.validate(snap) } == null)
    val phoneI = VMemSink().also { it.files["domov_vault"] = hashMapOf("blob" to blobA) }
    check("neplatná záloha nezmení trezor v telefóne", fails<BackupException> { BackupApplier(File(dir, "i"), phoneI, XorSealer).restore(badPayload, RestoreMode.REPLACE) } != null && phoneI.files["domov_vault"]?.get("blob") == blobA)

    // staré verzie: neznáme súbory a kľúče sa pri načítaní preskočia bez chyby
    val withVault = JSONObject(snap.toJson().toString())
    val oldSpecFiles = BackupSpec.files - "domov_vault" // čo vedela 1.69.9 / 1.69.10
    val oldReaderPrefs = withVault.getJSONObject("prefs").keys().asSequence().filter { it in oldSpecFiles }.toList()
    check("stará verzia pozná zálohované súbory bez trezora (model starého čítania)", "domov_vault" !in oldSpecFiles && "domov_vault" in withVault.getJSONObject("prefs").keys().asSequence().toList() && "domov_ui" in oldReaderPrefs)
    withVault.getJSONObject("prefs").put("domov_buducnost", JSONObject().put("x", JSONObject().put("s", "y")))
    check("neznáme súbory a kľúče (aj budúce) sa pri načítaní preskočia", BackupPayload.fromJson(withVault).let { it.prefs["domov_buducnost"] == null && it.prefs["domov_vault"]?.get("blob") == blobA })
    withVault.getJSONObject("prefs").getJSONObject("domov_vault").put("quick", JSONObject().put("s", "nemá sa zálohovať"))
    check("nepovolený kľúč v súbore trezora sa zahodí", BackupPayload.fromJson(withVault).prefs["domov_vault"]?.keys == setOf("blob"))
    check("formát zálohy sa nezmenil (FORMAT 1, verzia súboru 1)", BackupPayload.FORMAT == 1 && BackupCrypto.VERSION == 1)
    check("stará záloha bez trezora sa načíta", BackupPayload.fromJson(JSONObject(oldBackup.toJson().toString())).prefs["domov_vault"] == null)

    dir.deleteRecursively()
    println("VaultTest OK")
}
