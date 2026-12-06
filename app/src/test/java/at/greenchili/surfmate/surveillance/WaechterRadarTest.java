package at.greenchili.surfmate.surveillance;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.assertFalse;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.Collections;

import at.greenchili.surfmate.ai.Detection;

/** P4 Wächter-Radar (VERTRAG_P4 §2): Schätzung ehrlich, nur Art/Winkel/Nähe/Zeit, Grenzen, Speicher, Einspeisung. */
public class WaechterRadarTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private static Detection d(int cls, float conf, int x, int y, int w, int h) {
        return new Detection(cls, conf, x, y, w, h);
    }

    private WaechterRadar neu() throws Exception {
        return new WaechterRadar(new File(tmp.getRoot(), "radar.json").getPath());
    }

    @Test
    public void artenNachCoco() {
        assertEquals("person", WaechterRadar.art(0));
        assertEquals("fahrzeug", WaechterRadar.art(2));
        assertEquals("fahrzeug", WaechterRadar.art(7));
        assertEquals("rad", WaechterRadar.art(1));
        assertEquals("tier", WaechterRadar.art(16));
        assertNull(WaechterRadar.art(40));
    }

    @Test
    public void winkelSeitePlusLageImBild() {
        assertEquals(0, WaechterRadar.winkel(0, 0.5f));      // vorne Mitte
        assertEquals(315, WaechterRadar.winkel(0, 0f));      // vorne, linker Bildrand → vorne links
        assertEquals(45, WaechterRadar.winkel(0, 1f));       // vorne, rechter Bildrand → vorne rechts
        assertEquals(90, WaechterRadar.winkel(1, 0.5f));
        assertEquals(135, WaechterRadar.winkel(1, 1f));      // rechte Kamera, rechter Bildrand → hinten rechts
        assertEquals(180, WaechterRadar.winkel(2, 0.5f));
        assertEquals(270, WaechterRadar.winkel(3, 0.5f));
        assertEquals(45, WaechterRadar.winkel(0, 7f));       // begrenzt
    }

    @Test
    public void naeheBleibtImBereichUndWaechstMitKasten() {
        assertTrue(WaechterRadar.naehe(0f) >= 0.15);
        assertTrue(WaechterRadar.naehe(1f) <= 0.95);
        assertTrue(WaechterRadar.naehe(0.5f) > WaechterRadar.naehe(0.1f));
    }

    @Test
    public void meldenNurBekannteArtenUndSichereKaesten() throws Exception {
        WaechterRadar r = neu();
        int n = r.melden(Arrays.asList(d(0, 0.8f, 140, 60, 40, 120), d(40, 0.9f, 0, 0, 10, 10),
                d(2, 0.2f, 0, 0, 50, 50)), new int[]{1, 2, 3}, 1, 320, 240, 1_000_000L);
        assertEquals(1, n);
        JSONObject a = r.abfrage(24, 1_000_000L);
        assertTrue(a.getBoolean("ok"));
        assertTrue("immer als Schätzung gekennzeichnet", a.getBoolean("geschaetzt"));
        JSONArray p = a.getJSONArray("punkte");
        assertEquals(1, p.length());
        JSONObject o = p.getJSONObject(0);
        assertEquals("person", o.getString("art"));
        assertEquals("rechts", o.getString("seite"));
        assertEquals(90, o.getInt("winkel"));
        assertEquals("nah", o.getString("zone"));
        assertFalse("kein Ort", o.has("lat"));
        assertFalse("keine Kästen", o.has("x"));
        assertEquals(1, a.getJSONObject("kegel").getInt("kamera"));
        assertEquals(90, a.getJSONObject("kegel").getInt("winkel"));
    }

    @Test
    public void eineSpurHoechstensAlleFuenfSekunden() throws Exception {
        WaechterRadar r = neu();
        r.melden(Collections.singletonList(d(0, 0.8f, 10, 10, 30, 60)), new int[]{7}, 0, 320, 240, 1_000_000L);
        r.melden(Collections.singletonList(d(0, 0.8f, 12, 10, 30, 60)), new int[]{7}, 0, 320, 240, 1_002_000L);
        assertEquals(1, r.anzahl());
        r.melden(Collections.singletonList(d(0, 0.8f, 14, 10, 30, 60)), new int[]{7}, 0, 320, 240, 1_006_000L);
        assertEquals(2, r.anzahl());
        r.melden(Collections.singletonList(d(0, 0.8f, 14, 10, 30, 60)), new int[]{8}, 0, 320, 240, 1_006_500L);
        assertEquals(3, r.anzahl());
    }

    @Test
    public void grenzenAnzahlUndAlter() throws Exception {
        WaechterRadar r = neu();
        long t = 10_000_000_000L;
        for (int i = 0; i < WaechterRadar.MAX_PUNKTE + 40; i++) {
            r.melden(Collections.singletonList(d(2, 0.9f, 100, 100, 40, 40)), null, i % 4, 320, 240, t + i);
        }
        assertEquals(WaechterRadar.MAX_PUNKTE, r.anzahl());
        JSONObject spaeter = r.abfrage(72, t + WaechterRadar.MAX_ALTER_MS + 10_000L);
        assertEquals(0, spaeter.getJSONArray("punkte").length());
        assertTrue(spaeter.isNull("kegel"));
    }

    @Test
    public void zeitfensterNeuesteZuerst() throws Exception {
        WaechterRadar r = neu();
        long t = 50_000_000_000L;
        r.melden(Collections.singletonList(d(0, 0.9f, 100, 100, 40, 40)), null, 2, 320, 240, t - 3 * 3_600_000L);
        r.melden(Collections.singletonList(d(16, 0.9f, 100, 100, 40, 40)), null, 3, 320, 240, t - 60_000L);
        JSONObject eine = r.abfrage(1, t);
        assertEquals(1, eine.getJSONArray("punkte").length());
        assertEquals("tier", eine.getJSONArray("punkte").getJSONObject(0).getString("art"));
        JSONObject alle = r.abfrage(24, t);
        assertEquals(2, alle.getJSONArray("punkte").length());
        assertEquals("tier", alle.getJSONArray("punkte").getJSONObject(0).getString("art"));
        assertEquals(3, alle.getJSONObject("kegel").getInt("kamera"));
        assertEquals(72, r.abfrage(500, t).getInt("stunden"));
    }

    @Test
    public void speichertUndLaedtOhneOrt() throws Exception {
        File f = new File(tmp.getRoot(), "radar.json");
        WaechterRadar r = new WaechterRadar(f.getPath());
        r.melden(Collections.singletonList(d(0, 0.9f, 100, 100, 40, 40)), null, 0, 320, 240, 2_000_000L);
        assertTrue(f.isFile());
        String inhalt = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
        assertFalse(inhalt.contains("lat"));
        WaechterRadar r2 = new WaechterRadar(f.getPath());
        assertEquals(1, r2.abfrage(24, 2_000_100L).getJSONArray("punkte").length());
        r2.leeren();
        assertFalse(f.exists());
    }

    @Test
    public void einspeisungNurNachBestaetigungImQuadrantenRaum() throws Exception {
        String eng = new String(Files.readAllBytes(Paths.get(
                "src/main/java/at/greenchili/surfmate/surveillance/SurveillanceEngineGpu.java")), StandardCharsets.UTF_8);
        int stempel = eng.indexOf("lastAiConfirmationElapsedMs = detectionObservationElapsedMs;");
        int radar = eng.indexOf("WaechterRadar.get().melden(cqtDetections");
        assertTrue(stempel > 0 && radar > stempel && radar - stempel < 900);
        assertTrue(eng.substring(stempel, radar).contains("!(usedFoveated && !fovMapValid)"));
    }
}
