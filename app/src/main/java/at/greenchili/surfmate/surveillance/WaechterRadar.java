package at.greenchili.surfmate.surveillance;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

import at.greenchili.surfmate.ai.Detection;
import at.greenchili.surfmate.logging.DaemonLogger;

/**
 * P4 Wächter-Radar (06.12.2026, VERTRAG_P4): Was der Wächter bestätigt erkannt hat, als grobe Richtung um das Auto.
 *
 * <p>Regeln:
 * <ul>
 *   <li>Nur bestätigte Erkennungen (gleiche Mehrbild-Prüfung wie für Aufnahmen), eingespeist aus
 *       {@code SurveillanceEngineGpu} im Quadranten-Raum (320×240). Die Erkennung selbst ändert sich nicht.</li>
 *   <li>Richtung ist eine <b>Schätzung</b>: Seite der Kamera ±45° nach der Lage im Bild ({@link #winkel}). Keine
 *       Kalibrierung, keine Meter; Nähe nur aus der Kastenhöhe. Die Antwort trägt immer {@code geschaetzt:true}.</li>
 *   <li>Gespeichert werden nur Art, Winkel, Nähe, Zeit, Kamera: kein Ort, kein Bild, keine Kästen. Höchstens
 *       {@link #MAX_PUNKTE}, nichts älter als {@link #MAX_ALTER_MS}. Eine Spur gibt höchstens alle {@link #SPUR_ABSTAND_MS}
 *       einen Punkt.</li>
 *   <li>Fehler beim Speichern oder Einspeisen ändern den Wächter nie (alles in try/catch beim Aufrufer).</li>
 * </ul>
 */
public final class WaechterRadar {
    private static final DaemonLogger logger = DaemonLogger.getInstance("WaechterRadar");

    public static final int MAX_PUNKTE = 300;
    public static final long MAX_ALTER_MS = 72L * 60 * 60_000L;
    public static final long SPUR_ABSTAND_MS = 5_000L;
    public static final int STANDARD_STUNDEN = 24;
    /** Breite des Sichtkegels einer Kamera im Radar (Grad). */
    public static final int KEGEL_BREITE = 90;
    static final float MIN_SICHER = 0.35f;
    static final long SPEICHERN_ABSTAND_MS = 30_000L;

    /** Quadranten wie {@link MotionPipelineV2#QUADRANT_NAMES}: 0 vorne, 1 rechts, 2 hinten, 3 links. */
    static final String[] SEITEN = {"vorne", "rechts", "hinten", "links"};
    static final int[] SEITEN_WINKEL = {0, 90, 180, 270};

    static final String DATEI = at.greenchili.surfmate.util.DaemonStorage.rebase(
            "/data/user_de/0/com.android.shell/surfmate/waechter_radar.json");

    /** Ein Radar-Punkt. */
    static final class Punkt {
        final String id;
        final String art;
        final int winkel;
        final double naehe;
        final String zone;
        final long zeit;
        final int kamera;
        final double sicher;

        Punkt(String id, String art, int winkel, double naehe, String zone, long zeit, int kamera, double sicher) {
            this.id = id;
            this.art = art;
            this.winkel = winkel;
            this.naehe = naehe;
            this.zone = zone;
            this.zeit = zeit;
            this.kamera = kamera;
            this.sicher = sicher;
        }

        JSONObject json() throws Exception {
            return new JSONObject().put("id", id).put("art", art).put("winkel", winkel)
                    .put("naehe", Math.round(naehe * 100) / 100.0).put("zone", zone).put("zeit", zeit)
                    .put("kamera", kamera).put("seite", SEITEN[kamera])
                    .put("sicher", Math.round(sicher * 100) / 100.0);
        }

        static Punkt aus(JSONObject o) {
            int k = o.optInt("kamera", -1);
            String art = o.optString("art", "");
            if (k < 0 || k > 3 || art.isEmpty()) return null;
            return new Punkt(o.optString("id", ""), art, o.optInt("winkel", SEITEN_WINKEL[k]),
                    o.optDouble("naehe", 0.5), o.optString("zone", "mittel"), o.optLong("zeit", 0), k,
                    o.optDouble("sicher", 0.5));
        }
    }

    // ---------------------------------------------------------------- reine Logik

    /** COCO-Klasse → Art im Radar; null = nicht im Radar. */
    static String art(int classId) {
        if (classId == 0) return "person";
        if (classId == 2 || classId == 5 || classId == 7) return "fahrzeug";
        if (classId == 1 || classId == 3) return "rad";
        if (classId >= 14 && classId <= 23) return "tier";
        return null;
    }

    /**
     * Geschätzter Winkel um das Auto (0 = vorne, im Uhrzeigersinn). Annahme: jede Kamera schaut nach außen und ihr Bild
     * ist nicht gespiegelt, dann läuft links→rechts im Bild im Uhrzeigersinn um das Auto. Spanne ±45° um die Seite.
     *
     * @param mitte01 waagrechte Kastenmitte im Kamerabild, 0 = links, 1 = rechts
     */
    static int winkel(int kamera, float mitte01) {
        float m = Math.max(0f, Math.min(1f, mitte01));
        int w = Math.round(SEITEN_WINKEL[kamera] + (m - 0.5f) * KEGEL_BREITE);
        return ((w % 360) + 360) % 360;
    }

    /** Nähe 0..1 aus der Kastenhöhe relativ zum Kamerabild (1 = direkt am Auto). Grob, ohne Meter. */
    static double naehe(float relHoehe) {
        double n = 0.15 + relHoehe * 1.6;
        return Math.max(0.15, Math.min(0.95, n));
    }

    /** Zone wie die Live-Umgebung ({@link LiveUmgebung#zone}). */
    static String zone(float relHoehe) {
        return LiveUmgebung.zone(relHoehe);
    }

    /** Sichtkegel der Kamera mit dem jüngsten Punkt (null ohne Punkte). */
    static JSONObject kegel(List<Punkt> punkte) throws Exception {
        Punkt j = null;
        for (Punkt p : punkte) if (j == null || p.zeit > j.zeit) j = p;
        if (j == null) return null;
        return new JSONObject().put("winkel", SEITEN_WINKEL[j.kamera]).put("breite", KEGEL_BREITE)
                .put("kamera", j.kamera).put("zeit", j.zeit);
    }

    // ---------------------------------------------------------------- Speicher

    private static final WaechterRadar INSTANZ = new WaechterRadar(DATEI);

    public static WaechterRadar get() {
        return INSTANZ;
    }

    private final String datei;
    private final ArrayDeque<Punkt> punkte = new ArrayDeque<>();
    private final Map<Integer, Long> spurZuletzt = new HashMap<>();
    private boolean geladen;
    private long zaehler;
    private long gespeichertAt;
    private boolean ungespeichert;

    WaechterRadar(String datei) {
        this.datei = datei;
    }

    /**
     * Bestätigte Erkennungen eines KI-Laufs einspeisen (Quadranten-Raum).
     *
     * @param dets     Kästen im Quadranten-Raum ({@code qW}×{@code qH})
     * @param spuren   Spur-Kennungen je Kasten (gleiche Reihenfolge), darf kürzer sein oder null
     * @param kamera   Quadrant 0..3
     */
    public synchronized int melden(List<Detection> dets, int[] spuren, int kamera, int qW, int qH, long jetzt) {
        if (dets == null || kamera < 0 || kamera > 3 || qW <= 1 || qH <= 1) return 0;
        laden();
        int neu = 0;
        for (int i = 0; i < dets.size(); i++) {
            Detection d = dets.get(i);
            if (d == null || d.getConfidence() < MIN_SICHER) continue;
            String art = art(d.getClassId());
            if (art == null) continue;
            int spur = spuren != null && i < spuren.length ? spuren[i] : 0;
            if (spur > 0) {
                Long z = spurZuletzt.get(spur);
                if (z != null && jetzt - z < SPUR_ABSTAND_MS) continue;
                spurZuletzt.put(spur, jetzt);
            }
            float mitte = (d.getX() + d.getW() / 2f) / qW;
            float rel = d.getH() / (float) qH;
            punkte.addLast(new Punkt("r" + (++zaehler), art, winkel(kamera, mitte), naehe(rel), zone(rel), jetzt,
                    kamera, d.getConfidence()));
            neu++;
        }
        if (neu > 0) {
            aufraeumen(jetzt);
            ungespeichert = true;
            if (jetzt - gespeichertAt >= SPEICHERN_ABSTAND_MS) speichern(jetzt);
        }
        return neu;
    }

    /** Antwort für Web und Handy (VERTRAG_P4 §2). */
    public synchronized JSONObject abfrage(int stunden, long jetzt) throws Exception {
        laden();
        aufraeumen(jetzt);
        if (ungespeichert && jetzt - gespeichertAt >= SPEICHERN_ABSTAND_MS) speichern(jetzt);
        int h = Math.max(1, Math.min(72, stunden));
        long ab = jetzt - h * 60L * 60_000L;
        List<Punkt> l = new ArrayList<>();
        for (Punkt p : punkte) if (p.zeit >= ab && p.zeit <= jetzt + 60_000L) l.add(p);
        JSONArray a = new JSONArray();
        for (int i = l.size() - 1; i >= 0; i--) a.put(l.get(i).json());   // neueste zuerst
        JSONObject k = kegel(l);
        return new JSONObject().put("ok", true).put("stand", jetzt).put("geschaetzt", true).put("stunden", h)
                .put("punkte", a).put("kegel", k == null ? JSONObject.NULL : k);
    }

    /** Alles löschen (z. B. Fahrzeug-Übergabe). */
    public synchronized void leeren() {
        punkte.clear();
        spurZuletzt.clear();
        geladen = true;
        ungespeichert = false;
        try {
            Files.deleteIfExists(new File(datei).toPath());
        } catch (Exception ignored) { }
    }

    synchronized int anzahl() {
        return punkte.size();
    }

    private void aufraeumen(long jetzt) {
        Iterator<Punkt> it = punkte.iterator();
        while (it.hasNext()) {
            if (jetzt - it.next().zeit > MAX_ALTER_MS) it.remove();
            else break;
        }
        while (punkte.size() > MAX_PUNKTE) punkte.pollFirst();
        if (spurZuletzt.size() > 200) {
            spurZuletzt.entrySet().removeIf(e -> jetzt - e.getValue() > SPUR_ABSTAND_MS);
            if (spurZuletzt.size() > 200) spurZuletzt.clear();
        }
    }

    private void laden() {
        if (geladen) return;
        geladen = true;
        try {
            File f = new File(datei);
            if (!f.isFile() || f.length() > 512 * 1024) return;
            JSONObject o = new JSONObject(new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8));
            JSONArray a = o.optJSONArray("punkte");
            zaehler = o.optLong("zaehler", 0);
            if (a == null) return;
            for (int i = 0; i < a.length(); i++) {
                JSONObject p = a.optJSONObject(i);
                Punkt x = p == null ? null : Punkt.aus(p);
                if (x != null) punkte.addLast(x);
            }
        } catch (Throwable t) {
            logger.warn("Radar-Datei unlesbar, beginne leer: " + t.getClass().getSimpleName());
        }
    }

    private void speichern(long jetzt) {
        gespeichertAt = jetzt;
        ungespeichert = false;
        try {
            JSONArray a = new JSONArray();
            for (Punkt p : punkte) a.put(p.json());
            File f = new File(datei);
            File dir = f.getParentFile();
            if (dir != null && !dir.isDirectory()) return;
            File tmp = new File(datei + ".tmp");
            Files.write(tmp.toPath(), new JSONObject().put("zaehler", zaehler).put("punkte", a).toString()
                    .getBytes(StandardCharsets.UTF_8));
            if (!tmp.renameTo(f)) {
                Files.copy(tmp.toPath(), f.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                Files.deleteIfExists(tmp.toPath());
            }
        } catch (Throwable t) {
            logger.warn("Radar speichern fehlgeschlagen: " + t.getClass().getSimpleName());
        }
    }
}
