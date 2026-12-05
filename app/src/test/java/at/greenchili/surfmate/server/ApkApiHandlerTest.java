package at.greenchili.surfmate.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import at.greenchili.surfmate.appupdate.FremdApkTestDaten;
import at.greenchili.surfmate.appupdate.LauncherPaket;
import at.greenchili.surfmate.auth.Kopplungen;

import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;

/**
 * 0.1.43.30 Apps aufs Zentraldisplay (Opt-in): Standard aus, Installieren nur am Autobildschirm und nur über die App
 * (Android-Installer), nie {@code pm install}; Kopplungen und Web-Sitzung nur Hochladen/Lesen/Verwerfen mit Recht.
 */
public class ApkApiHandlerTest {

    static final byte[] CERT = "test-zertifikat-A".getBytes(StandardCharsets.UTF_8);
    static final byte[] CERT_B = "test-zertifikat-B".getBytes(StandardCharsets.UTF_8);

    File basis;
    boolean display;
    String bewegung;
    final List<String> shell = new ArrayList<>();
    final List<JSONObject> bruecke = new ArrayList<>();
    final List<String> meldungen = new ArrayList<>();
    String installiert;   // Paketliste, die das Gerät meldet
    String pfad;          // pm path

    ApkApiHandler.AmDisplay vorherDisplay;
    ApkApiHandler.Stand vorherStand;
    DisplayApiHandler.AppBruecke vorherBruecke;
    LauncherPaket.Geraet vorherGeraet;
    java.util.function.IntSupplier vorherSdk;
    ApkApiHandler.Melder vorherMelder;

    @Before
    public void auf() throws Exception {
        basis = Files.createTempDirectory("apk-test").toFile();
        vorherDisplay = ApkApiHandler.amDisplay;
        vorherStand = ApkApiHandler.stand;
        vorherBruecke = ApkApiHandler.bruecke;
        vorherGeraet = ApkApiHandler.geraet;
        vorherSdk = ApkApiHandler.sdk;
        vorherMelder = ApkApiHandler.melder;
        ApkApiHandler.zuruecksetzen(basis);
        display = false;
        bewegung = null;
        installiert = "";
        pfad = "";
        ApkApiHandler.amDisplay = () -> display;
        ApkApiHandler.stand = () -> bewegung;
        ApkApiHandler.bruecke = b -> {
            bruecke.add(b);
            try {
                return new JSONObject().put("success", true);
            } catch (Exception e) {
                return null;
            }
        };
        ApkApiHandler.geraet = (b, s) -> {
            shell.add(b);
            if (b.startsWith("cmd package list packages -s")) return FremdApkTestDatenEnde.ENDE;
            if (b.startsWith("cmd package list packages")) return installiert + "\n" + FremdApkTestDatenEnde.ENDE;
            if (b.startsWith("pm path")) return pfad;
            return null;
        };
        ApkApiHandler.sdk = () -> 29;
        ApkApiHandler.melder = (t, x, w) -> meldungen.add(t);
    }

    @After
    public void ab() {
        ApkApiHandler.zuruecksetzen(null);
        ApkApiHandler.amDisplay = vorherDisplay;
        ApkApiHandler.stand = vorherStand;
        ApkApiHandler.bruecke = vorherBruecke;
        ApkApiHandler.geraet = vorherGeraet;
        ApkApiHandler.sdk = vorherSdk;
        ApkApiHandler.melder = vorherMelder;
        for (String b : shell) {
            assertFalse("nie installieren über die Shell: " + b, b.contains("install") || b.contains("settings put")
                    || b.contains("appops") || b.contains("adb"));
        }
    }

    /** Ende-Marke der Lese-Befehle (öffentlich nachgebaut, das Feld selbst ist paketintern). */
    static final class FremdApkTestDatenEnde {
        static final String ENDE = "__PANOPTES_ENDE__";
    }

    static JSONObject rufe(String method, String path, String body) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        assertTrue(ApkApiHandler.handle(method, path, body, out));
        byte[] roh = out.toByteArray();
        String s = new String(roh, StandardCharsets.ISO_8859_1);
        int status = Integer.parseInt(s.substring(9, 12));
        int kopf = s.indexOf("\r\n\r\n") + 4;
        String rumpf = new String(roh, kopf, roh.length - kopf, StandardCharsets.UTF_8);
        JSONObject j = rumpf.startsWith("{") ? new JSONObject(rumpf) : new JSONObject().put("roh", roh.length - kopf);
        return j.put("_status", status);
    }

    static byte[] apk(String paket, long vc, byte[] cert) throws Exception {
        byte[] m = FremdApkTestDaten.axml(FremdApkTestDaten.manifest(paket, vc, "1." + vc, 21,
                "android.permission.INTERNET"), true);
        return FremdApkTestDaten.signiert(FremdApkTestDaten.zip(m, "classes.dex"), cert);
    }

    JSONObject hochladen(byte[] daten) throws Exception {
        JSONObject s = rufe("POST", "/api/apk/start", new JSONObject().put("groesse", daten.length).toString());
        if (!s.optBoolean("ok")) return s;
        String id = s.getString("id");
        JSONObject t = rufe("POST", "/api/apk/teil", new JSONObject().put("id", id).put("nr", 0)
                .put("daten", Base64.getEncoder().encodeToString(daten)).toString());
        assertTrue(t.toString(), t.optBoolean("ok"));
        return rufe("POST", "/api/apk/fertig", new JSONObject().put("id", id).toString());
    }

    void einschalten() throws Exception {
        display = true;
        assertTrue(rufe("POST", "/api/apk/schalter", "{\"an\":true}").optBoolean("ok"));
        display = false;
    }

    @Test
    public void standardAusUndSchalterNurAmDisplay() throws Exception {
        JSONObject s = rufe("GET", "/api/apk", null);
        assertFalse(s.getBoolean("an"));
        assertEquals(409, rufe("POST", "/api/apk/start", "{\"groesse\":10}").getInt("_status"));
        JSONObject fern = rufe("POST", "/api/apk/schalter", "{\"an\":true}");
        assertEquals(403, fern.getInt("_status"));
        assertEquals("nur_display", fern.getString("grund"));
        assertFalse(rufe("GET", "/api/apk", null).getBoolean("an"));
        einschalten();
        assertTrue(rufe("GET", "/api/apk", null).getBoolean("an"));
    }

    @Test
    public void ganzerWegNurMitBestaetigungAmDisplayUndUeberDieApp() throws Exception {
        einschalten();
        byte[] daten = apk("org.beispiel.karte", 7, CERT);
        JSONObject f = hochladen(daten);
        assertTrue(f.toString(), f.optBoolean("ok"));
        JSONObject a = f.getJSONObject("auftrag");
        assertEquals("org.beispiel.karte", a.getString("paket"));
        assertEquals(FremdApkTestDaten.sha256hex(CERT), a.getString("zertifikat"));
        assertTrue(a.getJSONArray("warnungen").toString().contains("herkunft_unbekannt"));
        assertEquals("wartet", a.getString("zustand"));
        assertEquals(1, meldungen.size());
        String id = a.getString("id");

        // von außen: nie installieren
        JSONObject fern = rufe("POST", "/api/apk/installieren", "{\"id\":\"" + id + "\"}");
        assertEquals(403, fern.getInt("_status"));
        assertTrue(bruecke.isEmpty());
        // am Display, aber in Fahrt
        display = true;
        bewegung = "moving";
        assertEquals("nicht_in_p", rufe("POST", "/api/apk/installieren", "{\"id\":\"" + id + "\"}").getString("grund"));
        assertTrue(bruecke.isEmpty());
        // am Display im Stand: geht an die App, sonst nichts
        bewegung = null;
        JSONObject inst = rufe("POST", "/api/apk/installieren", "{\"id\":\"" + id + "\"}");
        assertTrue(inst.toString(), inst.optBoolean("ok"));
        assertEquals(1, bruecke.size());
        JSONObject befehl = bruecke.get(0);
        assertEquals("apk", befehl.getString("command"));
        assertEquals("org.beispiel.karte", befehl.getString("paket"));
        assertEquals(7, befehl.getLong("versionCode"));
        // ein zweites Mal geht nicht, solange es läuft
        assertEquals("laeuft", rufe("POST", "/api/apk/installieren", "{\"id\":\"" + id + "\"}").getString("grund"));

        // Abholen nur mit der Marke, nur einmal, nur die App
        assertEquals(403, rufe("POST", "/api/apk/abholen", "{\"id\":\"" + id + "\",\"marke\":\"falsch\"}").getInt("_status"));
        display = false;
        assertEquals(403, rufe("POST", "/api/apk/abholen", new JSONObject().put("id", id)
                .put("marke", befehl.getString("marke")).toString()).getInt("_status"));
        display = true;
        JSONObject geholt = rufe("POST", "/api/apk/abholen", new JSONObject().put("id", id)
                .put("marke", befehl.getString("marke")).toString());
        assertEquals(200, geholt.getInt("_status"));
        assertEquals(daten.length, geholt.getInt("roh"));
        assertEquals(403, rufe("POST", "/api/apk/abholen", new JSONObject().put("id", id)
                .put("marke", befehl.getString("marke")).toString()).getInt("_status"));

        // Ergebnis: falsche Marke zählt nicht; „installiert“ wird zurückgelesen
        assertEquals(403, rufe("POST", "/api/apk/ergebnis", new JSONObject().put("id", id).put("marke", "x")
                .put("status", "installiert").toString()).getInt("_status"));
        installiert = "package:org.beispiel.karte versionCode:7";
        JSONObject e = rufe("POST", "/api/apk/ergebnis", new JSONObject().put("id", id)
                .put("marke", befehl.getString("ergebnis")).put("status", "installiert").toString());
        assertEquals("installiert", e.getString("ergebnis"));
        JSONObject stand = rufe("GET", "/api/apk", null);
        assertEquals(0, stand.getJSONArray("auftraege").length());
        assertEquals("installiert", stand.getJSONArray("letzte").getJSONObject(0).getString("ergebnis"));
        assertEquals(0, ApkApiHandler.anzahl());
    }

    @Test
    public void erfolgOhneBelegIstUnbelegt() throws Exception {
        einschalten();
        String id = hochladen(apk("org.beispiel.b", 3, CERT)).getJSONObject("auftrag").getString("id");
        display = true;
        assertTrue(rufe("POST", "/api/apk/installieren", "{\"id\":\"" + id + "\"}").optBoolean("ok"));
        JSONObject e = rufe("POST", "/api/apk/ergebnis", new JSONObject().put("id", id)
                .put("marke", bruecke.get(0).getString("ergebnis")).put("status", "installiert").toString());
        assertEquals("unbelegt", e.getString("ergebnis"));
    }

    @Test
    public void geschuetztUndFremdeSignaturWerdenNichtAngenommen() throws Exception {
        einschalten();
        JSONObject g = hochladen(apk("at.greenchili.surfmate", 999, CERT));
        assertEquals(422, g.getInt("_status"));
        assertEquals("geschuetzt", g.getString("grund"));
        g = hochladen(apk("at.greenchili.panoptes.launcher", 999, CERT));
        assertEquals("geschuetzt", g.getString("grund"));
        g = hochladen(apk("com.byd.launcher", 999, CERT));
        assertEquals("geschuetzt", g.getString("grund"));
        // installierte App mit anderem Zertifikat → kein Update darüber
        File alt = FremdApkTestDaten.datei(apk("org.beispiel.c", 1, CERT_B));
        installiert = "package:org.beispiel.c versionCode:1";
        pfad = "package:" + alt.getAbsolutePath().replace('\\', '/') + "\n";
        JSONObject f = hochladen(apk("org.beispiel.c", 2, CERT));
        // unter Windows ist der Testpfad kein „package:/…“, dann greift schon die Lese-Sperre – beides lehnt ab
        assertTrue(f.toString(), Arrays.asList("fremde_signatur", "signatur_installiert_unlesbar").contains(f.getString("grund")));
        assertEquals(0, ApkApiHandler.anzahl());
        assertEquals(0, new File(basis, "auftraege").list() == null ? 0 : new File(basis, "auftraege").list().length);
        assertTrue(bruecke.isEmpty());
    }

    @Test
    public void keineApkUndZuGross() throws Exception {
        einschalten();
        JSONObject k = hochladen("kein zip".getBytes(StandardCharsets.UTF_8));
        assertEquals("kein_apk", k.getString("grund"));
        JSONObject z = rufe("POST", "/api/apk/start", new JSONObject().put("groesse", 151L * 1024 * 1024).toString());
        assertEquals(413, z.getInt("_status"));
    }

    @Test
    public void ausschaltenVerwirftWartendeUndVerwerfenGeht() throws Exception {
        einschalten();
        String id = hochladen(apk("org.beispiel.d", 1, CERT)).getJSONObject("auftrag").getString("id");
        assertTrue(rufe("POST", "/api/apk/verwerfen", "{\"id\":\"" + id + "\"}").optBoolean("ok"));
        assertEquals(0, ApkApiHandler.anzahl());
        hochladen(apk("org.beispiel.e", 1, CERT));
        assertEquals(1, ApkApiHandler.anzahl());
        display = true;
        rufe("POST", "/api/apk/schalter", "{\"an\":false}");
        assertEquals(0, ApkApiHandler.anzahl());
    }

    @Test
    public void katalogIstNurLinks() throws Exception {
        JSONObject k = rufe("GET", "/api/apk/katalog", null);
        assertTrue(k.getJSONArray("apps").length() >= 5);
        assertFalse(k.toString().contains(".apk\""));
    }

    // ------------------------------------------------------------------ Rechte

    static final String[] HOCHLADEN = {"/api/apk/start", "/api/apk/teil", "/api/apk/fertig", "/api/apk/abbrechen",
            "/api/apk/verwerfen"};
    static final String[] NUR_DISPLAY = {"/api/apk/schalter", "/api/apk/installieren", "/api/apk/abholen",
            "/api/apk/ergebnis"};

    @Test
    public void kopplungenNurArtHandyMitRechtUndNieInstallieren() {
        for (String p : HOCHLADEN) {
            assertFalse("handy darf " + p, ExternGuard.blocks("POST", p, "handy"));
            assertTrue("dienst " + p, ExternGuard.blocks("POST", p, "dienst"));
            assertTrue("cockpit " + p, ExternGuard.blocks("POST", p, "cockpit"));
            assertEquals(Kopplungen.RECHT_APPS_INSTALLIEREN, ExternGuard.noetigesRecht(p));
        }
        assertFalse(ExternGuard.blocks("GET", "/api/apk", "handy"));
        assertEquals(Kopplungen.RECHT_APPS_INSTALLIEREN, ExternGuard.noetigesRecht("/api/apk"));
        for (String p : NUR_DISPLAY) {
            assertTrue("Kopplung " + p, ExternGuard.blocks("POST", p, "handy"));
            assertTrue("Kopplung " + p, ExternGuard.blocks("POST", p, "pc"));
        }
        assertFalse(ExternGuard.rechtReicht(Kopplungen.RECHT_APPS_INSTALLIEREN, r -> false));
        JSONObject a = ExternGuard.rechtFehltAntwort(Kopplungen.RECHT_APPS_INSTALLIEREN);
        assertEquals("nicht_erlaubt", a.optString("grund"));
    }

    @Test
    public void webSitzungNurMitRechtUndNieInstallieren() {
        for (String p : HOCHLADEN) {
            assertTrue(p, WebHandyGuard.blocks("POST", p));
            assertFalse(p, WebHandyGuard.apkErlaubt("POST", p, false));
            assertTrue(p, WebHandyGuard.apkErlaubt("POST", p, true));
        }
        assertTrue(WebHandyGuard.apkErlaubt("GET", "/api/apk", true));
        for (String p : NUR_DISPLAY) {
            assertTrue(p, WebHandyGuard.blocks("POST", p));
            assertFalse(p, WebHandyGuard.apkErlaubt("POST", p, true));
        }
        assertFalse(WebHandyGuard.apkErlaubt("POST", "/api/apk/../apk/installieren", true));
    }

    @Test
    public void rechtNieAutomatischNurDisplayVergibt() {
        assertTrue(Kopplungen.RECHTE.contains(Kopplungen.RECHT_APPS_INSTALLIEREN));
        assertTrue(Kopplungen.NUR_DISPLAY_RECHTE.contains(Kopplungen.RECHT_APPS_INSTALLIEREN));
        assertFalse(Kopplungen.BESITZER_BUENDEL.contains(Kopplungen.RECHT_APPS_INSTALLIEREN));
        assertFalse(Kopplungen.BESITZER_SELBST.contains(Kopplungen.RECHT_APPS_INSTALLIEREN));
        for (String art : Arrays.asList("cockpit", "homeassistant", "dienst", Kopplungen.ART_PC, "web")) {
            assertFalse(art, Kopplungen.rechteDerArt(art).contains(Kopplungen.RECHT_APPS_INSTALLIEREN));
        }
    }

    @Test
    public void automationenUndKiKommenNichtRan() throws Exception {
        Method erlaubt = HttpServer.class.getDeclaredMethod("isAutomationAllowed", String.class);
        erlaubt.setAccessible(true);
        for (String p : new String[]{"/api/apk", "/api/apk/schalter", "/api/apk/installieren", "/api/apk/start",
                "/api/apk/fertig", "/api/apk/abholen", "/api/apk/ergebnis"}) {
            assertFalse(p, (Boolean) erlaubt.invoke(null, p));
        }
        for (String p : new String[]{"/api/apk/schalter", "/api/apk/installieren", "/api/apk/fertig", "/api/apk/ergebnis"}) {
            boolean pflicht = false;
            for (String q : BefehlsLog.PFLICHT_PFADE) if (p.startsWith(q)) pflicht = true;
            assertTrue("Befehls-Log " + p, pflicht);
        }
        assertNull(null);
    }
}
