package at.greenchili.surfmate.server;

import at.greenchili.surfmate.ble.BleZaehlung;

import org.json.JSONObject;

import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

/**
 * 0.1.16: {@code GET /api/ble/zaehlen} – Lese-Endpunkt „BLE-Zählen“ (siehe {@link BleZaehlung}). Der Daemon stößt
 * den Scan in der App an ({@code am broadcast}, Receiver nur mit DUMP erreichbar) und gibt nur Anzahl und grobe
 * Typen zurück. Schaltet nie Bluetooth oder den Standortdienst ein. Höchstens ein Scan je {@link #ABSTAND_MS}
 * (sonst kommt das letzte Ergebnis mit {@code alterMs}).
 */
public final class BleApiHandler {

    static final long ABSTAND_MS = 30_000L;

    /** Shell-Ausführung (im Test ersetzt). */
    interface Shell {
        String aus(String cmd, int sekunden);
    }

    static Shell shell = BleApiHandler::shellAus;
    private static JSONObject letztes;
    private static long letztesAm;

    private BleApiHandler() {}

    /** 0.1.43.51 {@code /api/ble/handys}: gekoppelte Handys zeigen (GET) und für „Fahrt ohne dein Handy“ wählen (POST). */
    public static boolean handys(String method, String body, OutputStream out) throws Exception {
        if ("POST".equals(method)) {
            java.util.Map<String, String> neu = new java.util.LinkedHashMap<>();
            org.json.JSONArray a;
            try {
                a = new JSONObject(body == null || body.isEmpty() ? "{}" : body).optJSONArray("handys");
            } catch (org.json.JSONException e) {
                a = null;
            }
            if (a == null) {
                HttpResponse.sendJson(out, 400, "{\"ok\":false,\"error\":\"handys_fehlt\"}");
                return true;
            }
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.optJSONObject(i);
                if (o != null) neu.put(o.optString("h", ""), o.optString("name", ""));
            }
            boolean ok = at.greenchili.surfmate.surveillance.WarnungenKonfig.handysSpeichern(neu);
            HttpResponse.sendJson(out, ok ? 200 : 500, new JSONObject().put("ok", ok).toString());
            return true;
        }
        if (!"GET".equals(method)) {
            HttpResponse.sendJson(out, 405, "{\"ok\":false,\"error\":\"nur_get\"}");
            return true;
        }
        HttpResponse.sendJson(out, handyListe(
                at.greenchili.surfmate.ble.HandyBluetooth.fragen(0L, true),
                at.greenchili.surfmate.surveillance.WarnungenKonfig.handys()).toString());
        return true;
    }

    /** Liste für die Auswahl; ein gewähltes, aber nicht mehr gekoppeltes Handy bleibt sichtbar und abwählbar. */
    static JSONObject handyListe(JSONObject antwort, java.util.Map<String, String> gewaehlt) throws Exception {
        JSONObject r = new JSONObject();
        org.json.JSONArray liste = new org.json.JSONArray();
        java.util.Set<String> drin = new java.util.HashSet<>();
        org.json.JSONArray a = antwort == null ? null : antwort.optJSONArray("geraete");
        for (int i = 0; a != null && i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            String h = o == null ? "" : o.optString("h", "");
            if (h.isEmpty() || !drin.add(h)) continue;
            liste.put(new JSONObject().put("h", h).put("name", o.optString("name", ""))
                    .put("da", o.optBoolean("da", false)).put("gewaehlt", gewaehlt.containsKey(h)));
        }
        for (java.util.Map.Entry<String, String> e : gewaehlt.entrySet()) {
            if (drin.add(e.getKey())) {
                liste.put(new JSONObject().put("h", e.getKey()).put("name", e.getValue()).put("da", false).put("gewaehlt", true));
            }
        }
        r.put("ok", true).put("handys", liste);
        if (a == null) r.put("zustand", antwort == null ? "app_antwortet_nicht" : antwort.optString("zustand", "unbekannt"));
        return r;
    }

    public static boolean handle(String method, String path, OutputStream out) throws Exception {
        String p = path.contains("?") ? path.substring(0, path.indexOf('?')) : path;
        if (!p.equals("/api/ble/zaehlen")) return false;
        if (!"GET".equals(method)) {
            HttpResponse.sendJson(out, 405, "{\"ok\":false,\"error\":\"nur_get\"}");
            return true;
        }
        HttpResponse.sendJson(out, zaehlen(System.currentTimeMillis()).toString());
        return true;
    }

    static synchronized JSONObject zaehlen(long jetzt) throws Exception {
        if (letztes != null && jetzt - letztesAm < ABSTAND_MS) {
            return new JSONObject(letztes.toString()).put("alterMs", jetzt - letztesAm);
        }
        JSONObject r = BleZaehlung.ausAmAusgabe(shell.aus(BleZaehlung.amBefehl(), 25));
        if (r == null) r = BleZaehlung.nicht("app_antwortet_nicht");
        letztes = r;
        letztesAm = jetzt;
        return new JSONObject(r.toString()).put("alterMs", 0);
    }

    static synchronized void vergessen() {
        letztes = null;
        letztesAm = 0;
    }

    public static String shellAus(String cmd, int sekunden) {
        try {
            Process pr = new ProcessBuilder("sh", "-c", cmd).redirectErrorStream(true).start();
            // Aufpasser: hängt am broadcast, wird der Prozess beendet, damit das Lesen unten nie ewig blockiert
            Thread wache = new Thread(() -> {
                try {
                    if (!pr.waitFor(sekunden, java.util.concurrent.TimeUnit.SECONDS)) pr.destroyForcibly();
                } catch (InterruptedException ignored) { }
            }, "BleZaehlen-Wache");
            wache.setDaemon(true);
            wache.start();
            java.io.ByteArrayOutputStream b = new java.io.ByteArrayOutputStream();
            try (InputStream in = pr.getInputStream()) {
                byte[] buf = new byte[4096];
                int n;
                while ((n = in.read(buf)) != -1) b.write(buf, 0, n);
            }
            if (!pr.waitFor(sekunden, java.util.concurrent.TimeUnit.SECONDS)) pr.destroyForcibly();
            return new String(b.toByteArray(), StandardCharsets.UTF_8);
        } catch (Exception e) {
            return "";
        }
    }
}
