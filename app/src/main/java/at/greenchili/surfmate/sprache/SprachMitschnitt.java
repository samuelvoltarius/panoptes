package at.greenchili.surfmate.sprache;

/**
 * Ton eines einzigen Zuhörens für die Cloud-Erkennung: 16-Bit PCM mono, höchstens {@link #MAX_BYTES}, nur im Speicher.
 * Nach Gebrauch {@link #nullen()}. Rein, ohne Android.
 */
final class SprachMitschnitt {

    /** 10 s bei 16 kHz (Grenze des Kerns {@code SprachCloudApiHandler.MAX_HOEREN_MS}). */
    static final int MAX_BYTES = 16_000 * 2 * 10;

    /** Freie Fragen erlaubt: ein Satz mit unbekannten Wörtern zählt dann nie als fester Befehl. */
    final boolean frei;

    SprachMitschnitt() { this(false); }

    SprachMitschnitt(boolean frei) { this.frei = frei; }

    private byte[] daten = new byte[64 * 1024];
    private int laenge;

    /** {@code n} Samples aus {@code buf} anhängen; über der Grenze wird nichts mehr angehängt. */
    void dazu(short[] buf, int n) {
        for (int i = 0; i < n; i++) {
            if (laenge + 2 > MAX_BYTES) return;
            if (laenge + 2 > daten.length) {
                byte[] neu = new byte[Math.min(MAX_BYTES, daten.length * 2)];
                System.arraycopy(daten, 0, neu, 0, laenge);
                java.util.Arrays.fill(daten, (byte) 0);
                daten = neu;
            }
            daten[laenge++] = (byte) buf[i];
            daten[laenge++] = (byte) (buf[i] >> 8);
        }
    }

    int laenge() { return laenge; }

    /** Kopie der Bytes (der Aufrufer nullt sie nach dem Senden). */
    byte[] bytes() { return java.util.Arrays.copyOf(daten, laenge); }

    void nullen() {
        java.util.Arrays.fill(daten, (byte) 0);
        laenge = 0;
    }
}
