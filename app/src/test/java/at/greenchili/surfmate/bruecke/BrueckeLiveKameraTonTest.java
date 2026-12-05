package at.greenchili.surfmate.bruecke;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/** 0.1.43.30 Handy-App komplett: Live über die Brücke mit Kamerawahl und Innenraum-Ton (ab Werk aus). */
public class BrueckeLiveKameraTonTest {

    final List<String> mikroLog = new CopyOnWriteArrayList<>();
    volatile String bereit = null;

    @Before
    public void auf() {
        BrueckeTon.mikro = new BrueckeTon.Mikro() {
            public String bereit() { return bereit; }
            public void starten(String token) { mikroLog.add("an"); }
            public void stoppen(String token) { mikroLog.add("aus"); }
        };
    }

    @After
    public void ab() {
        BrueckeLive.freigeben();
        BrueckeTon.freigeben();
        BrueckeTon.mikro = new BrueckeTon.Echt();
    }

    /** Quelle mit Kamerawahl. */
    static final class Quelle implements BrueckeLive.Quelle {
        volatile Empfaenger e;
        volatile int kameraStart = -9;
        final List<Integer> wechsel = new CopyOnWriteArrayList<>();
        final List<String> texte = new CopyOnWriteArrayList<>();
        volatile boolean zu;

        public Verbindung oeffnen(String stufe, Empfaenger e) { return oeffnen(stufe, BrueckeLive.KAMERA_UNVERAENDERT, e); }

        public Verbindung oeffnen(String stufe, int kamera, Empfaenger e) {
            kameraStart = kamera;
            this.e = e;
            return new Verbindung() {
                public void text(String s) { texte.add(s); }
                public void schliessen() { zu = true; }
                public boolean kamera(int k) { wechsel.add(k); return true; }
            };
        }
    }

    static JSONObject json(byte[] s) throws Exception {
        return new JSONObject(new String(s, 5, s.length - 5, StandardCharsets.UTF_8));
    }

    @Test
    public void kameraAusDerAnfrage() throws Exception {
        assertEquals(BrueckeLive.KAMERA_UNVERAENDERT, BrueckeLive.kamera(new JSONObject()));
        for (int k = 0; k <= 4; k++) assertEquals(k, BrueckeLive.kamera(new JSONObject().put("kamera", k)));
        for (Object k : new Object[]{5, 6, 7, -1, "1", 1.5}) {
            assertEquals("ungültig: " + k, -2, BrueckeLive.kamera(new JSONObject().put("kamera", k)));
        }
        BrueckeLiveTest.Ausgang a = new BrueckeLiveTest.Ausgang();
        BrueckeLive.laufen(new BrueckeLive.Sitzung(1, 0), "ULTRA_LOW", 6, new Quelle(), a, n -> true, () -> 0);
        JSONObject f = json(a.stuecke.get(0));
        assertEquals("Dashcam/Rohbild nie über die Brücke", 400, f.getInt("s"));
        assertEquals("kamera", f.getString("grund"));
        assertFalse("ungültig belegt nichts", BrueckeTon.aktiv());
    }

    @Test
    public void kameraBeimStartUndWechsel() throws Exception {
        Quelle q = new Quelle();
        BrueckeLiveTest.Ausgang aus = new BrueckeLiveTest.Ausgang();
        long[] uhr = {0};
        BrueckeLive.Sitzung s = new BrueckeLive.Sitzung(4, 0);
        Thread t = new Thread(() -> BrueckeLive.laufen(s, "ULTRA_LOW", 3, q, aus, n -> true, () -> uhr[0]));
        t.start();
        BrueckeLiveTest.warte(() -> q.e != null);
        assertEquals("hinten", 3, q.kameraStart);
        assertEquals(3, json(aus.stuecke.get(0)).getInt("kamera"));
        assertFalse("ohne Ton-Wunsch kein Ton-Feld", json(aus.stuecke.get(0)).has("ton"));
        q.texte.clear();
        assertTrue(s.kamera(1));
        assertEquals(1, (int) q.wechsel.get(0));
        assertTrue("nach dem Wechsel ein Schlüsselbild", q.texte.contains("keyframe"));
        assertFalse("außerhalb 0–4 nie", s.kamera(5));
        assertEquals(1, q.wechsel.size());
        s.stopp = true;
        t.join(5000);
        assertTrue(q.zu);
    }

    @Test
    public void tonAbWerkAusBildLaeuftEhrlichWeiter() throws Exception {
        bereit = BrueckeTon.GRUND_AUS;
        Quelle q = new Quelle();
        BrueckeLiveTest.Ausgang aus = new BrueckeLiveTest.Ausgang();
        BrueckeLive.Sitzung s = new BrueckeLive.Sitzung(8, 0);
        Thread t = new Thread(() -> BrueckeLive.laufen(s, "ULTRA_LOW", -1, true, q, aus, n -> true, () -> 0));
        t.start();
        BrueckeLiveTest.warte(() -> q.e != null);
        JSONObject kopf = json(aus.stuecke.get(0));
        assertFalse(kopf.getBoolean("ton"));
        assertEquals("ton_aus", kopf.getString("tonGrund"));
        assertFalse(kopf.has("gemischt"));
        assertTrue("Mikrofon nie gestartet", mikroLog.isEmpty());
        assertFalse(BrueckeTon.aktiv());
        // Bild ohne Kennbyte wie bisher
        q.e.nachricht(new byte[]{0, 0, 0, 1, 0x65});
        byte[] st = aus.stuecke.get(1);
        assertEquals(5, st.length - 5);
        assertEquals(0, st[5]);
        s.stopp = true;
        t.join(5000);
    }

    @Test
    public void tonGemischtMitKennbyteUndTagesgrenze() throws Exception {
        Quelle q = new Quelle();
        BrueckeLiveTest.Ausgang aus = new BrueckeLiveTest.Ausgang();
        long[] konto = {10_000};
        BrueckeWeiterleitung.MedienKonto k = n -> {
            if (konto[0] < n || (n == 0 && konto[0] <= 0)) return false;
            konto[0] -= n;
            return true;
        };
        BrueckeLive.Sitzung s = new BrueckeLive.Sitzung(9, 0);
        Thread t = new Thread(() -> BrueckeLive.laufen(s, "ULTRA_LOW", 1, true, q, aus, k, () -> 0));
        t.start();
        BrueckeLiveTest.warte(() -> q.e != null);
        JSONObject kopf = json(aus.stuecke.get(0));
        assertTrue(kopf.getBoolean("ton"));
        assertTrue(kopf.getBoolean("gemischt"));
        assertEquals(8000, kopf.getInt("tonRate"));
        assertEquals("pcm_s16le", kopf.getString("tonFormat"));
        assertEquals(java.util.Collections.singletonList("an"), mikroLog);
        assertTrue(BrueckeTon.aktiv());

        // Bild: Kennbyte 0x01
        q.e.nachricht(new byte[]{0, 0, 0, 1, 0x65});
        byte[] bild = aus.stuecke.get(1);
        assertEquals(BrueckeLive.V2_LIVE_ENDE, bild[0]);
        assertEquals(BrueckeTon.ART_BILD, bild[5]);
        assertEquals(6, bild.length - 5);

        // Ton: 48 kHz rein (100 ms = 4800 Werte), 8 kHz raus (800 Werte = 1600 Bytes) mit Kennbyte 0x02
        byte[] pcm = new byte[9600];
        for (int i = 0; i < pcm.length; i += 2) { pcm[i] = (byte) 0xe8; pcm[i + 1] = 0x03; }   // 1000
        BrueckeTon.offerPcm(pcm, 0, 4000);
        BrueckeTon.offerPcm(pcm, 4000, 5600);
        BrueckeLiveTest.warte(() -> aus.stuecke.size() >= 3);
        byte[] ton = aus.stuecke.get(2);
        assertEquals(BrueckeLive.V2_LIVE_ENDE, ton[0]);
        assertEquals(BrueckeTon.ART_TON, ton[5]);
        assertEquals(1 + BrueckeTon.STUECK_BYTES, ton.length - 5);
        assertEquals("Mittelwert bleibt 1000", 1000, (short) ((ton[7] << 8) | (ton[6] & 0xff)));

        // zweite Hörsitzung (Web am Auto oder anderes Handy) ist belegt
        assertNull(BrueckeTon.anmelden(b -> { }));

        // Tagesgrenze gilt auch für Ton: Sitzung endet mit 429, Mikrofon aus, frei
        konto[0] = 100;
        BrueckeTon.offerPcm(pcm, 0, pcm.length);
        t.join(5000);
        JSONObject ende = json(aus.stuecke.get(aus.stuecke.size() - 1));
        assertEquals(429, ende.getInt("s"));
        assertEquals(java.util.Arrays.asList("an", "aus"), mikroLog);
        assertFalse(BrueckeTon.aktiv());
    }

    @Test
    public void imKanalSteuerungKamera() throws Exception {
        BrueckeTest.Aufbau x = new BrueckeTest.Aufbau();
        x.b.einschalten();
        NoiseIK.Schluessel handy = NoiseIK.Schluessel.neu();
        x.b.handyAnmelden("k1", Bruecke.b64(handy.oeffentlich), Bruecke.b64(new byte[32]));
        x.gueltig.add("k1");
        CopyOnWriteArrayList<byte[]> bin = new CopyOnWriteArrayList<>();
        BrueckeVerbindung.Kanaele kk = new BrueckeVerbindung.Kanaele(x.b,
                new BrueckeWeiterleitung(jwt -> jwt.startsWith("kid-") ? jwt.substring(4) : null, new BrueckeTest.Mitschnitt(),
                        kid -> null, (kid, r) -> true).mitStrom((m, p, k, b) -> null, n -> true),
                new BrueckeVerbindung.Sender() {
                    public boolean text(String t) { return true; }
                    public boolean binaer(byte[] b) { bin.add(b); return true; }
                }, System::currentTimeMillis);
        Quelle q = new Quelle();
        kk.liveQuelle = q;
        kk.nebenbei = Runnable::run;
        kk.steuer("{\"t\":\"neu\",\"k\":2,\"art\":\"medien\"}");
        NoiseIK i = NoiseIK.initiator(handy, Bruecke.b64_32(x.b.autoOeffentlich()));
        kk.binaer(BrueckeTest.rahmen(2, i.schreibeNachricht1(new byte[0])));
        i.leseNachricht2(java.util.Arrays.copyOfRange(bin.get(0), 1, bin.get(0).length));
        bereit = BrueckeTon.GRUND_AUS;
        byte[] live = new JSONObject().put("id", 3).put("v", 2).put("m", "LIVE").put("kamera", 2).put("ton", true)
                .put("h", new JSONObject().put("Authorization", "Bearer kid-k1")).toString().getBytes(StandardCharsets.UTF_8);
        senden(kk, i, live);
        BrueckeLiveTest.warte(() -> q.e != null && kk.offen.get(2).live != null);
        assertEquals(2, q.kameraStart);
        senden(kk, i, "{\"t\":\"kamera\",\"id\":3,\"k\":4}".getBytes(StandardCharsets.UTF_8));
        BrueckeLiveTest.warte(() -> !q.wechsel.isEmpty());
        assertEquals(4, (int) q.wechsel.get(0));
        // fremde id oder falscher Wert: nichts
        senden(kk, i, "{\"t\":\"kamera\",\"id\":99,\"k\":1}".getBytes(StandardCharsets.UTF_8));
        senden(kk, i, "{\"t\":\"kamera\",\"id\":3,\"k\":\"1\"}".getBytes(StandardCharsets.UTF_8));
        senden(kk, i, "{\"t\":\"ab\",\"id\":3}".getBytes(StandardCharsets.UTF_8));
        BrueckeLiveTest.warte(() -> q.zu);
        assertEquals(1, q.wechsel.size());
    }

    private static void senden(BrueckeVerbindung.Kanaele kk, NoiseIK i, byte[] anfrage) throws Exception {
        byte[] st = new byte[anfrage.length + 1];
        st[0] = BrueckeRahmen.LETZTES;
        System.arraycopy(anfrage, 0, st, 1, anfrage.length);
        kk.binaer(BrueckeTest.rahmen(2, i.verschluesseln(st)));
    }
}
