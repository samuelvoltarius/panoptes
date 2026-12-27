package at.greenchili.surfmate.appupdate;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import at.greenchili.surfmate.testutil.Quelltext;

import org.json.JSONObject;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 0.1.43.59 (Befund Auto 27.12.: Selbst-Update auf 0.1.43.58 um 02:18, Launcher blieb auf vC 52, uebersprungenGrund null):
 * der Launcher kommt auch bei einem Update von selbst mit, der Grund übersteht den Neustart, Ruhezeiten verschieben nur.
 */
public class SelbstUpdateLauncherTest {

    @Rule public TemporaryFolder tmp = new TemporaryFolder();

    static final long MIN = 60_000L;
    final byte[] daten = "apk (Attrappe)".getBytes(StandardCharsets.UTF_8);
    final Map<String, String> cfg = new HashMap<>();
    final Map<String, String> texte = new HashMap<>();
    final List<String> installiert = new ArrayList<>();
    final List<String> skripte = new ArrayList<>();
    final List<String> updateLog = new ArrayList<>();
    AppUpdateTest.RangeNetz netz;
    long jetzt = UpdateRuheTest.um("2026-12-27T12:00:00");
    ZoneId zone = UpdateRuheTest.WIEN;
    String neustart;
    int panoptesVc = 8, launcherVc = 16;
    boolean aus = true;
    String launcherZert = Freigabe.ZERTIFIKAT, panoptesZert = Freigabe.ZERTIFIKAT;
    File basis;
    File dd;
    AppUpdateDienst d;

    void neu() throws Exception {
        if (basis == null) {
            basis = tmp.newFolder("b");
            dd = tmp.newFolder("d");
            cfg.put("modus", UpdateRegel.MODUS_KORREKTUREN);
            String sha = FremdApkTestDaten.sha256hex(daten);
            String v = AppUpdateTest.vj(9, "0.1.7.1", "stabil", "v0.1.7.1", sha);
            texte.put(AppUpdateTest.LATEST, v.substring(0, v.length() - 1) + ",\"launcher\":" + LauncherUpdateTest.launcher(17, sha) + "}");
            netz = new AppUpdateTest.RangeNetz(daten, texte);
        }
        d = new AppUpdateDienst(netz, new AppUpdateDienst.Umgebung() {
            @Override public int installierterVc() { return panoptesVc; }
            @Override public String installierteVersion() { return panoptesVc == 8 ? "0.1.7" : "0.1.7.1"; }
            @Override public Object[] autoAus() { return new Object[]{aus, aus ? null : "cloud_gate_car_on"}; }
            @Override public double kmh() { return 0; }
            @Override public Boolean accAus() { return aus; }
            @Override public String config(String key) { return cfg.get(key); }
            @Override public File basis() { return basis; }
            @Override public File arbeitsordner() { return dd; }
            @Override public String installiertesZertifikat() { return Freigabe.ZERTIFIKAT; }
            @Override public String skript(File apk) { return "#!/system/bin/sh\n"; }
            @Override public void starteAbgekoppelt(File s, File apk, String key, int vc, String tag) { skripte.add(tag); }
            @Override public long jetzt() { return jetzt; }
            @Override public String netz() { return UpdateRegel.NETZ_WLAN; }
            @Override public String fahrsperre() { return null; }
            @Override public Boolean gangP() { return true; }
            @Override public boolean waechterEreignis() { return false; }
            @Override public boolean aufnahmeLaeuft() { return false; }
            @Override public ZoneId ruheZone() { return zone; }
            @Override public String neustartZeit() { return neustart; }
            @Override public LauncherPaket.Stand launcherStand() {
                return launcherVc < 0 ? LauncherPaket.unbekannt() : LauncherPaket.ausAusgabe(launcherVc == 0
                        ? LauncherPaket.ENDE + "\n" : LauncherNachholenTest.installiert(launcherVc));
            }
            @Override public String launcherInstallieren(File apk) { installiert.add(apk.getName()); launcherVc = 17; return null; }
            @Override public void updateLog(String zeile) { updateLog.add(zeile); }
        });
        d.launcherZertifikatLeser = a -> launcherZert;
        d.panoptesZertifikatLeser = a -> panoptesZert;
    }

    /** Zwei Takte im Abstand der zehn Minuten „Auto aus“. */
    void zweiTakte() {
        d.takt();
        jetzt += UpdateRegel.AUTOMATISCH_NACH_MS + 1000;
        d.takt();
    }

    /** Der Kern der neuen Version startet: Sperre des Skripts weg, versionCode neu. */
    void neustartAufNeu() throws Exception {
        panoptesVc = 9;
        File sperre = new File(basis, ".deploy.lock");
        assertTrue(new File(sperre, "info").delete() && sperre.delete());
        neu();
    }

    // ------------------------------------------------------------- Launcher kommt mit

    @Test
    public void vonSelbst_launcherKommtMit() throws Exception {
        neu();
        zweiTakte();
        assertEquals("Launcher vor dem Panoptes-Skript", 1, installiert.size());
        assertEquals(1, skripte.size());
        assertTrue(updateLog.toString(), updateLog.get(0).contains("kommt mit dem Panoptes-Update mit"));
        assertEquals(0, d.nachholenVcJetzt());
    }

    @Test
    public void vonSelbst_nichtInstallierterLauncherKommtNieNeu_grundUeberstehtNeustart() throws Exception {
        launcherVc = 0;
        neu();
        zweiTakte();
        assertTrue(installiert.isEmpty());
        assertEquals("Panoptes läuft trotzdem", 1, skripte.size());
        neustartAufNeu();
        JSONObject l = d.status("de").getJSONObject("launcher");
        assertEquals(AppUpdateDienst.UEBERSPRUNGEN_NICHT_INSTALLIERT, l.getString("uebersprungenGrund"));
        assertEquals(jetzt, l.getLong("uebersprungenUm"));
    }

    @Test
    public void vonSelbst_falschesZertifikat_launcherNie() throws Exception {
        launcherZert = "falsch";
        neu();
        zweiTakte();
        assertTrue(installiert.isEmpty());
        assertEquals("nach falscher Signatur nicht nachholen", 0, d.nachholenVcJetzt());
        assertEquals(1, skripte.size());
    }

    @Test
    public void falschesPanoptesZertifikat_nichtsWirdInstalliert() throws Exception {
        panoptesZert = "falsch";
        neu();
        zweiTakte();
        assertTrue(installiert.isEmpty() && skripte.isEmpty());
    }

    @Test
    public void nurMelden_nieVonSelbst() throws Exception {
        neu();
        cfg.put("modus", "melden");
        zweiTakte();
        assertTrue(installiert.isEmpty() && skripte.isEmpty());
    }

    // ------------------------------------------------------------- vom alten Updater liegengeblieben

    /** Stand, den der Updater bis 0.1.43.58 hinterlässt: Panoptes still neu, Launcher alt, nichts vorgemerkt. */
    void altesSelbstUpdate() throws Exception {
        neu();
        d.pruefen();
        File f = new File(basis, "appupdate_stand.json");
        JSONObject j = new JSONObject(new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8)).put("stillVc", 9);
        Files.write(f.toPath(), j.toString().getBytes(StandardCharsets.UTF_8));
        panoptesVc = 9;
        neu();
    }

    @Test
    public void altesSelbstUpdate_launcherWirdNachgeholt() throws Exception {
        altesSelbstUpdate();
        d.takt();
        assertEquals(17, d.nachholenVcJetzt());
        assertTrue("erst nach zehn Minuten Auto aus", installiert.isEmpty());
        neu();   // übersteht den Neustart
        zweiTakte();
        assertEquals(1, installiert.size());
        assertEquals(0, d.nachholenVcJetzt());
        assertTrue("Panoptes selbst nicht noch einmal", skripte.isEmpty());
    }

    @Test
    public void altesSelbstUpdate_nurBeiAutoAus_nieInRuhezeit_nurMitModus() throws Exception {
        altesSelbstUpdate();
        aus = false;
        zweiTakte();
        assertTrue("Auto an", installiert.isEmpty());
        aus = true;
        jetzt = UpdateRuheTest.um("2026-12-27T21:55:00");
        zweiTakte();              // 22:05
        assertTrue("Ruhezeit", installiert.isEmpty());
        cfg.put("modus", "melden");
        jetzt = UpdateRuheTest.um("2026-12-27T22:30:00");
        zweiTakte();
        assertTrue("Modus umgestellt", installiert.isEmpty());
        cfg.put("modus", UpdateRegel.MODUS_KORREKTUREN);
        zweiTakte();
        assertEquals("verschoben, nicht verworfen", 1, installiert.size());
    }

    @Test
    public void autoGehtBeimLadenAn_nichtsWirdInstalliert() throws Exception {
        altesSelbstUpdate();
        d.takt();
        jetzt += UpdateRegel.AUTOMATISCH_NACH_MS + 1000;
        netz.nachStueck = () -> aus = false;
        d.takt();
        assertEquals(1, netz.stuecke);
        assertTrue(installiert.isEmpty());
        assertEquals(17, d.nachholenVcJetzt());
    }

    @Test
    public void altesSelbstUpdate_nichtsZuTun() throws Exception {
        for (int vc : new int[]{0, 17, 18}) {
            launcherVc = vc;
            basis = null;
            tmp.delete();
            tmp.create();
            altesSelbstUpdate();
            d.takt();
            assertEquals("Launcher vC " + vc, 0, d.nachholenVcJetzt());
        }
    }

    @Test
    public void getipptesUpdateMerktNichtsVonSelbst() throws Exception {
        altesSelbstUpdate();
        File f = new File(basis, "appupdate_stand.json");
        JSONObject j = new JSONObject(new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8)).put("stillVc", 0);
        Files.write(f.toPath(), j.toString().getBytes(StandardCharsets.UTF_8));
        neu();
        d.takt();
        assertEquals(0, d.nachholenVcJetzt());
    }

    // ------------------------------------------------------------- Ruhezeiten

    @Test
    public void ruhezeit_verschiebt_grundImStatus_danachKommtEs() throws Exception {
        jetzt = UpdateRuheTest.um("2026-12-27T02:00:00");
        neu();
        zweiTakte();
        assertTrue(skripte.isEmpty() && installiert.isEmpty());
        assertEquals("auch kein Laden", 0, netz.stuecke);
        JSONObject s = d.status("de");
        assertEquals("nacht", s.getJSONObject("ruhezeit").getString("grund"));
        long bis = UpdateRuheTest.um("2026-12-27T03:16:00");
        assertEquals(bis, s.getJSONObject("ruhezeit").getLong("bis"));
        assertEquals(bis, s.getLong("automatischGeplant"));
        jetzt = bis;
        assertTrue(d.status("de").isNull("ruhezeit"));
        d.takt();
        assertEquals(1, skripte.size());
    }

    @Test
    public void ruhezeit_umDenNeustart() throws Exception {
        jetzt = UpdateRuheTest.um("2026-12-27T18:20:00");
        neustart = "1798305359";   // 18:15:59
        neu();
        zweiTakte();
        assertTrue(skripte.isEmpty());
        assertEquals("neustart", d.status("de").getJSONObject("ruhezeit").getString("grund"));
        neustart = "kaputt";       // nicht lesbar: nur die festen Zeiten
        d.takt();
        assertEquals(1, skripte.size());
    }

    @Test
    public void vorgemerktUndGetipptBleibenErlaubt() throws Exception {
        jetzt = UpdateRuheTest.um("2026-12-27T02:00:00");
        neu();
        cfg.put("modus", "melden");
        d.pruefen();
        assertTrue("Tipp geht jederzeit", d.status("de").getBoolean("installierbar"));
        assertTrue(d.status("de").isNull("ruhezeit"));
        FernUpdate fern = new FernUpdate(new FernUpdate.Umgebung() {
            @Override public JSONObject status(String sprache) { return d.status(sprache); }
            @Override public String installieren(int versionCode) { return "zuendung_an"; }
            @Override public String fahrsperre() { return null; }
            @Override public void telegram(String version, String geraet) { }
            @Override public File basis() { return basis; }
            @Override public long jetzt() { return jetzt; }
        });
        assertTrue(d.hinweisInstallieren(fern, "0.1.7.1", "de").getBoolean("vorgemerkt"));
        zweiTakte();
        assertEquals("aus einem Tipp vorgemerkt", 1, skripte.size());
    }

    @Test
    public void langerDownloadInDieRuhezeit_nichtsInstalliert_nichtNochmalLaden() throws Exception {
        jetzt = UpdateRuheTest.um("2026-12-27T01:20:00");
        neu();
        d.takt();
        netz.nachStueck = () -> jetzt = UpdateRuheTest.um("2026-12-27T01:50:00");   // das Laden dauerte
        jetzt += UpdateRegel.AUTOMATISCH_NACH_MS + 1000;
        d.takt();
        assertTrue(skripte.isEmpty() && installiert.isEmpty());
        assertFalse(new File(basis, ".deploy.lock").exists());
        assertEquals(1, netz.stuecke);
        netz.nachStueck = null;
        jetzt = UpdateRuheTest.um("2026-12-27T03:20:00");
        d.takt();
        assertEquals(1, skripte.size());
        assertEquals("Panoptes einmal, Launcher einmal geladen", 2, netz.stuecke);
    }

    @Test
    public void launcherDownloadInDieRuhezeit_beidesSpaeter() throws Exception {
        jetzt = UpdateRuheTest.um("2026-12-27T01:20:00");
        neu();
        d.takt();
        jetzt += UpdateRegel.AUTOMATISCH_NACH_MS + 1000;
        netz.nachStueck = () -> { if (netz.stuecke == 2) jetzt = UpdateRuheTest.um("2026-12-27T01:50:00"); };
        d.takt();
        assertTrue(updateLog.toString(), skripte.isEmpty() && installiert.isEmpty());
        assertEquals(17, d.nachholenVcJetzt());
        jetzt = UpdateRuheTest.um("2026-12-27T03:20:00");
        d.takt();
        assertEquals(1, skripte.size());
        assertEquals(1, installiert.size());
        assertEquals(2, netz.stuecke);
        assertEquals(0, d.nachholenVcJetzt());
    }

    @Test
    public void amGeraetEchteZoneUndNeustartzeit() throws Exception {
        String q = Quelltext.lies(Paths.get("src/main/java/at/greenchili/surfmate/appupdate/AppUpdateDienst.java"));
        assertTrue(q.contains("ruheZone() { return java.time.ZoneId.systemDefault(); }"));
        assertTrue(q.contains("SystemWert.lies(UpdateRuhe.NEUSTART_EIGENSCHAFT)"));
        assertTrue(q.contains("panoptesZertifikatLeser = ApkZertifikat::sha256;"));
        assertEquals("persist.sys.cloud_reboot_time", UpdateRuhe.NEUSTART_EIGENSCHAFT);
    }
}
