package at.greenchili.surfmate.auth;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 0.1.43.28 „Alles verbinden“ (03.12.2026): EIN Knopf richtet Handy, EV-Cockpit und Home Assistant in einem Rutsch
 * ein. Kein Sammel-Token: Das Bündel ist nur ein Satz von bis zu drei <b>getrennten</b> Einmal-Codes, je einer pro Art mit
 * festen Rechten. Jede Gegenstelle löst ihren Code selbst über {@code /auth/kopplung} ein und bekommt eine eigene Kopplung
 * (einzeln trennbar).
 *
 * <ul>
 *   <li>Anlegen nur Display oder voller Login (Pfad unter {@code /api/kopplung/}, für Kopplungen und Handy-Web zu).</li>
 *   <li>Direkt am Auto ist der Knopf selbst die eine Bestätigung. Aus der Ferne (PC mit Login) wartet das Bündel mit einer
 *       Prüfzahl, bis es <b>direkt am Auto</b> erlaubt wird; dann holt der PC die Codes genau einmal ab.</li>
 *   <li>Codes nur als SHA-256 im Speicher, {@link #CODE_MS} gültig, je einmal einlösbar. Höchstens ein offenes Bündel; ein
 *       neues verwirft das alte. Ein Neustart verwirft alles.</li>
 *   <li>Rechte nie über das, was ein Code vom Display heute gibt: {@link #erlaubteRechte}.</li>
 * </ul>
 * Rein bis auf {@link #get()}; die Uhr kommt von außen.
 */
public final class KopplungsBuendel {
    private static final at.greenchili.surfmate.logging.DaemonLogger logger =
            at.greenchili.surfmate.logging.DaemonLogger.getInstance("KopplungsBuendel");

    /** Wie lange ein Code nach der Bestätigung gilt (wie {@link PairingCodes#TTL_MS}). */
    public static final long CODE_MS = PairingCodes.TTL_MS;
    /** Wie lange ein Bündel aus der Ferne auf das Erlauben am Auto wartet. */
    public static final long WARTEN_MS = 2 * 60_000L;
    /** Wie lange ein am Auto erlaubtes Bündel auf das Abholen am PC wartet. */
    public static final long ABHOLEN_MS = 2 * 60_000L;
    public static final String REF_MUSTER = "b-[0-9a-f]{16}";
    /** Nur Anzeige (Rückfrage/Meldung): „EV-Cockpit deines Planer-Kontos“. */
    public static final String ART_COCKPIT_PLANER = "cockpit@planer";

    /** Arten im Bündel, in dieser Reihenfolge. */
    public static final List<String> ARTEN = Collections.unmodifiableList(Arrays.asList(
            Kopplungen.ART_HANDY, "cockpit", "homeassistant"));

    public enum Status { WARTET, BEREIT, ABGELEHNT, ABGELAUFEN, ABGEBROCHEN, GESPERRT }

    /** Fehlversuche an {@code /auth/kopplung}, solange ein Bündel offen ist; danach verfallen alle seine Codes. */
    public static final int MAX_FEHLVERSUCHE = 5;

    public enum Entscheid { OK, UNBEKANNT, SCHON_ENTSCHIEDEN, ABGELAUFEN }

    private static final char[] ALPHABET = "ABCDEFGHJKMNPQRSTUVWXYZ23456789".toCharArray();
    private static final SecureRandom RANDOM = new SecureRandom();

    /**
     * Rechte, die eine Art im Bündel bekommen darf: was sie tragen kann ({@link Kopplungen#rechteDerArt}), nie
     * {@code besitzer}, nie {@link Kopplungen#NUR_DISPLAY_RECHTE} – außer beim Handy klima/zusperren, die der Handy-Code
     * vom Display heute schon als Standard trägt. Mehr gibt das Bündel nie.
     */
    public static List<String> erlaubteRechte(String art) {
        if (!ARTEN.contains(art)) return Collections.emptyList();
        List<String> out = new ArrayList<>();
        boolean handy = Kopplungen.ART_HANDY.equals(art);
        for (String r : Kopplungen.rechteDerArt(art)) {
            if (Kopplungen.RECHT_BESITZER.equals(r)) continue;
            if (Kopplungen.NUR_DISPLAY_RECHTE.contains(r) && !(handy && Kopplungen.HANDY_STANDARD.contains(r))) continue;
            out.add(r);
        }
        return Collections.unmodifiableList(out);
    }

    /** Empfohlenes Paket: Handy wie der Display-Code heute, Cockpit und Home Assistant ohne Zusatzrechte (nur lesen). */
    public static List<String> standardRechte(String art) {
        return Kopplungen.ART_HANDY.equals(art) ? Kopplungen.HANDY_STANDARD : Collections.<String>emptyList();
    }

    /** Ein Gerät im Bündel: Art und Rechte (schon gefiltert). */
    public static final class Teil {
        public final String art;
        public final List<String> rechte;
        /** Nur Cockpit: Code wird über das Planer-Konto zugestellt (das Cockpit holt ihn dort selbst ab). */
        public boolean ueberPlaner;
        byte[] hash;
        boolean eingeloest;
        String kid;

        Teil(String art, List<String> rechte) {
            this.art = art;
            this.rechte = Collections.unmodifiableList(new ArrayList<>(rechte));
        }
    }

    static final class Buendel {
        final String ref, pruefzahl;
        final long angelegt;
        final Map<String, Teil> teile = new LinkedHashMap<>();
        Status status = Status.WARTET;
        long bereitSeit;
        int fehlversuche;
        /** Cockpit-Code für das Planer-Postfach (Klartext nur bis zum einmaligen Zustellen), Status der Zustellung. */
        String planerCode, planerStatus;
        /** Klartext-Codes nur zwischen Bestätigung und (einmaligem) Abholen bzw. sofort am Auto, nie gespeichert. */
        Map<String, String> klartext;

        Buendel(String ref, String pruefzahl, long angelegt) {
            this.ref = ref;
            this.pruefzahl = pruefzahl;
            this.angelegt = angelegt;
        }
    }

    /** Ergebnis von {@link #anlegen}: Fehler-Grund oder Bündel (bei {@code codes} gleich bereit). */
    public static final class Neu {
        public final String grund;
        public final String ref, pruefzahl;
        public final Map<String, String> codes;
        public final long gueltigBis;

        Neu(String grund, String ref, String pruefzahl, Map<String, String> codes, long gueltigBis) {
            this.grund = grund;
            this.ref = ref;
            this.pruefzahl = pruefzahl;
            this.codes = codes;
            this.gueltigBis = gueltigBis;
        }
    }

    /** Hört auf Bündel, die am Auto erlaubt werden müssen (Overlay), und auf Entscheidungen. */
    public interface Beobachter {
        /** {@code teile}: Art → Rechte, damit die Rückfrage am Auto zeigt, wer mit welchen Rechten kommt. */
        void wartet(String ref, String pruefzahl, Map<String, List<String>> teile);

        void entschieden(String ref, boolean erlaubt);
    }

    private Buendel offen;
    private volatile Beobachter beobachter;

    public void setBeobachter(Beobachter b) {
        beobachter = b;
    }

    /**
     * Neues Bündel. {@code wahl}: Art → gewünschte Rechte (null = empfohlenes Paket). Unbekannte Arten → Grund
     * {@code art}, leer → {@code leer}. Rechte außerhalb von {@link #erlaubteRechte} → Grund {@code recht}
     * (lieber ablehnen als still kürzen, damit die Oberfläche nicht mehr verspricht, als gilt).
     * {@code direktAmAuto} = der Knopf am Display ist die Bestätigung, die Codes kommen sofort.
     */
    public Neu anlegen(Map<String, List<String>> wahl, boolean direktAmAuto, long now) {
        return anlegen(wahl, direktAmAuto, false, now);
    }

    /**
     * Wie oben; {@code cockpitUeberPlaner} = der Cockpit-Code geht zusätzlich ins Postfach des Planer-Kontos, aus dem das
     * EV-Cockpit desselben Kontos ihn abholt (03.12.: „Cockpit erkennt, wenn der Routenplaner verbunden ist“).
     */
    public Neu anlegen(Map<String, List<String>> wahl, boolean direktAmAuto, boolean cockpitUeberPlaner, long now) {
        if (wahl == null || wahl.isEmpty()) return new Neu("leer", null, null, null, 0);
        Buendel b = new Buendel("b-" + hex(8), String.format(Locale.ROOT, "%04d", RANDOM.nextInt(10_000)), now);
        for (String art : ARTEN) {
            if (!wahl.containsKey(art)) continue;
            List<String> r = wahl.get(art) == null ? standardRechte(art) : wahl.get(art);
            List<String> erlaubt = erlaubteRechte(art);
            List<String> sauber = new ArrayList<>();
            for (String x : r) {
                if (!erlaubt.contains(x)) return new Neu("recht", null, null, null, 0);
                if (!sauber.contains(x)) sauber.add(x);
            }
            Teil t = new Teil(art, sauber);
            t.ueberPlaner = cockpitUeberPlaner && "cockpit".equals(art);
            b.teile.put(art, t);
        }
        for (String art : wahl.keySet()) if (!ARTEN.contains(art)) return new Neu("art", null, null, null, 0);
        Map<String, String> codes;
        synchronized (this) {
            offen = b;   // ein neues Bündel verwirft das alte samt offener Codes
            if (direktAmAuto) bereitMachen(b, now);
            codes = b.klartext;
            if (direktAmAuto) b.klartext = null;   // am Auto sofort gezeigt, nie ein zweites Mal
        }
        protokoll("angelegt", b, direktAmAuto ? "am_auto" : "wartet");
        if (!direktAmAuto) {
            Beobachter x = beobachter;
            if (x != null) {
                try { x.wartet(b.ref, b.pruefzahl, rechteJeArt(b)); } catch (Throwable ignored) { logger.warn("KopplungsBuendel.anlegen: Ausnahme ignoriert (" + ignored.getClass().getSimpleName() + ")"); }
            }
        }
        return new Neu(null, b.ref, direktAmAuto ? null : b.pruefzahl, codes,
                direktAmAuto ? now + CODE_MS : now + WARTEN_MS);
    }

    /** Erlauben/Ablehnen eines wartenden Bündels. Der Aufrufer stellt sicher: nur direkt am Auto. */
    public Entscheid entscheiden(String ref, boolean erlauben, long now) {
        Buendel b;
        synchronized (this) {
            aufraeumen(now);
            b = offen;
            if (b == null || ref == null || !ref.equals(b.ref)) return Entscheid.UNBEKANNT;
            if (b.status == Status.ABGELAUFEN) return Entscheid.ABGELAUFEN;
            if (b.status != Status.WARTET) return Entscheid.SCHON_ENTSCHIEDEN;
            if (erlauben) bereitMachen(b, now);
            else b.status = Status.ABGELEHNT;
        }
        protokoll(erlauben ? "erlaubt" : "abgelehnt", b, null);
        Beobachter x = beobachter;
        if (x != null) {
            try { x.entschieden(ref, erlauben); } catch (Throwable ignored) { logger.warn("KopplungsBuendel.entscheiden: Ausnahme ignoriert (" + ignored.getClass().getSimpleName() + ")"); }
        }
        return Entscheid.OK;
    }

    /**
     * Stand für die Oberfläche (PC wie Display): Status, Prüfzahl solange es wartet, je Art „offen“/„verbunden“. Die
     * Klartext-Codes genau EINMAL nach dem Erlauben (Feld {@code codes}), danach nie wieder.
     */
    public synchronized JSONObject stand(String ref, long now) {
        aufraeumen(now);
        JSONObject o = new JSONObject();
        Buendel b = offen;
        try {
            if (b == null || ref == null || !ref.equals(b.ref)) return o.put("status", "unbekannt");
            o.put("ref", b.ref).put("status", b.status.name().toLowerCase(Locale.ROOT));
            if (b.status == Status.WARTET) o.put("pruefzahl", b.pruefzahl).put("gueltigBis", b.angelegt + WARTEN_MS);
            if (b.status == Status.BEREIT) o.put("gueltigBis", b.bereitSeit + CODE_MS);
            JSONObject g = new JSONObject();
            for (Teil t : b.teile.values()) g.put(t.art, t.eingeloest ? "verbunden" : "offen");
            o.put("geraete", g);
            if (b.planerStatus != null) o.put("planer", b.planerStatus);
            if (b.klartext != null) {
                o.put("codes", new JSONObject(b.klartext));
                b.klartext = null;
            }
        } catch (JSONException ignored) { logger.warn("KopplungsBuendel.stand: Ausnahme ignoriert (" + ignored.getClass().getSimpleName() + ")"); }
        return o;
    }

    /**
     * Abbruch (am Auto oder am PC mit Login): verwirft alle Codes des Bündels sofort, auch schon gezeigte. Schon
     * entstandene Kopplungen bleiben (die trennt man einzeln unter „Gekoppelte Geräte“).
     */
    public Entscheid abbrechen(String ref, long now) {
        Buendel b;
        synchronized (this) {
            aufraeumen(now);
            b = offen;
            if (b == null || ref == null || !ref.equals(b.ref)) return Entscheid.UNBEKANNT;
            if (b.status != Status.WARTET && b.status != Status.BEREIT) return Entscheid.SCHON_ENTSCHIEDEN;
            verwerfen(b, Status.ABGEBROCHEN);
        }
        protokoll("abgebrochen", b, null);
        Beobachter x = beobachter;
        if (x != null) {
            try { x.entschieden(ref, false); } catch (Throwable ignored) { logger.warn("KopplungsBuendel.abbrechen: Ausnahme ignoriert (" + ignored.getClass().getSimpleName() + ")"); }
        }
        return Entscheid.OK;
    }

    /**
     * Ein Code an {@code /auth/kopplung} war weder ein normaler noch ein Bündel-Code. Solange ein Bündel bereit ist,
     * zählt das; nach {@link #MAX_FEHLVERSUCHE} verfallen alle seine Codes (zusätzlich zum Ratenlimit je IP).
     */
    public void fehlversuch(long now) {
        Buendel b;
        synchronized (this) {
            aufraeumen(now);
            b = offen;
            if (b == null || b.status != Status.BEREIT) return;
            if (++b.fehlversuche < MAX_FEHLVERSUCHE) return;
            verwerfen(b, Status.GESPERRT);
        }
        protokoll("gesperrt", b, null);
    }

    private static void verwerfen(Buendel b, Status st) {
        b.status = st;
        b.klartext = null;
        b.planerCode = null;
        for (Teil t : b.teile.values()) t.hash = null;
    }

    /** „Handy (Klima, Route)“ bzw. „EV-Cockpit (nur lesen)“ – für Rückfrage und Meldung, nie Codes. */
    public static String beschreibung(String art, List<String> rechte) {
        return KopplungsBuendelMelder.beschreibung(art, rechte);
    }

    private static Map<String, List<String>> rechteJeArt(Buendel b) {
        Map<String, List<String>> m = new LinkedHashMap<>();
        for (Teil t : b.teile.values()) m.put(t.ueberPlaner ? ART_COCKPIT_PLANER : t.art, t.rechte);
        return m;
    }

    /**
     * Cockpit-Code für das Planer-Postfach genau EINMAL ({ref, code}), sobald das Bündel bereit ist; sonst null. Wer ihn
     * holt, meldet das Ergebnis mit {@link #planerZugestellt}.
     */
    public synchronized String[] planerCodeHolen(long now) {
        aufraeumen(now);
        Buendel b = offen;
        if (b == null || b.status != Status.BEREIT || b.planerCode == null) return null;
        String c = b.planerCode;
        b.planerCode = null;
        return new String[] {b.ref, c};
    }

    /** Ergebnis der Zustellung ins Planer-Postfach: abgelegt | kein_konto | abgelehnt | netz. */
    public synchronized void planerZugestellt(String ref, String status) {
        Buendel b = offen;
        if (b != null && ref != null && ref.equals(b.ref)) b.planerStatus = status;
    }

    /** Für die Karte am Auto: wartendes Bündel aus der Ferne (ref, Prüfzahl, Arten), sonst null. Nie Codes. */
    public synchronized JSONObject wartendes(long now) {
        aufraeumen(now);
        Buendel b = offen;
        if (b == null || b.status != Status.WARTET) return null;
        try {
            JSONObject r = new JSONObject();
            for (Teil t : b.teile.values()) r.put(t.art, new JSONArray(t.rechte));
            Teil ck = b.teile.get("cockpit");
            return new JSONObject().put("ref", b.ref).put("pruefzahl", b.pruefzahl)
                    .put("arten", new JSONArray(new ArrayList<>(b.teile.keySet()))).put("rechte", r)
                    .put("cockpitUeberPlaner", ck != null && ck.ueberPlaner)
                    .put("gueltigBis", b.angelegt + WARTEN_MS);
        } catch (JSONException e) {
            return null;
        }
    }

    /** Code einlösen ({@code /auth/kopplung}): der passende Teil genau einmal, sonst null. */
    public synchronized Teil einloesen(String code, long now) {
        return einloesen(code, null, now);
    }

    /**
     * Wie oben; nennt das Gerät eine Art ({@code art} nicht leer) und passt sie nicht zum Code, wird der Code NICHT
     * eingelöst (bleibt gültig, es entsteht keine Kopplung der falschen Art; HA-Session 03.12.). Ohne Art (älteres
     * Cockpit) entscheidet allein der Code.
     */
    public synchronized Teil einloesen(String code, String art, long now) {
        aufraeumen(now);
        Buendel b = offen;
        if (b == null || b.status != Status.BEREIT || code == null) return null;
        byte[] h = hash(norm(code));
        for (Teil t : b.teile.values()) {
            if (t.eingeloest || t.hash == null) continue;
            if (MessageDigest.isEqual(t.hash, h)) {
                if (art != null && !art.isEmpty() && !art.equals(t.art)) return null;
                t.eingeloest = true;
                t.hash = null;
                return t;
            }
        }
        return null;
    }

    /** Nach dem Anlegen der Kopplung: welche id zu welchem Teil (nur für die Anzeige „verbunden“). */
    public synchronized void verbunden(Teil t, String kid) {
        if (t != null) t.kid = kid;
    }

    /**
     * Legt für einen eingelösten Teil die Kopplung an. Handy wie ein Code vom Display (das erste Handy wird Besitzer, wenn
     * es keinen gibt), danach genau die gewählten Rechte (+ besitzer, falls es ihn eben bekommen hat). Cockpit und Home
     * Assistant über {@link Kopplungen#anlegenGebunden} (zweite Sperre gegen Display-Rechte). Rückgabe: id oder null.
     */
    public static String kopplungAnlegen(Kopplungen k, Teil t, String name, long now) {
        if (t == null || k == null) return null;
        if (Kopplungen.ART_HANDY.equals(t.art)) {
            String id = k.anlegen(name, t.art, now, true);
            if (id == null) return null;
            List<String> r = new ArrayList<>(t.rechte);
            if (k.rechte(id).contains(Kopplungen.RECHT_BESITZER)) r.add(Kopplungen.RECHT_BESITZER);
            k.rechteSetzen(id, r);
            return id;
        }
        return k.anlegenGebunden(name, t.art, t.rechte, now);
    }

    private void bereitMachen(Buendel b, long now) {
        b.status = Status.BEREIT;
        b.bereitSeit = now;
        b.klartext = new LinkedHashMap<>();
        for (Teil t : b.teile.values()) {
            String c = neuerCode();
            t.hash = hash(c);
            b.klartext.put(t.art, c);
            if (t.ueberPlaner) {
                b.planerCode = c;
                b.planerStatus = "zustellen";
            }
        }
    }

    private void aufraeumen(long now) {
        Buendel b = offen;
        if (b == null) return;
        boolean ab = (b.status == Status.WARTET && now - b.angelegt >= WARTEN_MS)
                || (b.status == Status.BEREIT && now - b.bereitSeit >= CODE_MS);
        if (b.status == Status.BEREIT && b.klartext != null && now - b.bereitSeit >= ABHOLEN_MS) b.klartext = null;
        if (ab) verwerfen(b, Status.ABGELAUFEN);
    }

    /** Befehls-Log: was mit dem Bündel geschah, mit den Arten (nie Codes, nie Prüfzahl). */
    private static void protokoll(String was, Buendel b, String wie) {
        StringBuilder arten = new StringBuilder();
        for (String a : b.teile.keySet()) arten.append(arten.length() == 0 ? "" : "+").append(a);
        try {
            at.greenchili.surfmate.server.BefehlsLog.ereignis("kopplung.buendel=" + arten,
                    wie == null ? was : was + "_" + wie, null, null);
        } catch (Throwable ignored) { logger.warn("KopplungsBuendel.protokoll: Ausnahme ignoriert (" + ignored.getClass().getSimpleName() + ")"); }
    }

    static String norm(String code) {
        return code.trim().toUpperCase(Locale.ROOT).replace("-", "").replace(" ", "");
    }

    private static String neuerCode() {
        char[] c = new char[8];
        for (int i = 0; i < c.length; i++) c[i] = ALPHABET[RANDOM.nextInt(ALPHABET.length)];
        return new String(c);
    }

    private static String hex(int bytes) {
        byte[] b = new byte[bytes];
        RANDOM.nextBytes(b);
        StringBuilder s = new StringBuilder();
        for (byte x : b) s.append(String.format(Locale.ROOT, "%02x", x));
        return s.toString();
    }

    private static byte[] hash(String s) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static volatile KopplungsBuendel instanz;

    public static KopplungsBuendel get() {
        KopplungsBuendel x = instanz;
        if (x == null) {
            synchronized (KopplungsBuendel.class) {
                if (instanz == null) {
                    KopplungsBuendel k = new KopplungsBuendel();
                    k.setBeobachter(new KopplungsBuendelMelder());
                    instanz = k;
                }
                x = instanz;
            }
        }
        return x;
    }
}
