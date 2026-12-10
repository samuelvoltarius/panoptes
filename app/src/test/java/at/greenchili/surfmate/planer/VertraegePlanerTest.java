package at.greenchili.surfmate.planer;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import at.greenchili.surfmate.reichweite.Faktor;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Set;

/**
 * Rundgang 08.12. (V-7): Die Planer-Aufrufe des Autos gegen die gemeinsamen Vertragsbeispiele
 * {@code web/shared/gemeinsam/vertraege/auto-planer/*.json} (panoptes-gemeinsam 58ce447).
 */
public class VertraegePlanerTest {

    private static JSONObject vertrag(String name) throws Exception {
        return new JSONObject(GemeinsamFahrzeugeTest.lies(GemeinsamFahrzeugeTest.gemeinsam("vertraege/auto-planer/" + name)));
    }

    private static Set<String> schluessel(JSONObject o) {
        Set<String> s = new HashSet<>();
        Iterator<String> it = o.keys();
        while (it.hasNext()) s.add(it.next());
        return s;
    }

    /** Gleiche JSON-Art je Feld wie im Beispiel (Zahl, Text, Wahrheitswert, Objekt). */
    private static void gleicheArt(JSONObject soll, JSONObject ist) throws Exception {
        for (String k : schluessel(ist)) {
            if (!soll.has(k)) continue;
            Object a = soll.get(k), b = ist.get(k);
            assertEquals(k, a instanceof Number, b instanceof Number);
            assertEquals(k, a instanceof String, b instanceof String);
            assertEquals(k, a instanceof Boolean, b instanceof Boolean);
            assertEquals(k, a instanceof JSONObject, b instanceof JSONObject);
        }
    }

    private static class Env implements AutoZustand.Umgebung {
        AutoZustand.Fahrzeug fz;
        AutoZustand.Messung m;
        boolean gesendet, positionGesendet, position = true, mitVorlieben = true;
        public boolean einwilligung() { return true; }
        public boolean positionEinwilligung() { return position; }
        public String autoId() { return "a-0123456789abcdef"; }
        public String[] geraeteToken() { return AutoZustandTest.TOKEN; }
        public AutoZustand.Messung messung() { return m; }
        public boolean hatGesendet() { return gesendet; }
        public void merkeGesendet(boolean v) { gesendet = v; }
        public boolean hatPositionGesendet() { return positionGesendet; }
        public void merkePositionGesendet(boolean v) { positionGesendet = v; }
        @Override public String fahrzeug() { return "BYD Dolphin Surf Comfort"; }
        @Override public AutoZustand.Fahrzeug fahrzeugDaten() { return fz; }
        @Override public JSONObject vorlieben() {
            if (!mitVorlieben) return null;
            try {
                return vertrag("auto-zustand.anfrage.json").getJSONObject("vorlieben");
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        }
    }

    /** {@code auto-zustand}: genau die Felder des Beispiels, dazu nur die V-3-Felder, die der Planer annimmt. */
    @Test
    public void autoZustandWieBeispiel() throws Exception {
        JSONObject soll = vertrag("auto-zustand.anfrage.json");
        AutoZustandTest.Netz n = new AutoZustandTest.Netz();
        Env e = new Env();
        e.fz = AutoZustand.Fahrzeug.aus("Dolphin Surf", e.fahrzeug(), Double.NaN, GemeinsamFahrzeugeTest.katalog());
        long t = 1_000_000L;
        e.m = new AutoZustand.Messung(64.5, 182, false, Double.NaN, t).mitPosition(47.0, 13.0, t);
        new AutoZustand(n, e).takt(t);
        assertEquals("auto-zustand", n.ops.get(0));
        JSONObject ist = n.bodies.get(0);
        Set<String> erlaubt = schluessel(soll);
        erlaubt.addAll(Arrays.asList("modell_id", "variante", "akku_kwh", "akku_quelle"));
        assertTrue("fremde Felder: " + schluessel(ist), erlaubt.containsAll(schluessel(ist)));
        assertTrue("Beispielfelder fehlen: " + schluessel(ist), schluessel(ist).containsAll(schluessel(soll)));
        gleicheArt(soll, ist);
        assertEquals("seagull", ist.getString("modell_id"));
        assertEquals("seagull/comfort", ist.getString("variante"));
        assertEquals(43.2, ist.getDouble("akku_kwh"), 1e-9);
        assertEquals("katalog", ist.getString("akku_quelle"));
        assertEquals(schluessel(soll.getJSONObject("position")), schluessel(ist.getJSONObject("position")));
    }

    @Test
    public void abgestelltWieBeispiel() throws Exception {
        JSONObject soll = vertrag("auto-zustand-abgestellt.anfrage.json");
        AutoZustandTest.Netz n = new AutoZustandTest.Netz();
        Env e = new Env();
        e.position = false;
        e.mitVorlieben = false;
        AutoZustand z = new AutoZustand(n, e);
        e.m = new AutoZustand.Messung(61.0, Double.NaN, false, Double.NaN, 1_000L).mitAcc(true);
        z.takt(1_000L);
        e.m = new AutoZustand.Messung(61.0, Double.NaN, false, Double.NaN, 2_000_000L).mitAcc(false);
        z.takt(2_000_000L);
        JSONObject ist = n.bodies.get(n.bodies.size() - 1);
        assertEquals(schluessel(soll), schluessel(ist));
        gleicheArt(soll, ist);
    }

    /** {@code meine-route}: das Auto liest das Beispiel vollständig (Ziel, Stopps, Zeitstempel mit +00:00). */
    @Test
    public void meineRouteWirdGelesen() throws Exception {
        JSONObject plan = vertrag("meine-route.antwort.json").getJSONObject("plan");
        JSONObject o = PlanerRoute.antwort(plan, "", "");
        assertTrue(o.getBoolean("vorhanden"));
        assertEquals(plan.getString("erstellt"), o.getString("id"));
        assertEquals(java.time.Instant.parse("2026-12-08T09:00:00Z").toEpochMilli(), o.getLong("erstellt"));
        assertEquals("Ziel", o.getJSONObject("ziel").getString("name"));
        assertEquals(16.0, o.getJSONObject("ziel").getDouble("lng"), 1e-9);
        JSONArray st = o.getJSONArray("stopps");
        assertEquals(plan.getJSONArray("stopps").length(), st.length());
        assertEquals("Ladepark", st.getJSONObject(0).getString("name"));
        assertEquals(302.7, o.getDouble("km"), 1e-9);
        assertEquals(18.0, o.getDouble("ankunftAkku"), 1e-9);
        assertTrue("status null im Beispiel → offen", o.isNull("status"));
    }

    /**
     * 0.1.43.44 (panoptes-gemeinsam d3dcfa8, PLANER_VERTRAG §5): {@code stopps[].saeule_id} und {@code plan.plan_id}
     * sind immer da (Text oder null), {@code preis} ist EUR brutto je Stopp. Das Auto merkt sie sich beim Annehmen.
     */
    @Test
    public void meineRouteMitSaeuleIdUndPlanId() throws Exception {
        JSONObject plan = vertrag("meine-route.antwort.json").getJSONObject("plan");
        assertTrue(plan.has("plan_id"));
        JSONObject stopp = plan.getJSONArray("stopps").getJSONObject(0);
        assertTrue(stopp.has("saeule_id"));
        assertTrue(stopp.get("preis") instanceof Number);
        JSONObject r = at.greenchili.surfmate.charging.PlanIstZugang.route(plan, 1_000L);
        JSONObject s = r.getJSONArray("stopps").getJSONObject(0);
        assertEquals(stopp.getString("saeule_id"), s.getString("saeule_id"));   // Platzhalter „<saeule-id>“ ist gültige Form
        assertEquals(9.8, s.getDouble("preis"), 1e-9);
        assertEquals(18.4, s.getDouble("kwh"), 1e-9);
        assertEquals(25.0, s.getDouble("dauer_min"), 1e-9);
        assertEquals(24.0, s.getDouble("soc_an"), 1e-9);
        assertEquals(70.0, s.getDouble("soc_ab"), 1e-9);
        // Platzhalter „p_<32 hex>“ ist keine gültige plan_id → null; echte Form wird übernommen
        assertTrue(r.isNull("plan_id"));
        plan.put("plan_id", "p_0123456789abcdef0123456789abcdef");
        assertEquals("p_0123456789abcdef0123456789abcdef",
                at.greenchili.surfmate.charging.PlanIstZugang.route(plan, 1_000L).getString("plan_id"));
        // Anzeige im Auto bleibt wie bisher (neue Felder stören nicht)
        JSONObject o = PlanerRoute.antwort(plan, "", "");
        assertTrue(o.getBoolean("vorhanden"));
        assertEquals(1, o.getJSONArray("stopps").length());
    }

    /** {@code mein-faktor}: Faktor.faktorMeldung hat genau die Felder des Beispiels. */
    @Test
    public void faktorMeldungWieBeispiel() throws Exception {
        JSONObject soll = vertrag("mein-faktor.anfrage.json");
        JSONObject ist = Faktor.faktorMeldung(soll.getString("fahrzeug"), Arrays.asList(1.05, 1.1, 1.07),
                soll.getString("quelle"), soll.getString("auto"));
        assertEquals(schluessel(soll), schluessel(ist));
        gleicheArt(soll, ist);
    }
}
