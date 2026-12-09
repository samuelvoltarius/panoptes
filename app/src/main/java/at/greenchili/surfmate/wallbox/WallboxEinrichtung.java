package at.greenchili.surfmate.wallbox;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;

/**
 * 0.1.43.41 Rundgang V-9c „Wallbox nur einmal einrichten“.
 *
 * <p>Die Wallbox wird einmal im Auto eingerichtet ({@code wallbox.html}). Cockpit und Home Assistant holen sich
 * diese Einrichtung über {@code GET /api/wallbox/einrichtung} (Vertrag {@link #VERTRAG}) statt eine eigene zu
 * verlangen, und die Tuya-/Modbus-Modelllisten über {@code GET /api/wallbox/modelle} (eine Liste, mit sha256).
 * <ul>
 *   <li>Nie dabei: evcc-API-Schlüssel, HA-Token/Refresh, Tuya-Cloud-Secret, Passwörter der Direkt-Adapter,
 *       Freigaben (Steuern bleibt eine eigene, bewusste Freigabe je Gerät).</li>
 *   <li>Der Tuya {@code localKey} (ohne ihn kann ein anderes Gerät die Box im Heimnetz nicht ansprechen) geht nur mit,
 *       wenn der Besitzer am Auto „Einrichtung mit Cockpit und Home Assistant teilen“ einschaltet ({@link #teilenAn},
 *       Standard aus, Datei {@link #DATEI}) und nur an Kopplungen der Art {@code cockpit} oder {@code homeassistant}.
 *       Der Schalter ist nur am Auto oder mit Login (Heimnetz) umschaltbar, nie über eine Kopplung oder die
 *       Handy-Web-Sitzung.</li>
 * </ul>
 */
public final class WallboxEinrichtung {

    public static final String VERTRAG = "wallbox-einrichtung/1";
    public static final String DATEI = "wallbox_teilen.json";

    private WallboxEinrichtung() {}

    /** Kopplungsarten, die die Einrichtung übernehmen dürfen. */
    public static boolean artDarf(String art) {
        return "cockpit".equals(art) || "homeassistant".equals(art);
    }

    /**
     * Rein: Einrichtung ohne Geheimnisse. {@code schluessel} = Tuya-localKey entschlüsselt mitgeben (nur nach
     * {@link #teilenAn} und für {@link #artDarf}). {@code tuyaModelle} = Modelltabelle (für Version + sha256).
     */
    public static JSONObject ausfuhr(JSONObject k, boolean schluessel, WallboxKonfig.Geheim geheim,
                                     JSONObject tuyaModelle, String tuyaSha256) throws JSONException {
        JSONObject o = new JSONObject();
        o.put("ok", true);
        o.put("vertrag", VERTRAG);
        String q = k == null ? null : WallboxKonfig.quelle(k);
        o.put("quelle", q == null ? JSONObject.NULL : q);
        o.put("eingerichtet", q != null);
        o.put("schluesselGeteilt", schluessel);
        JSONObject e = k == null ? null : k.optJSONObject("evcc");
        if (e != null && !e.optString("url", "").isEmpty()) {
            o.put("evcc", new JSONObject().put("url", e.optString("url"))
                    .put("apiKeyGesetzt", !e.optString("apiKey", "").isEmpty()));
        }
        JSONObject h = k == null ? null : k.optJSONObject("ha");
        if (h != null && !h.optString("url", "").isEmpty()) {
            JSONObject ha = new JSONObject().put("url", h.optString("url"));
            JSONArray lp = h.optJSONArray("ladepunkte");
            ha.put("ladepunkte", lp == null ? new JSONArray() : new JSONArray(lp.toString()));
            o.put("ha", ha);
        }
        JSONObject t = k == null ? null : k.optJSONObject("tuya");
        JSONArray g = t == null ? null : t.optJSONArray("geraete");
        if (g != null && g.length() > 0) {
            JSONArray aus = new JSONArray();
            for (int i = 0; i < g.length(); i++) {
                JSONObject d = g.getJSONObject(i);
                JSONObject a = new JSONObject();
                for (String f : new String[] {"schluessel", "titel", "geraeteId", "ip", "version"}) {
                    if (d.has(f) && !d.isNull(f)) a.put(f, d.get(f));
                }
                a.put("modell", d.has("modell") && !d.isNull("modell") ? d.get("modell") : JSONObject.NULL);
                JSONObject z = d.optJSONObject("zuordnung");
                a.put("zuordnung", z == null ? JSONObject.NULL : new JSONObject(z.toString()));
                String enc = d.optString("localKey", "");
                a.put("localKeyGesetzt", !enc.isEmpty());
                if (schluessel && !enc.isEmpty() && geheim != null) {
                    String klar = geheim.ent(enc);
                    if (klar != null && klar.length() == 16) a.put("localKey", klar);
                }
                aus.put(a);
            }
            o.put("tuya", new JSONObject().put("zugang", t.optString("zugang", "lan")).put("geraete", aus));
        }
        JSONObject m = new JSONObject();
        m.put("pfad", "/api/wallbox/modelle");
        if (tuyaModelle != null) m.put("tuyaVersion", tuyaModelle.opt("version"));
        if (tuyaSha256 != null) m.put("tuyaSha256", tuyaSha256);
        o.put("modelle", m);
        return o;
    }

    /** sha256 (hex) über den Text mit LF-Zeilenenden – gleich im Auto, im Cockpit und im Repo. */
    public static String sha256(String text) {
        if (text == null) return null;
        try {
            byte[] h = MessageDigest.getInstance("SHA-256")
                    .digest(text.replace("\r\n", "\n").getBytes(StandardCharsets.UTF_8));
            StringBuilder s = new StringBuilder();
            for (byte b : h) s.append(String.format("%02x", b & 0xff));
            return s.toString();
        } catch (Exception e) {
            return null;
        }
    }

    /** {@code GET /api/wallbox/modelle}: beide Listen unverändert, je mit sha256. */
    public static JSONObject modelle(String tuyaText, String modbusText) throws JSONException {
        JSONObject o = new JSONObject().put("ok", true);
        if (tuyaText != null) {
            o.put("tuya", new JSONObject(tuyaText));
            o.put("tuyaSha256", sha256(tuyaText));
        }
        if (modbusText != null) {
            o.put("modbus", new JSONObject(modbusText));
            o.put("modbusSha256", sha256(modbusText));
        }
        return o;
    }

    // ------------------------------------------------------------------ Schalter „teilen“ (Datei, Standard aus)

    public static boolean teilenAn(File datei) {
        try {
            if (datei == null || !datei.exists()) return false;
            return new JSONObject(new String(Files.readAllBytes(datei.toPath()), StandardCharsets.UTF_8)).optBoolean("an", false);
        } catch (Exception e) {
            return false;
        }
    }

    public static JSONObject teilenStand(File datei) throws JSONException {
        JSONObject o = new JSONObject().put("an", false);
        try {
            if (datei != null && datei.exists()) {
                JSONObject d = new JSONObject(new String(Files.readAllBytes(datei.toPath()), StandardCharsets.UTF_8));
                o.put("an", d.optBoolean("an", false));
                if (d.has("seit")) o.put("seit", d.optLong("seit"));
            }
        } catch (Exception ignored) {
            // unlesbar = aus
        }
        return o;
    }

    /** Schalter setzen (atomar über eine Temp-Datei). false = nicht gespeichert. */
    public static boolean teilenSetzen(File datei, boolean an, long jetzt) {
        try {
            JSONObject d = new JSONObject().put("an", an).put("seit", jetzt);
            File tmp = new File(datei.getPath() + ".tmp");
            Files.write(tmp.toPath(), d.toString().getBytes(StandardCharsets.UTF_8));
            Files.move(tmp.toPath(), datei.toPath(), StandardCopyOption.REPLACE_EXISTING);
            return teilenAn(datei) == an;
        } catch (Exception e) {
            return false;
        }
    }
}
