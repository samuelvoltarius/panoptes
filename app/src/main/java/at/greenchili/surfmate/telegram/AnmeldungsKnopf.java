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

    /** 0.1.43.36 Vollzugriff: [Ja, ich] / [Nein] = {@code ta:<ref>:vj|vn} (gleicher Weg, eigene Antworttexte). */
    public static String datenVoll(String ref, boolean erlauben) {
        return PREFIX + ref + (erlauben ? ":vj" : ":vn");
    }

    /** {ref, "j"|"n"|"vj"|"vn"} oder null. */
    public static String[] lies(String data) {
        if (data == null || !data.startsWith(PREFIX)) return null;
        String[] p = data.substring(PREFIX.length()).split(":");
        if (p.length != 2 || !p[0].matches("^[0-9a-f]{16}$")
                || !(p[1].equals("j") || p[1].equals("n") || p[1].equals("vj") || p[1].equals("vn"))) return null;
        return p;
    }

    public static boolean erlauben(String antwort) {
        return "j".equals(antwort) || "vj".equals(antwort);
    }

    public static boolean voll(String antwort) {
        return "vj".equals(antwort) || "vn".equals(antwort);
    }

    /** Pfad am Kamera-Daemon (voller Login, nie Kopplung, nie Web-Sitzung). */
    public static String pfad(String ref, boolean erlauben) {
        return "/api/telegram-anmeldung/" + ref + (erlauben ? "/erlauben" : "/ablehnen");
    }

    /** Pfad für eine Antwort aus {@link #lies}. */
    public static String pfad(String ref, String antwort) {
        return pfad(ref, erlauben(antwort));
    }

    /** Ergebnis eines Vollzugriff-Knopfs: „Ja“ → erlaubt; „Nein“ → Warnung (Telegram-Passwort ändern). */
    public static String ergebnisSchluesselVoll(int httpCode, boolean erlauben) {
        if (httpCode == 200) return erlauben ? "fernvoll.erlaubt" : "fernvoll.abgelehnt";
        return ergebnisSchluessel(httpCode, erlauben);
    }

    public static String ergebnisSchluessel(int httpCode, boolean erlauben) {
        switch (httpCode) {
            case 200: return erlauben ? "anmeldung.erlaubt" : "anmeldung.abgelehnt";
            case 409: return "kopplung.schon_entschieden";
            case 404:
            case 410: return "kopplung.abgelaufen";
            default:  return "kopplung.fehler";
        }
    }
}
