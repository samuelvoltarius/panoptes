package at.greenchili.surfmate.genai;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Vertrag {@code agent/1} (06.12.2026): welche Werkzeuge der Assistent für eine Kopplung hat. Rein, ohne Android.
 *
 * <ul>
 *   <li>Lesen geschieht über den Fahrzeug-Kontext ({@code GenAiContext}); die Lese-Werkzeuge stehen hier nur, damit die
 *       Apps zeigen können, was der Assistent weiß.</li>
 *   <li>Wirkung nur als <b>Vorschlag</b> einer bestehenden Handy-Aktion; ausgeführt wird erst nach „Ja“ über
 *       {@code /api/handy/v1/aktion} mit Einmal-Marke. Recht je Aktion kommt aus derselben Quelle wie für Handy und
 *       Web-Sitzung ({@code WebSitzungRechte.fuerHandyAktion}, im Test verglichen).</li>
 *   <li>{@link #NIE} (u. a. Ladegrenze, 06.12.2026) gibt es nie, auch nicht mit Recht.</li>
 * </ul>
 * Version 1 kennt als Wirkung Klima an/aus und (0.1.43.61) eine Route ins Auto schicken; weitere Aktionen kommen einzeln dazu (Test hält NIE und Rückfrage).
 */
public final class AgentWerkzeuge {

    private AgentWerkzeuge() {}

    public static final String VERTRAG = "agent/1";
    public static final String LESEN = "lesen";
    public static final String KOMFORT = "komfort";

    /** Nie per Assistent (Handy-Aktionsnamen). */
    public static final Set<String> NIE = Collections.unmodifiableSet(new java.util.LinkedHashSet<>(Arrays.asList(
            "ladegrenze", "fenster", "kofferraum", "aufsperren", "zusperren", "licht", "warnblinker", "auto_finden", "hupe",
            "wallbox", "tiermodus", "update_starten", "akku_heizen", "komfort", "naehe_anmelden", "annaeherung")));

    public static final class Werkzeug {
        public final String name, art, recht;
        public final boolean rueckfrage, nurImStand;

        Werkzeug(String name, String art, String recht, boolean rueckfrage, boolean nurImStand) {
            this.name = name;
            this.art = art;
            this.recht = recht;
            this.rueckfrage = rueckfrage;
            this.nurImStand = nurImStand;
        }

        JSONObject json() throws Exception {
            return new JSONObject().put("name", name).put("art", art).put("recht", recht == null ? JSONObject.NULL : recht)
                    .put("rueckfrage", rueckfrage).put("nur_im_stand", nurImStand);
        }
    }

    /** Alle Werkzeuge von Version 1. Komfort-Namen sind Handy-Aktionen. */
    public static final List<Werkzeug> ALLE = Collections.unmodifiableList(Arrays.asList(
            new Werkzeug("fahrzeug_stand", LESEN, null, false, false),
            new Werkzeug("klima_an", KOMFORT, "klima", true, false),
            new Werkzeug("klima_aus", KOMFORT, "klima", true, false),
            new Werkzeug("route", KOMFORT, "route", true, false)));

    /** Werkzeuge, die eine Kopplung mit diesen Rechten hat (ohne Recht: Werkzeug fehlt ganz). */
    public static List<Werkzeug> fuer(Set<String> rechte) {
        List<Werkzeug> l = new ArrayList<>();
        for (Werkzeug w : ALLE) {
            if (NIE.contains(w.name)) continue;
            if (w.recht == null || (rechte != null && rechte.contains(w.recht))) l.add(w);
        }
        return l;
    }

    /** Antwort für {@code GET /api/handy/v1/agent/werkzeuge}. */
    public static JSONObject liste(Set<String> rechte, boolean agentAn, String anbieter) throws Exception {
        JSONArray w = new JSONArray();
        if (agentAn) for (Werkzeug x : fuer(rechte)) w.put(x.json());
        return new JSONObject().put("vertrag", VERTRAG)
                .put("agent", new JSONObject().put("an", agentAn).put("anbieter", anbieter == null ? JSONObject.NULL : anbieter))
                .put("werkzeuge", w).put("nie", new JSONArray(NIE));
    }

    /** Aktionsnamen (Komfort) dieser Kopplung, für das Antwort-Schema der KI. */
    public static List<String> aktionen(Set<String> rechte) {
        List<String> a = new ArrayList<>();
        for (Werkzeug w : fuer(rechte)) if (KOMFORT.equals(w.art)) a.add(w.name);
        if (a.contains("route")) a.add("reicht_es");   // nur Auskunft, kein Vorschlag
        return a;
    }

    /** JSON-Schema der KI-Antwort: Text plus höchstens eine Aktion aus der erlaubten Liste. */
    public static JSONObject schema(List<String> aktionen) throws Exception {
        JSONArray e = new JSONArray().put("keine");
        for (String a : aktionen) e.put(a);
        JSONObject props = new JSONObject()
                .put("antwort", new JSONObject().put("type", "string"))
                .put("aktion", new JSONObject().put("type", "string").put("enum", e))
                .put("stufe", new JSONObject().put("type", "integer").put("minimum", 1).put("maximum", 17));
        JSONArray pflicht = new JSONArray().put("antwort").put("aktion").put("stufe");
        if (aktionen.contains("route")) {
            ortsfelder(props);
            pflicht.put("ort").put("zwischenstopps");
        }
        return new JSONObject().put("type", "object").put("properties", props)
                .put("required", pflicht)
                .put("additionalProperties", false);
    }

    /** Felder für „route“ und „reicht_es“ (alle Assistenten): nur Namen, nie Koordinaten. */
    static JSONObject ortsfelder(JSONObject props) throws Exception {
        return props.put("ort", AssistentAmAuto.text()).put("zwischenstopps", AssistentAmAuto.text());
    }

    static final String ORTE_REGEL = "ort = das genannte Ziel, bei \"nach Hause\" genau HOME; zwischenstopps = genannte "
            + "Zwischenziele in Fahrtrichtung, mit Strichpunkt getrennt, sonst leer. Ladestopps plant Panoptes selbst dazu. ";

    static final String ROUTE_REGEL = "route: navigieren oder eine Route planen. reicht_es: reicht der Akku bis zu einem Ort. "
            + "Bei beiden: " + ORTE_REGEL + "Strecke, Verbrauch und Laden rechnet Panoptes, schätze sie nie selbst. ";

    /** Arbeitsanweisung für die KI (deutsch; Antwortsprache setzt {@code GenAiContext.withResponseLanguage}). */
    public static String anweisung(List<String> aktionen) {
        return "Du bist der Assistent von Panoptes für ein Elektroauto. Antworte kurz (höchstens zwei Sätze), weil die "
                + "Antwort vorgelesen wird. Nutze nur die Fahrzeugdaten im Kontext, erfinde nichts. "
                + "Wenn der Nutzer eine Wirkung am Auto möchte, wähle genau eine Aktion aus dieser Liste, sonst \"keine\": "
                + aktionen + ". Die Aktion wird nur vorgeschlagen; der Nutzer bestätigt sie selbst. "
                + "Für klima_an gib eine Stufe von 1 (kalt) bis 17 (warm) an, 9 ist neutral; sonst 9. "
                + (aktionen.contains("route") ? ROUTE_REGEL : "")
                + "Ladegrenze, Fenster, Türen, Kofferraum, Licht, Hupe und Warnblinker gehen nie per Assistent; sag das dann so.";
    }

    /** Frage für die Bestätigung je Aktion und Sprache. */
    static final Map<String, Map<String, String>> FRAGEN = new LinkedHashMap<>();
    static {
        Map<String, String> an = new LinkedHashMap<>(), aus = new LinkedHashMap<>();
        an.put("de", "Klima einschalten?"); an.put("en", "Turn on the climate control?"); an.put("fr", "Allumer la climatisation ?");
        an.put("it", "Accendere il climatizzatore?"); an.put("nl", "Klimaatregeling aanzetten?");
        an.put("es", "¿Encender la climatización?"); an.put("pt", "Ligar a climatização?");
        an.put("tr", "Klima açılsın mı?"); an.put("pl", "Włączyć klimatyzację?"); an.put("hu", "Bekapcsoljam a klímát?");
        aus.put("de", "Klima ausschalten?"); aus.put("en", "Turn off the climate control?"); aus.put("fr", "Éteindre la climatisation ?");
        aus.put("it", "Spegnere il climatizzatore?"); aus.put("nl", "Klimaatregeling uitzetten?");
        aus.put("es", "¿Apagar la climatización?"); aus.put("pt", "Desligar a climatização?");
        aus.put("tr", "Klima kapatılsın mı?"); aus.put("pl", "Wyłączyć klimatyzację?"); aus.put("hu", "Kikapcsoljam a klímát?");
        FRAGEN.put("klima_an", Collections.unmodifiableMap(an));
        FRAGEN.put("klima_aus", Collections.unmodifiableMap(aus));
    }

    public static String frage(String aktion, String sprache) {
        Map<String, String> m = FRAGEN.get(aktion);
        if (m == null) return null;
        String f = m.get(sprache);
        return f != null ? f : m.get("en");
    }

    /** Werte der Handy-Aktion zum Vorschlag (nur bekannte Felder, Grenzen wie die Handy-Aktion). */
    public static JSONObject werte(String aktion, JSONObject ki) throws Exception {
        JSONObject w = new JSONObject();
        if ("klima_an".equals(aktion)) {
            int stufe = ki == null ? 9 : ki.optInt("stufe", 9);
            w.put("stufe", Math.max(1, Math.min(17, stufe))).put("minuten", 15);
        }
        return w;
    }
}
