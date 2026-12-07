package at.greenchili.surfmate.telegram;

/**
 * 0.1.21 Telegram-Knöpfe [Erlauben] [Ablehnen] für die Web-Anmeldung per Telegram ({@code TelegramAnmeldung}). Rein.
 * Callback-Daten {@code ta:<16 hex>:j|n}; nur der gekoppelte Besitzer aus seinem Chat ({@link KopplungsKnopf#berechtigt}).
 */
public final class AnmeldungsKnopf {

    private AnmeldungsKnopf() {}

    public static final String PREFIX = "ta:";

    public static String daten(String ref, boolean erlauben) {
        return PREFIX + ref + (erlauben ? ":j" : ":n");
    }

    /** 07.12.2026 Vollzugriff: Zahl-Knopf {@code ta:<ref>:z<NN>} (Zahlenabgleich). */
    public static String datenZahl(String ref, String zahl) {
        return PREFIX + ref + ":z" + zahl;
    }

    /** {ref, "j"|"n"|"zNN"} oder null. */
    public static String[] lies(String data) {
        if (data == null || !data.startsWith(PREFIX)) return null;
        String[] p = data.substring(PREFIX.length()).split(":");
        if (p.length != 2 || !p[0].matches("^[0-9a-f]{16}$")
                || !(p[1].equals("j") || p[1].equals("n") || p[1].matches("^z[1-9][0-9]$"))) return null;
        return p;
    }

    /** Pfad am Kamera-Daemon (voller Login, nie Kopplung, nie Web-Sitzung). */
    public static String pfad(String ref, boolean erlauben) {
        return "/api/telegram-anmeldung/" + ref + (erlauben ? "/erlauben" : "/ablehnen");
    }

    /** Pfad für eine Antwort {@code j}/{@code n}/{@code zNN} aus {@link #lies}. */
    public static String pfad(String ref, String antwort) {
        if (antwort != null && antwort.startsWith("z")) return "/api/telegram-anmeldung/" + ref + "/zahl/" + antwort.substring(1);
        return pfad(ref, "j".equals(antwort));
    }

    /** Ergebnis eines Zahl-Knopfs: 200 erlaubt, 403 falsche Zahl, sonst wie bei Erlauben. */
    public static String ergebnisSchluesselZahl(int httpCode) {
        if (httpCode == 200) return "fernvoll.erlaubt";
        if (httpCode == 403) return "fernvoll.falsche_zahl";
        return ergebnisSchluessel(httpCode, true);
    }

    public static String ergebnisSchluessel(int httpCode, boolean erlauben) {
        switch (httpCode) {
            case 200: return erlauben ? "anmeldung.erlaubt" : "anmeldung.abgelehnt";
            case 428: return "fernvoll.zahl_noetig";
            case 409: return "kopplung.schon_entschieden";
            case 404:
            case 410: return "kopplung.abgelaufen";
            default:  return "kopplung.fehler";
        }
    }
}
