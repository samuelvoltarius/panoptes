package at.greenchili.surfmate.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import at.greenchili.surfmate.auth.Kopplungen;
import at.greenchili.surfmate.rueckmeldung.SupportPaket;
import at.greenchili.surfmate.server.SupportPaketApiHandler.Zugriff;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.TimeZone;

/** Support-Paket (0.1.43.28): Zugriff, Stand-Sperre, Freigabe nur der gewählten Teile, Pfade, Telegram. */
public class SupportPaketApiHandlerTest {

    @Rule public TemporaryFolder tmp = new TemporaryFolder();

    private Attrappe g;
    private SupportPaketApiHandler.Geraet vorher;
    private static final long JETZT = 1_800_000_000_000L;

    static final class Attrappe implements SupportPaketApiHandler.Geraet {
        boolean gangP = true;
        double kmh = 0;
        boolean modus;
        final List<Boolean> modusVerlauf = new ArrayList<>();
        boolean modusBeiAufnahme;
        byte[] png = new byte[]{(byte) 0x89, 'P', 'N', 'G', 0, 0, 0, 0, 1};
        String telegramStand = "ok";
        File telegramDatei;
        File dir;
        public boolean gangP() { return gangP; }
        public double kmh() { return kmh; }
        public JSONObject software() {
            return SupportPaket.software("0.1.43.28", "1.4.0", 3, "fw", "Dolphin Surf", "10", "Surf");
        }
        public LinkedHashMap<String, List<String>> protokoll(long zeitMs, TimeZone tz) {
            LinkedHashMap<String, List<String>> m = new LinkedHashMap<>();
            m.put("camera", new ArrayList<>(Arrays.asList(SupportPaket.bereinigen("2026-12-03 14:14:00 [WARN] verbunden 100.64.1.2"))));
            return m;
        }
        long haengtMs = 0;
        public byte[] bildschirm(String[] grund) {
            modusBeiAufnahme = modus;
            if (haengtMs > 0) {
                try { Thread.sleep(haengtMs); } catch (InterruptedException ignored) { }
            }
            return png;
        }
        public boolean datenschutzModus() { return modus; }
        public void datenschutzModus(boolean an) { modus = an; modusVerlauf.add(an); }
        public String telegram(File zip, String caption) { telegramDatei = zip; return telegramStand; }
        public File ordner() { return dir; }
    }

    @Before
    public void auf() throws Exception {
        vorher = SupportPaketApiHandler.geraet;
        g = new Attrappe();
        g.dir = tmp.newFolder("support");
        SupportPaketApiHandler.geraet = g;
        SupportPaketApiHandler.zuruecksetzen();
    }

    @After
    public void ab() {
        SupportPaketApiHandler.geraet = vorher;
        SupportPaketApiHandler.zuruecksetzen();
    }

    private static final class Antwort {
        int status;
        String text;
        JSONObject json() throws Exception { return new JSONObject(text.substring(text.indexOf("\r\n\r\n") + 4)); }
    }

    private Antwort rufe(String m, String pfad, Object body, Zugriff z) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        SupportPaketApiHandler.route(m, pfad, body == null ? null : body.toString(), out, z, JETZT);
        Antwort a = new Antwort();
        a.text = new String(out.toByteArray(), StandardCharsets.ISO_8859_1);
        a.status = Integer.parseInt(a.text.substring(9, 12));
        return a;
    }

    private JSONObject erstelle() throws Exception {
        Antwort a = rufe("POST", "/api/support/paket/entwurf",
                new JSONObject().put("zeit", JETZT - 60_000L).put("text", "Kamera schwarz, ruf +43 664 1234567"), Zugriff.VOLL);
        assertEquals(a.text, 200, a.status);
        return a.json().getJSONObject("entwurf");
    }

    // ------------------------------------------------------------------ Zugriff

    @Test
    public void zugriffNachHerkunft() {
        // Kopplungs-JWT (Handy-App-API, Cockpit, HA …): nie
        assertEquals(Zugriff.VERBOTEN, SupportPaketApiHandler.zugriff(true, false, false, true, false));
        // Web-Sitzung einer Kopplung: nur mit Recht „support“, PC nie
        assertEquals(Zugriff.VERBOTEN, SupportPaketApiHandler.zugriff(false, true, false, false, false));
        assertEquals(Zugriff.OHNE_BILD, SupportPaketApiHandler.zugriff(false, true, false, true, false));
        assertEquals(Zugriff.VERBOTEN, SupportPaketApiHandler.zugriff(false, true, true, true, false));
        // Autobildschirm: alles; voller Login (Zugangscode) aus der Ferne: ohne Bildschirmfoto
        assertEquals(Zugriff.VOLL, SupportPaketApiHandler.zugriff(false, false, false, false, true));
        assertEquals(Zugriff.OHNE_BILD, SupportPaketApiHandler.zugriff(false, false, false, false, false));
    }

    @Test
    public void rechtSupportStandardAus() throws Exception {
        assertTrue(Kopplungen.RECHTE.contains(Kopplungen.RECHT_SUPPORT));
        java.lang.reflect.Field f = Kopplungen.class.getDeclaredField("HANDY_STANDARD");
        f.setAccessible(true);
        assertFalse("nie automatisch", ((List<?>) f.get(null)).contains(Kopplungen.RECHT_SUPPORT));
        assertFalse("nicht im Besitzer-Bündel", Kopplungen.BESITZER_BUENDEL.contains(Kopplungen.RECHT_SUPPORT));
        assertTrue("Besitzer schaltet es für sich selbst ein", Kopplungen.BESITZER_SELBST.contains(Kopplungen.RECHT_SUPPORT));
        assertFalse(Kopplungen.PC_RECHTE.contains(Kopplungen.RECHT_SUPPORT));
        assertFalse(Kopplungen.COCKPIT_RECHTE.contains(Kopplungen.RECHT_SUPPORT));
        assertFalse(Kopplungen.HA_RECHTE.contains(Kopplungen.RECHT_SUPPORT));
    }

    @Test
    public void fuerKopplungenGesperrt() {
        for (String m : new String[]{"GET", "POST"}) {
            for (String p : new String[]{"/api/support/paket", "/api/support/paket/datei/panoptes-support-20261203-141500.zip",
                    "/api/support/paket/freigeben"}) {
                assertTrue(m + " " + p, ExternGuard.blocks(m, p));
                for (String art : new String[]{"handy", "cockpit", "homeassistant", "dienst", "pc"}) {
                    assertTrue(art + " " + m + " " + p, ExternGuard.blocks(m, p, art));
                }
            }
        }
        assertEquals(Kopplungen.RECHT_SUPPORT, ExternGuard.rechtFehltAntwort(Kopplungen.RECHT_SUPPORT).optString("recht"));
    }

    // ------------------------------------------------------------------ Stand

    @Test
    public void nurImStand() throws Exception {
        assertTrue(SupportPaketApiHandler.standOk(true, 0));
        assertFalse("ohne Gang-Beleg nie", SupportPaketApiHandler.standOk(false, 0));
        assertFalse("rollt", SupportPaketApiHandler.standOk(true, 3));
        assertFalse("unbekanntes Tempo", SupportPaketApiHandler.standOk(true, Double.NaN));
        g.gangP = false;
        Antwort a = rufe("POST", "/api/support/paket/entwurf", new JSONObject().put("zeit", JETZT - 60_000L), Zugriff.VOLL);
        assertEquals(409, a.status);
        assertEquals("nicht_im_stand", a.json().getString("grund"));
        assertFalse(rufe("GET", "/api/support/paket", null, Zugriff.VOLL).json().getBoolean("imStand"));
    }

    @Test
    public void freigebenNurImStand() throws Exception {
        JSONObject e = erstelle();
        g.kmh = 12;
        Antwort a = rufe("POST", "/api/support/paket/freigeben",
                new JSONObject().put("id", e.getString("id")).put("teile", new JSONArray().put("software")), Zugriff.VOLL);
        assertEquals(409, a.status);
        assertEquals(0, g.dir.list().length);
    }

    // ------------------------------------------------------------------ Ablauf

    @Test
    public void entwurfZeigtBereinigteTeile() throws Exception {
        JSONObject e = erstelle();
        String alles = e.toString();
        assertFalse(alles, alles.contains("1234567"));
        assertFalse(alles, alles.contains("100.64.1.2"));
        JSONObject stand = rufe("GET", "/api/support/paket", null, Zugriff.VOLL).json();
        assertTrue(stand.getBoolean("imStand"));
        assertEquals(e.getString("id"), stand.getJSONObject("entwurf").getString("id"));
        assertEquals("bereits bereinigte Beschreibung", true, stand.getJSONObject("entwurf").toString().contains("Kamera schwarz"));
    }

    @Test
    public void zeitUndTextGeprueft() throws Exception {
        assertEquals(400, rufe("POST", "/api/support/paket/entwurf", new JSONObject().put("zeit", JETZT + 3_600_000L), Zugriff.VOLL).status);
        StringBuilder lang = new StringBuilder();
        for (int i = 0; i < 1001; i++) lang.append('x');
        assertEquals(400, rufe("POST", "/api/support/paket/entwurf",
                new JSONObject().put("zeit", JETZT - 1000L).put("text", lang.toString()), Zugriff.VOLL).status);
    }

    @Test
    public void freigabeLegtNurGewaehlteTeileAb() throws Exception {
        JSONObject e = erstelle();
        Antwort a = rufe("POST", "/api/support/paket/freigeben",
                new JSONObject().put("id", e.getString("id")).put("teile", new JSONArray().put("software").put("protokoll")), Zugriff.VOLL);
        assertEquals(a.text, 200, a.status);
        JSONObject r = a.json();
        assertEquals(Arrays.asList("software", "protokoll").toString(), r.getJSONArray("teile").toString().replace("\"", "").replace(",", ", "));
        String name = r.getString("name");
        assertTrue(name, SupportPaket.NAME.matcher(name).matches());
        assertTrue(new File(g.dir, name).isFile());
        // Entwurf ist danach weg, die Liste zeigt das Paket
        JSONObject stand = rufe("GET", "/api/support/paket", null, Zugriff.VOLL).json();
        assertTrue(stand.isNull("entwurf"));
        assertEquals(name, stand.getJSONArray("pakete").getJSONObject(0).getString("name"));
        // Download
        Antwort d = rufe("GET", "/api/support/paket/datei/" + name, null, Zugriff.OHNE_BILD);
        assertEquals(200, d.status);
        assertTrue(d.text.contains("Content-Disposition: attachment; filename=\"" + name + "\""));
        assertTrue(d.text.contains("Cache-Control: no-store"));
    }

    @Test
    public void alterEntwurfWirdNichtFreigegeben() throws Exception {
        erstelle();
        Antwort a = rufe("POST", "/api/support/paket/freigeben",
                new JSONObject().put("id", "falsch").put("teile", new JSONArray().put("software")), Zugriff.VOLL);
        assertEquals(409, a.status);
        assertEquals("entwurf_alt", a.json().getString("grund"));
        JSONObject e = rufe("GET", "/api/support/paket", null, Zugriff.VOLL).json().getJSONObject("entwurf");
        assertEquals(400, rufe("POST", "/api/support/paket/freigeben",
                new JSONObject().put("id", e.getString("id")).put("teile", new JSONArray()), Zugriff.VOLL).status);
    }

    @Test
    public void hoechstensZehnPakete() throws Exception {
        for (int i = 0; i < SupportPaket.PAKETE_MAX; i++) {
            assertTrue(new File(g.dir, String.format("panoptes-support-20261203-1400%02d.zip", i)).createNewFile());
        }
        JSONObject e = erstelle();
        Antwort a = rufe("POST", "/api/support/paket/freigeben",
                new JSONObject().put("id", e.getString("id")).put("teile", new JSONArray().put("software")), Zugriff.VOLL);
        assertEquals(409, a.status);
        assertEquals("voll", a.json().getString("grund"));
        assertEquals("nichts still gelöscht", SupportPaket.PAKETE_MAX, g.dir.list().length);
    }

    // ------------------------------------------------------------------ Bildschirmfoto

    @Test
    public void bildschirmfotoNurAmAuto() throws Exception {
        erstelle();
        Antwort a = rufe("POST", "/api/support/paket/bildschirm", new JSONObject().put("verzoegerung", 0), Zugriff.OHNE_BILD);
        assertEquals(403, a.status);
        assertFalse(rufe("GET", "/api/support/paket", null, Zugriff.OHNE_BILD).json().getBoolean("bildErlaubt"));
    }

    @Test
    public void bildschirmfotoMitDatenschutzModusUndDanachWieVorher() throws Exception {
        erstelle();
        Antwort a = rufe("POST", "/api/support/paket/bildschirm", new JSONObject().put("verzoegerung", 0), Zugriff.VOLL);
        assertEquals(a.text, 200, a.status);
        assertTrue("Aufnahme mit Datenschutz-Modus", g.modusBeiAufnahme);
        assertFalse("danach wieder aus", g.modus);
        assertEquals(Arrays.asList(true, false), g.modusVerlauf);
        Antwort bild = rufe("GET", "/api/support/paket/bildschirm", null, Zugriff.VOLL);
        assertEquals(200, bild.status);
        assertTrue(bild.text.contains("Content-Type: image/png"));
        // sensibel: auch mit Bild nicht vorausgewählt
        JSONArray teile = rufe("GET", "/api/support/paket", null, Zugriff.VOLL).json().getJSONObject("entwurf").getJSONArray("teile");
        assertTrue(teile.getJSONObject(3).getBoolean("da"));
        assertFalse(teile.getJSONObject(3).getBoolean("vorausgewaehlt"));
    }

    @Test
    public void haengendeAufnahmeGibtAufUndStelltModusZurueck() throws Exception {
        erstelle();
        long alt = SupportPaketApiHandler.AUFNAHME_MAX_MS;
        SupportPaketApiHandler.AUFNAHME_MAX_MS = 300L;
        g.haengtMs = 20_000L;
        try {
            long t0 = System.currentTimeMillis();
            Antwort a = rufe("POST", "/api/support/paket/bildschirm", new JSONObject(), Zugriff.VOLL);
            assertEquals(502, a.status);
            assertEquals("zeitlimit", a.json().getString("grund"));
            assertTrue("kehrt zurück", System.currentTimeMillis() - t0 < 10_000L);
            assertFalse("Datenschutz-Modus wieder aus", g.modus);
        } finally {
            SupportPaketApiHandler.AUFNAHME_MAX_MS = alt;
        }
    }

    @Test
    public void keinPngKeinBild() throws Exception {
        erstelle();
        g.png = "<html>".getBytes(StandardCharsets.UTF_8);
        g.modus = true;   // war schon an: bleibt an
        assertEquals(502, rufe("POST", "/api/support/paket/bildschirm", new JSONObject(), Zugriff.VOLL).status);
        assertTrue(g.modusVerlauf.isEmpty());
        assertEquals(404, rufe("GET", "/api/support/paket/bildschirm", null, Zugriff.VOLL).status);
    }

    // ------------------------------------------------------------------ Pfade, Telegram, Löschen

    @Test
    public void nurEigeneDateien() throws Exception {
        File fremd = tmp.newFile("geheim.txt");
        assertNull(SupportPaketApiHandler.paketDatei("../geheim.txt"));
        assertNull(SupportPaketApiHandler.paketDatei(fremd.getAbsolutePath()));
        assertNull(SupportPaketApiHandler.paketDatei("panoptes-support-20261203-141500.zip"));   // gibt es nicht
        assertEquals(404, rufe("GET", "/api/support/paket/datei/..%2Fgeheim.txt", null, Zugriff.VOLL).status);
        assertEquals(404, rufe("POST", "/api/support/paket/loeschen", new JSONObject().put("name", "../geheim.txt"), Zugriff.VOLL).status);
        assertTrue(fremd.isFile());
    }

    @Test
    public void telegramUndLoeschenNurAufKnopfdruck() throws Exception {
        File p = new File(g.dir, "panoptes-support-20261203-141500.zip");
        assertTrue(p.createNewFile());
        assertNull("nichts geht von selbst raus", g.telegramDatei);
        Antwort a = rufe("POST", "/api/support/paket/telegram", new JSONObject().put("name", p.getName()), Zugriff.OHNE_BILD);
        assertEquals(200, a.status);
        assertEquals(p, g.telegramDatei);
        g.telegramStand = "nicht_erreichbar";
        assertEquals("nicht_erreichbar", rufe("POST", "/api/support/paket/telegram",
                new JSONObject().put("name", p.getName()), Zugriff.VOLL).json().getString("stand"));
        assertEquals(200, rufe("POST", "/api/support/paket/loeschen", new JSONObject().put("name", p.getName()), Zugriff.VOLL).status);
        assertFalse(p.exists());
    }

    @Test
    public void handlerNurFuerEigenePfade() throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        assertFalse(SupportPaketApiHandler.handle("GET", "/api/support/paketx", null, out));
        assertFalse(SupportPaketApiHandler.handle("GET", "/api/rueckmeldung/fehler", null, out));
        assertEquals(405, rufe("PUT", "/api/support/paket/entwurf", null, Zugriff.VOLL).status);
    }
}
