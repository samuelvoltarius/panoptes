package at.greenchili.surfmate.webcam;

import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraManager;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbManager;
import android.os.Handler;
import android.os.HandlerThread;
import android.util.Base64;
import android.util.Log;

import org.json.JSONObject;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.nio.charset.StandardCharsets;

/**
 * 0.1.43.30 USB-Webcam, App-Prozess (nur Hauptprozess). Der Kern (uid shell) darf kein USB öffnen, darum sitzt die
 * Webcam hier und reicht Stand und Bilder über {@code POST /api/webcam/einspeisen} an den Kern.
 *
 * <p>Ab Werk aus. Solange {@code webcam.aktiv} aus ist, liest der Dienst nur alle {@link #TAKT_AUS_MS} den Schalter
 * ({@code GET /api/webcam/status}); es gibt keinen USB-Empfänger, keine Rückfrage, keine Last. Ist er an:
 * <ol>
 *   <li>Anstecken/Abziehen über einen zur Laufzeit angemeldeten Empfänger (kein Manifest-Filter, sonst fragte Android
 *       bei jedem Anstecken „Panoptes öffnen?“ auch mit Schalter aus).</li>
 *   <li>Erkannte Video-Geräte (Klasse 0x0E): EINE Rückfrage zur USB-Berechtigung je Anstecken, nur im sicheren Stand
 *       (Kern sagt {@code sichererStand}); sonst wartet sie.</li>
 *   <li>Bilder nur, solange der Kern {@code gefragt} meldet (jemand schaut zu); sonst ist die Kamera zu.</li>
 * </ol>
 *
 * <p>Camera2 (External) wird nur ERKANNT ({@code camera2Extern} im Stand), nie geöffnet: Ein Camera2-Gerät liefe
 * über den cameraserver und könnte mit den Fahrzeugkameras um Ressourcen konkurrieren. USB-Host berührt sie nicht.
 */
public final class WebcamDienst {

    private static final String TAG = "PanoptesWebcam";
    static final String AKTION_ERLAUBNIS = "at.greenchili.surfmate.webcam.ERLAUBNIS";
    static final long TAKT_AUS_MS = 60_000L, TAKT_BEREIT_MS = 2_000L, TAKT_OHNE_KAMERA_MS = 10_000L;
    static final int ZIEL_FPS = 10;

    private static WebcamDienst einer;

    private final Context ctx;
    private final Handler h;
    private UsbManager usb;
    private boolean empfaengerAn;
    private UsbDevice geraet;
    private String gefragtFuer;   // Gerät, für das in diesem Anstecken schon gefragt wurde
    private UsbUvcQuelle quelle;
    private volatile JSONObject stand = new JSONObject();
    private final Object bildSperre = new Object();
    private byte[] wartendesBild;
    private Thread sender;
    private volatile boolean aktiv, gefragt, sichererStand;
    private volatile String stufe = "niedrig";

    private final Runnable taktLauf = this::takt;

    private final BroadcastReceiver empfaenger = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            String a = i.getAction();
            if (UsbManager.ACTION_USB_DEVICE_DETACHED.equals(a)) {
                UsbDevice d = i.getParcelableExtra(UsbManager.EXTRA_DEVICE);
                h.post(() -> abgezogen(d));
            } else if (UsbManager.ACTION_USB_DEVICE_ATTACHED.equals(a) || AKTION_ERLAUBNIS.equals(a)) {
                h.post(WebcamDienst.this::pruefen);
            }
        }
    };

    private WebcamDienst(Context ctx) {
        this.ctx = ctx.getApplicationContext();
        HandlerThread t = new HandlerThread("Panoptes-WebcamDienst");
        t.start();
        this.h = new Handler(t.getLooper());
    }

    /** Aus {@code SurfMateApplication.onCreate}, nur Hauptprozess. Idempotent. */
    public static synchronized void starten(Context ctx) {
        if (einer != null) return;
        einer = new WebcamDienst(ctx);
        einer.h.postDelayed(einer.taktLauf, 20_000L);   // nicht in den Startlauf drängen
    }

    // ------------------------------------------------------------------ Takt

    private void takt() {
        long naechster;
        try {
            naechster = taktEinmal();
        } catch (Throwable t) {
            Log.w(TAG, "Takt: " + t.getClass().getSimpleName());
            naechster = TAKT_AUS_MS;
        }
        h.removeCallbacks(taktLauf);   // genau eine Takt-Kette, auch wenn der Sender einen Takt vorzieht
        h.postDelayed(taktLauf, naechster);
    }

    private long taktEinmal() {
        if (!aktiv) {
            // Schalter aus (oder noch unbekannt): nur lesen, nichts schreiben, nichts protokollieren
            JSONObject st = holen("/api/webcam/status");
            if (st == null || !st.optBoolean("aktiv", false)) {
                abschalten();
                return TAKT_AUS_MS;
            }
        }
        JSONObject antwort = melden(null);
        if (antwort == null) return TAKT_AUS_MS;   // Kern nicht erreichbar
        aktiv = antwort.optBoolean("aktiv", false);
        gefragt = antwort.optBoolean("gefragt", false);
        sichererStand = antwort.optBoolean("sichererStand", false);
        stufe = antwort.optString("aufloesung", "niedrig");
        if (!aktiv) {
            abschalten();
            return TAKT_AUS_MS;
        }
        einschalten();
        pruefen();
        if (geraet == null) return TAKT_OHNE_KAMERA_MS;
        if (quelle != null && !quelle.laeuft()) quelle = null;   // Fehler/abgezogen: nächster Takt startet neu
        if (gefragt && quelle == null && usb.hasPermission(geraet)) {
            quelle = new UsbUvcQuelle(usb, geraet, stufe, ZIEL_FPS, ausgang);
            quelle.starten();
        } else if (!gefragt && quelle != null) {
            quelle.stoppen();
            quelle = null;
            setzeStand("bereit", "", null);
        }
        return TAKT_BEREIT_MS;
    }

    private void einschalten() {
        if (empfaengerAn) return;
        usb = (UsbManager) ctx.getSystemService(Context.USB_SERVICE);
        IntentFilter f = new IntentFilter();
        f.addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED);
        f.addAction(UsbManager.ACTION_USB_DEVICE_DETACHED);
        f.addAction(AKTION_ERLAUBNIS);
        ctx.registerReceiver(empfaenger, f, null, h);
        empfaengerAn = true;
        Log.i(TAG, "USB-Webcam an: Empfänger angemeldet");
    }

    private void abschalten() {
        if (quelle != null) {
            quelle.stoppen();
            quelle = null;
        }
        if (empfaengerAn) {
            try {
                ctx.unregisterReceiver(empfaenger);
            } catch (Throwable ignored) {
            }
            empfaengerAn = false;
            Log.i(TAG, "USB-Webcam aus: Empfänger abgemeldet");
        }
        geraet = null;
        gefragtFuer = null;
        synchronized (bildSperre) {
            wartendesBild = null;
        }
    }

    // ------------------------------------------------------------------ Gerät

    private void pruefen() {
        if (!aktiv || usb == null) return;
        boolean host = ctx.getPackageManager().hasSystemFeature(PackageManager.FEATURE_USB_HOST);
        UsbDevice d = null;
        try {
            for (UsbDevice x : usb.getDeviceList().values()) {
                if (istVideo(x)) {
                    d = x;
                    break;
                }
            }
        } catch (Throwable ignored) {
        }
        if (d == null) {
            if (geraet != null) abgezogen(geraet);
            setzeStand(host ? "keine_kamera" : "kein_usb_host", "", null);
            return;
        }
        if (geraet == null || !geraet.getDeviceName().equals(d.getDeviceName())) {
            geraet = d;
            Log.i(TAG, "USB-Webcam erkannt (Klasse Video)");
        }
        if (usb.hasPermission(d)) {
            if (quelle == null) setzeStand("bereit", "", d);
            return;
        }
        String schluessel = d.getDeviceName();
        if (!sichererStand) {
            setzeStand("berechtigung_fehlt", "wartet_auf_stand", d);
            return;
        }
        if (!schluessel.equals(gefragtFuer)) {
            gefragtFuer = schluessel;
            Intent i = new Intent(AKTION_ERLAUBNIS).setPackage(ctx.getPackageName());
            PendingIntent pi = PendingIntent.getBroadcast(ctx, 0, i, PendingIntent.FLAG_UPDATE_CURRENT);
            usb.requestPermission(d, pi);
            Log.i(TAG, "Rückfrage zur USB-Berechtigung gezeigt");
        }
        setzeStand("berechtigung_fehlt", "abgelehnt_oder_offen", d);
    }

    private void abgezogen(UsbDevice d) {
        if (geraet == null || (d != null && !geraet.getDeviceName().equals(d.getDeviceName()))) return;
        if (quelle != null) {
            quelle.stoppen();
            quelle = null;
        }
        geraet = null;
        gefragtFuer = null;   // neues Anstecken = neue Rückfrage
        setzeStand("keine_kamera", "abgezogen", null);
        melden(null);
    }

    static boolean istVideo(UsbDevice d) {
        int[] k = new int[d.getInterfaceCount()];
        for (int i = 0; i < k.length; i++) k[i] = d.getInterface(i).getInterfaceClass();
        return UvcBeschreibung.istVideoGeraet(d.getDeviceClass(), k);
    }

    private boolean camera2Extern() {
        try {
            CameraManager cm = (CameraManager) ctx.getSystemService(Context.CAMERA_SERVICE);
            for (String id : cm.getCameraIdList()) {
                Integer f = cm.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING);
                if (f != null && f == CameraCharacteristics.LENS_FACING_EXTERNAL) return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private void setzeStand(String zustand, String grund, UsbDevice d) {
        JSONObject s = new JSONObject();
        try {
            JSONObject alt = stand;
            s.put("zustand", zustand);
            s.put("grund", grund);
            s.put("weg", "usb_host");
            s.put("usbHost", ctx.getPackageManager().hasSystemFeature(PackageManager.FEATURE_USB_HOST));
            boolean neuesGeraet = d != null && !d.getDeviceName().equals(alt.optString("_geraet", ""));
            s.put("camera2Extern", neuesGeraet ? camera2Extern() : alt.optBoolean("camera2Extern", false));
            if (d != null) {
                s.put("_geraet", d.getDeviceName());
                String n = d.getProductName();
                s.put("name", n != null ? n : "USB-Webcam");
            }
            for (String k : new String[]{"format", "breite", "hoehe", "fps"}) {
                if (("laeuft".equals(zustand) || "startet".equals(zustand)) && alt.has(k)) s.put(k, alt.get(k));
            }
        } catch (Exception ignored) {
        }
        stand = s;
    }

    // ------------------------------------------------------------------ Bilder

    private final UsbUvcQuelle.Ausgang ausgang = new UsbUvcQuelle.Ausgang() {
        @Override
        public void bild(byte[] jpeg) {
            synchronized (bildSperre) {
                wartendesBild = jpeg;   // neuestes gewinnt, älteres verfällt
                bildSperre.notifyAll();
            }
            senderSicher();
        }

        @Override
        public void zustand(String zustand, String grund, String format, int breite, int hoehe, int fps) {
            setzeStand(zustand, grund, geraet);
            try {
                JSONObject s = stand;
                if (!format.isEmpty()) s.put("format", format);
                if (breite > 0) s.put("breite", breite).put("hoehe", hoehe).put("fps", fps);
            } catch (Exception ignored) {
            }
            Log.i(TAG, "Webcam " + zustand + (grund.isEmpty() ? "" : " (" + grund + ")")
                    + (breite > 0 ? " " + format + " " + breite + "x" + hoehe + "@" + fps : ""));
            h.post(() -> melden(null));
        }
    };

    private synchronized void senderSicher() {
        if (sender != null && sender.isAlive()) return;
        sender = new Thread(() -> {
            while (true) {
                byte[] b;
                synchronized (bildSperre) {
                    long bis = System.currentTimeMillis() + 5000;
                    while (wartendesBild == null && System.currentTimeMillis() < bis) {
                        try {
                            bildSperre.wait(1000);
                        } catch (InterruptedException e) {
                            return;
                        }
                    }
                    b = wartendesBild;
                    wartendesBild = null;
                }
                if (b == null) return;   // 5 s nichts: Sender endet, startet beim nächsten Bild neu
                JSONObject a = melden(b);
                if (a != null && !a.optBoolean("gefragt", true)) h.post(taktLauf);   // niemand schaut mehr: gleich zu
            }
        }, "Panoptes-WebcamSender");
        sender.start();
    }


    /** POST an den Kern; Antwort oder null. Bild als Base64 (der Kern liest Bodys als Text). */
    private JSONObject melden(byte[] bild) {
        HttpURLConnection c = null;
        try {
            JSONObject s = new JSONObject(stand.toString());
            s.remove("_geraet");
            JSONObject req = new JSONObject().put("stand", s);
            if (bild != null) req.put("bild", Base64.encodeToString(bild, Base64.NO_WRAP));
            byte[] body = req.toString().getBytes(StandardCharsets.UTF_8);
            c = at.greenchili.surfmate.util.DaemonHttpClient.open("/api/webcam/einspeisen", "POST", 2000, 4000);
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/json");
            c.setFixedLengthStreamingMode(body.length);
            try (OutputStream o = c.getOutputStream()) {
                o.write(body);
            }
            if (c.getResponseCode() != 200) return null;
            try (InputStream in = c.getInputStream()) {
                byte[] r = lesen(in, 16 * 1024);
                JSONObject a = new JSONObject(new String(r, StandardCharsets.UTF_8));
                gefragt = a.optBoolean("gefragt", false);
                return a;
            }
        } catch (Throwable t) {
            return null;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private static JSONObject holen(String pfad) {
        HttpURLConnection c = null;
        try {
            c = at.greenchili.surfmate.util.DaemonHttpClient.open(pfad, "GET", 2000, 4000);
            if (c.getResponseCode() != 200) return null;
            try (InputStream in = c.getInputStream()) {
                return new JSONObject(new String(lesen(in, 16 * 1024), StandardCharsets.UTF_8));
            }
        } catch (Throwable t) {
            return null;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private static byte[] lesen(InputStream in, int max) throws java.io.IOException {
        java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream();
        byte[] b = new byte[2048];
        int n;
        while ((n = in.read(b)) > 0 && o.size() < max) o.write(b, 0, n);
        return o.toByteArray();
    }
}
