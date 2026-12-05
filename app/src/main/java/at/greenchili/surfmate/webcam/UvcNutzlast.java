package at.greenchili.surfmate.webcam;

/**
 * 0.1.43.30 USB-Webcam: setzt aus den Nutzlast-Paketen der Kamera ganze Bilder zusammen (UVC „Payload Header“). Rein.
 *
 * <p>Jedes Paket beginnt mit einem Kopf: Byte 0 = Kopflänge, Byte 1 = Bits (0 FID, 1 Bildende EOF, 6 Fehler ERR). Ein
 * Bild endet bei EOF oder wenn FID kippt. Bilder mit Fehlerbit, Überlänge oder falscher Form werden verworfen und
 * gezählt; nichts wird erraten. MJPEG muss mit FF D8 beginnen, YUY2 genau Breite × Höhe × 2 Bytes haben.
 *
 * <p>Speicher: ein fester Puffer in der Größe des größten Bildes (gedeckelt auf {@link #HOECHSTENS}); ein fertiges Bild
 * wird einmal kopiert und an das Ziel gegeben. Nicht threadsicher: ein Lese-Thread je Kamera.
 */
public final class UvcNutzlast {

    /** Obergrenze für ein Bild (auch wenn die Kamera mehr angibt): schützt die Surf vor Speicherspitzen. */
    public static final int HOECHSTENS = 4 * 1024 * 1024;

    public interface Ziel {
        void bild(byte[] daten);
    }

    private final byte[] puffer;
    private final UvcBeschreibung.Format format;
    private final int yuy2Bytes;
    private final Ziel ziel;
    private int laenge;
    private int fid = -1;
    private boolean kaputt;
    public int fertig, verworfen;

    public UvcNutzlast(long maxBildBytes, UvcBeschreibung.Format format, int breite, int hoehe, Ziel ziel) {
        long n = maxBildBytes > 0 ? maxBildBytes : (long) breite * hoehe * 2;
        if (format == UvcBeschreibung.Format.YUY2) n = Math.max(n, (long) breite * hoehe * 2);
        this.puffer = new byte[(int) Math.max(1024, Math.min(HOECHSTENS, n))];
        this.format = format;
        this.yuy2Bytes = breite * hoehe * 2;
        this.ziel = ziel;
    }

    /** Ein Paket (z. B. ein isochrones Teilpaket oder ein Bulk-Block mit eigenem Kopf). */
    public void paket(byte[] d, int off, int len) {
        if (d == null || len < 2) return;
        int kopf = d[off] & 0xFF;
        if (kopf < 2 || kopf > len) return;   // kein gültiger Kopf (z. B. leeres Füllpaket)
        int bits = d[off + 1] & 0xFF;
        int f = bits & 0x01;
        boolean ende = (bits & 0x02) != 0, fehler = (bits & 0x40) != 0;
        if (fid >= 0 && f != fid && (laenge > 0 || kaputt)) abschliessen();
        fid = f;
        if (fehler) kaputt = true;
        int n = len - kopf;
        if (n > 0) {
            if (laenge + n > puffer.length) {
                kaputt = true;
            } else if (!kaputt) {
                System.arraycopy(d, off + kopf, puffer, laenge, n);
                laenge += n;
            }
        }
        if (ende) abschliessen();
    }

    private void abschliessen() {
        boolean gut = !kaputt && laenge > 0 && formOk();
        if (gut) {
            byte[] b = new byte[laenge];
            System.arraycopy(puffer, 0, b, 0, laenge);
            fertig++;
            laenge = 0;
            kaputt = false;
            ziel.bild(b);
        } else {
            if (laenge > 0 || kaputt) verworfen++;
            laenge = 0;
            kaputt = false;
        }
    }

    private boolean formOk() {
        if (format == UvcBeschreibung.Format.MJPEG) {
            return laenge >= 4 && (puffer[0] & 0xFF) == 0xFF && (puffer[1] & 0xFF) == 0xD8;
        }
        return laenge == yuy2Bytes;
    }
}
