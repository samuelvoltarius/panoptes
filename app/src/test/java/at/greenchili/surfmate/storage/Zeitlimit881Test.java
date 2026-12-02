package at.greenchili.surfmate.storage;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import at.greenchili.surfmate.testutil.Quelltext;

import java.io.File;

import org.junit.Test;

/**
 * 0.1.43.23 (#881, Fassung Sichtung 2): MediaScanner-Indizierung seriell und begrenzt, Daemon-Shell mit Zeitlimit.
 * Ergänzt die übernommenen Upstream-Tests um unsere Stellen (Start-Nachlauf, onFileSaved, Shutdown, SentryDaemon).
 */
public class Zeitlimit881Test {

    private static String lies(String rel) throws Exception {
        return Quelltext.lies(new File("src/main/java/at/greenchili/surfmate/" + rel).toPath());
    }

    private static String abschnitt(String s, String von, String bis) {
        int a = s.indexOf(von);
        int b = s.indexOf(bis, a + 1);
        assertTrue(von, a >= 0 && b > a);
        return s.substring(a, b);
    }

    @Test
    public void startNachlaufLaeuftBegrenztAufDemScanThread() throws Exception {
        String sm = lies("storage/StorageManager.java");
        String fix = abschnitt(sm, "public void fixAllPermissions()", "private static final String BROADCAST_MARKER_FILE");
        assertFalse("kein freier Thread mehr je Start", fix.contains("\"MediaScannerBroadcast\""));
        assertTrue(fix.contains("enqueueMediaScan(() -> {"));
        assertTrue(fix.contains("MAX_STARTUP_MEDIA_SCAN_FILES"));
        assertTrue(fix.contains("MAX_CONSECUTIVE_SCAN_TIMEOUTS"));
        assertEquals(50, StorageManager.MAX_STARTUP_MEDIA_SCAN_FILES);
        assertEquals(2, StorageManager.MAX_CONSECUTIVE_SCAN_TIMEOUTS);
        assertEquals(5_000L, StorageManager.MEDIA_SCAN_EXEC_TIMEOUT_MS);
    }

    @Test
    public void gespeicherteDateiGehtNurUeberDenScanThread() throws Exception {
        String sm = lies("storage/StorageManager.java");
        String saved = abschnitt(sm, "public void onFileSaved(File file)", "// 3. Trigger appropriate cleanup");
        assertTrue(saved.contains("enqueueMediaScan(() -> {"));
        assertTrue(saved.contains("saveLastBroadcastTimestampIfNewer(mtime)"));
        assertFalse("nie direkt auf dem Aufrufer-Thread", saved.contains("        broadcastFile(file);"));
        assertFalse(saved.contains("asyncCleanupExecutor.execute"));
        // keine ungewarteten Prozesse mehr
        assertFalse(sm.contains("Runtime.getRuntime().exec(new String[]{\n                \"am\", \"broadcast\""));
        assertFalse(sm.contains("private void broadcastRecentFiles("));
        String ende = abschnitt(sm, "public void shutdown()", "StorageManager shutdown complete");
        assertTrue(ende.contains("mediaScanExecutor.shutdownNow();"));
    }

    @Test
    public void sentryShellHatZeitlimitUndLoggtNurDenProgrammnamen() throws Exception {
        String sd = lies("daemon/SentryDaemon.java");
        String exec = abschnitt(sd, "static String execShell(ProcessStarter starter", "private static void readStreamInto");
        assertTrue(exec.contains("process.waitFor(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS)"));
        assertTrue(exec.contains("destroyForcibly()"));
        assertFalse("kein waitFor() ohne Grenze", exec.contains("process.waitFor();"));
        assertTrue(exec.contains("befehlsName(cmd)"));
        assertFalse("nie der ganze Befehl ins Log", exec.contains("killing child: \" + cmd"));
        assertEquals(15_000L, at.greenchili.surfmate.daemon.SentryDaemonZugang.timeoutMs());

        // Location-Neustart: nach Zeitlimit keine weiteren 15-s-Versuche stapeln
        String loc = abschnitt(sd, "Location restart (silent activity)", "private static boolean isLocationServiceRunning");
        int t1 = loc.indexOf("if (isExecTimeout(result))");
        int fg = loc.indexOf("am start-foreground-service");
        int t2 = loc.indexOf("if (isExecTimeout(fgResult))");
        int bc = loc.indexOf("am broadcast -a android.intent.action.BOOT_COMPLETED");
        assertTrue(t1 > 0 && t1 < fg && fg < t2 && t2 < bc);
    }

    @Test
    public void befehlsNameEnthaeltKeineArgumente() {
        assertEquals("am", at.greenchili.surfmate.daemon.SentryDaemonZugang.name("am start -n x/.y --es geheim 1"));
        assertEquals("dumpsys", at.greenchili.surfmate.daemon.SentryDaemonZugang.name("/system/bin/dumpsys activity"));
        assertEquals("service", at.greenchili.surfmate.daemon.SentryDaemonZugang.name("  service call x 1 s16 'u'"));
        assertEquals("sh", at.greenchili.surfmate.daemon.SentryDaemonZugang.name("echo$(id)>/tmp/x"));
        assertEquals("sh", at.greenchili.surfmate.daemon.SentryDaemonZugang.name("'quoted' arg"));
        assertEquals("?", at.greenchili.surfmate.daemon.SentryDaemonZugang.name(null));
    }
}
