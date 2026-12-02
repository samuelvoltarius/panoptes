package at.greenchili.surfmate.surveillance;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import at.greenchili.surfmate.daemon.DaemonHeap;
import at.greenchili.surfmate.monitor.AccMonitor;
import at.greenchili.surfmate.testutil.Quelltext;
import at.greenchili.surfmate.testutil.RepoWurzel;

import org.junit.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * Upstream #1401 (Block B): with ACC on and sentry disarmed the YOLO heap scratch is dropped
 * after a minute and the interpreter closed after 5 minutes of ACC on; the arm path of the
 * #1501 port reloads it. Plus the daemon heap limit and GC counters in the MEM line.
 */
public class DriveYoloReleaseTest {

    @Test
    public void accOnSinceStartsAtTheOnEdgeAndClearsWhenOff() {
        assertEquals(500L, AccMonitorAnSeit.naechstes(0L, true, 500L));
        assertEquals(500L, AccMonitorAnSeit.naechstes(500L, true, 9_000L));
        assertEquals(0L, AccMonitorAnSeit.naechstes(500L, false, 9_000L));
        assertEquals(1L, AccMonitorAnSeit.naechstes(0L, true, 0L));
    }

    @Test
    public void accOnTickClosesAfterTheDriveDelayAndDropsScratchBefore() throws Exception {
        String src = read("app/src/main/java/at/greenchili/surfmate/surveillance/SurveillanceEngineGpu.java");
        int tick = src.indexOf("private void yoloIdleCheckTick() {");
        String body = src.substring(tick, src.indexOf("static boolean parkedYoloIdleExpired(", tick));
        int accOn = body.indexOf("if (at.greenchili.surfmate.monitor.AccMonitor.isAccOn()) {");
        int close = body.indexOf("onFor >= YOLO_IDLE_RELEASE_MS");
        int scratch = body.indexOf("det.releaseScratchBuffers();");
        int parked = body.indexOf("} else {", accOn);
        assertTrue(accOn > 0 && close > accOn && scratch > close && parked > scratch);
        assertTrue(body.substring(close, scratch).contains("yoloClosedIdle = true;"));
        String disable = src.substring(src.indexOf("private void disableLocked() {"));
        assertTrue(disable.substring(0, 900).contains(
                "scheduleYoloIdleCheck(at.greenchili.surfmate.monitor.AccMonitor.isAccOn() ? 0 : YOLO_IDLE_RELEASE_MS);"));
    }

    @Test
    public void scratchReleaseKeepsTheInterpreterAndTheOutputBuffer() throws Exception {
        String src = read("app/src/main/java/at/greenchili/surfmate/ai/YoloDetector.kt");
        int i = src.indexOf("fun releaseScratchBuffers() {");
        String body = src.substring(i, src.indexOf("fun close() {", i));
        assertTrue(body.contains("synchronized(interpLock)"));
        assertTrue(body.contains("if (interpreter == null) return"));
        assertTrue(!body.contains("interpreter = null") && !body.contains("outputBuffer = null"));
    }

    @Test
    public void heapHelpersNeverThrowOnTheJvm() {
        assertEquals("", DaemonHeap.gcStats());
        String line = DaemonHeap.liftSmallGrowthLimit();
        assertTrue(line == null || line.startsWith("Heap growth limit"));
        String daemon;
        try {
            daemon = read("app/src/main/java/at/greenchili/surfmate/daemon/CameraDaemon.java");
        } catch (Exception e) {
            throw new AssertionError(e);
        }
        int log = daemon.indexOf("initFileLogging();");
        int heap = daemon.indexOf("String heapLine = DaemonHeap.liftSmallGrowthLimit();");
        int lock = daemon.indexOf("if (!acquireSingletonLock()) {");
        assertTrue("heap limit lifted once logging is up, before the singleton lock",
                log > 0 && heap > log && lock > heap);
        assertTrue(daemon.contains("nativeHeapMB, nativeSizeMB, sysLine, DaemonHeap.gcStats()));"));
    }

    /** Package-private access to AccMonitor.naechstesAnSeit from this package. */
    static final class AccMonitorAnSeit {
        static long naechstes(long bisher, boolean an, long jetzt) {
            try {
                java.lang.reflect.Method m = AccMonitor.class.getDeclaredMethod(
                        "naechstesAnSeit", long.class, boolean.class, long.class);
                m.setAccessible(true);
                return (long) m.invoke(null, bisher, an, jetzt);
            } catch (Exception e) {
                throw new AssertionError(e);
            }
        }
    }

    private static String read(String relative) throws Exception {
        Path current = Paths.get(System.getProperty("user.dir")).toAbsolutePath().normalize();
        while (current != null) {
            Path candidate = current.resolve(relative);
            if (Files.isRegularFile(candidate)) return Quelltext.lies(candidate);
            Path fromModule = current.resolve(relative.replaceFirst("^app/", ""));
            if (Files.isRegularFile(fromModule)) return Quelltext.lies(fromModule);
            current = RepoWurzel.hoch(current);
        }
        throw new AssertionError("Could not locate " + relative);
    }
}
