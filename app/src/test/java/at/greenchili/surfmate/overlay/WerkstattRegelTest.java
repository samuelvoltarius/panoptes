package at.greenchili.surfmate.overlay;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.json.JSONObject;
import org.junit.Test;

/** 0.1.43.55 Werkstattmodus: Ende, falsche Uhr, Neustart, PIN und Zählung. */
public class WerkstattRegelTest {

    private static final long H = 3_600_000L, UHR = 1_800_000_000_000L, MONO = 5_000_000L;

    private static WerkstattRegel an(long dauer) {
        WerkstattRegel r = new WerkstattRegel();
        assertNull(r.an("4711", dauer, UHR, MONO));
        return r;
    }

    private static WerkstattRegel neustart(WerkstattRegel r, long monoAlt, long monoNeu) throws Exception {
        return WerkstattRegel.ausJson(new JSONObject(r.alsJson(monoAlt).toString()), monoNeu);
    }

    @Test
    public void endetVonSelbst() {
        WerkstattRegel r = an(8 * H);
        assertTrue(r.laeuft(UHR + 8 * H - 1, MONO + 8 * H - 1));
        assertFalse(r.laeuft(UHR + 8 * H, MONO + 8 * H));
        assertEquals(UHR + 8 * H, r.bis(UHR + H, MONO + H));
    }

    @Test
    public void nurSinnvolleEingaben() {
        WerkstattRegel r = new WerkstattRegel();
        assertEquals("pin_ungueltig", r.an("12", 2 * H, UHR, MONO));
        assertEquals("pin_ungueltig", r.an("12ab", 2 * H, UHR, MONO));
        assertEquals("dauer_ungueltig", r.an("1234", 0, UHR, MONO));
        assertEquals("höchstens drei Tage", "dauer_ungueltig", r.an("1234", 73 * H, UHR, MONO));
        assertFalse(r.eingeschaltet());
        assertNull(r.an("1234", 72 * H, UHR, MONO));
        assertEquals("eine neue PIN ersetzt die alte nicht", "schon_an", r.an("9999", 2 * H, UHR, MONO));
    }

    @Test
    public void falscheUhrVerlaengertNie() {
        WerkstattRegel r = an(8 * H);
        assertTrue("Uhr steht nach Neustart auf 1970", r.laeuft(0, MONO + H));
        assertFalse(r.laeuft(0, MONO + 8 * H));
        assertFalse("zurückgestellte Uhr", r.laeuft(UHR + 1, MONO + 8 * H));
        assertFalse("vorgestellte Uhr beendet eher", r.laeuft(UHR + 9 * H, MONO + H));
    }

    @Test
    public void ueberstehtNeustartUndUpdate() throws Exception {
        WerkstattRegel r = an(8 * H);
        r.zaehle("a.b", UHR + H);
        WerkstattRegel n = neustart(r, MONO + 2 * H, 1_000);
        assertTrue(n.laeuft(UHR + 2 * H, 1_000));
        assertEquals(UHR + 8 * H, n.bis(UHR + 2 * H, 1_000));
        assertFalse("nach dem Neustart ist der Schirm zu", n.frei(1_000));
        assertTrue(n.entsperren("4711", 2_000).entsperrt);
        assertFalse("Gerät war lange aus", n.laeuft(UHR + 9 * H, 3_000));
        assertFalse("Uhr nie gestellt: die Dauer zählt trotzdem ab", n.laeuft(0, 1_000 + 6 * H));
        WerkstattRegel.Bilanz b = n.beenden();
        assertEquals(Integer.valueOf(1), b.anzahl.get("a.b"));
        assertEquals(Long.valueOf(UHR + H), b.zuletzt.get("a.b"));
    }

    @Test
    public void kaputteDateiHeisstAus() throws Exception {
        assertFalse(WerkstattRegel.ausJson(null, 0).eingeschaltet());
        assertFalse(WerkstattRegel.ausJson(new JSONObject(), 0).eingeschaltet());
        JSONObject gut = an(8 * H).alsJson(MONO);
        assertTrue(WerkstattRegel.ausJson(gut, 0).eingeschaltet());
        JSONObject ohneZufall = new JSONObject(gut.toString());   // Salz und Hash sind zufällige Hexziffern, „4711“ kann darin vorkommen
        ohneZufall.remove("salz");
        ohneZufall.remove("hash");
        assertFalse(gut.toString(), ohneZufall.toString().contains("4711"));
        assertEquals(64, gut.getString("hash").length());
        for (String k : new String[] {"start", "bis", "dauer", "verbraucht", "salz", "hash"}) {
            JSONObject j = new JSONObject(gut.toString());
            j.remove(k);
            assertFalse(k, WerkstattRegel.ausJson(j, 0).eingeschaltet());
        }
        JSONObject lang = new JSONObject(gut.toString()).put("dauer", 1000 * H).put("bis", gut.getLong("start") + 1000 * H);
        assertFalse("zu lang", WerkstattRegel.ausJson(lang, 0).eingeschaltet());
    }

    @Test
    public void pinOeffnetZehnMinuten() {
        WerkstattRegel r = an(8 * H);
        assertFalse(r.frei(MONO));
        assertEquals("falsch", r.entsperren("0000", MONO).grund);
        assertTrue(r.entsperren("4711", MONO).entsperrt);
        assertTrue(r.frei(MONO + WerkstattRegel.FREIGABE_MS - 1));
        assertFalse(r.frei(MONO + WerkstattRegel.FREIGABE_MS));
        r.entsperren("4711", MONO);
        r.sperren();
        assertFalse(r.frei(MONO + 1));
        assertEquals(0, r.freiNochMs(MONO + 1));
    }

    @Test
    public void ratenDauertLangeAberSperrtNieFuerImmer() throws Exception {
        WerkstattRegel r = an(8 * H);
        long t = MONO;
        int gemeldet = 0;
        for (int i = 0; i < 20; i++) {
            ValetRegel.Versuch v = r.entsperren("0000", t);
            assertEquals("falsch", v.grund);
            if (v.melden) gemeldet++;
            if (v.wartenMs > 0) assertEquals("warten", r.entsperren("4711", t + v.wartenMs - 1).grund);
            t += v.wartenMs;
        }
        assertEquals(4, gemeldet);
        assertEquals("Neustart setzt die Wartezeit nicht zurück", "warten", neustart(r, t, 500).entsperren("4711", 600).grund);
        assertTrue("danach geht die richtige PIN", r.entsperren("4711", t).entsperrt);
    }

    @Test
    public void bilanzGenauEinmal() {
        WerkstattRegel r = an(8 * H);
        r.zaehle("x", 1);
        r.zaehle("x", 2);
        r.zaehle("y", 3);
        WerkstattRegel.Bilanz b = r.beenden();
        assertNotNull(b);
        assertEquals("{x=2, y=1}", b.anzahl.toString());
        assertEquals(Long.valueOf(2), b.zuletzt.get("x"));
        assertNull(r.beenden());
        assertEquals("nicht_aktiv", r.entsperren("4711", MONO).grund);
    }
}
