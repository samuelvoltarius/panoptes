package at.greenchili.surfmate.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import at.greenchili.surfmate.genai.AgentWerkzeuge;
import at.greenchili.surfmate.sprache.SprachBefehle;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/**
 * Vertrag agent/1 im Kern: Werkzeuge nach Rechten, NIE nie, KI schlägt nur vor (Marke einmal, an Aktion und Kopplung
 * gebunden), Verlauf nie über Kopplungen hinweg, Bremse, Erlaubnisliste.
 */
public class AgentApiHandlerTest {

    private boolean an = true;
    private Set<String> rechte = new HashSet<>(Arrays.asList("klima"));
    private String kiAntwort = "{\"antwort\":\"Soll ich das Klima einschalten?\",\"aktion\":\"klima_an\",\"stufe\":12}";
    private JSONArray letzteNachrichten;
    private String letztesSchema;
    private AgentApiHandler.Kern vorher;

    @Before
    public void auf() {
        vorher = AgentApiHandler.kern;
        AgentApiHandler.vergessen();
        AgentApiHandler.kern = new AgentApiHandler.Kern() {
            @Override public boolean agentAn() { return an; }
            @Override public String anbieter() { return "anthropic"; }
            @Override public boolean istHandy(String kid) { return kid != null && kid.startsWith("h"); }
            @Override public Set<String> rechte(String kid) { return rechte; }
            @Override public JSONObject kontext() { return new JSONObject(); }
            @Override public String fragen(JSONArray n, JSONObject k, String a, String s, JSONObject schema) {
                letzteNachrichten = n;
                letztesSchema = schema.toString();
                return kiAntwort;
            }
        };
    }

    @After
    public void ab() {
        AgentApiHandler.kern = vorher;
        AgentApiHandler.vergessen();
    }

    private static JSONObject j(Object[] r) { return (JSONObject) r[1]; }

    @Test
    public void werkzeugeNachRechten() throws Exception {
        JSONObject w = AgentApiHandler.werkzeuge("h1");
        assertEquals("agent/1", w.getString("vertrag"));
        assertTrue(w.toString().contains("\"klima_an\""));
        rechte = new HashSet<>();
        w = AgentApiHandler.werkzeuge("h1");
        assertFalse(w.getJSONArray("werkzeuge").toString().contains("klima_an"));
        assertTrue(w.getJSONArray("werkzeuge").toString().contains("fahrzeug_stand"));
        assertTrue(w.getJSONArray("nie").toString().contains("ladegrenze"));
        an = false;
        assertEquals(0, AgentApiHandler.werkzeuge("h1").getJSONArray("werkzeuge").length());
        assertNull("nur Handy", AgentApiHandler.werkzeuge("c1"));
    }

    @Test
    public void vorschlagMitMarkeEinmalUndGebunden() throws Exception {
        Object[] r = AgentApiHandler.fragen("h1", new JSONObject().put("text", "mir ist kalt").put("sprache", "de"), 0);
        assertEquals(200, r[0]);
        JSONObject v = j(r).getJSONObject("vorschlag");
        assertEquals("klima_an", v.getString("aktion"));
        assertEquals(12, v.getJSONObject("werte").getInt("stufe"));
        assertEquals("Klima einschalten?", v.getString("frage"));
        String marke = v.getString("marke");
        assertTrue(AgentApiHandler.markeGueltig(marke, "klima_an", "h1", 1));
        assertFalse("nur einmal", AgentApiHandler.markeGueltig(marke, "klima_an", "h1", 2));
        // Falsch benutzt ist die Marke verbraucht (Rueckfrage): erst andere Kopplung, dann auch die richtige nicht mehr
        String m2 = j(AgentApiHandler.fragen("h1", new JSONObject().put("text", "kalt"), 5_000)).getJSONObject("vorschlag").getString("marke");
        assertFalse("andere Kopplung", AgentApiHandler.markeGueltig(m2, "klima_an", "h2", 5_001));
        assertFalse("verbraucht", AgentApiHandler.markeGueltig(m2, "klima_an", "h1", 5_002));
        String m3 = j(AgentApiHandler.fragen("h1", new JSONObject().put("text", "kalt"), 10_000)).getJSONObject("vorschlag").getString("marke");
        assertFalse("andere Aktion", AgentApiHandler.markeGueltig(m3, "aufsperren", "h1", 10_001));
        assertFalse("verbraucht", AgentApiHandler.markeGueltig(m3, "klima_an", "h1", 10_002));
        assertFalse("ohne Marke", AgentApiHandler.markeGueltig("", "klima_an", "h1", 10_003));
        assertTrue(letztesSchema.contains("\"klima_an\""));
        assertFalse(letztesSchema.contains("ladegrenze"));
    }

    @Test
    public void kiKannNieUndFremdesNichtVorschlagen() throws Exception {
        for (String a : new String[] {"route", "reicht_es", "ladegrenze", "aufsperren", "fenster", "klima_aus_und_mehr", "warnblinker"}) {
            AgentApiHandler.vergessen();
            kiAntwort = new JSONObject().put("antwort", "x").put("aktion", a).put("stufe", 9).toString();
            JSONObject o = j(AgentApiHandler.fragen("h1", new JSONObject().put("text", "mach " + a), 0));
            assertFalse(a, o.has("vorschlag"));
        }
        // ohne Recht „klima“ auch kein Klima-Vorschlag
        rechte = new HashSet<>();
        AgentApiHandler.vergessen();
        kiAntwort = "{\"antwort\":\"x\",\"aktion\":\"klima_an\",\"stufe\":9}";
        assertFalse(j(AgentApiHandler.fragen("h1", new JSONObject().put("text", "Klima"), 0)).has("vorschlag"));
    }

    @Test
    public void grenzenUndBremse() throws Exception {
        assertEquals(403, AgentApiHandler.fragen("c1", new JSONObject().put("text", "x"), 0)[0]);
        assertEquals(400, AgentApiHandler.fragen("h1", new JSONObject().put("text", "  "), 0)[0]);
        char[] lang = new char[AgentApiHandler.MAX_TEXT + 1];
        Arrays.fill(lang, 'a');
        assertEquals(400, AgentApiHandler.fragen("h1", new JSONObject().put("text", new String(lang)), 0)[0]);
        assertEquals(200, AgentApiHandler.fragen("h1", new JSONObject().put("text", "a"), 10_000)[0]);
        assertEquals(429, AgentApiHandler.fragen("h1", new JSONObject().put("text", "b"), 10_100)[0]);
        an = false;
        assertEquals(409, AgentApiHandler.fragen("h1", new JSONObject().put("text", "c"), 20_000)[0]);
    }

    @Test
    public void kaputteKiAntwortOhneInhalt() throws Exception {
        kiAntwort = "{kaputt";
        Object[] r = AgentApiHandler.fragen("h1", new JSONObject().put("text", "x"), 0);
        assertEquals(502, r[0]);
        assertEquals("anbieter", j(r).getString("grund"));
    }

    /** 0.1.43.60: Antwortet die KI nur mit Text, ist das die Antwort – ohne Vorschlag fürs Auto. */
    @Test
    public void nurTextIstAntwortOhneAktion() throws Exception {
        kiAntwort = "Rund 180 km.";
        Object[] r = AgentApiHandler.fragen("h1", new JSONObject().put("text", "Wie weit komme ich noch?"), 0);
        assertEquals(200, r[0]);
        assertTrue(j(r).toString(), j(r).toString().contains("Rund 180 km."));
        assertTrue("kein Vorschlag", j(r).isNull("vorschlag"));
    }

    @Test
    public void verlaufNurFuerDieselbeKopplung() throws Exception {
        kiAntwort = "{\"antwort\":\"eins\",\"aktion\":\"keine\",\"stufe\":9}";
        String id = j(AgentApiHandler.fragen("h1", new JSONObject().put("text", "geheime frage"), 0)).getString("verlauf_id");
        AgentApiHandler.fragen("h2", new JSONObject().put("text", "zweite").put("verlauf_id", id), 5_000);
        assertEquals("fremder Verlauf wird nicht gelesen", 1, letzteNachrichten.length());
        AgentApiHandler.fragen("h1", new JSONObject().put("text", "weiter").put("verlauf_id", id), 10_000);
        assertEquals(3, letzteNachrichten.length());
        assertEquals("geheime frage", letzteNachrichten.getJSONObject(0).getString("content"));
    }

    @Test
    public void werkzeugeSindHandyAktionenMitGleichemRecht() {
        for (AgentWerkzeuge.Werkzeug w : AgentWerkzeuge.ALLE) {
            assertFalse(w.name, AgentWerkzeuge.NIE.contains(w.name));
            if (!AgentWerkzeuge.KOMFORT.equals(w.art)) continue;
            assertTrue(w.name + ": Wirkung immer mit Rückfrage", w.rueckfrage);
            assertEquals(w.name + ": Recht wie Handy/Web-Sitzung", WebSitzungRechte.fuerHandyAktion(w.name), w.recht);
            if (!"route".equals(w.name)) assertNotNull(w.name, AgentWerkzeuge.frage(w.name, "de"));   // Route: Frage mit Ortsnamen
        }
        for (String nie : SprachBefehle.NIE_PER_SPRACHE) assertTrue(nie, AgentWerkzeuge.NIE.contains(nie));
    }

    @Test
    public void erlaubnislisteUndMarkenPruefung() throws Exception {
        assertTrue(ExternGuard.HANDY_LESEN.contains(AgentApiHandler.WERKZEUGE_PFAD));
        assertTrue(ExternGuard.HANDY_SCHREIBEN.contains(AgentApiHandler.PFAD));
        assertFalse(ExternGuard.blocks("GET", AgentApiHandler.WERKZEUGE_PFAD, "handy"));
        assertFalse(ExternGuard.blocks("POST", AgentApiHandler.PFAD, "handy"));
        assertTrue("Cockpit nie", ExternGuard.blocks("GET", AgentApiHandler.WERKZEUGE_PFAD, "cockpit"));
        assertTrue("Cockpit nie", ExternGuard.blocks("POST", AgentApiHandler.PFAD, "cockpit"));
        assertTrue("Dienst nie", ExternGuard.blocks("POST", AgentApiHandler.PFAD, "dienst"));
        String h = new String(Files.readAllBytes(Paths.get("src/main/java/at/greenchili/surfmate/server/HandyApiHandler.java")),
                StandardCharsets.UTF_8);
        assertTrue("Marke wird in /aktion geprüft", h.contains("AgentApiHandler.markeGueltig(req.optString(\"marke\")"));
    }
}
