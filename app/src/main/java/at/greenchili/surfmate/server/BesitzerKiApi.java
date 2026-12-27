package at.greenchili.surfmate.server;

import at.greenchili.surfmate.auth.FernVollzugriff;
import at.greenchili.surfmate.byd.routing.FahrzeugAktionen;
import at.greenchili.surfmate.genai.AssistentTexte;
import at.greenchili.surfmate.genai.BesitzerKi;
import at.greenchili.surfmate.sprache.SprachBefehle;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Vertrag {@code agent/2}: KI-Vorschläge für die Geräte des Besitzers. Zwei Arten Gerät:
 * das Haupt-Handy ({@code Kopplungen.istHauptHandy}) und der Browser mit Vollzugriff-Sitzung (scope {@code fernvoll}).
 *
 * <p>Hier wirkt nichts. {@link #pruefe} sitzt in {@code HttpServer} nach allen Anmelde-Prüfungen und vor dem Endpunkt: Trägt
 * eine Anfrage {@code agent_marke}, muss die Marke zu genau diesem Gerät, Pfad und Körper passen (einmal, 2 Minuten) und der
 * Schalter am Auto an sein. Danach gelten alle Prüfungen des Endpunkts wie beim eigenen Knopf, auch Passkey und Signatur.
 */
final class BesitzerKiApi {

    static final String GENAI_PFAD = "/api/genai/agent", GENAI_WERKZEUGE = "/api/genai/agent/werkzeuge";
    static final String MARKE = "agent_marke";
    static final Rueckfrage MARKEN = new Rueckfrage();
    /** Marke → {Regel-ID, Fingerabdruck}; so lang wie {@link #MARKEN} höchstens hält. */
    private static final Map<String, String[]> REGELN = Collections.synchronizedMap(new LinkedHashMap<String, String[]>() {
        @Override protected boolean removeEldestEntry(Map.Entry<String, String[]> e) { return size() > 32; }
    });

    /** Gerät der laufenden Anfrage. */
    static final class Geraet {
        final String id;
        final boolean browser;

        private Geraet(String id, boolean browser) { this.id = id; this.browser = browser; }

        static Geraet handy(String kid) { return kid == null ? null : new Geraet("handy:" + kid, false); }

        static Geraet browser(String sid) { return sid == null ? null : new Geraet("browser:" + sid, true); }

        String kid() { return browser ? null : id.substring(6); }
    }

    /** Rechte, Schalter und Lage (im Test nachgebaut). */
    interface Kern {
        boolean hauptHandy(String kid);
        /** Trägt die Kopplung das Besitzer-Recht (auch bei ausgeschaltetem Vollzugriff)? */
        boolean besitzer(String kid);
        boolean vollzugriff();
        boolean recht(String kid, String recht);
        boolean aktionAn(String funktion);
        boolean imStand();
    }

    static volatile Kern kern = new Kern() {
        @Override public boolean hauptHandy(String kid) { return HandyApiHandler.k().istHauptHandy(kid); }
        @Override public boolean besitzer(String kid) { return HandyApiHandler.k().istBesitzer(kid); }
        @Override public boolean vollzugriff() { return FernVollzugriff.get().schalter(); }
        @Override public boolean recht(String kid, String recht) { return HandyApiHandler.k().hatRecht(kid, recht); }
        @Override public boolean aktionAn(String funktion) { return FahrzeugAktionen.an(funktion); }
        @Override public boolean imStand() { return HandyApiHandler.umgebung.imStand(); }
    };

    private BesitzerKiApi() {}

    /** Gerät aus der Anmeldung dieser Anfrage; null = keins von beiden (Autobildschirm, Login, Web-Sitzung, Cockpit, HA …). */
    static Geraet geraet() {
        if (AuthMiddleware.isFernVollRequest()) return Geraet.browser(AuthMiddleware.requestFernVollSid());
        return AuthMiddleware.isExternRequest() ? Geraet.handy(AuthMiddleware.requestKopplungsId()) : null;
    }

    /** Warum darf die KI für dieses Gerät nichts vorschlagen? null = sie darf. Fehler = nein. */
    static String sperre(Geraet g) {
        try {
            Kern k = kern;
            if (g == null) return "kein_besitzergeraet";
            if (!g.browser && !k.hauptHandy(g.kid())) {
                return k.besitzer(g.kid()) && !k.vollzugriff() ? "vollzugriff_aus" : "kein_besitzergeraet";
            }
            if (!k.vollzugriff()) return "vollzugriff_aus";
            if (!AssistentSchalter.geraete()) return "ki_steuern_aus";
            return AgentApiHandler.kern.agentAn() ? null : "agent_aus";
        } catch (Throwable t) {
            return "kein_besitzergeraet";
        }
    }

    /** Aktionen, die dieses Gerät heute selbst mit einem Knopf darf. */
    static List<String> aktionen(Geraet g) {
        Kern k = kern;
        List<String> l = new ArrayList<>();
        for (String a : g.browser ? BesitzerKi.BROWSER : BesitzerKi.HANDY) {
            String f = "kofferraum".equals(a) && !g.browser || "aufsperren".equals(a) ? FahrzeugAktionen.AUFSPERREN
                    : FahrzeugAktionen.ausHandyAktion(a);
            if (f != null && !k.aktionAn(f)) continue;
            if (!g.browser && !"waechter".equals(a)) {
                String recht = WebSitzungRechte.fuerHandyAktion("entfrosten".equals(a) ? "komfort" : a);
                if (recht == null || !k.recht(g.kid(), recht)) continue;
            }
            l.add(a);
        }
        return l;
    }

    /** Feld {@code steuern} der Werkzeug-Liste. */
    static JSONObject steuern(Geraet g) throws Exception {
        String s = sperre(g);
        return kurz(s).put("aktionen", new JSONArray(s == null ? aktionen(g) : Collections.emptyList()))
                .put("nie", new JSONArray(BesitzerKi.NIE));
    }

    private static JSONObject kurz(String sperre) throws Exception {
        return new JSONObject().put("an", sperre == null).put("grund", sperre == null ? JSONObject.NULL : sperre);
    }

    static JSONObject werkzeugeBrowser() throws Exception {
        AgentApiHandler.Kern k = AgentApiHandler.kern;
        boolean an = k.agentAn();
        String anbieter = an ? k.anbieter() : null;
        return new JSONObject().put("vertrag", BesitzerKi.VERTRAG).put("vertraege", new JSONArray().put(BesitzerKi.VERTRAG))
                .put("agent", new JSONObject().put("an", an).put("anbieter", anbieter == null ? JSONObject.NULL : anbieter))
                .put("steuern", steuern(geraet()));
    }

    /** {@code /api/genai/agent*}: nur Browser mit Vollzugriff-Sitzung. true = beantwortet. */
    static boolean handleGenai(String method, String p, String body, java.io.OutputStream out) throws Exception {
        if (!GENAI_PFAD.equals(p) && !GENAI_WERKZEUGE.equals(p)) return false;
        Geraet g = geraet();
        if (g == null || !g.browser) {
            HttpResponse.sendJson(out, 403, new JSONObject().put("ok", false).put("grund", "kein_besitzergeraet").toString());
            return true;
        }
        if (GENAI_WERKZEUGE.equals(p) ? !"GET".equals(method) : !"POST".equals(method)) {
            HttpResponse.sendJson(out, 405, "{\"ok\":false,\"grund\":\"methode\"}");
            return true;
        }
        if (GENAI_WERKZEUGE.equals(p)) {
            HttpResponse.sendJson(out, werkzeugeBrowser().toString());
            return true;
        }
        JSONObject in;
        try {
            in = new JSONObject(body == null || body.isEmpty() ? "{}" : body);
        } catch (Exception e) {
            in = new JSONObject();
        }
        Object[] r = fragen(g, in, System.currentTimeMillis());
        HttpResponse.sendJson(out, (Integer) r[0], r[1].toString());
        return true;
    }

    /** Frage nach {@code agent/2}; Antwort {@code {status, json}}. */
    static Object[] fragen(Geraet g, JSONObject in, long jetzt) throws Exception {
        long ab = System.nanoTime();
        AgentApiHandler.Kern k = AgentApiHandler.kern;
        if (!k.agentAn()) return ab(409, "agent_aus");
        String text = in.optString("text", "").replaceAll("\\s+", " ").trim();
        if (text.isEmpty() || text.length() > AgentApiHandler.MAX_TEXT) return ab(400, "text");
        String sprache = SprachBefehle.sprache(in.optString("sprache", "de"));
        if (!AgentApiHandler.bremse(g.id, jetzt)) return ab(429, "bremse");
        String[] id = {in.optString("verlauf_id", "")};
        JSONArray nachrichten = AgentApiHandler.nachrichten(g.id, id, text, jetzt);

        String sperre = sperre(g);
        List<String> aktionen = sperre == null ? aktionen(g) : new ArrayList<>();
        String kann = String.valueOf(in.optJSONArray("kann"));
        for (String a : BesitzerKi.NUR_MIT_KANN) if (!kann.contains("\"" + a + "\"")) aktionen.remove(a);
        if (aktionen.contains(AssistentRoute.ROUTE)) aktionen.add(AssistentRoute.REICHT_ES);
        List<String> regeln = aktionen.contains(BesitzerKi.AUTOMATION) ? BesitzerKi.regeln() : new ArrayList<>();
        if (regeln.isEmpty()) aktionen.remove(BesitzerKi.AUTOMATION);
        JSONObject ki;
        try {
            JSONObject kontext = k.kontext();
            if (!regeln.isEmpty()) kontext.put("regeln", BesitzerKi.regelListe(regeln));
            JSONObject schema = BesitzerKi.schema(aktionen);
            ki = at.greenchili.surfmate.genai.AgentAntwort.holen(n -> k.fragen(n, kontext,
                    BesitzerKi.anweisung(aktionen, g.browser), sprache, schema), nachrichten, schema);
        } catch (Exception e) {
            BefehlsLog.ereignis("agent2.frage", "anbieter", null, null);
            return ab(502, "anbieter");
        }
        String antwort = ki.optString("antwort", "").trim(), aktion = ki.optString("aktion", "");
        JSONObject o = new JSONObject().put("vertrag", BesitzerKi.VERTRAG).put("verlauf_id", id[0]).put("steuern", kurz(sperre));
        // Zweite Sperre: nur die Liste dieses Geräts, egal was die KI schreibt.
        JSONObject route = aktionen.contains(aktion) && (AssistentRoute.ROUTE.equals(aktion) || AssistentRoute.REICHT_ES.equals(aktion))
                ? AssistentRoute.antwort(aktion, ki, sprache) : null;
        if (route != null) antwort = route.getString("text");
        BesitzerKi.Befehl b = route != null ? route.has("frage") ? BesitzerKi.route(route.getJSONObject("werte"), route.getString("frage")) : null
                : aktionen.contains(aktion) ? BesitzerKi.befehl(aktion, ki, g.browser, regeln, sprache) : null;
        if (b != null && BesitzerKi.NUR_IM_STAND.contains(aktion) && !kern.imStand()) {
            antwort = AssistentTexte.t(sprache, "grund.nicht_im_stand");
        } else if (b != null) {
            String marke = MARKEN.frage("POST " + b.pfad, ziel(g, b.koerper), route == null ? jetzt : jetzt + AgentApiHandler.seit(ab));
            if (b.regelId != null) REGELN.put(marke, new String[]{b.regelId, BesitzerKi.fingerabdruck(b.regelId)});
            o.put("vorschlag", new JSONObject().put("aktion", aktion).put("frage", b.frage).put("inhalt", new JSONArray(b.inhalt))
                    .put("schutz", b.schutz).put("marke", marke).put("gueltig_s", Rueckfrage.GILT_MS / 1000)
                    .put("ausfuehren", new JSONObject().put("methode", "POST").put("pfad", b.pfad).put("koerper", b.koerper)));
        } else if (antwort.isEmpty()) {
            antwort = AssistentTexte.t(sprache, "antwort.unklar");
        }
        o.put("antwort", antwort);
        AgentApiHandler.merken(id[0], text, antwort, jetzt);
        BefehlsLog.ereignis("agent2.frage", o.has("vorschlag") ? "vorschlag" : "ok", g.kid(), null);
        return new Object[]{200, o};
    }

    private static String ziel(Geraet g, JSONObject koerper) { return g.id + " " + BesitzerKi.kanon(koerper); }

    /**
     * Zentrale Prüfung vor dem Endpunkt. Ohne {@code agent_marke} im Körper: null (nichts zu tun). Mit Marke: null = gültig,
     * sonst die Ablehnung. Die Marke ist danach in jedem Fall verbraucht.
     */
    static JSONObject pruefe(String method, String pathOnly, String body, Geraet g, String sprache, long jetzt) throws Exception {
        if (body == null || !body.contains(MARKE)) return null;
        JSONObject in;
        try {
            in = new JSONObject(body);
        } catch (Exception e) {
            return null;   // kein JSON: den Fehler meldet der Endpunkt
        }
        if (!in.has(MARKE)) return null;
        String marke = String.valueOf(in.opt(MARKE));
        boolean bestaetigt = Boolean.TRUE.equals(in.opt("bestaetigt"));
        for (String f : new String[]{MARKE, "bestaetigt", "signatur", "webauthn"}) in.remove(f);
        String[] regel = REGELN.remove(marke);
        boolean passt = MARKEN.bestaetigt(marke, method + " " + WebSitzungRechte.reinerPfad(pathOnly), g == null ? "" : ziel(g, in), jetzt);
        String grund = sperre(g);
        if (grund != null) {
            if ("vollzugriff_aus".equals(grund)) grund = "kein_besitzergeraet";
            if ("agent_aus".equals(grund)) grund = "ki_steuern_aus";
        } else if (!passt) grund = "marke";
        else if (!bestaetigt) grund = "bestaetigung_fehlt";
        else if (regel != null && (regel[1].isEmpty() || !regel[1].equals(BesitzerKi.fingerabdruck(regel[0])))) grund = "regel_geaendert";
        else if (nurImStand(pathOnly, in) && !kern.imStand()) grund = "nicht_im_stand";
        BefehlsLog.ereignis("agent2.ausfuehren", grund == null ? "ok" : grund, g == null ? null : g.kid(), null);
        if (grund == null) return null;
        BefehlsLog.grund(grund);
        return new JSONObject().put("ok", false).put("success", false).put("grund", grund)
                .put("text", AssistentTexte.t(sprache, "grund." + grund));
    }

    /** Fenster (nicht das Rollo) und Kofferraum. */
    static boolean nurImStand(String pathOnly, JSONObject in) {
        String p = WebSitzungRechte.reinerPfad(pathOnly);
        if ("/api/vehicle/trunk".equals(p)) return true;
        if ("/api/vehicle/window".equals(p)) return in.optInt("area", 0) != 6;
        return "/api/handy/v1/aktion".equals(p) && BesitzerKi.NUR_IM_STAND.contains(in.optString("aktion"));
    }

    private static Object[] ab(int status, String grund) throws Exception {
        return new Object[]{status, new JSONObject().put("ok", false).put("grund", grund)};
    }
}
