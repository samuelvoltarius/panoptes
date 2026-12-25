package at.greenchili.surfmate.ble;

import org.json.JSONArray;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 0.1.43.51: Welche gekoppelten Handys sind per Bluetooth da? Der Daemon fragt die App einmal per {@code am broadcast}
 * (Receiver nur mit DUMP erreichbar, Muster {@link BleZaehlung}). Es wird nicht gesucht und nichts eingeschaltet.
 * Geräte erscheinen nur als Kurzwert der Adresse; Namen nur, wenn die Auswahl-Seite danach fragt. Nichts davon ins Log.
 */
public final class HandyBluetooth {

    public static final String AKTION = "at.greenchili.surfmate.BT_HANDYS";
    public static final String RECEIVER = "at.greenchili.surfmate/.receiver.HandyBluetoothReceiver";
    static final int SEKUNDEN = 10;

    /** App-Prozess: wann sich ein Gerät zuletzt verbunden hat (Kurzwert → Zeit seit Systemstart). */
    private static final ConcurrentHashMap<String, Long> ZULETZT = new ConcurrentHashMap<>();

    private HandyBluetooth() {}

    /** Kurzwert der Bluetooth-Adresse (16 Hex-Zeichen), leer bei ungültiger Adresse. */
    public static String kurzwert(String adresse) {
        if (adresse == null || !adresse.matches("(?i)([0-9a-f]{2}:){5}[0-9a-f]{2}")) return "";
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(
                    ("panoptes-handy:" + adresse.toUpperCase(Locale.ROOT)).getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 8; i++) sb.append(String.format(Locale.ROOT, "%02x", d[i] & 0xff));
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }

    /** Aus {@code BluetoothStateMonitor}: ein Gerät hat sich gerade verbunden. */
    public static void verbunden(String adresse, long elapsedMs) {
        String h = kurzwert(adresse);
        if (!h.isEmpty()) ZULETZT.put(h, elapsedMs);
    }

    public static boolean kuerzlich(String kurzwert, long elapsedMs, long seitMs) {
        Long z = ZULETZT.get(kurzwert);
        return z != null && elapsedMs - z >= 0 && elapsedMs - z <= seitMs;
    }

    static String befehl(long seitMs, boolean namen) {
        return "am broadcast -a " + AKTION + " -n " + RECEIVER + " --el seitMs " + Math.max(0L, seitMs)
                + (namen ? " --ez namen true" : "");
    }

    /** Antwort der App {ok, geraete:[{h, da, name?}]} oder null. */
    public static JSONObject fragen(long seitMs, boolean namen) {
        return BleZaehlung.antwort(at.greenchili.surfmate.server.BleApiHandler.shellAus(befehl(seitMs, namen), SEKUNDEN));
    }

    /** TRUE = ein gewähltes Handy ist da, FALSE = sicher keins, null = unklar (keine Antwort, Bluetooth aus). */
    public static Boolean dabei(JSONObject antwort, Set<String> gewaehlt) {
        JSONArray a = antwort == null || !antwort.optBoolean("ok", false) ? null : antwort.optJSONArray("geraete");
        if (a == null) return null;
        boolean gekoppelt = false;
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            if (o == null || !gewaehlt.contains(o.optString("h", ""))) continue;
            gekoppelt = true;
            if (o.optBoolean("da", false)) return true;
        }
        // Keins der gewählten Handys ist noch mit dem Auto gekoppelt: dann lässt sich nichts sagen.
        return gekoppelt ? Boolean.FALSE : null;
    }
}
