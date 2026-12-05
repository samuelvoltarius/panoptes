package at.greenchili.surfmate.webcam;

import android.graphics.ImageFormat;
import android.graphics.Rect;
import android.graphics.YuvImage;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbEndpoint;
import android.hardware.usb.UsbInterface;
import android.hardware.usb.UsbManager;
import android.os.SystemClock;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.util.HashMap;
import java.util.Map;

/**
 * 0.1.43.30 USB-Webcam, App-Prozess: liest eine UVC-Kamera über USB-Host (eigene UVC-Umsetzung, ohne Camera2 und
 * ohne fremde Bibliothek). Bulk-Kameras über {@code UsbDeviceConnection.bulkTransfer}, isochrone über {@link UvcIso}.
 *
 * <p>Läuft nur, solange jemand zuschaut ({@link WebcamDienst} startet und stoppt). Berührt die Fahrzeugkameras nicht:
 * kein cameraserver, kein BYD-Kamera-Dienst, nur das eigene USB-Gerät. Ein Lese-Thread; je Kamera ein Bildpuffer.
 */
final class UsbUvcQuelle {

    private static final String TAG = "PanoptesWebcam";
    static final int ISO_PAKETE = 32, ISO_URBS = 4, ZEIT_MS = 1000;
    static final long KEIN_BILD_MS = 6000;

    interface Ausgang {
        void bild(byte[] jpeg);

        /** zustand: startet, laeuft, fehler; grund kurz, ohne Geräte-Kennungen. */
        void zustand(String zustand, String grund, String format, int breite, int hoehe, int fps);
    }

    private final UsbManager usb;
    private final UsbDevice geraet;
    private final String stufe;
    private final int zielFps;
    private final Ausgang aus;
    private volatile boolean stopp;
    private Thread thread;

    UsbUvcQuelle(UsbManager usb, UsbDevice geraet, String stufe, int zielFps, Ausgang aus) {
        this.usb = usb;
        this.geraet = geraet;
        this.stufe = stufe;
        this.zielFps = zielFps;
        this.aus = aus;
    }

    synchronized void starten() {
        if (thread != null) return;
        stopp = false;
        thread = new Thread(this::laufen, "Panoptes-Webcam");
        thread.setPriority(Thread.NORM_PRIORITY - 1);
        thread.start();
    }

    void stoppen() {
        Thread t;
        synchronized (this) {
            stopp = true;
            t = thread;
            thread = null;
        }
        if (t != null) {
            try {
                t.join(3000);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
        }
    }

    boolean laeuft() {
        Thread t = thread;
        return t != null && t.isAlive();
    }

    private void laufen() {
        UsbDeviceConnection conn = null;
        UsbInterface vc = null, vs0 = null;
        long iso = 0;
        String format = "", grund = "";
        int breite = 0, hoehe = 0, fps = 0;
        aus.zustand("startet", "", "", 0, 0, 0);
        try {
            conn = usb.openDevice(geraet);
            if (conn == null) {
                aus.zustand("fehler", "oeffnen", "", 0, 0, 0);
                return;
            }
            UvcBeschreibung b = UvcBeschreibung.lesen(conn.getRawDescriptors());
            if (b == null || !b.brauchbar()) {
                aus.zustand("nicht_unterstuetzt", "kein_mjpeg_yuy2", "", 0, 0, 0);
                return;
            }
            int[] g = UvcAuswahl.grenze(stufe);
            UvcAuswahl.Wahl wahl = UvcAuswahl.waehle(b, g[0], g[1], zielFps);
            if (wahl == null) {
                aus.zustand("nicht_unterstuetzt", "keine_groesse", "", 0, 0, 0);
                return;
            }
            Map<Integer, UsbInterface> vsAlts = new HashMap<>();
            for (int i = 0; i < geraet.getInterfaceCount(); i++) {
                UsbInterface ui = geraet.getInterface(i);
                if (ui.getId() == b.vsInterface) vsAlts.put(ui.getAlternateSetting(), ui);
                if (ui.getId() == b.vcInterface && ui.getAlternateSetting() == 0) vc = ui;
            }
            vs0 = vsAlts.get(0);
            if (vs0 == null) {
                aus.zustand("nicht_unterstuetzt", "kein_streaming_interface", "", 0, 0, 0);
                return;
            }
            // force=true löst einen Kernel-Treiber (uvcvideo), falls einer gebunden ist; nur dieses Gerät
            if (vc != null) conn.claimInterface(vc, true);
            if (!conn.claimInterface(vs0, true)) {
                aus.zustand("fehler", "interface_belegt", "", 0, 0, 0);
                return;
            }
            conn.setInterface(vs0);

            UvcSteuerung.Antwort ant = aushandeln(conn, b, wahl);
            if (ant == null) {
                aus.zustand("fehler", "aushandeln", "", 0, 0, 0);
                return;
            }
            UvcBeschreibung.Bildgroesse gr = wahl.groesse;
            for (UvcBeschreibung.Bildgroesse x : b.groessen) {
                if (x.formatIndex == ant.formatIndex && x.frameIndex == ant.frameIndex) gr = x;   // was die Kamera nahm
            }
            format = gr.format == UvcBeschreibung.Format.MJPEG ? "mjpeg" : "yuy2";
            breite = gr.breite;
            hoehe = gr.hoehe;
            fps = ant.intervall > 0 ? (int) Math.max(1, Math.round(1e7 / ant.intervall)) : wahl.fps();
            UvcBeschreibung.Alternative alt = UvcAuswahl.alternative(b.alternativen, ant.maxNutzlast);
            UsbInterface altIf = alt != null ? vsAlts.get(alt.alt) : null;
            if (alt == null || altIf == null) {
                aus.zustand("nicht_unterstuetzt", "kein_endpunkt", format, breite, hoehe, fps);
                return;
            }
            long maxBild = ant.maxBildBytes > 0 ? ant.maxBildBytes : gr.maxBildBytes;
            final UvcBeschreibung.Format fmt = gr.format;
            final int w = breite, h = hoehe;
            final long abstand = 1000L / Math.max(1, zielFps);
            final long[] letztes = {0, SystemClock.elapsedRealtime()};   // [letzte Ausgabe, letztes Bild überhaupt]
            UvcNutzlast zus = new UvcNutzlast(maxBild, fmt, w, h, daten -> {
                long jetzt = SystemClock.elapsedRealtime();
                letztes[1] = jetzt;
                if (jetzt - letztes[0] < abstand) return;   // Kamera schneller als nötig: Bild auslassen
                letztes[0] = jetzt;
                byte[] jpeg = fmt == UvcBeschreibung.Format.MJPEG ? daten : yuy2ZuJpeg(daten, w, h);
                if (jpeg != null) aus.bild(jpeg);
            });

            if (alt.isochron) {
                if (!conn.setInterface(altIf)) {
                    aus.zustand("fehler", "alternative", format, breite, hoehe, fps);
                    return;
                }
                if (!UvcIso.laden()) {
                    aus.zustand("fehler", "bibliothek", format, breite, hoehe, fps);
                    return;
                }
                iso = UvcIso.starten(conn.getFileDescriptor(), alt.endpunkt, alt.paketBytes, ISO_PAKETE, ISO_URBS);
                if (iso == 0) {
                    aus.zustand("fehler", "iso_start", format, breite, hoehe, fps);
                    return;
                }
                aus.zustand("laeuft", "", format, breite, hoehe, fps);
                byte[] daten = new byte[ISO_PAKETE * alt.paketBytes];
                int[] laengen = new int[ISO_PAKETE];
                while (!stopp) {
                    int n = UvcIso.lesen(iso, daten, laengen, 500);
                    if (n < 0) {
                        grund = n == -19 ? "abgezogen" : "lesen_" + (-n);
                        break;
                    }
                    int pos = 0;
                    for (int i = 0; i < n; i++) {
                        if (laengen[i] > 0) zus.paket(daten, pos, laengen[i]);
                        pos += laengen[i];
                    }
                    if (SystemClock.elapsedRealtime() - letztes[1] > KEIN_BILD_MS) {
                        grund = "keine_bilder";
                        break;
                    }
                }
            } else {
                UsbEndpoint ep = null;
                for (int i = 0; i < altIf.getEndpointCount(); i++) {
                    if (altIf.getEndpoint(i).getAddress() == alt.endpunkt) ep = altIf.getEndpoint(i);
                }
                if (ep == null) {
                    aus.zustand("nicht_unterstuetzt", "kein_endpunkt", format, breite, hoehe, fps);
                    return;
                }
                aus.zustand("laeuft", "", format, breite, hoehe, fps);
                int groesse = (int) Math.max(ep.getMaxPacketSize(), Math.min(512 * 1024, Math.max(1, ant.maxNutzlast)));
                byte[] puffer = new byte[groesse];
                while (!stopp) {
                    int n = conn.bulkTransfer(ep, puffer, puffer.length, ZEIT_MS);
                    if (n > 0) zus.paket(puffer, 0, n);
                    if (SystemClock.elapsedRealtime() - letztes[1] > KEIN_BILD_MS) {
                        grund = "keine_bilder";
                        break;
                    }
                }
            }
            if (!stopp) aus.zustand("fehler", grund.isEmpty() ? "abbruch" : grund, format, breite, hoehe, fps);
        } catch (Throwable t) {
            Log.w(TAG, "Webcam: " + t.getClass().getSimpleName());
            aus.zustand("fehler", "ausnahme", format, breite, hoehe, fps);
        } finally {
            if (iso != 0) UvcIso.stoppen(iso);
            if (conn != null) {
                try {
                    if (vs0 != null) {
                        conn.setInterface(vs0);   // Alt 0 = Kamera sendet nicht mehr, USB-Bandbreite frei
                        conn.releaseInterface(vs0);
                    }
                    if (vc != null) conn.releaseInterface(vc);
                } catch (Throwable ignored) {
                }
                conn.close();
            }
        }
    }

    /** SET_CUR Probe → GET_CUR Probe → SET_CUR Commit; null bei Fehler. Ältere Kameras kennen nur 26 Bytes. */
    private static UvcSteuerung.Antwort aushandeln(UsbDeviceConnection conn, UvcBeschreibung b, UvcAuswahl.Wahl w) {
        int[] laengen = {UvcSteuerung.laenge(b.bcdUvc), 26};
        for (int len : laengen) {
            byte[] p = UvcSteuerung.probe(len, w.groesse.formatIndex, w.groesse.frameIndex, w.intervall);
            if (conn.controlTransfer(UvcSteuerung.ANFRAGE_RAUS, UvcSteuerung.SET_CUR,
                    UvcSteuerung.wert(UvcSteuerung.VS_PROBE), b.vsInterface, p, len, ZEIT_MS) < 0) continue;
            byte[] a = new byte[len];
            int n = conn.controlTransfer(UvcSteuerung.ANFRAGE_REIN, UvcSteuerung.GET_CUR,
                    UvcSteuerung.wert(UvcSteuerung.VS_PROBE), b.vsInterface, a, len, ZEIT_MS);
            UvcSteuerung.Antwort ant = UvcSteuerung.lesen(a, n);
            if (ant == null) continue;
            if (conn.controlTransfer(UvcSteuerung.ANFRAGE_RAUS, UvcSteuerung.SET_CUR,
                    UvcSteuerung.wert(UvcSteuerung.VS_COMMIT), b.vsInterface, a, n, ZEIT_MS) < 0) continue;
            return ant;
        }
        return null;
    }

    private static final ThreadLocal<ByteArrayOutputStream> JPEG_PUFFER =
            ThreadLocal.withInitial(() -> new ByteArrayOutputStream(64 * 1024));

    static byte[] yuy2ZuJpeg(byte[] yuy2, int w, int h) {
        try {
            ByteArrayOutputStream o = JPEG_PUFFER.get();
            o.reset();
            new YuvImage(yuy2, ImageFormat.YUY2, w, h, null).compressToJpeg(new Rect(0, 0, w, h), 75, o);
            return o.toByteArray();
        } catch (Throwable t) {
            return null;
        }
    }
}
