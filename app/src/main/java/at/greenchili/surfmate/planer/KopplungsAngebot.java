package at.greenchili.surfmate.planer;

import org.json.JSONObject;

import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/**
 * 0.1.43.28 „Alles verbinden“ (03.12.2026): den Cockpit-Code eines am Auto bestätigten Bündels ins Postfach des
 * eigenen Planer-Kontos legen ({@code POST kopplung-angebot}, Planer-Vertrag §6). Das EV-Cockpit DESSELBEN Kontos holt ihn
 * dort ab und löst ihn selbst bei Panoptes ein (eigene, einzeln trennbare Kopplung).
 *
 * <ul>
 *   <li>Nur mit dem Geräte-Schlüssel des Autos (Typ auto), nie mit dem alten Mitglieds-Schlüssel: der Planer nimmt das
 *       Ablegen nur von verbundenen Autos und nur für die an diesen Schlüssel gebundene Auto-Kennung an.</li>
 *   <li>Der Code steht nur im Rumpf (nie in der URL), nie im Log.</li>
 * </ul>
 */
public final class KopplungsAngebot {

    private KopplungsAngebot() {}

    /** Ergebnis: abgelegt | kein_konto | abgelehnt | netz. */
    public static String ablegen(String code, String adresse, long gueltigMs) {
        String[] kopf = PlanerSchluessel.kopf();
        if (kopf == null || !PlanerSchluessel.KOPF_GERAET.equals(kopf[0])) return "kein_konto";
        String auto;
        try {
            auto = at.greenchili.surfmate.server.EinstellungenApiHandler.autoId();
        } catch (Throwable t) {
            return "kein_konto";
        }
        if (auto == null || auto.isEmpty()) return "kein_konto";
        HttpURLConnection c = null;
        try {
            JSONObject b = new JSONObject().put("auto", auto).put("code", code)
                    .put("gueltig_s", Math.max(30, Math.min(600, gueltigMs / 1000)));
            if (adresse != null && adresse.matches("^https?://[A-Za-z0-9.\\-\\[\\]:]{1,120}$")) b.put("adresse", adresse);
            c = (HttpURLConnection) new URL(PlanerSchluessel.BASIS + "kopplung-angebot").openConnection();
            c.setRequestMethod("POST");
            c.setConnectTimeout(5_000);
            c.setReadTimeout(8_000);
            c.setRequestProperty(kopf[0], kopf[1]);
            c.setRequestProperty("Content-Type", "application/json");
            c.setRequestProperty("Accept", "application/json");
            c.setDoOutput(true);
            try (OutputStream o = c.getOutputStream()) {
                o.write(b.toString().getBytes(StandardCharsets.UTF_8));
            }
            int code2 = c.getResponseCode();
            return code2 == 200 ? "abgelegt" : "abgelehnt";
        } catch (Exception e) {
            return "netz";
        } finally {
            if (c != null) c.disconnect();
        }
    }

    /** Ist Panoptes mit einem Planer-Konto per Geräte-Schlüssel verbunden (Voraussetzung für das Postfach)? */
    public static boolean verbunden() {
        String[] k = PlanerSchluessel.kopf();
        return k != null && PlanerSchluessel.KOPF_GERAET.equals(k[0]);
    }
}
