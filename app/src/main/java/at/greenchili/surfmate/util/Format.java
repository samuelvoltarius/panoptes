package at.greenchili.surfmate.util;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;

/**
 * Rundgang 08.12. (V-8): Zahlen, Geld, Datum und Uhrzeit für die Anzeige wie in {@code gemeinsam/glossar.json → format}
 * (de-AT, Europe/Vienna). Eine Funktion statt {@code String.format(Locale.ROOT/US)} je Stelle; Rohwerte in Schnittstellen
 * bleiben Zahlen mit Punkt. Bewusst ohne {@code NumberFormat}: dessen de-AT-Daten unterscheiden sich je Android-Stand, die
 * Prüfdaten nicht. Gleiches Verhalten wie {@code web/shared/format.js}; beide prüft {@code FormatPruefdatenTest}.
 *
 * <p>Leerzeichen zwischen Zahl und Einheit sowie die Tausendertrennung bei Zahlen sind geschützt (U+00A0); Geld trennt
 * Tausender mit Punkt. Gerundet wird kaufmännisch (halb weg von null).
 */
public final class Format {
    private Format() {}

    public static final char NBSP = ' ';
    public static final ZoneId ZONE = ZoneId.of("Europe/Vienna");
    private static final String[] MONATE = {"Jänner", "Februar", "März", "April", "Mai", "Juni", "Juli", "August",
            "September", "Oktober", "November", "Dezember"};

    private static String gruppiert(double wert, int nachkommastellen, char tausender) {
        if (Double.isNaN(wert) || Double.isInfinite(wert)) return "–";
        int n = Math.max(0, nachkommastellen);
        BigDecimal b = new BigDecimal(Double.toString(Math.abs(wert))).setScale(n, RoundingMode.HALF_UP);
        String s = b.toPlainString();
        String ganz = n > 0 ? s.substring(0, s.length() - n - 1) : s;
        String rest = n > 0 ? s.substring(s.length() - n) : "";
        StringBuilder g = new StringBuilder();
        for (int i = 0; i < ganz.length(); i++) {
            if (i > 0 && (ganz.length() - i) % 3 == 0) g.append(tausender);
            g.append(ganz.charAt(i));
        }
        boolean null_ = b.signum() == 0;
        return (wert < 0 && !null_ ? "-" : "") + g + (n > 0 ? "," + rest : "");
    }

    /** „1 234,5“ */
    public static String zahl(double wert, int nachkommastellen) {
        return gruppiert(wert, nachkommastellen, NBSP);
    }

    /** „€ 1.234,50“ (immer zwei Nachkommastellen). */
    public static String geld(double euro) {
        return "€" + NBSP + gruppiert(euro, 2, '.');
    }

    /** „80 %“ */
    public static String prozent(double wert, int nachkommastellen) {
        return zahl(wert, nachkommastellen) + NBSP + "%";
    }

    /** „43,2 kWh“ */
    public static String einheit(double wert, int nachkommastellen, String einheit) {
        return zahl(wert, nachkommastellen) + NBSP + einheit;
    }

    /** Reifendruck aus kPa (Rohwert der Schnittstellen) als „2,5 bar“. */
    public static String reifendruck(double kpa) {
        return einheit(kpa / 100.0, 1, "bar");
    }

    private static ZonedDateTime wien(Instant t) {
        return t.atZone(ZONE);
    }

    /** „08.12.2026“ */
    public static String datum(Instant t) {
        ZonedDateTime z = wien(t);
        return zwei(z.getDayOfMonth()) + "." + zwei(z.getMonthValue()) + "." + z.getYear();
    }

    /** „16:12“ (24 h) */
    public static String zeit(Instant t) {
        ZonedDateTime z = wien(t);
        return zwei(z.getHour()) + ":" + zwei(z.getMinute());
    }

    /** „08.12.2026, 16:12“ */
    public static String datumZeit(Instant t) {
        return datum(t) + ", " + zeit(t);
    }

    /** „8. Dezember 2026“ (österreichisch: Jänner) */
    public static String datumLang(Instant t) {
        ZonedDateTime z = wien(t);
        return z.getDayOfMonth() + ". " + MONATE[z.getMonthValue() - 1] + " " + z.getYear();
    }

    /** „1 h 25 min“, „25 min“, „2 h“ */
    public static String dauer(long minuten) {
        long m = Math.max(0, minuten);
        long h = m / 60, r = m % 60;
        if (h == 0) return "" + r + NBSP + "min";
        return r == 0 ? "" + h + NBSP + "h" : "" + h + NBSP + "h " + r + NBSP + "min";
    }

    private static String zwei(int x) {
        return x < 10 ? "0" + x : String.valueOf(x);
    }
}
