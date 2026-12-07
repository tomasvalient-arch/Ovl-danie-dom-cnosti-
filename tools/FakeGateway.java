package sk.domov.ovladanie.tuya;

import java.io.*;
import java.net.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.*;
import java.util.zip.CRC32;
import javax.crypto.*;
import javax.crypto.spec.*;

/**
 * Falošná Tuya Zigbee brána pre testy (strana brány napísaná samostatne od klienta, podľa tinytuya):
 * verzie 3.3 (55AA + AES-ECB + CRC), 3.4 (vyjednanie kľúča + HMAC) a 3.5 (6699 + AES-GCM).
 * Drží stav podzariadení podľa cid, na dotaz pošle najprv hlásenie iného podzariadenia (ako skutočné brány),
 * po príkaze najprv uplatní zmenu, potom potvrdí a pošle hlásenie zmeny všetkým vyjednaným spojeniam, vie poslať
 * hlásenie sama ({@link #push}), „spiace“ podzariadenie neodpovedá a počet súčasných spojení je obmedzený
 * ({@link #maxConnections}). Príkaz vie aj odmietnuť ({@link #controlRetcode}), nepotvrdiť ({@link #ackControl})
 * potvrdiť oneskorene ({@link #ackDelayMs}) alebo zmenu neohlásiť ({@link #reportControl}).
 */
public final class FakeGateway implements Closeable {
    static final byte[] LOCAL_KEY = "0123456789abcdef".getBytes(StandardCharsets.US_ASCII);
    static final Pattern CID = Pattern.compile("\"cid\"\\s*:\\s*\"([^\"]*)\"");
    static final Pattern DPS = Pattern.compile("\"dps\"\\s*:\\s*\\{([^}]*)\\}");
    static final Pattern PAIR = Pattern.compile("\"(\\d+)\"\\s*:\\s*(true|false|-?\\d+|\"[^\"]*\")");

    final String ver;
    final ServerSocket ss;
    /** cid -> (dp -> hodnota ako JSON text). */
    final Map<String, Map<String, String>> state = new ConcurrentHashMap<>();
    /** cid, ktoré na dotaz neodpovedajú (spiaci batériový senzor). */
    final Set<String> sleeping = ConcurrentHashMap.newKeySet();
    /** Zaznamenané požiadavky „cmd:json“. */
    final List<String> requests = Collections.synchronizedList(new ArrayList<>());
    /** Chyby tvaru požiadaviek (test ich kontroluje, brána ďalej beží). */
    final List<String> errors = Collections.synchronizedList(new ArrayList<>());
    volatile int maxConnections = 4;
    final AtomicInteger active = new AtomicInteger();
    final AtomicInteger accepted = new AtomicInteger();
    final AtomicInteger refused = new AtomicInteger();
    /** Na dotaz najprv pošle hlásenie iného podzariadenia. */
    volatile boolean noiseBeforeReply = true;
    /** true = pred odpoveďou na dotaz pošle hlásenie toho istého podzariadenia s jedinou hodnotou (čiastočný stav). */
    volatile boolean partialBeforeReply = false;
    /** true = na dotaz odpovie hlásením (cmd 8) namiesto odpovede na dotaz (niektoré brány). */
    volatile boolean replyAsStatus = false;
    /** Oneskorenie odpovede na dotaz v ms (hlásenie, ak je zapnuté, príde pred ním). */
    volatile long queryReplyDelayMs = 0;
    /** Návratový kód potvrdenia príkazu: 0 = prijatý, iný = brána príkaz odmietne a stav nezmení. */
    volatile int controlRetcode = 0;
    /** Telo odmietnutia (pri nenulovom {@link #controlRetcode}); prázdne = potvrdenie bez textu. */
    volatile String controlErrorBody = "";
    /** false = brána príkaz uplatní a ohlási zmenu, ale nepošle potvrdenie (niektoré brány to tak robia). */
    volatile boolean ackControl = true;
    /**
     * true = hlásenie zmeny sa pošle pred potvrdením (deterministické pre testy: nový dotaz po potvrdení nikdy
     * nezachytí hlásenie predchádzajúceho príkazu); false = najprv potvrdenie, potom hlásenie (ako skutočné brány).
     */
    volatile boolean reportBeforeAck = true;
    /** false = brána po príkaze neohlási zmenu ostatným (ani odosielateľovi). */
    volatile boolean reportControl = true;
    /** Oneskorenie potvrdenia príkazu v ms (0 = hneď). */
    volatile long ackDelayMs = 0;
    /** Počet prijatých príkazov na nastavenie hodnôt. */
    final AtomicInteger controls = new AtomicInteger();
    private final List<Conn> conns = new CopyOnWriteArrayList<>();
    private volatile boolean closed;

    FakeGateway(String ver) throws IOException {
        this.ver = ver;
        ss = new ServerSocket(0);
        Thread t = new Thread(this::acceptLoop, "fake-gw-" + ver);
        t.setDaemon(true);
        t.start();
    }

    int port() {
        return ss.getLocalPort();
    }

    FakeGateway child(String cid, String dps) {
        Map<String, String> m = new ConcurrentHashMap<>();
        Matcher p = PAIR.matcher(dps);
        while (p.find()) m.put(p.group(1), p.group(2));
        state.put(cid, m);
        return this;
    }

    String value(String cid, String dp) {
        Map<String, String> m = state.get(cid);
        return m == null ? null : m.get(dp);
    }

    /** Pošle hlásenie zmeny (cmd 0x08) všetkým otvoreným spojeniam a zapíše ho do stavu. */
    void push(String cid, String dps) {
        Map<String, String> m = state.computeIfAbsent(cid, k -> new ConcurrentHashMap<>());
        Matcher p = PAIR.matcher(dps);
        while (p.find()) m.put(p.group(1), p.group(2));
        broadcast(cid, dps);
    }

    /** Hlásenie pošle len spojeniam, ktoré dokončili vyjednanie kľúča (inak by ho klient nevedel prečítať). */
    private void broadcast(String cid, String dps) {
        for (Conn c : conns) {
            if (c.ready) c.sendQuiet(0, 0x08, status(cid, dps));
        }
    }

    /** Zavrie všetky otvorené spojenia (výpadok brány / WiFi); server beží ďalej. */
    void dropAll() {
        for (Conn c : conns) c.close();
    }

    int openConnections() {
        return conns.size();
    }

    @Override
    public void close() {
        closed = true;
        dropAll();
        try {
            ss.close();
        } catch (IOException ignored) {
        }
    }

    String status(String cid, String dps) {
        return ver.equals("3.3") ? "{\"dps\":{" + dps + "},\"cid\":\"" + cid + "\",\"t\":1700000000}"
                : "{\"protocol\":4,\"t\":1700000000,\"data\":{\"dps\":{" + dps + "},\"cid\":\"" + cid + "\"}}";
    }

    private static String dpsText(Map<String, String> m) {
        StringBuilder b = new StringBuilder();
        new TreeMap<>(m).forEach((k, v) -> {
            if (b.length() > 0) b.append(',');
            b.append('"').append(k).append("\":").append(v);
        });
        return b.toString();
    }

    private void acceptLoop() {
        while (!closed) {
            Socket s;
            try {
                s = ss.accept();
            } catch (IOException e) {
                return;
            }
            accepted.incrementAndGet();
            if (active.get() >= maxConnections) {
                refused.incrementAndGet();
                try {
                    s.close(); // brána ďalšie spojenie neprijme (zavrie ho hneď)
                } catch (IOException ignored) {
                }
                continue;
            }
            active.incrementAndGet();
            Conn c = new Conn(s);
            conns.add(c);
            Thread t = new Thread(() -> {
                try {
                    c.run();
                } catch (Exception e) {
                    if (!(e instanceof EOFException) && !(e instanceof SocketException)) errors.add("spojenie: " + e);
                } finally {
                    conns.remove(c);
                    c.close();
                    active.decrementAndGet();
                }
            }, "fake-gw-conn");
            t.setDaemon(true);
            t.start();
        }
    }

    // ------------------------------------------------------------ jedno spojenie

    final class Conn {
        final Socket s;
        volatile OutputStream out;
        volatile byte[] key = LOCAL_KEY;
        /** Kľúč je vyjednaný (3.3 hneď po pripojení) a dá sa posielať šifrovane. */
        volatile boolean ready;

        Conn(Socket s) {
            this.s = s;
        }

        void close() {
            try {
                s.close();
            } catch (IOException ignored) {
            }
        }

        void sendQuiet(int seq, int cmd, String json) {
            sendQuiet(seq, cmd, json.getBytes(StandardCharsets.UTF_8), 0);
        }

        void sendQuiet(int seq, int cmd, byte[] content, int rc) {
            try {
                send(seq, cmd, content, false, rc);
            } catch (Exception ignored) {
            }
        }

        void run() throws Exception {
            DataInputStream in = new DataInputStream(s.getInputStream());
            out = s.getOutputStream();
            byte[] remoteNonce = new byte[16];
            new SecureRandom().nextBytes(remoteNonce);
            byte[] localNonce = null;
            ready = ver.equals("3.3");
            while (true) {
                int prefix = in.readInt();
                int seq, cmd;
                byte[] plain;
                if (prefix == 0x55AA) {
                    if (ver.equals("3.5")) throw new IOException("3.5 brána dostala 55AA");
                    seq = in.readInt();
                    cmd = in.readInt();
                    int len = in.readInt();
                    byte[] body = new byte[len];
                    in.readFully(body);
                    int tail = ver.equals("3.3") ? 4 : 32;
                    byte[] payload = Arrays.copyOfRange(body, 0, len - tail - 4);
                    byte[] head = ByteBuffer.allocate(16 + payload.length).putInt(prefix).putInt(seq).putInt(cmd).putInt(len).put(payload).array();
                    if (tail == 4) {
                        CRC32 c = new CRC32();
                        c.update(head);
                        if ((int) c.getValue() != ByteBuffer.wrap(body, len - 8, 4).getInt()) throw new IOException("CRC");
                        if (payload.length > 15 && payload[0] == '3') payload = Arrays.copyOfRange(payload, 15, payload.length);
                        plain = payload.length == 0 ? new byte[0] : dec(key, payload);
                    } else {
                        if (!MessageDigest.isEqual(hmac(key, head), Arrays.copyOfRange(body, len - 36, len - 4))) throw new IOException("HMAC");
                        plain = payload.length == 0 ? new byte[0] : dec(key, payload);
                        if (plain.length > 15 && plain[0] == '3' && plain[1] == '.') plain = Arrays.copyOfRange(plain, 15, plain.length);
                    }
                } else if (prefix == 0x6699) {
                    if (!ver.equals("3.5")) throw new IOException("6699 pri verzii " + ver);
                    byte[] aad = new byte[14];
                    in.readFully(aad);
                    ByteBuffer ab = ByteBuffer.wrap(aad);
                    ab.getShort();
                    seq = ab.getInt();
                    cmd = ab.getInt();
                    int len = ab.getInt();
                    byte[] body = new byte[len + 4];
                    in.readFully(body);
                    Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
                    c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, Arrays.copyOfRange(body, 0, 12)));
                    c.updateAAD(aad);
                    plain = c.doFinal(body, 12, len - 12);
                    if (plain.length > 15 && plain[0] == '3' && plain[1] == '.') plain = Arrays.copyOfRange(plain, 15, plain.length);
                } else {
                    throw new IOException("prefix " + Integer.toHexString(prefix));
                }

                if (cmd == 3) {
                    localNonce = plain;
                    send(seq, 4, cat(remoteNonce, hmac(LOCAL_KEY, localNonce)), true);
                    continue;
                }
                if (cmd == 5) {
                    if (!MessageDigest.isEqual(plain, hmac(LOCAL_KEY, remoteNonce))) throw new IOException("finish hmac");
                    byte[] x = new byte[16];
                    for (int i = 0; i < 16; i++) x[i] = (byte) (localNonce[i] ^ remoteNonce[i]);
                    if (ver.equals("3.4")) {
                        Cipher c = Cipher.getInstance("AES/ECB/NoPadding");
                        c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(LOCAL_KEY, "AES"));
                        key = c.doFinal(x);
                    } else {
                        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
                        c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(LOCAL_KEY, "AES"), new GCMParameterSpec(128, Arrays.copyOfRange(localNonce, 0, 12)));
                        key = Arrays.copyOf(c.doFinal(x), 16);
                    }
                    ready = true;
                    continue;
                }
                if (!ready) throw new IOException("príkaz pred vyjednaním kľúča");
                String json = new String(plain, StandardCharsets.UTF_8);
                requests.add(cmd + ":" + json);
                handle(seq, cmd, json);
            }
        }

        private void handle(int seq, int cmd, String json) throws Exception {
            Matcher cm = CID.matcher(json);
            String cid = cm.find() ? cm.group(1) : "";
            boolean v33 = ver.equals("3.3");
            if (cmd == 0x0A || cmd == 0x10) {
                if (v33 != (cmd == 0x0A)) errors.add("zlý príkaz dotazu " + cmd + " pre " + ver);
                if (!cid.isEmpty()) {
                    if (v33 && !json.contains("\"t\":")) errors.add("3.3 dotaz bez t: " + json);
                    if (!v33 && !json.equals("{\"cid\":\"" + cid + "\"}")) errors.add(ver + " dotaz má iný tvar: " + json);
                }
                Map<String, String> m = state.get(cid);
                if (m == null) {
                    send(seq, cmd, "json obj data unvalid".getBytes(StandardCharsets.UTF_8), false);
                    return;
                }
                if (sleeping.contains(cid)) return; // spiace podzariadenie: brána mlčí
                if (noiseBeforeReply) {
                    for (String other : state.keySet()) {
                        if (!other.equals(cid) && !sleeping.contains(other)) {
                            send(0, 0x08, status(other, dpsText(state.get(other))).getBytes(StandardCharsets.UTF_8), false);
                            break;
                        }
                    }
                }
                if (partialBeforeReply && !m.isEmpty()) {
                    Map.Entry<String, String> first = new java.util.TreeMap<>(m).firstEntry();
                    Map<String, String> one = new java.util.TreeMap<>();
                    one.put(first.getKey(), first.getValue());
                    send(0, 0x08, status(cid, dpsText(one)).getBytes(StandardCharsets.UTF_8), false);
                }
                if (queryReplyDelayMs > 0) {
                    Thread.sleep(queryReplyDelayMs);
                }
                send(seq, replyAsStatus ? 0x08 : cmd, status(cid, dpsText(m)).getBytes(StandardCharsets.UTF_8), false);
            } else if (cmd == 0x07 || cmd == 0x0D) {
                if (v33 != (cmd == 0x07)) errors.add("zlý príkaz nastavenia " + cmd + " pre " + ver);
                if (!v33 && !(json.contains("\"protocol\":5") && json.contains("\"data\":{\"cid\":\"" + cid + "\",\"ctype\":0,\"dps\":")))
                    errors.add(ver + " príkaz má iný tvar: " + json);
                controls.incrementAndGet();
                Matcher dm = DPS.matcher(json);
                Map<String, String> m = state.get(cid);
                int rc = controlRetcode;
                String applied = null;
                if (rc == 0 && m != null && dm.find()) {
                    applied = dm.group(1);
                    Matcher p = PAIR.matcher(applied);
                    while (p.find()) m.put(p.group(1), p.group(2)); // najprv uplatniť zmenu, až potom potvrdiť
                }
                boolean report = applied != null && reportControl;
                if (report && reportBeforeAck) broadcast(cid, applied);
                if (ackControl) {
                    byte[] body = rc == 0 ? new byte[0] : controlErrorBody.getBytes(StandardCharsets.UTF_8);
                    long delay = ackDelayMs;
                    if (delay > 0) {
                        Thread t = new Thread(() -> {
                            try {
                                Thread.sleep(delay);
                            } catch (InterruptedException ignored) {
                            }
                            sendQuiet(seq, cmd, body, rc);
                        }, "fake-gw-late-ack");
                        t.setDaemon(true);
                        t.start();
                    } else {
                        send(seq, cmd, body, false, rc);
                    }
                }
                if (report && !reportBeforeAck) broadcast(cid, applied); // brána ohlási zmenu všetkým
            } else if (cmd == 0x09) {
                send(seq, cmd, new byte[0], false);
            } else if (cmd == 0x12) {
                send(seq, cmd, new byte[0], false);
            } else if (cmd == 0x40) {
                StringBuilder on = new StringBuilder(), off = new StringBuilder();
                for (String c : new TreeSet<>(state.keySet())) {
                    StringBuilder b = sleeping.contains(c) ? off : on;
                    if (b.length() > 0) b.append(',');
                    b.append('"').append(c).append('"');
                }
                send(seq, cmd, ("{\"data\":{\"online\":[" + on + "],\"offline\":[" + off + "],\"nearby\":[]},\"reqType\":\"subdev_online_stat_query\"}")
                        .getBytes(StandardCharsets.UTF_8), false);
            } else {
                errors.add("neznámy príkaz " + cmd);
            }
        }

        void send(int seq, int cmd, byte[] content, boolean neg) throws Exception {
            send(seq, cmd, content, neg, 0);
        }

        synchronized void send(int seq, int cmd, byte[] content, boolean neg, int rc) throws Exception {
            byte[] retcode = ByteBuffer.allocate(4).putInt(rc).array();
            if (ver.equals("3.5")) {
                byte[] pt = cat(retcode, content);
                byte[] iv = new byte[12];
                new SecureRandom().nextBytes(iv);
                ByteBuffer ab = ByteBuffer.allocate(14);
                ab.putShort((short) 0).putInt(seq).putInt(cmd).putInt(12 + pt.length + 16);
                Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
                c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, iv));
                c.updateAAD(ab.array());
                out.write(cat(ByteBuffer.allocate(4).putInt(0x6699).array(), ab.array(), iv, c.doFinal(pt), ByteBuffer.allocate(4).putInt(0x9966).array()));
            } else {
                byte[] enc = content.length == 0 ? new byte[0] : enc(key, content);
                byte[] payload = cat(retcode, enc);
                int tail = ver.equals("3.3") ? 4 : 32;
                ByteBuffer b = ByteBuffer.allocate(16 + payload.length + tail + 4);
                b.putInt(0x55AA).putInt(seq).putInt(cmd).putInt(payload.length + tail + 4).put(payload);
                byte[] head = Arrays.copyOf(b.array(), b.position());
                if (tail == 4) {
                    CRC32 c = new CRC32();
                    c.update(head);
                    b.putInt((int) c.getValue());
                } else {
                    b.put(hmac(key, head));
                }
                b.putInt(0xAA55);
                out.write(b.array());
            }
            out.flush();
        }
    }

    static byte[] hmac(byte[] k, byte[] d) throws Exception {
        Mac m = Mac.getInstance("HmacSHA256");
        m.init(new SecretKeySpec(k, "HmacSHA256"));
        return m.doFinal(d);
    }

    static byte[] enc(byte[] k, byte[] d) throws Exception {
        Cipher c = Cipher.getInstance("AES/ECB/PKCS5Padding");
        c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(k, "AES"));
        return c.doFinal(d);
    }

    static byte[] dec(byte[] k, byte[] d) throws Exception {
        Cipher c = Cipher.getInstance("AES/ECB/PKCS5Padding");
        c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(k, "AES"));
        return c.doFinal(d);
    }

    static byte[] cat(byte[]... a) throws IOException {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        for (byte[] x : a) o.write(x);
        return o.toByteArray();
    }
}
