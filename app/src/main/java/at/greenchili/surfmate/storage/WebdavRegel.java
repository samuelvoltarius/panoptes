package at.greenchili.surfmate.storage;

import at.greenchili.surfmate.automation.HttpExternRegel;

import org.json.JSONException;
import org.json.JSONObject;

import java.net.URI;
import java.util.Collection;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;

/**
 * Kopie behaltener Aufnahmen auf den eigenen WebDAV-Speicher (0.1.43.51): alle Entscheidungen, rein und ohne Netz.
 *
 * <ul>
 *   <li>ab Werk aus; nur Aufnahmen, die der Nutzer „behalten“ hat;</li>
 *   <li>das Auto hängt am Mobilfunk: Grenze je Monat und je Datei, auch abgebrochene Versuche zählen mit;</li>
 *   <li>Ziel nur {@code https} mit Rechnernamen, nie ins eigene Netz (gleiche Prüfung wie „HTTP an fremde Adresse“);</li>
 *   <li>nach Fehlern Pause statt Dauerversuch.</li>
 * </ul>
 */
public final class WebdavRegel {

    private WebdavRegel() {}

    public static final String ABSCHNITT = "webdav";
    static final int MONAT_MB = 500, MONAT_MIN = 50, MONAT_MAX = 20_000;
    static final int DATEI_MB = 100, DATEI_MIN = 10, DATEI_MAX = 1_000;
    static final int MAX_VERSUCHE = 3;
    static final long MB = 1024L * 1024, STUNDE = 3_600_000L;

    // ---------------------------------------------------------------- Ziel

    /** Adresse des Ordners vereinheitlicht (mit Schrägstrich am Ende) oder {@code null}; {@code grund[0]} sagt warum. */
    static String adresse(String roh, String[] grund) {
        String u = roh == null ? "" : roh.trim();
        String host = null;
        try { host = HttpExternRegel.host(new URI(u).getHost()); } catch (Exception ignored) { }
        HttpExternRegel.Pruefung p = HttpExternRegel.pruefe(u, true,
                host == null ? Collections.<String>emptyList() : Collections.singletonList(host));
        if (!p.ok()) { grund[0] = p.grund; return null; }
        String pfad = p.uri.getRawPath() == null ? "" : p.uri.getRawPath();
        if (p.uri.getRawQuery() != null || p.uri.getRawFragment() != null || pfad.contains("//")
                || pfad.contains("/..") || pfad.contains("/./") || pfad.toLowerCase(java.util.Locale.ROOT).contains("%2e")) {
            grund[0] = HttpExternRegel.UNGUELTIG;
            return null;
        }
        return u.endsWith("/") ? u : u + "/";
    }

    static String host(String adresse) {
        try { return HttpExternRegel.host(new URI(adresse).getHost()); } catch (Exception e) { return null; }
    }

    // ---------------------------------------------------------------- Einstellungen

    static int begrenzt(int wert, int min, int max) { return Math.max(min, Math.min(max, wert)); }

    static int monatMb(JSONObject a) { return begrenzt(a.optInt("monatMb", MONAT_MB), MONAT_MIN, MONAT_MAX); }

    static int dateiMb(JSONObject a) { return begrenzt(a.optInt("dateiMb", DATEI_MB), DATEI_MIN, DATEI_MAX); }

    /** Alles da, was es zum Kopieren braucht? */
    static boolean vollstaendig(JSONObject a) {
        return a != null && !a.optString("adresse").isEmpty() && !a.optString("benutzer").isEmpty()
                && !a.optString("passwort").isEmpty();
    }

    static boolean aktiv(JSONObject a) { return a != null && a.optBoolean("aktiv", false) && vollstaendig(a); }

    /** Verschlüsseln eingesetzt, damit die Regel ohne Android testbar ist. {@code null}, wenn es gerade nicht geht. */
    interface Verschluesseln { String von(String klar); }

    /** Neuer Abschnitt oder {@code null}; {@code grund[0]} nennt den Fehler. */
    static JSONObject aendern(JSONObject alt, JSONObject req, Verschluesseln v, String[] grund) throws JSONException {
        JSONObject neu = new JSONObject(alt == null ? "{}" : alt.toString());
        if (req.has("adresse")) {
            String a = adresse(req.optString("adresse"), grund);
            if (a == null) return null;
            // Neuer Rechner: das alte Passwort geht nie dorthin.
            if (!String.valueOf(host(a)).equals(host(neu.optString("adresse")))) neu.remove("passwort");
            neu.put("adresse", a);
        }
        if (req.has("benutzer")) {
            String b = req.optString("benutzer").trim();
            if (b.isEmpty() || b.length() > 200 || b.indexOf(':') >= 0 || steuerzeichen(b)) { grund[0] = "benutzer"; return null; }
            neu.put("benutzer", b);
        }
        if (req.opt("passwort") instanceof String && !req.optString("passwort").isEmpty()) {
            String p = req.optString("passwort");
            if (p.length() > 500 || steuerzeichen(p)) { grund[0] = "passwort"; return null; }
            String enc = v.von(p);
            if (enc == null) { grund[0] = "nicht_verschluesselt"; return null; }
            neu.put("passwort", enc);
        }
        if (req.has("monatMb")) neu.put("monatMb", begrenzt(req.optInt("monatMb", MONAT_MB), MONAT_MIN, MONAT_MAX));
        if (req.has("dateiMb")) neu.put("dateiMb", begrenzt(req.optInt("dateiMb", DATEI_MB), DATEI_MIN, DATEI_MAX));
        if (req.has("aktiv")) {
            if (!(req.opt("aktiv") instanceof Boolean)) { grund[0] = "aktiv"; return null; }
            neu.put("aktiv", req.optBoolean("aktiv"));
        }
        if (neu.optBoolean("aktiv") && !vollstaendig(neu)) {
            if (req.optBoolean("aktiv")) { grund[0] = "unvollstaendig"; return null; }
            neu.put("aktiv", false);
        }
        return neu;
    }

    private static boolean steuerzeichen(String s) {
        for (int i = 0; i < s.length(); i++) if (s.charAt(i) < 32 || s.charAt(i) == 127) return true;
        return false;
    }

    // ---------------------------------------------------------------- Stand: {monat, bytes, fertig:{stamm:bytes}, versuche:{}, pauseBis, grund}

    /**
     * Neuer Monat, neues Guthaben. Springt die Uhr zurück, bleibt der Verbrauch stehen; liegt der vermerkte Monat weit in
     * der Zukunft (falsche Uhr), gilt wieder der heutige, damit das Kopieren nicht auf Jahre stillsteht.
     */
    static void monatStellen(JSONObject stand, String monat) throws JSONException {
        String alt = stand.optString("monat");
        if (monat.compareTo(alt) > 0) {
            stand.put("bytes", 0L).put("monat", monat);
        } else if (nummer(alt) - nummer(monat) > 1) {
            stand.put("monat", monat);
        }
    }

    private static int nummer(String monat) {
        try { return Integer.parseInt(monat.substring(0, 4)) * 12 + Integer.parseInt(monat.substring(5)); }
        catch (RuntimeException e) { return 0; }
    }

    /** Kandidat zum Kopieren. */
    static final class Clip {
        final String stamm;
        final long groesse, seit;

        Clip(String stamm, long groesse, long seit) { this.stamm = stamm; this.groesse = groesse; this.seit = seit; }
    }

    static boolean zuGross(Clip c, JSONObject a) { return c.groesse > dateiMb(a) * MB; }

    /** Als Nächstes: das zuletzt Behaltene, das noch nicht drüben ist und in beide Grenzen passt. Sonst {@code null}. */
    static Clip naechster(List<Clip> clips, JSONObject a, JSONObject stand, long jetzt) {
        // Eine Pause weit in der Zukunft kommt von einer falschen Uhr.
        long pause = stand.optLong("pauseBis");
        if (jetzt < pause && pause - jetzt <= 25 * STUNDE) return null;
        long frei = monatMb(a) * MB - stand.optLong("bytes");
        JSONObject fertig = stand.optJSONObject("fertig"), versuche = stand.optJSONObject("versuche");
        Clip r = null;
        for (Clip c : clips) {
            if (c.groesse <= 0 || zuGross(c, a) || c.groesse > frei) continue;
            if (fertig != null && fertig.has(c.stamm)) continue;
            if (versuche != null && versuche.optInt(c.stamm) >= MAX_VERSUCHE) continue;
            if (r == null || c.seit > r.seit) r = c;
        }
        return r;
    }

    static final String OK = "ok", ANMELDUNG = "anmeldung", ORDNER = "ordner", VOLL = "voll",
            UMLEITUNG = "umleitung", SERVER = "server", VERBINDUNG = "verbindung", ABGEBROCHEN = "abgebrochen";

    static String ergebnis(int status) {
        if (status >= 200 && status < 300) return OK;
        if (status == 401 || status == 403) return ANMELDUNG;
        if (status == 404 || status == 405 || status == 409) return ORDNER;
        if (status == 413 || status == 507) return VOLL;
        if (status >= 300 && status < 400) return UMLEITUNG;
        return SERVER;
    }

    /** Ergebnis eines Versuchs eintragen. Die Bytes sind schon gezählt. */
    static void eintragen(JSONObject stand, Clip c, String ergebnis, long jetzt) throws JSONException {
        JSONObject versuche = teil(stand, "versuche");
        if (OK.equals(ergebnis)) {
            teil(stand, "fertig").put(c.stamm, c.groesse);
            versuche.remove(c.stamm);
            stand.put("pauseBis", 0L).put("grund", "").put("zuletzt", jetzt);
            return;
        }
        stand.put("grund", ergebnis);
        if (ABGEBROCHEN.equals(ergebnis)) {   // Auto abgestellt oder ausgeschaltet: kein Fehler der Gegenstelle
            stand.put("grund", "").put("pauseBis", jetzt + STUNDE / 6);
        } else {
            boolean warten = ANMELDUNG.equals(ergebnis) || ORDNER.equals(ergebnis) || VOLL.equals(ergebnis)
                    || UMLEITUNG.equals(ergebnis);
            stand.put("pauseBis", jetzt + (warten ? 24 : 1) * STUNDE);
        }
        // Auch ein Abbruch kostet Daten: dieselbe Datei höchstens dreimal.
        versuche.put(c.stamm, versuche.optInt(c.stamm) + 1);
    }

    /** Vergisst Aufnahmen, die nicht mehr behalten werden (hält den Stand klein). */
    static void ausduennen(JSONObject stand, Collection<String> behalten) {
        for (String t : new String[] {"fertig", "versuche"}) {
            JSONObject o = stand.optJSONObject(t);
            if (o == null) continue;
            for (Iterator<String> it = o.keys(); it.hasNext(); ) if (!behalten.contains(it.next())) it.remove();
        }
    }

    static JSONObject teil(JSONObject o, String name) throws JSONException {
        JSONObject t = o.optJSONObject(name);
        if (t == null) { t = new JSONObject(); o.put(name, t); }
        return t;
    }
}
