package at.greenchili.surfmate.planer;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.json.JSONObject;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

/** Rundgang 08.12. V-1: Verbrauchsfaktor geht mit Einwilligung an den Planer – nur der Faktor, nie Fahrten. */
public class FaktorLernenTest {

    static final class Umg implements FaktorLernen.Umgebung {
        boolean einwilligung = true;
        String[] token = {"X-Device-Token", "geraet"};
        String fahrzeug = "BYD Dolphin Surf Comfort";
        JSONObject gespeichert;
        @Override public boolean einwilligung() { return einwilligung; }
        @Override public String[] geraeteToken() { return token; }
        @Override public String fahrzeug() { return fahrzeug; }
        @Override public String autoId() { return "surf1"; }
        @Override public JSONObject lade() {
            try { return gespeichert == null ? null : new JSONObject(gespeichert.toString()); } catch (Exception e) { return null; }
        }
        @Override public void speichere(JSONObject z) {
            try { gespeichert = new JSONObject(z.toString()); } catch (Exception e) { throw new AssertionError(e); }
        }
    }

    static final class Netz implements AutoZustand.Netz {
        final List<String> ops = new ArrayList<>();
        final List<JSONObject> bodies = new ArrayList<>();
        String modell = "physik-1";
        double modellKwh = 10.0;
        int codeModell = 200, codeFaktor = 200;
        boolean offline;
        @Override public PlanerVerbindung.Antwort post(String op, String[] token, JSONObject body) {
            if (offline) return null;
            ops.add(op);
            bodies.add(body);
            try {
                if ("modell-verbrauch".equals(op)) {
                    return new PlanerVerbindung.Antwort(codeModell, new JSONObject()
                            .put("ok", true).put("modell_kwh", modellKwh).put("akku_kwh", 43.2).put("modell", modell));
                }
                return new PlanerVerbindung.Antwort(codeFaktor, new JSONObject().put("ok", true));
            } catch (Exception e) {
                throw new AssertionError(e);
            }
        }
    }

    static FaktorLernen.Fahrt fahrt(double km, double min, double kwhVerbraucht) {
        FaktorLernen.Fahrt f = new FaktorLernen.Fahrt();
        f.km = km; f.dauerMin = min; f.socStart = 80; f.socEnde = 55;
        f.kwhStart = 30; f.kwhEnde = 30 - kwhVerbraucht;
        f.tempC = 4.0; f.aufM = 120.0; f.abM = 90.0;
        return f;
    }

    @Test
    public void ohneEinwilligungGehtNichtsRaus() {
        Umg u = new Umg();
        u.einwilligung = false;
        Netz n = new Netz();
        FaktorLernen l = new FaktorLernen(n, u);
        l.fahrtBeendet(fahrt(80, 60, 11));
        l.takt(1_000);
        assertTrue(n.ops.isEmpty());
        assertNull("nichts gemerkt", u.gespeichert);
    }

    @Test
    public void fahrtWirdGelerntUndNurDerFaktorGemeldet() throws Exception {
        Umg u = new Umg();
        Netz n = new Netz();
        FaktorLernen l = new FaktorLernen(n, u);
        l.fahrtBeendet(fahrt(80, 60, 11));
        l.takt(1_000);
        assertEquals(List.of("modell-verbrauch", "mein-faktor"), n.ops);

        JSONObject anfrage = n.bodies.get(0);
        assertEquals("BYD Dolphin Surf Comfort", anfrage.getString("fahrzeug"));
        assertEquals(80.0, anfrage.getDouble("km"), 1e-9);
        assertFalse("kein Ort in der Modellanfrage", anfrage.has("lat") || anfrage.has("lon") || anfrage.has("start"));

        JSONObject meldung = n.bodies.get(1);
        // Verhältnis 11/10 = 1,1; ein Fahrt geschrumpft: 1 + 0,1 · 1/5 = 1,02
        assertEquals(1.02, meldung.getDouble("faktor"), 1e-9);
        assertEquals(1, meldung.getInt("fahrten"));
        assertEquals("panoptes", meldung.getString("quelle"));
        assertEquals("physik-1", meldung.getString("modell"));
        assertEquals("surf1", meldung.getString("auto"));
        assertFalse("Community-Wahl bleibt im Konto", meldung.has("community"));
        for (String k : new String[] {"km", "dauer_min", "soc_start", "verhaeltnisse", "fahrt"}) {
            assertFalse("keine Fahrtdaten in mein-faktor: " + k, meldung.has(k));
        }
        assertEquals("gesendet", l.stand().getString("status"));

        // Ohne neue Fahrt kein zweiter Versand
        l.takt(500_000);
        assertEquals(2, n.ops.size());
    }

    @Test
    public void unterwegsGeladenOderZuKurzZaehltNicht() {
        FaktorLernen.Fahrt geladen = fahrt(80, 60, 11);
        geladen.socEnde = 90;
        assertFalse(FaktorLernen.taugt(geladen));
        assertFalse("zu kurz", FaktorLernen.taugt(fahrt(5, 10, 1)));
        assertFalse("unplausibel schnell", FaktorLernen.taugt(fahrt(300, 60, 40)));
        assertTrue(FaktorLernen.taugt(fahrt(80, 60, 11)));
    }

    @Test
    public void netzfehlerLaesstDieFahrtLiegen() {
        Umg u = new Umg();
        Netz n = new Netz();
        n.offline = true;
        FaktorLernen l = new FaktorLernen(n, u);
        l.fahrtBeendet(fahrt(80, 60, 11));
        l.takt(1_000);
        assertEquals(1, u.gespeichert.optJSONArray("offen").length());
        n.offline = false;
        l.takt(10 * 60_000L);
        assertEquals(List.of("modell-verbrauch", "mein-faktor"), n.ops);
        assertEquals(0, u.gespeichert.optJSONArray("offen").length());
    }

    @Test
    public void neueRechenweiseBeginntVonVorn() throws Exception {
        Umg u = new Umg();
        Netz n = new Netz();
        FaktorLernen l = new FaktorLernen(n, u);
        l.fahrtBeendet(fahrt(80, 60, 11));
        l.fahrtBeendet(fahrt(90, 70, 12));
        l.takt(1_000);
        assertEquals(2, n.bodies.get(n.bodies.size() - 1).getInt("fahrten"));
        n.modell = "byd-tabelle-1";
        l.fahrtBeendet(fahrt(80, 60, 11));
        l.takt(2_000);
        JSONObject letzte = n.bodies.get(n.bodies.size() - 1);
        assertEquals(1, letzte.getInt("fahrten"));
        assertEquals("byd-tabelle-1", letzte.getString("modell"));
    }

    @Test
    public void einwilligungZurueckVerwirftOffeneFahrten() {
        Umg u = new Umg();
        Netz n = new Netz();
        n.offline = true;
        FaktorLernen l = new FaktorLernen(n, u);
        l.fahrtBeendet(fahrt(80, 60, 11));
        u.einwilligung = false;
        l.takt(1_000);
        assertFalse(u.gespeichert.has("offen"));
    }

    @Test
    public void ohneFahrzeugOderSchluesselKeinVersand() {
        Umg u = new Umg();
        u.fahrzeug = null;
        Netz n = new Netz();
        FaktorLernen l = new FaktorLernen(n, u);
        l.fahrtBeendet(fahrt(80, 60, 11));
        l.takt(1_000);
        assertTrue(n.ops.isEmpty());
        u.fahrzeug = "BYD Dolphin Surf Comfort";
        u.token = null;
        l.takt(2_000);
        assertTrue(n.ops.isEmpty());
    }
}
