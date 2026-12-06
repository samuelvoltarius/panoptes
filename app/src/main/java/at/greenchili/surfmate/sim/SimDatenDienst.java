package at.greenchili.surfmate.sim;

import at.greenchili.surfmate.logging.DaemonLogger;

import org.json.JSONObject;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.TimeZone;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * P3 (06.12.2026): zählt alle 5 Minuten die mobilen Bytes des Geräts mit ({@link SimZaehler}). Kern-Prozess.
 * Nur lokal, nichts geht hinaus. Einstellungen im Abschnitt {@code simDaten} ({@code volumenMb}, {@code stichtag}).
 */
public final class SimDatenDienst {

    private static final DaemonLogger LOG = DaemonLogger.getInstance("SimDaten");
    public static final String ABSCHNITT = "simDaten";
    private static final long TAKT_MIN = 5;

    private static volatile SimZaehler zaehler;
    private static volatile boolean lesbar;
    private static ScheduledExecutorService takt;

    private SimDatenDienst() {}

    private static File datei() {
        return new File(at.greenchili.surfmate.util.DaemonStorage.path("sim_daten.json"));
    }

    static synchronized SimZaehler zaehler() {
        if (zaehler == null) {
            JSONObject o = null;
            try {
                File f = datei();
                if (f.isFile()) o = new JSONObject(new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8));
            } catch (Throwable ignored) { }
            zaehler = SimZaehler.laden(o);
        }
        return zaehler;
    }

    public static synchronized void starten() {
        if (takt != null) return;
        takt = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "SimDaten");
            t.setDaemon(true);
            return t;
        });
        takt.scheduleWithFixedDelay(SimDatenDienst::messen, 20, TAKT_MIN * 60, TimeUnit.SECONDS);
    }

    /** Mobile Bytes des Geräts seit Start, oder -1. */
    static long geraeteStand() {
        try {
            long rx = android.net.TrafficStats.getMobileRxBytes();
            long tx = android.net.TrafficStats.getMobileTxBytes();
            if (rx == android.net.TrafficStats.UNSUPPORTED || tx == android.net.TrafficStats.UNSUPPORTED
                    || rx < 0 || tx < 0) return -1;
            return rx + tx;
        } catch (Throwable t) {
            return -1;
        }
    }

    static synchronized void messen() {
        try {
            long stand = geraeteStand();
            lesbar = stand >= 0;
            SimZaehler z = zaehler();
            z.schritt(stand, System.currentTimeMillis(), stichtag(einstellungen()), TimeZone.getDefault());
            File f = datei();
            File tmp = new File(f.getPath() + ".tmp");
            Files.write(tmp.toPath(), z.speichern().toString().getBytes(StandardCharsets.UTF_8));
            if (!tmp.renameTo(f)) {
                Files.write(f.toPath(), z.speichern().toString().getBytes(StandardCharsets.UTF_8));
                tmp.delete();
            }
        } catch (Throwable t) {
            LOG.warn("messen: " + t.getClass().getSimpleName());
        }
    }

    static JSONObject einstellungen() {
        try {
            JSONObject a = at.greenchili.surfmate.config.UnifiedConfigManager.loadConfig().optJSONObject(ABSCHNITT);
            return a != null ? a : new JSONObject();
        } catch (Throwable t) {
            return new JSONObject();
        }
    }

    static int stichtag(JSONObject a) {
        int s = a.optInt("stichtag", 1);
        return s < 1 || s > 28 ? 1 : s;
    }

    static long volumenMb(JSONObject a) {
        long v = a.optLong("volumenMb", 0);
        return v < 0 || v > 10_000_000L ? 0 : v;
    }

    private static String prop(String name) {
        try {
            Object v = Class.forName("android.os.SystemProperties").getMethod("get", String.class).invoke(null, name);
            String s = v == null ? "" : v.toString().trim();
            int komma = s.indexOf(',');
            if (komma >= 0) s = s.substring(0, komma).trim();   // Doppel-SIM: erste Karte
            return s.isEmpty() ? null : s;
        } catch (Throwable t) {
            return null;
        }
    }

    /** SIM-Zustand vereinfacht: bereit, fehlt, gesperrt, unbekannt. */
    static String simZustand(String roh) {
        if (roh == null) return "unbekannt";
        switch (roh.toUpperCase(java.util.Locale.ROOT)) {
            case "READY": case "LOADED": return "bereit";
            case "ABSENT": case "NOT_READY": return "fehlt";
            case "PIN_REQUIRED": case "PUK_REQUIRED": case "NETWORK_LOCKED": case "PERM_DISABLED": return "gesperrt";
            default: return "unbekannt";
        }
    }

    /** Antwort für {@code GET /api/sim}. Misst vorher frisch (billig). */
    public static JSONObject stand() throws Exception {
        messen();
        JSONObject a = einstellungen();
        String betreiber = prop("gsm.sim.operator.alpha");
        if (betreiber == null) betreiber = prop("gsm.operator.alpha");
        return zaehler().antwort(lesbar, volumenMb(a), stichtag(a), simZustand(prop("gsm.sim.state")), betreiber);
    }

    /** {@code POST /api/sim}: {volumenMb, stichtag}. Null bei Fehler. */
    public static String einstellen(JSONObject req) {
        java.util.Map<String, Object> w = new java.util.LinkedHashMap<>();
        if (req.has("volumenMb")) {
            long v = req.optLong("volumenMb", -1);
            if (v < 0 || v > 10_000_000L) return "volumen_ungueltig";
            w.put("volumenMb", v);
        }
        if (req.has("stichtag")) {
            int s = req.optInt("stichtag", -1);
            if (s < 1 || s > 28) return "stichtag_ungueltig";
            w.put("stichtag", s);
        }
        if (w.isEmpty()) return "nichts";
        return at.greenchili.surfmate.config.UnifiedConfigManager.updateValues(ABSCHNITT, w) ? null : "speichern";
    }
}
