package at.greenchili.surfmate.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** „Navigier mich nach …“ am Handy: Orte auflösen, rechnen lassen, vorschlagen. Ohne Textkatalog = Schlüssel. */
public class AssistentRouteTest {

    private static JSONObject plan;
    private static double[] position;
    private final List<String> hinaus = new ArrayList<>();
    private AssistentRoute.Karte vorher;
    private AgentApiHandler.Kern kern;
    private Set<String> rechte = new HashSet<>();
    private String ki;

    static AssistentRoute.Karte karte(List<String> hinaus) throws Exception {
        plan = new JSONObject().put("fahrbar", true).put("km", 310.4).put("akku", new JSONObject().put("soc_ankunft", 15.2))
                .put("etappen", new JSONArray().put(new JSONObject().put("art", "laden"))
                        .put(new JSONObject().put("art", "zwischenziel").put("laden", JSONObject.NULL)).put(new JSONObject().put("art", "laden")));
        position = new double[]{48.1, 9.1};
        return new AssistentRoute.Karte() {
            @Override public JSONObject navi(String op, JSONObject a, long ms) {
                hinaus.add(op + " " + a);
                try {
                    if ("plan".equals(op)) return plan;
                    if ("Nirgendwo".equals(a.optString("q"))) return new JSONObject().put("orte", new JSONArray());
                    return new JSONObject().put("orte", new JSONArray().put(new JSONObject().put("kurz", a.optString("q"))
                            .put("lat", 48.25).put("lon", 16.0)));
                } catch (Exception e) { return null; }
            }
            @Override public double[] position() { return position; }
            @Override public Integer soc() { return 80; }
            @Override public double[] zuhause() { return new double[]{48.7, 9.7}; }
            @Override public String zuhauseId() { return "o_heim"; }
        };
    }

    @Before
    public void auf() throws Exception {
        vorher = AssistentRoute.karte;
        kern = AgentApiHandler.kern;
        AssistentRoute.karte = karte(hinaus);
        rechte.add("route");
        AgentApiHandler.vergessen();
        AgentApiHandler.kern = new AgentApiHandler.Kern() {
            @Override public boolean agentAn() { return true; }
            @Override public String anbieter() { return "minimax"; }
            @Override public boolean istHandy(String kid) { return true; }
            @Override public Set<String> rechte(String kid) { return rechte; }
            @Override public JSONObject kontext() { return new JSONObject(); }
            @Override public String fragen(JSONArray n, JSONObject k, String a, String s, JSONObject schema) { return ki; }
        };
    }

    @After
    public void ab() {
        AssistentRoute.karte = vorher;
        AgentApiHandler.kern = kern;
        AgentApiHandler.vergessen();
    }

    private JSONObject frage(String aktion, String ort, String stopps) throws Exception {
        AgentApiHandler.vergessen();
        ki = new JSONObject().put("antwort", "Mach ich, 5 km").put("aktion", aktion).put("stufe", 9).put("ort", ort)
                .put("zwischenstopps", stopps).toString();
        return (JSONObject) AgentApiHandler.fragen("h1", new JSONObject().put("text", "los").put("sprache", "de"), 1_000L)[1];
    }

    @Test
    public void zielMitZwischenstoppsUndRechnung() throws Exception {
        JSONObject v = frage("route", "Wien", "Linz; HOME").getJSONObject("vorschlag"), w = v.getJSONObject("werte");
        assertEquals("route", v.getString("aktion"));
        assertEquals("Wien", w.getJSONObject("ziel").getString("name"));
        assertEquals("Linz", w.getJSONArray("zwischenziele").getJSONObject(0).getString("name"));
        JSONObject heim = w.getJSONArray("zwischenziele").getJSONObject(1);
        assertEquals("o_heim", heim.getString("ort_id"));
        assertFalse("Koordinaten von Zuhause bleiben im Auto", heim.has("lat") || heim.has("lon"));
        String p = hinaus.get(hinaus.size() - 1);
        assertTrue(p, p.startsWith("plan ") && p.contains("\"soc_start\":80") && p.contains("\"via\"") && !p.contains("ort_id"));
        assertTrue(v.getString("frage"), v.getString("frage").contains("frage.route_ueber") && v.getString("frage").contains("antwort.route_daten"));
        assertTrue(AgentApiHandler.markeGueltig(v.getString("marke"), "route", "h1", 60_000L));
    }

    /** Ohne Ort, Standort oder fahrbare Strecke gibt es keinen Vorschlag; was die KI selbst schätzt, zählt nie. */
    @Test
    public void ohneGrundlageKeinVorschlag() throws Exception {
        assertEquals("ort_unbekannt", ende(frage("route", "Nirgendwo", "")));
        assertEquals("ort_fehlt", ende(frage("route", " ", "")));
        assertEquals("zu_viele_stopps", ende(frage("route", "Wien", "a;b;c;d;e;f")));
        plan.put("fahrbar", false);
        assertEquals("reicht_nicht", ende(frage("route", "Wien", "")));
        position = null;
        assertEquals("keine_position", ende(frage("route", "Wien", "")));
        rechte.clear();
        assertFalse("ohne Recht", frage("route", "Wien", "").has("vorschlag"));
    }

    private static String ende(JSONObject o) throws Exception {
        assertFalse(o.has("vorschlag"));
        return o.getString("antwort").replaceAll(".*antwort\\.", "");
    }

    /** Antwortet der Planer nicht, geht die Route trotzdem, aber ohne Zahlen. */
    @Test
    public void ohneRechnungEhrlich() throws Exception {
        plan = null;
        JSONObject o = frage("route", "Wien", "");
        assertFalse(o.getJSONObject("vorschlag").getString("frage").contains("route_daten"));
        assertEquals("assistent.antwort.route_ohne_rechnung", o.getString("antwort"));
    }

    @Test
    public void reichtEsIstNurAuskunft() throws Exception {
        assertEquals("reicht_mit_laden", ende(frage("reicht_es", "Wien", "")));
    }

    @Test
    public void texteInAllenSprachen() throws Exception {
        for (String sp : new String[]{"de", "en", "fr", "it", "nl", "es", "pt", "tr", "pl", "hu"}) {
            JSONObject a = new JSONObject(new String(java.nio.file.Files.readAllBytes(java.nio.file.Paths.get("src/main/assets/server-i18n/" + sp + ".json")),
                    java.nio.charset.StandardCharsets.UTF_8)).getJSONObject("assistent");
            assertTrue(sp, a.getJSONObject("frage").getString("route").contains("{0}"));
            assertTrue(sp, a.getJSONObject("frage").getString("route_ueber").contains("{1}"));
            assertTrue(sp, a.getJSONObject("antwort").getString("route_daten").contains("{2}"));
            for (String k : new String[]{"route_daten_ohne_akku", "route_am_auto", "route_ohne_rechnung", "zu_viele_stopps", "navi_ueber"}) {
                assertFalse(sp + k, a.getJSONObject("antwort").getString(k).isEmpty());
            }
        }
    }
}
