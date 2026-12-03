package at.greenchili.surfmate.config;

/**
 * 0.1.20 (Tempo): Inhaltsvergleich der Config-Datei per CRC32, damit die 1-s-Revalidierung von UnifiedConfigManager
 * eine unveränderte Datei nicht jedes Mal neu parst (Messung am Auto: 299 KB etwa 1×/s). Rein, testbar.
 */
public final class ConfigInhalt {

    private ConfigInhalt() {}

    /** CRC32 der Bytes; nie 0 (0 = „unbekannt“ im Aufrufer). */
    public static long crc(byte[] bytes) {
        java.util.zip.CRC32 c = new java.util.zip.CRC32();
        c.update(bytes, 0, bytes.length);
        long v = c.getValue();
        return v == 0L ? 1L : v;
    }

    /**
     * 0.1.43.27 (Speicher, SPEICHER_ANLAUF_014327): CRC32 der Datei gestreamt. Gleicher Wert wie {@link #crc(byte[])}
     * über {@code readBytes()}, aber ohne die ganze Datei (am Auto ~300 KB) je Prüfung als Müll auf den Java-Heap zu
     * legen. Die 1-s-Revalidierung läuft in jedem Daemon etwa sekündlich; das waren ~18 MB/min pro Prozess.
     * Der Puffer gehört dem Thread (die Revalidierung läuft auch außerhalb der Config-Sperre).
     */
    public static long crc(java.io.File datei) throws java.io.IOException {
        java.util.zip.CRC32 c = new java.util.zip.CRC32();
        byte[] puffer = PUFFER.get();
        try (java.io.FileInputStream in = new java.io.FileInputStream(datei)) {
            int n;
            while ((n = in.read(puffer)) > 0) c.update(puffer, 0, n);
        }
        long v = c.getValue();
        return v == 0L ? 1L : v;
    }

    private static final ThreadLocal<byte[]> PUFFER = new ThreadLocal<byte[]>() {
        @Override protected byte[] initialValue() { return new byte[8 * 1024]; }
    };

    /** Gleich, wenn bekannt (≠ 0) und identisch. */
    public static boolean unveraendert(long jetzt, long gemerkt) {
        return gemerkt != 0L && jetzt == gemerkt;
    }
}
