package at.greenchili.surfmate.tacho;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * 0.1.43.28 (Tacho-Ausbau, Punkt 2): Warnhervorhebung OHNE Blinken.
 *
 * <p>Ein Wert wechselt bei Grenzueberschreitung statisch auf eine Warnfarbe und bekommt ein Zeichen (die Seite
 * {@code tacho-designs.js} zeichnet das). Kein Ton, keine Animation, hoechstens eine Hinweiszeile. BYD-Warnleuchten
 * werden nie nachgebildet; die Oberflaeche sagt ausdruecklich „Ersetzt keine BYD-Warnung“.
 *
 * <ul>
 *   <li>{@code reifen}: ein Rad unter der eingestellten Grenze ({@link TachoOptionen#reifenBar}) oder mehr als
 *       {@link #REIFEN_ABWEICHUNG} bar unter dem Mittel der anderen (mindestens zwei andere bekannt).</li>
 *   <li>{@code akku}: unter {@link #AKKU_GRENZE} %.</li>
 *   <li>{@code tempo}: mehr als {@link #TEMPO_TOLERANZ} km/h ueber einem gueltigen Tempolimit (ohne Limit nie).</li>
 * </ul>
 * <b>Hysterese:</b> Eine Warnung geht erst an, wenn die Bedingung {@link #HYSTERESE_MS} lang ununterbrochen gilt, und
 * erst wieder aus, wenn sie so lang ununterbrochen nicht gilt. Ein kurzer Messausreisser schaltet also nichts.
 */
public final class TachoWarnung {

    public static final long HYSTERESE_MS = 10_000L;
    public static final double REIFEN_ABWEICHUNG = 0.3;
    public static final int AKKU_GRENZE = 15;
    public static final int TEMPO_TOLERANZ = 5;
    public static final String REIFEN = "reifen", AKKU = "akku", TEMPO = "tempo";
    /** Reihenfolge fuer die eine Hinweiszeile. */
    static final String[] REIHE = {REIFEN, TEMPO, AKKU};

    /** Zustand einer Warnung mit Hysterese. */
    static final class Schalter {
        boolean an;
        long seit = -1;

        /** Rohe Bedingung zum Zeitpunkt jetzt; Ergebnis = gezeigter Zustand. */
        boolean schritt(boolean roh, long jetzt) {
            if (roh == an) { seit = -1; return an; }
            if (seit < 0 || jetzt < seit) seit = jetzt;
            if (jetzt - seit >= HYSTERESE_MS) { an = roh; seit = -1; }
            return an;
        }
    }

    private final Schalter reifen = new Schalter(), akku = new Schalter(), tempo = new Schalter();

    /** Welche Raeder sind niedrig (rein)? Unbekannte Raeder ({@code NaN}) zaehlen nie. */
    static boolean[] raederNiedrig(double[] bar, double grenze) {
        boolean[] r = new boolean[4];
        if (bar == null || bar.length != 4) return r;
        for (int i = 0; i < 4; i++) {
            if (Double.isNaN(bar[i])) continue;
            if (bar[i] < grenze) { r[i] = true; continue; }
            double summe = 0;
            int n = 0;
            for (int j = 0; j < 4; j++) if (j != i && !Double.isNaN(bar[j])) { summe += bar[j]; n++; }
            if (n >= 2 && bar[i] < summe / n - REIFEN_ABWEICHUNG - 1e-9) r[i] = true;
        }
        return r;
    }

    static boolean einer(boolean[] b) {
        for (boolean x : b) if (x) return true;
        return false;
    }

    static boolean akkuNiedrig(double soc) { return !Double.isNaN(soc) && soc > 0 && soc < AKKU_GRENZE; }

    static boolean zuSchnell(double kmh, int limit) {
        return limit > 0 && !Double.isNaN(kmh) && kmh > limit + TEMPO_TOLERANZ;
    }

    /**
     * Ein Takt. Abgeschaltete Warnungen sind sofort aus (kein Nachlauf). Ergebnis
     * {@code {reifen, akku, tempo, raeder:[4], hinweis}}; {@code hinweis} = erste aktive Warnung oder "".
     */
    synchronized JSONObject schritt(double[] reifenBar, double soc, double kmh, int limit, TachoOptionen o, long jetzt)
            throws Exception {
        boolean[] raeder = raederNiedrig(reifenBar, o.reifenBar);
        boolean r = o.warnReifen && reifen.schritt(einer(raeder), jetzt);
        boolean a = o.warnAkku && akku.schritt(akkuNiedrig(soc), jetzt);
        boolean t = o.warnTempo && tempo.schritt(zuSchnell(kmh, limit), jetzt);
        if (!o.warnReifen) reifen.an = false;
        if (!o.warnAkku) akku.an = false;
        if (!o.warnTempo) tempo.an = false;
        JSONArray ra = new JSONArray();
        for (boolean x : raeder) ra.put(r && x);
        String hinweis = r ? REIFEN : t ? TEMPO : a ? AKKU : "";
        return new JSONObject().put(REIFEN, r).put(AKKU, a).put(TEMPO, t).put("raeder", ra).put("hinweis", hinweis);
    }

    private static final TachoWarnung KERN = new TachoWarnung();

    /** Gemeinsamer Zustand im Kern (eine Ansicht fragt im 250-ms-Takt). */
    static JSONObject kern(double[] reifenBar, double soc, double kmh, int limit, TachoOptionen o, long jetzt) throws Exception {
        return KERN.schritt(reifenBar, soc, kmh, limit, o, jetzt);
    }
}
