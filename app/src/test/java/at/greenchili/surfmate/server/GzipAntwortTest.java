package at.greenchili.surfmate.server;

import static org.junit.Assert.*;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.zip.GZIPInputStream;
import org.junit.Test;

/** 0.1.43.47: gepackt nur nach außen, nur Text, verlustfrei. */
public class GzipAntwortTest {
    @Test public void nurVonAussenUndNichtUeberDieBruecke() {
        assertTrue(GzipAntwort.erlaubt("gzip, deflate, br", true, false));
        assertFalse("im Auto braucht WebViewFragment die Content-Length", GzipAntwort.erlaubt("gzip", false, false));
        assertFalse("die Brücke packt selbst", GzipAntwort.erlaubt("gzip", true, true));
        assertFalse(GzipAntwort.erlaubt(null, true, false));
    }

    @Test public void acceptEncoding() {
        assertTrue(GzipAntwort.verstehtGzip("br;q=1.0, GZIP;q=0.8"));
        assertFalse(GzipAntwort.verstehtGzip("gzip;q=0"));
        assertFalse(GzipAntwort.verstehtGzip("gzip;q=0.0, br"));
        assertFalse(GzipAntwort.verstehtGzip("identity"));
    }

    @Test public void nurTextUndNurMitNutzen() {
        assertTrue(GzipAntwort.lohnt("local/index.html", 50_000));
        assertTrue(GzipAntwort.lohnt("i18n/de.json", 513_000));
        assertFalse(GzipAntwort.lohnt("shared/a.webp", 50_000));
        assertFalse(GzipAntwort.lohnt("shared/models/a.glb", 50_000));
        assertFalse(GzipAntwort.lohnt("shared/a.js", 200));
        assertFalse(GzipAntwort.lohnt("shared/a.js", GzipAntwort.MAX_ROH + 1));
    }

    @Test public void verlustfreiUndEigeneKennung() throws Exception {
        StringBuilder t = new StringBuilder();
        for (int i = 0; i < 5000; i++) t.append("Zeile ").append(i).append(" äöü\n");
        byte[] roh = t.toString().getBytes("UTF-8");
        byte[] gz = GzipAntwort.packe(new ByteArrayInputStream(roh));
        assertTrue(gz.length < roh.length / 2);
        ByteArrayOutputStream zurueck = new ByteArrayOutputStream();
        try (GZIPInputStream in = new GZIPInputStream(new ByteArrayInputStream(gz))) {
            int b; while ((b = in.read()) != -1) zurueck.write(b);
        }
        assertArrayEquals(roh, zurueck.toByteArray());
        assertEquals("\"ab-gz\"", GzipAntwort.etag("\"ab\"", true));
        assertEquals("\"ab\"", GzipAntwort.etag("\"ab\"", false));
    }
}
