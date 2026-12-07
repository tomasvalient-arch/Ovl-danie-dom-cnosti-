package sk.domov.ovladanie.tuya;

import java.util.*;

/**
 * Klient TuyaDevice proti falošnej Zigbee bráne vo verziách 3.3, 3.4 a 3.5 (FakeGateway): dotaz s cid, príkaz
 * (3.4/3.5 CONTROL_NEW s data.cid a ctype 0), hlásenia iných podzariadení medzi odpoveďami, sledovanie vlastných
 * hlásení, zoznam podzariadení, neznáme a spiace podzariadenie. Zariadenia ako u Tomáša: stmievač (1 vypínač,
 * 2 jas 10–1000, 3 min. jas), 3-násobný vypínač s radarom (1–3 vypínače, 101 prítomnosť).
 */
public class GatewayVersionsTest {
    static int failures = 0;

    static void check(String name, boolean ok, String detail) {
        System.out.println((ok ? "OK     " : "CHYBA  ") + name + (ok ? "" : "  -> " + detail));
        if (!ok) failures++;
    }

    static TuyaDevice dev(FakeGateway gw, String cid) {
        return new TuyaDevice("127.0.0.1", gw.port(), "gw1", "0123456789abcdef", gw.ver, null, cid);
    }

    static final class Rec implements TuyaDevice.LinkListener {
        final List<String> frames = Collections.synchronizedList(new ArrayList<>());
        final java.util.concurrent.atomic.AtomicInteger ups = new java.util.concurrent.atomic.AtomicInteger();

        public void onFrame(String cid, int cmd, int retcode, String text) {
            frames.add(cid + "|" + text);
        }

        public void onLink(boolean up, String info) {
            if (up) ups.incrementAndGet();
        }

        boolean has(String cid, String part) {
            synchronized (frames) {
                return frames.stream().anyMatch(f -> f.startsWith(cid + "|") && f.contains(part));
            }
        }
    }

    static boolean waitFor(long ms, java.util.function.BooleanSupplier c) throws InterruptedException {
        long end = System.currentTimeMillis() + ms;
        while (System.currentTimeMillis() < end) {
            if (c.getAsBoolean()) return true;
            Thread.sleep(50);
        }
        return c.getAsBoolean();
    }

    /** Trvalé spojenie s bránou (Link): jedno spojenie na všetko, hlásenia podľa cid, spiaci senzor, výpadok. */
    static void linkTests(String v, FakeGateway gw) throws Exception {
        TuyaDevice gwDev = dev(gw, "");
        Rec rec = new Rec();
        try (TuyaDevice.Link link = gwDev.openLink(rec)) {
            check(v + "link: pripojí sa", waitFor(4000, link::isUp) && waitFor(3000, () -> rec.ups.get() == 1), "ups=" + rec.ups.get());
            String st = link.queryAwait("dim01", 3000);
            check(v + "link: stav stmievača cez trvalé spojenie", st.contains("\"2\":750") && TuyaDevice.cidOf(st).equals("dim01"), st);
            // dve obrazovky naraz (detail + obnovenie zoznamu) čakajú na to isté podzariadenie
            String[] both = new String[2];
            Thread t1 = new Thread(() -> { try { both[0] = link.queryAwait("dim01", 3000); } catch (Exception e) { both[0] = "chyba " + e; } });
            Thread t2 = new Thread(() -> { try { both[1] = link.queryAwait("dim01", 3000); } catch (Exception e) { both[1] = "chyba " + e; } });
            t1.start(); t2.start(); t1.join(); t2.join();
            check(v + "link: dva súčasné dotazy na to isté cid dostanú odpoveď oba", both[0] != null && both[0].contains("dim01") && both[1] != null && both[1].contains("dim01"), Arrays.toString(both));
            link.set("sw03", "{\"1\":false}");
            check(v + "link: príkaz vypínaču + hlásenie zmeny s jeho cid",
                    waitFor(2000, () -> "false".equals(gw.value("sw03", "1")) && rec.has("sw03", "\"1\":false")), rec.frames.toString());
            gw.push("sw03", "\"101\":\"presence\"");
            gw.push("dim01", "\"2\":120");
            check(v + "link: hlásenia (radar, jas) prídu s cid podzariadenia",
                    waitFor(2000, () -> rec.has("sw03", "presence") && rec.has("dim01", "\"2\":120")), rec.frames.toString());
            boolean timeout = false;
            try {
                link.queryAwait("door01", 700);
            } catch (java.net.SocketTimeoutException e) {
                timeout = true;
            }
            check(v + "link: spiaci senzor = timeout, spojenie ostáva", timeout && link.isUp(), "");
            check(v + "link: telefón drží u brány jedno spojenie", gw.openConnections() == 1, "spojení: " + gw.openConnections());
            gw.dropAll();
            check(v + "link: po výpadku sa sám znova pripojí", waitFor(6000, () -> rec.ups.get() == 2 && link.isUp()), "ups=" + rec.ups.get());
            check(v + "link: po opätovnom pripojení funguje", link.queryAwait("dim01", 3000).contains("dim01"), "");
        }
        check(v + "link: po zatvorení žiadne spojenie", waitFor(2000, () -> gw.openConnections() == 0), "spojení: " + gw.openConnections());
    }


    static Integer setAwait(TuyaDevice.Link link, String cid, String dps, long ms) throws Exception {
        return link.setAwait(cid, dps, ms);
    }

    /** Potvrdenie príkazu cez trvalé spojenie: prijatý, odmietnutý, bez potvrdenia, oneskorené, výpadok, súbeh. */
    static void ackTests(String v, FakeGateway gw) throws Exception {
        gw.ackControl = true;
        gw.reportControl = true;
        gw.controlRetcode = 0;
        gw.controlErrorBody = "";
        gw.ackDelayMs = 0;
        Rec rec = new Rec();
        try (TuyaDevice.Link link = dev(gw, "").openLink(rec)) {
            check(v + "ack: pripojí sa", waitFor(4000, link::isUp) && waitFor(3000, () -> rec.ups.get() == 1), "");

            // prijatý príkaz: kód 0 a hodnota je už uplatnená, keď sa volanie vráti
            long t0 = System.currentTimeMillis();
            Integer ok = setAwait(link, "dim01", "{\"2\":640}", 2000);
            check(v + "ack: prijatý príkaz vráti 0 a stav je už zmenený", ok != null && ok == 0 && "640".equals(gw.value("dim01", "2")) && System.currentTimeMillis() - t0 < 1000,
                    ok + " / " + gw.value("dim01", "2"));
            check(v + "ack: hlásenie zmeny prišlo aj poslucháčovi", waitFor(2000, () -> rec.has("dim01", "\"2\":640")), rec.frames.toString());

            // odmietnutý príkaz (prázdne telo aj text chyby): kód chyby, stav sa nezmení, spojenie ostáva
            setAwait(link, "sw03", "{\"1\":true}", 2000); // známy východiskový stav
            check(v + "ack: východiskový stav vypínača je zapnutý", "true".equals(gw.value("sw03", "1")), String.valueOf(gw.value("sw03", "1")));
            gw.controlRetcode = 1;
            Integer rej = setAwait(link, "sw03", "{\"1\":false}", 2000);
            check(v + "ack: odmietnutý príkaz vráti kód chyby a nič nezmení", rej != null && rej == 1 && "true".equals(gw.value("sw03", "1")), rej + " / " + gw.value("sw03", "1"));
            gw.controlErrorBody = "json obj data unvalid";
            Integer rej2 = setAwait(link, "sw03", "{\"1\":false}", 2000);
            check(v + "ack: odmietnutie s textom chyby vráti kód chyby", rej2 != null && rej2 == 1 && "true".equals(gw.value("sw03", "1")), String.valueOf(rej2));
            check(v + "ack: po odmietnutí spojenie žije", link.isUp(), "");
            gw.controlRetcode = 0;
            gw.controlErrorBody = "";
            Integer again = setAwait(link, "sw03", "{\"1\":false}", 2000);
            check(v + "ack: po odmietnutí ďalší príkaz prejde", again != null && again == 0 && "false".equals(gw.value("sw03", "1")), again + " / " + gw.value("sw03", "1"));

            // brána nepotvrdzuje, ale hlási zmenu: stačí hlásenie s nastavenou hodnotou
            gw.ackControl = false;
            t0 = System.currentTimeMillis();
            Integer viaReport = setAwait(link, "sw03", "{\"2\":true}", 2000);
            check(v + "ack: bez potvrdenia stačí hlásenie zmeny (rýchlo)", viaReport != null && viaReport == 0 && System.currentTimeMillis() - t0 < 1000,
                    viaReport + " za " + (System.currentTimeMillis() - t0) + " ms");

            // brána nepotvrdzuje ani nehlási: null po vypršaní, príkaz ale prešiel; po dvoch takých sa čaká krátko
            gw.reportControl = false;
            t0 = System.currentTimeMillis();
            Integer none1 = setAwait(link, "sw03", "{\"3\":true}", 600);
            long d1 = System.currentTimeMillis() - t0;
            Integer none2 = setAwait(link, "sw03", "{\"3\":false}", 600);
            t0 = System.currentTimeMillis();
            Integer none3 = setAwait(link, "sw03", "{\"3\":true}", 2000);
            long d3 = System.currentTimeMillis() - t0;
            check(v + "ack: bez potvrdenia aj hlásenia vráti null (príkaz prešiel)", none1 == null && none2 == null && none3 == null && "true".equals(gw.value("sw03", "3")),
                    none1 + "," + none2 + "," + none3 + " / " + gw.value("sw03", "3"));
            check(v + "ack: prvý bez potvrdenia čaká celý čas, po dvoch už len ~0,4 s", d1 >= 550 && d3 < 1200, "d1=" + d1 + " d3=" + d3);

            // oneskorené potvrdenie nesmie zmiasť ďalší príkaz (páruje sa podľa poradového čísla)
            gw.ackControl = true;
            gw.reportControl = false;
            gw.ackDelayMs = 700;
            Integer late = setAwait(link, "dim01", "{\"2\":100}", 200);
            gw.ackDelayMs = 0;
            gw.controlRetcode = 1;
            Integer next = setAwait(link, "dim01", "{\"2\":200}", 2000);
            check(v + "ack: staré potvrdenie sa nepripíše ďalšiemu príkazu (nový je odmietnutý)", late == null && next != null && next == 1, late + " / " + next);
            Thread.sleep(900); // staré (dobré) potvrdenie medzitým dorazilo
            gw.controlRetcode = 0;
            Integer fine = setAwait(link, "dim01", "{\"2\":300}", 2000);
            check(v + "ack: po oneskorenom potvrdení ďalší príkaz prejde", fine != null && fine == 0 && "300".equals(gw.value("dim01", "2")), fine + " / " + gw.value("dim01", "2"));

            // dva príkazy naraz z rôznych vlákien idú po jednom a oba sa potvrdia
            gw.reportControl = true;
            Integer[] r = new Integer[2];
            Thread a = new Thread(() -> { try { r[0] = setAwait(link, "dim01", "{\"2\":410}", 3000); } catch (Exception e) { r[0] = -99; } });
            Thread b = new Thread(() -> { try { r[1] = setAwait(link, "sw03", "{\"1\":true}", 3000); } catch (Exception e) { r[1] = -99; } });
            a.start(); b.start(); a.join(); b.join();
            check(v + "ack: dva príkazy naraz, oba potvrdené", r[0] != null && r[0] == 0 && r[1] != null && r[1] == 0
                    && "410".equals(gw.value("dim01", "2")) && "true".equals(gw.value("sw03", "1")), Arrays.toString(r));

            check(v + "ack: neplatné cid sa odmietne bez odoslania", rejectsBadCid(link), "");

            // výpadok spojenia počas čakania: výnimka (volajúci zopakuje cez krátke spojenie), potom sa spojenie obnoví
            gw.ackControl = false;
            gw.reportControl = false;
            String[] outcome = new String[1];
            long[] took = new long[1];
            Thread w = new Thread(() -> {
                long s0 = System.currentTimeMillis();
                try {
                    outcome[0] = String.valueOf(setAwait(link, "dim01", "{\"2\":500}", 5000));
                } catch (java.io.IOException e) {
                    outcome[0] = "IOException";
                } catch (Exception e) {
                    outcome[0] = "iná chyba " + e;
                }
                took[0] = System.currentTimeMillis() - s0;
            });
            w.start();
            Thread.sleep(300);
            gw.dropAll();
            w.join(8000);
            check(v + "ack: výpadok počas čakania vyhodí IOException hneď (nečaká 5 s)", "IOException".equals(outcome[0]) && took[0] < 3000, outcome[0] + " za " + took[0] + " ms");
            gw.ackControl = true;
            gw.reportControl = true;
            check(v + "ack: spojenie sa po výpadku obnoví", waitFor(8000, () -> rec.ups.get() == 2 && link.isUp()), "ups=" + rec.ups.get());
            Integer after = setAwait(link, "dim01", "{\"2\":520}", 2000);
            check(v + "ack: po obnovení príkaz prejde", after != null && after == 0 && "520".equals(gw.value("dim01", "2")), String.valueOf(after));
        }
        // poradie ako u skutočných brán: najprv potvrdenie, potom hlásenie zmeny
        gw.reportBeforeAck = false;
        try (TuyaDevice.Link l3 = dev(gw, "").openLink(new Rec())) {
            check(v + "ack (potvrdenie pred hlásením): pripojí sa", waitFor(4000, l3::isUp), "");
            Integer o1 = setAwait(l3, "dim01", "{\"2\":700}", 2000);
            check(v + "ack (potvrdenie pred hlásením): prijatý príkaz vráti 0", o1 != null && o1 == 0 && "700".equals(gw.value("dim01", "2")), String.valueOf(o1));
            gw.controlRetcode = 1;
            Integer o2 = setAwait(l3, "dim01", "{\"2\":800}", 2000);
            gw.controlRetcode = 0;
            check(v + "ack (potvrdenie pred hlásením): odmietnutý príkaz vráti kód chyby", o2 != null && o2 == 1 && "700".equals(gw.value("dim01", "2")), String.valueOf(o2));
            Integer o3 = setAwait(l3, "dim01", "{\"2\":900}", 2000);
            check(v + "ack (potvrdenie pred hlásením): ďalší príkaz prejde", o3 != null && o3 == 0 && "900".equals(gw.value("dim01", "2")), String.valueOf(o3));
        } finally {
            gw.reportBeforeAck = true;
        }

        // zatvorenie spojenia počas čakania nenechá volajúceho čakať
        gw.ackControl = false;
        gw.reportControl = false;
        TuyaDevice.Link l2 = dev(gw, "").openLink(new Rec());
        check(v + "ack: druhé spojenie sa pripojí", waitFor(4000, l2::isUp), "");
        String[] out2 = new String[1];
        long[] took2 = new long[1];
        Thread w2 = new Thread(() -> {
            long s0 = System.currentTimeMillis();
            try {
                out2[0] = String.valueOf(setAwait(l2, "dim01", "{\"2\":600}", 5000));
            } catch (java.io.IOException e) {
                out2[0] = "IOException";
            } catch (Exception e) {
                out2[0] = "iná chyba " + e;
            }
            took2[0] = System.currentTimeMillis() - s0;
        });
        w2.start();
        Thread.sleep(300);
        l2.close();
        w2.join(8000);
        check(v + "ack: zatvorenie počas čakania vyhodí IOException hneď", "IOException".equals(out2[0]) && took2[0] < 3000, out2[0] + " za " + took2[0] + " ms");
        gw.ackControl = true;
        gw.reportControl = true;
    }


    static boolean hasAll(String text, String[] keys) {
        for (String k : keys) {
            if (!text.contains("\"" + k + "\"")) {
                return false;
            }
        }
        return true;
    }

    /**
     * Čítanie stavu podzariadenia cez krátke spojenie: hlásenie s jednou hodnotou, ktoré predbehne odpoveď,
     * nesmie byť výsledkom; brány, ktoré na dotaz odpovedajú hlásením, sa obslúžia po krátkom čakaní.
     */
    static void queryReplyTests(String v, FakeGateway gw) throws Exception {
        TuyaDevice sw = dev(gw, "sw03");
        String[] keys = gw.state.get("sw03").keySet().toArray(new String[0]);
        check(v + "dotaz: spínač má viac hodnôt (test dáva zmysel)", keys.length >= 2, String.valueOf(keys.length));
        try {
            gw.partialBeforeReply = true;
            long t0 = System.currentTimeMillis();
            String q1 = sw.query();
            long d1 = System.currentTimeMillis() - t0;
            check(v + "dotaz: čiastočné hlásenie nepredbehne skutočnú odpoveď", hasAll(q1, keys) && d1 < 1000, q1 + " za " + d1 + " ms");

            gw.queryReplyDelayMs = 500; // odpoveď príde až po hlásení, ale v čase čakania
            t0 = System.currentTimeMillis();
            String q2 = sw.query();
            long d2 = System.currentTimeMillis() - t0;
            check(v + "dotaz: pomalšia odpoveď po hlásení sa počká", hasAll(q2, keys) && d2 >= 450 && d2 < TuyaDevice.REPORT_GRACE_MS + 1500, q2 + " za " + d2 + " ms");
            gw.queryReplyDelayMs = 0;

            gw.partialBeforeReply = false;
            gw.replyAsStatus = true; // brána odpovedá hlásením (cmd 8), nie odpoveďou na dotaz
            t0 = System.currentTimeMillis();
            String q3 = sw.query();
            long d3 = System.currentTimeMillis() - t0;
            check(v + "dotaz: brána odpovedajúca hlásením sa obslúži po krátkom čakaní", hasAll(q3, keys) && d3 >= TuyaDevice.REPORT_GRACE_MS - 100 && d3 < 3500, q3 + " za " + d3 + " ms");

            gw.partialBeforeReply = true; // čiastočné hlásenie a potom úplné hlásenie: berie sa posledné
            String q4 = sw.query();
            check(v + "dotaz: pri odpovedi hlásením vyhrá posledné (úplné) hlásenie", hasAll(q4, keys), q4);
        } finally {
            gw.partialBeforeReply = false;
            gw.replyAsStatus = false;
            gw.queryReplyDelayMs = 0;
        }
        String q5 = sw.query();
        check(v + "dotaz: po vypnutí volieb sa čítanie správa ako predtým", hasAll(q5, keys), q5);
    }

    static boolean rejectsBadCid(TuyaDevice.Link link) throws Exception {
        try {
            link.setAwait("a\"b", "{\"1\":true}", 500);
            return false;
        } catch (IllegalArgumentException e) {
            return true;
        }
    }

    /** Pomocné: rozpoznanie hodnôt z príkazu (podľa nich sa pozná hlásenie, že príkaz prešiel). */
    static void pairsTest() {
        Map<String, String> m = TuyaDevice.pairsOf("{\"1\":true,\"2\":500,\"4\":\"led\",\"9\":-3,\"x\":1}");
        check("pairsOf: bool, číslo, text a záporné číslo", m.size() == 4 && "true".equals(m.get("1")) && "500".equals(m.get("2"))
                && "\"led\"".equals(m.get("4")) && "-3".equals(m.get("9")), m.toString());
        check("pairsOf: prázdne a null", TuyaDevice.pairsOf(null).isEmpty() && TuyaDevice.pairsOf("{}").isEmpty(), "");
    }

    /** Brána prijme len 1 spojenie: druhý telefón čaká s rastúcim odstupom a pripojí sa, keď sa miesto uvoľní. */
    static void limitTest(FakeGateway gw) throws Exception {
        gw.maxConnections = 1;
        Rec a = new Rec(), b = new Rec();
        TuyaDevice.Link la = dev(gw, "").openLink(a);
        check("[limit] prvý telefón sa pripojí", waitFor(4000, la::isUp) && waitFor(2000, () -> a.ups.get() == 1), "");
        TuyaDevice.Link lb = dev(gw, "").openLink(b);
        Thread.sleep(2500);
        check("[limit] druhý telefón je odmietnutý a čaká (nebúši)", b.ups.get() == 0 && gw.refused.get() >= 1 && gw.refused.get() <= 2,
                "odmietnuté=" + gw.refused.get());
        check("[limit] prvému spojenie ostáva", la.isUp() && la.queryAwait("dim01", 2000).contains("dim01"), "");
        la.close();
        check("[limit] po uvoľnení sa druhý pripojí sám", waitFor(12000, () -> b.ups.get() == 1), "odmietnuté=" + gw.refused.get());
        lb.close();
    }

    public static void main(String[] args) throws Exception {
        for (String ver : new String[]{"3.3", "3.4", "3.5"}) {
            String v = "[" + ver + "] ";
            try (FakeGateway gw = new FakeGateway(ver)) {
                gw.child("dim01", "\"1\":true,\"2\":500,\"3\":10,\"4\":\"led\"")
                        .child("sw03", "\"1\":true,\"2\":false,\"3\":false,\"101\":\"none\",\"102\":5")
                        .child("door01", "\"1\":false,\"2\":90");
                gw.sleeping.add("door01");

                TuyaDevice dim = dev(gw, "dim01");
                String q = dim.query();
                check(v + "dotaz stmievača vráti jeho hodnoty (cudzie hlásenie preskočí)",
                        q.contains("\"2\":500") && q.contains("dim01") && !q.contains("sw03"), q);

                dim.setDps("{\"2\":750}");
                check(v + "príkaz jasu dorazil na správne podzariadenie", "750".equals(gw.value("dim01", "2")), String.valueOf(gw.state));
                check(v + "príkaz má tvar podľa verzie", gw.requests.stream().anyMatch(r ->
                                ver.equals("3.3") ? r.startsWith("7:") && r.contains("\"cid\":\"dim01\"")
                                        : r.startsWith("13:") && r.contains("\"data\":{\"cid\":\"dim01\",\"ctype\":0,\"dps\":{\"2\":750}}")),
                        gw.requests.toString());

                TuyaDevice sw = dev(gw, "sw03");
                sw.setDps("{\"2\":true,\"3\":true}");
                check(v + "3-násobný vypínač: 2. a 3. okruh zapnutý, 1. nezmenený",
                        "true".equals(gw.value("sw03", "2")) && "true".equals(gw.value("sw03", "3")) && "true".equals(gw.value("sw03", "1")),
                        String.valueOf(gw.state.get("sw03")));
                String sq = sw.query();
                check(v + "radar: stav prítomnosti v dotaze", sq.contains("\"101\":\"none\"") && sq.contains("sw03"), sq);

                // sledovanie: vlastné hlásenia áno, cudzie nie
                List<String> got = Collections.synchronizedList(new ArrayList<>());
                Thread pusher = new Thread(() -> {
                    try {
                        Thread.sleep(500);
                        gw.push("dim01", "\"1\":false");
                        gw.push("sw03", "\"101\":\"presence\"");
                        Thread.sleep(150);
                        gw.push("sw03", "\"1\":false");
                    } catch (InterruptedException ignored) {
                    }
                });
                pusher.start();
                sw.monitor(null, 3000, new TuyaDevice.MonitorListener() {
                    public void onFrame(int cmd, int retcode, String text) {
                        got.add(text);
                    }

                    public void onInfo(String message) {
                    }
                }, () -> got.size() >= 3);
                pusher.join();
                check(v + "sledovanie vypínača: stav + 2 hlásenia, nič zo stmievača",
                        got.size() >= 3 && got.stream().anyMatch(t -> t.contains("\"101\":\"presence\"")) && got.stream().noneMatch(t -> t.contains("dim01")),
                        got.toString());

                List<String> sub = dim.subdevQuery(500);
                check(v + "zoznam podzariadení (online / offline)", sub.size() == 1 && sub.get(0).contains("\"offline\":[\"door01\"]"), sub.toString());

                String unknown = dev(gw, "nobody").query();
                check(v + "neznáme cid: brána vráti text bez hodnôt", !unknown.contains("dps"), unknown);

                long t0 = System.currentTimeMillis();
                boolean failed = false;
                try {
                    dev(gw, "door01").query();
                } catch (java.io.IOException e) {
                    failed = true;
                }
                check(v + "spiaci senzor: dotaz skončí chybou do ~5 s (appka nechá posledný stav)",
                        failed && System.currentTimeMillis() - t0 < 6000, "trvalo " + (System.currentTimeMillis() - t0) + " ms");

                linkTests(v, gw);
                ackTests(v, gw);
                queryReplyTests(v, gw);
                check(v + "brána nehlási chyby tvaru požiadaviek", gw.errors.isEmpty(), gw.errors.toString());
            }
        }
        try (FakeGateway gw = new FakeGateway("3.4")) {
            limitTest(gw.child("dim01", "\"1\":true,\"2\":500"));
        }
        pairsTest();
        check("čakanie medzi pokusmi 2, 4, 8, 16, 32, 60, 60 s",
                TuyaDevice.backoffMs(0) == 2000 && TuyaDevice.backoffMs(1) == 4000 && TuyaDevice.backoffMs(4) == 32000
                        && TuyaDevice.backoffMs(5) == 60000 && TuyaDevice.backoffMs(50) == 60000, "");
        check("cid z hlásenia 3.3 aj 3.4", TuyaDevice.cidOf("{\"dps\":{},\"cid\":\"a1\"}").equals("a1")
                && TuyaDevice.cidOf("{\"protocol\":4,\"data\":{\"dps\":{},\"cid\":\"b2\"}}").equals("b2") && TuyaDevice.cidOf("{}").isEmpty(), "");
        System.out.println(failures == 0 ? "\nVšetko v poriadku." : "\nChýb: " + failures);
        System.exit(failures == 0 ? 0 : 1);
    }
}
