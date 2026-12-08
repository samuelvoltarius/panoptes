package at.greenchili.surfmate.auth;

import org.json.JSONArray;
import org.json.JSONObject;

import java.security.SecureRandom;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/**
 * Fern-Vollzugriff für den Besitzer (Konzept KONZEPT_BESITZER_VOLLZUGRIFF, Entscheid des Besitzers).
 *
 * <p>Eine Vollzugriff-Sitzung ist ein JWT mit scope {@link #SCOPE} ({@code fernvoll}), Kopplung {@code kid} dahinter
 * und Sitzungs-id {@code sid}. Sie wirkt wie der Login mit Zugangscode (kein {@code handyweb}, kein {@code kopplung}),
 * ist aber nie „direkt am Auto“ und darf nichts, was sie selbst verlängert oder neue Vollzugriffe schafft
 * ({@code FernVollGuard}).
 *
 * <ul>
 *   <li>Schalter „Fernvollzugriff erlauben“ ab Werk AUS. Aus = alle Sitzungen sofort weg.</li>
 *   <li>Sitzung gilt bis zum Widerruf (Entscheid: „bis widerrufen“); Notbremse: nach {@link #LEERLAUF_MS}
 *       ohne Benutzung endet sie von selbst.</li>
 *   <li>Höchstens {@link #MAX_SITZUNGEN} gleichzeitig; eine neue Sitzung derselben Kopplung ersetzt die alte.</li>
 *   <li>Vollzugriff-Anfragen über Telegram (0.1.43.36: Ja/Nein mit Herkunft): höchstens {@link #MAX_ANFRAGEN_TAG}
 *       am Tag, still im Hintergrund; keine Sperre nach „Nein“.</li>
 *   <li>0.1.43.36 Einmal-Frage am Autobildschirm ({@link #frageZeigen}): „Ja“ schaltet ein, „Später“ fragt nach
 *       {@link #FRAGE_SPAETER_MS} wieder. Einschalten nur dort oder im Schalter (Aufrufer prüft „am Auto“).</li>
 * </ul>
 * Gespeichert im Config-Abschnitt {@code fernvoll} (für Web-Sitzungen und Vollzugriff gesperrt).
 */
public final class FernVollzugriff {
    private static final at.greenchili.surfmate.logging.DaemonLogger logger =
            at.greenchili.surfmate.logging.DaemonLogger.getInstance("FernVollzugriff");

    public static final String SCOPE = "fernvoll";
    public static final String WEG_TELEGRAM = "telegram", WEG_HANDY = "handy";
    public static final long LEERLAUF_MS = 30L * 24 * 3600 * 1000;
    public static final int MAX_SITZUNGEN = 3;
    public static final int MAX_ANFRAGEN_TAG = 5;
    /** „Nein, später“ bei der Einmal-Frage: erst nach so langer Zeit wieder fragen. */
    public static final long FRAGE_SPAETER_MS = 7L * 24 * 3600 * 1000;
    /** „zuletzt“ auf Platte höchstens so oft. */
    static final long SPEICHER_TAKT_MS = 10L * 60 * 1000;
    /** JWT-Laufzeit; {@code /api/sitzung/erneuern} stellt mit derselben Sitzung neu aus. */
    public static final int JWT_S = 30 * 24 * 3600;

    private static final SecureRandom ZUFALL = new SecureRandom();

    /** Ablage; in Tests ersetzbar. */
    public interface Speicher {
        JSONObject lade();

        boolean speichere(JSONObject stand);
    }

    /** Eine Vollzugriff-Sitzung (nur Kennungen, nie Schlüssel). */
    public static final class Sitzung {
        public final String sid, kid, weg;
        public final long seit;
        long zuletzt;

        Sitzung(String sid, String kid, String weg, long seit, long zuletzt) {
            this.sid = sid;
            this.kid = kid;
            this.weg = weg;
            this.seit = seit;
            this.zuletzt = zuletzt;
        }

        public long zuletzt() {
            return zuletzt;
        }
    }

    private final Speicher speicher;
    private boolean geladen;
    private boolean schalter;
    private final List<Sitzung> sitzungen = new ArrayList<>();
    private boolean frageBeantwortet;
    private long frageSpaeterBis;
    private final ArrayDeque<Long> anfragen = new ArrayDeque<>();
    private long zuletztGespeichert;

    public FernVollzugriff(Speicher speicher) {
        this.speicher = speicher;
    }

    private void laden() {
        if (geladen) return;
        geladen = true;
        JSONObject s = null;
        try {
            s = speicher.lade();
        } catch (Throwable ignored) {
            logger.warn("FernVollzugriff.laden: Ausnahme ignoriert (" + ignored.getClass().getSimpleName() + ")");
        }
        if (s == null) return;
        schalter = s.optBoolean("schalter", false);
        frageBeantwortet = s.optBoolean("frageBeantwortet", false);
        frageSpaeterBis = s.optLong("frageSpaeterBis", 0);
        JSONArray a = s.optJSONArray("sitzungen");
        for (int i = 0; a != null && i < a.length(); i++) {
            JSONObject x = a.optJSONObject(i);
            if (x == null) continue;
            String sid = x.optString("sid", ""), kid = x.optString("kid", ""), weg = x.optString("weg", "");
            if (sid.isEmpty() || kid.isEmpty()) continue;
            sitzungen.add(new Sitzung(sid, kid, weg, x.optLong("seit", 0), x.optLong("zuletzt", 0)));
        }
    }

    private boolean speichern(long jetzt) {
        try {
            JSONObject s = new JSONObject().put("schalter", schalter).put("frageBeantwortet", frageBeantwortet)
                    .put("frageSpaeterBis", frageSpaeterBis);
            JSONArray a = new JSONArray();
            for (Sitzung x : sitzungen) {
                a.put(new JSONObject().put("sid", x.sid).put("kid", x.kid).put("weg", x.weg).put("seit", x.seit)
                        .put("zuletzt", x.zuletzt));
            }
            s.put("sitzungen", a);
            boolean ok = speicher.speichere(s);
            if (ok) zuletztGespeichert = jetzt;
            return ok;
        } catch (Throwable e) {
            return false;
        }
    }

    // ------------------------------------------------------------------ Schalter

    public synchronized boolean schalter() {
        laden();
        return schalter;
    }

    /**
     * Schalter setzen. Wer darf, entscheidet der Aufrufer (einschalten nur am Auto oder mit Zugangscode-Login).
     * Ausschalten beendet alle Sitzungen. @return false, wenn das Speichern fehlschlug (Aus wirkt trotzdem sofort).
     */
    public synchronized boolean schalterSetzen(boolean an, long jetzt) {
        laden();
        schalter = an;
        // wer einmal bewusst eingeschaltet hat, wird nach einem späteren Aus nicht wieder gefragt
        if (an) frageBeantwortet = true;
        if (!an) sitzungen.clear();
        return speichern(jetzt);
    }

    // ------------------------------------------------------------------ Sitzungen

    /** Neue Sitzung für die Kopplung; null, wenn der Schalter aus ist oder schon {@link #MAX_SITZUNGEN} laufen. */
    public synchronized String anlegen(String kid, String weg, long jetzt) {
        laden();
        if (!schalter || kid == null || kid.isEmpty()) return null;
        if (!WEG_TELEGRAM.equals(weg) && !WEG_HANDY.equals(weg)) return null;
        aufraeumen(jetzt);
        sitzungen.removeIf(x -> x.kid.equals(kid));
        if (sitzungen.size() >= MAX_SITZUNGEN) return null;
        byte[] b = new byte[16];
        ZUFALL.nextBytes(b);
        StringBuilder sid = new StringBuilder();
        for (byte x : b) sid.append(String.format("%02x", x));
        sitzungen.add(new Sitzung(sid.toString(), kid, weg, jetzt, jetzt));
        if (!speichern(jetzt)) {
            sitzungen.removeIf(x -> x.sid.contentEquals(sid));
            return null;
        }
        return sid.toString();
    }

    /** Gilt die Sitzung noch (Schalter an, vorhanden, gleiche Kopplung, nicht zu lange unbenutzt)? Merkt die Nutzung. */
    public synchronized boolean pruefe(String sid, String kid, long jetzt) {
        laden();
        if (!schalter || sid == null || kid == null) return false;
        Sitzung s = finde(sid);
        if (s == null || !s.kid.equals(kid)) return false;
        if (jetzt - s.zuletzt > LEERLAUF_MS) {
            sitzungen.remove(s);
            speichern(jetzt);
            return false;
        }
        s.zuletzt = jetzt;
        if (jetzt - zuletztGespeichert > SPEICHER_TAKT_MS) speichern(jetzt);
        return true;
    }

    /** Sitzung beenden (Abmelden oder Widerruf). @return true, wenn es sie gab. */
    public synchronized boolean widerrufen(String sid, long jetzt) {
        laden();
        Sitzung s = finde(sid);
        if (s == null) return false;
        sitzungen.remove(s);
        speichern(jetzt);
        return true;
    }

    /** Alle Sitzungen beenden (Schalter bleibt). @return Anzahl. */
    public synchronized int alleWiderrufen(long jetzt) {
        laden();
        int n = sitzungen.size();
        sitzungen.clear();
        speichern(jetzt);
        return n;
    }

    public synchronized Sitzung sitzung(String sid) {
        laden();
        return finde(sid);
    }

    public synchronized List<Sitzung> liste(long jetzt) {
        laden();
        aufraeumen(jetzt);
        return new ArrayList<>(sitzungen);
    }

    private Sitzung finde(String sid) {
        if (sid == null) return null;
        for (Sitzung s : sitzungen) if (s.sid.equals(sid)) return s;
        return null;
    }

    private void aufraeumen(long jetzt) {
        boolean weg = false;
        for (Iterator<Sitzung> it = sitzungen.iterator(); it.hasNext(); ) {
            if (jetzt - it.next().zuletzt > LEERLAUF_MS) {
                it.remove();
                weg = true;
            }
        }
        if (weg) speichern(jetzt);
    }

    // ------------------------------------------------------------------ Einmal-Frage am Autobildschirm (0.1.43.36)

    /**
     * Soll der Autobildschirm fragen „Willst du dein Auto auch vom Handy und PC aus komplett steuern?“ Nur solange
     * der Schalter aus ist, nie nach einem „Ja“, nach „Später“ erst nach {@link #FRAGE_SPAETER_MS}. Ob der Aufrufer
     * am Auto ist und das Auto steht, prüft er selbst.
     */
    public synchronized boolean frageZeigen(long jetzt) {
        laden();
        return !schalter && !frageBeantwortet && jetzt >= frageSpaeterBis;
    }

    /** Antwort auf die Einmal-Frage: ja = Schalter EIN; nein = in {@link #FRAGE_SPAETER_MS} wieder fragen. */
    public synchronized boolean frageAntwort(boolean ja, long jetzt) {
        laden();
        if (ja) {
            schalter = true;
            frageBeantwortet = true;
        } else {
            frageSpaeterBis = jetzt + FRAGE_SPAETER_MS;
        }
        return speichern(jetzt);
    }

    // ------------------------------------------------------------------ Anfragen (Telegram Ja/Nein)

    /**
     * Darf jetzt eine Vollzugriff-Anfrage gestellt werden? null = ja, sonst Grund {@code vollzugriff_aus} oder
     * {@code ratenlimit} (Tagesgrenze). Zählt die Anfrage mit. Seit 0.1.43.36 keine Sperre mehr nach „Nein“.
     */
    public synchronized String anfrageErlaubt(long jetzt) {
        laden();
        if (!schalter) return "vollzugriff_aus";
        while (!anfragen.isEmpty() && jetzt - anfragen.peekFirst() >= 86_400_000L) anfragen.pollFirst();
        if (anfragen.size() >= MAX_ANFRAGEN_TAG) return "ratenlimit";
        anfragen.addLast(jetzt);
        return null;
    }

    // ------------------------------------------------------------------ Laufzeit

    private static volatile FernVollzugriff instanz;

    public static FernVollzugriff get() {
        FernVollzugriff f = instanz;
        if (f == null) {
            synchronized (FernVollzugriff.class) {
                if (instanz == null) instanz = new FernVollzugriff(new UcmSpeicher());
                f = instanz;
            }
        }
        return f;
    }

    /** Für Tests. */
    public static synchronized void setzenFuerTest(FernVollzugriff f) {
        instanz = f;
    }

    public static final String ABSCHNITT = "fernvoll";

    private static final class UcmSpeicher implements Speicher {
        public JSONObject lade() {
            return at.greenchili.surfmate.config.UnifiedConfigManager.loadConfig().optJSONObject(ABSCHNITT);
        }

        public boolean speichere(JSONObject stand) {
            return at.greenchili.surfmate.config.UnifiedConfigManager.updateSection(ABSCHNITT, stand);
        }
    }
}
