package at.greenchili.surfmate.sprache;

import at.greenchili.surfmate.sprache.cloud.Ton;

import org.json.JSONObject;

import java.util.Base64;

/**
 * App-Seite der Cloud-Stufe: spricht nur mit dem eigenen Kern über Loopback ({@code /api/sprache/v1/…}). Der Kern hält
 * die Schlüssel und prüft Schalter, Freigabe und Aufrufer; die App bekommt nie einen Schlüssel zu sehen.
 */
final class SprachCloudKlient {

    private static final String BASIS = "http://127.0.0.1:" + at.greenchili.surfmate.daemon.CameraDaemon.HTTP_PORT
            + "/api/sprache/v1/";

    private SprachCloudKlient() {}

    /** Stand der Cloud-Stufe; {@code [sttBereit, ttsBereit]}, bei Fehler beides false. */
    static boolean[] stand() {
        JSONObject a = rufe("GET", "cloud", null, 3000);
        if (a == null || !a.optBoolean("ok", false)) return new boolean[] {false, false};
        return new boolean[] {a.optBoolean("sttBereit", false), a.optBoolean("ttsBereit", false)};
    }

    /** Text der Cloud-Erkennung oder null. Der Aufrufer nullt {@code pcm16k} danach. */
    static String hoeren(byte[] pcm16k, String sprache) {
        try {
            JSONObject in = new JSONObject().put("rate", 16000).put("sprache", sprache)
                    .put("pcm", Base64.getEncoder().encodeToString(pcm16k));
            JSONObject a = rufe("POST", "hoeren", in.toString(), 25_000);
            return a != null && a.optBoolean("ok", false) ? a.optString("text", "") : null;
        } catch (Exception e) {
            return null;
        }
    }

    /** Ton der Cloud-Stimme oder null. */
    static Ton sprechen(String text, String sprache) {
        try {
            JSONObject a = rufe("POST", "sprechen", new JSONObject().put("text", text).put("sprache", sprache).toString(), 25_000);
            if (a == null || !a.optBoolean("ok", false)) return null;
            return new Ton(Base64.getDecoder().decode(a.optString("pcm", "")), a.optInt("rate", 0));
        } catch (Exception e) {
            return null;
        }
    }

    private static JSONObject rufe(String methode, String pfad, String rumpf, int lesenMs) {
        java.net.HttpURLConnection c = null;
        try {
            c = (java.net.HttpURLConnection) new java.net.URL(BASIS + pfad).openConnection();
            c.setConnectTimeout(3000);
            c.setReadTimeout(lesenMs);
            c.setRequestMethod(methode);
            if (rumpf != null) {
                c.setDoOutput(true);
                c.setRequestProperty("Content-Type", "application/json");
                c.getOutputStream().write(rumpf.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
            java.io.InputStream s = c.getResponseCode() < 400 ? c.getInputStream() : c.getErrorStream();
            if (s == null) return null;
            java.io.ByteArrayOutputStream b = new java.io.ByteArrayOutputStream();
            byte[] puffer = new byte[8192];
            for (int n; (n = s.read(puffer)) > 0; ) b.write(puffer, 0, n);
            return new JSONObject(b.toString("UTF-8"));
        } catch (Throwable t) {
            return null;
        } finally {
            if (c != null) c.disconnect();
        }
    }
}
