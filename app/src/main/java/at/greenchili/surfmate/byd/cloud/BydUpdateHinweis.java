package at.greenchili.surfmate.byd.cloud;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * 0.1.43.59: wertet die Antwort von {@code getOtaVersion} aus (Software-Update von BYD fürs Auto). Rein, nur Anzeige.
 *
 * <p>Alle Texte kommen von außen: Hier werden sie gekürzt und von Steuerzeichen und HTML befreit; die Seite setzt sie
 * zusätzlich nur als Text ein. In Meldungen steht nie ein BYD-Text, nur die geprüfte Versionsnummer.
 */
public final class BydUpdateHinweis {

    static final int VERSION_MAX = 60, TEXT_MAX = 1500;
    /** Älter wird der Hinweis nicht mehr gezeigt (Konto weg, Abruf scheitert dauernd). */
    public static final long MAX_ALTER_MS = 14L * CloudTagesAbruf.TAG_MS;

    private BydUpdateHinweis() {}

    /**
     * {@code {stand, da, aktuell, neu, status, dauerMin, neues:[…]}} oder null, wenn die Antwort weder eine aktuelle noch
     * eine neue Version enthält. {@code dauerMin} fehlt, wenn BYD nichts Brauchbares nennt.
     */
    public static JSONObject auswerten(JSONObject a, long jetzt) throws Exception {
        if (a == null) return null;
        String aktuell = version(a.opt("currentVersion")), neu = version(a.opt("updateVersion"));
        if (aktuell.isEmpty() && neu.isEmpty()) return null;
        JSONObject o = new JSONObject().put("stand", jetzt).put("aktuell", aktuell).put("neu", neu)
                .put("da", !neu.isEmpty() && !neu.equals(aktuell)).put("status", status(a.opt("upgradeStatus")));
        int dauer = dauerMin(a.opt("estimateUpgradeTime"));
        if (dauer > 0) o.put("dauerMin", dauer);
        JSONArray neues = new JSONArray();
        for (String k : new String[]{"functionAddition", "functionOptimization", "functionDescription"}) {
            String t = text(a.opt(k));
            if (!t.isEmpty()) neues.put(t);
        }
        return o.put("neues", neues);
    }

    /** Versionsnummer: nur harmlose Zeichen, sonst leer (dann gibt es keinen Hinweis statt eines falschen). */
    static String version(Object roh) {
        String v = roh instanceof String || roh instanceof Number ? String.valueOf(roh).trim() : "";
        return v.length() <= VERSION_MAX && v.matches("[A-Za-z0-9][A-Za-z0-9 ._()/+-]*") ? v : "";
    }

    /** Status in Worten; unbekannte Zahlen bleiben „unbekannt“. */
    static String status(Object roh) {
        int s;
        try {
            s = Integer.parseInt(String.valueOf(roh).trim());
        } catch (NumberFormatException e) {
            return "unbekannt";
        }
        switch (s) {
            case 0: return "ruht";
            case 1: return "verfuegbar";
            case 2: case 5: return "geplant";
            case 3: return "laeuft";
            case 4: return "bereit";
            case 6: return "plan_abgebrochen";
            default: return "unbekannt";
        }
    }

    /**
     * Dauer in Minuten. BYD nennt die Einheit nicht; das bekannte Beispiel (7200) passt nur zu Sekunden. Darum gilt nur
     * ein Wert, der als Sekunden 10 min bis 6 h ergibt, sonst 0 = nichts anzeigen.
     */
    static int dauerMin(Object roh) {
        long s;
        try {
            s = Long.parseLong(String.valueOf(roh).trim());
        } catch (NumberFormatException e) {
            return 0;
        }
        return s >= 600L && s <= 21_600L ? (int) Math.round(s / 60.0) : 0;
    }

    /** Fremder Text: ohne HTML und Steuerzeichen, höchstens {@link #TEXT_MAX} Zeichen. */
    static String text(Object roh) {
        if (!(roh instanceof String)) return "";
        String t = (String) roh;
        if (t.length() > 20_000) t = t.substring(0, 20_000);
        t = t.replaceAll("(?i)<\\s*(br|/p|/li|/div)\\s*/?\\s*>", "\n").replaceAll("<[^<>]{0,500}>", "")
                .replaceAll("[\\p{Cc}\\p{Cf}&&[^\n]]", " ").replaceAll("[ ]*\n[ \n]*", "\n").trim();
        return t.length() <= TEXT_MAX ? t : t.substring(0, TEXT_MAX).trim() + " …";
    }

    /** Gespeicherter Hinweis, solange er gilt; sonst null. */
    public static JSONObject gueltig(JSONObject hinweis, long jetzt) {
        if (hinweis == null) return null;
        long s = hinweis.optLong("stand", 0L);
        return s <= 0L || s > jetzt || jetzt - s > MAX_ALTER_MS ? null : hinweis;
    }

    /** Version, die jetzt gemeldet werden soll, sonst null: Schalter an, Update da, diese Version noch nie gemeldet. */
    public static String zuMelden(boolean schalter, JSONObject hinweis, String gemeldet, long jetzt) {
        JSONObject h = gueltig(hinweis, jetzt);
        if (!schalter || h == null || !h.optBoolean("da", false)) return null;
        String neu = version(h.opt("neu"));
        return neu.isEmpty() || neu.equals(gemeldet) ? null : neu;
    }
}
