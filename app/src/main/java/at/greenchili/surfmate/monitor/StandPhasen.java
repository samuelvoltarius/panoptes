package at.greenchili.surfmate.monitor;

/**
 * 0.1.43.57 „Wohin ging der Strom im Stand?“: merkt sich, WAS im Stand gerade lief und wie voll der Akku dabei war. Rein,
 * ohne eigene Abfragen: gerufen aus dem vorhandenen 15-s-Takt des Kamera-Daemons, mit Werten, die dort schon vorliegen.
 *
 * <p>Zu jedem Zeitpunkt gilt genau eine Phase ({@link #klasse}). Gleiche aufeinander folgende Takte bilden einen Abschnitt
 * {von, bis, Phase, kWh am Anfang, kWh am Ende}; ausgewertet wird er in {@link StandAufteilung}. Geschrieben wird nur am
 * Ende eines Abschnitts und sonst alle {@link #SCHREIB_MS}.
 *
 * <p><b>Lücken werden nicht geraten:</b> Fehlen Takte, war das Gerät belegt im Tiefschlaf (Laufzeit lief, Wachzeit stand)
 * und lief davor keine Klima, dann zählt die Lücke als {@link #RUHE}. Sonst (Neustart, Dienst aus, Uhr gesprungen) bleibt
 * sie leer und erscheint später als „nicht zuzuordnen“.
 */
public final class StandPhasen {

    /** Camping, Tiermodus oder Fernklima. */
    public static final String KLIMA = "klima";
    /** Wächter scharf, seine Kamera läuft. */
    public static final String WAECHTER = "waechter";
    /** Kamera läuft ohne Wächter (Live-Bild, Aufnahme). */
    public static final String KAMERA = "kamera";
    /** Wach gehalten ohne Kamera (Fernzugriff, Telegram, Smarthome, Kopplung, Update). */
    public static final String WACH = "wach";
    /** Nichts von Panoptes braucht das Gerät wach. */
    public static final String RUHE = "ruhe";

    /** Größerer Abstand zwischen zwei Takten = Lücke. */
    static final long MAX_TAKT_MS = 60_000L;
    static final long SCHREIB_MS = 10 * 60_000L;
    /** Kürzere Abschnitte werden nicht gespeichert (kein Flattern in der Datenbank). */
    static final long MIN_ABSCHNITT_MS = 60_000L;
    /** So weit dürfen Wanduhr und Laufzeit auseinanderlaufen, sonst wurde die Uhr gestellt. */
    static final long UHR_SPRUNG_MS = 2 * 60_000L;
    /** Anteil der Lücke, den das Gerät geschlafen haben muss. */
    static final double SCHLAF_ANTEIL = 0.8;

    /** Speicher. {@code id <= 0} = neu anlegen; Rückgabe = Kennung oder -1 (nicht gespeichert). */
    public interface Ablage {
        long schreibe(long id, long von, long bis, String klasse, Double kwhVon, Double kwhBis);
    }

    private final Ablage ablage;
    private boolean offen;
    private long id, von, geschriebenMs;
    private String klasse;
    private Double kwhVon;
    private long letztWand, letztLauf, letztWach;
    private Double letztKwh;

    public StandPhasen(Ablage ablage) {
        this.ablage = ablage;
    }

    /** Genau eine Phase; bei mehreren gilt der größte Verbraucher. */
    public static String klasse(boolean klima, boolean waechter, boolean kamera, boolean wach) {
        return klima ? KLIMA : waechter ? WAECHTER : kamera ? KAMERA : wach ? WACH : RUHE;
    }

    /**
     * Ein Takt.
     *
     * @param wand   Wanduhr ({@code currentTimeMillis})
     * @param lauf   Laufzeit einschließlich Tiefschlaf ({@code elapsedRealtime})
     * @param wach   Wachzeit ohne Tiefschlaf ({@code uptimeMillis})
     * @param accAus true/false nur, wenn belegt; null = unbekannt (Takt zählt nicht)
     * @param kwh    zuletzt gelesene Restenergie, ≤ 0 oder NaN = unbekannt
     */
    public synchronized void takt(long wand, long lauf, long wach, Boolean accAus, String phase, double kwh) {
        if (accAus == null) return;
        Double k = Double.isNaN(kwh) || Double.isInfinite(kwh) || kwh <= 0 ? null : kwh;
        if (offen) {
            long dLauf = lauf - letztLauf, dWand = wand - letztWand;
            boolean uhrOk = dLauf >= 0 && Math.abs(dWand - dLauf) <= UHR_SPRUNG_MS && dWand >= 0;
            if (!uhrOk) {
                beende(letztWand, letztKwh);
            } else if (dLauf > MAX_TAKT_MS) {
                double schlaf = dLauf - Math.max(0L, wach - letztWach);
                boolean geschlafen = accAus && schlaf >= SCHLAF_ANTEIL * dLauf && !KLIMA.equals(klasse);
                if (!geschlafen) {
                    beende(letztWand, letztKwh);
                } else if (!RUHE.equals(klasse)) {
                    long ab = letztWand;
                    Double kAb = letztKwh;
                    beende(ab, kAb);
                    beginne(ab, RUHE, kAb);
                }
            }
        }
        if (!accAus) {
            if (offen) beende(wand, k);
            return;
        }
        if (offen && !klasse.equals(phase)) beende(wand, k);
        if (!offen) beginne(wand, phase, k);
        letztWand = wand;
        letztLauf = lauf;
        letztWach = wach;
        letztKwh = k;
        if (wand - geschriebenMs >= SCHREIB_MS) {
            schreibe(wand, k);
            geschriebenMs = wand;
        }
    }

    private void beginne(long ab, String phase, Double k) {
        offen = true;
        id = 0L;
        von = ab;
        geschriebenMs = ab;
        klasse = phase;
        kwhVon = k;
    }

    private void beende(long bis, Double k) {
        schreibe(bis, k);
        offen = false;
    }

    private void schreibe(long bis, Double k) {
        if (bis - von < MIN_ABSCHNITT_MS) return;
        long neu = ablage.schreibe(id, von, bis, klasse, kwhVon, k);
        if (neu > 0) id = neu;
    }
}
