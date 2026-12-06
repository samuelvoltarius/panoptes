package at.greenchili.surfmate.sprache.cloud;

/** Fehler eines Anbieters mit kurzem Grund für Oberfläche und Befehls-Log (nie mit Schlüssel oder Inhalt). */
public final class SprachCloudFehler extends Exception {

    public static final String AUTH = "anbieter_schluessel";
    public static final String LIMIT = "anbieter_limit";
    public static final String NETZ = "netz";
    public static final String ANBIETER = "anbieter";
    public static final String ANTWORT = "anbieter_antwort";

    public final String grund;

    public SprachCloudFehler(String grund) {
        super(grund);
        this.grund = grund;
    }

    /** Grund zu einem HTTP-Status. */
    public static String ausStatus(int status) {
        if (status == 401 || status == 403) return AUTH;
        if (status == 429) return LIMIT;
        return ANBIETER;
    }
}
