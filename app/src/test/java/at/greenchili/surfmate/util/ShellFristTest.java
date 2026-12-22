package at.greenchili.surfmate.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/** 0.1.43.49: Laufzeit-Absicherung aus dem Prüfbericht (01 Nr. 6, 8, 9; 04 Nr. 17, 24). */
public class ShellFristTest {

    /** Prozess, der erst endet, wenn er abgebrochen wird ({@code haengt}) oder sofort fertig ist. */
    private static final class Probe extends Process {
        final CountDownLatch ende = new CountDownLatch(1);
        final InputStream aus;
        volatile boolean abgebrochen;

        Probe(boolean haengt, String text) {
            aus = haengt ? new InputStream() {
                @Override public int read() throws IOException {
                    try { ende.await(); } catch (InterruptedException e) { throw new IOException(e); }
                    return -1;
                }
            } : new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8));
            if (!haengt) ende.countDown();
        }

        @Override public OutputStream getOutputStream() { return new ByteArrayOutputStream(); }
        @Override public InputStream getInputStream() { return aus; }
        @Override public InputStream getErrorStream() { return new ByteArrayInputStream(new byte[0]); }
        @Override public int waitFor() throws InterruptedException { ende.await(); return 0; }
        @Override public boolean waitFor(long t, TimeUnit u) throws InterruptedException { return ende.await(t, u); }
        @Override public int exitValue() { return 3; }
        @Override public void destroy() { abgebrochen = true; ende.countDown(); }
        @Override public Process destroyForcibly() { destroy(); return this; }
    }

    @Test
    public void liefertAusgabeUndExit() throws Exception {
        ShellFrist.Ergebnis e = ShellFrist.warte(new Probe(false, "zeile 1\nzeile 2\n"), 5_000);
        assertTrue(e.fertig);
        assertEquals(3, e.exit);
        assertEquals("zeile 1\nzeile 2\n", e.text);
    }

    @Test(timeout = 10_000)
    public void haengenderAufrufWirdNachDerFristAbgebrochen() throws Exception {
        Probe p = new Probe(true, null);
        ShellFrist.Ergebnis e = ShellFrist.warte(p, 50);
        assertFalse(e.fertig);
        assertEquals("", e.text);
        assertTrue(p.abgebrochen);
    }

    @Test
    public void dieAchtAufruferWartenNichtMehrOhneFrist() throws Exception {
        for (String f : new String[] { "byd/AutoServiceBridge.kt", "server/PositionsApiHandler.java", "server/HotspotApiHandler.java",
                "server/OemDashcamApiHandler.java", "byd/TrafficMonitorPolicy.java", "abrp/AbrpAppPresence.java",
                "power/SocCutoffMonitor.java", "daemon/CameraDaemon.java" }) {
            String s = lies(f);
            assertFalse(f, s.contains("waitFor()"));
            assertTrue(f, s.contains("util.ShellFrist."));
        }
    }

    @Test
    public void takteUeberlebenEineAusnahme() throws Exception {
        String t = lies("trips/TripTelemetryRecorder.java");
        String schreiben = t.substring(t.indexOf("writeGzippedChunk(downsampled);"));
        assertTrue(schreiben.substring(0, 120).contains("catch (Throwable e)"));
        String c = lies("notifications/ChargingEventNotifier.java");
        String voll = c.substring(c.indexOf("private void checkSocFull("), c.indexOf("private void publishStarted("));
        assertTrue(voll.contains("try {") && voll.contains("catch (Throwable t)"));
    }

    /** Keine Koordinaten im Log: keine Protokollzeile setzt Breite oder Länge ein. */
    @Test
    public void keineKoordinatenImLog() throws Exception {
        Pattern log = Pattern.compile("(?i)\\b(log|log\\.[a-z]+|logger\\.[a-z]+)\\(");
        Pattern ort = Pattern.compile("\\+\\s*(\\w+\\.)?(lat|lng|lon|latitude|longitude|getLatitude\\(\\)|getLongitude\\(\\))(?!\\w)"
                + "|\\$\\{?([\\w?]+\\.)?(lat|lng|lon|latitude|longitude)(?!\\w)");
        StringBuilder treffer = new StringBuilder();
        int n = 0;
        try (java.util.stream.Stream<java.nio.file.Path> s = Files.walk(quelle().toPath())) {
            for (java.nio.file.Path p : (Iterable<java.nio.file.Path>) s::iterator) {
                if (!p.toString().endsWith(".java") && !p.toString().endsWith(".kt")) continue;
                for (String z : new String(Files.readAllBytes(p), StandardCharsets.UTF_8).split("\n")) {
                    if (!log.matcher(z).find()) continue;
                    n++;
                    if (ort.matcher(z).find()) treffer.append(p.getFileName()).append(": ").append(z.trim()).append('\n');
                }
            }
        }
        assertTrue(n > 1000);
        assertEquals("", treffer.toString());
        assertFalse(lies("server/GpsApiHandler.java").contains("Sending location"));
    }

    @Test
    public void karteStartetOhneGpsNichtInSingapur() throws Exception {
        String s = lies("navmap/RoadSenseMapActivity.kt");
        assertTrue(s.contains("LatLng(START_LAT, START_LNG), START_ZOOM"));
        assertTrue(s.contains("const val START_LAT = 50.0"));
        assertTrue(s.contains("const val START_LNG = 10.0"));
        assertFalse(s.contains("103.8198"));
    }

    private static File quelle() {
        String rel = "src/main/java/at/greenchili/surfmate";
        File f = new File("app/" + rel);
        return f.isDirectory() ? f : new File(rel);
    }

    private static String lies(String rel) throws Exception {
        return new String(Files.readAllBytes(new File(quelle(), rel).toPath()), StandardCharsets.UTF_8);
    }
}
