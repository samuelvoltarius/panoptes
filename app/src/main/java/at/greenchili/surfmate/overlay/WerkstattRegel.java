package at.greenchili.surfmate.overlay;

import org.json.JSONException;
import org.json.JSONObject;

import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 0.1.43.55 Werkstattmodus, reine Regel ohne Android. Ergänzt die Display-Sperre ({@link ValetRegel}: ganzer Schirm,
 * nur in P, nach einem Neustart weg) um das, was sie nicht kann: private Angaben bleiben am Autobildschirm hinter einer
 * PIN, während das Auto normal benutzt und gefahren wird, und die Warnungen am geparkten Auto sind still und werden
 * nur gezählt.
 *
 * <p>Der Modus hat immer ein Ende, höchstens {@link #MAX_MS}. Es gilt, was zuerst kommt: die Uhrzeit oder die im
 * laufenden Prozess vergangene Dauer. Eine falsch gehende Uhr kann ihn also verkürzen, nie verlängern. Die PIN liegt nur
 * als Hash mit Salz vor. {@code uhr} = Systemzeit, {@code mono} = ms seit Gerätestart.
 */
public final class WerkstattRegel {

    public static final long MIN_MS = 30 * 60_000L;
    public static final long MAX_MS = 72 * 3_600_000L;
    /** So lange bleibt der Bildschirm nach der PIN offen. */
    public static final long FREIGABE_MS = 10 * 60_000L;

    private static final SecureRandom RANDOM = new SecureRandom();

    private boolean aktiv;
    private long startUhr, bisUhr, dauerMs, verbrauchtMs;
    /** Stand der monotonen Uhr, ab dem {@link #verbrauchtMs} weiterzählt. */
    private long abMono;
    private byte[] salz, pinHash;
    private int fehlversuche;
    private long letzterFehler;
    private long freiBis = -1;
    private final Map<String, int[]> gezaehlt = new LinkedHashMap<>();
    private final Map<String, Long> zuletzt = new LinkedHashMap<>();

    /** Gründe: pin_ungueltig, dauer_ungueltig, schon_an; null = an. */
    public synchronized String an(String pin, long dauer, long uhr, long mono) {
        if (laeuft(uhr, mono)) return "schon_an";
        if (!ValetRegel.pinGueltig(pin)) return "pin_ungueltig";
        if (dauer < MIN_MS || dauer > MAX_MS) return "dauer_ungueltig";
        leeren();
        salz = new byte[16];
        RANDOM.nextBytes(salz);
        pinHash = ValetRegel.hash(salz, "werkstatt:" + pin);
        startUhr = uhr;
        bisUhr = uhr + dauer;
        dauerMs = dauer;
        abMono = mono;
        aktiv = true;
        return null;
    }

    private void leeren() {
        aktiv = false;
        startUhr = bisUhr = dauerMs = verbrauchtMs = abMono = 0;
        salz = pinHash = null;
        fehlversuche = 0;
        letzterFehler = 0;
        freiBis = -1;
        gezaehlt.clear();
        zuletzt.clear();
    }

    /** Eingeschaltet, aber vielleicht schon abgelaufen (dann {@link #beenden}). */
    public synchronized boolean eingeschaltet() {
        return aktiv;
    }

    public synchronized boolean laeuft(long uhr, long mono) {
        return restMs(uhr, mono) > 0;
    }

    public synchronized long restMs(long uhr, long mono) {
        if (!aktiv) return 0;
        long rest = dauerMs - verbraucht(mono);
        // Vor dem Start liegende Uhrzeit = Uhr noch nicht gestellt (Neustart ohne Netz): nur die Dauer zählt.
        if (uhr >= startUhr) rest = Math.min(rest, bisUhr - uhr);
        return Math.max(0, rest);
    }

    private long verbraucht(long mono) {
        return verbrauchtMs + Math.max(0, mono - abMono);
    }

    /** Angezeigtes Ende (Systemzeit). */
    public synchronized long bis(long uhr, long mono) {
        return aktiv ? uhr + restMs(uhr, mono) : 0;
    }

    public synchronized long start() {
        return startUhr;
    }

    // ---------------- PIN am Bildschirm ----------------

    /** Wartezeit nach so vielen Fehlversuchen. Nie eine dauerhafte Sperre. */
    static long warteMs(int fehlversuche) {
        return fehlversuche >= 20 ? 10 * 60_000L : fehlversuche >= 10 ? 60_000L
                : fehlversuche >= ValetRegel.MELDEN_NACH ? ValetRegel.WARTEN_MS : 0;
    }

    /** PIN am Autobildschirm. Gründe: nicht_aktiv, warten, falsch. Bei Erfolg ist er {@link #FREIGABE_MS} lang offen. */
    public synchronized ValetRegel.Versuch entsperren(String pin, long mono) {
        if (!aktiv) return new ValetRegel.Versuch(false, false, "nicht_aktiv", 0, 0);
        long warten = letzterFehler + warteMs(fehlversuche) - mono;
        if (fehlversuche > 0 && warten > 0 && mono >= letzterFehler) {
            return new ValetRegel.Versuch(false, false, "warten", fehlversuche, warten);
        }
        if (ValetRegel.pinGueltig(pin) && pinHash != null
                && MessageDigest.isEqual(ValetRegel.hash(salz, "werkstatt:" + pin), pinHash)) {
            fehlversuche = 0;
            freiBis = mono + FREIGABE_MS;
            return new ValetRegel.Versuch(true, false, null, 0, 0);
        }
        fehlversuche++;
        letzterFehler = mono;
        return new ValetRegel.Versuch(false, fehlversuche % ValetRegel.MELDEN_NACH == 0, "falsch", fehlversuche,
                warteMs(fehlversuche));
    }

    public synchronized void sperren() {
        freiBis = -1;
    }

    /** Hat jemand am Bildschirm vor kurzem die PIN eingegeben? Nach einem Neustart nein. */
    public synchronized boolean frei(long mono) {
        return freiBis >= 0 && mono < freiBis && freiBis - mono <= FREIGABE_MS;
    }

    public synchronized long freiNochMs(long mono) {
        return frei(mono) ? freiBis - mono : 0;
    }

    // ---------------- Warnungen zählen ----------------

    public synchronized void zaehle(String art, long uhr) {
        int[] n = gezaehlt.get(art);
        if (n == null) gezaehlt.put(art, n = new int[1]);
        n[0]++;
        zuletzt.put(art, uhr);
    }

    /** Was während des Modus war. */
    public static final class Bilanz {
        public final long startUhr;
        public final Map<String, Integer> anzahl;
        public final Map<String, Long> zuletzt;

        Bilanz(long startUhr, Map<String, Integer> anzahl, Map<String, Long> zuletzt) {
            this.startUhr = startUhr;
            this.anzahl = Collections.unmodifiableMap(anzahl);
            this.zuletzt = Collections.unmodifiableMap(zuletzt);
        }
    }

    /** Modus aus; liefert die Bilanz genau einmal, null = war gar nicht an. */
    public synchronized Bilanz beenden() {
        if (!aktiv) return null;
        Map<String, Integer> n = new LinkedHashMap<>();
        for (Map.Entry<String, int[]> e : gezaehlt.entrySet()) n.put(e.getKey(), e.getValue()[0]);
        Bilanz b = new Bilanz(startUhr, n, new LinkedHashMap<>(zuletzt));
        leeren();
        return b;
    }

    // ---------------- Datei ----------------

    public synchronized JSONObject alsJson(long mono) throws JSONException {
        if (!aktiv) return new JSONObject().put("aktiv", false);
        JSONObject z = new JSONObject();
        for (Map.Entry<String, int[]> e : gezaehlt.entrySet()) {
            z.put(e.getKey(), new JSONObject().put("n", e.getValue()[0]).put("t", zuletzt.get(e.getKey())));
        }
        return new JSONObject().put("aktiv", true).put("start", startUhr).put("bis", bisUhr).put("dauer", dauerMs)
                .put("verbraucht", verbraucht(mono)).put("salz", hex(salz)).put("hash", hex(pinHash))
                .put("fehl", fehlversuche).put("gezaehlt", z);
    }

    /** Aus der Datei nach einem Neustart. Unvollständig oder unsinnig = aus, damit der Wächter nie hängen bleibt. */
    public static WerkstattRegel ausJson(JSONObject j, long mono) {
        WerkstattRegel r = new WerkstattRegel();
        if (j == null || !j.optBoolean("aktiv", false)) return r;
        long start = j.optLong("start", -1), bis = j.optLong("bis", -1), dauer = j.optLong("dauer", -1);
        long verbraucht = j.optLong("verbraucht", -1);
        byte[] salz = bytes(j.optString("salz", "")), hash = bytes(j.optString("hash", ""));
        if (start < 0 || dauer < MIN_MS || dauer > MAX_MS || bis != start + dauer || verbraucht < 0
                || salz.length != 16 || hash.length != 32) return r;
        r.aktiv = true;
        r.startUhr = start;
        r.bisUhr = bis;
        r.dauerMs = dauer;
        r.verbrauchtMs = verbraucht;
        r.abMono = mono;
        r.salz = salz;
        r.pinHash = hash;
        r.fehlversuche = Math.max(0, j.optInt("fehl", 0));
        r.letzterFehler = mono;   // die Wartezeit beginnt nach einem Neustart neu
        JSONObject z = j.optJSONObject("gezaehlt");
        if (z != null) {
            for (java.util.Iterator<String> i = z.keys(); i.hasNext(); ) {
                String k = i.next();
                JSONObject e = z.optJSONObject(k);
                if (e == null || e.optInt("n", 0) <= 0) continue;
                r.gezaehlt.put(k, new int[] {e.optInt("n", 0)});
                r.zuletzt.put(k, e.optLong("t", start));
            }
        }
        return r;
    }

    private static String hex(byte[] b) {
        StringBuilder sb = new StringBuilder();
        for (byte x : b) sb.append(Character.forDigit((x >> 4) & 15, 16)).append(Character.forDigit(x & 15, 16));
        return sb.toString();
    }

    private static byte[] bytes(String h) {
        if (h == null || h.length() % 2 != 0 || !h.matches("[0-9a-f]*")) return new byte[0];
        byte[] b = new byte[h.length() / 2];
        for (int i = 0; i < b.length; i++) b[i] = (byte) Integer.parseInt(h.substring(2 * i, 2 * i + 2), 16);
        return b;
    }
}
