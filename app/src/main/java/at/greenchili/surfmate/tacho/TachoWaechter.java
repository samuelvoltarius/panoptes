package at.greenchili.surfmate.tacho;

import org.json.JSONObject;

/**
 * 0.1.43.30: Waechter- bzw. Diebstahl-Meldung im Panoptes-Tacho: „Waehrend du weg warst: n Aufnahmen“.
 *
 * <p>Quelle ist dieselbe Entscheidung wie die Rueckkehr-Karte am Mittelbildschirm ({@code ParkingController.zeigeRueckkehr},
 * {@code RueckkehrKarte.Art.AUFNAHMEN}): Zahl der Waechter-Aufnahmen der letzten Parkphase, dazu, wie oft die
 * Bildschirm-Abschreckung lief ({@code AbschreckungZaehler}), und die erste Aufnahme als Vorschaubild.
 * <ul>
 *   <li>Gilt {@link #ZEIGEN_MS} ab dem Einsteigen, danach weg (eine neue Parkphase ersetzt sie).</li>
 *   <li>Fahrerdisplay (Dual-OS, Element {@code waechter} im eigenen Design): Zahl und Zeichen jederzeit, ruhig, ohne Blinken.
 *       Das Vorschaubild nur in P (Ansicht zeigt es nur in P).</li>
 *   <li>Mittelbildschirm (z. B. Dolphin Surf): Rueckkehr-Karte mit Vorschaubild, dazu Element bzw. Hinweiszeile in der
 *       Mitte-Ansicht.</li>
 * </ul>
 * Kein Ort, kein Dateiname im Bild; das Bild geht als data-URL an die Ansicht (die WebView laedt nichts aus dem Netz),
 * nur einmal je Meldung. Nie Hupe, Licht oder Alarm.
 */
public final class TachoWaechter {

    /** So lange nach dem Einsteigen bleibt die Meldung im Tacho. */
    public static final long ZEIGEN_MS = 20 * 60_000L;
    /** Groesstes Vorschaubild (Bytes JPEG); groessere bleiben weg. */
    static final int MAX_BILD = 96_000;

    /** Unveraenderliche Meldung einer Parkphase. */
    static final class Meldung {
        final int anzahl, abschreckungen;
        final String aufnahmeId, stand;
        final long ms;
        volatile String bild;

        Meldung(int anzahl, int abschreckungen, String aufnahmeId, long ms) {
            this.anzahl = anzahl;
            this.abschreckungen = Math.max(0, abschreckungen);
            this.aufnahmeId = aufnahmeId;
            this.ms = ms;
            this.stand = Long.toString(ms, 36) + "-" + anzahl;
        }
    }

    private static volatile Meldung aktuell;

    private TachoWaechter() {}

    /**
     * Neue Meldung nach einer Parkphase mit Aufnahmen. Das Vorschaubild wird im Hintergrund geladen; bis dahin zeigt
     * der Tacho nur die Zahl.
     */
    public static void merken(int anzahl, int abschreckungen, String aufnahmeId, long jetzt) {
        if (anzahl <= 0) return;
        String id = TachoKameraAnsicht.gueltigeId(aufnahmeId);
        Meldung m = new Meldung(anzahl, abschreckungen, id, jetzt);
        aktuell = m;
        if (id.isEmpty()) return;
        Thread t = new Thread(() -> {
            try {
                m.bild = dataUrl(at.greenchili.surfmate.server.RecordingsApiHandler.vorschauFuerId(id, MAX_BILD));
            } catch (Throwable ignored) { }
        }, "TachoWaechter-Bild");
        t.setDaemon(true);
        t.start();
    }

    /** Meldung verwerfen (neue Parkphase beginnt). */
    public static void vergessen() { aktuell = null; }

    /** Gilt die Meldung noch? */
    static boolean gilt(Meldung m, long jetzt) {
        return m != null && m.anzahl > 0 && jetzt >= m.ms && jetzt - m.ms < ZEIGEN_MS;
    }

    /**
     * Fuer die Ansicht: {n, abschreckung, stand, p} und {@code bild} (data-URL) nur in P und nur, wenn die Ansicht
     * diesen Stand noch nicht hat. null = nichts zeigen.
     */
    static JSONObject json(Meldung m, long jetzt, String gang, String ansichtStand) throws Exception {
        if (!gilt(m, jetzt)) return null;
        boolean p = "P".equals(gang);
        JSONObject o = new JSONObject().put("n", m.anzahl).put("abschreckung", m.abschreckungen)
                .put("stand", m.stand).put("p", p);
        String bild = m.bild;
        if (p && bild != null && !m.stand.equals(ansichtStand)) o.put("bild", bild);
        return o;
    }

    /** Kern: aktuelle Meldung fuer die Ansicht (siehe {@link #json}). */
    public static JSONObject kern(long jetzt, String gang, String ansichtStand) throws Exception {
        return json(aktuell, jetzt, gang, ansichtStand);
    }

    /** JPEG-Bytes → data-URL; nur echte JPEGs bis {@link #MAX_BILD}. */
    static String dataUrl(byte[] jpg) {
        if (jpg == null || jpg.length < 4 || jpg.length > MAX_BILD) return null;
        if ((jpg[0] & 0xFF) != 0xFF || (jpg[1] & 0xFF) != 0xD8) return null;
        return "data:image/jpeg;base64," + java.util.Base64.getEncoder().encodeToString(jpg);
    }
}
