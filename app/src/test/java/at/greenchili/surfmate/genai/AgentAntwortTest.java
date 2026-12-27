package at.greenchili.surfmate.genai;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.util.Arrays;

/** 0.1.43.60: Folgefragen an den Assistenten (Befund 27.12.: ab der zweiten Frage kam manchmal bloßer Text). */
public class AgentAntwortTest {

    private int aufrufe;

    private JSONObject holen(JSONArray n, String... antworten) throws Exception {
        aufrufe = 0;
        return AgentAntwort.holen(x -> antworten[aufrufe++], n, AgentWerkzeuge.schema(Arrays.asList("klima_an", "klima_aus")));
    }

    private static JSONArray frage() throws Exception {
        return new JSONArray().put(new JSONObject().put("role", "user").put("content", "Wie weit komme ich noch?"));
    }

    @Test
    public void verlaufStehtInDerVerlangtenForm() throws Exception {
        JSONArray n = frage().put(new JSONObject().put("role", "assistant").put("content", "Noch \"205\" Kilometer."));
        for (JSONObject schema : new JSONObject[]{AgentWerkzeuge.schema(Arrays.asList("klima_an")),
                AssistentAmAuto.schema(Arrays.asList("klima_an")), BesitzerKi.schema(Arrays.asList("klima_an")),
                AssistentAmAuto.schemaNurText()}) {
            JSONArray v = AgentAntwort.verlauf(n, schema);
            assertEquals("Wie weit komme ich noch?", v.getJSONObject(0).getString("content"));
            JSONObject a = new JSONObject(v.getJSONObject(1).getString("content"));
            assertEquals("Noch \"205\" Kilometer.", a.getString("antwort"));
            assertEquals("keine", a.optString("aktion", "keine"));
            assertEquals(schema.getJSONArray("required").length(), a.length());
        }
        assertEquals("Noch \"205\" Kilometer.", n.getJSONObject(1).getString("content"));   // Original bleibt
    }

    @Test
    public void beiwerkUmDasJsonStoertNicht() throws Exception {
        JSONObject o = holen(frage(), "Gern:\n```json\n{\"antwort\":\"Ja\",\"aktion\":\"klima_an\",\"stufe\":9}\n```");
        assertEquals("klima_an", o.getString("aktion"));
        assertEquals(1, aufrufe);
    }

    @Test
    public void nurTextFragtEinmalNach() throws Exception {
        JSONObject o = holen(frage(), "Ich schalte ein.", "{\"antwort\":\"Klima an?\",\"aktion\":\"klima_an\",\"stufe\":9}");
        assertEquals("klima_an", o.getString("aktion"));
        assertEquals(2, aufrufe);
    }

    @Test
    public void zweimalNurTextIstAntwortOhneAktion() throws Exception {
        JSONObject o = holen(frage(), "Noch 205 Kilometer.", "Noch 205 Kilometer.");
        assertEquals("Noch 205 Kilometer.", o.getString("antwort"));
        assertFalse(o.has("aktion"));
        assertEquals(2, aufrufe);
    }

    @Test
    public void leeresOderKaputtesBleibtFehler() throws Exception {
        assertThrows(Exception.class, () -> holen(frage(), "", ""));
        assertThrows(Exception.class, () -> holen(frage(), "{\"antwort\":\"abge", "{\"antwort\":\"abge"));
    }
}
