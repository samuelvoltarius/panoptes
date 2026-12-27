package at.greenchili.surfmate.server;

import at.greenchili.surfmate.genai.AgentAntwort;
import at.greenchili.surfmate.genai.AgentWerkzeuge;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Vertrag {@code agent/1} (06.12.2026): Der Assistent denkt im Auto, der KI-Schlüssel liegt nur hier
 * ({@code GenAiConfig}). Handy-App und Web-App schicken nur Text.
 *
 * <ul>
 *   <li>{@code GET /api/handy/v1/agent/werkzeuge}: Werkzeuge dieser Kopplung (nach Rechten gefiltert, NIE fehlt).</li>
 *   <li>{@code POST /api/handy/v1/agent {text, sprache, verlauf_id?}}: Antwort plus höchstens ein Vorschlag mit
 *       Einmal-Marke. Wirkung gibt es hier nie; erst {@code /api/handy/v1/aktion} mit {@code marke} nach „Ja“.</li>
 * </ul>
 * Nur Kopplungen der Art {@code handy} (ExternGuard-Erlaubnisliste), Ratenbremse je Kopplung, Verlauf nur im Speicher
 * (höchstens {@value #MAX_RUNDEN} Runden, {@value #VERLAUF_MS} ms, an die Kopplung gebunden). Befehls-Log nur Kennwort.
 */
public final class AgentApiHandler {

    static final String WERKZEUGE_PFAD = "/api/handy/v1/agent/werkzeuge";
    static final String PFAD = "/api/handy/v1/agent";
    static final int MAX_TEXT = 1000;
    static final int MAX_RUNDEN = 10;
    static final long VERLAUF_MS = 15 * 60_000L;
    static final int MAX_JE_STUNDE = 60;
    static final long MIN_ABSTAND_MS = 1500L;

    /** Einmal-Marken für Vorschläge (2 min, an Aktion und Kopplung gebunden). */
    static final Rueckfrage MARKEN = new Rueckfrage();

    /** KI, Kontext und Kopplungen (im Test nachgebaut). */
    interface Kern {
        boolean agentAn();
        String anbieter();
        boolean istHandy(String kid);
        Set<String> rechte(String kid);
        JSONObject kontext();
        /** Antwort der KI als JSON-Text nach {@code schema}. */
        String fragen(JSONArray nachrichten, JSONObject kontext, String anweisung, String sprache, JSONObject schema) throws Exception;
    }

    static volatile Kern kern = new Echt();
    private static final Map<String, Verlauf> VERLAEUFE = new HashMap<>();
    private static final Map<String, Deque<Long>> BREMSEN = new HashMap<>();

    private static final class Verlauf {
        final String kid;
        final JSONArray nachrichten = new JSONArray();
        long zeit;

        Verlauf(String kid, long zeit) { this.kid = kid; this.zeit = zeit; }
    }

    private AgentApiHandler() {}

    /** GET Werkzeuge; {@code null} = kein Handy (Aufrufer antwortet 403). */
    static JSONObject werkzeuge(String kid) throws Exception {
        Kern k = kern;
        if (kid == null || !k.istHandy(kid)) return null;
        // agent/2 (26.12.2026): alte Felder unverändert, dazu „vertraege“ und „steuern“ (nur Haupt-Handy an)
        return AgentWerkzeuge.liste(k.rechte(kid), k.agentAn(), k.agentAn() ? k.anbieter() : null)
                .put("vertraege", new JSONArray().put(AgentWerkzeuge.VERTRAG).put(at.greenchili.surfmate.genai.BesitzerKi.VERTRAG))
                .put("steuern", BesitzerKiApi.steuern(BesitzerKiApi.Geraet.handy(kid)));
    }

    /** POST Frage; Antwort {@code {status, json}}. */
    static Object[] fragen(String kid, JSONObject in, long jetzt) throws Exception {
        long ab = System.nanoTime();
        Kern k = kern;
        if (kid == null || !k.istHandy(kid)) return new Object[]{403, fehler("nur_handy")};
        if (at.greenchili.surfmate.genai.BesitzerKi.VERTRAG.equals(in.optString("vertrag"))) {
            return BesitzerKiApi.fragen(BesitzerKiApi.Geraet.handy(kid), in, jetzt);
        }
        if (!k.agentAn()) return new Object[]{409, fehler("agent_aus")};
        String text = in.optString("text", "").replaceAll("\\s+", " ").trim();
        if (text.isEmpty() || text.length() > MAX_TEXT) return new Object[]{400, fehler("text")};
        String sprache = at.greenchili.surfmate.sprache.SprachBefehle.sprache(in.optString("sprache", "de"));
        if (!bremse(kid, jetzt)) return new Object[]{429, fehler("bremse")};

        Verlauf v = verlauf(kid, in.optString("verlauf_id", ""), jetzt);
        String id = v == null ? UUID.randomUUID().toString() : in.optString("verlauf_id");
        if (v == null) {
            v = new Verlauf(kid, jetzt);
            synchronized (VERLAEUFE) { VERLAEUFE.put(id, v); }
        }
        Set<String> rechte = k.rechte(kid);
        List<String> aktionen = AgentWerkzeuge.aktionen(rechte);
        JSONArray nachrichten = new JSONArray();
        int start = Math.max(0, v.nachrichten.length() - 2 * (MAX_RUNDEN - 1));
        for (int i = start; i < v.nachrichten.length(); i++) nachrichten.put(v.nachrichten.get(i));
        nachrichten.put(new JSONObject().put("role", "user").put("content", text));

        JSONObject ki;
        try {
            JSONObject kontext = k.kontext(), schema = AgentWerkzeuge.schema(aktionen);
            ki = AgentAntwort.holen(n -> k.fragen(n, kontext, AgentWerkzeuge.anweisung(aktionen), sprache, schema),
                    nachrichten, schema);
        } catch (Exception e) {
            BefehlsLog.ereignis("agent.frage", "anbieter", null, null);
            return new Object[]{502, fehler("anbieter")};
        }
        String antwort = ki.optString("antwort", "").trim();
        String aktion = ki.optString("aktion", "keine");
        JSONObject o = new JSONObject().put("vertrag", AgentWerkzeuge.VERTRAG).put("verlauf_id", id).put("antwort", antwort);
        // Zweite Sperre: nur Aktionen dieser Kopplung, nie NIE – egal, was die KI schreibt.
        boolean route = AssistentRoute.ROUTE.equals(aktion) || AssistentRoute.REICHT_ES.equals(aktion);
        if (aktionen.contains(aktion) && route) {
            JSONObject r = AssistentRoute.antwort(aktion, ki, sprache);
            antwort = r.getString("text");
            o.put("antwort", antwort);
            if (r.has("frage")) {
                o.put("vorschlag", new JSONObject().put("aktion", aktion).put("werte", r.getJSONObject("werte"))
                        .put("marke", MARKEN.frage(aktion, ziel(kid), jetzt + seit(ab))).put("gueltig_s", 120).put("frage", r.getString("frage")));
            }
        } else if (aktionen.contains(aktion) && !AgentWerkzeuge.NIE.contains(aktion)) {
            String marke = MARKEN.frage(aktion, ziel(kid), jetzt);
            o.put("vorschlag", new JSONObject().put("aktion", aktion).put("werte", AgentWerkzeuge.werte(aktion, ki))
                    .put("marke", marke).put("gueltig_s", 120).put("frage", AgentWerkzeuge.frage(aktion, sprache)));
        }
        synchronized (VERLAEUFE) {
            v.nachrichten.put(new JSONObject().put("role", "user").put("content", text));
            v.nachrichten.put(new JSONObject().put("role", "assistant").put("content", antwort.isEmpty() ? "…" : antwort));
            v.zeit = jetzt;
        }
        BefehlsLog.ereignis("agent.frage", o.has("vorschlag") ? "vorschlag" : "ok", null, null);
        return new Object[]{200, o};
    }

    /**
     * Für {@code /api/handy/v1/aktion}: Ist die mitgeschickte Marke gültig (einmal, 2 min, gleiche Aktion und Kopplung)?
     * Wird dabei verbraucht.
     */
    static boolean markeGueltig(String marke, String aktion, String kid, long jetzt) {
        return marke != null && !marke.isEmpty() && aktion != null && kid != null
                && MARKEN.bestaetigt(marke, aktion, ziel(kid), jetzt);
    }

    /** Millisekunden seit {@code ab}: Die Frist fürs „Ja“ beginnt erst nach dem Rechnen der Route. */
    static long seit(long ab) { return (System.nanoTime() - ab) / 1_000_000L; }

    private static String ziel(String kid) { return "agent:" + kid; }

    private static Verlauf verlauf(String kid, String id, long jetzt) {
        synchronized (VERLAEUFE) {
            for (Iterator<Map.Entry<String, Verlauf>> it = VERLAEUFE.entrySet().iterator(); it.hasNext(); ) {
                if (jetzt - it.next().getValue().zeit > VERLAUF_MS) it.remove();
            }
            Verlauf v = id.isEmpty() ? null : VERLAEUFE.get(id);
            // fremde Kopplung: nie fremden Verlauf lesen, dann neu anfangen
            return v != null && v.kid.equals(kid) && v.nachrichten.length() < 2 * MAX_RUNDEN ? v : null;
        }
    }

    /** Für {@code agent/2}: Verlauf dieses Geräts samt neuer Frage; {@code id[0]} ist danach die gültige Verlaufs-ID. */
    static JSONArray nachrichten(String geraet, String[] id, String text, long jetzt) throws Exception {
        Verlauf v = verlauf(geraet, id[0], jetzt);
        if (v == null) {
            v = new Verlauf(geraet, jetzt);
            id[0] = UUID.randomUUID().toString();
            synchronized (VERLAEUFE) { VERLAEUFE.put(id[0], v); }
        }
        JSONArray n = new JSONArray();
        synchronized (VERLAEUFE) {
            for (int i = Math.max(0, v.nachrichten.length() - 2 * (MAX_RUNDEN - 1)); i < v.nachrichten.length(); i++) n.put(v.nachrichten.get(i));
        }
        return n.put(new JSONObject().put("role", "user").put("content", text));
    }

    /** Für {@code agent/2}: Frage und Antwort in den Verlauf. */
    static void merken(String id, String text, String antwort, long jetzt) throws Exception {
        synchronized (VERLAEUFE) {
            Verlauf v = VERLAEUFE.get(id);
            if (v == null) return;
            v.nachrichten.put(new JSONObject().put("role", "user").put("content", text));
            v.nachrichten.put(new JSONObject().put("role", "assistant").put("content", antwort.isEmpty() ? "…" : antwort));
            v.zeit = jetzt;
        }
    }

    static boolean bremse(String kid, long jetzt) {
        synchronized (BREMSEN) {
            Deque<Long> z = BREMSEN.computeIfAbsent(kid, x -> new ArrayDeque<>());
            while (!z.isEmpty() && jetzt - z.peekFirst() > 3_600_000L) z.pollFirst();
            if (!z.isEmpty() && jetzt - z.peekLast() < MIN_ABSTAND_MS) return false;
            if (z.size() >= MAX_JE_STUNDE) return false;
            z.addLast(jetzt);
            return true;
        }
    }

    /** Nur für Tests. */
    static void vergessen() {
        synchronized (VERLAEUFE) { VERLAEUFE.clear(); }
        synchronized (BREMSEN) { BREMSEN.clear(); }
    }

    private static JSONObject fehler(String grund) throws Exception {
        return new JSONObject().put("ok", false).put("grund", grund);
    }

    private static final class Echt implements Kern {
        @Override
        public boolean agentAn() {
            try {
                at.greenchili.surfmate.genai.GenAiConfig c = at.greenchili.surfmate.genai.GenAiConfig.fromUnifiedConfig();
                return c.enabled && c.isConfigured() && at.greenchili.surfmate.daemon.CameraDaemon.getGenAiRuntime() != null;
            } catch (Throwable t) {
                return false;
            }
        }

        @Override
        public String anbieter() {
            try {
                return at.greenchili.surfmate.genai.GenAiConfig.fromUnifiedConfig().provider;
            } catch (Throwable t) {
                return null;
            }
        }

        @Override
        public boolean istHandy(String kid) { return HandyApiHandler.k().istHandy(kid); }

        @Override
        public Set<String> rechte(String kid) {
            List<String> r = HandyApiHandler.k().rechte(kid);
            return r == null ? new HashSet<>() : new HashSet<>(r);
        }

        @Override
        public JSONObject kontext() {
            try {
                return at.greenchili.surfmate.genai.GenAiContext.realtimeToolResult(
                        new JSONObject().put("mode", at.greenchili.surfmate.genai.GenAiContext.CURRENT_VEHICLE));
            } catch (Throwable t) {
                return new JSONObject();
            }
        }

        @Override
        public String fragen(JSONArray nachrichten, JSONObject kontext, String anweisung, String sprache, JSONObject schema)
                throws Exception {
            at.greenchili.surfmate.genai.GenAiRuntime r = at.greenchili.surfmate.daemon.CameraDaemon.getGenAiRuntime();
            if (r == null) throw new IllegalStateException("runtime");
            JSONObject a = r.completeStructured(nachrichten, kontext,
                    at.greenchili.surfmate.genai.GenAiContext.withResponseLanguage(anweisung, sprache),
                    "panoptes_agent", schema);
            return a.optString("text", "{}");
        }
    }
}
