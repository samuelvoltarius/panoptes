package at.greenchili.surfmate.tacho;

/**
 * 0.1.43.28 (Tacho-Ausbau, Punkt 5b): Kartenstil im Tacho-Kasten folgt Tag und Nacht.
 *
 * <p>Quelle ist der Sonnenstand am Ort des Autos (Naeherung nach den NOAA-Formeln, auf etwa ein Grad genau). Es gibt
 * am BYD keinen allgemein belegten Lichtsensor-Wert; das Abblendlicht taugt nicht (Tunnel, Lichtautomatik, Tagfahrlicht).
 * Nacht ab {@link #NACHT_GRAD} Sonnenhoehe, mit {@link #HYSTERESE_GRAD} Grad Hysterese, damit der Stil in der Daemmerung
 * nicht hin- und herspringt. Ohne Position bleibt der letzte Stil (Start: Nacht, wie bisher).
 */
public final class TachoNacht {

    /** Buergerliche Daemmerung beginnt bei -6 Grad; -3 Grad trifft das, was man im Auto als „dunkel“ empfindet. */
    public static final double NACHT_GRAD = -3.0;
    public static final double HYSTERESE_GRAD = 1.0;

    private TachoNacht() {}

    /** Sonnenhoehe in Grad ueber dem Horizont fuer Breite/Laenge (Grad) und Zeit (ms seit 1970, UTC). */
    public static double sonnenhoehe(double lat, double lon, long ms) {
        double jd = ms / 86_400_000.0 + 2440587.5;
        double n = jd - 2451545.0;
        double l = norm(280.460 + 0.9856474 * n);
        double g = Math.toRadians(norm(357.528 + 0.9856003 * n));
        double lambda = Math.toRadians(l + 1.915 * Math.sin(g) + 0.020 * Math.sin(2 * g));
        double eps = Math.toRadians(23.439 - 0.0000004 * n);
        double ra = Math.atan2(Math.cos(eps) * Math.sin(lambda), Math.cos(lambda));
        double dek = Math.asin(Math.sin(eps) * Math.sin(lambda));
        double gmst = norm(280.46061837 + 360.98564736629 * n);
        double ha = Math.toRadians(norm(gmst + lon - Math.toDegrees(ra)));
        double phi = Math.toRadians(lat);
        double s = Math.sin(phi) * Math.sin(dek) + Math.cos(phi) * Math.cos(dek) * Math.cos(ha);
        return Math.toDegrees(Math.asin(Math.max(-1, Math.min(1, s))));
    }

    private static double norm(double d) {
        double r = d % 360.0;
        return r < 0 ? r + 360.0 : r;
    }

    /**
     * Nacht? {@code stil} = auto/tag/nacht ({@link TachoOptionen}). Bei auto: Sonnenstand mit Hysterese gegen den
     * bisherigen Zustand {@code vorher}; ohne gueltige Position bleibt {@code vorher}.
     */
    public static boolean istNacht(String stil, double lat, double lon, long ms, boolean vorher) {
        if (TachoOptionen.STIL_TAG.equals(stil)) return false;
        if (TachoOptionen.STIL_NACHT.equals(stil)) return true;
        if (Double.isNaN(lat) || Double.isNaN(lon) || Math.abs(lat) > 90 || Math.abs(lon) > 180 || (lat == 0 && lon == 0))
            return vorher;
        double h = sonnenhoehe(lat, lon, ms);
        return vorher ? h < NACHT_GRAD + HYSTERESE_GRAD : h < NACHT_GRAD - HYSTERESE_GRAD;
    }

    private static volatile boolean kern = true;

    /** Kern-Zustand (eine Ansicht fragt im Takt). */
    static boolean kern(String stil, double lat, double lon, long ms) {
        boolean n = istNacht(stil, lat, lon, ms, kern);
        kern = n;
        return n;
    }
}
