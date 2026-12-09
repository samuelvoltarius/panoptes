package at.greenchili.surfmate.appupdate;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.json.JSONObject;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 0.1.43.42 (Entscheidung Koordination nach Befund Auto 09.12.): Das Launcher-Tor liest den FRISCHEN Gang
 * ({@code GearMonitor.gangFrisch}), nicht den rohen Snapshot. Ein veralteter Gang ist unbekannt und sperrt allein
 * nicht; Tempo, eine belegte Fahrsperre und ein frischer Gang ungleich P sperren weiter. Das Panoptes-Tor bleibt.
 */
public class LauncherFrischerGangTest {

    @Rule public TemporaryFolder tmp = new TemporaryFolder();

    /** Roher Snapshot: alter Gang D vom Einparken (Zündung aus, Poller gestoppt). */
    Boolean gangRoh = Boolean.FALSE;
    /** Frischer Gang: null = nicht frisch. */
    Boolean gangFrisch;
    double kmh = 0;
    String fahrsperre;
    final List<String> updateLog = new ArrayList<>();

    AppUpdateDienst dienst() throws Exception {
        File basis = tmp.newFolder();
        File dd = tmp.newFolder();
        Map<String, String> texte = new HashMap<>();
        texte.put(AppUpdateTest.LATEST, LauncherUpdateTest.vjMitLauncher(LauncherUpdateTest.launcher(17,
                LauncherUpdateTest.SHA1)));
        AppUpdateDienst d = new AppUpdateDienst(new AppUpdateTest.RangeNetz(new byte[]{1, 2, 3}, texte),
                new AppUpdateDienst.Umgebung() {
                    @Override public int installierterVc() { return 8; }
                    @Override public String installierteVersion() { return "0.1.7"; }
                    @Override public Object[] autoAus() { return new Object[]{true, null}; }
                    @Override public double kmh() { return kmh; }
                    @Override public Boolean accAus() { return true; }
                    @Override public String config(String key) { return null; }
                    @Override public File basis() { return basis; }
                    @Override public File arbeitsordner() { return dd; }
                    @Override public String installiertesZertifikat() { return Freigabe.ZERTIFIKAT; }
                    @Override public String skript(File apk) { return "#!/system/bin/sh\n"; }
                    @Override public void starteAbgekoppelt(File s, File apk, String key, int vc, String tag) { }
                    @Override public long jetzt() { return 100_000_000L; }
                    @Override public String netz() { return UpdateRegel.NETZ_WLAN; }
                    @Override public String fahrsperre() { return fahrsperre; }
                    @Override public Boolean gangP() { return gangRoh; }
                    @Override public Boolean gangPFrisch() { return gangFrisch; }
                    @Override public LauncherPaket.Stand launcherStand() {
                        return LauncherPaket.ausListe("package:" + LauncherPaket.PAKET + " versionCode:16 uid:10123");
                    }
                    @Override public LauncherPaket.Stand launcherStandFrisch() {
                        return LauncherPaket.ausAusgabe("package:" + LauncherPaket.PAKET + " versionCode:16 uid:10123\n"
                                + LauncherPaket.ENDE + "\n");
                    }
                    @Override public String launcherInstallieren(File apk) { return null; }
                    @Override public void updateLog(String zeile) { updateLog.add(zeile); }
                });
        d.pruefen();
        return d;
    }

    static Object nichtWeil(AppUpdateDienst d) {
        JSONObject s = d.launcherStatus();
        return s.isNull("nichtWeil") ? null : s.opt("nichtWeil");
    }

    @Test
    public void alterGangD_nichtFrisch_tempo0_ohneSperre_darf() throws Exception {
        AppUpdateDienst d = dienst();
        gangRoh = Boolean.FALSE;   // roher Snapshot hätte „nicht_in_p“ ergeben
        gangFrisch = null;
        assertNull(nichtWeil(d));
        assertTrue(d.launcherStatus().getBoolean("installierbar"));
        // auch die Mitnahme beim gemeinsamen Update: Tor offen, „kommt mit“
        d.laufDarfLauncher = true;
        d.launcherMitnehmen(d.verfuegbarJetzt());
        d.laufDarfLauncher = false;
        assertTrue(updateLog.toString(), updateLog.get(0).contains("kommt mit dem Panoptes-Update mit"));
    }

    @Test
    public void frischerGangD_nichtInP() throws Exception {
        AppUpdateDienst d = dienst();
        gangFrisch = Boolean.FALSE;
        assertEquals(LauncherRegel.NICHT_IN_P, nichtWeil(d));
        assertEquals(LauncherRegel.NICHT_IN_P, d.launcherInstallieren(17, false));
        d.laufDarfLauncher = true;
        d.launcherMitnehmen(d.verfuegbarJetzt());
        d.laufDarfLauncher = false;
        assertTrue(updateLog.toString(), updateLog.get(0).contains("kommt jetzt nicht mit: " + LauncherRegel.NICHT_IN_P));
    }

    @Test
    public void tempo5_beiUnbekanntemGang_faehrt() throws Exception {
        AppUpdateDienst d = dienst();
        gangFrisch = null;
        kmh = 5;
        assertEquals(LauncherRegel.FAEHRT, nichtWeil(d));
        assertEquals(LauncherRegel.FAEHRT, d.launcherInstallieren(17, false));
    }

    @Test
    public void belegteFahrsperre_faehrt() throws Exception {
        AppUpdateDienst d = dienst();
        gangFrisch = Boolean.TRUE;
        fahrsperre = "gear_unknown";
        assertEquals(LauncherRegel.FAEHRT, nichtWeil(d));
        fahrsperre = "state_unknown";   // ACC nicht lesbar ohne Bewegungshinweis: sperrt weiter nicht
        assertNull(nichtWeil(d));
    }

    @Test
    public void frischerGang_abbildung() {
        assertEquals(Boolean.TRUE, LauncherRegel.gangP(1));        // P
        for (int g = 2; g <= 6; g++) assertEquals(Boolean.FALSE, LauncherRegel.gangP(g));   // R N D M S
        assertNull("veraltet / nicht verfügbar", LauncherRegel.gangP(Integer.MIN_VALUE));
        assertNull(LauncherRegel.gangP(0));
        assertNull(LauncherRegel.gangP(7));
        // Spiegel der GearMonitor-Kennungen stimmt
        assertEquals(at.greenchili.surfmate.monitor.GearMonitor.GEAR_P, LauncherRegel.GANG_P);
        assertEquals(at.greenchili.surfmate.monitor.GearMonitor.GEAR_S, LauncherRegel.GANG_S);
        assertEquals(at.greenchili.surfmate.byd.BydVehicleData.UNAVAILABLE, Integer.MIN_VALUE);
    }

    @Test
    public void panoptesTorBleibtBeimRohenGang() throws Exception {
        // Quelltext: das Panoptes-Tor (getippt, Vormerkung) liest weiter env.gangP(), nur launcherLage den frischen
        AppUpdateDienst d = dienst();
        assertFalse(d.env.gangP());
        String src = new String(java.nio.file.Files.readAllBytes(quelle()), java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(src.contains("UpdateRegel.nichtWeilGetippt(l, env.fahrsperre(), env.gangP(),"));
        assertTrue(src.contains("l.gangP = env.gangPFrisch();"));
    }

    private static java.nio.file.Path quelle() {
        String rel = "src/main/java/at/greenchili/surfmate/appupdate/AppUpdateDienst.java";
        java.nio.file.Path p = java.nio.file.Paths.get(rel);
        return java.nio.file.Files.exists(p) ? p : java.nio.file.Paths.get("app").resolve(rel);
    }
}
