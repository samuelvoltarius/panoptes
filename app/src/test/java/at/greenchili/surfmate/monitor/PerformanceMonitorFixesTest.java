package at.greenchili.surfmate.monitor;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * Upstream fixes to the performance monitor (#1704 CPU bounds, #1715 dead state, #1724 sysfs
 * outside the procfs error boundary, #1726 independent memory sources). Tests taken from
 * upstream where they exist there, with section ends adapted to our file. #1708 app CPU
 * over the whole process sampling interval.
 */
public class PerformanceMonitorFixesTest {

    @Test
    public void cpuUsageIsBoundedWhenIdleCountersRegressOrJump() {
        assertEquals(75.0, PerformanceMonitor.cpuUsageForDelta(100, 25), 0.0);
        assertEquals(100.0, PerformanceMonitor.cpuUsageForDelta(100, 0), 0.0);
        assertEquals(0.0, PerformanceMonitor.cpuUsageForDelta(100, 100), 0.0);
        assertEquals(100.0, PerformanceMonitor.cpuUsageForDelta(100, -20), 0.0);
        assertEquals(0.0, PerformanceMonitor.cpuUsageForDelta(100, 120), 0.0);
        assertEquals(0.0, PerformanceMonitor.cpuUsageForDelta(0, 10), 0.0);
        assertEquals(0.0, PerformanceMonitor.cpuUsageForDelta(-100, -50), 0.0);
    }

    @Test
    public void appCpuClampUsesTheWholeProcessSamplingInterval() {
        // Upstream #1708: two system intervals, but only one successful process sample at
        // the end. The first interval was busy, the second idle. A clamp against only the
        // second interval would incorrectly report zero process CPU.
        assertEquals(80.0, PerformanceMonitor.appCpuUsageForDeltas(40, 200, 100, 4), 0.001);
        assertEquals(200.0, PerformanceMonitor.appCpuUsageForDeltas(180, 200, 100, 4), 0.001);
        assertEquals(0.0, PerformanceMonitor.appCpuUsageForDeltas(-1, 200, 100, 4), 0.0);
        assertEquals(0.0, PerformanceMonitor.appCpuUsageForDeltas(10, 0, 0, 4), 0.0);
    }

    @Test
    public void cpuSysfsSamplingIsNotInsideTheProcfsErrorBoundary() throws Exception {
        String body = section("private void collectCpuMetrics(", "private void collectMemoryMetrics(");
        int procfsError = body.indexOf("CPU metrics error:");
        int sysfs = body.indexOf("snapshot.cpuFreqMhz = readCpuFrequency()");
        int sysfsError = body.indexOf("CPU sysfs metrics error:");
        assertTrue(procfsError >= 0 && sysfs > procfsError && sysfsError > sysfs);
        assertTrue(body.indexOf("snapshot.cpuTempCelsius = readCpuTemperature()") > sysfs);
    }

    @Test
    public void appMemorySamplingSurvivesSystemMeminfoOrPssFailure() throws Exception {
        String body = section("private void collectMemoryMetrics(", "private void collectGpuMetrics(");
        int systemError = body.indexOf("Memory metrics error:");
        int pss = body.indexOf("Debug.getMemoryInfo(memInfo)");
        int pssError = body.indexOf("App PSS metrics error:");
        int nativeHeap = body.indexOf("Debug.getNativeHeapAllocatedSize()");
        int nativeError = body.indexOf("Native heap metrics error:");
        int javaHeap = body.indexOf("snapshot.appJavaHeapMb =");
        assertTrue(systemError >= 0 && pss > systemError && pssError > pss);
        assertTrue(nativeHeap > pssError && nativeError > nativeHeap && javaHeap > nativeError);
    }

    @Test
    public void deadContextStateIsGone() throws Exception {
        String src = source();
        assertFalse(src.contains("private ActivityManager activityManager;"));
        assertFalse(src.contains("private Context context;"));
    }

    private static String section(String start, String end) throws Exception {
        String text = source();
        int s = text.indexOf(start);
        int e = text.indexOf(end, s);
        assertTrue(s >= 0 && e > s);
        return text.substring(s, e);
    }

    private static String source() throws Exception {
        Path source = Paths.get("src/main/java/at/greenchili/surfmate/monitor/PerformanceMonitor.java");
        if (!Files.exists(source)) source = Paths.get("app").resolve(source);
        return at.greenchili.surfmate.testutil.Quelltext.lies(source);
    }
}
