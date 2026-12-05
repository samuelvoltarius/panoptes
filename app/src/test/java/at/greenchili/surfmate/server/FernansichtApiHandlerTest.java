package at.greenchili.surfmate.server;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import at.greenchili.surfmate.auth.Kopplungen;
import at.greenchili.surfmate.remote.FernansichtRegel;

import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Fernansicht ganzes Display (05.12.): Ablauf mit Attrappe statt Display, Brücke und Kopplungsliste. */
public class FernansichtApiHandlerTest {

    private static final long T = 1_800_000_000_000L;
    private static final String HANDY = "k-handy", ZWEIT = "k-zweit", PC = "k-pc";

    static final class Attrappe implements FernansichtApiHandler.Geraet {
        boolean gangP = true;
        double kmh = 0;
        boolean dauer;
        boolean bandGeht = true;
        volatile Boolean bandAn;
        final List<String> rueckfragen = new ArrayList<>();
        final List<String> weg = new ArrayList<>();
        final List<String> eingaben = new ArrayList<>();
        String eingabeGrund;
        int bilder;
        final Map<String, String> arten = new HashMap<>();
        final Map<String, Set<String>> rechte = new HashMap<>();

        public boolean gangP() { return gangP; }
        public double kmh() { return kmh; }
        public FernansichtApiHandler.Bild bild(int breite, int qualitaet) {
            bilder++;
            byte[] d = new byte[5000];
            d[0] = (byte) 0xFF;
            d[1] = (byte) 0xD8;
            return new FernansichtApiHandler.Bild(d, breite, breite * 9 / 16, null);
        }
        public int[] displayGroesse() { return new int[]{1920, 1080}; }
        public String eingabe(String art, int x, int y, int x2, int y2, long dauerMs, String taste, String text) {
            eingaben.add(art + ":" + x + "," + y + ":" + x2 + "," + y2 + ":" + dauerMs + ":" + taste + ":" + text);
            return eingabeGrund;
        }
        public boolean band(boolean an, String text, String knopf) {
            bandAn = an;
            return an && bandGeht;
        }
        public boolean rueckfrage(String ref, String titel, String text, String erlauben, String ablehnen, int sek) {
            rueckfragen.add(ref + "|" + text);
            return true;
        }
        public void rueckfrageWeg(String ref) { weg.add(ref); }
        public boolean dauerErlaubnis() { return dauer; }
        public boolean dauerErlaubnisSetzen(boolean an) { dauer = an; return true; }
        public String art(String kid) { return arten.get(kid); }
        public boolean hatRecht(String kid, String recht) {
            Set<String> r = rechte.get(kid);
            return r != null && r.contains(recht);
        }
        public String name(String kid) { return "Handy von " + kid; }

        void geraet(String kid, String art, String... r) {
            arten.put(kid, art);
            rechte.put(kid, new HashSet<>(java.util.Arrays.asList(r)));
        }
    }

    private Attrappe g;

    @Before
    public void auf() {
        g = new Attrappe();
        g.geraet(HANDY, "handy", Kopplungen.RECHT_BESITZER, Kopplungen.RECHT_FERNANSICHT);
        g.geraet(ZWEIT, "handy", Kopplungen.RECHT_FERNANSICHT);   // kein Besitzer
        g.geraet(PC, "pc", Kopplungen.RECHT_FERNANSICHT);
        FernansichtApiHandler.setzeGeraetFuerTest(g);
    }

    @After
    public void ab() {
        FernansichtApiHandler.setzeGeraetFuerTest(null);
    }

    // ------------------------------------------------------------------ Aufrufer

    private static FernansichtApiHandler.Anfrager handy(String kid) {
        return new FernansichtApiHandler.Anfrager(false, true, kid, FernansichtRegel.WEG_BRUECKE, false, false);
    }

    /** PC: voller Login über Tailscale. */
    private static FernansichtApiHandler.Anfrager login() {
        return new FernansichtApiHandler.Anfrager(false, false, null, FernansichtRegel.WEG_TAILSCALE, false, false);
    }

    private static FernansichtApiHandler.Anfrager display() {
        return new FernansichtApiHandler.Anfrager(false, false, null, FernansichtRegel.WEG_DISPLAY, true, true);
    }

    /** Display, während eine Fernansicht läuft: AuthMiddleware sagt dann „nicht direkt“, roh aber schon. */
    private static FernansichtApiHandler.Anfrager displayWaehrendFernansicht() {
        return new FernansichtApiHandler.Anfrager(false, false, null, FernansichtRegel.WEG_DISPLAY, false, true);
    }

    private static final class Antwort {
        int status;
        String text;
        byte[] roh;

        JSONObject json() throws Exception {
            return new JSONObject(text.substring(text.indexOf("\r\n\r\n") + 4));
        }
    }

    private Antwort rufe(String m, String pfad, Object body, FernansichtApiHandler.Anfrager a, long jetzt) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        String p = pfad.contains("?") ? pfad.substring(0, pfad.indexOf('?')) : pfad;
        String q = pfad.contains("?") ? pfad.substring(pfad.indexOf('?') + 1) : "";
        FernansichtApiHandler.route(m, p, q, body == null ? null : body.toString(), out, a, jetzt);
        Antwort r = new Antwort();
        r.roh = out.toByteArray();
        r.text = new String(r.roh, StandardCharsets.ISO_8859_1);
        r.status = Integer.parseInt(r.text.substring(9, 12));
        return r;
    }

    private String starte(String kid, long jetzt) throws Exception {
        Antwort a = rufe("POST", "/api/fernansicht/start", "{}", handy(kid), jetzt);
        assertEquals(a.text, 200, a.status);
        return a.json().getString("id");
    }

    private String ref() {
        return g.rueckfragen.get(g.rueckfragen.size() - 1).split("\\|")[0];
    }

    private String laufend(long jetzt) throws Exception {
        String id = starte(HANDY, jetzt);
        Antwort e = rufe("POST", "/api/fernansicht/r-" + ref() + "/erlauben", "{}", display(), jetzt + 1000);
        assertEquals(e.text, 200, e.status);
        return id;
    }

    private void warteAufBand(Boolean soll) throws Exception {
        for (int i = 0; i < 100 && !java.util.Objects.equals(g.bandAn, soll); i++) Thread.sleep(10);
        assertEquals(soll, g.bandAn);
    }

    // ------------------------------------------------------------------ Zugang

    @Test
    public void zugangAbgelehnt() throws Exception {
        // Display selbst
        assertEquals(409, rufe("POST", "/api/fernansicht/start", "{}", display(), T).status);
        // Handy ohne Besitzer
        Antwort a = rufe("POST", "/api/fernansicht/start", "{}", handy(ZWEIT), T);
        assertEquals(403, a.status);
        assertEquals(FernansichtRegel.G_RECHT, a.json().getString("grund"));
        assertEquals(Kopplungen.RECHT_FERNANSICHT, a.json().getString("recht"));
        // Klartext im WLAN
        a = rufe("POST", "/api/fernansicht/start", "{}",
                new FernansichtApiHandler.Anfrager(false, true, HANDY, FernansichtRegel.WEG_NETZ, false, false), T);
        assertEquals(403, a.status);
        assertEquals(FernansichtRegel.G_UNVERSCHLUESSELT, a.json().getString("grund"));
        // Kopplungs-JWT (Cockpit, HA)
        a = rufe("POST", "/api/fernansicht/start", "{}",
                new FernansichtApiHandler.Anfrager(true, false, null, FernansichtRegel.WEG_BRUECKE, false, false), T);
        assertEquals(403, a.status);
        assertTrue(g.rueckfragen.isEmpty());
        assertNull(FernansichtApiHandler.aktuellFuerTest());
    }

    @Test
    public void ueberblickSagtObErlaubt() throws Exception {
        JSONObject o = rufe("GET", "/api/fernansicht", null, handy(HANDY), T).json();
        assertTrue(o.getBoolean("darf"));
        o = rufe("GET", "/api/fernansicht", null, handy(ZWEIT), T).json();
        assertFalse(o.getBoolean("darf"));
        o = rufe("GET", "/api/fernansicht", null, display(), T).json();
        assertTrue(o.getBoolean("amDisplay"));
        assertFalse(o.getBoolean("aktiv"));
        assertFalse(o.getBoolean("dauerErlaubnis"));
    }

    // ------------------------------------------------------------------ Bestätigung am Auto

    @Test
    public void startWartetAufDisplay() throws Exception {
        String id = starte(HANDY, T);
        assertEquals(1, g.rueckfragen.size());
        assertTrue(g.rueckfragen.get(0).contains("Handy von " + HANDY));
        assertTrue(FernansichtRegel.griffGueltig(ref()));
        assertTrue(FernansichtRegel.kennungGueltig(id));
        assertFalse(FernansichtApiHandler.fernbedienungLaeuft());
        // vor der Bestätigung: kein Bild
        Antwort b = rufe("GET", "/api/fernansicht/bild?id=" + id, null, handy(HANDY), T + 10);
        assertEquals(409, b.status);
        assertEquals(0, g.bilder);
        assertEquals("wartet", rufe("GET", "/api/fernansicht/status?id=" + id, null, handy(HANDY), T + 20)
                .json().getString("status"));
        // Bestätigen nur am Display, nicht vom Handy aus
        assertEquals(403, rufe("POST", "/api/fernansicht/r-" + ref() + "/erlauben", "{}", handy(HANDY), T + 30).status);
        Antwort e = rufe("POST", "/api/fernansicht/r-" + ref() + "/erlauben", "{}", display(), T + 40);
        assertEquals(e.text, 200, e.status);
        assertEquals(Boolean.TRUE, g.bandAn);
        assertTrue(FernansichtApiHandler.fernbedienungLaeuft());
        assertEquals("laeuft", rufe("GET", "/api/fernansicht/status?id=" + id, null, handy(HANDY), T + 50)
                .json().getString("status"));
    }

    @Test
    public void ablehnenUndVerpassen() throws Exception {
        String id = starte(HANDY, T);
        assertEquals(200, rufe("POST", "/api/fernansicht/r-" + ref() + "/ablehnen", "{}", display(), T + 5).status);
        Antwort s = rufe("GET", "/api/fernansicht/status?id=" + id, null, handy(HANDY), T + 10);
        assertEquals(410, s.status);
        assertEquals(FernansichtRegel.ENDE_ABGELEHNT, s.json().getString("grund"));
        // zweiter Versuch, niemand tippt am Display
        id = starte(HANDY, T + 100);
        String r = ref();
        FernansichtApiHandler.pruefen(T + 100 + FernansichtRegel.BESTAETIGEN_MS + 1);
        assertNull(FernansichtApiHandler.aktuellFuerTest());
        s = rufe("GET", "/api/fernansicht/status?id=" + id, null, handy(HANDY), T + 100 + FernansichtRegel.BESTAETIGEN_MS + 2);
        assertEquals(FernansichtRegel.ENDE_ABGELAUFEN, s.json().getString("grund"));
        for (int i = 0; i < 100 && !g.weg.contains(r); i++) Thread.sleep(10);
        assertTrue("Rückfrage am Display wird geschlossen", g.weg.contains(r));
        // ein alter Griff gilt nicht mehr
        assertEquals(410, rufe("POST", "/api/fernansicht/r-" + r + "/erlauben", "{}", display(), T + 200_000).status);
    }

    @Test
    public void dauerErlaubnisNurAmDisplayUndAbWerkAus() throws Exception {
        assertFalse(g.dauer);
        // vom Handy nie
        assertEquals(403, rufe("POST", "/api/fernansicht/dauer", new JSONObject().put("an", true), handy(HANDY), T).status);
        assertFalse(g.dauer);
        assertEquals(200, rufe("POST", "/api/fernansicht/dauer", new JSONObject().put("an", true), display(), T).status);
        assertTrue(g.dauer);
        // mit Dauer-Erlaubnis startet es ohne Rückfrage, das Band kommt trotzdem
        String id = starte(HANDY, T + 10);
        assertTrue(g.rueckfragen.isEmpty());
        assertEquals(Boolean.TRUE, g.bandAn);
        assertEquals(200, rufe("GET", "/api/fernansicht/bild?id=" + id, null, handy(HANDY), T + 20).status);
        // während jemand fernbedient, lässt sie sich am Display nicht EINschalten (könnte die Fernbedienung selbst sein),
        // ausschalten geht immer
        g.dauer = false;
        assertEquals(403, rufe("POST", "/api/fernansicht/dauer", new JSONObject().put("an", true),
                displayWaehrendFernansicht(), T + 30).status);
        assertFalse(g.dauer);
        g.dauer = true;
        assertEquals(200, rufe("POST", "/api/fernansicht/dauer", new JSONObject().put("an", false),
                displayWaehrendFernansicht(), T + 40).status);
        assertFalse(g.dauer);
    }

    @Test
    public void ohneBandKeinBild() throws Exception {
        g.dauer = true;
        g.bandGeht = false;
        Antwort a = rufe("POST", "/api/fernansicht/start", "{}", handy(HANDY), T);
        assertEquals(503, a.status);
        assertEquals(FernansichtRegel.ENDE_HINWEIS, a.json().getString("grund"));
        assertNull(FernansichtApiHandler.aktuellFuerTest());
        assertEquals(0, g.bilder);
        // Band verschwindet mitten in der Sitzung: beim Auffrischen endet sie
        g.bandGeht = true;
        String id = starte(HANDY, T + 10);
        g.bandGeht = false;
        Antwort b = rufe("GET", "/api/fernansicht/bild?id=" + id, null, handy(HANDY),
                T + 10 + FernansichtRegel.BAND_AUFFRISCHEN_MS);
        assertEquals(410, b.status);
        assertEquals(FernansichtRegel.ENDE_HINWEIS, b.json().getString("grund"));
        assertNull(FernansichtApiHandler.aktuellFuerTest());
    }

    // ------------------------------------------------------------------ Bild, Bandbreite

    @Test
    public void bildUndBandbreite() throws Exception {
        String id = laufend(T);
        Antwort b = rufe("GET", "/api/fernansicht/bild?id=" + id + "&w=99999&q=100", null, handy(HANDY), T + 2000);
        assertEquals(b.text.substring(0, 200), 200, b.status);
        assertTrue(b.text.contains("image/jpeg"));
        assertTrue(b.text.contains("X-Panoptes-Breite: " + FernansichtRegel.BREITE_MAX));
        // gleich danach: zu schnell
        Antwort z = rufe("GET", "/api/fernansicht/bild?id=" + id, null, handy(HANDY), T + 2010);
        assertEquals(429, z.status);
        assertTrue(z.json().getLong("wartenMs") > 0);
        assertEquals(1, g.bilder);
        // falsche Kennung oder anderes Gerät: nichts
        assertEquals(410, rufe("GET", "/api/fernansicht/bild?id=" + id, null, handy(PC), T + 3000).status);
        assertEquals(410, rufe("GET", "/api/fernansicht/bild?id=00", null, handy(HANDY), T + 3000).status);
        JSONObject s = rufe("GET", "/api/fernansicht/status?id=" + id, null, handy(HANDY), T + 3100).json();
        assertEquals(5000, s.getLong("bytesGesamt"));
        assertEquals(FernansichtRegel.BYTES_JE_MINUTE, s.getLong("grenzeMinute"));
    }

    @Test
    public void rechtEntzogenBeendet() throws Exception {
        String id = laufend(T);
        g.rechte.get(HANDY).remove(Kopplungen.RECHT_FERNANSICHT);
        Antwort b = rufe("GET", "/api/fernansicht/bild?id=" + id, null, handy(HANDY), T + 2000);
        assertEquals(410, b.status);
        assertEquals(FernansichtRegel.ENDE_RECHT, b.json().getString("grund"));
        warteAufBand(Boolean.FALSE);
        assertFalse(FernansichtApiHandler.fernbedienungLaeuft());
    }

    // ------------------------------------------------------------------ Eingaben

    @Test
    public void eingabeNurImStand() throws Exception {
        String id = laufend(T);
        g.gangP = false;
        g.kmh = 30;
        Antwort a = rufe("POST", "/api/fernansicht/eingabe",
                new JSONObject().put("id", id).put("art", "tippen").put("x", 0.5).put("y", 0.5), handy(HANDY), T + 2000);
        assertEquals(409, a.status);
        assertEquals("fahrt", a.json().getString("grund"));
        assertTrue(g.eingaben.isEmpty());
        JSONObject s = rufe("GET", "/api/fernansicht/status?id=" + id, null, handy(HANDY), T + 2100).json();
        assertFalse(s.getBoolean("bedienbar"));
        // Zusehen geht während der Fahrt weiter
        assertEquals(200, rufe("GET", "/api/fernansicht/bild?id=" + id, null, handy(HANDY), T + 2200).status);
        // Tempo unbekannt zählt als Fahrt
        g.gangP = true;
        g.kmh = Double.NaN;
        assertEquals(409, rufe("POST", "/api/fernansicht/eingabe",
                new JSONObject().put("id", id).put("art", "taste").put("taste", "zurueck"), handy(HANDY), T + 2300).status);
    }

    @Test
    public void eingabenInPixel() throws Exception {
        String id = laufend(T);
        assertEquals(200, rufe("POST", "/api/fernansicht/eingabe",
                new JSONObject().put("id", id).put("art", "tippen").put("x", 0.5).put("y", 1.0), handy(HANDY), T + 2000).status);
        assertEquals(200, rufe("POST", "/api/fernansicht/eingabe",
                new JSONObject().put("id", id).put("art", "wischen").put("x", 0).put("y", 0).put("x2", 1).put("y2", 0.5)
                        .put("dauerMs", 400), handy(HANDY), T + 2100).status);
        assertEquals(200, rufe("POST", "/api/fernansicht/eingabe",
                new JSONObject().put("id", id).put("art", "text").put("text", "Grünstraße"), handy(HANDY), T + 2200).status);
        assertEquals(400, rufe("POST", "/api/fernansicht/eingabe",
                new JSONObject().put("id", id).put("art", "tippen").put("x", 2).put("y", 0), handy(HANDY), T + 2300).status);
        assertEquals(400, rufe("POST", "/api/fernansicht/eingabe",
                new JSONObject().put("id", id).put("art", "taste").put("taste", "power"), handy(HANDY), T + 2400).status);
        assertEquals(3, g.eingaben.size());
        assertTrue(g.eingaben.get(0), g.eingaben.get(0).startsWith("tippen:960,1079:"));
        assertTrue(g.eingaben.get(1), g.eingaben.get(1).startsWith("wischen:0,0:1919,540:400:"));
        assertTrue(g.eingaben.get(2), g.eingaben.get(2).endsWith(":Grünstraße"));
        // ein anderes Gerät kann nicht in die Sitzung tippen
        assertEquals(410, rufe("POST", "/api/fernansicht/eingabe",
                new JSONObject().put("id", id).put("art", "tippen").put("x", 0.1).put("y", 0.1), handy(PC), T + 2500).status);
        assertEquals(3, g.eingaben.size());
    }

    // ------------------------------------------------------------------ Ende, belegt

    @Test
    public void nurEineSitzungUndSofortBeendbar() throws Exception {
        String id = laufend(T);
        Antwort b = rufe("POST", "/api/fernansicht/start", "{}", login(), T + 2000);
        assertEquals(409, b.status);
        assertEquals("belegt", b.json().getString("grund"));
        // fremde Kennung beendet nichts
        assertEquals(403, rufe("POST", "/api/fernansicht/ende", new JSONObject().put("id", id), login(), T + 2100).status);
        assertNotNull(FernansichtApiHandler.aktuellFuerTest());
        // Band-Knopf am Display (rohe Loopback-Prüfung, auch während der Fernansicht)
        assertEquals(200, rufe("POST", "/api/fernansicht/ende", "{}", displayWaehrendFernansicht(), T + 2200).status);
        assertNull(FernansichtApiHandler.aktuellFuerTest());
        warteAufBand(Boolean.FALSE);
        Antwort s = rufe("GET", "/api/fernansicht/status?id=" + id, null, handy(HANDY), T + 2300);
        assertEquals(FernansichtRegel.ENDE_DISPLAY, s.json().getString("grund"));
        // jetzt darf der PC (voller Login über Tailscale)
        assertEquals(200, rufe("POST", "/api/fernansicht/start", "{}", login(), T + 2400).status);
        // und beendet selbst
        String pcId = FernansichtApiHandler.aktuellFuerTest().id;
        assertEquals(200, rufe("POST", "/api/fernansicht/ende", new JSONObject().put("id", pcId), login(), T + 2500).status);
        assertNull(FernansichtApiHandler.aktuellFuerTest());
    }

    @Test
    public void leerlaufUndHoechstdauer() throws Exception {
        String id = laufend(T);
        FernansichtApiHandler.pruefen(T + 1000 + FernansichtRegel.LEERLAUF_MS - 1);
        assertNotNull(FernansichtApiHandler.aktuellFuerTest());
        FernansichtApiHandler.pruefen(T + 1000 + FernansichtRegel.LEERLAUF_MS + 1);
        assertNull(FernansichtApiHandler.aktuellFuerTest());
        warteAufBand(Boolean.FALSE);
        // Höchstdauer trotz ständiger Abfragen
        id = laufend(T + 100_000);
        long t = T + 101_000;
        while (t < T + 101_000 + FernansichtRegel.HOECHSTENS_MS) {
            t += 30_000;
            rufe("GET", "/api/fernansicht/status?id=" + id, null, handy(HANDY), t);
        }
        FernansichtApiHandler.pruefen(t + 1);
        assertNull(FernansichtApiHandler.aktuellFuerTest());
        assertEquals(FernansichtRegel.ENDE_ZEIT, rufe("GET", "/api/fernansicht/status?id=" + id, null, handy(HANDY), t + 2)
                .json().getString("grund"));
    }

    @Test
    public void unbekanntePfade() throws Exception {
        assertEquals(404, rufe("GET", "/api/fernansicht/irgendwas", null, handy(HANDY), T).status);
        assertEquals(400, rufe("POST", "/api/fernansicht/r-XYZ/erlauben", "{}", display(), T).status);
        assertArrayEquals(new byte[0], new byte[0]);
    }
}
