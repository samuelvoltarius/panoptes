package at.greenchili.surfmate.blitzer;

import org.json.JSONObject;

/**
 * 0.1.43.30 (Navi im Tacho): Blitzer-Hinweis fuer die Panoptes-Tacho-Ansicht. Rein, ohne Android.
 *
 * <p>Quelle ist allein die vorhandene Warnung ({@link BlitzerWarner} ueber {@link BlitzerDienst}): Es gelten also dieselben
 * Regeln (Standard aus, nur Oesterreich, nur in Fahrtrichtung, Datensatz OpenStreetMap/ODbL). Hier wird nur die Entfernung
 * zum gewarnten Blitzer weiter mitgezaehlt, bis er passiert ist, damit der Tacho sie zeigen kann. Keine neue Warnung, kein
 * neuer Ton, keine Position nach aussen: an die Ansicht gehen nur Meter und das Limit am Blitzer.
 *
 * <p>Ende des Hinweises: Blitzer passiert (naeher als {@link #PASSIERT_M} oder hinter dem Auto), Abstand waechst deutlich
 * (abgebogen), keine frische Position, oder nach {@link #MAX_MS}.
 */
public final class BlitzerTacho {

    static final double PASSIERT_M = 25;
    static final double HINTER_GRAD = 100;
    static final double WEG_ZUSATZ_M = 250;
    static final long MAX_MS = 120_000L;
    static final long GPS_FRISCH_MS = 10_000L;

    private BlitzerWarner.Blitzer blitzer;
    private long seitMs;
    private double startM;

    /** Neue Warnung des Dienstes uebernehmen. */
    public synchronized void gewarnt(BlitzerWarner.Warnung w, double startMeter, long jetztMs) {
        if (w == null || w.blitzer == null) return;
        blitzer = w.blitzer;
        seitMs = jetztMs;
        startM = startMeter;
    }

    public synchronized void loesche() { blitzer = null; }

    /**
     * Hinweis fuer die Ansicht {@code {meter, limit?}} oder null. {@code kursGrad} negativ/NaN = unbekannt (dann zaehlt nur
     * der Abstand).
     */
    public synchronized JSONObject hinweis(long jetztMs, double lat, double lon, double kursGrad, long gpsZeitMs) {
        BlitzerWarner.Blitzer b = blitzer;
        if (b == null) return null;
        if (jetztMs - seitMs > MAX_MS || jetztMs < seitMs) { blitzer = null; return null; }
        if (Double.isNaN(lat) || Double.isNaN(lon) || gpsZeitMs <= 0 || jetztMs - gpsZeitMs > GPS_FRISCH_MS) return null;
        double d = BlitzerWarner.distM(lat, lon, b.lat, b.lon);
        boolean hinten = !Double.isNaN(kursGrad) && kursGrad >= 0
                && BlitzerWarner.winkel(BlitzerWarner.peilung(lat, lon, b.lat, b.lon), kursGrad) > HINTER_GRAD;
        if (d < PASSIERT_M || hinten || d > startM + WEG_ZUSATZ_M) { blitzer = null; return null; }
        try {
            JSONObject o = new JSONObject().put("meter", (int) (Math.round(d / 10.0) * 10));
            if (b.maxspeed > 0) o.put("limit", b.maxspeed);
            return o;
        } catch (Exception e) {
            return null;
        }
    }
}
