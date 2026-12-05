package at.greenchili.surfmate.webcam;

/**
 * 0.1.43.30 USB-Webcam: JNI zu {@code libpanoptes_uvc.so} (isochrones Lesen über usbdevfs, {@code cpp/webcam/uvc_iso.c}).
 * Wird erst geladen, wenn eine isochrone Kamera wirklich startet; ohne Webcam bleibt die Bibliothek ungeladen.
 */
final class UvcIso {

    private static volatile Boolean geladen;

    private UvcIso() {}

    static synchronized boolean laden() {
        if (geladen == null) {
            boolean ok;
            try {
                System.loadLibrary("panoptes_uvc");
                ok = true;
            } catch (Throwable t) {
                ok = false;
            }
            geladen = ok;
        }
        return geladen;
    }

    /** Griff oder 0 bei Fehler. */
    static native long starten(int fd, int endpunkt, int paketBytes, int pakete, int anzahl);

    /** Teilpakete (Längen in {@code laengen}), 0 bei Zeitablauf, &lt; 0 bei Fehler (-19 = Kamera abgezogen). */
    static native int lesen(long griff, byte[] daten, int[] laengen, int wartenMs);

    static native void stoppen(long griff);
}
