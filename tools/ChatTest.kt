import sk.domov.ovladanie.Chat
import sk.domov.ovladanie.ChatMessage
import sk.domov.ovladanie.AttachRetries
import sk.domov.ovladanie.AttachRetry
import sk.domov.ovladanie.ChatIngest
import sk.domov.ovladanie.ChatIngestSink
import org.json.JSONArray
import org.json.JSONObject

fun main() {
    fun check(name: String, cond: Boolean) {
        if (!cond) throw IllegalStateException("FAIL: $name")
        println("ok  $name")
    }

    val key = Chat.aesKey("test-household-key-xxxx")
    check("kľúč má 32 B", key.size == 32)
    check("téma je neuhádnuteľná a stabilná", Chat.topic("abc") == Chat.topic("abc") && Chat.topic("abc").startsWith("domovc") && Chat.topic("abc") != Chat.topic("abd"))
    check("iný kľúč → iná téma aj AES", !Chat.aesKey("a").contentEquals(Chat.aesKey("b")))

    val token = Chat.encryptText("""{"v":1,"t":"chat","f":"me","m":{"id":"1","tx":"Bryndza je v chladničke"}}""", key)
    check("token nie je otvorený text", !Chat.looksLikePlaintextLeak(token) && !token.contains("Bryndza"))
    val back = Chat.decryptText(token, key)
    check("dešifrovanie vráti pôvodný text", back != null && "Bryndza" in back!!)
    check("zlý kľúč vráti null", Chat.decryptText(token, Chat.aesKey("iny")) == null)
    check("poškodený token vráti null", Chat.decryptText("!!!!", key) == null)

    val blob = "ahoj fotka".toByteArray()
    val enc = Chat.encryptBytes(blob, key)
    check("príloha má hlavičku DMVC1", String(enc, 0, 5, Charsets.US_ASCII) == "DMVC1")
    check("príloha sa dešifruje", Chat.decryptBytes(enc, key)?.toString(Charsets.UTF_8) == "ahoj fotka")
    check("príloha so zlým kľúčom je null", Chat.decryptBytes(enc, Chat.aesKey("x")) == null)

    check("video podľa mime", Chat.isVideo("video/mp4", "x.bin"))
    check("video podľa prípony", Chat.isVideo("application/octet-stream", "film.MOV"))
    check("pdf nie je video", !Chat.isVideo("application/pdf", "ucet.pdf"))
    check("fotka nie je video", !Chat.isVideo("image/jpeg", "img.jpg"))
    check("limit 15 MB", Chat.tooBig(15_000_001) && !Chat.tooBig(15_000_000))
    check("dôvod video", Chat.rejectReason("video/mp4", "a.mp4", 10) == "Videá v chate nie sú podporované.")
    check("dôvod veľkosť", "15 MB" in Chat.rejectReason("application/pdf", "a.pdf", 20_000_000).orEmpty())
    check("ok súbor", Chat.rejectReason("application/pdf", "a.pdf", 240_000) == null)

    check("náhľad textu", Chat.previewBody("text", "Cestou kúpim smotanu", "") == "Cestou kúpim smotanu")
    check("náhľad fotky", Chat.previewBody("photo", "", "x.jpg") == "Fotka")
    check("náhľad súboru", Chat.previewBody("file", "", "Účet za elektrinu.pdf") == "Účet za elektrinu.pdf")

    check("1:1 je usporiadané", Chat.dmThread("b", "a") == Chat.dmThread("a", "b") && Chat.dmThread("a", "b").startsWith("dm:"))
    check("pri 1 ďalšom členovi rovno spoločný", Chat.openSharedDirectly(1) && !Chat.openSharedDirectly(2))

    val msg = Chat.WireMsg(
        type = Chat.TYPE_CHAT, fromId = "p1", fromName = "Tomáš", id = "id-1",
        thread = Chat.THREAD_SHARED, kind = Chat.KIND_TEXT, text = "Ahoj",
        fileName = "", fileSize = 0, mime = "", at = 1L,
    )
    val parsed = Chat.parse(Chat.pack(msg))
    check("obal tam a späť", parsed != null && parsed.id == "id-1" && parsed.fromName == "Tomáš" && parsed.text == "Ahoj")
    val receipt = Chat.WireMsg(
        type = Chat.TYPE_RECEIPT, fromId = "p2", fromName = "Jana", id = "r1",
        thread = Chat.THREAD_SHARED, kind = Chat.KIND_TEXT, text = "",
        fileName = "", fileSize = 0, mime = "", at = 2L, receiptFor = "id-1",
    )
    check("potvrdenie prečítania", Chat.parse(Chat.pack(receipt))?.receiptFor == "id-1")
    check("odmietne cudzí typ", Chat.parse("""{"v":1,"t":"items","f":"p","m":{"id":"1"}}""") == null)

    check("neodoslané nemá check", Chat.tick(true, Chat.STATUS_PENDING, emptyList(), listOf("p2")) == Chat.Tick.NONE)
    check("odoslané = jeden check", Chat.tick(true, Chat.STATUS_SENT, emptyList(), listOf("p2")) == Chat.Tick.SENT)
    check("prečítané všetkými = dva checky", Chat.tick(true, Chat.STATUS_SENT, listOf("p2"), listOf("p2")) == Chat.Tick.READ)
    check("pri troch členoch čaká na všetkých", Chat.tick(true, Chat.STATUS_SENT, listOf("p2"), listOf("p2", "p3")) == Chat.Tick.SENT)
    check("prichádzajúca nemá check", Chat.tick(false, Chat.STATUS_SENT, listOf("p1"), listOf("p2")) == Chat.Tick.NONE)

    val stored = ChatMessage("i", Chat.THREAD_SHARED, "p1", "Tomáš", Chat.KIND_FILE, "", "Účet.pdf", 2400, "application/pdf", "files/i", 10, Chat.STATUS_SENT, true, listOf("p2"), false)
    val round = ChatMessage.fromJson(stored.toJson())
    check("JSON správy", round != null && round.fileName == "Účet.pdf" && round.readers == listOf("p2"))
    val arr = ChatMessage.listToJson(listOf(stored))
    check("zoznam JSON", ChatMessage.listFromJson(arr).size == 1)

    val files = listOf("a" to ByteArray(100), "b" to ByteArray(100), "c" to ByteArray(8_000_000))
    val (pick, skip) = Chat.pickBackupFiles(files, budget = 1000)
    check("záloha príloh dodrží rozpočet", pick.size == 2 && skip == listOf("c"))
    val encF = Chat.encodeBackupFiles(mapOf("a" to "hi".toByteArray()))
    check("záloha príloh base64", Chat.decodeBackupFiles(encF)["a"]?.toString(Charsets.UTF_8) == "hi")

    check("detekcia úniku", Chat.looksLikePlaintextLeak("""{"v":1,"t":"chat","m":{"tx":"Ahoj"}}"""))

    // 1.65.1: chat sa otvorí hneď po pridaní do domácnosti, aj keď druhý telefón nepoznáme zo správ „som doma“
    check("chat pripravený: nikoho nepoznáme, ale telefón je v domácnosti", Chat.isReady(0, true))
    check("chat pripravený: poznáme člena", Chat.isReady(1, false))
    check("chat nepripravený: bez domácnosti a bez členov", !Chat.isReady(0, false))
    check("jeden člen = rovno spoločný rozhovor", Chat.openSharedDirectly(0) && Chat.openSharedDirectly(1) && !Chat.openSharedDirectly(2))
    fun msg(id: String, from: String, name: String, at: Long, mine: Boolean = false) =
        ChatMessage(id, Chat.THREAD_SHARED, from, name, Chat.KIND_TEXT, "x", "", 0, "", "", at, Chat.STATUS_SENT, mine, emptyList(), false)
    check("bez správ nie sú mená", Chat.peerNames(emptyList()).isEmpty())
    check("vlastné správy sa nepočítajú", Chat.peerNames(listOf(msg("1", "p1", "Tomáš", 1, mine = true))).isEmpty())
    val names = Chat.peerNames(listOf(msg("1", "p2", "Jana", 1), msg("2", "p1", "Tomáš", 2, mine = true), msg("3", "p2", "Janka", 3)))
    check("jedno meno na odosielateľa, podľa najnovšej správy", names == listOf("Janka"))
    check("viac odosielateľov, najčerstvejší prvý", Chat.peerNames(listOf(msg("1", "p2", "Jana", 5), msg("2", "p3", "Eva", 9))) == listOf("Eva", "Jana"))
    check("prázdne meno sa nahradí", Chat.peerNames(listOf(msg("1", "p2", "", 1))) == listOf("Telefón"))
    check("správa bez ID odosielateľa sa preskočí", Chat.peerNames(listOf(msg("1", "", "Duch", 1))).isEmpty())
    check("potvrdenie prečítania bez zoznamu členov stačí od jedného", Chat.tick(true, Chat.STATUS_SENT, listOf("p2"), emptyList()) == Chat.Tick.READ)
    // K2 (1.68.2): limit v bajtoch, nie v znakoch; trvalé chyby neblokujú poradie
    for (n in listOf(0, 1, 2, 3, 100, 2400, 2891)) {
        check("dĺžka tokenu sedí pre $n B", Chat.tokenLength(n) == Chat.encryptText("a".repeat(n), key).length)
    }
    fun wireText(t: String) = Chat.pack(msg.copy(text = t))
    check("krátky text sa zmestí", Chat.fitsNtfy(wireText("Ahoj, kúpiš mlieko?")))
    check("2 000 znakov ASCII sa zmestí", Chat.fitsNtfy(wireText("a".repeat(2000))))
    check("2 000 znakov s diakritikou (2 B) sa nezmestí", !Chat.fitsNtfy(wireText("č".repeat(2000))))
    check("1 000 emoji (4 B) sa nezmestí", !Chat.fitsNtfy(wireText("😀".repeat(1000))))
    check("token z hranice limitu má najviac MAX_TOKEN_BYTES", run {
        var t = "ž"
        while (Chat.fitsNtfy(wireText(t + "ž"))) t += "ž"
        Chat.encryptText(wireText(t), key).toByteArray().size <= Chat.MAX_TOKEN_BYTES && !Chat.fitsNtfy(wireText(t + "ž"))
    })
    check("2xx odoslané", Chat.classifyHttp(200) == Chat.SendResult.SENT)
    check("5xx/429/408 skúsiť znova", listOf(500, 502, 503, 429, 408, -1).all { Chat.classifyHttp(it) == Chat.SendResult.RETRY })
    check("413/400/403 natrvalo odmietnuté", listOf(400, 403, 413).all { Chat.classifyHttp(it) == Chat.SendResult.REJECTED })
    check("odmietnutá správa nemá fajku", Chat.tick(true, Chat.STATUS_REJECTED, listOf("p2"), emptyList()) == Chat.Tick.NONE)
    // K1 (1.68.2): cudzie 1:1 vlákna sa na treťom telefóne neukladajú
    val dmAB = Chat.dmThread("aaa", "bbb")
    check("spoločné vlákno je pre všetkých", Chat.isForMe(Chat.THREAD_SHARED, "ccc", "aaa") && Chat.isForMe("", "ccc", "aaa"))
    check("1:1 pre príjemcu áno", Chat.isForMe(dmAB, "bbb", "aaa"))
    check("1:1 tretiemu členovi nie", !Chat.isForMe(dmAB, "ccc", "aaa"))
    check("1:1 od cudzieho odosielateľa nie", !Chat.isForMe(dmAB, "bbb", "ccc"))
    check("neznáme vlákno nie", !Chat.isForMe("skupina:x", "aaa", "bbb") && !Chat.isForMe("dm:aaa:bbb:ccc", "aaa", "bbb"))
    check("bez vlastného id nie", !Chat.isForMe(dmAB, "", "aaa"))
    // D7 (1.68.3): id správy zo siete nesmie vyjsť z priečinka chatu
    check("UUID je platné id", Chat.isValidMsgId(Chat.newId()))
    check("../ nie je platné id", !Chat.isValidMsgId("../shared_prefs/domov") && !Chat.isValidMsgId("") && !Chat.isValidMsgId("a/b"))
    check("bezpečné id bez lomítok a bodiek", Chat.safeFileId("../shared_prefs/domov").none { it == '/' || it == '.' })
    // D6 (1.69.1): opakované sťahovanie príloh
    val r0 = AttachRetry("https://ntfy.sh/file/abc.bin")
    val r1 = AttachRetries.afterFailure(r0, 1_000L, gone = false)
    check("1. zlyhanie → o 30 s", r1.attempts == 1 && r1.nextAt == 31_000L && !r1.expired)
    check("pred termínom nie, po áno", !AttachRetries.due(r1, 30_000L) && AttachRetries.due(r1, 31_000L))
    var rr = r1
    repeat(4) { rr = AttachRetries.afterFailure(rr, 0L, gone = false) }
    check("odstupy rastú až po 1 h", rr.attempts == 5 && rr.nextAt == 3_600_000L)
    check("po 5 pokusoch už len ručne", !AttachRetries.due(rr, Long.MAX_VALUE) && AttachRetries.nextDue(listOf(rr)) == null)
    check("text po vyčerpaní", AttachRetries.label(rr, true) == "Nepodarilo sa stiahnuť" && AttachRetries.canRetry(rr))
    val gone = AttachRetries.afterFailure(r0, 0L, gone = true)
    check("404 → vypršala, automaticky nie", gone.expired && !AttachRetries.due(gone, Long.MAX_VALUE) && AttachRetries.label(gone, true).contains("vypršala"))
    val man = AttachRetries.manual(gone, 5_000L)
    check("ručne → hneď na rade", AttachRetries.due(man, 5_000L) && !man.expired)
    check("prvé sťahovanie bez tlačidla", AttachRetries.label(null, true) == "Fotka sa sťahuje…" && !AttachRetries.canRetry(null) && !AttachRetries.canRetry(man))
    check("JSON tam a späť", AttachRetry.fromJson(r1.toJson()) == r1 && AttachRetry.fromJson(JSONObject()) == null)
    check("nextDue = najskorší", AttachRetries.nextDue(listOf(r1, r1.copy(nextAt = 5L))) == 5L)
    check("since záloha podľa času", AttachRetries.sinceFallback(1_700_000_000L) == "1699999700" && AttachRetries.sinceFallback(0L) == "72h")

    // S2 (1.69.2): správa sa uloží pred posunutím kurzora, príloha len ako záznam na stiahnutie
    run {
        val ops = ArrayList<String>()
        val stored = HashMap<String, ChatMessage>()
        val retries = HashMap<String, AttachRetry>()
        var cursor = ""
        val sink = object : ChatIngestSink {
            override val self = "ja"
            override fun exists(id: String) = id in stored
            override fun displayName(id: String) = "Katka"
            override fun noteActivity() {}
            override fun addReader(msgId: String, readerId: String) { ops += "reader:$msgId" }
            override fun setAttachRetry(id: String, r: AttachRetry) { ops += "retry"; retries[id] = r }
            override fun store(m: ChatMessage) { ops += "store"; stored[m.id] = m }
            override fun advanceCursor(id: String, timeSec: Long) { ops += "cursor"; cursor = id }
            override fun now() = 1_000L
        }
        fun line(ntfyId: String, w: Chat.WireMsg, url: String? = null): String {
            val o = JSONObject().put("id", ntfyId).put("time", 1_700_000_000L).put("event", "message").put("message", Chat.encryptText(Chat.pack(w), key))
            if (url != null) o.put("attachment", JSONObject().put("url", url))
            return o.toString()
        }
        val photoId = Chat.newId()
        val photo = Chat.WireMsg(Chat.TYPE_CHAT, "katka", "Katka", photoId, Chat.THREAD_SHARED, Chat.KIND_PHOTO, "", "f.jpg", 10, "image/jpeg", 5L)
        val got = ChatIngest.handle(line("n1", photo, "https://ntfy.sh/file/x.bin"), key, sink)
        check("S2: fotka – záznam, uloženie, až potom kurzor", ops == listOf("retry", "store", "cursor") && cursor == "n1")
        check("S2: vráti id na stiahnutie, správa bez súboru", got == photoId && stored[photoId]?.localPath == "")
        check("S2: príloha čaká ako „sťahuje sa“", retries[photoId]?.attempts == 0 && AttachRetries.label(retries[photoId], true) == "Fotka sa sťahuje…")
        ops.clear()
        check("S2: duplikát sa neuloží, kurzor ide ďalej", ChatIngest.handle(line("n2", photo, "https://ntfy.sh/file/x.bin"), key, sink) == null && ops == listOf("cursor") && cursor == "n2")
        ops.clear()
        val txt = photo.copy(id = Chat.newId(), kind = Chat.KIND_TEXT, text = "ahoj")
        check("S2: text bez prílohy", ChatIngest.handle(line("n3", txt), key, sink) == null && ops == listOf("store", "cursor"))
        ops.clear()
        val mine = txt.copy(id = Chat.newId(), fromId = "ja")
        check("S2: vlastná správa len posunie kurzor", ChatIngest.handle(line("n4", mine), key, sink) == null && ops == listOf("cursor"))
        ops.clear()
        val other = txt.copy(id = Chat.newId(), thread = Chat.dmThread("katka", "jano"))
        check("S2: cudzí 1:1 rozhovor sa neuloží", ChatIngest.handle(line("n5", other), key, sink) == null && ops == listOf("cursor"))
        ops.clear()
        check("S2: keepalive kurzor nemení", ChatIngest.handle("""{"id":"k1","event":"keepalive"}""", key, sink) == null && ops.isEmpty())
        // proces zanikne po uložení, pred kurzorom: server pošle riadok znova → nič dvakrát
        val again = ChatIngest.handle(line("n1", photo, "https://ntfy.sh/file/x.bin"), key, sink)
        check("S2: opakované doručenie po páde – bez duplikátu", again == null && stored.size == 2)
    }

    // S1 (1.69.2): prílohy v dávkach po 3, najstarší termín prvý, nie tie, čo nie sú na rade
    run {
        val m = linkedMapOf(
            "a" to AttachRetry("u", attempts = 1, nextAt = 50L),
            "b" to AttachRetry("u", attempts = 1, nextAt = 10L),
            "c" to AttachRetry("u", attempts = 0, nextAt = 0L),
            "d" to AttachRetry("u", attempts = 2, nextAt = 30L),
            "e" to AttachRetry("u", attempts = 1, nextAt = 500L),
            "f" to AttachRetry("u", attempts = 5, nextAt = 0L),
            "g" to AttachRetry("u", expired = true),
        )
        check("S1: dávka = 3 najstaršie na rade", AttachRetries.batch(m, 100L) == listOf("c", "b", "d"))
        check("S1: ďalšie kolo dostane zvyšok", AttachRetries.batch(m.filterKeys { it !in setOf("c", "b", "d") }, 100L) == listOf("a"))
        check("S1: vyčerpané a vypršané nie", AttachRetries.batch(m, Long.MAX_VALUE, 10).none { it == "f" || it == "g" })
    }

    // S3 (1.69.2): bublina bez záznamu a bez súboru – chyba s tlačidlom; dohľadanie adresy na serveri
    run {
        val ok = AttachRetries.bubble(null, fileMissing = false, mine = false, photo = true)
        check("S3: súbor je – nič", ok.label == null && !ok.button)
        val old = AttachRetries.bubble(null, fileMissing = true, mine = false, photo = true)
        check("S3: stará/obnovená fotka – chyba + tlačidlo", old.label == "Fotku sa nepodarilo stiahnuť" && old.button)
        val own = AttachRetries.bubble(null, fileMissing = true, mine = true, photo = true)
        check("S3: moja fotka bez súboru", own.label == "Fotka nie je v telefóne" && own.button)
        check("S3: súbor", AttachRetries.bubble(null, true, false, false).label == "Súbor sa nepodarilo stiahnuť")
        val fresh = AttachRetries.bubble(AttachRetry("u"), fileMissing = true, mine = false, photo = true)
        check("S3: práve sa sťahuje – bez tlačidla", fresh.label == "Fotka sa sťahuje…" && !fresh.button)
        val lk = AttachRetries.lookup(7L)
        check("S3: ťuknutie bez záznamu → dohľadať hneď", lk.needsLookup && AttachRetries.due(lk, 7L) && AttachRetry.fromJson(lk.toJson()) == lk)
        val miss = AttachRetries.lookupMissing(lk)
        check("S3: server správu nemá → vypršala, tlačidlo ostáva", miss.expired && AttachRetries.canRetry(miss) && AttachRetries.label(miss, true).contains("vypršala"))
        check("S3: znova ručne → zase dohľadať", AttachRetries.manual(miss, 9L).let { it.needsLookup && AttachRetries.due(it, 9L) })
        val id = Chat.newId()
        val w = Chat.WireMsg(Chat.TYPE_CHAT, "ja", "Ja", id, Chat.THREAD_SHARED, Chat.KIND_PHOTO, "", "f.jpg", 1, "image/jpeg", 1L)
        val other = w.copy(id = Chat.newId())
        fun ln(x: Chat.WireMsg, url: String) = JSONObject().put("id", "n").put("message", Chat.encryptText(Chat.pack(x), key)).put("attachment", JSONObject().put("url", url)).toString()
        val body = listOf(ln(other, "https://ntfy.sh/file/B"), "", """{"event":"open"}""", ln(w, "https://ntfy.sh/file/A")).joinToString("\n")
        check("S3: adresa podľa id správy (aj vlastnej)", ChatIngest.findAttachmentUrl(body, key, id) == "https://ntfy.sh/file/A")
        check("S3: správa na serveri nie je", ChatIngest.findAttachmentUrl(body, key, Chat.newId()) == null)
        check("S3: cudzí kľúč nenájde", ChatIngest.findAttachmentUrl(body, Chat.aesKey("iny"), id) == null)
    }

    // S9 (1.69.2): vzdané záznamy sa po 7 dňoch zmažú, živé nie
    run {
        val day = 24L * 3600 * 1000
        val done = AttachRetry("u", attempts = 5, nextAt = 1 * day)
        check("S9: vyčerpaný a starý → zmazať", AttachRetries.prune(done, 0L, 9 * day))
        check("S9: vyčerpaný, ale čerstvý → nechať", !AttachRetries.prune(done, 0L, 5 * day))
        check("S9: vypršaný starý → zmazať", AttachRetries.prune(AttachRetry("u", expired = true), 0L, 8 * day))
        check("S9: ešte sa skúša → nechať", !AttachRetries.prune(AttachRetry("u", attempts = 2, nextAt = 0L), 0L, 100 * day))
    }
    println("ChatTest ok")
}
