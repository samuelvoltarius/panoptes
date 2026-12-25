package at.greenchili.surfmate.trips;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 0.1.43.51 „Fahrt erkannt, während Panoptes nicht lief“: Vergleicht den Kilometerstand am Beginn einer Fahrt mit dem
 * letzten bekannten Stand davor. Reine Rechnung auf den gespeicherten Fahrten, keine eigene Messung und nichts im Stand.
 *
 * <p>Fahrten ohne Kilometerstand (0 = nicht lesbar, z. B. wiederhergestellt) zählen mit ihrer GPS-Strecke und machen die
 * Rechnung ungenauer. Sinkt der Kilometerstand oder springt er unglaubwürdig, entsteht keine Lücke, sondern ein neuer
 * Ausgangspunkt.
 */
public final class KilometerLuecke {

    /** Darunter ist es Rundung (Anzeige in ganzen km oder Meilen, dazu verworfene Kurzfahrten). */
    static final double AB_KM = 2.0;
    /** GPS-Strecke gegen Kilometerzähler. */
    static final double GPS_FEHLER = 0.10;
    /** Mehr ist kein Fahren, sondern ein falscher Wert (z. B. Wechsel km/Meilen). */
    static final double HOECHSTENS_KM = 20_000;

    public final long vonMs, bisMs;
    public final double kmVon, kmBis;

    KilometerLuecke(long vonMs, long bisMs, double kmVon, double kmBis) {
        this.vonMs = vonMs;
        this.bisMs = bisMs;
        this.kmVon = kmVon;
        this.kmBis = kmBis;
    }

    public double km() {
        return kmBis - kmVon;
    }

    /** Lücken zwischen den Fahrten (beliebige Reihenfolge), älteste zuerst. Eine laufende Fahrt (Ende 0) zählt mit ihrem Beginn. */
    public static List<KilometerLuecke> finde(List<TripRecord> fahrten) {
        List<TripRecord> l = new ArrayList<>(fahrten);
        Collections.sort(l, (a, b) -> Long.compare(a.startTime, b.startTime));
        List<KilometerLuecke> aus = new ArrayList<>();
        double stand = 0, ohneStand = 0;   // letzter bekannter Stand und GPS-Strecke seither
        long bekanntBis = 0;
        for (TripRecord t : l) {
            if (gueltig(t.odometerStartKm)) {
                if (stand > 0) {
                    double fehlt = t.odometerStartKm - stand - ohneStand;
                    if (fehlt >= AB_KM + ohneStand * GPS_FEHLER && fehlt <= HOECHSTENS_KM) {
                        aus.add(new KilometerLuecke(bekanntBis, t.startTime, t.odometerStartKm - fehlt, t.odometerStartKm));
                    }
                }
                stand = t.odometerStartKm;
                ohneStand = 0;
            }
            if (gueltig(t.odometerEndKm)) {
                stand = t.odometerEndKm;
                ohneStand = 0;
            } else if (t.endTime > 0 && t.distanceKm > 0) {
                ohneStand += t.distanceKm;
            }
            bekanntBis = Math.max(bekanntBis, t.endTime > 0 ? t.endTime : t.startTime);
        }
        return aus;
    }

    static boolean gueltig(double km) {
        return km > 0 && km < 3_000_000;   // NaN fällt durch
    }
}
