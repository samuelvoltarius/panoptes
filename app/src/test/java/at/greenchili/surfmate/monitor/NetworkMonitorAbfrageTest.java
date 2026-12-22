package at.greenchili.surfmate.monitor;

import static org.junit.Assert.*;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.concurrent.TimeUnit;
import org.junit.Test;

/** 0.1.43.47: Shell-Rückfall höchstens einmal je Minute, hängende Befehle werden nach dem Limit verlassen. */
public class NetworkMonitorAbfrageTest {
    private static Process prozess(String text, boolean haengt) {
        InputStream in = new ByteArrayInputStream(text.getBytes());
        return new Process() {
            @Override public OutputStream getOutputStream() { return null; }
            @Override public InputStream getInputStream() { return in; }
            @Override public InputStream getErrorStream() { return null; }
            @Override public int waitFor() { return 0; }
            @Override public boolean waitFor(long t, TimeUnit u) throws InterruptedException {
                if (haengt) Thread.sleep(u.toMillis(t));
                return !haengt;
            }
            @Override public int exitValue() { return 0; }
            @Override public void destroy() {}
        };
    }

    @Test public void shellHoechstensEinmalJeMinute() {
        assertTrue(NetworkMonitor.shellFaellig(5_000, 0));
        assertFalse(NetworkMonitor.shellFaellig(64_000, 5_000));
        assertTrue(NetworkMonitor.shellFaellig(65_000, 5_000));
    }

    @Test public void fertigerBefehlLiefertDieGanzeAusgabe() throws Exception {
        assertEquals("a\nb", NetworkMonitor.ausgabe(prozess("a\nb\n", false), 1_000));
    }

    @Test(timeout = 5_000) public void haengenderBefehlEndetNachDemLimit() throws Exception {
        assertEquals("", NetworkMonitor.ausgabe(prozess("halb", true), 100));
    }
}
