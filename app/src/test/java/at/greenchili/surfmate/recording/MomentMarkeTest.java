package at.greenchili.surfmate.recording;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** P4 „Moment markieren“ (VERTRAG_P4 §3): Sofort-Clip oder Zeitpunkt, Schutz passender Aufnahmen, Grenzen. */
public class MomentMarkeTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    static final long T = 1_800_000_000_000L;

    static final class U implements MomentMarke.Umgebung {
        long jetzt = T;
        boolean clipGeht;
        final List<String> clipQuellen = new ArrayList<>();
        final List<JSONObject> rows = new ArrayList<>();
        final List<String> behalten = new ArrayList<>();

        public boolean sofortClip(String quelle) { clipQuellen.add(quelle); return clipGeht; }
        public List<JSONObject> zeilen(long von, long bis) {
            List<JSONObject> l = new ArrayList<>();
            for (JSONObject r : rows) {
                long ts = r.optLong("timestamp");
                if (ts >= von && ts <= bis) l.add(r);
            }
            return l;
        }
        public boolean behalten(String stamm, long j) { behalten.add(stamm); return true; }
        public long jetzt() { return jetzt; }
    }

    static JSONObject row(String id, String name, long ts) throws Exception {
        return new JSONObject().put("id", id).put("filename", name).put("timestamp", ts);
    }

    MomentMarke neu(U u) {
        return new MomentMarke(u, new File(tmp.getRoot(), "momente.json").getPath(), false);
    }

    @Test
    public void passendeDeckenDenZeitpunkt() throws Exception {
        List<JSONObject> z = Arrays.asList(
                row("a", "cam_a.mp4", T - 10 * 60_000L),   // zu alt
                row("b", "cam_b.mp4", T - 4 * 60_000L),    // älter als c
                row("c", "cam_c.mp4", T - 90_000L),        // deckt T (jüngste davor)
                row("d", "cam_d.mp4", T + 30_000L),        // Folgesegment
                row("e", "cam_e.mp4", T + 5 * 60_000L));   // zu spät
        List<JSONObject> p = MomentMarke.passende(z, T);
        assertEquals(2, p.size());
        assertEquals("c", p.get(0).getString("id"));
        assertEquals("d", p.get(1).getString("id"));
    }

    @Test
    public void sofortClipWennKameraFrei() throws Exception {
        U u = new U();
        u.clipGeht = true;
        MomentMarke m = neu(u);
        MomentMarke.Ergebnis e = m.markieren(MomentMarke.QUELLE_HANDY);
        assertTrue(e.ok);
        assertEquals("aufnahme", e.json.getString("status"));
        assertEquals(20, e.json.getInt("sekundenVorher"));
        assertEquals(Arrays.asList("handy"), u.clipQuellen);
    }

    @Test
    public void nurZeitpunktWennWaechterDieKameraHat() throws Exception {
        U u = new U();
        MomentMarke m = neu(u);
        MomentMarke.Ergebnis e = m.markieren("irgendwas");
        assertTrue(e.ok);
        assertEquals("gemerkt", e.json.getString("status"));
        JSONObject s = m.stand().getJSONArray("momente").getJSONObject(0);
        assertEquals("auto", s.getString("quelle"));
        assertEquals("wartet", s.getString("status"));
    }

    @Test
    public void schuetztPassendeUndWirdFertig() throws Exception {
        U u = new U();
        MomentMarke m = neu(u);
        m.markieren(MomentMarke.QUELLE_AUTO);
        u.rows.add(row("s1", "event_1.mp4", T - 20_000L));
        u.jetzt = T + 40_000L;
        assertEquals(1, m.pruefen());
        assertEquals(Arrays.asList("event_1"), u.behalten);
        u.rows.add(row("s2", "event_2.mp4", T + 45_000L));
        u.jetzt = T + 60_000L;
        m.pruefen();
        assertEquals(Arrays.asList("event_1", "event_2"), u.behalten);
        u.jetzt = T + 40_000L + MomentMarke.NACHSUCHEN_MS;
        assertEquals(0, m.pruefen());
        JSONObject s = m.stand().getJSONArray("momente").getJSONObject(0);
        assertEquals("geschuetzt", s.getString("status"));
        JSONArray clips = s.getJSONArray("clips");
        assertEquals(2, clips.length());
        // nichts doppelt geschützt
        m.pruefen();
        assertEquals(2, u.behalten.size());
    }

    @Test
    public void ehrlichKeinClipNachDerWartezeit() throws Exception {
        U u = new U();
        MomentMarke m = neu(u);
        m.markieren(MomentMarke.QUELLE_AUTO);
        u.jetzt = T + MomentMarke.WARTEN_MS - 1;
        assertEquals(1, m.pruefen());
        u.jetzt = T + MomentMarke.WARTEN_MS;
        assertEquals(0, m.pruefen());
        assertEquals("kein_clip", m.stand().getJSONArray("momente").getJSONObject(0).getString("status"));
    }

    @Test
    public void ratenlimitUndHoechstzahl() throws Exception {
        U u = new U();
        MomentMarke m = neu(u);
        for (int i = 0; i < MomentMarke.LIMIT; i++) {
            u.jetzt = T + i * 1000L;
            assertTrue(m.markieren("auto").ok);
        }
        u.jetzt = T + 7000L;
        MomentMarke.Ergebnis e = m.markieren("auto");
        assertFalse(e.ok);
        assertEquals("ratenlimit", e.fehler);
        long spaeter = T;
        for (int i = 0; i < 40; i++) {
            spaeter += MomentMarke.LIMIT_FENSTER_MS;
            u.jetzt = spaeter;
            m.markieren("auto");
        }
        assertEquals(MomentMarke.MAX_MARKEN, m.stand().getJSONArray("momente").length());
    }

    @Test
    public void ueberstehtNeustart() throws Exception {
        U u = new U();
        MomentMarke m = neu(u);
        m.markieren("handy");
        MomentMarke m2 = neu(u);
        assertEquals(1, m2.stand().getJSONArray("momente").length());
        assertFalse(m2.stand().toString().contains("lat"));
    }
}
