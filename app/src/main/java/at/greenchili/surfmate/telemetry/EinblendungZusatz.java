package at.greenchili.surfmate.telemetry;

import java.util.Locale;

/**
 * Zusatzwerte der Dashcam-Einblendung (0.1.43.30, DashArc-Abgleich): Ort/Adresse, Tempolimit, Leistung.
 * Reine Regeln ohne Android, damit der Raster-Takt in {@link OverlayBitmapRenderer} nie blockiert.
 *
 * <ul>
 *   <li><b>Leistung</b>: {@code BydVehicleData.enginePowerKw} nur, wenn der Wert frisch ist
 *       ({@link #LEISTUNG_FRISCH_MS}); sonst „-- kW“. Negativ = Rekuperation.</li>
 *   <li><b>Tempolimit</b>: nur der belegte Wert aus {@code TempolimitStand} (OSM entlang der Panoptes-Route);
 *       ohne Wert ein leeres Schild, nie geraten.</li>
 *   <li><b>Ort</b>: nur über den {@code GeocodingResolver} mit den Geocoding-Einstellungen des Nutzers
 *       (gespeicherte Orte wie „Zuhause“ zeigen ihren Namen, nie die Adresse). Neu nachgeschlagen höchstens alle
 *       {@link Ort#ABSTAND_MS} und nur nach Bewegung.</li>
 * </ul>
 */
public final class EinblendungZusatz {

    /** Älter als das: Leistung gilt als unbekannt. */
    public static final long LEISTUNG_FRISCH_MS = 10_000L;
    /** Höchstens so viele Zeichen für den Ort (danach „…“), damit die Leiste nicht gestaucht wird. */
    public static final int ORT_MAX_ZEICHEN = 26;

    private EinblendungZusatz() {}

    /** Leistung als Text: „42 kW“, „-12 kW“ oder „-- kW“ (unbekannt/alt). */
    public static String leistung(double kw, long atMs, long jetztMs) {
        if (!leistungGueltig(kw, atMs, jetztMs)) return "-- kW";
        return String.format(Locale.US, "%d kW", Math.round(kw));
    }

    public static boolean leistungGueltig(double kw, long atMs, long jetztMs) {
        if (Double.isNaN(kw) || Double.isInfinite(kw) || Math.abs(kw) > 1000) return false;
        if (atMs <= 0 || jetztMs < atMs) return false;
        return jetztMs - atMs <= LEISTUNG_FRISCH_MS;
    }

    /** Tempolimit-Zahl fürs Schild oder „--“. Nur 1..200 km/h gilt. */
    public static String tempolimit(int kmh) {
        return kmh > 0 && kmh <= 200 ? String.valueOf(kmh) : "--";
    }

    /** Ort kürzen: Steuerzeichen raus, Leerraum zusammen, höchstens {@link #ORT_MAX_ZEICHEN}. Leer → „--“. */
    public static String ortKurz(String s) {
        if (s == null) return "--";
        StringBuilder b = new StringBuilder(s.length());
        boolean leer = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (Character.isISOControl(c) || Character.isWhitespace(c)) {
                if (!leer && b.length() > 0) b.append(' ');
                leer = true;
            } else {
                b.append(c);
                leer = false;
            }
        }
        String t = b.toString().trim();
        if (t.isEmpty()) return "--";
        if (t.codePointCount(0, t.length()) <= ORT_MAX_ZEICHEN) return t;
        int ende = t.offsetByCodePoints(0, ORT_MAX_ZEICHEN - 1);
        return t.substring(0, ende).trim() + "…";
    }

    /**
     * Ort für die Einblendung: hält den zuletzt bekannten Namen und entscheidet, wann neu nachgeschlagen wird.
     * Thread-sicher (Raster-Takt liest, Geocoder-Rückruf schreibt).
     */
    public static final class Ort {
        /** Frühestens nach dieser Zeit wieder nachschlagen. */
        public static final long ABSTAND_MS = 30_000L;
        /** Name gilt so lange; danach ohne neue Antwort „--“ (Ort hat sich geändert). */
        public static final long GUELTIG_MS = 5 * 60_000L;
        /** Ab dieser Bewegung (Grad, ≈ 150 m) neu nachschlagen. */
        static final double SCHWELLE_GRAD = 0.0015;

        private String name;
        private long nameZeit;
        private long gefragtZeit;
        private double gefragtLat = Double.NaN, gefragtLon = Double.NaN;

        /** Jetzt nachschlagen? Merkt sich die Frage, wenn ja. */
        public synchronized boolean sollFragen(double lat, double lon, long jetztMs) {
            if (Double.isNaN(lat) || Double.isNaN(lon)) return false;
            boolean erstes = Double.isNaN(gefragtLat);
            if (!erstes && jetztMs >= gefragtZeit && jetztMs - gefragtZeit < ABSTAND_MS) return false;
            boolean bewegt = erstes || Math.abs(lat - gefragtLat) > SCHWELLE_GRAD
                    || Math.abs(lon - gefragtLon) > SCHWELLE_GRAD;
            boolean veraltet = name == null || jetztMs - nameZeit > GUELTIG_MS / 2;
            if (!bewegt && !veraltet) return false;
            gefragtZeit = jetztMs;
            gefragtLat = lat;
            gefragtLon = lon;
            return true;
        }

        public synchronized void setze(String neu, long jetztMs) {
            if (neu == null || neu.trim().isEmpty()) return;
            name = neu;
            nameZeit = jetztMs;
        }

        /** Text für die Leiste (gekürzt) oder „--“. */
        public synchronized String text(long jetztMs) {
            if (name == null || jetztMs < nameZeit || jetztMs - nameZeit > GUELTIG_MS) return "--";
            return ortKurz(name);
        }
    }
}
