package at.greenchili.surfmate.power;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/** 0.1.43.48: Funk im Stand nur bei Bedarf einschalten, spätestens alle 5 Minuten. */
public class FunkWachRegelTest {

    private static final long TAKT = 10_000L;

    @Test public void ersterTaktSchaltetImmer() {
        assertTrue(new FunkWachRegel().noetig(1, true, 0));
    }

    @Test public void eineStundeAnSchaltetNurAlleFuenfMinuten() {
        FunkWachRegel r = new FunkWachRegel();
        int geschaltet = 0;
        for (long t = 0; t < 3_600_000L; t += TAKT) {
            if (r.noetig(1, true, t)) { geschaltet++; r.eingeschaltet(t); }
        }
        assertEquals(12, geschaltet);   // vorher 360
    }

    @Test public void ausSchaltetSofortUndInJedemTakt() {
        FunkWachRegel r = new FunkWachRegel();
        r.noetig(1, true, 0);
        r.eingeschaltet(0);
        assertFalse(r.noetig(1, true, TAKT));
        assertTrue(r.noetig(1, false, 2 * TAKT));
        r.eingeschaltet(2 * TAKT);
        assertTrue(r.noetig(1, false, 3 * TAKT));
    }

    @Test public void fehlgeschlagenBleibtFaellig() {
        FunkWachRegel r = new FunkWachRegel();
        assertTrue(r.noetig(1, true, 0));
        assertTrue(r.noetig(1, true, TAKT));
    }

    @Test public void neueStandsitzungSchaltetWieder() {
        FunkWachRegel r = new FunkWachRegel();
        r.noetig(1, true, 0);
        r.eingeschaltet(0);
        assertFalse(r.noetig(1, true, TAKT));
        assertTrue(r.noetig(2, true, 2 * TAKT));
    }

    @Test public void unlesbarGiltAlsAus() {
        for (String s : new String[]{null, "", "null", "0", "3", "ERROR"}) assertFalse(s, FunkWachRegel.wlanAn(s));
        assertTrue(FunkWachRegel.wlanAn("1\n"));
        assertTrue(FunkWachRegel.wlanAn("2"));
        for (String s : new String[]{null, "", "1", "1\nnull", "0\n1", "1\n0", "1\n1\n1"}) assertFalse(s, FunkWachRegel.datenAn(s));
        assertTrue(FunkWachRegel.datenAn("1\n1\n"));
    }

    @Test public void protokollNurBeimWechsel() {
        FunkWachRegel r = new FunkWachRegel();
        assertFalse(r.ausNeu(true));
        assertTrue(r.ausNeu(false));
        assertFalse(r.ausNeu(false));
        assertFalse(r.ausNeu(true));
        assertTrue(r.ausNeu(false));
    }

    /** Der Dienst fragt die Regel, bevor er schaltet, und prüft „vom Nutzer aus“ unmittelbar davor noch einmal. */
    @Test public void dienstFragtVorDemSchalten() throws Exception {
        File f = new File("src/main/java/at/greenchili/surfmate/daemon/AccSentryDaemon.java");
        if (!f.exists()) f = new File("app/" + f.getPath());
        String q = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8).replace("\r\n", "\n");
        pruefe(q, "private static void ensureWifiEnabled(", "WLAN_REGEL.noetig(", "isWifiKeepAliveSuppressed()", "CMD_WIFI_ENABLE()");
        pruefe(q, "private static void ensureMobileDataEnabled(", "DATEN_REGEL.noetig(", "isDataKeepAliveSuppressed()", "CMD_DATA_ENABLE()");
    }

    /** Zustand zuerst im eigenen Prozess lesen, auf eigener Spur, nur sonst per Shell. */
    @Test public void zuerstImProzessDannShell() throws Exception {
        File f = new File("src/main/java/at/greenchili/surfmate/daemon/AccSentryDaemon.java");
        if (!f.exists()) f = new File("app/" + f.getPath());
        String q = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
        int a = q.indexOf("private static void ensureWifiEnabled(");
        int p = q.indexOf("AccSentryDaemon::wlanAnImProzess", a), s = q.indexOf("settings get global wifi_on", a);
        assertTrue(p > a && p < s);
        int h = q.indexOf("private static boolean funkAnImProzess(");
        String m = q.substring(h, q.indexOf("private static boolean wlanAnImProzess(", h));
        assertTrue(m.contains("FUNK_LANE.invoke("));
        assertFalse(m.contains("runBoundedHardwareBoolean("));
    }

    private static void pruefe(String q, String methode, String regel, String sperre, String befehl) {
        int a = q.indexOf(methode);
        String m = q.substring(a, q.indexOf("\n    }\n", a));
        int r = m.indexOf(regel), s = m.lastIndexOf(sperre), b = m.indexOf(befehl);
        assertTrue(methode, r > 0 && r < s && s < b);
    }
}
