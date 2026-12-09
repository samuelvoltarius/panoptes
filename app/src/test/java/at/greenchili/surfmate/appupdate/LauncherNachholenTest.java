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
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 0.1.43.42 (Befund Auto 09.12., 0.1.43.40 → .41): „Launcher 0.1.43.41 (vC 36) kommt mit“ stand in update.log,
 * in derselben Sekunde startete das Panoptes-Skript, der Launcher blieb auf vC 35 – ohne einen Grund irgendwo.
 * <ul>
 *   <li>Jeder Abbruch steht mit Grund in update.log (nicht mehr nur gedrosselt im Speicher).</li>
 *   <li>Das Launcher-Tor wird vor „kommt mit“ geprüft; ist es zu, steht das so da.</li>
 *   <li>Ein gewollter, aber liegengebliebener Launcher wird dauerhaft gemerkt und nach dem Neustart nachgeholt –
 *       erst wenn Panoptes auf der neuen Version steht, keine Deploy-Sperre mehr liegt und das Tor offen ist.</li>
 *   <li>Sicherheitsprüfungen bleiben: Prüfsumme, Signatur, Tor; nie neu aufs Gerät; begrenzte Versuche und Zeit.</li>
 * </ul>
 */
public class LauncherNachholenTest {

    @Rule public TemporaryFolder tmp = new TemporaryFolder();

    static final String ZEILE = "package:" + LauncherPaket.PAKET + " versionCode:%d uid:10123";

    final List<String> updateLog = new ArrayList<>();
    final Map<String, String> texte = new HashMap<>();
    final List<File> installiert = new ArrayList<>();
    int panoptesVc = 8;
    /** Launcher am Gerät: >0 installiert, 0 sicher nicht installiert, −1 unbekannt. */
    int launcherAmGeraet = 16;
    int standLesungen;
    Boolean gangP = Boolean.TRUE;
    String fahrsperre;
    long jetzt = 100_000_000L;
    File basis;

    static String installiert(int vc) {
        return String.format(ZEILE, vc) + "\n" + LauncherPaket.ENDE + "\n";
    }

    AppUpdateDienst dienst() throws Exception {
        basis = tmp.newFolder();
        File dd = tmp.newFolder();
        byte[] daten = "keine echte apk".getBytes(StandardCharsets.UTF_8);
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
            @Override public long jetzt() { return jetzt; }
            @Override public String netz() { return UpdateRegel.NETZ_WLAN; }
            @Override public String fahrsperre() { return fahrsperre; }
            @Override public Boolean gangP() { return gangP; }
            @Override public LauncherPaket.Stand launcherStand() { return stand(); }
            @Override public LauncherPaket.Stand launcherStandFrisch() { return stand(); }
            @Override public String launcherInstallieren(File apk) { installiert.add(apk); return null; }
            @Override public void updateLog(String zeile) { updateLog.add(zeile); }
        });
        // Panoptes vC 9 (installiert 8) mit Launcher vC 17 im selben Release
        texte.put(AppUpdateTest.LATEST, LauncherUpdateTest.vjMitLauncher(LauncherUpdateTest.launcher(17,
                LauncherUpdateTest.SHA1)));
        d.pruefen();
        return d;
    }

    LauncherPaket.Stand stand() {
        standLesungen++;
        if (launcherAmGeraet < 0) return LauncherPaket.unbekannt();
        if (launcherAmGeraet == 0) return LauncherPaket.ausAusgabe(LauncherPaket.ENDE + "\n");
        return LauncherPaket.ausAusgabe(installiert(launcherAmGeraet));
    }

    static void laufGetippt(AppUpdateDienst d) {
        d.laufDarfLauncher = true;
        try {
            d.launcherMitnehmen(d.verfuegbarJetzt());
        } finally {
            d.laufDarfLauncher = false;
        }
    }

    /** Der Download lief an (die Attrappe scheitert an der Prüfsumme). */
    static boolean downloadLief(AppUpdateDienst d) throws Exception {
        JSONObject s = d.launcherStatus();
        return !s.isNull("fehler") && "pruefsumme".equals(s.getString("fehler"));
    }

    boolean logEnthaelt(String teil) {
        for (String z : updateLog) if (z.contains(teil)) return true;
        return false;
    }

    /** Panoptes ist durch, die Selbstbestätigung fertig (keine Sperre), Launcher-Fehler der Vorrunde gelöscht. */
    void panoptesNeu(AppUpdateDienst d) {
        panoptesVc = 9;
        updateLog.clear();
    }

    // ------------------------------------------------------------- Abbruch hat immer einen Grund

    @Test
    public void torZu_kommtNichtMit_grundSteht_undWirdGemerkt() throws Exception {
        AppUpdateDienst d = dienst();
        gangP = Boolean.FALSE;   // Panoptes darf bei „Auto aus“, das Launcher-Tor ist strenger
        laufGetippt(d);
        assertFalse("kein „kommt mit“, wenn er gar nicht laden darf", logEnthaelt("kommt mit dem Panoptes-Update mit"));
        assertTrue(updateLog.toString(), logEnthaelt("kommt jetzt nicht mit: " + LauncherRegel.NICHT_IN_P));
        assertTrue(logEnthaelt("nachgeholt"));
        assertFalse("kein Download bei zu", downloadLief(d));
        assertEquals(17, d.nachholenVcJetzt());
        JSONObject l = d.status("de").getJSONObject("launcher");
        assertEquals(17, l.getInt("nachholenVc"));
        assertEquals(LauncherRegel.NICHT_IN_P, l.getString("nachholenGrund"));
        assertEquals(LauncherRegel.NICHT_IN_P, l.getString("uebersprungenGrund"));
    }

    @Test
    public void abbruchImDownload_grundInUpdateLog_drosseltPanoptesNicht_undWirdGemerkt() throws Exception {
        AppUpdateDienst d = dienst();
        laufGetippt(d);
        assertTrue(logEnthaelt("kommt mit dem Panoptes-Update mit"));
        assertTrue(downloadLief(d));
        assertTrue(updateLog.toString(), logEnthaelt("Launcher-Update abgebrochen (pruefsumme) bei 0.1.8 (vC 17)"));
        assertTrue(logEnthaelt("wird nach dem Panoptes-Update nachgeholt (pruefsumme)"));
        assertEquals(17, d.nachholenVcJetzt());
        // der Launcher-Abbruch verbraucht nicht mehr die eine Warnung je Version und Tag der Panoptes-Meldungen
        assertNull(d.berichtSchluessel());
        assertTrue(installiert.isEmpty());
    }

    @Test
    public void jederAbbruchpfadSchreibtUpdateLog() throws Exception {
        AppUpdateDienst d = dienst();
        Freigabe.Launcher f = d.launcherFreigabe(false);
        // Tor zu mitten im Download (Knopf-Weg)
        fahrsperre = "moving";
        assertEquals(LauncherRegel.FAEHRT, d.launcherAusfuehren(f, false));
        assertTrue(updateLog.toString(), logEnthaelt("Launcher-Update abgebrochen (faehrt)"));
        fahrsperre = null;
        updateLog.clear();
        assertEquals("pruefsumme", d.launcherAusfuehren(f, false));
        assertTrue(logEnthaelt("Launcher-Update abgebrochen (pruefsumme)"));
    }

    @Test
    public void merkerUebersteht_Neustart() throws Exception {
        AppUpdateDienst d = dienst();
        gangP = Boolean.FALSE;
        laufGetippt(d);
        AppUpdateDienst d2 = new AppUpdateDienst(d.netz, d.env);
        assertEquals(17, d2.nachholenVcJetzt());
        assertEquals(17, d2.status("de").getJSONObject("launcher").getInt("nachholenVc"));
    }

    // ------------------------------------------------------------- Nachholen nach dem Neustart

    @Test
    public void nachholen_wartetAufPanoptesSperreUndTor_dannVersuch() throws Exception {
        AppUpdateDienst d = dienst();
        gangP = Boolean.FALSE;
        laufGetippt(d);
        AppUpdateDienst n = new AppUpdateDienst(d.netz, d.env);   // nach dem Neustart
        updateLog.clear();

        // Panoptes noch nicht auf der Version des Laufs: warten, nicht einmal den Stand lesen
        standLesungen = 0;
        n.launcherNachholenTakt();
        assertEquals(0, standLesungen);
        assertFalse(downloadLief(n));
        assertEquals(17, n.nachholenVcJetzt());

        // Panoptes neu, aber die Selbstbestätigung läuft noch (Deploy-Sperre)
        panoptesNeu(n);
        File sperre = new File(basis, ".deploy.lock");
        assertTrue(sperre.mkdir());
        n.launcherNachholenTakt();
        assertFalse(downloadLief(n));
        assertTrue(updateLog.isEmpty());
        assertTrue(sperre.delete());

        // Tor zu (nicht in P): warten, kein Versuch gezählt
        n.launcherNachholenTakt();
        assertFalse(downloadLief(n));
        assertEquals(17, n.nachholenVcJetzt());

        // Tor offen: genau ein Versuch, mit denselben Prüfungen (hier scheitert die Prüfsumme der Attrappe)
        gangP = null;
        n.launcherNachholenTakt();
        assertTrue(downloadLief(n));
        assertTrue(updateLog.toString(), logEnthaelt("wird nachgeholt (am Gerät vC 16, Versuch 1 von 3)"));
        assertTrue(logEnthaelt("Launcher-Update abgebrochen (pruefsumme)"));
        assertEquals("bleibt gemerkt für den nächsten Versuch", 17, n.nachholenVcJetzt());
        assertTrue(installiert.isEmpty());
    }

    @Test
    public void nachholen_hoechstensDreiVersuche() throws Exception {
        AppUpdateDienst d = dienst();
        gangP = Boolean.FALSE;
        laufGetippt(d);
        gangP = Boolean.TRUE;
        panoptesNeu(d);
        for (int i = 0; i < AppUpdateDienst.NACHHOLEN_MAX_VERSUCHE; i++) {
            d.launcherNachholenTakt();
            assertEquals(17, d.nachholenVcJetzt());
        }
        d.launcherNachholenTakt();
        assertEquals(0, d.nachholenVcJetzt());
        assertTrue(updateLog.toString(), logEnthaelt("beendet: zu_viele_versuche"));
    }

    @Test
    public void nachholen_schonAktuell_vergisstOhneDownload() throws Exception {
        AppUpdateDienst d = dienst();
        gangP = Boolean.FALSE;
        laufGetippt(d);
        panoptesNeu(d);
        gangP = Boolean.TRUE;
        launcherAmGeraet = 17;   // z. B. über den Knopf schon nachinstalliert
        d.launcherNachholenTakt();
        assertFalse(downloadLief(d));
        assertEquals(0, d.nachholenVcJetzt());
        assertTrue(logEnthaelt("beendet: schon_aktuell"));
    }

    @Test
    public void nachholen_nieNeuAufsGeraet_undUnbekanntWartet() throws Exception {
        AppUpdateDienst d = dienst();
        gangP = Boolean.FALSE;
        laufGetippt(d);
        panoptesNeu(d);
        gangP = Boolean.TRUE;
        launcherAmGeraet = -1;
        d.launcherNachholenTakt();
        assertEquals("unbekannter Stand: warten", 17, d.nachholenVcJetzt());
        assertFalse(downloadLief(d));
        launcherAmGeraet = 0;   // inzwischen entfernt
        d.launcherNachholenTakt();
        assertEquals(0, d.nachholenVcJetzt());
        assertFalse(downloadLief(d));
    }

    @Test
    public void nachholen_verfaelltNach24h() throws Exception {
        AppUpdateDienst d = dienst();
        gangP = Boolean.FALSE;
        laufGetippt(d);
        panoptesNeu(d);
        gangP = Boolean.TRUE;
        jetzt += AppUpdateDienst.NACHHOLEN_GUELTIG_MS + 1;
        d.launcherNachholenTakt();
        assertEquals(0, d.nachholenVcJetzt());
        assertFalse(downloadLief(d));
        assertTrue(logEnthaelt("beendet: verfallen"));
    }

    @Test
    public void vonSelbst_wirdNieGemerkt() throws Exception {
        AppUpdateDienst d = dienst();
        gangP = Boolean.FALSE;
        d.laufDarfLauncher = false;   // automatischer Lauf ohne Tipp
        d.launcherMitnehmen(d.verfuegbarJetzt());
        assertEquals(0, d.nachholenVcJetzt());
    }

    // ------------------------------------------------------------- Regeln rein

    @Test
    public void regel_signaturWirdNieNachgeholt() {
        assertFalse(AppUpdateDienst.nachholbar("signatur"));
        assertFalse(AppUpdateDienst.nachholbar(null));
        assertTrue(AppUpdateDienst.nachholbar("pruefsumme"));
        assertTrue(AppUpdateDienst.nachholbar(LauncherRegel.NICHT_IN_P));
        assertTrue(AppUpdateDienst.nachholbar("nicht_erreichbar"));
    }

    @Test
    public void regel_nachholenEntscheid() throws Exception {
        AppUpdateDienst d = dienst();
        Freigabe f = d.verfuegbarJetzt();
        LauncherPaket.Stand alt = LauncherPaket.ausAusgabe(installiert(16));
        long t = 1_000L;
        assertNull(AppUpdateDienst.nachholenEntscheid(17, 9, t, 0, t, 9, f, alt, false, null));
        assertEquals("nichts", AppUpdateDienst.nachholenEntscheid(0, 9, t, 0, t, 9, f, alt, false, null));
        assertEquals("andere_freigabe", AppUpdateDienst.nachholenEntscheid(16, 9, t, 0, t, 9, f, alt, false, null));
        assertTrue(AppUpdateDienst.nachholenEntscheid(17, 9, t, 0, t, 9, f, alt, true, null).startsWith("warten"));
        assertTrue(AppUpdateDienst.nachholenEntscheid(17, 9, t, 0, t, 8, f, alt, false, null).startsWith("warten"));
        assertTrue(AppUpdateDienst.nachholenEntscheid(17, 9, t, 0, t, 9, f, alt, false, "faehrt").startsWith("warten"));
        assertTrue(AppUpdateDienst.nachholenEntscheid(17, 9, t, 0, t, 9, null, alt, false, null).startsWith("warten"));
        assertEquals("zu_viele_versuche", AppUpdateDienst.nachholenEntscheid(17, 9, t, 3, t, 9, f, alt, false, null));
        assertEquals("verfallen", AppUpdateDienst.nachholenEntscheid(17, 9, t, 0,
                t + AppUpdateDienst.NACHHOLEN_GUELTIG_MS + 1, 9, f, alt, false, null));
        assertEquals("schon_aktuell", AppUpdateDienst.nachholenEntscheid(17, 9, t, 0, t, 9, f,
                LauncherPaket.ausAusgabe(installiert(17)), false, null));
    }
}
