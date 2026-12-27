package at.greenchili.surfmate.server;

import at.greenchili.surfmate.genai.AssistentTexte;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * 0.1.43.61 (27.12.2026: „navigier mich nach Wien, mit Zwischenstopps“): Orte, die jemand dem Assistenten nennt,
 * auflösen und die Strecke mit dem gelernten Verbrauch des Autos rechnen lassen. Für alle drei Assistenten.
 *
 * <p>Die KI nennt nur Namen. Koordinaten kommen aus der eigenen Ortssuche und gehen nie an die KI. Hier wirkt nichts: Am
 * Handy entsteht ein Vorschlag der bestehenden Aktion {@code route}, ins Navi geht sie erst am Autobildschirm.
 */
final class AssistentRoute {

    private AssistentRoute() {}

    static final String ROUTE = "route", REICHT_ES = "reicht_es", HOME = "HOME";
    static final int MAX_STOPPS = at.greenchili.surfmate.planer.HandyRoute.MAX_ZWISCHEN;
    /** Zusammen mit der KI-Antwort muss alles in die 90 s der Handy-App passen. */
    private static final long ORT_MS = 8_000L, ORTE_ZUSAMMEN_MS = 20_000L, PLAN_MS = 30_000L;

    /** Karte und Planer. */
    interface Karte {
        /** {@code orte}, {@code umkreis}, {@code plan}; null = nicht erreichbar. */
        JSONObject navi(String op, JSONObject anfrage, long hoechstensMs);
        double[] position();
        Integer soc();
        /** Ort mit Eigenschaft „Zuhause“ ({lat, lon}) oder null. */
        double[] zuhause();
        /** ID dieses Orts, damit seine Koordinaten nie ans Handy gehen; oder null. */
        default String zuhauseId() { return null; }
    }

    /** Für die Handy-Assistenten (im Test ersetzbar). */
    static volatile Karte karte = new SprachAgentKern();

    /** Aufgelöste Punkte {@code {lat, lon, name}}, Ziel zuletzt; oder {@link #fehler} als fertiger Satz. */
    static final class Punkte {
        final List<JSONObject> alle = new ArrayList<>();
        String fehler;

        JSONObject ziel() { return alle.get(alle.size() - 1); }

        JSONArray stopps() { return new JSONArray(alle.subList(0, alle.size() - 1)); }

        /** Wie in der Aktion {@code route}: gespeicherter Ort nur als {@code ort_id}, ohne Koordinaten. */
        static JSONObject fuersHandy(JSONObject p) throws Exception {
            return p.has("ort_id") ? new JSONObject().put("ort_id", p.getString("ort_id")).put("name", p.getString("name")) : p;
        }

        String zielName() { return ziel().optString("name"); }

        String stoppNamen() {
            List<String> n = new ArrayList<>();
            for (JSONObject p : alle.subList(0, alle.size() - 1)) n.add(p.optString("name"));
            return String.join(", ", n);
        }
    }

    /** {@code zwischenstopps}: Namen mit Strichpunkt getrennt, in Fahrtrichtung. */
    static Punkte aufloesen(Karte k, String ziel, String zwischenstopps, String sprache) throws Exception {
        Punkte p = new Punkte();
        List<String> namen = new ArrayList<>();
        for (String s : String.valueOf(zwischenstopps).split(";")) if (!sauber(s).isEmpty()) namen.add(sauber(s));
        if (namen.size() > MAX_STOPPS) return mitFehler(p, AssistentTexte.t(sprache, "antwort.zu_viele_stopps", MAX_STOPPS));
        if (sauber(ziel).isEmpty()) return mitFehler(p, AssistentTexte.t(sprache, "antwort.ort_fehlt"));
        namen.add(sauber(ziel));
        long ab = System.nanoTime();
        for (String n : namen) {
            if (HOME.equals(n)) {
                double[] h = k.zuhause();
                if (h == null) return mitFehler(p, AssistentTexte.t(sprache, "antwort.kein_zuhause"));
                p.alle.add(punkt(h[0], h[1], AssistentTexte.t(sprache, "teil.zuhause")).put("zuhause", true).put("ort_id", k.zuhauseId()));
                continue;
            }
            if ((System.nanoTime() - ab) / 1_000_000L > ORTE_ZUSAMMEN_MS) return mitFehler(p, AssistentTexte.t(sprache, "grund.netz"));
            JSONObject r = k.navi("orte", new JSONObject().put("q", n).put("limit", 1), ORT_MS);
            JSONArray l = r == null ? null : r.optJSONArray("orte");
            if (l == null) return mitFehler(p, AssistentTexte.t(sprache, "grund.netz"));
            JSONObject t = l.optJSONObject(0);
            if (t == null || Double.isNaN(t.optDouble("lat")) || Double.isNaN(t.optDouble("lon"))) {
                return mitFehler(p, AssistentTexte.t(sprache, "antwort.ort_unbekannt", n));
            }
            String kurz = sauber(t.optString("kurz", ""));
            p.alle.add(punkt(t.getDouble("lat"), t.getDouble("lon"), kurz.isEmpty() ? n : kurz));
        }
        return p;
    }

    /** Strecke ab der Position des Autos rechnen; null = gerade keine Antwort. */
    static JSONObject plan(Karte k, Punkte p, double[] pos, int soc) throws Exception {
        JSONObject b = new JSONObject().put("start", new JSONArray().put(pos[0]).put(pos[1]))
                .put("ziel", new JSONArray().put(p.ziel().getDouble("lat")).put(p.ziel().getDouble("lon")))
                .put("soc_start", soc).put("ausgabe", "kompakt").put("geometrie", "kurz");
        if (p.alle.size() > 1) {
            JSONArray via = new JSONArray();
            for (JSONObject s : p.alle.subList(0, p.alle.size() - 1)) via.put(punkt(s.getDouble("lat"), s.getDouble("lon"), s.getString("name")));
            b.put("via", via);
        }
        return k.navi("plan", b, PLAN_MS);
    }

    /**
     * Antwort der Handy-Assistenten auf {@link #ROUTE} und {@link #REICHT_ES}: {@code {text, frage?, werte?}}. Mit
     * {@code frage} gibt es einen Vorschlag, {@code werte} sind die Felder der Handy-Aktion {@code route}.
     */
    static JSONObject antwort(String aktion, JSONObject ki, String sprache) throws Exception {
        Karte k = karte;
        Punkte p = aufloesen(k, ki.optString("ort", ""), ki.optString("zwischenstopps", ""), sprache);
        if (p.fehler != null) return new JSONObject().put("text", p.fehler);
        for (JSONObject x : p.alle) {   // „Zuhause“ ohne ID: lieber nichts als Koordinaten ans Handy
            if (x.has("zuhause") && !x.has("ort_id")) {
                return new JSONObject().put("text", AssistentTexte.t(sprache, "antwort.kein_zuhause"));
            }
        }
        double[] pos = k.position();
        if (pos == null) return new JSONObject().put("text", AssistentTexte.t(sprache, "antwort.keine_position"));
        Integer soc = k.soc();
        JSONObject plan = soc == null ? null : plan(k, p, pos, soc);
        boolean gerechnet = plan != null && plan.has("fahrbar");
        if (REICHT_ES.equals(aktion) || gerechnet && !plan.optBoolean("fahrbar")) {
            return new JSONObject().put("text", soc == null ? AssistentTexte.t(sprache, "grund.daten_alt")
                    : SprachAgentApiHandler.reichtEs(plan, p.zielName(), sprache));
        }
        String frage = p.alle.size() > 1 ? AssistentTexte.t(sprache, "frage.route_ueber", p.zielName(), p.stoppNamen())
                : AssistentTexte.t(sprache, "frage.route", p.zielName());
        if (gerechnet) frage += " " + eckdaten(plan, sprache);
        JSONObject werte = new JSONObject().put("ziel", Punkte.fuersHandy(p.ziel()));
        if (p.alle.size() > 1) {
            JSONArray z = new JSONArray();
            for (JSONObject s : p.alle.subList(0, p.alle.size() - 1)) z.put(Punkte.fuersHandy(s));
            werte.put("zwischenziele", z);
        }
        return new JSONObject().put("text", AssistentTexte.t(sprache, gerechnet ? "antwort.route_am_auto" : "antwort.route_ohne_rechnung"))
                .put("frage", frage).put("werte", werte);
    }

    private static String eckdaten(JSONObject plan, String sprache) {
        String km = String.valueOf(Math.round(plan.optDouble("km", 0)));
        String laden = String.valueOf(SprachAgentApiHandler.ladestopps(plan));
        double an = SprachAgentApiHandler.ankunft(plan);
        return Double.isNaN(an) ? AssistentTexte.t(sprache, "antwort.route_daten_ohne_akku", km, laden)
                : AssistentTexte.t(sprache, "antwort.route_daten", km, laden, String.valueOf(Math.round(an)));
    }

    private static JSONObject punkt(double lat, double lon, String name) throws Exception {
        return new JSONObject().put("lat", lat).put("lon", lon).put("name", name.length() > 80 ? name.substring(0, 80) : name);
    }

    private static String sauber(String s) {
        String t = s == null ? "" : s.replaceAll("[\\p{Cntrl}\\s]+", " ").trim();
        return t.length() > 120 ? t.substring(0, 120) : t;
    }

    private static Punkte mitFehler(Punkte p, String satz) {
        p.fehler = satz;
        return p;
    }
}
