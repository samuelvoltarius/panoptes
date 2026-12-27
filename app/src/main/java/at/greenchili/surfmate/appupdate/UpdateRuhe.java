package at.greenchili.surfmate.appupdate;

import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;

/**
 * 0.1.43.59: Ruhezeiten für Installationen, die von selbst kommen (Befund Auto 27.12.: 0.1.43.58 kam um 02:18). Rein.
 *
 * <p>Gesperrt sind 01:45–03:15, 22:00–22:20 und 45 Minuten vor bis 45 Minuten nach der Uhrzeit des täglichen Neustarts,
 * den BYD auslöst ({@link #NEUSTART_EIGENSCHAFT}, Unix-Sekunden des letzten Neustarts; die Uhrzeit wandert). Ist der Wert
 * nicht lesbar, gelten nur die festen Zeiten. Weil eine Installation rund zehn Minuten braucht, startet sie auch in den
 * letzten {@value #VORLAUF_MIN} Minuten davor nicht mehr. Nur verschieben, nie verwerfen; ein Tipp ist davon nicht betroffen.
 */
public final class UpdateRuhe {

    private UpdateRuhe() {}

    /** Dieselbe Quelle wie {@code deploy/weg-b-einspielen.sh}. */
    public static final String NEUSTART_EIGENSCHAFT = "persist.sys.cloud_reboot_time";

    public static final String NACHT = "nacht", ABEND = "abend", NEUSTART = "neustart";

    static final int NACHT_VON = 105, NACHT_BIS = 195;          // 01:45–03:15
    static final int ABEND_VON = 22 * 60, ABEND_BIS = 22 * 60 + 20;
    static final int NEUSTART_ABSTAND_MIN = 45;
    static final int VORLAUF_MIN = 10;
    private static final int TAG_MIN = 24 * 60;

    /** Unix-Sekunden aus der Systemeigenschaft oder −1 (fehlt, keine Zahl, vor 2020 oder nach 2099). */
    public static long neustartSek(String roh) {
        if (roh == null || !roh.trim().matches("\\d{9,11}")) return -1;
        long s = Long.parseLong(roh.trim());
        return s < 1_577_836_800L || s > 4_102_444_800L ? -1 : s;
    }

    /** Ruhezeit genau zu dieser Minute oder null; {@code neustartSek <= 0} = unbekannt. */
    static String fenster(long ms, ZoneId zone, long neustartSek) {
        int m = minute(ms, zone);
        if (m >= NACHT_VON && m <= NACHT_BIS) return NACHT;
        if (m >= ABEND_VON && m <= ABEND_BIS) return ABEND;
        if (neustartSek > 0) {
            int d = Math.abs(m - minute(neustartSek * 1000L, zone));
            if (Math.min(d, TAG_MIN - d) <= NEUSTART_ABSTAND_MIN) return NEUSTART;   // auch über Mitternacht
        }
        return null;
    }

    /** Darf jetzt nichts von selbst installiert werden? Kennung der Ruhezeit oder null (= frei). Ohne Zone keine Ruhezeit. */
    public static String sperre(long jetzt, ZoneId zone, long neustartSek) {
        if (zone == null) return null;
        String g = fenster(jetzt, zone, neustartSek);
        for (int i = 1; g == null && i <= VORLAUF_MIN; i++) g = fenster(jetzt + i * 60_000L, zone, neustartSek);
        return g;
    }

    /** Frühester Zeitpunkt ab {@code jetzt}, zu dem {@link #sperre} frei ist (volle Minute, sonst {@code jetzt} selbst). */
    public static long freiAb(long jetzt, ZoneId zone, long neustartSek) {
        if (sperre(jetzt, zone, neustartSek) == null) return jetzt;
        long t = Math.floorDiv(jetzt, 60_000L) * 60_000L;
        for (int i = 0; i < TAG_MIN; i++) {
            t += 60_000L;
            if (sperre(t, zone, neustartSek) == null) return t;
        }
        return t;
    }

    private static int minute(long ms, ZoneId zone) {
        ZonedDateTime z = Instant.ofEpochMilli(ms).atZone(zone);
        return z.getHour() * 60 + z.getMinute();
    }
}
