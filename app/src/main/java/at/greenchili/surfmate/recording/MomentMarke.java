package at.greenchili.surfmate.recording;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import at.greenchili.surfmate.logging.DaemonLogger;
import at.greenchili.surfmate.storage.Aufbewahrung;

/**
 * P4 „Moment markieren“ (06.12.2026, VERTRAG_P4 §3): vom Autobildschirm oder vom Handy einen Zeitpunkt sichern.
 *
 * <ul>
 *   <li>Läuft die Kamera frei (Dashcam), entsteht über {@link ManualClipService} ein Sofort-Clip −20 s/+10 s
 *       ({@code status:"aufnahme"}).</li>
 *   <li>Gehört die Kamera dem Wächter oder einer anderen Aufnahme (Sofort-Clip dann abgelehnt), wird nur der Zeitpunkt
 *       gemerkt ({@code status:"gemerkt"}).</li>
 *   <li>In beiden Fällen schützt ein Takt jede Aufnahme, die den Zeitpunkt abdeckt ({@link #passende}), wie „Behalten“
 *       ({@link Aufbewahrung#behalten}), bis {@link #WARTEN_MS} lang. Danach: {@code geschuetzt} oder ehrlich
 *       {@code kein_clip}.</li>
 *   <li>Kein Ort, kein Bild in der Marke. Höchstens {@link #MAX_MARKEN}, Ratenlimit {@link #LIMIT} je
 *       {@link #LIMIT_FENSTER_MS}. Nichts außen Sicht- oder Hörbares.</li>
 * </ul>
 */
public final class MomentMarke {
    private static final DaemonLogger logger = DaemonLogger.getInstance("MomentMarke");

    public static final int SEKUNDEN_VORHER = 20;
    public static final int SEKUNDEN_NACHHER = 10;
    /** Eine Aufnahme deckt den Zeitpunkt, wenn sie bis so lange davor begann (Dashcam-Segmente sind kürzer) … */
    static final long ABDECKEN_VOR_MS = 5 * 60_000L;
    /** … oder bis so lange danach (Nachlauf, Folgesegment, Sofort-Clip). */
    static final long ABDECKEN_NACH_MS = 60_000L;
    /** So lange wird nach passenden Aufnahmen gesucht. */
    static final long WARTEN_MS = 15 * 60_000L;
    /** Nach dem ersten Treffer noch so lange weitersuchen (Folgesegment), dann fertig. */
    static final long NACHSUCHEN_MS = 3 * 60_000L;
    static final long TAKT_MS = 20_000L;
    public static final int MAX_MARKEN = 20;
    public static final int LIMIT = 6;
    public static final long LIMIT_FENSTER_MS = 10 * 60_000L;

    public static final String QUELLE_HANDY = "handy", QUELLE_AUTO = "auto";
    public static final String WARTET = "wartet", GESCHUETZT = "geschuetzt", KEIN_CLIP = "kein_clip";

    static final String DATEI = at.greenchili.surfmate.util.DaemonStorage.rebase(
            "/data/user_de/0/com.android.shell/surfmate/momente.json");

    /** Anbindung an Sofort-Clip, Index und Aufbewahrung; im Test ersetzt. */
    interface Umgebung {
        /** Sofort-Clip anfordern; true = angenommen. */
        boolean sofortClip(String quelle);
        /** Index-Zeilen (id, filename, timestamp) im Zeitfenster, neueste zuerst. */
        List<JSONObject> zeilen(long vonMs, long bisMs);
        boolean behalten(String stamm, long jetzt);
        long jetzt();
    }

    /** Ergebnis einer Markierung. */
    public static final class Ergebnis {
        public final boolean ok;
        public final String fehler;
        public final JSONObject json;

        Ergebnis(boolean ok, String fehler, JSONObject json) {
            this.ok = ok;
            this.fehler = fehler;
            this.json = json;
        }
    }

    // ---------------------------------------------------------------- reine Logik

    /**
     * Aufnahmen, die den Zeitpunkt {@code t} abdecken: die jüngste, die höchstens {@link #ABDECKEN_VOR_MS} davor begann,
     * und alle, die bis {@link #ABDECKEN_NACH_MS} danach begannen. Rückgabe: Zeilen (id, filename).
     */
    static List<JSONObject> passende(List<JSONObject> zeilen, long t) {
        List<JSONObject> out = new ArrayList<>();
        if (zeilen == null) return out;
        JSONObject davor = null;
        for (JSONObject z : zeilen) {
            if (z == null) continue;
            long ts = z.optLong("timestamp", 0);
            if (ts <= 0 || z.optString("filename", "").isEmpty()) continue;
            if (ts > t && ts <= t + ABDECKEN_NACH_MS) out.add(z);
            else if (ts <= t && ts >= t - ABDECKEN_VOR_MS) {
                if (davor == null || ts > davor.optLong("timestamp", 0)) davor = z;
            }
        }
        if (davor != null) out.add(0, davor);
        return out;
    }

    /** Ist die Suche für diese Marke beendet? */
    static boolean fertig(long t, long ersterTreffer, long jetzt) {
        if (ersterTreffer > 0) return jetzt >= Math.max(ersterTreffer, t) + NACHSUCHEN_MS;
        return jetzt >= t + WARTEN_MS;
    }

    // ---------------------------------------------------------------- Zustand

    private static volatile MomentMarke instanz;

    public static MomentMarke get() {
        MomentMarke m = instanz;
        if (m == null) {
            synchronized (MomentMarke.class) {
                if (instanz == null) instanz = new MomentMarke(new Echt(), DATEI, true);
                m = instanz;
            }
        }
        return m;
    }

    private final Umgebung u;
    private final String datei;
    private final ArrayDeque<JSONObject> marken = new ArrayDeque<>();
    private final ArrayDeque<Long> letzte = new ArrayDeque<>();
    private ScheduledExecutorService takt;
    private final boolean mitTakt;
    private boolean geladen;

    MomentMarke(Umgebung u, String datei, boolean mitTakt) {
        this.u = u;
        this.datei = datei;
        this.mitTakt = mitTakt;
    }

    /** Moment markieren ({@link #QUELLE_HANDY} oder {@link #QUELLE_AUTO}). */
    public synchronized Ergebnis markieren(String quelle) {
        laden();
        long jetzt = u.jetzt();
        while (!letzte.isEmpty() && jetzt - letzte.peekFirst() >= LIMIT_FENSTER_MS) letzte.pollFirst();
        if (letzte.size() >= LIMIT) return new Ergebnis(false, "ratenlimit", null);
        letzte.addLast(jetzt);
        String q = QUELLE_HANDY.equals(quelle) ? QUELLE_HANDY : QUELLE_AUTO;
        boolean clip;
        try {
            clip = u.sofortClip(q);
        } catch (Throwable t) {
            clip = false;
        }
        JSONObject m;
        try {
            m = new JSONObject().put("id", "m" + jetzt).put("zeit", jetzt).put("quelle", q)
                    .put("art", clip ? "aufnahme" : "gemerkt").put("status", WARTET).put("clips", new JSONArray())
                    .put("ersterTreffer", 0L);
            marken.addLast(m);
            while (marken.size() > MAX_MARKEN) marken.pollFirst();
            speichern();
            logger.info("Moment markiert (" + q + ", " + (clip ? "Sofort-Clip" : "nur Zeitpunkt") + ")");
            starteTakt();
            return new Ergebnis(true, null, new JSONObject().put("ok", true).put("id", m.getString("id"))
                    .put("status", clip ? "aufnahme" : "gemerkt")
                    .put("sekundenVorher", SEKUNDEN_VORHER).put("sekundenNachher", SEKUNDEN_NACHHER));
        } catch (Exception e) {
            return new Ergebnis(false, "speichern", null);
        }
    }

    /** Stand für Web und Handy (neueste zuerst). */
    public synchronized JSONObject stand() throws Exception {
        laden();
        JSONArray a = new JSONArray();
        List<JSONObject> l = new ArrayList<>(marken);
        for (int i = l.size() - 1; i >= 0; i--) {
            JSONObject m = l.get(i);
            a.put(new JSONObject().put("id", m.optString("id")).put("zeit", m.optLong("zeit"))
                    .put("quelle", m.optString("quelle")).put("art", m.optString("art"))
                    .put("status", m.optString("status")).put("clips", m.optJSONArray("clips")));
        }
        return new JSONObject().put("ok", true).put("momente", a);
    }

    /** Ein Takt: offene Marken gegen den Index prüfen und passende Aufnahmen schützen. @return Zahl noch offener. */
    synchronized int pruefen() {
        laden();
        long jetzt = u.jetzt();
        int offen = 0;
        boolean geaendert = false;
        for (JSONObject m : marken) {
            if (!WARTET.equals(m.optString("status"))) continue;
            long t = m.optLong("zeit");
            try {
                List<JSONObject> p = passende(u.zeilen(t - ABDECKEN_VOR_MS, t + ABDECKEN_NACH_MS), t);
                JSONArray clips = m.optJSONArray("clips");
                if (clips == null) clips = new JSONArray();
                Set<String> schon = new LinkedHashSet<>();
                for (int i = 0; i < clips.length(); i++) schon.add(clips.optString(i));
                for (JSONObject z : p) {
                    String id = z.optString("id", "");
                    String stamm = Aufbewahrung.stamm(z.optString("filename"));
                    if (id.isEmpty() || schon.contains(id)) continue;
                    if (u.behalten(stamm, jetzt)) {
                        clips.put(id);
                        schon.add(id);
                        geaendert = true;
                        if (m.optLong("ersterTreffer", 0) <= 0) m.put("ersterTreffer", jetzt);
                    }
                }
                m.put("clips", clips);
                if (fertig(t, m.optLong("ersterTreffer", 0), jetzt)) {
                    m.put("status", clips.length() > 0 ? GESCHUETZT : KEIN_CLIP);
                    geaendert = true;
                } else {
                    offen++;
                }
            } catch (Throwable e) {
                offen++;
            }
        }
        if (geaendert) speichern();
        return offen;
    }

    private void starteTakt() {
        if (!mitTakt || takt != null) return;
        takt = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread th = new Thread(r, "MomentMarke");
            th.setDaemon(true);
            th.setPriority(Thread.MIN_PRIORITY);
            return th;
        });
        takt.scheduleWithFixedDelay(() -> {
            try {
                pruefen();
            } catch (Throwable ignored) {
            }
        }, TAKT_MS, TAKT_MS, TimeUnit.MILLISECONDS);
    }

    private void laden() {
        if (geladen) return;
        geladen = true;
        if (datei == null) return;
        try {
            File f = new File(datei);
            if (!f.isFile() || f.length() > 128 * 1024) return;
            JSONArray a = new JSONObject(new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8))
                    .optJSONArray("momente");
            if (a == null) return;
            boolean offen = false;
            for (int i = 0; i < a.length() && i < MAX_MARKEN; i++) {
                JSONObject m = a.optJSONObject(i);
                if (m == null) continue;
                marken.addLast(m);
                offen |= WARTET.equals(m.optString("status"));
            }
            if (offen) starteTakt();
        } catch (Throwable t) {
            logger.warn("Momente-Datei unlesbar: " + t.getClass().getSimpleName());
        }
    }

    private void speichern() {
        if (datei == null) return;
        try {
            JSONArray a = new JSONArray();
            for (JSONObject m : marken) a.put(m);
            File f = new File(datei);
            File dir = f.getParentFile();
            if (dir != null && !dir.isDirectory()) return;
            File tmp = new File(datei + ".tmp");
            Files.write(tmp.toPath(), new JSONObject().put("momente", a).toString().getBytes(StandardCharsets.UTF_8));
            if (!tmp.renameTo(f)) {
                Files.copy(tmp.toPath(), f.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                Files.deleteIfExists(tmp.toPath());
            }
        } catch (Throwable t) {
            logger.warn("Momente speichern fehlgeschlagen: " + t.getClass().getSimpleName());
        }
    }

    // ---------------------------------------------------------------- echte Anbindung

    static final class Echt implements Umgebung {
        @Override
        public boolean sofortClip(String quelle) {
            ManualClipService.RequestResult r = ManualClipService.getInstance()
                    .requestClip(SEKUNDEN_VORHER, SEKUNDEN_NACHHER, "moment_" + quelle);
            return r != null && r.isAccepted();
        }

        @Override
        public List<JSONObject> zeilen(long vonMs, long bisMs) {
            at.greenchili.surfmate.server.RecordingsIndex idx = at.greenchili.surfmate.server.RecordingsIndex.getInstance();
            if (idx == null || !idx.isAvailable()) return new ArrayList<>();
            at.greenchili.surfmate.server.RecordingsIndex.Filter f = new at.greenchili.surfmate.server.RecordingsIndex.Filter();
            f.fromMs = vonMs;
            f.toMs = bisMs;
            return idx.queryRecordings(f, 50, 0);
        }

        @Override
        public boolean behalten(String stamm, long jetzt) {
            return Aufbewahrung.behalten(stamm, jetzt);
        }

        @Override
        public long jetzt() {
            return System.currentTimeMillis();
        }
    }
}
