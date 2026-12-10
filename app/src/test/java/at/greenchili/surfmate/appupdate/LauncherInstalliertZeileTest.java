package at.greenchili.surfmate.appupdate;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import at.greenchili.surfmate.testutil.Quelltext;

/**
 * 0.1.43.43 (Befund Auto 09.12., .41 → .42): In update.log stand „Launcher 0.1.43.42 (vC 37) kommt mit …“, der
 * Paketmanager meldete den Launcher 10 s später installiert – eine Zeile „installiert“ fehlte. Ursache: das Update
 * führt der Updater der <b>alten</b> App aus; .41 schrieb den Erfolg nur ins Log ({@code logger.info}), erst .42
 * auch in update.log. Hier festgehalten:
 * <ul>
 *   <li>Jede Launcher-Installation (Mitnahme, Nachholen, Knopf) schreibt genau eine Zeile
 *       „Launcher 0.1.x (vC n) installiert“; ein Abbruch schreibt keine.</li>
 *   <li>update.log wird nur angehängt, nie gekürzt – weder von Panoptes noch vom Update-Skript.</li>
 * </ul>
 */
public class LauncherInstalliertZeileTest {

    @Rule public TemporaryFolder tmp = new TemporaryFolder();

    static final Pattern INSTALLIERT = Pattern.compile("^Launcher 0\\.1\\.8 \\(vC 17\\) installiert$");
    static final Pattern ZEITSTEMPEL = Pattern.compile("^\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2} .+$");

    final List<String> updateLog = Collections.synchronizedList(new ArrayList<>());
    final Map<String, String> texte = new HashMap<>();
    final List<File> installiert = Collections.synchronizedList(new ArrayList<>());
    final byte[] daten = "launcher-apk (Attrappe, Zertifikat kommt aus dem Test-Leser)".getBytes(StandardCharsets.UTF_8);
    int panoptesVc = 8;
    Boolean gangP = Boolean.TRUE;
    String installFehler;
    String zertifikat = Freigabe.ZERTIFIKAT;
    File basis;

    AppUpdateDienst dienst() throws Exception {
        basis = tmp.newFolder();
        File dd = tmp.newFolder();
        AppUpdateDienst d = new AppUpdateDienst(new AppUpdateTest.RangeNetz(daten, texte), new AppUpdateDienst.Umgebung() {
            @Override public int installierterVc() { return panoptesVc; }
            @Override public String installierteVersion() { return "0.1.7"; }
            @Override public Object[] autoAus() { return new Object[]{true, null}; }
            @Override public double kmh() { return 0; }
            @Override public Boolean accAus() { return true; }
            @Override public String config(String key) { return null; }
            @Override public File basis() { return basis; }
            @Override public File arbeitsordner() { return dd; }
            @Override public String installiertesZertifikat() { return Freigabe.ZERTIFIKAT; }
            @Override public String skript(File apk) { return "#!/system/bin/sh\n"; }
            @Override public void starteAbgekoppelt(File s, File apk, String key, int vc, String tag) { }
            @Override public long jetzt() { return 100_000_000L; }
            @Override public String netz() { return UpdateRegel.NETZ_WLAN; }
            @Override public String fahrsperre() { return null; }
            @Override public Boolean gangP() { return gangP; }
            @Override public LauncherPaket.Stand launcherStand() { return stand(); }
            @Override public LauncherPaket.Stand launcherStandFrisch() { return stand(); }
            @Override public String launcherInstallieren(File apk) { installiert.add(apk); return installFehler; }
            @Override public void updateLog(String zeile) { updateLog.add(zeile); }
        });
        mitLeser(d);
        // Panoptes vC 9 (installiert 8) mit Launcher vC 17 im selben Release, Prüfsumme passt zu den Daten
        texte.put(AppUpdateTest.LATEST, LauncherUpdateTest.vjMitLauncher(LauncherUpdateTest.launcher(17,
                FremdApkTestDaten.sha256hex(daten))));
        d.pruefen();
        return d;
    }

    /** Das Zertifikat liefert der Test (die Attrappe ist keine signierte APK); die Prüfung dahinter bleibt echt. */
    void mitLeser(AppUpdateDienst d) {
        d.launcherZertifikatLeser = apk -> zertifikat;
    }

    static LauncherPaket.Stand stand() {
        return LauncherPaket.ausAusgabe(LauncherNachholenTest.installiert(16));
    }

    int erfolgsZeilen() {
        int n = 0;
        synchronized (updateLog) {
            for (String z : updateLog) if (INSTALLIERT.matcher(z).matches()) n++;
        }
        return n;
    }

    int index(String teil) {
        synchronized (updateLog) {
            for (int i = 0; i < updateLog.size(); i++) if (updateLog.get(i).contains(teil)) return i;
        }
        return -1;
    }

    // ------------------------------------------------------------- genau eine Zeile je Installation

    @Test
    public void mitnahme_installiert_genauEineZeile_nachKommtMit() throws Exception {
        AppUpdateDienst d = dienst();
        LauncherNachholenTest.laufGetippt(d);
        assertEquals(1, installiert.size());
        assertEquals(updateLog.toString(), 1, erfolgsZeilen());
        int mit = index("kommt mit dem Panoptes-Update mit");
        int ok = index(") installiert");
        assertTrue(updateLog.toString(), mit >= 0 && ok > mit);
        assertEquals("nichts gemerkt", 0, d.nachholenVcJetzt());
        assertTrue(d.launcherStatus().isNull("fehler"));
    }

    @Test
    public void nachholen_installiert_genauEineZeile() throws Exception {
        AppUpdateDienst d = dienst();
        gangP = Boolean.FALSE;   // beim Update gesperrt: gemerkt
        LauncherNachholenTest.laufGetippt(d);
        assertEquals(0, erfolgsZeilen());
        assertEquals(17, d.nachholenVcJetzt());

        AppUpdateDienst n = new AppUpdateDienst(d.netz, d.env);   // nach dem Neustart
        mitLeser(n);
        panoptesVc = 9;
        gangP = Boolean.TRUE;
        updateLog.clear();
        n.launcherNachholenTakt();
        assertEquals(1, installiert.size());
        assertEquals(updateLog.toString(), 1, erfolgsZeilen());
        assertTrue("Nachholen-Zeile zählt nicht als zweite Erfolgszeile", index("beendet: installiert") >= 0);
        assertEquals(0, n.nachholenVcJetzt());
    }

    @Test
    public void knopf_installiert_genauEineZeile() throws Exception {
        AppUpdateDienst d = dienst();
        assertNull(d.launcherInstallieren(17, false));
        long bis = System.nanoTime() + 10_000_000_000L;   // Obergrenze, der Faden braucht Millisekunden
        while (erfolgsZeilen() == 0 && System.nanoTime() < bis) Thread.sleep(5);
        assertEquals(1, installiert.size());
        assertEquals(updateLog.toString(), 1, erfolgsZeilen());
    }

    @Test
    public void zweiInstallationen_zweiZeilen() throws Exception {
        AppUpdateDienst d = dienst();
        Freigabe.Launcher f = d.launcherFreigabe(false);
        assertNull(d.launcherAusfuehren(f, false));
        assertNull(d.launcherAusfuehren(f, false));
        assertEquals(2, installiert.size());
        assertEquals("eine Zeile je Installation", 2, erfolgsZeilen());
    }

    // ------------------------------------------------------------- kein Erfolg, keine Erfolgszeile

    @Test
    public void installationScheitert_keineErfolgszeile() throws Exception {
        AppUpdateDienst d = dienst();
        installFehler = "INSTALL_FAILED_TEST";
        assertEquals("installation", d.launcherAusfuehren(d.launcherFreigabe(false), false));
        assertEquals(0, erfolgsZeilen());
        assertTrue(updateLog.toString(), index("Launcher-Update abgebrochen (installation)") >= 0);
    }

    @Test
    public void fremdesZertifikat_keineInstallation_keineErfolgszeile() throws Exception {
        AppUpdateDienst d = dienst();
        zertifikat = "0000000000000000000000000000000000000000000000000000000000000000";
        assertEquals("signatur", d.launcherAusfuehren(d.launcherFreigabe(false), false));
        assertTrue("Prüfung bleibt hinter dem Leser", installiert.isEmpty());
        assertEquals(0, erfolgsZeilen());
    }

    @Test
    public void amGeraetLiestDerLeserDasEchteZertifikat() throws Exception {
        AppUpdateDienst a = dienst();
        AppUpdateDienst d = new AppUpdateDienst(a.netz, a.env);   // ohne Test-Leser
        File keine = tmp.newFile("keine.apk");
        Files.write(keine.toPath(), daten);
        assertNull("Standard: ApkZertifikat (keine signierte APK → null)", d.launcherZertifikatLeser.apply(keine));
        String q = Quelltext.lies(Paths.get("src/main/java/at/greenchili/surfmate/appupdate/AppUpdateDienst.java"));
        assertTrue(q.contains("launcherZertifikatLeser = ApkZertifikat::sha256;"));
        assertEquals("nur der Test setzt den Leser", 1, zaehle(q, "launcherZertifikatLeser ="));
    }

    // ------------------------------------------------------------- eine Stelle, alle Wege

    static int zaehle(String s, String teil) {
        int n = 0;
        for (int i = s.indexOf(teil); i >= 0; i = s.indexOf(teil, i + teil.length())) n++;
        return n;
    }

    @Test
    public void erfolgszeileStehtAnGenauEinerStelle_hinterDerEinzigenInstallation() throws Exception {
        String q = Quelltext.lies(Paths.get("src/main/java/at/greenchili/surfmate/appupdate/AppUpdateDienst.java"));
        assertEquals("ein einziger Installationsaufruf", 1, zaehle(q, "env.launcherInstallieren(apk)"));
        assertEquals("Erfolgszeile nur einmal (plus Definition)", 2, zaehle(q, "launcherInstalliertZeile("));
        int inst = q.indexOf("env.launcherInstallieren(apk)");
        int zeile = q.indexOf("launcherInstalliertZeile(f)");
        int log = q.indexOf("env.updateLog(ok)");
        assertTrue(inst > 0 && zeile > inst && log > zeile);
        assertEquals("Launcher 0.1.43.43 (vC 38) installiert", AppUpdateDienst.launcherInstalliertZeile(
                Freigabe.Launcher.lies(new org.json.JSONObject("{\"versionCode\":38,\"versionName\":\"0.1.43.43\","
                        + "\"apk\":\"panoptes-launcher-0.1.43.43.apk\",\"sha256\":\"" + LauncherUpdateTest.SHA1 + "\"}"))));
    }

    // ------------------------------------------------------------- update.log bleibt erhalten

    @Test
    public void updateLog_haengtAn_mitZeitstempel_alteZeilenBleiben() throws Exception {
        File dir = new File(tmp.getRoot(), "surfmate-migration");
        assertTrue(dir.mkdirs());
        File log = new File(dir, "update.log");
        Files.write(log.toPath(), "2026-12-09 19:33:52 Launcher 0.1.43.42 (vC 37) kommt mit\n".getBytes(StandardCharsets.UTF_8));
        assertTrue(AppUpdateDienst.updateLogAnhaengen(dir, "Launcher 0.1.43.42 (vC 37) installiert", 1_000L));
        assertTrue(AppUpdateDienst.updateLogAnhaengen(dir, "=== Update startet ===", 2_000L));
        List<String> z = Files.readAllLines(log.toPath(), StandardCharsets.UTF_8);
        assertEquals(z.toString(), 3, z.size());
        assertTrue(z.get(0).endsWith("kommt mit"));
        assertTrue(z.get(1).endsWith(" Launcher 0.1.43.42 (vC 37) installiert"));
        for (String s : z) assertTrue(s, ZEITSTEMPEL.matcher(s).matches());
    }

    @Test
    public void updateLog_ordnerFehltUndGehtNichtAnzulegen_false() throws Exception {
        File datei = tmp.newFile("kein-ordner");
        assertFalse(AppUpdateDienst.updateLogAnhaengen(new File(datei, "unter"), "x", 1L));
    }

    @Test
    public void skriptHaengtNurAn() throws Exception {
        for (String p : new String[] {"src/main/assets/deploy/update-on-car.sh", "../deploy/update-on-car.sh"}) {
            String s = Quelltext.lies(Paths.get(p));
            assertTrue(p, s.contains("LOG=/sdcard/surfmate-migration/update.log"));
            for (String zeile : s.split("\n")) {
                String t = zeile.trim();
                if (t.startsWith("#")) continue;
                if (t.contains("$LOG") || t.contains("${LOG}")) {
                    assertTrue(p + ": nur anhängen: " + t, t.contains("tee -a \"$LOG\"") || t.contains(">> \"$LOG\""));
                }
                assertFalse(p + ": " + t, t.matches(".*(rm|mv|truncate|:>|cp)\\b.*update\\.log.*"));
            }
        }
    }
}
