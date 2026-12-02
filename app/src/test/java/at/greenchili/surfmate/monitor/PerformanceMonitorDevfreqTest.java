package at.greenchili.surfmate.monitor;

import static org.junit.Assert.assertEquals;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/** Upstream #1710: a measured devfreq load wins over an earlier frequency-only GPU device. */
public class PerformanceMonitorDevfreqTest {

    @Rule
    public TemporaryFolder temp = new TemporaryFolder();

    @Test
    public void devfreqPrefersMeasuredLoadOverEarlierFrequencyOnlyDevice() throws Exception {
        File gpuClock = temp.newFolder("gpu-clock");
        File gpuLoad = temp.newFolder("mali-load");
        Files.write(new File(gpuClock, "cur_freq").toPath(), "300000000\n".getBytes(StandardCharsets.UTF_8));
        Files.write(new File(gpuLoad, "cur_freq").toPath(), "500000000\n".getBytes(StandardCharsets.UTF_8));
        Files.write(new File(gpuLoad, "gpu_busy_percentage").toPath(), "0\n".getBytes(StandardCharsets.UTF_8));
        PerformanceMonitor.PerformanceSnapshot snapshot = new PerformanceMonitor.PerformanceSnapshot();
        PerformanceMonitor.collectDevfreqMetrics(new File[]{gpuClock, gpuLoad}, snapshot);
        assertEquals("devfreq_load", snapshot.gpuUsageSource);
        assertEquals(0.0, snapshot.gpuUsagePercent, 0.0);
        assertEquals(500.0, snapshot.gpuFreqMhz, 0.0);

        PerformanceMonitor.PerformanceSnapshot frequencyOnly = new PerformanceMonitor.PerformanceSnapshot();
        PerformanceMonitor.collectDevfreqMetrics(new File[]{gpuClock}, frequencyOnly);
        assertEquals("unavailable", frequencyOnly.gpuUsageSource);
        assertEquals(300.0, frequencyOnly.gpuFreqMhz, 0.0);
    }

    @Test
    public void nonGpuDevicesAreIgnored() throws Exception {
        File ddr = temp.newFolder("soc.qcom.cpubw");
        Files.write(new File(ddr, "cur_freq").toPath(), "800000000\n".getBytes(StandardCharsets.UTF_8));
        Files.write(new File(ddr, "load").toPath(), "55\n".getBytes(StandardCharsets.UTF_8));
        PerformanceMonitor.PerformanceSnapshot snapshot = new PerformanceMonitor.PerformanceSnapshot();
        PerformanceMonitor.collectDevfreqMetrics(new File[]{ddr}, snapshot);
        assertEquals("unavailable", snapshot.gpuUsageSource);
        assertEquals(0.0, snapshot.gpuFreqMhz, 0.0);
    }
}
