package at.greenchili.surfmate.byd;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.json.JSONObject;
import org.junit.After;
import org.junit.Test;

/** 0.1.44 (P1): Live-Steigung nur auf Anforderung und nur frisch. */
public class SteigungLiveTest {

    @After
    public void weg() { SteigungLive.zuruecksetzen(); }

    @Test
    public void anforderungGiltEinFenster() {
        assertFalse(SteigungLive.gewuenscht(1_000));
        SteigungLive.anfordern(1_000);
        assertTrue(SteigungLive.gewuenscht(1_000 + SteigungLive.FENSTER_MS - 1));
        assertFalse(SteigungLive.gewuenscht(1_000 + SteigungLive.FENSTER_MS));
    }

    @Test
    public void nurFrischeUndPlausibleWerte() throws Exception {
        assertEquals(JSONObject.NULL, SteigungLive.stand(5_000));
        SteigungLive.gemessen(Math.toDegrees(Math.atan(0.06)), 5_000);
        JSONObject o = (JSONObject) SteigungLive.stand(6_000);
        assertEquals(6.0, o.getDouble("pct"), 0.001);
        assertEquals(3.4, o.getDouble("grad"), 0.001);
        assertEquals(1_000, o.getLong("alterMs"));
        assertEquals(JSONObject.NULL, SteigungLive.stand(5_000 + SteigungLive.FRISCH_MS + 1));
        // unplausibel überschreibt nichts
        SteigungLive.gemessen(80, 7_000);
        assertEquals(6.0, ((JSONObject) SteigungLive.stand(7_000)).getDouble("pct"), 0.001);
        assertNull(SteigungLive.json(Double.NaN, 1, 2));
        assertEquals(-10.0, SteigungLive.prozent(Math.toDegrees(Math.atan(-0.1))), 0.001);
    }

    @Test
    public void sammlerLiestAuchBeiAnforderung() throws Exception {
        java.io.File f = new java.io.File("src/main/java/at/greenchili/surfmate/byd/BydDataCollector.java");
        if (!f.exists()) f = new java.io.File("app/" + f.getPath());
        String s = new String(java.nio.file.Files.readAllBytes(f.toPath()), java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(s.contains("|| SteigungLive.gewuenscht(System.currentTimeMillis())"));
        assertTrue(s.contains("SteigungLive.gemessen(degrees, System.currentTimeMillis())"));
    }
}
