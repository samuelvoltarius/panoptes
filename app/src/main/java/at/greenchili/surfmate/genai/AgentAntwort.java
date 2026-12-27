package at.greenchili.surfmate.genai;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Iterator;

/**
 * 0.1.43.60: Frage an die KI mit fester Antwortform ({@code antwort}, {@code aktion} …) für alle drei Assistenten.
 *
 * <p>Befund 27.12.2026: MiniMax kennt kein {@code output_config}, die Form steht nur in der Anweisung. Standen frühere
 * Antworten als bloßer Text im Verlauf, machte die KI das ab der zweiten Frage nach (3 von 12 Proben) und der Assistent
 * meldete „Anbieter hat nicht geantwortet“. Deshalb stehen frühere Antworten jetzt in derselben Form im Verlauf, Beiwerk
 * um das JSON stört nicht, und bei bloßem Text wird einmal nachgefragt. Kommt wieder nur Text, ist er die Antwort – ohne
 * Aktion. Eine Wirkung am Auto entsteht aus Text also nie.
 */
public final class AgentAntwort {

    private AgentAntwort() {}

    /** Ein Aufruf der KI mit diesen Nachrichten. */
    public interface Frager {
        String frage(JSONArray nachrichten) throws Exception;
    }

    public static JSONObject holen(Frager f, JSONArray nachrichten, JSONObject schema) throws Exception {
        JSONArray n = verlauf(nachrichten, schema);
        JSONObject o = lesen(f.frage(n));
        if (o != null) return o;
        String text = f.frage(n);
        o = lesen(text);
        if (o != null) return o;
        String t = text == null ? "" : text.trim();
        if (t.isEmpty() || t.indexOf('{') >= 0) throw new IllegalStateException("antwortform");
        return new JSONObject().put("antwort", t);
    }

    /** JSON-Objekt mit {@code antwort} aus der KI-Antwort oder null. */
    static JSONObject lesen(String text) {
        JSONObject o = GenAiAutomation.extractObject(text);
        return o != null && o.has("antwort") ? o : null;
    }

    /** Kopie der Nachrichten; frühere Antworten in der Form des Schemas, ohne Aktion. */
    static JSONArray verlauf(JSONArray nachrichten, JSONObject schema) throws Exception {
        JSONArray n = new JSONArray();
        for (int i = 0; i < nachrichten.length(); i++) {
            JSONObject m = nachrichten.getJSONObject(i);
            n.put(!"assistant".equals(m.optString("role")) ? m
                    : new JSONObject().put("role", "assistant").put("content", form(m.optString("content"), schema).toString()));
        }
        return n;
    }

    private static JSONObject form(String antwort, JSONObject schema) throws Exception {
        JSONObject felder = schema.getJSONObject("properties"), o = new JSONObject();
        for (Iterator<String> it = felder.keys(); it.hasNext(); ) {
            String k = it.next();
            JSONObject f = felder.getJSONObject(k);
            JSONArray wahl = f.optJSONArray("enum");
            if ("antwort".equals(k)) o.put(k, antwort);
            else if (wahl != null) o.put(k, wahl.get(0));   // immer „keine“ bzw. „nichts“
            else if ("integer".equals(f.optString("type"))) o.put(k, f.optInt("minimum", 0));
            else o.put(k, "");
        }
        return o;
    }
}
