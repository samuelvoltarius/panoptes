package at.greenchili.surfmate.telemetry;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import org.json.JSONArray;
import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;

/** 0.1.43.30: Zusatzwerte der Dashcam-Einblendung (Ort, Tempolimit, Leistung). */
public class EinblendungZusatzTest {

    @Test
    public void neueFelderSindStandardAusUndHabenFesteSchluessel() {
        TelemetryFields alt = TelemetryFields.legacyDefault();
        for (TelemetryFields.Field f : new TelemetryFields.Field[]{TelemetryFields.Field.ADDRESS,
                TelemetryFields.Field.SPEED_LIMIT, TelemetryFields.Field.POWER}) {
            assertFalse(f.isLegacyDefault());
            assertFalse(alt.has(f));
        }
        assertEquals(TelemetryFields.Field.ADDRESS, TelemetryFields.Field.fromKey("address"));
        assertEquals(TelemetryFields.Field.SPEED_LIMIT, TelemetryFields.Field.fromKey("speedLimit"));
        assertEquals(TelemetryFields.Field.POWER, TelemetryFields.Field.fromKey("power"));
        TelemetryFields t = TelemetryFields.fromJsonArray(new JSONArray().put("power").put("address"));
        assertTrue(t.has(TelemetryFields.Field.POWER));
        assertTrue(t.has(TelemetryFields.Field.ADDRESS));
        assertFalse(t.has(TelemetryFields.Field.SPEED));
    }

    @Test
    public void leistungNurFrisch() {
        long jetzt = 1_000_000L;
        assertEquals("42 kW", EinblendungZusatz.leistung(41.6, jetzt - 1_000, jetzt));
        assertEquals("-12 kW", EinblendungZusatz.leistung(-12.2, jetzt - 1_000, jetzt));
        assertEquals("-- kW", EinblendungZusatz.leistung(41.6, jetzt - 60_000, jetzt));
        assertEquals("-- kW", EinblendungZusatz.leistung(41.6, 0, jetzt));
        assertEquals("-- kW", EinblendungZusatz.leistung(Double.NaN, jetzt, jetzt));
        assertEquals("-- kW", EinblendungZusatz.leistung(5000, jetzt, jetzt));
        assertEquals("-- kW", EinblendungZusatz.leistung(10, jetzt + 5, jetzt));
    }

    @Test
    public void tempolimitNieGeraten() {
        assertEquals("50", EinblendungZusatz.tempolimit(50));
        assertEquals("130", EinblendungZusatz.tempolimit(130));
        assertEquals("--", EinblendungZusatz.tempolimit(-1));
        assertEquals("--", EinblendungZusatz.tempolimit(0));
        assertEquals("--", EinblendungZusatz.tempolimit(250));
    }

    @Test
    public void ortWirdGekuerztUndBereinigt() {
        assertEquals("--", EinblendungZusatz.ortKurz(null));
        assertEquals("--", EinblendungZusatz.ortKurz("  \n "));
        assertEquals("Lend, Graz", EinblendungZusatz.ortKurz(" Lend,\n  Graz "));
        String lang = EinblendungZusatz.ortKurz("Sankt Leonhard, Graz, Steiermark, Österreich");
        assertTrue(lang.endsWith("…"));
        assertEquals(EinblendungZusatz.ORT_MAX_ZEICHEN, lang.codePointCount(0, lang.length()));
    }

    @Test
    public void ortFragtSeltenUndNurNachBewegung() {
        EinblendungZusatz.Ort o = new EinblendungZusatz.Ort();
        long t = 10_000_000L;
        assertFalse(o.sollFragen(Double.NaN, 15.4, t));
        assertTrue(o.sollFragen(47.07, 15.44, t));
        assertFalse("nicht gleich nochmal", o.sollFragen(47.08, 15.45, t + 1_000));
        o.setze("Lend, Graz", t + 2_000);
        assertEquals("Lend, Graz", o.text(t + 3_000));
        assertFalse("ohne Bewegung kein neues Nachschlagen",
                o.sollFragen(47.07, 15.44, t + EinblendungZusatz.Ort.ABSTAND_MS + 5_000));
        assertTrue("nach Bewegung schon",
                o.sollFragen(47.09, 15.44, t + EinblendungZusatz.Ort.ABSTAND_MS + 5_000));
        assertEquals("alter Name verfällt", "--", o.text(t + 2_000 + EinblendungZusatz.Ort.GUELTIG_MS + 1));
    }

    @Test
    public void rendererKenntDieNeuenFelder() throws Exception {
        String r = new String(Files.readAllBytes(Paths.get(
                "src/main/java/at/greenchili/surfmate/telemetry/OverlayBitmapRenderer.java")), StandardCharsets.UTF_8);
        for (String f : new String[]{"Field.ADDRESS,", "Field.SPEED_LIMIT,", "Field.POWER,"}) {
            assertTrue(f, r.contains(f));
        }
        // Ort nur über den Geocoder mit Nutzer-Einstellung, nie selbst online
        assertTrue(r.contains("resolveCachedOnly(lat, lon, \"recording\")"));
        assertFalse(r.contains("nominatim"));
        assertNotNull(TelemetryFields.Field.fromKey("speedLimit"));
    }
}
