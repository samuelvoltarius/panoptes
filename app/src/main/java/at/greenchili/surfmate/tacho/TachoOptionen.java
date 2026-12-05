package at.greenchili.surfmate.tacho;

import org.json.JSONObject;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * 0.1.43.28 (Tacho-Ausbau): Einstellungen der neuen Tacho-Funktionen, alle in der Sektion {@link TachoNaviApp#SEKTION}.
 *
 * <ul>
 *   <li>Warnhervorhebung ({@link TachoWarnung}) je Warnung abschaltbar, Standard an; Reifen-Grenze in bar.</li>
 *   <li>Panoptes-Tacho am Mittelbildschirm ({@code TachoMitteActivity}): Standard AUS, ebenso „nach der Zündung zeigen“.</li>
 *   <li>Kartenstil im Tacho-Kasten: {@code auto} (Sonnenstand, {@link TachoNacht}), {@code tag}, {@code nacht}.</li>
 *   <li>0.1.43.30 (Navi im Tacho): {@link #NAVI_FREMD} Abbiegehinweise aus Google Maps/Waze in der Tacho-Ansicht und
 *       {@link #BLITZER} Blitzer-Hinweis im Tacho, beide Standard AUS.</li>
 *   <li>0.1.43.30 Waechter-Hinweis ({@link TachoWaechter}): ruhige Zeile „Waehrend du weg warst: n Aufnahmen“ in jedem
 *       Design, nur in P und nur nach einer Parkphase mit Aufnahmen. Standard an (zeigt nur Gespeichertes, im Stand),
 *       abschaltbar.</li>
 * </ul>
 * Lesen und Pruefen sind rein ({@link #aus(JSONObject)}, {@link #pruefen(JSONObject)}); geschrieben wird nur ueber
 * {@code UnifiedConfigManager.updateValues}.
 */
public final class TachoOptionen {

    public static final String WARN_REIFEN = "warnReifen", WARN_AKKU = "warnAkku", WARN_TEMPO = "warnTempo",
            WARN_REIFEN_BAR = "warnReifenBar", MITTE_AN = "mitteAn", MITTE_ZUENDUNG = "mitteNachZuendung",
            KARTE_STIL = "karteStil", NAVI_FREMD = "naviFremd", BLITZER = "blitzerAnzeigen", WAECHTER_HINWEIS = "waechterHinweis";
    public static final String STIL_AUTO = "auto", STIL_TAG = "tag", STIL_NACHT = "nacht";
    public static final double REIFEN_BAR_STANDARD = 2.0, REIFEN_BAR_MIN = 1.5, REIFEN_BAR_MAX = 3.5;

    public final boolean warnReifen, warnAkku, warnTempo, mitteAn, mitteNachZuendung;
    /** 0.1.43.30: Maps/Waze-Hinweise im Tacho, Blitzer im Tacho (beide Standard aus). */
    public final boolean naviFremd, blitzer;
    /** 0.1.43.30: Waechter-Hinweiszeile (Standard an). */
    public final boolean waechterHinweis;
    public final double reifenBar;
    public final String karteStil;

    private TachoOptionen(boolean warnReifen, boolean warnAkku, boolean warnTempo, double reifenBar,
                          boolean mitteAn, boolean mitteNachZuendung, String karteStil, boolean naviFremd, boolean blitzer, boolean waechterHinweis) {
        this.warnReifen = warnReifen;
        this.warnAkku = warnAkku;
        this.warnTempo = warnTempo;
        this.reifenBar = reifenBar;
        this.mitteAn = mitteAn;
        // Nach der Zuendung nur, wenn die Ansicht am Mittelbildschirm ueberhaupt an ist.
        this.mitteNachZuendung = mitteAn && mitteNachZuendung;
        this.karteStil = karteStil;
        this.naviFremd = naviFremd;
        this.blitzer = blitzer;
        this.waechterHinweis = waechterHinweis;
    }

    /** Aus der Sektion lesen; Unbekanntes = Standard. */
    public static TachoOptionen aus(JSONObject s) {
        if (s == null) s = new JSONObject();
        return new TachoOptionen(s.optBoolean(WARN_REIFEN, true), s.optBoolean(WARN_AKKU, true),
                s.optBoolean(WARN_TEMPO, true), bar(s.opt(WARN_REIFEN_BAR)),
                s.optBoolean(MITTE_AN, false), s.optBoolean(MITTE_ZUENDUNG, false), stil(s.optString(KARTE_STIL, "")),
                s.optBoolean(NAVI_FREMD, false), s.optBoolean(BLITZER, false),
                s.optBoolean(WAECHTER_HINWEIS, true));
    }

    public static TachoOptionen jetzt() { return aus(TachoNaviApp.sektion()); }

    static double bar(Object v) {
        if (!(v instanceof Number)) return REIFEN_BAR_STANDARD;
        double d = ((Number) v).doubleValue();
        if (Double.isNaN(d) || d < REIFEN_BAR_MIN || d > REIFEN_BAR_MAX) return REIFEN_BAR_STANDARD;
        return Math.round(d * 10) / 10.0;
    }

    static String stil(String v) {
        String s = v == null ? "" : v.trim().toLowerCase(Locale.ROOT);
        return STIL_TAG.equals(s) || STIL_NACHT.equals(s) ? s : STIL_AUTO;
    }

    public JSONObject json() throws Exception {
        return new JSONObject().put(WARN_REIFEN, warnReifen).put(WARN_AKKU, warnAkku).put(WARN_TEMPO, warnTempo)
                .put(WARN_REIFEN_BAR, reifenBar).put(MITTE_AN, mitteAn).put(MITTE_ZUENDUNG, mitteNachZuendung)
                .put(KARTE_STIL, karteStil).put(NAVI_FREMD, naviFremd).put(BLITZER, blitzer).put(WAECHTER_HINWEIS, waechterHinweis);
    }

    /**
     * Eingabe pruefen: nur bekannte Schluessel mit gueltigem Wert kommen in die Aenderung, alles andere faellt weg.
     * Ergebnis leer = nichts zu aendern.
     */
    static Map<String, Object> pruefen(JSONObject in) {
        Map<String, Object> w = new HashMap<>();
        if (in == null) return w;
        for (String k : new String[] {WARN_REIFEN, WARN_AKKU, WARN_TEMPO, MITTE_AN, MITTE_ZUENDUNG, NAVI_FREMD, BLITZER, WAECHTER_HINWEIS}) {
            Object v = in.opt(k);
            if (v instanceof Boolean) w.put(k, v);
        }
        Object b = in.opt(WARN_REIFEN_BAR);
        if (b instanceof Number) {
            double d = ((Number) b).doubleValue();
            if (!Double.isNaN(d) && d >= REIFEN_BAR_MIN && d <= REIFEN_BAR_MAX) w.put(WARN_REIFEN_BAR, Math.round(d * 10) / 10.0);
        }
        Object s = in.opt(KARTE_STIL);
        if (s instanceof String && stil((String) s).equals(((String) s).trim().toLowerCase(Locale.ROOT))) w.put(KARTE_STIL, stil((String) s));
        return w;
    }

    /** Speichern (nur gepruefte Werte). false = nichts Gueltiges oder Schreibfehler. */
    public static boolean speichern(JSONObject in) {
        Map<String, Object> w = pruefen(in);
        if (w.isEmpty()) return false;
        try {
            return at.greenchili.surfmate.config.UnifiedConfigManager.updateValues(TachoNaviApp.SEKTION, w);
        } catch (Throwable t) {
            return false;
        }
    }
}
