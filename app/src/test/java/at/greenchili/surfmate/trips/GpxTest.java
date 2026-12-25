package at.greenchili.surfmate.trips;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.Collections;
import java.util.Locale;

import javax.xml.parsers.DocumentBuilderFactory;

public class GpxTest {

    private static final long T0 = 1_760_000_000_000L;

    private static TelemetrySample s(long sek, double lat, double lon) {
        return new TelemetrySample(T0 + sek * 1000, 50, 0, 0, false, 4, lat, lon, 0, 0, false);
    }

    @Test
    public void gueltigesXmlAuchBeiDeutschemGeraet() throws Exception {
        Locale alt = Locale.getDefault();
        Locale.setDefault(Locale.GERMANY);
        try {
            TelemetrySample hoch = new TelemetrySample(T0 + 1000, 50, 0, 0, false, 4, 50.1001, 14.4001, 301.25, 0, true);
            String g = Gpx.aus(Arrays.asList(s(0, 50.1, 14.4), hoch, s(200, 50.2, -14.5)), "A & <B>");
            org.w3c.dom.Document d = DocumentBuilderFactory.newInstance().newDocumentBuilder()
                    .parse(new ByteArrayInputStream(g.getBytes(StandardCharsets.UTF_8)));
            assertEquals(3, d.getElementsByTagName("trkpt").getLength());
            assertEquals("Pause trennt", 2, d.getElementsByTagName("trkseg").getLength());
            assertEquals("A & <B>", d.getElementsByTagName("name").item(0).getTextContent());
            assertEquals(1, d.getElementsByTagName("ele").getLength());
            assertTrue(g, g.contains("lat=\"50.100000\" lon=\"14.400000\"") && g.contains("lon=\"-14.500000\""));
            assertTrue(g.contains("<time>2025-10-09T08:53:20Z</time>"));
        } finally {
            Locale.setDefault(alt);
        }
    }

    @Test
    public void ohneBrauchbarePunkteNichts() {
        assertNull(Gpx.aus(Collections.emptyList(), "x"));
        assertNull(Gpx.aus(Arrays.asList(s(0, 0, 0), s(1, 50.1, 14.4), s(2, Double.NaN, 14), s(3, 91, 14)), "x"));
    }

    @Test
    public void stehendePunkteFallenWegOhnePauseVorzutaeuschen() {
        // 2 Minuten Ampel mit laufenden Punkten: kein neuer Abschnitt
        String g = Gpx.aus(Arrays.asList(s(0, 50.1, 14.4), s(30, 50.1, 14.4), s(60, 50.1, 14.4), s(90, 50.1, 14.4),
                s(120, 50.2, 14.4)), "x");
        assertNotNull(g);
        assertEquals(1, g.split("<trkseg>", -1).length - 1);
        assertEquals(2, g.split("<trkpt", -1).length - 1);
    }

    @Test
    public void dateinameOhneOrt() {
        String n = Gpx.dateiname(T0, ZoneId.of("Europe/Vienna"));
        assertEquals("fahrt-2025-10-09-1053.gpx", n);
    }
}
