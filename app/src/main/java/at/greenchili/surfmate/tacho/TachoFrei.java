package at.greenchili.surfmate.tacho;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * 0.1.44 (E1) Freier Tacho-Editor: Format {@code panoptes-tacho-design} Version {@link #VERSION}. Statt fester Plaetze
 * liegen Elemente frei auf einer Flaeche im Format des Fahrerdisplays ({@link #BREITE} x {@link #HOEHE} Einheiten).
 * Version 1 ({@link TachoEigen}) bleibt ladbar und wird weiter gezeichnet.
 *
 * <p>Gleiche Regeln wie die Oberflaeche ({@code PanoptesTacho.pruefeFrei} in {@code web/shared/tacho-designs.js}),
 * Vertragstest {@code TachoFreiTest}:
 * <ul>
 *   <li>Nur Schluessel und Werte aus festen Erlaubnislisten, Farben nur {@code #RRGGBB}, Zahlen begrenzt. Unbekanntes faellt weg.</li>
 *   <li>Kein Element ausserhalb des Bildes (Lage und Groesse werden eingepasst).</li>
 *   <li>Geschwindigkeit ist Pflicht, genau einmal (Rundinstrument oder Zahl) und mindestens {@link #TEMPO_MIN_HOEHE} hoch.</li>
 *   <li>Jedes Element mit Information (Werte, Gang, Uhr, Navi) hat mindestens {@link TachoEigen#MIN_KONTRAST}:1 Kontrast
 *       zur Flaeche dahinter (Hintergrund oder deckende Form). Sonst wird es weiss oder schwarz.</li>
 *   <li>Nichts blinkt: das Format kennt keine Zeit-, Takt- oder Animationsfelder.</li>
 *   <li>Eigenes Hintergrundbild nur als kleine Bilddaten (JPEG/PNG, hoechstens {@link #MAX_BILD} Zeichen), nie als Pfad.
 *       Es liegt immer unter einem Schleier ({@link #SCHLEIER}) der Hintergrundfarbe; geprueft wird gegen den hellsten und
 *       den dunkelsten moeglichen Bildpunkt. Reicht der Kontrast so nicht, faellt das Bild weg.</li>
 * </ul>
 */
public final class TachoFrei {

    public static final int VERSION = 2;
    /**
     * 0.1.43.30 Format Version 3 (neue Elemente segmente, leds, symbol, text, modus, kamera; neue Felder an rund und
     * flaeche; Wert akkutemp). Die Pruefung nimmt 2 und 3 an; ausgegeben wird 3 nur, wenn etwas davon vorkommt
     * ({@link #brauchtV3}), sonst bleibt es 2, damit aeltere Panoptes die Datei weiter laden.
     */
    public static final int VERSION_V3 = 3;
    public static final int BREITE = 1000;
    public static final int HOEHE = 450;
    public static final int MIN_GROESSE = 4;
    public static final int MAX_ELEMENTE = 40;
    public static final int MAX_BILD = 24000;
    /** Anteil der Hintergrundfarbe ueber einem eigenen Bild. */
    public static final double SCHLEIER = 0.7;
    /**
     * 0.1.43.16: Anteil der Flaechenfarbe ueber dem Kartenbild im Kasten (schwaecher als {@link #SCHLEIER}, damit Strassen
     * gut lesbar sind). Infoelemente darauf haben eine eigene Unterlage; die Seite ({@code tacho-designs.js}) zeichnet so.
     */
    public static final double SCHLEIER_KARTE = 0.35;
    /** Tempo: Mindesthoehe und -breite (Einheiten der Flaeche). */
    public static final int TEMPO_MIN_HOEHE = 90;
    public static final int TEMPO_MIN_BREITE = 150;

    public static final List<String> TYPEN = liste("rund", "zahl", "balken", "gang", "navi", "uhr", "karte", "app", "ring", "linie", "flaeche", "verlauf",
            "reifen", "verbrauch", "limit", "medien", "naviinfo", "blitzer", "waechter",
            "segmente", "leds", "symbol", "text", "modus", "kamera");
    /** 0.1.43.30 (v3): Typen und Werte, die es erst in Version 3 gibt. */
    public static final List<String> V3_TYPEN = liste("segmente", "leds", "symbol", "text", "modus", "kamera");
    /* 0.1.43.30: {@code waechter} = Meldung „Waehrend du weg warst“ ({@link TachoWaechter}), Information, blinkt nie. */
    /**
     * 0.1.43.28 (Tacho-Ausbau): neue Werte. {@code reifen} = vier Raeder in bar als Draufsicht, {@code verbrauch} = kWh/100 km
     * (Fahrt, gleitend oder beide), {@code limit} = Tempolimit als Schild (nur ein belegtes, sonst leer), {@code medien} =
     * Titel und Interpret, hoechstens zwei Zeilen. Alle mit Information (Kontrastpruefung), keiner blinkt.
     */
    /*
     * 0.1.43.30 (Navi im Tacho): {@code naviinfo} = „Navi“: Abbiegepfeil, Entfernung, Strassenname und Quelle (Panoptes oder
     * Google Maps/Waze), ohne Hinweis leer. {@code blitzer} = Blitzer-Hinweis mit Entfernung, nur waehrend einer Warnung
     * (sonst nichts). Beide tragen Information, keiner blinkt.
     */
    public static final List<String> VERBRAUCH_ARTEN = liste("beide", "fahrt", "gleitend");
    /** Formen ohne Information (Schmuck); deckend sind nur flaeche und verlauf. */
    public static final List<String> FORMEN = liste("ring", "linie", "flaeche", "verlauf");
    public static final List<String> RUND_WERTE = liste("tempo", "leistung", "akku", "akkutemp");
    public static final List<String> ZAHL_WERTE = liste("tempo", "leistung", "akku", "reichweite", "aussen", "kmstand", "akkutemp");
    public static final List<String> BALKEN_WERTE = liste("leistung", "akku", "akkutemp");
    /** 0.1.43.30 (v3) Segment-Balken: Werte, Anzahl, Luecke in Prozent. */
    public static final List<String> SEGMENT_WERTE = liste("leistung", "akku", "tempo", "reichweite", "akkutemp");
    public static final int SEGMENTE_MIN = 4;
    public static final int SEGMENTE_MAX = 40;
    public static final int SEGMENTE_STD = 12;
    public static final int LUECKE_MAX = 60;
    /** 0.1.43.30 (v3) LED-Reihe (runde Punkte). */
    public static final List<String> LED_WERTE = liste("leistung", "akku", "tempo");
    public static final int LEDS_MIN = 3;
    public static final int LEDS_MAX = 12;
    public static final int LEDS_STD = 7;
    /** 0.1.43.30 (v3) Symbole: eigene Strichzeichnungen, keine Fremd-Icons. */
    public static final List<String> SYMBOLE = liste("akku", "akkutemp", "thermometer", "blitz", "blatt", "stecker", "reifen", "tacho",
            "uhr", "navi", "musik", "auto", "gang", "limit");
    public static final List<String> SYMBOL_FORMEN = liste("frei", "kachel", "kreis");
    /**
     * 0.1.43.30 (v3) Kurze Beschriftungen: nur feste Woerter (05.12.2026), kein freier Text. Angezeigt in
     * Grossbuchstaben in der Sprache des Geraets (Tabelle im Renderer).
     */
    public static final List<String> WOERTER = liste("akku", "reichweite", "leistung", "verbrauch", "tempo", "limit", "gang", "uhr",
            "aussen", "akkutemp", "reifendruck", "kmstand", "navi", "medien", "laden", "rekuperation", "fahrmodus");
    public static final int MAX_TEXT = 20;
    /** 0.1.43.30 (v3) Fahrmodus aus den Daten ({@code fahrmodus} der Tacho-Antwort). */
    public static final List<String> MODI = liste("eco", "normal", "sport", "schnee");
    /** 0.1.43.30 (v3) Kamera-Feld: hoechstens eines, Mindestgroesse, nie ueber der Geschwindigkeit (wie app). */
    public static final int KAMERA_MIN_BREITE = 240;
    public static final int KAMERA_MIN_HOEHE = 135;
    public static final int KAMERA_MAX_RAHMEN = 12;
    /** Rahmen von Symbol und Flaeche (v3), gleiche Grenze. */
    static final int MAX_RAHMEN = 12;
    /** 0.1.43.9 (T1) Karte: hoechstens einmal, Mindestgroesse, Blick fahrtrichtungs- oder nordoben. */
    public static final List<String> KARTE_BLICKE = liste("fahrt", "nord");
    public static final int KARTE_MIN_BREITE = 200;
    public static final int KARTE_MIN_HOEHE = 120;
    public static final int KARTE_MAX_RAHMEN = 12;
    public static final List<String> ZEIGERFORMEN = liste("nadel", "balken", "ring");
    public static final List<String> RICHTUNGEN = liste("waagrecht", "senkrecht");
    public static final List<String> AUSRICHTUNGEN = liste("links", "mitte", "rechts");
    public static final List<String> HG_ARTEN = liste("farbe", "verlauf");

    /**
     * Stil-Paket (05.12.2026, Projektinhaber nach dem DashArc-Vergleich: „alles einbauen was uns fehlt“), alles statisch, Format v3,
     * gleiche Werte wie {@code tacho-designs.js}: leuchten 1–3, rund.stil metall, rund.striche fein, Schrift sport,
     * Hintergrund-Form kombi, flaeche.schraeg, reifen.form auto. Nur gespeichert, wenn vom Standard abweichend.
     */
    public static final List<String> SCHRIFTEN_FREI = liste("schmal", "normal", "breit", "sport");
    public static final int LEUCHTEN_MAX = 3;
    public static final List<String> LEUCHT_TYPEN = liste("rund", "zahl", "gang", "uhr", "modus", "text", "segmente", "leds", "balken",
            "ring", "linie", "symbol", "navi");
    public static final List<String> RUND_STILE = liste("flach", "metall");
    public static final List<String> STRICHE = liste("normal", "fein");
    public static final List<String> HG_FORMEN = liste("rechteck", "kombi");
    public static final int SCHRAEG_MAX = 30;
    public static final List<String> REIFEN_FORMEN = liste("zahlen", "auto");
    /** Umriss „kombi“ in Einheiten (Vieleck, wie E.KOMBI im Renderer); außerhalb ist es schwarz. */
    static final int[] KOMBI = {30, 40, 150, 22, 300, 12, 500, 8, 700, 12, 850, 22, 970, 40, 992, 200, 990, 320, 962, 418, 930, 444,
            70, 444, 38, 418, 10, 320, 8, 200};

    /** Liegt der Punkt im Umriss „kombi“? (Strahlverfahren wie {@code imKombi} im Renderer) */
    static boolean imKombi(double x, double y) {
        int n = KOMBI.length / 2;
        boolean drin = false;
        for (int i = 0, j = n - 1; i < n; j = i++) {
            double xi = KOMBI[2 * i], yi = KOMBI[2 * i + 1], xj = KOMBI[2 * j], yj = KOMBI[2 * j + 1];
            if ((yi > y) != (yj > y) && x < (xj - xi) * (y - yi) / (yj - yi) + xi) drin = !drin;
        }
        return drin;
    }

    /** Stil-Paket: optionale Felder eines Elements (wie {@code stilPruefen} im Renderer). */
    static void stil(JSONObject r, JSONObject e) throws Exception {
        String typ = e.getString("typ");
        if (LEUCHT_TYPEN.contains(typ)) {
            int l = klemme(ganz(r, "leuchten", 0), 0, LEUCHTEN_MAX);
            if (l > 0) e.put("leuchten", l);
        }
        if ("rund".equals(typ)) {
            if ("metall".equals(wahl(r.optString("stil", ""), RUND_STILE, "flach"))) e.put("stil", "metall");
            if ("fein".equals(wahl(r.optString("striche", ""), STRICHE, "normal"))) e.put("striche", "fein");
        }
        if ("flaeche".equals(typ)) {
            int sch = klemme(ganz(r, "schraeg", 0), -SCHRAEG_MAX, SCHRAEG_MAX);
            if (sch != 0) e.put("schraeg", sch);
        }
        if ("reifen".equals(typ) && "auto".equals(wahl(r.optString("form", ""), REIFEN_FORMEN, "zahlen"))) e.put("form", "auto");
    }

    /**
     * 0.1.43.9 (T2) App-Fenster: hoechstens eines, Mindestgroesse, nie ueber der Geschwindigkeit (das echte Fenster liegt
     * ueber dem Bild). Gespeichert wird nur der Paketname; ob und wann es laeuft, entscheidet {@link TachoAppFenster}.
     */
    public static final int APP_MIN_BREITE = 300;
    public static final int APP_MIN_HOEHE = 180;
    public static final int APP_MAX_RAHMEN = 12;
    private static final Pattern PAKET = Pattern.compile("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+$");

    private static final Pattern FARBE = Pattern.compile("^#[0-9A-Fa-f]{6}$");
    private static final Pattern BILD = Pattern.compile("^data:image/(jpeg|png);base64,[A-Za-z0-9+/]+={0,2}$");

    private TachoFrei() {}

    private static List<String> liste(String... s) { return Collections.unmodifiableList(Arrays.asList(s)); }

    /** Standard-Skala je Wert (min, max). */
    static int[] skala(String wert) {
        if ("tempo".equals(wert)) return new int[] {0, 200};
        if ("leistung".equals(wert)) return new int[] {-50, 150};
        if ("akkutemp".equals(wert)) return new int[] {-20, 60};
        if ("reichweite".equals(wert)) return new int[] {0, 500};
        return new int[] {0, 100};
    }

    /** Ein Element mit Information (wird auf Kontrast geprueft). */
    static boolean info(String typ) { return !FORMEN.contains(typ) && !"app".equals(typ) && !"kamera".equals(typ); }

    /**
     * 0.1.43.30: Die Geschwindigkeitsanzeige ist nur ein Rundinstrument oder eine Zahl mit Wert tempo. Segmente und LEDs
     * mit tempo sind Zusatzanzeigen: sie ersetzen die Pflichtanzeige nicht und werden nicht als doppelt entfernt.
     */
    static boolean istTempo(JSONObject e) {
        String t = e.optString("typ");
        return ("rund".equals(t) || "zahl".equals(t)) && "tempo".equals(e.optString("wert"));
    }

    /** Farbfelder mit Information je Typ (Kontrastpruefung); leer = keine Pruefung. */
    static List<String> infoFelder(JSONObject e) {
        String typ = e.optString("typ");
        if (!info(typ)) return Collections.emptyList();
        if ("balken".equals(typ)) return Collections.singletonList("akzent");
        if ("segmente".equals(typ) || "leds".equals(typ))
            return e.has("akzent2") ? Arrays.asList("akzent", "akzent2") : Collections.singletonList("akzent");
        return Collections.singletonList("farbe");
    }

    /** 0.1.43.30: Braucht das (gepruefte) Design Version 3? Neuer Typ, Wert akkutemp oder ein neues Feld. */
    static boolean brauchtV3(List<JSONObject> el) {
        for (JSONObject e : el) {
            if (V3_TYPEN.contains(e.optString("typ")) || "akkutemp".equals(e.optString("wert"))) return true;
            if (e.has("zahlen") || e.has("zone") || e.has("akzent2") || e.has("rand") && "flaeche".equals(e.optString("typ"))) return true;
            // Stil-Paket
            if (e.has("leuchten") || e.has("stil") || e.has("striche") || e.has("schraeg") || "sport".equals(e.optString("schrift"))
                    || "reifen".equals(e.optString("typ")) && e.has("form")) return true;
        }
        return false;
    }

    /** Pruefen wie {@link TachoEigen#pruefen}, fuer Version 2 und 3 (Ausgabe 3 nur wenn noetig). */
    static TachoEigen.Ergebnis pruefen(JSONObject roh) {
        List<String> warn = new ArrayList<>();
        try {
            String basis = wahl(roh.optString("basis", ""), TachoAnsicht.DESIGNS, "klar");
            JSONObject rh = roh.optJSONObject("hintergrund");
            JSONObject hg = new JSONObject()
                    .put("art", wahl(rh == null ? "" : rh.optString("art", ""), HG_ARTEN, "farbe"))
                    .put("farbe", farbe(rh, "farbe", "#0E1620", warn))
                    .put("farbe2", farbe(rh, "farbe2", "#05090D", warn))
                    .put("richtung", wahl(rh == null ? "" : rh.optString("richtung", ""), RICHTUNGEN, "senkrecht"));
            if ("kombi".equals(wahl(rh == null ? "" : rh.optString("form", ""), HG_FORMEN, "rechteck"))) hg.put("form", "kombi");
            String bild = null;
            Object rb = roh.opt("bild");
            // 0.1.43.31 Hintergrund-Vorlage (Regeln 1–3): eigenes Bild gewinnt; ohne Bild setzt der Kern das gebündelte Bild
            // der Vorlage ein, BEVOR er prüft (Kontrast wie mit Bild). Unbekannte Namen fallen still weg.
            String vorlage = TachoHintergruende.gueltig(rh == null ? null : rh.opt("vorlage"));
            boolean eigenesBild = rb instanceof String && !((String) rb).isEmpty();
            if (vorlage != null && !eigenesBild) {
                String vb = TachoHintergruende.bild(vorlage);
                if (vb != null) rb = vb; else vorlage = null;
            }
            if (rb instanceof String && !((String) rb).isEmpty()) {
                if (bildOk((String) rb)) bild = (String) rb; else warn.add("bild_ungueltig");
            }

            JSONArray re = roh.optJSONArray("elemente");
            List<JSONObject> el = new ArrayList<>();
            int n = re == null ? 0 : re.length();
            if (n > MAX_ELEMENTE) warn.add("zu_viele");
            for (int i = 0; i < n && el.size() < MAX_ELEMENTE; i++) {
                JSONObject e = element(re.optJSONObject(i), warn);
                if (e != null) el.add(e);
            }

            // Tempo: genau einmal, als Rundinstrument oder Zahl, gross genug.
            int tempo = -1;
            for (int i = 0; i < el.size(); i++) {
                if (!istTempo(el.get(i))) continue;
                if (tempo < 0) { tempo = i; continue; }
                el.remove(i--);
                if (!warn.contains("tempo_einmal")) warn.add("tempo_einmal");
            }
            if (tempo < 0) {
                el.add(new JSONObject().put("typ", "zahl").put("wert", "tempo").put("x", 700).put("y", 150)
                        .put("b", 260).put("h", 150).put("farbe", "#FFFFFF").put("schrift", "schmal").put("ausrichtung", "mitte"));
                warn.add("tempo_pflicht");
            } else {
                JSONObject t = el.get(tempo);
                int b = t.getInt("b"), h = t.getInt("h");
                if (h < TEMPO_MIN_HOEHE || b < TEMPO_MIN_BREITE) {
                    int nb = Math.max(b, TEMPO_MIN_BREITE), nh = Math.max(h, TEMPO_MIN_HOEHE);
                    int cx = t.getInt("x") + b / 2, cy = t.getInt("y") + h / 2;
                    t.put("b", nb).put("h", nh);
                    t.put("x", klemme(cx - nb / 2, 0, BREITE - nb)).put("y", klemme(cy - nh / 2, 0, HOEHE - nh));
                    warn.add("tempo_groesse");
                }
            }

            // Karte (T1): hoechstens eine, mindestens KARTE_MIN_BREITE x KARTE_MIN_HOEHE.
            int karte = -1;
            for (int i = 0; i < el.size(); i++) {
                if (!"karte".equals(el.get(i).optString("typ"))) continue;
                if (karte < 0) { karte = i; continue; }
                el.remove(i--);
                if (!warn.contains("karte_einmal")) warn.add("karte_einmal");
            }
            if (karte >= 0) {
                JSONObject k = el.get(karte);
                int kb = k.getInt("b"), kh = k.getInt("h");
                if (kb < KARTE_MIN_BREITE || kh < KARTE_MIN_HOEHE) {
                    int nb = Math.max(kb, KARTE_MIN_BREITE), nh = Math.max(kh, KARTE_MIN_HOEHE);
                    int cx = k.getInt("x") + kb / 2, cy = k.getInt("y") + kh / 2;
                    k.put("b", nb).put("h", nh);
                    k.put("x", klemme(cx - nb / 2, 0, BREITE - nb)).put("y", klemme(cy - nh / 2, 0, HOEHE - nh));
                    warn.add("karte_groesse");
                }
            }
            appPruefen(el, warn);
            kameraPruefen(el, warn);
            // 0.1.43.30 (v3): hoechstens MAX_TEXT Beschriftungen, die spaeteren fallen weg.
            int texte = 0;
            for (int i = 0; i < el.size(); i++) {
                if (!"text".equals(el.get(i).optString("typ")) || ++texte <= MAX_TEXT) continue;
                el.remove(i--);
                if (!warn.contains("text_zu_viele")) warn.add("text_zu_viele");
            }

            // Kontrast je Element zur Flaeche dahinter.
            boolean kontrastWarn = false;
            for (int runde = 0; runde < 2; runde++) {
                boolean bildWeg = false;
                for (int i = 0; i < el.size(); i++) {
                    JSONObject e = el.get(i);
                    String typ = e.getString("typ");
                    List<String> felder = infoFelder(e);
                    if (felder.isEmpty()) continue;
                    List<String> hinten = "karte".equals(typ) ? karteSchleier(el, i, hg) : dahinter(el, i, hg, bild != null);
                    for (String feld : felder) {
                        if (minKontrast(e.getString(feld), hinten) >= TachoEigen.MIN_KONTRAST) continue;
                        String w = "#FFFFFF", s = "#000000";
                        String best = minKontrast(w, hinten) >= minKontrast(s, hinten) ? w : s;
                        if (minKontrast(best, hinten) < TachoEigen.MIN_KONTRAST) { bildWeg = true; break; }
                        e.put(feld, best);
                        kontrastWarn = true;
                    }
                    if (bildWeg) break;
                }
                if (!bildWeg) break;
                bild = null;
                warn.add("bild_kontrast");
            }
            if (kontrastWarn) warn.add("kontrast");

            JSONArray ae = new JSONArray();
            for (JSONObject e : el) ae.put(e);
            JSONObject o = new JSONObject().put("format", TachoEigen.FORMAT).put("version", brauchtV3(el) || hg.has("form") ? VERSION_V3 : VERSION).put("basis", basis)
                    .put("hintergrund", hg);
            if (bild != null) o.put("bild", bild);
            // Regel 3: fiel das Bild weg (ungültig oder bild_kontrast), fällt auch die Vorlage weg. Regel 4: keine neue Version.
            if (vorlage != null && bild != null) hg.put("vorlage", vorlage);
            o.put("elemente", ae);
            return new TachoEigen.Ergebnis(o, warn);
        } catch (Exception e) {
            return null;
        }
    }

    /** Ein Element nach der Erlaubnisliste seines Typs; unbekannter Typ oder Wert = null. */
    static JSONObject element(JSONObject r, List<String> warn) throws Exception {
        if (r == null) return null;
        String typ = wahl(r.optString("typ", ""), TYPEN, "");
        if (typ.isEmpty()) return null;
        JSONObject e = new JSONObject().put("typ", typ);
        if ("rund".equals(typ) || "zahl".equals(typ) || "balken".equals(typ) || "segmente".equals(typ) || "leds".equals(typ)) {
            List<String> werte = "rund".equals(typ) ? RUND_WERTE : "zahl".equals(typ) ? ZAHL_WERTE : "balken".equals(typ) ? BALKEN_WERTE
                    : "segmente".equals(typ) ? SEGMENT_WERTE : LED_WERTE;
            String w = wahl(r.optString("wert", ""), werte, "");
            if (w.isEmpty()) return null;
            e.put("wert", w);
        }
        if ("text".equals(typ)) {
            String w = wahl(r.optString("wort", ""), WOERTER, "");
            if (w.isEmpty()) return null;
            e.put("wort", w);
        }
        int b = klemme(ganz(r, "b", 200), MIN_GROESSE, BREITE);
        int h = klemme(ganz(r, "h", 120), MIN_GROESSE, HOEHE);
        e.put("x", klemme(ganz(r, "x", 0), 0, BREITE - b)).put("y", klemme(ganz(r, "y", 0), 0, HOEHE - h)).put("b", b).put("h", h);
        e.put("farbe", farbe(r, "farbe", "#FFFFFF", warn));
        switch (typ) {
            case "rund":
                e.put("form", wahl(r.optString("form", ""), ZEIGERFORMEN, "ring"));
                skalaPruefen(r, e);
                e.put("drehung", klemme(ganz(r, "drehung", 0), -180, 180));
                e.put("akzent", farbe(r, "akzent", "#B5F23D", warn));
                e.put("schrift", wahl(r.optString("schrift", ""), SCHRIFTEN_FREI, "schmal"));
                // 0.1.43.30 (v3): Skalenzahlen, Farbzone ab einem Wert, Verlauf des Bogens. Nur wenn gesetzt.
                if (Boolean.TRUE.equals(r.opt("zahlen"))) e.put("zahlen", true);
                if (r.opt("zone") instanceof Number) {
                    e.put("zone", klemme(ganz(r, "zone", 0), e.getInt("min"), e.getInt("max")));
                    e.put("zonenfarbe", farbe(r, "zonenfarbe", "#FF4B3E", warn));
                }
                wahlfarbe(r, e, "akzent2", warn);
                break;
            case "segmente":
            case "leds": {
                boolean seg = "segmente".equals(typ);
                e.put("anzahl", klemme(ganz(r, "anzahl", seg ? SEGMENTE_STD : LEDS_STD), seg ? SEGMENTE_MIN : LEDS_MIN, seg ? SEGMENTE_MAX : LEDS_MAX));
                e.put("richtung", wahl(r.optString("richtung", ""), RICHTUNGEN, seg ? "waagrecht" : "senkrecht"));
                if (seg) e.put("luecke", klemme(ganz(r, "luecke", 25), 0, LUECKE_MAX));
                skalaPruefen(r, e);
                e.put("akzent", farbe(r, "akzent", seg ? "#B5F23D" : "#3DD66B", warn));
                if (seg) wahlfarbe(r, e, "akzent2", warn);
                else e.put("akzent2", farbe(r, "akzent2", "#FF4B3E", warn));
                break;
            }
            case "symbol":
                e.put("zeichen", wahl(r.optString("zeichen", ""), SYMBOLE, "akku"));
                e.put("form", wahl(r.optString("form", ""), SYMBOL_FORMEN, "frei"));
                e.put("rahmen", klemme(ganz(r, "rahmen", 2), 0, MAX_RAHMEN));
                e.put("akzent", farbe(r, "akzent", "#35D0E6", warn));
                break;
            case "text":
                e.put("schrift", wahl(r.optString("schrift", ""), SCHRIFTEN_FREI, "schmal"));
                e.put("ausrichtung", wahl(r.optString("ausrichtung", ""), AUSRICHTUNGEN, "links"));
                break;
            case "modus":
                e.put("schrift", wahl(r.optString("schrift", ""), SCHRIFTEN_FREI, "schmal"));
                e.put("ausrichtung", wahl(r.optString("ausrichtung", ""), AUSRICHTUNGEN, "mitte"));
                break;
            case "kamera":
                e.put("rahmen", klemme(ganz(r, "rahmen", 4), 0, KAMERA_MAX_RAHMEN));
                e.put("akzent", farbe(r, "akzent", "#35D0E6", warn));
                break;
            case "balken":
                e.put("richtung", wahl(r.optString("richtung", ""), RICHTUNGEN, "waagrecht"));
                skalaPruefen(r, e);
                e.put("akzent", farbe(r, "akzent", "#B5F23D", warn));
                break;
            case "zahl":
            case "gang":
            case "uhr":
                e.put("schrift", wahl(r.optString("schrift", ""), SCHRIFTEN_FREI, "schmal"));
                e.put("ausrichtung", wahl(r.optString("ausrichtung", ""), AUSRICHTUNGEN, "mitte"));
                break;
            case "navi":
            case "reifen":
            case "limit":
            case "waechter":
            case "blitzer":
                e.put("schrift", wahl(r.optString("schrift", ""), SCHRIFTEN_FREI, "schmal"));
                break;
            case "medien":
            case "naviinfo":
                e.put("schrift", wahl(r.optString("schrift", ""), SCHRIFTEN_FREI, "schmal"));
                e.put("ausrichtung", wahl(r.optString("ausrichtung", ""), AUSRICHTUNGEN, "mitte"));
                break;
            case "verbrauch":
                e.put("schrift", wahl(r.optString("schrift", ""), SCHRIFTEN_FREI, "schmal"));
                e.put("ausrichtung", wahl(r.optString("ausrichtung", ""), AUSRICHTUNGEN, "mitte"));
                e.put("art", wahl(r.optString("art", ""), VERBRAUCH_ARTEN, "beide"));
                break;
            case "karte":
                e.put("blick", wahl(r.optString("blick", ""), KARTE_BLICKE, "fahrt"));
                e.put("rahmen", klemme(ganz(r, "rahmen", 4), 0, KARTE_MAX_RAHMEN));
                e.put("akzent", farbe(r, "akzent", "#35D0E6", warn));
                break;
            case "app":
                e.put("paket", paket(r.optString("paket", "")));
                e.put("rahmen", klemme(ganz(r, "rahmen", 4), 0, APP_MAX_RAHMEN));
                e.put("akzent", farbe(r, "akzent", "#35D0E6", warn));
                break;
            case "ring":
            case "linie":
                e.put("dicke", klemme(ganz(r, "dicke", 4), 1, 60));
                break;
            case "flaeche": {
                e.put("ecken", klemme(ganz(r, "ecken", 0), 0, 100));
                int rand = klemme(ganz(r, "rand", 0), 0, MAX_RAHMEN);
                if (rand > 0) e.put("rand", rand).put("randfarbe", farbe(r, "randfarbe", "#35D0E6", warn));
                break;
            }
            case "verlauf":
                e.put("farbe2", farbe(r, "farbe2", "#000000", warn));
                e.put("richtung", wahl(r.optString("richtung", ""), RICHTUNGEN, "waagrecht"));
                break;
            default:
                break;
        }
        stil(r, e);
        return e;
    }

    /** Paketname einer App oder "" (nur Buchstaben, Ziffern, Unterstrich, Punkte; hoechstens 120 Zeichen). */
    static String paket(String p) {
        String s = p == null ? "" : p.trim();
        return s.length() <= 120 && PAKET.matcher(s).matches() ? s : "";
    }

    /** Ueberschneiden sich zwei Elemente (Lage x, y, b, h)? Beruehren an der Kante zaehlt nicht. */
    static boolean ueberlappt(JSONObject a, JSONObject b) {
        return a.optInt("x") < b.optInt("x") + b.optInt("b") && b.optInt("x") < a.optInt("x") + a.optInt("b")
                && a.optInt("y") < b.optInt("y") + b.optInt("h") && b.optInt("y") < a.optInt("y") + a.optInt("h");
    }

    /**
     * 0.1.43.9 (T2): App-Fenster hoechstens einmal, mindestens {@link #APP_MIN_BREITE} x {@link #APP_MIN_HOEHE}. Das echte
     * Fenster deckt alles darunter ab, deshalb darf es die Geschwindigkeit nie ueberdecken: dann faellt es weg
     * (Warnung {@code app_tempo}); der Editor zeigt das vorher an.
     */
    static void appPruefen(List<JSONObject> el, List<String> warn) throws Exception {
        int app = -1;
        for (int i = 0; i < el.size(); i++) {
            if (!"app".equals(el.get(i).optString("typ"))) continue;
            if (app < 0) { app = i; continue; }
            el.remove(i--);
            if (!warn.contains("app_einmal")) warn.add("app_einmal");
        }
        if (app < 0) return;
        JSONObject a = el.get(app);
        int b = a.getInt("b"), h = a.getInt("h");
        if (b < APP_MIN_BREITE || h < APP_MIN_HOEHE) {
            int nb = Math.max(b, APP_MIN_BREITE), nh = Math.max(h, APP_MIN_HOEHE);
            int cx = a.getInt("x") + b / 2, cy = a.getInt("y") + h / 2;
            a.put("b", nb).put("h", nh);
            a.put("x", klemme(cx - nb / 2, 0, BREITE - nb)).put("y", klemme(cy - nh / 2, 0, HOEHE - nh));
            warn.add("app_groesse");
        }
        for (JSONObject t : el) {
            if (!istTempo(t) || !ueberlappt(a, t)) continue;
            el.remove(a);
            warn.add("app_tempo");
            return;
        }
    }

    /**
     * 0.1.43.30 (v3) Kamera-Feld: hier erscheint das Kamerabild (Blinker-Seitenblick, Heck) statt der Leiste ueber das
     * ganze Bild. Wie das App-Fenster: hoechstens eines, mindestens {@link #KAMERA_MIN_BREITE} x {@link #KAMERA_MIN_HOEHE},
     * ueberdeckt es die Geschwindigkeit, faellt es weg ({@code kamera_tempo}).
     */
    static void kameraPruefen(List<JSONObject> el, List<String> warn) throws Exception {
        int k = -1;
        for (int i = 0; i < el.size(); i++) {
            if (!"kamera".equals(el.get(i).optString("typ"))) continue;
            if (k < 0) { k = i; continue; }
            el.remove(i--);
            if (!warn.contains("kamera_einmal")) warn.add("kamera_einmal");
        }
        if (k < 0) return;
        JSONObject a = el.get(k);
        int b = a.getInt("b"), h = a.getInt("h");
        if (b < KAMERA_MIN_BREITE || h < KAMERA_MIN_HOEHE) {
            int nb = Math.max(b, KAMERA_MIN_BREITE), nh = Math.max(h, KAMERA_MIN_HOEHE);
            int cx = a.getInt("x") + b / 2, cy = a.getInt("y") + h / 2;
            a.put("b", nb).put("h", nh);
            a.put("x", klemme(cx - nb / 2, 0, BREITE - nb)).put("y", klemme(cy - nh / 2, 0, HOEHE - nh));
            warn.add("kamera_groesse");
        }
        for (JSONObject t : el) {
            if (!istTempo(t) || !ueberlappt(a, t)) continue;
            el.remove(a);
            warn.add("kamera_tempo");
            return;
        }
    }

    /** Optionale Farbe: nur wenn gueltig gesetzt, sonst weg (ungueltig = Warnung farbe_ungueltig). */
    private static void wahlfarbe(JSONObject r, JSONObject e, String k, List<String> warn) throws Exception {
        if (!r.has(k)) return;
        String v = r.optString(k, "");
        if (FARBE.matcher(v).matches()) e.put(k, v.toUpperCase(Locale.ROOT));
        else if (!warn.contains("farbe_ungueltig")) warn.add("farbe_ungueltig");
    }

    private static void skalaPruefen(JSONObject r, JSONObject e) throws Exception {
        int[] s = skala(e.getString("wert"));
        int min = klemme(ganz(r, "min", s[0]), -1000, 1000), max = klemme(ganz(r, "max", s[1]), -1000, 1000);
        if (max <= min) { min = s[0]; max = s[1]; }
        e.put("min", min).put("max", max);
    }

    /**
     * Farben der Flaeche hinter dem Mittelpunkt von Element i: die oberste deckende Form darunter, sonst der
     * Hintergrund. Mit eigenem Bild: Hintergrundfarbe mit Schleier ueber Schwarz und ueber Weiss (beide Grenzen).
     */
    static List<String> dahinter(List<JSONObject> el, int i, JSONObject hg, boolean bild) throws Exception {
        JSONObject e = el.get(i);
        double cx = e.getInt("x") + e.getInt("b") / 2.0, cy = e.getInt("y") + e.getInt("h") / 2.0;
        for (int j = i - 1; j >= 0; j--) {
            JSONObject f = el.get(j);
            String typ = f.getString("typ");
            if (!"flaeche".equals(typ) && !"verlauf".equals(typ) && !"karte".equals(typ)) continue;
            int x = f.getInt("x"), y = f.getInt("y"), b = f.getInt("b"), h = f.getInt("h");
            if (cx < x || cx > x + b || cy < y || cy > y + h) continue;
            if ("karte".equals(typ)) return karteSchleier(el, j, hg);
            if ("flaeche".equals(typ)) return Collections.singletonList(f.getString("farbe"));
            double t = "senkrecht".equals(f.getString("richtung")) ? (cy - y) / h : (cx - x) / b;
            return Collections.singletonList(mische(f.getString("farbe"), f.getString("farbe2"), t));
        }
        if ("kombi".equals(hg.optString("form")) && !imKombi(cx, cy)) return Collections.singletonList("#000000");
        String grund = hg.getString("farbe");
        if ("verlauf".equals(hg.getString("art"))) {
            double t = "waagrecht".equals(hg.getString("richtung")) ? cx / BREITE : cy / HOEHE;
            grund = mische(hg.getString("farbe"), hg.getString("farbe2"), t);
        }
        if (!bild) return Collections.singletonList(grund);
        return Arrays.asList(mische("#000000", grund, SCHLEIER), mische("#FFFFFF", grund, SCHLEIER));
    }

    /**
     * 0.1.43.9 (T3): Kartenbild im Kasten. Seit 0.1.43.16 liegt es nur unter dem schwaecheren {@link #SCHLEIER_KARTE};
     * dafuer steht alles mit Information darauf (Route, Auto, Namensnennung, Elemente ueber der Karte) auf einer eigenen
     * Unterlage in der Farbe der Flaeche dahinter (Seite {@code karteUnterlage}). Geprueft wird gegen genau diese Unterlage.
     */
    static List<String> karteSchleier(List<JSONObject> el, int i, JSONObject hg) throws Exception {
        return Collections.singletonList(dahinter(el, i, hg, false).get(0));
    }

    static double minKontrast(String f, List<String> hinten) {
        double m = 21;
        for (String h : hinten) m = Math.min(m, TachoEigen.kontrast(f, h));
        return m;
    }

    /** Lineare Mischung von a nach b (t = 0..1), gerundet wie in der Oberflaeche. */
    static String mische(String a, String b, double t) {
        t = Math.max(0, Math.min(1, t));
        int x = Integer.parseInt(a.substring(1), 16), y = Integer.parseInt(b.substring(1), 16);
        StringBuilder s = new StringBuilder("#");
        for (int sh = 16; sh >= 0; sh -= 8) {
            int ka = (x >> sh) & 255, kb = (y >> sh) & 255;
            s.append(String.format(Locale.ROOT, "%02X", (int) Math.floor(ka + (kb - ka) * t + 0.5)));
        }
        return s.toString();
    }

    /** Nur kleine Bilddaten JPEG/PNG mit passender Kennung, nie ein Pfad oder eine Adresse. */
    static boolean bildOk(String s) {
        if (s == null || s.length() > MAX_BILD || !BILD.matcher(s).matches()) return false;
        try {
            byte[] d = java.util.Base64.getDecoder().decode(s.substring(s.indexOf(',') + 1));
            if (s.startsWith("data:image/jpeg"))
                return d.length > 3 && (d[0] & 255) == 0xFF && (d[1] & 255) == 0xD8 && (d[2] & 255) == 0xFF;
            return d.length > 8 && (d[0] & 255) == 0x89 && d[1] == 'P' && d[2] == 'N' && d[3] == 'G';
        } catch (IllegalArgumentException x) {
            return false;
        }
    }

    private static String farbe(JSONObject r, String k, String sonst, List<String> warn) {
        String v = r == null ? "" : r.optString(k, "");
        if (FARBE.matcher(v).matches()) return v.toUpperCase(Locale.ROOT);
        if (r != null && r.has(k) && !warn.contains("farbe_ungueltig")) warn.add("farbe_ungueltig");
        return sonst;
    }

    private static int ganz(JSONObject r, String k, int sonst) {
        Object v = r.opt(k);
        if (!(v instanceof Number)) return sonst;
        double d = ((Number) v).doubleValue();
        if (Double.isNaN(d) || Double.isInfinite(d)) return sonst;
        return (int) Math.max(-100000, Math.min(100000, Math.round(d)));
    }

    static int klemme(int v, int min, int max) { return v < min ? min : v > max ? max : v; }

    private static String wahl(String v, List<String> erlaubt, String sonst) {
        String s = v == null ? "" : v.trim().toLowerCase(Locale.ROOT);
        return erlaubt.contains(s) ? s : sonst;
    }
}
