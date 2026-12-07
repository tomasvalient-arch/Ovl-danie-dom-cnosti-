package sk.domov.ovladanie

import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Súkromný chat medzi členmi domácnosti.
 * Čistá logika (bez Androidu): téma ntfy a kľúč AES, šifrovanie AES-256-GCM,
 * typ správy, limit príloh, rozpoznanie videa, náhľad pre notifikáciu, doručenie/prečítanie.
 *
 * Na verejný ntfy.sh ide len nečitateľný šifrovaný text a šifrované bajty prílohy; server kľúč nepozná.
 */
object Chat {
    const val MAGIC = "DMVC1"
    const val VERSION: Byte = 1
    const val TYPE_CHAT = "chat"
    const val TYPE_RECEIPT = "receipt"
    const val KIND_TEXT = "text"
    const val KIND_PHOTO = "photo"
    const val KIND_FILE = "file"
    const val THREAD_SHARED = "spolocny"
    const val STATUS_PENDING = "pending"
    const val STATUS_SENT = "sent"
    const val STATUS_FAILED = "failed"
    /** Správa sa nedá odoslať nikdy (príliš dlhá, chýba príloha, server ju odmietol): už sa neskúša a neblokuje ďalšie. */
    const val STATUS_REJECTED = "rejected"
    /** Verejný ntfy.sh berie prílohu do 15 728 640 B; necháme rezervu na hlavičku šifry. */
    const val MAX_ATTACH = 15_000_000
    /**
     * ntfy.sh berie text správy najviac 4 096 B (dlhší uloží ako prílohu a príjemca by dostal namiesto tokenu
     * „You received a file…“). Šifrovaný token (Base64) preto držíme pod týmto limitom v bajtoch, nie v znakoch.
     */
    const val MAX_TOKEN_BYTES = 3900
    /** Koľkokrát skúsiť správu, keď server odpovedá chybou 5xx, kým ju označíme ako neodoslanú. */
    const val MAX_SEND_ATTEMPTS = 5
    /** Koľko bajtov príloh sa ešte zmestí do zálohy (limit súboru zálohy je 20 MB). */
    const val BACKUP_FILES_BUDGET = 8_000_000
    val VIDEO_EXT = setOf("mp4", "m4v", "mov", "mkv", "webm", "avi", "3gp", "3g2", "mpeg", "mpg", "wmv", "flv", "ts")

    fun topic(householdKey: String): String {
        val hex = HouseSync.sha256((householdKey + "domov-chat-ntfy-v1").toByteArray(Charsets.UTF_8))
        return "domovc" + hex.take(32)
    }

    fun aesKey(householdKey: String): ByteArray =
        MessageDigest.getInstance("SHA-256").digest((householdKey + "domov-chat-aes-v1").toByteArray(Charsets.UTF_8))

    /** Zašifruje bajty: MAGIC + verzia + 12 B nonce + ciphertext (AES-256-GCM, tag 128 bit). */
    fun encryptBytes(plain: ByteArray, key: ByteArray): ByteArray {
        val nonce = ByteArray(12).also { SecureRandom().nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
        val ct = cipher.doFinal(plain)
        val out = ByteArray(5 + 1 + nonce.size + ct.size)
        MAGIC.toByteArray(Charsets.US_ASCII).copyInto(out, 0)
        out[5] = VERSION
        nonce.copyInto(out, 6)
        ct.copyInto(out, 18)
        return out
    }

    fun decryptBytes(raw: ByteArray, key: ByteArray): ByteArray? {
        if (raw.size < 18 + 16) return null
        if (String(raw, 0, 5, Charsets.US_ASCII) != MAGIC) return null
        if (raw[5] != VERSION) return null
        val nonce = raw.copyOfRange(6, 18)
        val ct = raw.copyOfRange(18, raw.size)
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
            cipher.doFinal(ct)
        } catch (_: AEADBadTagException) {
            null
        } catch (_: Exception) {
            null
        }
    }

    /** Dĺžka tokenu z [encryptText] pre otvorený text s [plainBytes] bajtmi (MAGIC+verzia+nonce+tag, Base64 bez paddingu). */
    fun tokenLength(plainBytes: Int): Int {
        val raw = plainBytes + 18 + 16
        return (raw * 4 + 2) / 3
    }

    /** Zmestí sa zašifrovaná obálka do jednej správy ntfy? */
    fun fitsNtfy(plain: String): Boolean = tokenLength(plain.toByteArray(Charsets.UTF_8).size) <= MAX_TOKEN_BYTES

    enum class SendResult { SENT, RETRY, REJECTED }

    /**
     * Čo robiť podľa odpovede servera: 2xx odoslané; 408/429/5xx (a žiadna odpoveď) skúsiť neskôr;
     * ostatné 4xx (napr. 413 príliš veľké) server odmietol natrvalo.
     */
    fun classifyHttp(code: Int): SendResult = when {
        code in 200..299 -> SendResult.SENT
        code <= 0 || code == 408 || code == 429 || code >= 500 -> SendResult.RETRY
        else -> SendResult.REJECTED
    }

    fun encryptText(plain: String, key: ByteArray): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(encryptBytes(plain.toByteArray(Charsets.UTF_8), key))

    fun decryptText(token: String, key: ByteArray): String? {
        val raw = try {
            Base64.getUrlDecoder().decode(token.trim())
        } catch (_: Exception) {
            return null
        }
        return decryptBytes(raw, key)?.toString(Charsets.UTF_8)
    }

    fun isVideo(mime: String?, name: String?): Boolean {
        val m = mime?.lowercase()?.trim().orEmpty()
        if (m.startsWith("video/")) return true
        val ext = name?.substringAfterLast('.', "")?.lowercase()?.trim().orEmpty()
        return ext in VIDEO_EXT
    }

    fun tooBig(size: Long): Boolean = size > MAX_ATTACH

    fun rejectReason(mime: String?, name: String?, size: Long): String? = when {
        isVideo(mime, name) -> "Videá v chate nie sú podporované."
        tooBig(size) -> "Súbor je príliš veľký (max. 15 MB na ntfy.sh)."
        else -> null
    }

    /** Text na zamknutej obrazovke a v oznámení: meno odosielateľa ide mimo, tu je telo. */
    fun previewBody(kind: String, text: String, fileName: String): String = when (kind) {
        KIND_PHOTO -> "Fotka"
        KIND_FILE -> fileName.ifBlank { "Súbor" }
        else -> text
    }

    fun dmThread(a: String, b: String): String {
        val (x, y) = if (a <= b) a to b else b to a
        return "dm:$x:$y"
    }

    fun isShared(threadId: String): Boolean = threadId == THREAD_SHARED || threadId.isBlank()

    /**
     * Patrí prijatá správa do tohto telefónu? Spoločné vlákno áno; 1:1 vlákno `dm:A:B` len vtedy, keď je tento telefón
     * ([self]) aj odosielateľ ([fromId]) jeho účastníkom. Neznáme vlákna sa zahodia. (Od 1.68.2: predtým tretí člen
     * domácnosti cudzie 1:1 správy uložil a ukázal v notifikácii.)
     */
    fun isForMe(thread: String, self: String, fromId: String): Boolean {
        if (isShared(thread)) return true
        if (!thread.startsWith("dm:") || self.isBlank()) return false
        val ids = thread.removePrefix("dm:").split(":")
        return ids.size == 2 && self in ids && fromId in ids
    }

    /** Pri dvoch členoch (ja + jeden ďalší) otvor tab rovno spoločný thread. */
    fun openSharedDirectly(otherCount: Int): Boolean = otherCount < 2

    /**
     * Dá sa už písať? Áno, keď poznáme aspoň jedného člena, alebo keď je tento telefón v domácnosti ([householdActive]:
     * kľúč domácnosti sa zdieľal alebo prevzal). Správy idú cez ntfy, takže druhý telefón nemusí byť na domácej WiFi
     * (zoznam členov sa plní len správami „som doma“ po WiFi, a tie môžu prísť až po dňoch).
     */
    fun isReady(otherCount: Int, householdActive: Boolean): Boolean = otherCount > 0 || householdActive

    /**
     * Mená ľudí, od ktorých prišla nejaká správa: jedno meno na odosielateľa (podľa ID), podľa jeho najnovšej správy
     * (premenoval sa), najčerstvejší hovoriaci prvý. Slúži na podnadpis chatu, kým druhý telefón ešte nepoznáme
     * zo správ „som doma“.
     */
    fun peerNames(messages: List<ChatMessage>): List<String> =
        messages.filter { !it.mine && it.senderId.isNotBlank() }
            .sortedByDescending { it.createdAt }
            .distinctBy { it.senderId }
            .map { it.senderName.ifBlank { "Telefón" } }

    private val MSG_ID = Regex("^[A-Za-z0-9-]{1,64}$")

    /** Id správy zo siete: len písmená, číslice a pomlčka (UUID z [newId]); iné (napr. „../“) sa zahodí. */
    fun isValidMsgId(id: String): Boolean = MSG_ID.matches(id)

    /** Časť názvu súboru prílohy z id: bez lomítok a bodiek, aby cesta nevyšla z priečinka chatu. */
    fun safeFileId(id: String): String = id.replace(Regex("[^A-Za-z0-9-]"), "_").take(64).ifBlank { "x" }

    fun newId(): String {
        val b = ByteArray(16).also { SecureRandom().nextBytes(it) }
        b[6] = (b[6].toInt() and 0x0f or 0x40).toByte()
        b[8] = (b[8].toInt() and 0x3f or 0x80).toByte()
        val h = b.joinToString("") { "%02x".format(it) }
        return h.substring(0, 8) + "-" + h.substring(8, 12) + "-" + h.substring(12, 16) + "-" + h.substring(16, 20) + "-" + h.substring(20)
    }

    data class WireMsg(
        val type: String,
        val fromId: String,
        val fromName: String,
        val id: String,
        val thread: String,
        val kind: String,
        val text: String,
        val fileName: String,
        val fileSize: Long,
        val mime: String,
        val at: Long,
        val receiptFor: String = "",
    )

    fun pack(msg: WireMsg): String {
        val m = JSONObject()
            .put("id", msg.id)
            .put("th", msg.thread.ifBlank { THREAD_SHARED })
            .put("k", msg.kind)
            .put("tx", msg.text)
            .put("fn", msg.fileName)
            .put("sz", msg.fileSize)
            .put("mi", msg.mime)
            .put("at", msg.at)
        if (msg.receiptFor.isNotEmpty()) m.put("rf", msg.receiptFor)
        return JSONObject()
            .put("v", 1)
            .put("t", msg.type)
            .put("f", msg.fromId)
            .put("n", msg.fromName)
            .put("m", m)
            .toString()
    }

    fun parse(plain: String): WireMsg? { return try {
        val o = JSONObject(plain)
        if (o.optInt("v") != 1) return null
        val type = o.optString("t")
        if (type != TYPE_CHAT && type != TYPE_RECEIPT) return null
        val from = o.optString("f")
        if (from.isBlank()) return null
        val m = o.optJSONObject("m") ?: return null
        val id = m.optString("id")
        if (id.isBlank()) return null
        val kind = m.optString("k").ifBlank { KIND_TEXT }
        WireMsg(
            type = type,
            fromId = from,
            fromName = o.optString("n"),
            id = id,
            thread = m.optString("th").ifBlank { THREAD_SHARED },
            kind = kind,
            text = m.optString("tx"),
            fileName = m.optString("fn"),
            fileSize = m.optLong("sz"),
            mime = m.optString("mi"),
            at = m.optLong("at"),
            receiptFor = m.optString("rf"),
        )
    } catch (_: Exception) {
        null
    }
    }

    /**
     * Stav odoslanej správy: jeden sivý check = odoslané, dva jantárové = prečítané
     * (všetci ostatní známi členovia poslali potvrdenie; ak nikoho nepoznáme, stačí jedno).
     */
    enum class Tick { NONE, SENT, READ }

    fun tick(mine: Boolean, status: String, readerIds: Collection<String>, otherMemberIds: Collection<String>): Tick {
        if (!mine) return Tick.NONE
        if (status != STATUS_SENT) return Tick.NONE
        val others = otherMemberIds.filter { it.isNotBlank() }.toSet()
        val readers = readerIds.filter { it.isNotBlank() }.toSet()
        val read = if (others.isEmpty()) readers.isNotEmpty() else others.all { it in readers }
        return if (read) Tick.READ else Tick.SENT
    }

    fun looksLikePlaintextLeak(token: String): Boolean {
        val t = token.trim()
        if (t.isEmpty()) return false
        if (t.startsWith("{") || t.startsWith("[")) return true
        val lower = t.lowercase()
        if ("\"t\":\"chat\"" in lower || "\"tx\":" in lower) return true
        return false
    }

    /** Prílohy do zálohy od najnovších, kým sa zmestia do [budget]. */
    fun pickBackupFiles(items: List<Pair<String, ByteArray>>, budget: Int = BACKUP_FILES_BUDGET): Pair<Map<String, ByteArray>, List<String>> {
        val chosen = LinkedHashMap<String, ByteArray>()
        val skipped = ArrayList<String>()
        var used = 0
        for ((id, data) in items) {
            val need = 8 + (data.size * 4 / 3) // hrubý odhad base64 v JSON
            if (used + need > budget) skipped += id else {
                chosen[id] = data
                used += need
            }
        }
        return chosen to skipped
    }

    fun encodeBackupFiles(files: Map<String, ByteArray>): JSONObject {
        val o = JSONObject()
        for ((id, data) in files) o.put(id, Base64.getEncoder().encodeToString(data))
        return o
    }

    fun decodeBackupFiles(o: JSONObject?): Map<String, ByteArray> {
        if (o == null) return emptyMap()
        val out = LinkedHashMap<String, ByteArray>()
        for (k in o.keys()) {
            val raw = o.optString(k)
            if (raw.isBlank()) continue
            val data = try { Base64.getDecoder().decode(raw) } catch (_: Exception) { continue }
            out[k] = data
        }
        return out
    }
}

/** Riadok v histórii (text, fotka, súbor). Potvrdenia prečítania nie sú samostatné bubliny. */
data class ChatMessage(
    val id: String,
    val thread: String,
    val senderId: String,
    val senderName: String,
    val kind: String,
    val text: String,
    val fileName: String,
    val fileSize: Long,
    val mime: String,
    val localPath: String,
    val createdAt: Long,
    val status: String,
    val mine: Boolean,
    val readers: List<String>,
    val incomingRead: Boolean,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("th", thread)
        .put("sid", senderId)
        .put("sn", senderName)
        .put("k", kind)
        .put("tx", text)
        .put("fn", fileName)
        .put("sz", fileSize)
        .put("mi", mime)
        .put("lp", localPath)
        .put("at", createdAt)
        .put("st", status)
        .put("mine", mine)
        .put("rd", JSONArray(readers))
        .put("seen", incomingRead)

    companion object {
        fun fromJson(o: JSONObject): ChatMessage? {
            val id = o.optString("id")
            if (id.isBlank()) return null
            val arr = o.optJSONArray("rd")
            val readers = if (arr == null) emptyList() else (0 until arr.length()).map { arr.optString(it) }.filter { it.isNotBlank() }
            return ChatMessage(
                id = id,
                thread = o.optString("th").ifBlank { Chat.THREAD_SHARED },
                senderId = o.optString("sid"),
                senderName = o.optString("sn"),
                kind = o.optString("k").ifBlank { Chat.KIND_TEXT },
                text = o.optString("tx"),
                fileName = o.optString("fn"),
                fileSize = o.optLong("sz"),
                mime = o.optString("mi"),
                localPath = o.optString("lp"),
                createdAt = o.optLong("at"),
                status = o.optString("st").ifBlank { Chat.STATUS_SENT },
                mine = o.optBoolean("mine"),
                readers = readers,
                incomingRead = o.optBoolean("seen"),
            )
        }

        fun listToJson(list: List<ChatMessage>): JSONArray = JSONArray().also { a -> list.forEach { a.put(it.toJson()) } }

        fun listFromJson(a: JSONArray?): List<ChatMessage> {
            if (a == null) return emptyList()
            return (0 until a.length()).mapNotNull { fromJson(a.optJSONObject(it) ?: return@mapNotNull null) }
        }
    }
}

/**
 * Opakované sťahovanie prílohy (fotka, súbor), ktorá sa pri príchode správy nestiahla (telefón bez siete, server
 * nedostupný). Len lokálny stav telefónu – formát správ sa nemení. Prílohy na ntfy.sh vypršia (asi po 3 h), preto sa
 * skúša skoro: 30 s, 2 min, 10 min, 30 min, 1 h; potom už len ručne („Stiahnuť znova“). 404/410 = príloha vypršala.
 */
data class AttachRetry(val url: String, val attempts: Int = 0, val nextAt: Long = 0L, val expired: Boolean = false) {
    fun toJson(): JSONObject = JSONObject().put("u", url).put("n", attempts).put("t", nextAt).put("x", expired)

    /** Adresa prílohy zatiaľ nie je známa – dohľadá sa na serveri podľa id správy ([AttachRetries.lookup]). */
    val needsLookup: Boolean get() = url == LOOKUP

    companion object {
        const val LOOKUP = "lookup:"

        fun fromJson(o: JSONObject?): AttachRetry? {
            val u = o?.optString("u").orEmpty()
            if (u.isBlank()) return null
            return AttachRetry(u, o!!.optInt("n"), o.optLong("t"), o.optBoolean("x"))
        }
    }
}

object AttachRetries {
    val DELAYS_MS = longArrayOf(30_000L, 120_000L, 600_000L, 1_800_000L, 3_600_000L)
    val MAX_AUTO: Int get() = DELAYS_MS.size

    /** Po neúspešnom pokuse: ďalší termín, alebo vypršanie (server prílohu už nemá). */
    fun afterFailure(r: AttachRetry, now: Long, gone: Boolean): AttachRetry =
        if (gone) r.copy(attempts = r.attempts + 1, expired = true)
        else r.copy(attempts = r.attempts + 1, nextAt = now + DELAYS_MS[r.attempts.coerceIn(0, DELAYS_MS.size - 1)])

    /** Má sa teraz skúsiť automaticky? */
    fun due(r: AttachRetry, now: Long): Boolean = !r.expired && r.attempts < MAX_AUTO && now >= r.nextAt

    /**
     * Stav bubliny fotky/súboru (S3, 1.69.2): [label] = text namiesto prílohy (null = príloha je v telefóne),
     * [button] = ukázať „Stiahnuť znova“. Bez záznamu o opakovaní (staré správy, obnova zo zálohy bez súboru, moja
     * fotka, ktorej súbor zmizol) už nie „sťahuje sa…“ navždy, ale chyba s tlačidlom.
     */
    data class Bubble(val label: String?, val button: Boolean)

    fun bubble(r: AttachRetry?, fileMissing: Boolean, mine: Boolean, photo: Boolean): Bubble = when {
        !fileMissing -> Bubble(null, false)
        r != null -> Bubble(label(r, photo), canRetry(r))
        mine -> Bubble(if (photo) "Fotka nie je v telefóne" else "Súbor nie je v telefóne", true)
        else -> Bubble(if (photo) "Fotku sa nepodarilo stiahnuť" else "Súbor sa nepodarilo stiahnuť", true)
    }

    /** „Stiahnuť znova“ bez záznamu: adresa prílohy sa najprv dohľadá na serveri podľa id správy. */
    fun lookup(now: Long): AttachRetry = AttachRetry(AttachRetry.LOOKUP, attempts = 0, nextAt = now)

    /** Dohľadanie nenašlo správu na serveri (ntfy drží správy ~12 h): ako vypršaná príloha, tlačidlo ostáva. */
    fun lookupMissing(r: AttachRetry): AttachRetry = r.copy(attempts = r.attempts + 1, expired = true)

    /** Ako dlho držať záznam, s ktorým sa už automaticky nič nerobí (vypršaný / po 5 pokusoch) – S9. */
    const val KEEP_DONE_MS = 7L * 24 * 3600 * 1000

    /** Záznam sa môže zmazať: automaticky sa už neskúša a od správy aj posledného pokusu prešlo [KEEP_DONE_MS]. */
    fun prune(r: AttachRetry, msgCreatedAt: Long, now: Long): Boolean =
        (r.expired || r.attempts >= MAX_AUTO) && now - maxOf(msgCreatedAt, r.nextAt) > KEEP_DONE_MS

    /** Koľko príloh sa skúsi v jednom kole (S1, 1.69.2) – aby jedno kolo netrvalo minúty. */
    const val BATCH = 3

    /** Id príloh na rade v tomto kole: najskorší termín prvý, najviac [max]. */
    fun batch(all: Map<String, AttachRetry>, now: Long, max: Int = BATCH): List<String> =
        all.entries.filter { due(it.value, now) }.sortedBy { it.value.nextAt }.take(max).map { it.key }

    /** Ťuknutie na „Stiahnuť znova“: skúsiť hneď (aj po vypršaní – server mohol mať dlhší limit). */
    fun manual(r: AttachRetry, now: Long): AttachRetry = r.copy(attempts = 0, nextAt = now, expired = false)

    /** Kedy najskôr treba skúsiť znova (pre naplánovanie), alebo null, ak už nič automaticky. */
    fun nextDue(list: Collection<AttachRetry>): Long? = list.filter { !it.expired && it.attempts < MAX_AUTO }.minOfOrNull { it.nextAt }

    /** Text v bubline namiesto chýbajúcej prílohy. */
    fun label(r: AttachRetry?, photo: Boolean): String = when {
        r == null || (r.attempts == 0 && !r.expired) -> if (photo) "Fotka sa sťahuje…" else "Súbor sa sťahuje…"
        r.expired -> "Príloha na serveri vypršala"
        r.attempts >= MAX_AUTO -> "Nepodarilo sa stiahnuť"
        else -> "Sťahovanie zlyhalo, skúsim znova"
    }

    /** Ukázať tlačidlo „Stiahnuť znova“ (aspoň jeden pokus zlyhal). */
    fun canRetry(r: AttachRetry?): Boolean = r != null && (r.attempts > 0 || r.expired)

    /** ntfy `since` po výpadku: uložené id, a keď ho server nepozná (400), čas poslednej správy mínus rezerva. */
    fun sinceFallback(lastTimeSec: Long): String = if (lastTimeSec > 0) (lastTimeSec - 300).toString() else HouseSync.SINCE_DEFAULT
}

/**
 * Kam [ChatIngest] ukladá prichádzajúcu správu (Android: [ChatStore], oznámenie, potvrdenie; v testoch falošné úložisko).
 */
interface ChatIngestSink {
    val self: String
    fun exists(id: String): Boolean
    fun displayName(id: String): String
    fun noteActivity()
    fun addReader(msgId: String, readerId: String)
    fun setAttachRetry(id: String, r: AttachRetry)
    /** Uloží správu (upsert) a podľa otvoreného vlákna ju označí za prečítanú alebo upozorní. */
    fun store(m: ChatMessage)
    /** Posunie kurzor ntfy (id a čas poslednej udalosti). */
    fun advanceCursor(id: String, timeSec: Long)
    fun now(): Long
}

/**
 * Spracovanie jedného riadku z ntfy (S2, 1.69.2): správa sa **najprv uloží** (príloha len ako záznam na stiahnutie,
 * „sťahuje sa…“) a až **potom** sa posunie kurzor `since`. Keby proces zanikol medzi tým, server správu pošle znova
 * a duplikát sa zahodí podľa id. Sťahovanie prílohy uloženie nikdy nezdrží – robí ho volajúci podľa vráteného id.
 */
object ChatIngest {
    /**
     * Adresa prílohy správy [msgId] v odpovedi ntfy (`poll=1`, riadky JSON) – pre „Stiahnuť znova“ bez záznamu (S3).
     * Hľadá aj vlastné správy (ntfy ich vracia rovnako). Null = server správu už nemá.
     */
    fun findAttachmentUrl(body: String, aes: ByteArray, msgId: String): String? {
        for (line in body.lineSequence()) {
            if (line.isBlank()) continue
            val msg = try { JSONObject(line) } catch (_: Exception) { continue }
            val url = msg.optJSONObject("attachment")?.optString("url").orEmpty()
            if (url.isBlank()) continue
            val token = msg.optString("message")
            if (token.isBlank()) continue
            val wire = Chat.decryptText(token, aes)?.let { Chat.parse(it) } ?: continue
            if (wire.id == msgId) return url
        }
        return null
    }

    /** Vráti id uloženej správy, ktorej prílohu treba stiahnuť, inak null. */
    fun handle(line: String, aes: ByteArray, sink: ChatIngestSink): String? {
        if (line.isBlank()) return null
        val msg = try { JSONObject(line) } catch (_: Exception) { return null }
        if (msg.optString("event") !in listOf("", "message")) return null
        try {
            return store(msg, aes, sink)
        } finally {
            val id = msg.optString("id").trim()
            if (id.isNotEmpty()) sink.advanceCursor(id, msg.optLong("time"))
        }
    }

    private fun store(msg: JSONObject, aes: ByteArray, sink: ChatIngestSink): String? {
        val token = msg.optString("message")
        if (token.isBlank() || Chat.looksLikePlaintextLeak(token)) return null
        val plain = Chat.decryptText(token, aes) ?: return null
        val wire = Chat.parse(plain) ?: return null
        if (wire.fromId == sink.self) return null
        // platná správa zašifrovaná naším kľúčom od iného telefónu: domácnosť žije
        sink.noteActivity()
        // 1:1 rozhovor iných dvoch členov: neukladať, neupozorňovať, nepotvrdzovať
        if (!Chat.isForMe(wire.thread, sink.self, wire.fromId)) return null
        if (wire.type == Chat.TYPE_RECEIPT) {
            if (wire.receiptFor.isNotBlank()) sink.addReader(wire.receiptFor, wire.fromId)
            return null
        }
        if (!Chat.isValidMsgId(wire.id)) return null
        if (sink.exists(wire.id)) return null
        val url = msg.optJSONObject("attachment")?.optString("url").orEmpty()
        val needsFile = url.isNotBlank() && wire.kind in setOf(Chat.KIND_PHOTO, Chat.KIND_FILE)
        // záznam prílohy pred správou (oba pod zámkom volajúceho): opakovanie nenájde záznam bez správy (S7)
        if (needsFile) sink.setAttachRetry(wire.id, AttachRetry(url))
        sink.store(
            ChatMessage(
                id = wire.id,
                thread = wire.thread.ifBlank { Chat.THREAD_SHARED },
                senderId = wire.fromId,
                senderName = wire.fromName.ifBlank { sink.displayName(wire.fromId) },
                kind = wire.kind,
                text = wire.text,
                fileName = wire.fileName,
                fileSize = wire.fileSize,
                mime = wire.mime,
                localPath = "",
                createdAt = if (wire.at > 0) wire.at else sink.now(),
                status = Chat.STATUS_SENT,
                mine = false,
                readers = emptyList(),
                incomingRead = false,
            ),
        )
        return if (needsFile) wire.id else null
    }
}
