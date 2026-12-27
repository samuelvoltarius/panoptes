package at.greenchili.surfmate.server;

import at.greenchili.surfmate.byd.BydVehicleData;
import at.greenchili.surfmate.genai.GenAiConfig;
import at.greenchili.surfmate.genai.GenAiContext;
import at.greenchili.surfmate.genai.GenAiRuntime;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/** Laufzeit zu {@link SprachAgentApiHandler}: vorhandene KI, vorhandene Befehlswege, vorhandene Karten-Wege. */
final class SprachAgentKern implements SprachAgentApiHandler.Kern {

    /** Älter als das gilt ein Tempo-Messwert nicht mehr als aktuell. */
    static final long FRISCH_MS = 10_000L;

    private static final ExecutorService NAVI = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "AssistentNavi");
        t.setDaemon(true);
        return t;
    });

    @Override
    public boolean agentAn() {
        try {
            GenAiConfig c = GenAiConfig.fromUnifiedConfig();
            return c.enabled && c.isConfigured() && at.greenchili.surfmate.daemon.CameraDaemon.getGenAiRuntime() != null;
        } catch (Throwable t) {
            return false;
        }
    }

    @Override
    public String kiZiel() {
        try {
            GenAiConfig c = GenAiConfig.fromUnifiedConfig();
            String host = java.net.URI.create(c.baseUrl.trim()).getHost();
            return host == null ? null : c.provider + "|" + host.toLowerCase(java.util.Locale.ROOT);
        } catch (Throwable t) {
            return null;
        }
    }

    @Override
    public boolean vollzugriff() {
        try {
            return at.greenchili.surfmate.auth.FernVollzugriff.get().schalter();
        } catch (Throwable t) {
            return false;
        }
    }

    @Override
    public boolean[] cloudBereit() { return SprachCloudApiHandler.bereit(); }

    @Override
    public boolean stufenModell() {
        try {
            return at.greenchili.surfmate.byd.KlimaStufe.stufenModell();
        } catch (Throwable t) {
            return false;
        }
    }

    @Override
    public JSONObject kontext(String modus) {
        try {
            return GenAiContext.realtimeToolResult(new JSONObject().put("mode", modus));
        } catch (Throwable t) {
            return new JSONObject();
        }
    }

    @Override
    public String fragen(JSONArray nachrichten, JSONObject kontext, String anweisung, String sprache, String name, JSONObject schema)
            throws Exception {
        GenAiRuntime r = at.greenchili.surfmate.daemon.CameraDaemon.getGenAiRuntime();
        if (r == null) throw new IllegalStateException("runtime");
        return r.completeStructured(nachrichten, kontext, GenAiContext.withResponseLanguage(anweisung, sprache), name, schema)
                .optString("text", "{}");
    }

    @Override
    public SprachAgentApiHandler.Lage lage() {
        String gang = null;
        Double tempo = null;
        boolean frei = false;
        try {
            int g = at.greenchili.surfmate.monitor.GearMonitor.gangFrisch();
            if (g != BydVehicleData.UNAVAILABLE) gang = at.greenchili.surfmate.monitor.GearMonitor.gearToString(g);
            BydVehicleData d = at.greenchili.surfmate.byd.BydDataCollector.getInstance().getData();
            long alter = d == null ? Long.MAX_VALUE : System.currentTimeMillis() - d.timestamp;
            if (d != null && alter >= 0 && alter <= FRISCH_MS && !Double.isNaN(d.speedKmh) && d.speedKmh >= 0) tempo = d.speedKmh;
            frei = at.greenchili.surfmate.byd.routing.DrivingSafetyGuard.getMovementBlockReason() == null;
        } catch (Throwable t) {
            return new SprachAgentApiHandler.Lage(null, null, false);   // unbekannt = gesperrt
        }
        return new SprachAgentApiHandler.Lage(gang, tempo, frei);
    }

    @Override
    public Object[] klima(String aktion, long jetzt) throws Exception {
        return LauncherKlimaBefehl.ausfuehren(new JSONObject().put("aktion", aktion).toString(), jetzt, "assistent.klima.");
    }

    @Override
    public Object[] komfort(String aktion, String ziel, long jetzt) throws Exception {
        if ("rollo".equals(aktion)) {   // gehört nicht zum Klimaweg des Launchers, darum hier
            return LauncherKlimaBefehl.senden(new at.greenchili.surfmate.byd.routing.VehicleCommandRouter.SunshadeCommand(
                    "auf".equals(ziel) ? 1 : 2), null, aktion, jetzt, "assistent.");
        }
        return LauncherKlimaBefehl.ausfuehrenDirekt(aktion, ziel, jetzt, "assistent.");
    }

    @Override
    public Object[] fenster(String fenster, String ziel, long jetzt) throws Exception {
        return LauncherFensterBefehl.ausfuehren(new JSONObject().put("fenster", fenster).put("ziel", ziel).toString(), jetzt,
                "assistent.fenster.", true, true);
    }

    @Override
    public Object[] kofferraum(boolean auf, long jetzt) throws Exception {
        return LauncherFensterBefehl.kofferraum(auf, jetzt, "assistent.kofferraum.");
    }

    @Override
    public boolean medientaste(String taste) { return taste != null && VehicleControlApiHandler.dispatchMediaKey(taste); }

    /** Über dieselben Wege wie die Karte ({@code /api/navi/*}: Rundung, Fahrzeug, Ladekarten, Rückzug bei Störung). */
    @Override
    public JSONObject navi(String op, JSONObject anfrage, long hoechstensMs) {
        Future<JSONObject> f = NAVI.submit(() -> {
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            if (!NaviApiHandler.handle("POST", "/api/navi/" + op, anfrage.toString(), b)) return null;
            return koerper(b.toString("UTF-8"));
        });
        try {
            return f.get(hoechstensMs, TimeUnit.MILLISECONDS);
        } catch (Exception e) {
            f.cancel(true);
            return null;
        }
    }

    /** JSON-Körper einer HTTP-Antwort 200; sonst null. */
    static JSONObject koerper(String antwort) {
        int i = antwort.indexOf("\r\n\r\n");
        if (i < 0 || !antwort.startsWith("HTTP/1.1 200")) return null;
        try {
            return new JSONObject(antwort.substring(i + 4));
        } catch (Exception e) {
            return null;
        }
    }

    @Override
    public double[] position() { return NaviApiHandler.autoPosition(); }

    @Override
    public Integer soc() {
        try {
            BydVehicleData v = at.greenchili.surfmate.byd.BydDataCollector.getInstance().getData();
            return v != null && v.socPercent > 0 && v.socPercent <= 100 ? (int) Math.round(v.socPercent) : null;
        } catch (Throwable t) {
            return null;
        }
    }

    @Override
    public double[] zuhause() {
        JSONObject o = zuhauseOrt();
        return o == null ? null : new double[]{o.optDouble("lat"), o.optDouble("lon")};
    }

    @Override
    public String zuhauseId() {
        JSONObject o = zuhauseOrt();
        String id = o == null ? "" : o.optString("id", "");
        return id.isEmpty() ? null : id;
    }

    private static JSONObject zuhauseOrt() {
        JSONArray l = at.greenchili.surfmate.orte.OrteDaemon.listeOhneAbgleich();
        for (int i = 0; l != null && i < l.length(); i++) {
            JSONObject o = l.optJSONObject(i);
            JSONObject e = o == null ? null : o.optJSONObject("eigenschaften");
            if (e == null || !e.optBoolean("zuhause")) continue;
            double lat = o.optDouble("lat", Double.NaN), lon = o.optDouble("lon", Double.NaN);
            if (!Double.isNaN(lat) && !Double.isNaN(lon)) return o;
        }
        return null;
    }
}
