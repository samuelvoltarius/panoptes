package at.greenchili.surfmate.surveillance;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;

/** P4: Ruhezonen pausieren den Wächter wirklich (Nachprüfung, 5-min-Takt, gemerkter Standort, Display nur im Stand). */
public class RuhezonePauseTest {

    private static String lies(String p) throws Exception {
        return new String(Files.readAllBytes(Paths.get("src/main/java/at/greenchili/surfmate/" + p)), StandardCharsets.UTF_8);
    }

    @Test
    public void pausierenNurScharfInZone() {
        assertTrue(RuhezonePause.mussPausieren(true, true));
        assertFalse(RuhezonePause.mussPausieren(true, false));
        assertFalse(RuhezonePause.mussPausieren(false, true));
    }

    @Test
    public void gemerkterStandortNurFrisch() {
        long jetzt = 1_800_000_000_000L;
        assertTrue(RuhezonePause.cacheBrauchbar(jetzt - 5 * 60_000L, jetzt));
        assertTrue(RuhezonePause.cacheBrauchbar(jetzt - RuhezonePause.CACHE_MAX_ALTER_MS, jetzt));
        assertFalse("zu alt (z. B. abgeschleppt)", RuhezonePause.cacheBrauchbar(jetzt - RuhezonePause.CACHE_MAX_ALTER_MS - 1, jetzt));
        assertFalse("ohne Zeit", RuhezonePause.cacheBrauchbar(0, jetzt));
        assertFalse("aus der Zukunft", RuhezonePause.cacheBrauchbar(jetzt + 10 * 60_000L, jetzt));
    }

    @Test
    public void nachpruefungNachScharfschaltenUndImTakt() throws Exception {
        String cd = lies("daemon/CameraDaemon.java");
        int aktiv = cd.indexOf("Surveillance mode activated successfully (armed, AVC keep-alive on)");
        int nach = cd.indexOf("safeMgr.nachpruefen(\"nach Scharfschalten", aktiv);
        assertTrue("direkt nach dem Scharfschalten", aktiv > 0 && nach > aktiv && nach - aktiv < 400);
        int takt = cd.indexOf("Schedule checker started (5-min interval)");
        int imTakt = cd.indexOf(".nachpruefen(\"5-min-Prüfung\")", takt);
        assertTrue("im 5-Minuten-Takt", takt > 0 && imTakt > takt && imTakt - takt < 2000);
    }

    @Test
    public void nachpruefungPausiertWieDerEintrittUndAendertDenSchalterNicht() throws Exception {
        String s = lies("surveillance/SafeLocationManager.java");
        int a = s.indexOf("public boolean nachpruefen(String quelle)");
        int e = s.indexOf("public void ausGemerktemStandort", a);
        String body = s.substring(a, e);
        assertTrue(body.contains("RuhezonePause.mussPausieren(isInSafeZone(), scharf)"));
        assertTrue(body.contains("onEnteredSafeZone(cachedZoneName)"));
        assertFalse(body.contains("setSurveillanceEnabled"));
        assertTrue(s.contains("gemerktenStandortPruefen();"));
    }

    @Test
    public void gemerkterStandortBeimStart() throws Exception {
        String g = lies("monitor/GpsMonitor.java");
        assertTrue(g.contains(".ausGemerktemStandort(fix.latitude, fix.longitude, fix.lastUpdate)"));
    }

    @Test
    public void warnungAmBildschirmNurImStand() throws Exception {
        String s = lies("surveillance/ScreenDeterrent.java");
        assertTrue(s.contains("steht = !DrivingSafetyGuard.isMovementBlocked();"));
        int zeige = s.indexOf("public void zeige(boolean person, String grund)");
        int acc = s.indexOf("if (isAccUnsafe()) {", zeige);
        int steht = s.indexOf("if (!hotCacheSteht) {", zeige);
        assertTrue("Stand-Sperre direkt nach der Zündungs-Sperre", acc > zeige && steht > acc && steht - acc < 400);
        assertTrue("ab Werk aus bleibt", s.contains("s.optBoolean(\"screenDeterrentEnabled\", false)"));
    }
}
