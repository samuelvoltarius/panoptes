package at.greenchili.surfmate.tacho;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 0.1.42 (T3): Kamera- und Video-Ansicht im Panoptes-Tacho (Fahrerdisplay).
 *
 * <p><b>Kamera</b> über den vorhandenen Panoptes-Live-Kamera-Weg ({@code /api/camview/show|hide},
 * {@code target=cluster}). Keine eigene Kamera-Anbindung. Das Bild liegt nur im freien Feld, das das Design über
 * {@code tachoInstanz.ansicht(true)} / {@code ansichtBereich()} (T2, tacho-galerie.js) frei lässt; die Leiste mit dem
 * Tempo bleibt sichtbar. Meldet die Ansicht kein Feld ({@link #bereich}), zeigt der Tacho nichts.
 * <ul>
 *   <li><b>Rückwärtsgang:</b> Heckbild nur, wenn der Nutzer bestätigt hat, dass sein Tacho kein eigenes
 *       BYD-Rückfahrbild zeigt ({@link #K_HECK_OHNE_BYD}), und die Kamera nicht an die BYD-App abgegeben ist
 *       (dann zeigt BYD selbst). Im Zweifel nichts.</li>
 *   <li><b>Blinker</b> (nur gelesen): Seitenblick links/rechts mit den Regeln des Kerns: im Rückwärtsgang nie
 *       (suppressInReverse), kein Warnblinker (beide Seiten = nichts), weg {@link #NACHLAUF_MS} nach dem Blinken.
 *       Läuft schon der Kern-Seitenblick, zeigt der Tacho gar keine Kamera (dieselbe native Ebene).</li>
 *   <li><b>Rundumsicht</b> dauerhaft nur in P und nur, wenn der vorhandene {@code DrivingSafetyGuard} Stand meldet.</li>
 * </ul>
 * <p><b>Video</b> (eine gewählte Aufnahme): nur in P bei 0 km/h und nur, wenn der {@code DrivingSafetyGuard} Stand meldet.
 * Ohne Ton. Beim Gang-Wechsel sofort weg (Kern und Ansicht prüfen beide).
 *
 * <p>Alles ab Werk aus. Die Regeln unten sind rein und im Unit-Test belegt; {@link #schritt} wendet sie an.
 *
 * <p><b>0.1.43.30 Mittelbildschirm</b> ({@code TachoMitteActivity}, z. B. Dolphin Surf, dessen Fahrerdisplay Android nicht
 * erreicht): Mit dem eigenen Schalter {@link #K_MITTE} (ab Werk aus, Einschalten nur im Stand) zeigt auch die Mitte-Ansicht
 * die Kamera, mit genau denselben Regeln ({@link #entscheide}) im freien Feld ihres Designs, Ziel {@code head_unit}
 * (dieselbe native Ebene wie der Kern-Seitenblick am Infotainment, also nichts, was BYD dort nicht selbst auch zeigt).
 * Nie Video in der Mitte. Laeuft die Tacho-Projektion aufs Fahrerdisplay, gehoert die Kamera ihr und die Mitte zeigt nichts
 * ({@link #mitteDarf}). Ausgeblendet wird je Ziel nur das eigene Bild ({@link #anwenden}); das Ende-Signal der Mitte
 * ({@code tachoMitteKameraEnde}) beruehrt die Projektion nicht.
 */
public final class TachoKameraAnsicht {

    public static final String KEINE = "", HECK = "heck", LINKS = "links", RECHTS = "rechts", RUNDUM = "rundum";
    /** Wie {@code BS_OFF_DEBOUNCE_MS} im Kern-Seitenblick. */
    public static final long NACHLAUF_MS = 800L;
    /** Ohne Takt der Ansicht so lange → Kamera weg (fail-closed). */
    static final long OHNE_TAKT_MS = 1500L;

    static final String K_KAMERA = "kameraAn", K_HECK = "kameraHeck", K_HECK_OHNE_BYD = "kameraHeckOhneByd",
            K_SEITE = "kameraSeite", K_RUNDUM = "kameraRundum", K_VIDEO = "videoAn", K_VIDEO_ID = "videoId",
            K_MITTE = "kameraMitte";
    /** camview-Ziele: Fahrerdisplay (Projektion) bzw. Infotainment/Mittelbildschirm (Mitte-Ansicht). */
    static final String ZIEL_KOMBI = "cluster", ZIEL_MITTE = "head_unit";
    private static final Pattern ID = Pattern.compile("^[a-fA-F0-9]{32}$");

    private TachoKameraAnsicht() {}

    // ==================== Einstellungen ====================

    /** Gespeicherte Wahl; alles ab Werk aus. */
    public static final class Wahl {
        public final boolean kamera, heck, heckOhneByd, seite, rundum, video;
        /** 0.1.43.30: Kamera auch in der Mitte-Ansicht (ab Werk aus). */
        public final boolean mitte;
        public final String videoId;

        Wahl(boolean kamera, boolean heck, boolean heckOhneByd, boolean seite, boolean rundum, boolean video, String videoId) {
            this(kamera, heck, heckOhneByd, seite, rundum, video, videoId, false);
        }

        Wahl(boolean kamera, boolean heck, boolean heckOhneByd, boolean seite, boolean rundum, boolean video, String videoId,
             boolean mitte) {
            this.kamera = kamera; this.heck = heck; this.heckOhneByd = heckOhneByd; this.seite = seite;
            this.rundum = rundum; this.video = video; this.videoId = gueltigeId(videoId); this.mitte = mitte;
        }

        static Wahl aus(JSONObject s) {
            if (s == null) s = new JSONObject();
            return new Wahl(s.optBoolean(K_KAMERA, false), s.optBoolean(K_HECK, false), s.optBoolean(K_HECK_OHNE_BYD, false),
                    s.optBoolean(K_SEITE, false), s.optBoolean(K_RUNDUM, false), s.optBoolean(K_VIDEO, false),
                    s.optString(K_VIDEO_ID, ""), s.optBoolean(K_MITTE, false));
        }

        public JSONObject json() throws Exception {
            return new JSONObject().put(K_KAMERA, kamera).put(K_HECK, heck).put(K_HECK_OHNE_BYD, heckOhneByd)
                    .put(K_SEITE, seite).put(K_RUNDUM, rundum).put(K_VIDEO, video).put(K_VIDEO_ID, videoId)
                    .put(K_MITTE, mitte);
        }
    }

    static String gueltigeId(String id) {
        return id != null && ID.matcher(id.trim()).matches() ? id.trim().toLowerCase(java.util.Locale.ROOT) : "";
    }

    public static Wahl wahl() {
        try { return Wahl.aus(TachoNaviApp.sektion()); } catch (Throwable t) { return Wahl.aus(null); }
    }

    /**
     * Speichern. Ausschalten geht immer; Einschalten nur im Stand ({@code imStand}), wie „Tacho gestalten“.
     * Unbekannte Schlüssel fallen weg. Rückgabe: null = gespeichert, sonst Grund.
     */
    public static String speichern(JSONObject in, boolean imStand) {
        if (in == null) return "leer";
        Wahl alt = wahl();
        Map<String, Object> w = new HashMap<>();
        String[] schalter = {K_KAMERA, K_HECK, K_HECK_OHNE_BYD, K_SEITE, K_RUNDUM, K_VIDEO, K_MITTE};
        boolean[] vorher = {alt.kamera, alt.heck, alt.heckOhneByd, alt.seite, alt.rundum, alt.video, alt.mitte};
        for (int i = 0; i < schalter.length; i++) {
            if (!in.has(schalter[i])) continue;
            boolean neu = in.optBoolean(schalter[i], false);
            if (neu && !vorher[i] && !imStand) return "nur_im_stand";
            w.put(schalter[i], neu);
        }
        if (in.has(K_VIDEO_ID)) {
            String id = gueltigeId(in.optString(K_VIDEO_ID, ""));
            if (!in.optString(K_VIDEO_ID, "").isEmpty() && id.isEmpty()) return "ungueltige_aufnahme";
            w.put(K_VIDEO_ID, id);
        }
        if (w.isEmpty()) return null;
        try {
            return at.greenchili.surfmate.config.UnifiedConfigManager.updateValues(TachoNaviApp.SEKTION, w)
                    ? null : "nicht_gespeichert";
        } catch (Throwable t) {
            return "nicht_gespeichert";
        }
    }

    // ==================== Reine Regeln ====================

    /** Blinker-Seite aus dem gepackten Wert ({@code readTurnNow}: bit0 links, bit1 rechts, -1 unbekannt). Warnblinker = keine. */
    static String blinkerSeite(int gepackt) {
        if (gepackt < 0) return KEINE;
        boolean l = (gepackt & 1) != 0, r = (gepackt & 2) != 0;
        if (l && !r) return LINKS;
        if (r && !l) return RECHTS;
        return KEINE;
    }

    /**
     * Seitenblick mit Nachlauf: Solange geblinkt wird, die Seite; danach bleibt die letzte Seite noch
     * {@link #NACHLAUF_MS}. Ein Wechsel auf die andere Seite gilt sofort.
     */
    static String mitNachlauf(String roh, String letzte, long letzteMs, long jetzt) {
        if (!KEINE.equals(roh)) return roh;
        if (!KEINE.equals(letzte) && jetzt - letzteMs < NACHLAUF_MS) return letzte;
        return KEINE;
    }

    /**
     * Welche Kamera der Tacho zeigt.
     *
     * @param gang         P/R/N/D/M/S oder null (unbekannt)
     * @param seite        Seitenblick nach {@link #mitNachlauf}
     * @param bydHatKamera true = Kamera an die BYD-App abgegeben (BYD zeigt selbst), null = unbekannt
     * @param kernSeitenblick true = der Kern-Seitenblick ist an (dann nichts)
     * @param guardGrund   {@code DrivingSafetyGuard.getMovementBlockReason()}: null = Stand
     */
    static String entscheide(Wahl w, String gang, String seite, Boolean bydHatKamera, boolean kernSeitenblick, String guardGrund) {
        // Läuft der Kern-Seitenblick, gehört die Kamera-Ebene ihm (gleiche native Ebene) – der Tacho zeigt dann nichts.
        if (w == null || !w.kamera || gang == null || kernSeitenblick) return KEINE;
        if ("R".equals(gang)) {
            // Rückwärts: nie Seitenblick (suppressInReverse); Heck nur mit Bestätigung und wenn BYD sicher nicht selbst zeigt.
            return w.heck && w.heckOhneByd && Boolean.FALSE.equals(bydHatKamera) ? HECK : KEINE;
        }
        if (w.seite && (LINKS.equals(seite) || RECHTS.equals(seite))) return seite;
        if (w.rundum && "P".equals(gang) && guardGrund == null) return RUNDUM;
        return KEINE;
    }

    /**
     * 0.1.43.30: Darf die Mitte-Ansicht ueberhaupt eine Kamera zeigen? Nur mit eigenem Schalter und nur, solange keine
     * Tacho-Projektion aufs Fahrerdisplay laeuft (die hat Vorrang, eine Kamera-Ebene fuer beide gibt es nicht).
     */
    static boolean mitteDarf(Wahl w, boolean projektionAktiv) {
        return w != null && w.kamera && w.mitte && !projektionAktiv;
    }

    /** Video nur in P, bei 0 km/h, mit Stand laut DrivingSafetyGuard, gewählter Aufnahme und ohne Kamerabild. */
    static boolean videoErlaubt(Wahl w, String gang, double kmh, String guardGrund, String kamera) {
        return w != null && w.video && !w.videoId.isEmpty() && "P".equals(gang)
                && !Double.isNaN(kmh) && kmh >= 0 && kmh < 0.5 && guardGrund == null && KEINE.equals(kamera);
    }

    /** Freies Feld {x, y, w, h} in Pixeln des Fahrerdisplays aus der Ansicht; ungültig → null (dann nichts). */
    static int[] bereich(org.json.JSONArray a) {
        if (a == null || a.length() != 4) return null;
        int[] b = new int[4];
        for (int i = 0; i < 4; i++) {
            double v = a.optDouble(i, Double.NaN);
            if (Double.isNaN(v) || v < 0 || v > 8000) return null;
            b[i] = (int) Math.round(v);
        }
        return b[2] >= 80 && b[3] >= 60 ? b : null;
    }

    /** {@code cam=} für {@code /api/camview/show}. */
    static String cam(String ansicht) {
        switch (ansicht) {
            case HECK: return "rear";
            case LINKS: return "bs_left";
            case RECHTS: return "bs_right";
            case RUNDUM: return "all";
            default: return null;
        }
    }

    // ==================== Anwenden (Daemon) ====================

    private static final Object SPERRE = new Object();
    private static String gezeigt = KEINE;
    /** camview-Ziel des gezeigten Bilds ({@link #ZIEL_KOMBI}/{@link #ZIEL_MITTE}), leer = keins. */
    private static String gezeigtZiel = "";
    private static String letzteSeite = KEINE;
    private static long letzteSeiteMs = 0, letzterTaktMs = 0, letzterMitteTaktMs = 0;
    private static java.util.concurrent.ScheduledExecutorService waechter;

    /**
     * Ein Takt der Ansicht (aus {@link TachoAnsicht#daten()}): entscheiden und über camview anwenden.
     * Rückgabe: {kamera, video, videoId} für die Ansicht.
     */
    static JSONObject schritt(boolean aktiv, String gang, double kmh, int[] feld) throws Exception {
        Wahl w = wahl();
        long jetzt = System.currentTimeMillis();
        String guard = guardGrund();
        String ziel;
        synchronized (SPERRE) {
            letzterTaktMs = jetzt;
            String seite = seiteJetzt(jetzt);
            ziel = aktiv && feld != null ? entscheide(w, gang, seite, bydHatKamera(), kernSeitenblick(), guard) : KEINE;
            anwenden(ziel, feld, ZIEL_KOMBI);
        }
        if (aktiv && w.kamera) starteWaechter();
        boolean video = aktiv && feld != null && videoErlaubt(w, gang, kmh, guard, ziel);
        return new JSONObject().put("kamera", ziel).put("video", video).put("videoId", video ? w.videoId : "");
    }

    /**
     * 0.1.43.30: Takt der Mitte-Ansicht (Mittelbildschirm). Gleiche Regeln wie {@link #schritt}, Ziel {@link #ZIEL_MITTE},
     * nie Video. Laeuft die Projektion aufs Fahrerdisplay ({@code projektionAktiv}), bleibt die Kamera dort unberuehrt.
     */
    static JSONObject schrittMitte(boolean projektionAktiv, String gang, int[] feld) throws Exception {
        Wahl w = wahl();
        long jetzt = System.currentTimeMillis();
        String ziel = KEINE;
        boolean darf = mitteDarf(w, projektionAktiv);
        synchronized (SPERRE) {
            letzterMitteTaktMs = jetzt;
            String seite = seiteJetzt(jetzt);
            if (darf && feld != null) ziel = entscheide(w, gang, seite, bydHatKamera(), kernSeitenblick(), guardGrund());
            // Projektion aktiv: deren Bild nie anfassen; sonst nur das eigene Mitte-Bild steuern.
            if (!projektionAktiv) anwenden(ziel, feld, ZIEL_MITTE);
        }
        if (darf) starteWaechter();
        return new JSONObject().put("kamera", ziel).put("video", false).put("videoId", "");
    }

    /** Blinker lesen und Nachlauf anwenden (unter {@link #SPERRE}). */
    private static String seiteJetzt(long jetzt) {
        String roh = blinkerSeite(gepackterBlinker());
        if (!KEINE.equals(roh)) { letzteSeite = roh; letzteSeiteMs = jetzt; }
        return mitNachlauf(roh, letzteSeite, letzteSeiteMs, jetzt);
    }

    /** Ansicht beendet oder pausiert: eigenes Kamerabild sofort weg (sicherheitshalber jedes Tacho-Bild). */
    public static void ende() {
        synchronized (SPERRE) {
            if (!KEINE.equals(gezeigt)) anwenden(KEINE, null, gezeigtZiel);
        }
    }

    /** 0.1.43.30: Mitte-Ansicht beendet/verdeckt: nur ein Bild am Mittelbildschirm weg, die Projektion bleibt. */
    public static void endeMitte() {
        synchronized (SPERRE) { anwenden(KEINE, null, ZIEL_MITTE); }
    }

    private static String gezeigtFeld = "";

    /**
     * Anwenden fuer ein Ziel. Ausgeblendet wird nur, was der Tacho selbst an genau diesem Ziel zeigt; ein Wechsel des
     * Ziels zeigt das Bild neu (camview hat eine Ebene, die neue Lage ersetzt die alte).
     */
    private static void anwenden(String ziel, int[] feld, String target) {
        String geo = feld == null ? "" : feld[0] + "/" + feld[1] + "/" + feld[2] + "/" + feld[3];
        if (KEINE.equals(ziel)) {
            if (KEINE.equals(gezeigt) || !target.equals(gezeigtZiel)) return;
            camview("POST", "/api/camview/hide?persist=0");
            gezeigt = KEINE;
            gezeigtZiel = "";
            gezeigtFeld = "";
            return;
        }
        if (ziel.equals(gezeigt) && target.equals(gezeigtZiel) && geo.equals(gezeigtFeld)) return;
        camview("POST", showPfad(ziel, feld, target));
        gezeigt = ziel;
        gezeigtZiel = target;
        gezeigtFeld = geo;
    }

    /** Show-Aufruf: Kamera, Fahrerdisplay, genau das freie Feld, ohne Auto-Ausblenden (der Tacho blendet selbst aus). */
    static String showPfad(String ziel, int[] feld) {
        return showPfad(ziel, feld, ZIEL_KOMBI);
    }

    /** Wie oben, mit camview-Ziel ({@link #ZIEL_KOMBI} oder {@link #ZIEL_MITTE}, alles andere = Fahrerdisplay). */
    static String showPfad(String ziel, int[] feld, String target) {
        String t = ZIEL_MITTE.equals(target) ? ZIEL_MITTE : ZIEL_KOMBI;
        return "/api/camview/show?cam=" + cam(ziel) + "&target=" + t + "&geometry="
                + feld[0] + "/" + feld[1] + "/" + feld[2] + "/" + feld[3] + "&persist=0&autoHide=0";
    }

    private static void camview(String methode, String pfad) {
        try {
            at.greenchili.surfmate.server.StreamingApiHandler.handleBlindSpot(methode, pfad, "", new ByteArrayOutputStream());
            at.greenchili.surfmate.server.BefehlsLog.ereignis("tacho.kamera", pfad, null, null);
        } catch (Throwable ignored) { }
    }

    /** Ohne Takt des Ziels, das gerade ein Bild hat, {@link #OHNE_TAKT_MS} lang → Bild weg (fail-closed). */
    static boolean taktFehlt(String target, long jetzt, long kombiTakt, long mitteTakt) {
        long t = ZIEL_MITTE.equals(target) ? mitteTakt : kombiTakt;
        return jetzt - t > OHNE_TAKT_MS;
    }

    private static synchronized void starteWaechter() {
        if (waechter != null) return;
        waechter = java.util.concurrent.Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "tacho-kamera-waechter"); t.setDaemon(true); return t;
        });
        waechter.scheduleWithFixedDelay(() -> {
            synchronized (SPERRE) {
                if (!KEINE.equals(gezeigt)
                        && taktFehlt(gezeigtZiel, System.currentTimeMillis(), letzterTaktMs, letzterMitteTaktMs))
                    anwenden(KEINE, null, gezeigtZiel);
            }
        }, 500, 500, java.util.concurrent.TimeUnit.MILLISECONDS);
    }

    private static int gepackterBlinker() {
        try { return at.greenchili.surfmate.byd.BydDataCollector.getInstance().readTurnNow(); }
        catch (Throwable t) { return -1; }
    }

    private static Boolean bydHatKamera() {
        try {
            at.greenchili.surfmate.surveillance.GpuSurveillancePipeline p = at.greenchili.surfmate.daemon.CameraDaemon.getGpuPipeline();
            at.greenchili.surfmate.camera.PanoramicCameraGpu c = p != null ? p.getCamera() : null;
            return c != null ? c.isCameraYielded() : null;
        } catch (Throwable t) { return null; }
    }

    private static boolean kernSeitenblick() {
        try {
            return at.greenchili.surfmate.config.UnifiedConfigManager.INSTANCE.getBlindSpot().optBoolean("enabled", false);
        } catch (Throwable t) { return true; }
    }

    private static String guardGrund() {
        try { return at.greenchili.surfmate.byd.routing.DrivingSafetyGuard.getMovementBlockReason(); }
        catch (Throwable t) { return "state_unknown"; }
    }
}
