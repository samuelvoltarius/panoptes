package at.greenchili.surfmate.reichweite;

/**
 * 0.1.43.41 Rundgang V-9b „Reicht nicht – neue Route?“ als Meldung aufs Handy.
 *
 * <p>Rein (ohne Android): entscheidet, wann die Reichweiten-Prüfung ({@link RangeWatchDienst}) einmal eine Meldung
 * über den vorhandenen Weg {@code NotificationBus} → Handy-Push (Kategorie {@link #KATEGORIE}) schickt. Am Auto
 * selbst zeigt weiter das Band; ins Navi geht nie etwas automatisch (Regel A+). Die Meldung trägt kein Ort, keine
 * Position, nur den Namen des nächsten Stopps bzw. Ziels und die geschätzte Ankunft in Prozent.
 * <ul>
 *   <li>erst, wenn „Reicht nicht“ {@link #STABIL_MS} ohne Unterbrechung gilt (kein Flackern an der Grenze),</li>
 *   <li>je Route (Plan-Kennung) einmal; dieselbe Route erst wieder, wenn sie dazwischen gereicht hat und
 *       {@link #PAUSE_MS} vergangen sind,</li>
 *   <li>neue Route (andere Kennung) setzt alles zurück.</li>
 * </ul>
 * Abschalten über die Meldungs-Seite (Thema „Reicht nicht“, Kategorie {@link #KATEGORIE}).
 */
public final class ReichtNichtMeldung {

    public static final String KATEGORIE = "navi.reicht_nicht";
    static final long STABIL_MS = 60_000L;
    static final long PAUSE_MS = 30 * 60_000L;

    private String route;
    private long seitMs = -1;          // seit wann ununterbrochen „Reicht nicht“
    private long gemeldetMs = -1;      // letzte Meldung für diese Route
    private boolean dazwischenOk = true;

    /** Ein Takt: true = jetzt einmal melden. */
    public boolean pruefe(long now, String routeKennung, RangeWatch.Stufe stufe) {
        String r = routeKennung == null ? "" : routeKennung;
        if (!r.equals(route)) {
            route = r;
            seitMs = -1;
            gemeldetMs = -1;
            dazwischenOk = true;
        }
        if (stufe != RangeWatch.Stufe.REICHT_NICHT) {
            seitMs = -1;
            if (stufe == RangeWatch.Stufe.PASST || stufe == RangeWatch.Stufe.KNAPP) dazwischenOk = true;
            return false;
        }
        if (seitMs < 0) seitMs = now;
        if (now - seitMs < STABIL_MS) return false;
        if (gemeldetMs >= 0 && (!dazwischenOk || now - gemeldetMs < PAUSE_MS)) return false;
        gemeldetMs = now;
        dazwischenOk = false;
        return true;
    }

    /** Fahrt vorbei oder Überwachung aus: nächstes Mal neu entscheiden. */
    public void zuruecksetzen() {
        route = null;
        seitMs = -1;
        gemeldetMs = -1;
        dazwischenOk = true;
    }

    /** Text-Quelle (im Daemon {@code Messages::text}), im Test eine Tabelle. */
    public interface Texte {
        String text(String schluessel, String rueckfall, Object... args);
    }

    /**
     * Rein: Titel und Zeile. {@code name} = nächster Stopp bzw. Ziel (aus dem eigenen Plan), {@code prognose} = geschätzte
     * Ankunft in Prozent, {@code mitVorschlag} = der Planer hat schon eine neue Route mit Ladestopp gefunden.
     */
    public static String[] text(Texte t, String name, double prognose, boolean mitVorschlag) {
        String titel = t.text("notifications.reicht_nicht_titel", "Reicht nicht – neue Route?");
        String n = name == null || name.trim().isEmpty() ? t.text("notifications.reicht_nicht_ziel", "dein Ziel") : name.trim();
        if (n.length() > 60) n = n.substring(0, 60);
        String zeile = !Double.isNaN(prognose)
                ? t.text("notifications.reicht_nicht_text", "Bis {0} reicht der Akku laut Schätzung nicht (Ankunft etwa {1} %).",
                        n, String.valueOf(Math.round(prognose)))
                : t.text("notifications.reicht_nicht_text_ohne", "Bis {0} reicht der Akku laut Schätzung nicht.", n);
        zeile += " " + (mitVorschlag
                ? t.text("notifications.reicht_nicht_vorschlag", "Eine neue Route mit Ladestopp liegt bereit: im Auto unter Navi übernehmen.")
                : t.text("notifications.reicht_nicht_neu", "Im Auto unter Navi neu planen."));
        return new String[] {titel, zeile};
    }
}
