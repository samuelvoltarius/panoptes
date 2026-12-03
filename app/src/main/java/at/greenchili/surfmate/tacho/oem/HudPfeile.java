package at.greenchili.surfmate.tacho.oem;

/**
 * 0.1.43.28 (DashCast Nr. 6, Alfreds Entscheidung 03.12. „wie DashCast bauen“): Abbiegepfeile der Panoptes-Navigation
 * bzw. von Google/Waze ins Windschutzscheiben-HUD und die Kombi-Navi-Felder ueber das BYD-Fahrzeug-SDK
 * ({@link HudSdkSchreiber}). <b>Inoffiziell, nutzt einen nicht freigegebenen BYD-Weg, auf eigenes Risiko.</b>
 *
 * <p>Schutzauflagen (Koordination, nicht verhandelbar):
 * <ol>
 *   <li><b>Gate:</b> nur DiLink 3 ohne Android Automotive, nur wenn der genaue Hardware-Schluessel des Autos in der
 *       Kohorten-Liste steht ({@code TachoKohorte.inListe()}), nur mit eigenem Schalter {@link #SCHALTER}
 *       (Standard AUS). Sonst wird nichts geschrieben.</li>
 *   <li><b>Wrapper eng:</b> der Rechte-Wrapper lebt nur in {@link HudSdkSchreiber}.</li>
 *   <li><b>HUD-Schalter:</b> nur beim Navi-Start und nur, wenn er aus war; der vorherige Zustand wird gemerkt und beim
 *       Ende bzw. Ausschalten zurueckgestellt. Ist der Zustand nicht lesbar, bleibt der Schalter unberuehrt.</li>
 *   <li><b>Fehler:</b> jede Ausnahme oder Ablehnung des SDK = sofort aus (einmal aufraeumen, kein Wiederholen);
 *       danach gesperrt, bis der Nutzer den Schalter aus- und wieder einschaltet. Der Notknopf
 *       („Zurueck zur BYD-Anzeige“ bzw. „Tacho wieder normal“) beendet die Ausgabe ebenfalls ({@link #notAus}).</li>
 *   <li><b>Begrenzt:</b> nur Navi-Register, hoechstens ein Schreibvorgang je {@link #MIN_ABSTAND_MS}, nur geaenderte Werte,
 *       Lebenszeichen hoechstens alle {@link #LEBENSZEICHEN_MS}.</li>
 *   <li>Kein Test am echten Auto ohne Alfreds eigenes Wort.</li>
 * </ol>
 * Pfeil-Symbole: eigene Zuordnung der Panoptes-Manoever auf die 49 BYD-HUD-Symbole (Liste nach DashCast/OpenBYD);
 * Kreisverkehr fuer Rechtsverkehr (gegen den Uhrzeigersinn). Im Zweifel geradeaus, nie eine erfundene Richtung.
 */
public final class HudPfeile {

    /** Schalter in der Sektion {@code navMap}, Standard aus. */
    public static final String SCHALTER = "hudPfeile";
    public static final long MIN_ABSTAND_MS = 500L;
    public static final long LEBENSZEICHEN_MS = 2_000L;

    /** Schreibweg (im Test ersetzt). */
    interface Schreiber {
        int zahl(int register, int wert) throws Exception;
        int bytes(int register, byte[] wert) throws Exception;
        int hudSchalter(int wert) throws Exception;
        int hudSchalterLesen();
    }

    /** Gate (im Test ersetzt): Schalter an? Plattform DiLink 3 ohne AAOS und Kohorte in der Liste? */
    interface Gate {
        boolean schalter();
        boolean plattformUndKohorte();
    }

    private final Schreiber s;
    private final Gate gate;
    private boolean aktiv, gesperrt, schalterZurueck;
    private long letzterSchreib = -1, letztesZeichen = -1, letzterFrame = -1;
    private int lSymbol = Integer.MIN_VALUE, lDist = Integer.MIN_VALUE, lRest = Integer.MIN_VALUE, lStd = -1, lMin = -1;
    private String grund = "aus";

    HudPfeile(Schreiber s, Gate gate) {
        this.s = s;
        this.gate = gate;
    }

    /** Manoever (Panoptes-Zaehlung wie {@link OemTurnIcon}) → BYD-HUD-Symbol 1..49. */
    static int symbol(int typ, int ausfahrt) {
        switch (typ) {
            case 4: case 5: case 6: return 48;                               // Ziel
            case 9: case 18: case 20: case 23: case 37: return 5;            // leicht rechts / Ausfahrt rechts
            case 10: case 19: case 21: case 24: case 38: return 3;           // leicht links / Ausfahrt links
            case 11: return 2;                                               // rechts
            case 15: return 1;                                               // links
            case 12: return 8;                                               // scharf rechts
            case 16: return 7;                                               // scharf links
            case 13: return 10;                                              // wenden rechts
            case 14: return 9;                                               // wenden links
            case 26: return ausfahrt >= 1 && ausfahrt <= 10 ? 24 + ausfahrt : 11;  // Kreisverkehr, n-te Ausfahrt
            default: return 11;                                              // geradeaus
        }
    }

    /** Ein Navi-Takt. Ergebnis: true = geschrieben oder unveraendert, false = nichts (Gate zu oder gesperrt). */
    synchronized boolean frame(int typ, int distanz, int restMeter, int restSek, int ausfahrt, boolean mitRest, long jetzt) {
        if (!gate.schalter()) {
            gesperrt = false;   // Aus- und wieder Einschalten hebt eine Fehlersperre auf
            if (aktiv) stopp("schalter_aus");
            grund = "aus";
            return false;
        }
        if (gesperrt) { grund = "fehler_gesperrt"; return false; }
        if (!gate.plattformUndKohorte()) {
            if (aktiv) stopp("gate");
            grund = "nicht_freigegeben";
            return false;
        }
        letzterFrame = jetzt;
        if (letzterSchreib >= 0 && jetzt - letzterSchreib < MIN_ABSTAND_MS && jetzt >= letzterSchreib) return true;
        try {
            if (!aktiv) start();
            int sym = symbol(typ, ausfahrt);
            boolean geschrieben = false;
            if (sym != lSymbol || distanz != lDist) {
                pruef(s.zahl(HudSdkSchreiber.GUIDE_SIMPLE, sym));
                pruef(s.zahl(HudSdkSchreiber.FRONT_CROSSING_DIST, distanz));
                lSymbol = sym;
                lDist = distanz;
                geschrieben = true;
            }
            if (mitRest) {
                int min = restSek / 60, std = Math.min(min / 60, 254);
                min = min % 60;
                if (restMeter != lRest || std != lStd || min != lMin) {
                    pruef(s.zahl(HudSdkSchreiber.NAVI_MILEAGE, restMeter));
                    pruef(s.zahl(HudSdkSchreiber.NAVI_HOUR, std));
                    pruef(s.zahl(HudSdkSchreiber.NAVI_MINUTE, min));
                    pruef(s.zahl(HudSdkSchreiber.NAVI_REMAINING_SEC, 0));
                    lRest = restMeter;
                    lStd = std;
                    lMin = min;
                    geschrieben = true;
                }
            }
            if (letztesZeichen < 0 || jetzt - letztesZeichen >= LEBENSZEICHEN_MS || jetzt < letztesZeichen) {
                pruef(s.zahl(HudSdkSchreiber.NAVI_STATUS, HudSdkSchreiber.NAVI_STATUS_AKTIV));
                letztesZeichen = jetzt;
                geschrieben = true;
            }
            if (geschrieben) letzterSchreib = jetzt;
            grund = "aktiv";
            return true;
        } catch (Throwable t) {
            fehler();
            return false;
        }
    }

    private void start() throws Exception {
        aktiv = true;
        int vorher = s.hudSchalterLesen();
        // Nur einschalten, wenn er sicher aus war; dann am Ende wieder aus. Unbekannt = nicht anfassen.
        if (vorher == HudSdkSchreiber.HUD_AUS) {
            pruef(s.hudSchalter(HudSdkSchreiber.HUD_AN));
            schalterZurueck = true;
        }
        pruef(s.zahl(HudSdkSchreiber.NAVI_STATUS, HudSdkSchreiber.NAVI_STATUS_AKTIV));
    }

    private static void pruef(int rc) throws Exception {
        if (rc != 0) throw new IllegalStateException("SDK lehnt ab: " + rc);
    }

    /** Fehler: einmal aufraeumen, dann gesperrt bis zum Aus/Ein des Schalters. Nie in Schleife. */
    private void fehler() {
        gesperrt = true;
        grund = "fehler_gesperrt";
        stopp("fehler");
    }

    /** Navigation zu Ende (Ende-Meldung, Waechter, Schalter, Notknopf). Jeder Schritt einmal, Fehler werden geschluckt. */
    synchronized void stopp(String warum) {
        if (aktiv) {
            versuch(() -> s.zahl(HudSdkSchreiber.NAVI_STATUS, HudSdkSchreiber.NAVI_STATUS_AUS));
            versuch(() -> s.zahl(HudSdkSchreiber.GUIDE_SIMPLE, 0));
            versuch(() -> s.zahl(HudSdkSchreiber.FRONT_CROSSING_DIST, -1));
            versuch(() -> s.bytes(HudSdkSchreiber.NEXT_PATHNAME, new byte[0]));
            versuch(() -> s.zahl(HudSdkSchreiber.NAVI_MILEAGE, -1));
            versuch(() -> s.zahl(HudSdkSchreiber.NAVI_HOUR, 0));
            versuch(() -> s.zahl(HudSdkSchreiber.NAVI_MINUTE, 0));
            versuch(() -> s.zahl(HudSdkSchreiber.NAVI_REMAINING_SEC, 0));
        }
        if (schalterZurueck) versuch(() -> s.hudSchalter(HudSdkSchreiber.HUD_AUS));
        schalterZurueck = false;
        aktiv = false;
        letzterSchreib = -1;
        letztesZeichen = -1;
        lSymbol = lDist = lRest = Integer.MIN_VALUE;
        lStd = lMin = -1;
        if (!gesperrt) grund = "beendet:" + warum;
    }

    private interface Schritt { int lauf() throws Exception; }

    private static void versuch(Schritt x) {
        try { x.lauf(); } catch (Throwable ignored) { }
    }

    synchronized boolean aktiv() { return aktiv; }

    /** Waechter: ohne neuen Frame seit {@code staleMs} beenden (Navi-App beendet, abgestuerzt …). */
    synchronized void pruefeAlter(long jetzt, long staleMs) {
        if (aktiv && letzterFrame >= 0 && (jetzt - letzterFrame >= staleMs || jetzt < letzterFrame)) stopp("stale");
    }

    static void waechter(long jetzt, long staleMs) {
        HudPfeile k = kern;
        if (k != null) k.pruefeAlter(jetzt, staleMs);
    }

    synchronized String grund() { return grund; }

    // ------------------------------------------------------------ Kern (Daemon)

    private static volatile HudPfeile kern;

    static HudPfeile kern() {
        HudPfeile k = kern;
        if (k == null) {
            synchronized (HudPfeile.class) {
                if (kern == null) kern = new HudPfeile(new HudSdkSchreiber(at.greenchili.surfmate.daemon.DaemonBootstrap.context()),
                        new LiveGate());
                k = kern;
            }
        }
        return k;
    }

    /** Notknopf / „Tacho wieder normal“ / „Zurueck zur BYD-Anzeige“: HUD-Ausgabe sofort beenden. */
    public static void notAus(String warum) {
        HudPfeile k = kern;
        if (k != null) k.stopp(warum);
    }

    /** Stand fuer die Oberflaeche: {schalter, aktiv, grund}. Nur lesen. */
    public static org.json.JSONObject stand() throws org.json.JSONException {
        HudPfeile k = kern;
        return new org.json.JSONObject().put("schalter", new LiveGate().schalter())
                .put("aktiv", k != null && k.aktiv()).put("grund", k == null ? "aus" : k.grund());
    }

    static final class LiveGate implements Gate {
        private long zeit;
        private boolean wert;

        @Override
        public boolean schalter() {
            try {
                org.json.JSONObject nav = at.greenchili.surfmate.config.UnifiedConfigManager.loadConfig().optJSONObject("navMap");
                return nav != null && nav.optBoolean(SCHALTER, false);
            } catch (Throwable t) {
                return false;
            }
        }

        /** DiLink 3 (Plattformurteil), kein Android Automotive (API <= 29), Hardware-Schluessel in der Kohorten-Liste. */
        @Override
        public synchronized boolean plattformUndKohorte() {
            long jetzt = android.os.SystemClock.elapsedRealtime();
            if (zeit != 0 && jetzt - zeit < 10 * 60_000L) return wert;
            boolean ok = false;
            try {
                org.json.JSONObject p = at.greenchili.surfmate.tacho.TachoFaehigkeit.bewerte(
                        at.greenchili.surfmate.tacho.TachoFaehigkeit.erhebe()).optJSONObject("plattform");
                ok = dilink3OhneAaos(p == null ? "" : p.optString("dilink", ""), android.os.Build.VERSION.SDK_INT)
                        && at.greenchili.surfmate.tacho.TachoKohorte.inListe();
            } catch (Throwable ignored) { }
            wert = ok;
            zeit = jetzt;
            return ok;
        }
    }

    static boolean dilink3OhneAaos(String dilink, int api) { return "3".equals(dilink) && api <= 29; }
}
