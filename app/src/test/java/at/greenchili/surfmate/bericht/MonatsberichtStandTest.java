package at.greenchili.surfmate.bericht;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import at.greenchili.surfmate.monitor.Standverlust;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.TimeZone;

/** 0.1.43.45: Monatsbericht füllt Standverlust, tiefste 12 V im Stand und gespeicherte Wächter-Aufnahmen. */
public class MonatsberichtStandTest {

    static final TimeZone WIEN = TimeZone.getTimeZone("Europe/Vienna");
    static final long H = 3_600_000L;

    private static Standverlust.Ereignis aus(long ts, double soc, double kwh, Boolean scharf) {
        return new Standverlust.Ereignis(ts, true, soc, kwh, scharf);
    }

    private static Standverlust.Ereignis an(long ts, double soc, double kwh, Boolean scharf) {
        return new Standverlust.Ereignis(ts, false, soc, kwh, scharf);
    }

    @Test
    public void standverlustNurParkzeitenDieImMonatBeginnen() throws Exception {
        long[] dez = Monatsbericht.monat("2026-12", WIEN);
        long[] nov = Monatsbericht.monat("2026-11", WIEN);
        List<Standverlust.Ereignis> e = Arrays.asList(
                // Nov: 24 h, 2 % (Wächter an) – gehört nicht zum Dezember
                aus(nov[0] + 10 * H, 60, 30.0, true), an(nov[0] + 34 * H, 58, 29.0, true),
                // Ende Nov abgestellt, im Dezember weggefahren → zählt zum November
                aus(dez[0] - 5 * H, 58, 29.0, true), an(dez[0] + 19 * H, 57, 28.5, true),
                // Dez: 24 h, 2 % (Wächter an)
                aus(dez[0] + 30 * H, 57, 28.5, true), an(dez[0] + 54 * H, 55, 27.5, true),
                // Dez: 48 h, 1 % (Wächter aus)
                aus(dez[0] + 60 * H, 55, 27.5, false), an(dez[0] + 108 * H, 54, 27.0, false));
        JSONObject roh = Standverlust.berechne(e, Collections.<long[]>emptyList(), dez[0], dez[1]);
        JSONObject s = Monatsbericht.standverlust(roh);
        assertTrue(s.getBoolean("proTag"));
        assertEquals(2, s.getInt("parkzeiten"));
        assertEquals(72.0, s.getDouble("stunden"), 0.01);
        assertEquals(1.0, s.getDouble("prozent"), 0.001);           // 3 % in 72 h = 1 %/Tag
        assertEquals(0.5, s.getDouble("kwh"), 0.001);               // 1,5 kWh in 72 h
        assertEquals(2.0, s.getJSONObject("waechterAn").getDouble("prozent"), 0.001);
        assertEquals(1.0, s.getJSONObject("waechterAn").getDouble("kwh"), 0.001);
        assertEquals(0.5, s.getJSONObject("waechterAus").getDouble("prozent"), 0.001);
        assertEquals(1, s.getJSONObject("waechterAus").getInt("parkzeiten"));
    }

    @Test
    public void standverlustOhneParkzeitBleibtNull() throws Exception {
        long[] dez = Monatsbericht.monat("2026-12", WIEN);
        // nur 2 h geparkt (unter MIN_STUNDEN) → nichts belegt
        JSONObject roh = Standverlust.berechne(Arrays.asList(aus(dez[0] + H, 50, 20.0, true),
                an(dez[0] + 3 * H, 50, 20.0, true)), Collections.<long[]>emptyList(), dez[0], dez[1]);
        JSONObject s = Monatsbericht.standverlust(roh);
        assertTrue(s.isNull("prozent"));
        assertTrue(s.isNull("kwh"));
        assertFalse(s.has("proTag"));
        // Datenbank nicht da → ebenfalls null, nichts erfunden
        JSONObject leer = Monatsbericht.standverlust(null);
        assertTrue(leer.isNull("prozent"));
        assertTrue(leer.isNull("kwh"));
    }

    @Test
    public void standverlustUnbekannteWaechterGruppeBleibtNull() throws Exception {
        long[] dez = Monatsbericht.monat("2026-12", WIEN);
        // alte Zeilen ohne Merker: Gesamt belegt, an/aus nicht
        JSONObject roh = Standverlust.berechne(Arrays.asList(aus(dez[0] + H, 50, 20.0, null),
                an(dez[0] + 25 * H, 48, 19.0, null)), Collections.<long[]>emptyList(), dez[0], dez[1]);
        JSONObject s = Monatsbericht.standverlust(roh);
        assertEquals(2.0, s.getDouble("prozent"), 0.001);
        assertTrue(s.isNull("waechterAn"));
        assertTrue(s.isNull("waechterAus"));
    }

    @Test
    public void standverlustMitLadungZaehltNicht() throws Exception {
        long[] dez = Monatsbericht.monat("2026-12", WIEN);
        List<long[]> ladung = new ArrayList<>();
        ladung.add(new long[]{dez[0] + 5 * H, dez[0] + 7 * H});
        JSONObject roh = Standverlust.berechne(Arrays.asList(aus(dez[0] + H, 50, 20.0, true),
                an(dez[0] + 25 * H, 49, 19.5, true)), ladung, dez[0], dez[1]);
        assertTrue(Monatsbericht.standverlust(roh).isNull("prozent"));
    }

    @Test
    public void v12MinNurImMonatUndNurGueltigeWerte() throws Exception {
        long[] dez = Monatsbericht.monat("2026-12", WIEN);
        List<String> z = Arrays.asList(
                (dez[0] - H) + ";11.90;50.0",       // November: zählt nicht
                (dez[0] + H) + ";12.60;50.0",
                (dez[0] + 2 * H) + ";;50.0",        // kein frischer Wert
                (dez[0] + 3 * H) + ";12.41;49.0",
                (dez[0] + 4 * H) + ";0.00;49.0",    // unplausibel
                "kaputt",
                (dez[1]) + ";11.00;48.0");          // Januar: zählt nicht
        double[] v = Monatsbericht.v12Min(z, dez[0], dez[1]);
        assertEquals(12.41, v[0], 0.001);
        assertEquals(dez[0] + H, (long) v[1]);
        assertNull(Monatsbericht.v12Min(Collections.<String>emptyList(), dez[0], dez[1]));
        assertNull(Monatsbericht.v12Min(Arrays.asList((dez[0] + H) + ";;50.0"), dez[0], dez[1]));
        assertNull(Monatsbericht.v12Min(null, dez[0], dez[1]));
    }

    @Test
    public void berichtFuelltBloeckeUndLaesstUnbekanntesNull() throws Exception {
        long[] dez = Monatsbericht.monat("2026-12", WIEN);
        JSONObject stand = Monatsbericht.standverlust(Standverlust.berechne(Arrays.asList(
                aus(dez[0] + H, 50, 20.0, true), an(dez[0] + 25 * H, 48, 19.0, true)),
                Collections.<long[]>emptyList(), dez[0], dez[1]));
        JSONObject b = Monatsbericht.bericht("2026-12", new JSONArray().put("2026-12"), true,
                Monatsbericht.fahren(Collections.emptyList()), Monatsbericht.laden(null, null), null,
                stand, new double[]{12.41, dez[0] + H}, 7);
        assertEquals(2.0, b.getJSONObject("standverlust").getDouble("prozent"), 0.001);
        assertEquals(12.41, b.getJSONObject("akku").getDouble("v12Min"), 0.001);
        assertEquals(dez[0] + H, b.getJSONObject("akku").getLong("v12MinSeit"));
        assertTrue(b.getJSONObject("akku").isNull("sohProzent"));
        assertEquals(7, b.getJSONObject("waechter").getInt("aufnahmen"));
        assertTrue(b.getJSONObject("waechter").getBoolean("aufnahmenNurGespeicherte"));
        assertTrue(b.getJSONObject("waechter").isNull("ereignisse"));

        JSONObject ohne = Monatsbericht.bericht("2026-12", new JSONArray().put("2026-12"), true,
                Monatsbericht.fahren(Collections.emptyList()), Monatsbericht.laden(null, null), null,
                null, null, null);
        assertTrue(ohne.getJSONObject("standverlust").isNull("prozent"));
        assertTrue(ohne.getJSONObject("standverlust").isNull("kwh"));
        assertTrue(ohne.getJSONObject("akku").isNull("v12Min"));
        assertFalse(ohne.getJSONObject("akku").has("v12MinSeit"));
        assertTrue(ohne.getJSONObject("waechter").isNull("aufnahmen"));
        assertTrue(ohne.getJSONObject("waechter").isNull("ereignisse"));
    }

    @Test
    public void handlerVerdrahtetStandverlust12vUndAufnahmen() throws Exception {
        String h = new String(Files.readAllBytes(Paths.get(
                "src/main/java/at/greenchili/surfmate/server/BerichtApiHandler.java")), StandardCharsets.UTF_8);
        assertTrue(h.contains(".getStandverlust(z[0], z[1])"));
        assertTrue(h.contains("StandVerlauf12v.verlauf(), z[0], z[1]"));
        assertTrue(h.contains("f.type = \"sentry\""));
        String web = new String(Files.readAllBytes(Paths.get("src/main/assets/web/local/bericht.html")),
                StandardCharsets.UTF_8);
        assertTrue(web.contains("report.per_day"));
        assertTrue(web.contains("report.standby_guard_on"));
        for (String lang : new String[]{"de", "en", "fr", "it", "nl", "es", "pt", "tr", "pl", "hu"}) {
            JSONObject r = new JSONObject(new String(Files.readAllBytes(Paths.get(
                    "src/main/assets/web/i18n/" + lang + ".json")), StandardCharsets.UTF_8)).getJSONObject("report");
            for (String k : new String[]{"per_day", "standby_guard_on", "standby_guard_off", "recordings_stored"}) {
                assertFalse(lang + ":" + k, r.optString(k, "").isEmpty());
            }
        }
    }
}
