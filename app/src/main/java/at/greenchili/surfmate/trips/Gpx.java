package at.greenchili.surfmate.trips;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;

/**
 * 0.1.43.51: Strecke EINER Fahrt als GPX 1.1, nur auf Knopfdruck ({@code GET /api/trips/{id}/gpx}). Enthält Koordinaten;
 * deshalb nie für Kopplungen, nie gespeichert, nur in der Antwort. Titel und Dateiname nennen nur Datum und Uhrzeit.
 */
public final class Gpx {

    /** Nach so langer Pause ohne Punkt beginnt ein neuer Abschnitt (kein Strich quer durch den Tunnel). */
    static final long PAUSE_MS = 60_000;

    private Gpx() {}

    static boolean punkt(TelemetrySample s) {
        return s != null && s.lat != 0 && s.lon != 0 && Math.abs(s.lat) <= 90 && Math.abs(s.lon) <= 180;   // NaN fällt durch
    }

    /** GPX-Text oder null, wenn die Fahrt weniger als zwei Punkte hat. Stehende Doppelpunkte fallen weg. */
    static String aus(List<TelemetrySample> samples, String titel) {
        StringBuilder sb = new StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                + "<gpx version=\"1.1\" creator=\"Panoptes\" xmlns=\"http://www.topografix.com/GPX/1/1\">\n<trk><name>")
                .append(xml(titel)).append("</name>\n<trkseg>\n");
        TelemetrySample davor = null;
        long zuletzt = 0;
        int n = 0;
        for (TelemetrySample s : samples) {
            if (!punkt(s)) continue;
            boolean pause = davor != null && s.timestampMs - zuletzt > PAUSE_MS;
            zuletzt = s.timestampMs;
            if (davor != null && !pause && davor.lat == s.lat && davor.lon == s.lon) continue;
            if (pause) sb.append("</trkseg>\n<trkseg>\n");
            sb.append(String.format(Locale.ROOT, "<trkpt lat=\"%.6f\" lon=\"%.6f\">", s.lat, s.lon));
            // Höhe nur, wenn sie über Meer gemessen ist; GPX meint diese Höhe
            if (s.altitudeIsMsl) sb.append(String.format(Locale.ROOT, "<ele>%.1f</ele>", s.altitude));
            sb.append("<time>").append(Instant.ofEpochMilli(s.timestampMs)).append("</time></trkpt>\n");
            davor = s;
            n++;
        }
        return n < 2 ? null : sb.append("</trkseg>\n</trk>\n</gpx>\n").toString();
    }

    static String dateiname(long startMs, ZoneId zone) {
        return "fahrt-" + Instant.ofEpochMilli(startMs).atZone(zone).format(DateTimeFormatter.ofPattern("yyyy-MM-dd-HHmm")) + ".gpx";
    }

    private static String xml(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }
}
