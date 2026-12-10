import java.io.*;
import java.net.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import java.util.regex.*;
import java.util.zip.CRC32;
import javax.crypto.*;
import javax.crypto.spec.*;
import javax.net.SocketFactory;
import sk.domov.ovladanie.tuya.TuyaDevice;

/** Simulované Tuya zariadenie (strana zariadenia napísaná samostatne od klienta). */
public class MockTest {
    static final byte[] LOCAL_KEY = "0123456789abcdef".getBytes();
    static volatile boolean state = false;
    /** Po odpovedi na stav pošle o chvíľu samo hlásenie zmeny (test sledovania zmien). */
    static volatile boolean pushOnQuery = false;

    static byte[] statusJson(String ver, String dps) {
        return (ver.equals("3.3") ? "{\"devId\":\"dev123\",\"dps\":" + dps + ",\"t\":1}"
                : "{\"protocol\":4,\"t\":1,\"data\":{\"dps\":" + dps + "}}").getBytes();
    }

    static byte[] hmac(byte[] k, byte[] d) throws Exception {
        Mac m = Mac.getInstance("HmacSHA256"); m.init(new SecretKeySpec(k, "HmacSHA256")); return m.doFinal(d);
    }
    static byte[] ecbEnc(byte[] k, byte[] d) throws Exception {
        Cipher c = Cipher.getInstance("AES/ECB/PKCS5Padding"); c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(k, "AES")); return c.doFinal(d);
    }
    static byte[] ecbDec(byte[] k, byte[] d) throws Exception {
        Cipher c = Cipher.getInstance("AES/ECB/PKCS5Padding"); c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(k, "AES")); return c.doFinal(d);
    }
    static byte[] ecbRaw(byte[] k, byte[] d) throws Exception {
        Cipher c = Cipher.getInstance("AES/ECB/NoPadding"); c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(k, "AES")); return c.doFinal(d);
    }
    static byte[] cat(byte[]... a) throws Exception {
        ByteArrayOutputStream o = new ByteArrayOutputStream(); for (byte[] x : a) o.write(x); return o.toByteArray();
    }
    static byte[] xor(byte[] a, byte[] b) { byte[] r = new byte[16]; for (int i = 0; i < 16; i++) r[i] = (byte) (a[i] ^ b[i]); return r; }

    static void serve(ServerSocket ss, String ver) throws Exception {
        try (Socket s = ss.accept()) {
            DataInputStream in = new DataInputStream(s.getInputStream());
            OutputStream out = s.getOutputStream();
            byte[] key = LOCAL_KEY;
            byte[] remoteNonce = new byte[16];
            new SecureRandom().nextBytes(remoteNonce);
            byte[] localNonce = null;
            while (true) {
                int prefix;
                try { prefix = in.readInt(); } catch (EOFException e) { return; }
                int seq, cmd; byte[] plain; // plain = dešifrovaný payload po retcode
                if (prefix == 0x000055AA) {
                    seq = in.readInt(); cmd = in.readInt(); int len = in.readInt();
                    byte[] body = new byte[len]; in.readFully(body);
                    int tail = ver.equals("3.3") ? 4 : 32;
                    byte[] payload = Arrays.copyOfRange(body, 0, len - tail - 4);
                    byte[] head = ByteBuffer.allocate(16 + payload.length).putInt(prefix).putInt(seq).putInt(cmd).putInt(len).put(payload).array();
                    if (tail == 4) {
                        CRC32 c = new CRC32(); c.update(head);
                        if ((int) c.getValue() != ByteBuffer.wrap(body, len - 8, 4).getInt()) throw new RuntimeException("CRC");
                        if (payload.length > 15 && payload[0] == '3') payload = Arrays.copyOfRange(payload, 15, payload.length);
                        plain = ecbDec(key, payload);
                    } else {
                        if (!MessageDigest.isEqual(hmac(key, head), Arrays.copyOfRange(body, len - 36, len - 4))) throw new RuntimeException("HMAC");
                        plain = ecbDec(key, payload);
                        if (plain.length > 15 && plain[0] == '3' && plain[1] == '.') plain = Arrays.copyOfRange(plain, 15, plain.length);
                    }
                } else if (prefix == 0x00006699) {
                    byte[] aad = new byte[14]; in.readFully(aad);
                    ByteBuffer ab = ByteBuffer.wrap(aad); ab.getShort(); seq = ab.getInt(); cmd = ab.getInt(); int len = ab.getInt();
                    byte[] body = new byte[len + 4]; in.readFully(body);
                    Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
                    c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, Arrays.copyOfRange(body, 0, 12)));
                    c.updateAAD(aad);
                    plain = c.doFinal(body, 12, len - 12);
                    if (plain.length > 15 && plain[0] == '3' && plain[1] == '.') plain = Arrays.copyOfRange(plain, 15, plain.length);
                } else throw new RuntimeException("prefix " + Integer.toHexString(prefix));

                byte[] reply; int rcmd = cmd; // reply = nešifrovaný obsah (bez retcode)
                if (cmd == 3) { // negotiation start
                    localNonce = plain;
                    reply = cat(remoteNonce, hmac(LOCAL_KEY, localNonce)); rcmd = 4;
                    send(out, ver, seq, rcmd, reply, key, true);
                    continue;
                } else if (cmd == 5) { // finish
                    if (!MessageDigest.isEqual(plain, hmac(LOCAL_KEY, remoteNonce))) throw new RuntimeException("finish hmac");
                    if (ver.equals("3.4")) key = ecbRaw(LOCAL_KEY, xor(localNonce, remoteNonce));
                    else {
                        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
                        c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(LOCAL_KEY, "AES"), new GCMParameterSpec(128, Arrays.copyOfRange(localNonce, 0, 12)));
                        key = Arrays.copyOf(c.doFinal(xor(localNonce, remoteNonce)), 16);
                    }
                    continue;
                }
                String json = new String(plain, StandardCharsets.UTF_8);
                if (cmd == 0x0A || cmd == 0x10) {
                    if (!json.contains("\"gwId\":\"dev123\"")) throw new RuntimeException("query json " + json);
                    String dps = "{\"1\":" + state + ",\"2\":100}";
                    reply = (ver.equals("3.3") ? "{\"devId\":\"dev123\",\"dps\":" + dps + "}"
                            : "{\"protocol\":4,\"t\":1,\"data\":{\"dps\":" + dps + "}}").getBytes();
                    send(out, ver, seq, cmd, reply, key, false);
                    if (pushOnQuery) {
                        Thread.sleep(300);
                        send(out, ver, 0, 0x08, statusJson(ver, "{\"20\":false}"), key, false);
                    }
                } else if (cmd == 0x12) { // UPDATEDPS: prázdne potvrdenie a potom hlásenie vyžiadaných DP
                    if (!json.contains("\"dpId\":[51")) throw new RuntimeException("updatedps json " + json);
                    send(out, ver, seq, cmd, new byte[0], key, false);
                    send(out, ver, 0, 0x08, statusJson(ver, "{\"51\":\"AAcAeAPoA+gALQAA\"}"), key, false);
                } else if (cmd == 0x09) { // heartbeat
                    send(out, ver, seq, cmd, new byte[0], key, false);
                } else if (cmd == 0x07 || cmd == 0x0D) {
                    Matcher m = Pattern.compile("\"dps\":\\{\"1\":(true|false)\\}").matcher(json);
                    if (!m.find()) throw new RuntimeException("control json " + json);
                    state = Boolean.parseBoolean(m.group(1));
                    send(out, ver, seq, cmd, new byte[0], key, false);
                } else throw new RuntimeException("cmd " + cmd);
            }
        }
    }

    static void send(OutputStream out, String ver, int seq, int cmd, byte[] content, byte[] key, boolean neg) throws Exception {
        byte[] retcode = new byte[4];
        if (ver.equals("3.5")) {
            byte[] pt = cat(retcode, content);
            byte[] iv = new byte[12]; new SecureRandom().nextBytes(iv);
            int length = 12 + pt.length + 16;
            ByteBuffer ab = ByteBuffer.allocate(14); ab.putShort((short) 0).putInt(seq).putInt(cmd).putInt(length);
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, iv));
            c.updateAAD(ab.array());
            out.write(cat(ByteBuffer.allocate(4).putInt(0x6699).array(), ab.array(), iv, c.doFinal(pt), ByteBuffer.allocate(4).putInt(0x9966).array()));
        } else {
            byte[] enc = content.length == 0 ? new byte[0] : ecbEnc(key, content);
            byte[] payload = cat(retcode, enc);
            int tail = ver.equals("3.3") ? 4 : 32;
            ByteBuffer b = ByteBuffer.allocate(16 + payload.length + tail + 4);
            b.putInt(0x55AA).putInt(seq).putInt(cmd).putInt(payload.length + tail + 4).put(payload);
            byte[] head = Arrays.copyOf(b.array(), b.position());
            if (tail == 4) { CRC32 c = new CRC32(); c.update(head); b.putInt((int) c.getValue()); } else b.put(hmac(key, head));
            b.putInt(0xAA55);
            out.write(b.array());
        }
        out.flush();
    }

    public static void main(String[] args) throws Exception {
        int failures = 0;
        for (String ver : new String[]{"3.3", "3.4", "3.5"}) {
            try (ServerSocket ss = new ServerSocket(0)) {
                final int port = ss.getLocalPort();
                Thread t = new Thread(() -> {
                    for (int i = 0; i < 4; i++) { // 4 spojenia: query, set, query, set
                        try { serve(ss, ver); } catch (Exception e) { e.printStackTrace(); return; }
                    }
                });
                t.setDaemon(true); t.start();
                state = false;
                TuyaDevice d = new TuyaDevice("127.0.0.1", port, "dev123", "0123456789abcdef", ver, SocketFactory.getDefault());
                String q1 = d.query();
                d.setDps("{\"1\":true}");
                String q2 = d.query();
                d.setDps("{\"1\":false}");
                boolean ok = q1.contains("\"1\":false") && q2.contains("\"1\":true") && !state;
                System.out.println(ver + ": " + (ok ? "OK" : "CHYBA") + "  q1=" + q1 + "  q2=" + q2);
                if (!ok) failures++;
            } catch (Exception e) {
                e.printStackTrace(); failures++;
                System.out.println(ver + ": CHYBA " + e);
            }
        }
        // vyžiadanie skrytých DP (UPDATEDPS) a sledovanie zmien
        for (String ver : new String[]{"3.3", "3.4", "3.5"}) {
            try (ServerSocket ss = new ServerSocket(0)) {
                Thread t = new Thread(() -> {
                    for (int i = 0; i < 2; i++) {
                        try { serve(ss, ver); } catch (Exception e) { e.printStackTrace(); return; }
                    }
                });
                t.setDaemon(true); t.start();
                pushOnQuery = false;
                TuyaDevice d = new TuyaDevice("127.0.0.1", ss.getLocalPort(), "dev123", "0123456789abcdef", ver, null);
                java.util.List<String> frames = d.queryWithExtra(new int[][]{{51, 52, 53}}, 1500, true);
                boolean ok1 = frames.size() == 2 && frames.get(0).contains("\"2\":100") && frames.get(1).contains("AAcAeAPoA+gALQAA");
                System.out.println(ver + " UPDATEDPS: " + (ok1 ? "OK" : "CHYBA " + frames));
                if (!ok1) failures++;
                pushOnQuery = true;
                java.util.List<String> got = new java.util.ArrayList<>();
                long t0 = System.currentTimeMillis();
                d.monitor(null, 4000, new TuyaDevice.MonitorListener() {
                    public void onFrame(int cmd, int retcode, String text) { synchronized (got) { got.add(cmd + ":" + text); } }
                    public void onInfo(String message) { }
                }, () -> { synchronized (got) { return got.size() >= 2; } });
                pushOnQuery = false;
                boolean ok2 = got.size() >= 2 && got.get(1).startsWith("8:") && got.get(1).contains("\"20\":false")
                        && System.currentTimeMillis() - t0 < 3500;
                System.out.println(ver + " sledovanie zmien: " + (ok2 ? "OK" : "CHYBA " + got));
                if (!ok2) failures++;
            } catch (Exception e) {
                e.printStackTrace(); failures++;
                System.out.println(ver + " UPDATEDPS/sledovanie: CHYBA " + e);
            }
        }
        // trvalé spojenie pre posuvníky: viac príkazov jedným spojením
        for (String ver : new String[]{"3.3", "3.4", "3.5"}) {
            try (ServerSocket ss = new ServerSocket(0)) {
                Thread t = new Thread(() -> { try { serve(ss, ver); } catch (Exception e) { e.printStackTrace(); } });
                t.setDaemon(true); t.start();
                state = false;
                TuyaDevice d = new TuyaDevice("127.0.0.1", ss.getLocalPort(), "dev123", "0123456789abcdef", ver, null);
                long t0 = System.currentTimeMillis();
                try (TuyaDevice.Live live = d.openLive()) {
                    live.set("{\"1\":true}");
                    boolean a = state;
                    live.set("{\"1\":false}");
                    boolean b = state;
                    live.set("{\"1\":true}");
                    boolean ok = a && !b && state && System.currentTimeMillis() - t0 < 1500;
                    System.out.println(ver + " trvalé spojenie (3 príkazy, " + (System.currentTimeMillis() - t0) + " ms): " + (ok ? "OK" : "CHYBA"));
                    if (!ok) failures++;
                }
            } catch (Exception e) {
                e.printStackTrace(); failures++;
                System.out.println(ver + " trvalé spojenie: CHYBA " + e);
            }
        }
        // zlý kľúč sa musí odhaliť
        try (ServerSocket ss = new ServerSocket(0)) {
            Thread t = new Thread(() -> { try { serve(ss, "3.4"); } catch (Exception ignored) { } });
            t.setDaemon(true); t.start();
            try {
                new TuyaDevice("127.0.0.1", ss.getLocalPort(), "dev123", "ZZZZZZZZZZZZZZZZ", "3.4", null).query();
                System.out.println("zlý kľúč: CHYBA (nezlyhalo)"); failures++;
            } catch (IOException e) {
                System.out.println("zlý kľúč: OK (" + e.getMessage() + ")");
            }
        }
        // nesúlad s protokolom (iná služba na IP, zlý kontrolný súčet) = ProtocolException; zavreté spojenie = EOFException.
        // Podľa toho appka pozná, že treba hľadať novú IP / kľúč / verziu, a nie len čakať.
        for (String ver : new String[]{"3.3", "3.4", "3.5"}) {
            for (int kind = 0; kind < 3; kind++) {
                final int k = kind;
                try (ServerSocket ss = new ServerSocket(0)) {
                    Thread t = new Thread(() -> {
                        try (Socket s = ss.accept()) {
                            s.getInputStream().read(new byte[512]); // prvý rámec od klienta
                            if (k == 2) return; // zatvorí spojenie bez odpovede
                            ByteBuffer b = ByteBuffer.allocate(256);
                            if (k == 0) {
                                b.putInt(0xDEADBEEF).put(new byte[60]); // celkom iný formát (iné zariadenie / služba)
                            } else {
                                int tail = ver.equals("3.3") ? 4 : 32;
                                int payload = ver.equals("3.3") ? 16 : 48;
                                b.putInt(0x000055AA).putInt(1).putInt(ver.equals("3.3") ? 0x0A : 0x04).putInt(payload + tail + 4);
                                byte[] junk = new byte[payload + tail];
                                Arrays.fill(junk, (byte) 0x5A); // kontrolný súčet nesedí
                                b.put(junk).putInt(0x0000AA55);
                            }
                            s.getOutputStream().write(Arrays.copyOf(b.array(), b.position()));
                            s.getOutputStream().flush();
                            Thread.sleep(300);
                        } catch (Exception ignored) { }
                    });
                    t.setDaemon(true); t.start();
                    String what = ver + (k == 0 ? " iný formát" : k == 1 ? " zlý súčet" : " zavreté spojenie");
                    try {
                        new TuyaDevice("127.0.0.1", ss.getLocalPort(), "dev123", "0123456789abcdef", ver, null).query();
                        System.out.println(what + ": CHYBA (nezlyhalo)"); failures++;
                    } catch (TuyaDevice.ProtocolException e) {
                        boolean ok = k != 2;
                        System.out.println(what + " -> ProtocolException: " + (ok ? "OK" : "CHYBA") + " (" + e.getMessage() + ")");
                        if (!ok) failures++;
                    } catch (EOFException e) {
                        boolean ok = k == 2;
                        System.out.println(what + " -> EOFException: " + (ok ? "OK" : "CHYBA") + " (" + e.getMessage() + ")");
                        if (!ok) failures++;
                    } catch (IOException e) {
                        System.out.println(what + ": CHYBA zlý typ " + e.getClass().getSimpleName() + " (" + e.getMessage() + ")"); failures++;
                    }
                }
            }
        }
        System.exit(failures == 0 ? 0 : 1);
    }
}
