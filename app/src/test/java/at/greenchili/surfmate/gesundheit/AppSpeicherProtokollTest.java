package at.greenchili.surfmate.gesundheit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.HashMap;
import java.util.Map;

/** 0.1.43.27 (SPEICHER_ANLAUF_014327): Speicherzeile des App-Prozesses. */
public class AppSpeicherProtokollTest {

    @Test
    public void zeileAusStatusUndMemoryStats() {
        String status = "Name:\tat.greenchili.surfmate\nVmPeak:\t 9999999 kB\nVmHWM:\t  327680 kB\nVmRSS:\t  154624 kB\n"
                + "VmSwap:\t   65536 kB\nThreads:\t87\n";
        Map<String, String> s = new HashMap<>();
        s.put("summary.total-pss", "88000");
        s.put("summary.java-heap", "20480");
        s.put("summary.native-heap", "40960");
        s.put("summary.code", "30720");
        s.put("summary.graphics", "102400");
        s.put("summary.stack", "2048");
        s.put("summary.private-other", "4096");
        s.put("summary.system", "8192");
        assertEquals("MEM-APP 30s rss=151 hwm=320 swap=64 pss=85 java=20 (belegt 12) native=40 code=30 grafik=100"
                + " stack=2 sonst=4 system=8 MB", AppSpeicherProtokoll.zeile("30s", status, s, 12));
    }

    @Test
    public void fehlendeWerteAlsFragezeichen() {
        String z = AppSpeicherProtokoll.zeile("trim20", "", new HashMap<String, String>(), 0);
        assertTrue(z, z.startsWith("MEM-APP trim20 rss=? hwm=? swap=? pss=? java=? (belegt 0)"));
        assertTrue(z, z.contains("grafik=?"));
    }

    @Test
    public void nurImHauptprozessUndBeiTrim() throws Exception {
        String a = lies("app/src/main/java/at/greenchili/surfmate/SurfMateApplication.kt");
        int start = a.indexOf("AppSpeicherProtokoll.starten(this)");
        assertTrue(start > 0);
        String davor = a.substring(Math.max(0, start - 300), start);
        assertTrue("nur Hauptprozess", davor.contains("packageName == android.app.Application.getProcessName()"));
        assertTrue(a.contains("override fun onTrimMemory(level: Int)"));
        assertTrue(a.contains("AppSpeicherProtokoll.beiTrim(this, level)"));
    }

    private static String lies(String rel) throws Exception {
        Path p = Paths.get(System.getProperty("user.dir")).toAbsolutePath().normalize();
        while (p != null) {
            for (Path c : new Path[] {p.resolve(rel), p.resolve(rel.replaceFirst("^app/", ""))}) {
                if (Files.isRegularFile(c)) return new String(Files.readAllBytes(c), "UTF-8");
            }
            p = at.greenchili.surfmate.testutil.RepoWurzel.hoch(p);
        }
        throw new java.io.FileNotFoundException(rel);
    }
}
