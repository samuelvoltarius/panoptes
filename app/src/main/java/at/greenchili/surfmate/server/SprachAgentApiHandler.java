package at.greenchili.surfmate.server;

import at.greenchili.surfmate.genai.AgentAntwort;
import at.greenchili.surfmate.genai.AssistentAmAuto;
import at.greenchili.surfmate.genai.AssistentTexte;
import at.greenchili.surfmate.genai.GenAiContext;
import at.greenchili.surfmate.sprache.SprachBefehle;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.List;
import java.util.UUID;

/**
 * Freies Sprechen am Autobildschirm. Hängt hinter der Tür von {@link SprachApiHandler}: nur die Panoptes-App direkt am Auto
 * (App-UID über Loopback), sonst 403.
 *
 * <ul>
 *   <li>{@code GET/POST /api/sprache/v1/assistent}: Stand und Schalter ({@link AssistentSchalter}), nie ein Schlüssel.</li>
 *   <li>{@code POST /api/sprache/v1/agent {text, sprache, verlauf_id?}}: Antwort und höchstens ein Vorschlag mit
 *       Einmal-Marke. Hier wirkt nichts am Fahrzeug (nur die Medientaste wie bei den festen Sprachbefehlen).</li>
 *   <li>{@code POST /api/sprache/v1/agent/aktion {marke, aktion, ziel, getippt}}: ausführen nach „Ja“. Fenster und
 *       Kofferraum nur mit {@code getippt:true} und eigenem Schalter; die Lage des Autos wird hier noch einmal geprüft.</li>
 * </ul>
 * Orte, Entfernungen und Ladesäulen beantwortet Panoptes selbst; davon geht nichts an die KI, auch nicht im Verlauf.
 */
final class SprachAgentApiHandler {

    static final String STAND_PFAD = "/api/sprache/v1/assistent";
    static final String AGENT_PFAD = "/api/sprache/v1/agent";
    static final String AKTION_PFAD = "/api/sprache/v1/agent/aktion";

    static final int MAX_TEXT = 500;
    static final int MAX_RUNDEN = 6;
    static final long VERLAUF_MS = 5 * 60_000L;
    static final int KURZ = 220, LANG = 450;
    static final Rueckfrage MARKEN = new Rueckfrage();
    private static final SprachCloudApiHandler.Bremse BREMSE = new SprachCloudApiHandler.Bremse();

    /** Lage des Autos: Gang nur frisch, Tempo nur gemessen; sonst null. */
    static final class Lage {
        final String gang;
        final Double tempo;
        final boolean fahrschutzFrei;

        Lage(String gang, Double tempo, boolean fahrschutzFrei) {
            this.gang = gang;
            this.tempo = tempo;
            this.fahrschutzFrei = fahrschutzFrei;
        }

        boolean frisch() { return gang != null && tempo != null; }

        /** Kofferraum: Gang P, Tempo 0 und die Fahrsperre des Routers sagt ebenfalls „steht“. */
        boolean steht() {
            return frisch() && "P".equals(gang) && tempo <= LauncherFensterBefehl.STAND_KMH && fahrschutzFrei;
        }

        boolean faehrt() { return tempo != null && tempo > LauncherFensterBefehl.STAND_KMH; }
    }

    /** KI, Auto und Karte (im Test nachgebaut). */
    interface Kern {
        boolean agentAn();
        /** {@code anbieter|host} der eingestellten Text-KI oder null. */
        String kiZiel();
        boolean vollzugriff();
        boolean[] cloudBereit();
        boolean stufenModell();
        JSONObject kontext(String modus);
        String fragen(JSONArray nachrichten, JSONObject kontext, String anweisung, String sprache, String name, JSONObject schema)
                throws Exception;
        Lage lage();
        Object[] klima(String aktion, long jetzt) throws Exception;
        Object[] komfort(String aktion, String ziel, long jetzt) throws Exception;
        Object[] fenster(String fenster, String ziel, long jetzt) throws Exception;
        Object[] kofferraum(boolean auf, long jetzt) throws Exception;
        boolean medientaste(String taste);
        /** Karte und Planer ({@code orte}, {@code umkreis}, {@code plan}); null = nicht erreichbar. */
        JSONObject navi(String op, JSONObject anfrage, long hoechstensMs);
        double[] position();
        Integer soc();
        /** Ort mit Eigenschaft „Zuhause“ ({lat, lon}) oder null; verlässt den Kern nur Richtung Karte in der App. */
        double[] zuhause();
    }

    static volatile Kern kern = new SprachAgentKern();

    private static String verlaufId = "";
    private static JSONArray verlauf = new JSONArray();
    private static long verlaufZeit;

    private SprachAgentApiHandler() {}

    static boolean istPfad(String p) { return STAND_PFAD.equals(p) || AGENT_PFAD.equals(p) || AKTION_PFAD.equals(p); }

    static boolean methodeErlaubt(String p, String m) { return "POST".equals(m) || STAND_PFAD.equals(p) && "GET".equals(m); }

    /** Antwort {@code {status, json}}; die Aufrufer-Prüfung macht {@link SprachApiHandler#handle}. */
    static Object[] ausfuehren(String p, String method, String body, long jetzt) throws Exception {
        JSONObject in;
        try {
            in = new JSONObject(body == null || body.isEmpty() ? "{}" : body);
        } catch (Exception e) {
            in = new JSONObject();
        }
        if (STAND_PFAD.equals(p)) return "GET".equals(method) ? new Object[]{200, stand()} : schalten(in);
        return AGENT_PFAD.equals(p) ? fragen(in, jetzt) : aktion(in, jetzt);
    }

    // ---- Stand und Schalter

    /** Warum geht freies Sprechen gerade nicht? null = es geht. */
    static String hindernis() {
        Kern k = kern;
        if (!AssistentSchalter.sprachbefehle()) return "schalter_aus";
        if (!AssistentSchalter.roh()) return "assistent_aus";
        if (!k.agentAn()) return "agent_aus";
        return AssistentSchalter.freigegeben(k.kiZiel()) ? null : "freigabe_fehlt";
    }

    static JSONObject stand() throws Exception {
        Kern k = kern;
        String ziel = k.kiZiel();
        boolean[] c = k.cloudBereit();
        String h = hindernis();
        return new JSONObject().put("ok", true).put("befehle", AssistentSchalter.sprachbefehle())
                .put("an", AssistentSchalter.roh()).put("bereit", h == null).put("grund", h == null ? "" : h)
                .put("agentAn", k.agentAn()).put("ziel", ziel == null ? "" : ziel)
                .put("freigegeben", AssistentSchalter.freigegeben(ziel))
                .put("fensterKofferraum", AssistentSchalter.fensterKofferraum())
                .put("geraete", AssistentSchalter.geraete()).put("vollzugriff", k.vollzugriff())
                .put("tippen", !k.lage().faehrt()).put("zuhoerenCloud", c[0]).put("stimmeCloud", c[1]);
    }

    /** Für „Was kann ich sagen?“ im Launcher: nur drei Ja/Nein-Zustände. */
    static JSONObject fuerLauncher() {
        JSONObject o = new JSONObject();
        try {
            boolean bereit = hindernis() == null;
            o.put("bereit", bereit).put("zuhoerenCloud", kern.cloudBereit()[0])
                    .put("fensterErlaubt", bereit && AssistentSchalter.fensterKofferraum());
        } catch (Throwable ignored) { }   // Fehlendes gilt als „nein“
        return o;
    }

    private static Object[] schalten(JSONObject in) throws Exception {
        Kern k = kern;
        Boolean an = in.opt("an") instanceof Boolean ? (Boolean) in.opt("an") : null;
        Boolean fenster = in.opt("fensterKofferraum") instanceof Boolean ? (Boolean) in.opt("fensterKofferraum") : null;
        Boolean geraete = in.opt("geraete") instanceof Boolean ? (Boolean) in.opt("geraete") : null;
        String freigabe = null;
        if (Boolean.TRUE.equals(an)) {
            if (!AssistentSchalter.sprachbefehle()) return ab(409, "schalter_aus");
            if (!k.agentAn()) return ab(409, "agent_aus");
            // Zugestimmt wird genau dem Anbieter, den die Seite gezeigt hat
            freigabe = in.optString("freigabe", "");
            if (freigabe.isEmpty() || !freigabe.equals(k.kiZiel())) return ab(409, "freigabe_fehlt");
        } else if (Boolean.FALSE.equals(an)) {
            freigabe = "";
        }
        if (Boolean.TRUE.equals(geraete) && !k.vollzugriff()) return ab(409, "vollzugriff_aus");
        if (!AssistentSchalter.setzen(an, freigabe, fenster, geraete)) return ab(500, "speichern");
        if (an != null) BefehlsLog.ereignis("assistent.schalter", an ? "an" : "aus", null, null);
        if (fenster != null) BefehlsLog.ereignis("assistent.fenster_kofferraum", fenster ? "an" : "aus", null, null);
        if (geraete != null) BefehlsLog.ereignis("assistent.geraete", geraete ? "an" : "aus", null, null);
        return new Object[]{200, stand()};
    }

    // ---- Frage

    private static Object[] fragen(JSONObject in, long jetzt) throws Exception {
        Kern k = kern;
        String sprache = SprachBefehle.sprache(in.optString("sprache", "de"));
        String h = hindernis();
        if (h != null) return ab(409, h, sprache);
        String text = in.optString("text", "").replaceAll("[\\p{Cntrl}\\s]+", " ").trim();
        if (text.isEmpty() || text.length() > MAX_TEXT) return ab(400, "text", sprache);
        if (!BREMSE.darf(jetzt)) return ab(429, "bremse", sprache);

        JSONArray nachrichten = verlaufLesen(in.optString("verlauf_id", ""), jetzt);
        nachrichten.put(new JSONObject().put("role", "user").put("content", text));
        boolean fk = AssistentSchalter.fensterKofferraum();
        List<String> aktionen = AssistentAmAuto.aktionen(fk, k.stufenModell());
        JSONObject ki;
        String antwort;
        try {
            JSONObject lageDaten = AssistentAmAuto.saeubern(k.kontext(GenAiContext.CURRENT_VEHICLE));
            JSONObject schema = AssistentAmAuto.schema(aktionen);
            ki = AgentAntwort.holen(n -> k.fragen(n, lageDaten, AssistentAmAuto.anweisung(aktionen, fk), sprache,
                    "panoptes_auto", schema), nachrichten, schema);
            antwort = ki.optString("antwort", "");
            String[] modi = AssistentAmAuto.NACHSEHEN.get(ki.optString("nachsehen", ""));
            if (modi != null) {
                // Zweite Runde mit Daten aus Fahrten/Ladungen/Ereignissen: ohne Orte und Namen, und das Schema kennt
                // keine Aktion. Text aus diesen Daten kann also nie etwas auslösen.
                JSONObject daten = new JSONObject();
                for (String m : modi) daten.put(m, AssistentAmAuto.saeubern(k.kontext(m)));
                JSONObject nurText = AssistentAmAuto.schemaNurText();
                antwort = AgentAntwort.holen(n -> k.fragen(n, daten, AssistentAmAuto.anweisungNurText(), sprache,
                        "panoptes_auto_text", nurText), nachrichten, nurText).optString("antwort", "");
                ki = new JSONObject();
            }
        } catch (Exception e) {
            BefehlsLog.ereignis("assistent.frage", "anbieter", null, null);
            return ab(502, "anbieter", sprache);
        }

        Lage lage = k.lage();
        antwort = AssistentAmAuto.kuerzen(antwort, lage.faehrt() ? KURZ : LANG);
        String merken = antwort;   // was die KI beim nächsten Mal von dieser Antwort sieht
        JSONObject o = new JSONObject().put("ok", true);
        String aktion = ki.optString("aktion", AssistentAmAuto.KEINE);
        String ausgang = "ok";
        // Egal, was die KI schreibt: nur Aktionen der Liste, nur feste Ziele.
        if (aktionen.contains(aktion)) {
            if (AssistentAmAuto.AUSKUNFT.contains(aktion)) {
                antwort = auskunft(k, aktion, ki.optString("ort", ""), sprache, o);
                merken = "(" + aktion + ")";
            } else {
                String ziel = AssistentAmAuto.ziel(aktion, ki);
                if (ziel == null) {
                    if (antwort.isEmpty()) antwort = AssistentTexte.t(sprache, "antwort.unklar");
                } else if (AssistentAmAuto.MEDIEN.contains(aktion)) {
                    boolean ok = k.medientaste(SprachBefehle.MEDIENTASTE.get("musik_" + ziel));
                    BefehlsLog.ereignis("assistent.musik", ok ? "ok" : "fehler", null, null);
                    antwort = AssistentTexte.t(sprache, ok ? "antwort.erledigt" : "grund.fehler");
                } else {
                    String grund = sperre(aktion, lage);
                    if (grund != null) {
                        antwort = AssistentTexte.t(sprache, "grund." + grund);
                        ausgang = "abgelehnt";
                    } else {
                        antwort = "";   // die Karte zeigt nur die Frage
                        merken = "(" + aktion + " " + ziel + "?)";
                        ausgang = "vorschlag";
                        o.put("vorschlag", new JSONObject().put("aktion", aktion).put("ziel", ziel)
                                .put("frage", AssistentTexte.frage(sprache, aktion, ziel))
                                .put("nurTippen", AssistentAmAuto.NUR_TIPPEN.contains(aktion))
                                .put("marke", MARKEN.frage(aktion, ziel, jetzt)).put("gueltig_s", Rueckfrage.GILT_MS / 1000));
                    }
                }
            }
        }
        if (antwort.isEmpty() && !o.has("vorschlag")) antwort = AssistentTexte.t(sprache, "antwort.unklar");
        o.put("antwort", antwort).put("verlauf_id", verlaufMerken(nachrichten, merken.isEmpty() ? "…" : merken, jetzt));
        BefehlsLog.ereignis("assistent.frage", ausgang, null, null);
        return new Object[]{200, o};
    }

    /**
     * Darf diese Aktion jetzt? null = ja. Gilt beim Vorschlag und unmittelbar vor dem Ausführen. Fenster und Kofferraum:
     * eigener Schalter und frische Daten; Seitenfenster auch während der Fahrt, Kofferraum nur im Stand.
     */
    static String sperre(String aktion, Lage lage) {
        if (!AssistentAmAuto.NUR_TIPPEN.contains(aktion)) return null;
        if (!AssistentSchalter.fensterKofferraum()) return "fenster_aus";
        if (lage == null || !lage.frisch()) return "daten_alt";
        if (AssistentAmAuto.KOFFERRAUM.equals(aktion) && !lage.steht()) return "nur_im_stand";
        return null;
    }

    // ---- Ausführen

    private static Object[] aktion(JSONObject in, long jetzt) throws Exception {
        String sprache = SprachBefehle.sprache(in.optString("sprache", "de"));
        String aktion = in.optString("aktion", ""), ziel = in.optString("ziel", "");
        String h = hindernis();
        if (h != null) return ab(409, h, sprache);
        // Marke zuerst: sie ist nach jedem Versuch verbraucht, auch nach einem abgelehnten.
        boolean marke = MARKEN.bestaetigt(in.optString("marke", ""), aktion, ziel, jetzt);
        if (!AssistentAmAuto.brauchtRueckfrage(aktion) || !AssistentAmAuto.gueltig(aktion, ziel)) return nein(400, "aktion", aktion, sprache);
        if (!marke) return nein(409, "rueckfrage", aktion, sprache);
        boolean nurTippen = AssistentAmAuto.NUR_TIPPEN.contains(aktion);
        if (nurTippen && !Boolean.TRUE.equals(in.opt("getippt"))) return nein(409, "nur_tippen", aktion, sprache);
        Kern k = kern;
        String grund = sperre(aktion, k.lage());
        if (grund != null) return nein(409, grund, aktion, sprache);

        Object[] r;
        switch (aktion) {
            case "klima_an": r = k.klima("an", jetzt); break;
            case "klima_aus": r = k.klima("aus", jetzt); break;
            case "waermer": r = k.klima("temp_hoch", jetzt); break;
            case "kaelter": r = k.klima("temp_runter", jetzt); break;
            case "entfrosten_vorn": case "entfrosten_hinten": r = k.klima(aktion + "_" + ziel, jetzt); break;
            case AssistentAmAuto.FENSTER: r = k.fenster(ziel.split(":")[0], ziel.split(":")[1], jetzt); break;
            case AssistentAmAuto.KOFFERRAUM: r = k.kofferraum("auf".equals(ziel), jetzt); break;
            default: r = k.komfort(aktion, ziel, jetzt);
        }
        JSONObject e = (JSONObject) r[1];
        boolean ok = e.optBoolean("ok");
        JSONObject o = new JSONObject().put("ok", ok).put("aktion", aktion).put("ziel", ziel);
        if (ok) return new Object[]{200, o.put("text", AssistentTexte.t(sprache, "antwort.erledigt"))};
        String g = e.optString("grund", "fehler");
        // Fenster/Kofferraum ohne bestätigte Bewegung: ehrlich sagen, nicht „erledigt“
        String text = nurTippen && !"ratenlimit".equals(g) ? "keine_bewegung" : bekannt(g);
        return new Object[]{r[0], o.put("grund", g).put("text", AssistentTexte.t(sprache, "grund." + text))};
    }

    private static String bekannt(String g) {
        switch (g) {
            case "ratenlimit": case "grenze": case "stufe_unbekannt": return g;
            case "blocked_driving": return "nur_im_stand";
            default: return "fehler";
        }
    }

    private static Object[] nein(int status, String grund, String aktion, String sprache) throws Exception {
        BefehlsLog.grund(grund);
        BefehlsLog.ereignis("assistent." + (AssistentAmAuto.brauchtRueckfrage(aktion) ? aktion : "aktion"), "abgelehnt", null, null);
        return ab(status, grund, sprache);
    }

    // ---- Karte: Navi-Vorschau, „komme ich bis …“, Ladesäulen (rechnet Panoptes, nichts davon an die KI)

    static final String HOME = "HOME";

    private static String auskunft(Kern k, String aktion, String ort, String sprache, JSONObject o) throws Exception {
        String suche = ort.replaceAll("[\\p{Cntrl}\\s]+", " ").trim();
        if (suche.length() > 120) suche = suche.substring(0, 120);
        boolean saeulen = AssistentAmAuto.LADESAEULEN.equals(aktion);
        String name;
        double[] ziel;
        if (suche.isEmpty()) {
            if (!saeulen) return AssistentTexte.t(sprache, "antwort.ort_fehlt");
            ziel = k.position();
            name = "";
            if (ziel == null) return AssistentTexte.t(sprache, "antwort.keine_position");
        } else if (HOME.equals(suche)) {
            ziel = k.zuhause();
            name = AssistentTexte.t(sprache, "teil.zuhause");
            if (ziel == null) return AssistentTexte.t(sprache, "antwort.kein_zuhause");
        } else {
            JSONObject r = k.navi("orte", new JSONObject().put("q", suche).put("limit", 1), 15_000L);
            JSONArray l = r == null ? null : r.optJSONArray("orte");
            if (l == null) return AssistentTexte.t(sprache, "grund.netz");
            JSONObject t = l.optJSONObject(0);
            if (t == null || Double.isNaN(t.optDouble("lat")) || Double.isNaN(t.optDouble("lon"))) {
                return AssistentTexte.t(sprache, "antwort.ort_unbekannt", suche);
            }
            ziel = new double[]{t.getDouble("lat"), t.getDouble("lon")};
            name = t.optString("kurz", t.optString("name", suche));
        }
        if (saeulen) return saeulen(k, ziel, sprache);
        if (AssistentAmAuto.NAVI.equals(aktion)) {
            // Nur Vorschau: die App zeigt das Ziel, los geht es erst mit „Start“ auf der Karte.
            o.put("navi", new JSONObject().put("name", name).put("lat", ziel[0]).put("lon", ziel[1]));
            return AssistentTexte.t(sprache, "antwort.navi", name);
        }
        double[] pos = k.position();
        Integer soc = k.soc();
        if (pos == null) return AssistentTexte.t(sprache, "antwort.keine_position");
        if (soc == null) return AssistentTexte.t(sprache, "grund.daten_alt");
        JSONObject plan = k.navi("plan", new JSONObject().put("start", new JSONArray().put(pos[0]).put(pos[1]))
                .put("ziel", new JSONArray().put(ziel[0]).put(ziel[1])).put("soc_start", soc.intValue())
                .put("ausgabe", "kompakt").put("geometrie", "kurz"), 40_000L);
        return reichtEs(plan, name, sprache);
    }

    static String reichtEs(JSONObject plan, String name, String sprache) {
        if (plan == null || !plan.has("fahrbar")) return AssistentTexte.t(sprache, "grund.netz");
        if (!plan.optBoolean("fahrbar")) return AssistentTexte.t(sprache, "antwort.reicht_nicht", name);
        String km = String.valueOf(Math.round(plan.optDouble("km", 0)));
        JSONArray st = plan.optJSONArray("stopps");
        if (st != null && st.length() > 0) return AssistentTexte.t(sprache, "antwort.reicht_mit_laden", name, km, String.valueOf(st.length()));
        JSONObject akku = plan.optJSONObject("akku");
        double an = akku != null ? akku.optDouble("soc_ankunft", Double.NaN) : plan.optDouble("soc_ankunft", Double.NaN);
        return Double.isNaN(an) ? AssistentTexte.t(sprache, "antwort.reicht_ohne_wert", name, km)
                : AssistentTexte.t(sprache, "antwort.reicht", name, km, String.valueOf(Math.round(an)));
    }

    private static String saeulen(Kern k, double[] ort, String sprache) throws Exception {
        JSONObject r = k.navi("umkreis", new JSONObject().put("lat", ort[0]).put("lon", ort[1]).put("radius", 10).put("limit", 10), 20_000L);
        JSONArray l = r == null ? null : r.optJSONArray("stationen");
        if (l == null) return AssistentTexte.t(sprache, "grund.netz");
        JSONObject nah = null;
        double min = Double.MAX_VALUE;
        for (int i = 0; i < l.length(); i++) {
            JSONObject s = l.optJSONObject(i);
            double d = s == null ? Double.NaN : s.optDouble("entfernung_km", Double.NaN);
            if (!Double.isNaN(d) && d < min) { min = d; nah = s; }
        }
        if (nah == null) return AssistentTexte.t(sprache, "antwort.keine_saeule");
        String km = min < 10 ? String.format(java.util.Locale.forLanguageTag(sprache), "%.1f", min) : String.valueOf(Math.round(min));
        long kw = Math.round(nah.optDouble("kw", 0));
        return kw > 0 ? AssistentTexte.t(sprache, "antwort.saeule", nah.optString("name", ""), km, String.valueOf(kw))
                : AssistentTexte.t(sprache, "antwort.saeule_ohne_kw", nah.optString("name", ""), km);
    }

    // ---- Verlauf (nur im Speicher, eine Unterhaltung am Auto)

    private static synchronized JSONArray verlaufLesen(String id, long jetzt) {
        JSONArray a = new JSONArray();
        if (id.isEmpty() || !id.equals(verlaufId) || jetzt - verlaufZeit > VERLAUF_MS || jetzt < verlaufZeit) {
            verlaufId = UUID.randomUUID().toString();
            verlauf = new JSONArray();
            return a;
        }
        for (int i = Math.max(0, verlauf.length() - 2 * (MAX_RUNDEN - 1)); i < verlauf.length(); i++) a.put(verlauf.opt(i));
        return a;
    }

    private static synchronized String verlaufMerken(JSONArray nachrichten, String antwort, long jetzt) throws Exception {
        verlauf = nachrichten.put(new JSONObject().put("role", "assistant").put("content", antwort));
        verlaufZeit = jetzt;
        return verlaufId;
    }

    /** Nur für Tests. */
    static synchronized void vergessen() {
        verlaufId = "";
        verlauf = new JSONArray();
        BREMSE.vergessen();
    }

    private static Object[] ab(int status, String grund) throws Exception {
        return new Object[]{status, new JSONObject().put("ok", false).put("grund", grund)};
    }

    private static Object[] ab(int status, String grund, String sprache) throws Exception {
        return new Object[]{status, new JSONObject().put("ok", false).put("grund", grund)
                .put("text", AssistentTexte.t(sprache, "grund." + grund))};
    }
}
