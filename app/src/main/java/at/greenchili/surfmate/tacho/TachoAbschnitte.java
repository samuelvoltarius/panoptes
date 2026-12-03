package at.greenchili.surfmate.tacho;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * 0.1.43.28 (Tacho-Ausbau, Punkt 3): einfacher Kachel-Modus „3 Abschnitte“ (Design {@link #NAME}).
 *
 * <p>Fuer alle, denen der freie Editor zu viel ist: links, Mitte und rechts je ein Inhalt aus einer festen Liste
 * ({@link #WAHL}). Daraus entsteht ein ganz normales Design im Format Version 2 ({@link TachoFrei}), das dieselben
 * Regeln durchlaeuft (Kontrast, Tempo Pflicht, nichts blinkt) und vom selben Renderer gezeichnet wird. Gleiche Regeln
 * in der Oberflaeche ({@code PanoptesTacho.abschnitte} in {@code tacho-designs.js}), Vertragstest {@code TachoAbschnitteTest}.
 *
 * <ul>
 *   <li>Tempo genau einmal. Fehlt es, rueckt es in die Mitte (Warnung {@code tempo_mitte}); doppelt wird zur Uhr.</li>
 *   <li>Karte hoechstens einmal (wie im freien Editor); doppelt wird zum Navi-Pfeil.</li>
 *   <li>Speichern nur im Stand ({@code TachoApiHandler}, wie der Editor).</li>
 * </ul>
 */
public final class TachoAbschnitte {

    public static final String NAME = "abschnitte";
    static final String KEY = "abschnitte";
    public static final List<String> PLAETZE = Collections.unmodifiableList(Arrays.asList("links", "mitte", "rechts"));
    public static final List<String> WAHL = Collections.unmodifiableList(Arrays.asList(
            "tempo", "karte", "navi", "medien", "reifen", "verbrauch", "uhr"));
    static final String[] STANDARD = {"navi", "tempo", "reifen"};

    /** Lage der drei Abschnitte in Einheiten der Flaeche (1000 x 450). */
    static final int Y = 12, B = 316, H = 426;
    static final int[] X = {12, 342, 672};
    static final String HG = "#0B1117", KARTE_HG = "#16212C";

    private TachoAbschnitte() {}

    /** Ergebnis der Pruefung: die drei Inhalte und Warnungen. */
    public static final class Wahl {
        public final String[] inhalt;
        public final List<String> warnungen;

        Wahl(String[] inhalt, List<String> warnungen) {
            this.inhalt = inhalt;
            this.warnungen = warnungen;
        }

        public JSONObject json() throws Exception {
            JSONObject o = new JSONObject();
            for (int i = 0; i < 3; i++) o.put(PLAETZE.get(i), inhalt[i]);
            return o;
        }
    }

    /** Eingabe {@code {links, mitte, rechts}} nach den Regeln oben; null = Standard. */
    public static Wahl pruefen(JSONObject roh) {
        List<String> warn = new ArrayList<>();
        String[] w = new String[3];
        for (int i = 0; i < 3; i++) {
            String v = roh == null ? "" : roh.optString(PLAETZE.get(i), "").trim().toLowerCase(Locale.ROOT);
            if (WAHL.contains(v)) { w[i] = v; continue; }
            w[i] = STANDARD[i];
            if (roh != null && roh.has(PLAETZE.get(i)) && !warn.contains("unbekannt")) warn.add("unbekannt");
        }
        boolean tempo = false, karte = false;
        for (int i = 0; i < 3; i++) {
            if ("tempo".equals(w[i])) {
                if (tempo) { w[i] = "uhr"; if (!warn.contains("tempo_einmal")) warn.add("tempo_einmal"); }
                tempo = true;
            } else if ("karte".equals(w[i])) {
                if (karte) { w[i] = "navi"; if (!warn.contains("karte_einmal")) warn.add("karte_einmal"); }
                karte = true;
            }
        }
        if (!tempo) {
            w[1] = "tempo";
            warn.add("tempo_mitte");
        }
        return new Wahl(w, warn);
    }

    /** Das Design im Format Version 2 (ungeprueft; {@link TachoFrei#pruefen} folgt). */
    public static JSONObject alsFrei(Wahl wahl) throws Exception {
        JSONArray el = new JSONArray();
        for (int i = 0; i < 3; i++)
            el.put(new JSONObject().put("typ", "flaeche").put("x", X[i]).put("y", Y).put("b", B).put("h", H)
                    .put("farbe", KARTE_HG).put("ecken", 8));
        for (int i = 0; i < 3; i++) inhalt(el, wahl.inhalt[i], X[i]);
        return new JSONObject().put("format", TachoEigen.FORMAT).put("version", TachoFrei.VERSION).put("basis", "klar")
                .put("hintergrund", new JSONObject().put("art", "farbe").put("farbe", HG))
                .put("elemente", el);
    }

    private static JSONObject e(String typ, int x, int y, int b, int h) throws Exception {
        return new JSONObject().put("typ", typ).put("x", x).put("y", y).put("b", b).put("h", h).put("farbe", "#FFFFFF");
    }

    private static void inhalt(JSONArray el, String was, int bx) throws Exception {
        switch (was) {
            case "tempo":
                el.put(e("rund", bx + 8, Y + 20, 300, 300).put("wert", "tempo").put("form", "ring").put("akzent", "#B5F23D"));
                el.put(e("gang", bx + 58, Y + 330, 200, 80));
                break;
            case "karte":
                el.put(e("karte", bx + 6, Y + 6, 304, 414).put("blick", "fahrt").put("rahmen", 0).put("akzent", "#35D0E6"));
                break;
            case "navi":
                el.put(e("navi", bx + 18, Y + 60, 280, 300));
                break;
            case "medien":
                el.put(e("medien", bx + 16, Y + 120, 284, 190));
                break;
            case "reifen":
                el.put(e("reifen", bx + 18, Y + 40, 280, 346));
                break;
            case "verbrauch":
                el.put(e("verbrauch", bx + 16, Y + 80, 284, 266).put("art", "beide"));
                break;
            default: // uhr: Uhr und Reichweite
                el.put(e("uhr", bx + 16, Y + 60, 284, 150));
                el.put(e("zahl", bx + 16, Y + 230, 284, 120).put("wert", "reichweite"));
                break;
        }
    }

    /** Fertig geprueftes Design fuer die Ansicht. */
    public static JSONObject design(Wahl wahl) {
        try {
            TachoEigen.Ergebnis e = TachoFrei.pruefen(alsFrei(wahl));
            return e == null ? null : e.eigen;
        } catch (Exception x) {
            return null;
        }
    }

    // ------------------------------------------------------------ Speicher (Sektion tachoNavi)

    /** Gespeicherte Wahl oder null (noch nie gespeichert). */
    public static Wahl gespeichert() {
        String s = TachoNaviApp.sektion().optString(KEY, "");
        if (s.isEmpty()) return null;
        try {
            return pruefen(new JSONObject(s));
        } catch (Exception e) {
            return null;
        }
    }

    public static Wahl aktuell() {
        Wahl w = gespeichert();
        return w != null ? w : pruefen(null);
    }

    public static boolean speichern(Wahl w) {
        try {
            java.util.Map<String, Object> m = new java.util.HashMap<>();
            m.put(KEY, w.json().toString());
            return at.greenchili.surfmate.config.UnifiedConfigManager.updateValues(TachoNaviApp.SEKTION, m);
        } catch (Throwable t) {
            return false;
        }
    }
}
