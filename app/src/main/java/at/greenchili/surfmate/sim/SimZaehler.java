package at.greenchili.surfmate.sim;

import org.json.JSONObject;

import java.util.Calendar;
import java.util.TimeZone;

/**
 * P3 (06.12.2026): Mobile Daten des ganzen Autos im laufenden Abrechnungszeitraum. Rein.
 *
 * <p>Warum selbst zählen: Android (und das BYD-System) gibt das Restvolumen beim Anbieter nicht heraus. Panoptes zählt
 * darum die mobilen Bytes des Geräts ({@code TrafficStats}, seit Gerätestart) selbst mit und rechnet bei Neustart
 * (Zähler kleiner als zuletzt) den neuen Stand als Zuwachs. Kennt der Nutzer sein Volumen und den Stichtag, zeigt die
 * Seite einen geschätzten Rest. Gezählt wird erst ab dem ersten Lauf – davor Verbrauchtes kennt Panoptes nicht
 * ({@code seitMs}).
 */
public final class SimZaehler {

    long zeitraumStart;     // Beginn des Abrechnungszeitraums (ms)
    long verbraucht;        // Bytes im Zeitraum
    long letzterStand = -1; // letzter gelesener Gerätezähler
    long seitMs;            // ab wann im Zeitraum gezählt wird

    /** Beginn des Zeitraums, in dem {@code jetzt} liegt, bei Stichtag 1..28 (lokale Zeit). */
    public static long zeitraumBeginn(long jetztMs, int stichtag, TimeZone tz) {
        int tag = Math.max(1, Math.min(28, stichtag));
        Calendar c = Calendar.getInstance(tz);
        c.setTimeInMillis(jetztMs);
        int heute = c.get(Calendar.DAY_OF_MONTH);
        c.set(Calendar.HOUR_OF_DAY, 0);
        c.set(Calendar.MINUTE, 0);
        c.set(Calendar.SECOND, 0);
        c.set(Calendar.MILLISECOND, 0);
        if (heute < tag) c.add(Calendar.MONTH, -1);
        c.set(Calendar.DAY_OF_MONTH, tag);
        return c.getTimeInMillis();
    }

    /**
     * Ein Messschritt. {@code stand} = mobile Bytes des Geräts seit Start (rx+tx), negativ = nicht lesbar.
     */
    public synchronized void schritt(long stand, long jetztMs, int stichtag, TimeZone tz) {
        long beginn = zeitraumBeginn(jetztMs, stichtag, tz);
        if (zeitraumStart != beginn) {
            boolean ersterLauf = zeitraumStart == 0;
            zeitraumStart = beginn;
            verbraucht = 0;
            seitMs = ersterLauf ? jetztMs : beginn;
        }
        if (stand < 0) return;
        if (letzterStand >= 0) {
            long zuwachs = stand >= letzterStand ? stand - letzterStand : stand;   // Neustart: Zähler fängt bei 0 an
            if (zuwachs > 0) verbraucht += zuwachs;
        }
        letzterStand = stand;
    }

    public synchronized long verbraucht() {
        return verbraucht;
    }

    /** Geschätzter Rest in Bytes oder -1 ohne Volumen. Nie negativ. */
    public static long rest(long volumenMb, long verbrauchtBytes) {
        if (volumenMb <= 0) return -1;
        long v = volumenMb * 1024L * 1024L;
        return Math.max(0, v - verbrauchtBytes);
    }

    public synchronized JSONObject speichern() throws Exception {
        return new JSONObject().put("zeitraumStart", zeitraumStart).put("verbraucht", verbraucht)
                .put("letzterStand", letzterStand).put("seitMs", seitMs);
    }

    public static SimZaehler laden(JSONObject o) {
        SimZaehler z = new SimZaehler();
        if (o != null) {
            z.zeitraumStart = o.optLong("zeitraumStart", 0);
            z.verbraucht = Math.max(0, o.optLong("verbraucht", 0));
            z.letzterStand = o.optLong("letzterStand", -1);
            z.seitMs = o.optLong("seitMs", 0);
        }
        return z;
    }

    /** Antwort für Seite und Handy. {@code sim}: Zustand der SIM (oder null), {@code betreiber} (oder null). */
    public synchronized JSONObject antwort(boolean lesbar, long volumenMb, int stichtag, String sim, String betreiber)
            throws Exception {
        JSONObject r = new JSONObject();
        r.put("zaehlbar", lesbar);
        r.put("sim", sim == null ? JSONObject.NULL : sim);
        r.put("betreiber", betreiber == null || betreiber.isEmpty() ? JSONObject.NULL : betreiber);
        // Ehrlich: das Restvolumen des Anbieters ist nicht abrufbar.
        r.put("anbieterRest", JSONObject.NULL);
        r.put("anbieterRestGrund", "nicht_verfuegbar");
        r.put("verbrauchtBytes", lesbar ? verbraucht : JSONObject.NULL);
        r.put("seitMs", seitMs == 0 ? JSONObject.NULL : seitMs);
        r.put("zeitraumStartMs", zeitraumStart == 0 ? JSONObject.NULL : zeitraumStart);
        r.put("volumenMb", volumenMb > 0 ? volumenMb : JSONObject.NULL);
        r.put("stichtag", stichtag);
        long rest = lesbar ? rest(volumenMb, verbraucht) : -1;
        r.put("restGeschaetztBytes", rest >= 0 ? rest : JSONObject.NULL);
        r.put("geschaetzt", true);
        return r;
    }
}
