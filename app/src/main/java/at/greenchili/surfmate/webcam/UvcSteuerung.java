package at.greenchili.surfmate.webcam;

/**
 * 0.1.43.30 USB-Webcam: Probe/Commit-Block der Streaming-Steuerung (UVC „Video Probe and Commit Controls“). Rein.
 *
 * <p>Ablauf (im App-Prozess über {@code UsbDeviceConnection.controlTransfer}): SET_CUR Probe mit Format, Größe und
 * Intervall → GET_CUR Probe (die Kamera trägt ihre Werte ein, u. a. größte Bildgröße und Nutzlast je Rahmen) → SET_CUR
 * Commit mit genau diesem Block. Länge je UVC-Version: 1.0 = 26, 1.1 = 34, 1.5 = 48 Bytes.
 */
public final class UvcSteuerung {

    public static final int ANFRAGE_RAUS = 0x21, ANFRAGE_REIN = 0xA1;
    public static final int SET_CUR = 0x01, GET_CUR = 0x81;
    public static final int VS_PROBE = 0x01, VS_COMMIT = 0x02;

    private UvcSteuerung() {}

    public static int laenge(int bcdUvc) {
        if (bcdUvc >= 0x0150) return 48;
        if (bcdUvc >= 0x0110) return 34;
        return 26;
    }

    /** wValue für Probe bzw. Commit. */
    public static int wert(int auswahl) { return auswahl << 8; }

    public static byte[] probe(int laenge, int formatIndex, int frameIndex, long intervall) {
        byte[] b = new byte[Math.max(26, laenge)];
        b[0] = 0x01;   // bmHint: Bildintervall festhalten
        b[2] = (byte) formatIndex;
        b[3] = (byte) frameIndex;
        schreibe32(b, 4, intervall);
        return b;
    }

    /** Gelesener Probe-Block. */
    public static final class Antwort {
        public final int formatIndex, frameIndex;
        public final long intervall, maxBildBytes, maxNutzlast;

        Antwort(int formatIndex, int frameIndex, long intervall, long maxBildBytes, long maxNutzlast) {
            this.formatIndex = formatIndex;
            this.frameIndex = frameIndex;
            this.intervall = intervall;
            this.maxBildBytes = maxBildBytes;
            this.maxNutzlast = maxNutzlast;
        }
    }

    /** null bei zu kurzer Antwort. */
    public static Antwort lesen(byte[] b, int n) {
        if (b == null || n < 26 || b.length < 26) return null;
        return new Antwort(b[2] & 0xFF, b[3] & 0xFF, UvcBeschreibung.u32(b, 4), UvcBeschreibung.u32(b, 18),
                UvcBeschreibung.u32(b, 22));
    }

    static void schreibe32(byte[] b, int o, long v) {
        b[o] = (byte) v;
        b[o + 1] = (byte) (v >> 8);
        b[o + 2] = (byte) (v >> 16);
        b[o + 3] = (byte) (v >> 24);
    }
}
