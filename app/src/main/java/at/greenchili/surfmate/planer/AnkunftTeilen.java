package at.greenchili.surfmate.planer;

import org.json.JSONObject;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * V-5 „Ankunft teilen“ (0.1.43.39): ein Link auf dem Planer zeigt anderen die voraussichtliche Ankunft.
 * Vertrag in panoptes-gemeinsam {@code vertraege/auto-planer/eta.*.json} und {@code eta-beenden.*.json}.
 *
 * <ul>
 *   <li>Die Panoptes-Führung (App-Prozess) meldet über {@code POST /api/navi/ankunft/stand} nur Restzeit,
 *       Ziel-Name und den Namen des nächsten Stopps ({@code navmap/nav/AnkunftMelder}). Keine Position.</li>
 *   <li>Erst der ausdrückliche Tipp auf „Ankunft teilen“ schickt etwas hinaus: Ziel-Name, Ankunft (ISO mit
 *       Zeitzone), nächster Stopp. Danach höchstens alle {@link #NEU_SENDEN_MS} ein neuer Stand (sofort, wenn
 *       sich die Ankunft um mehr als {@link #SPRUNG_S} s verschiebt). Führung zu Ende → einmal beenden.</li>
 *   <li>Schlüssel: nur der Geräte-Schlüssel ({@code X-Geraete-Token}), wie beim Auto-Zustand.</li>
 * </ul>
 * Rein bis auf {@link #laufzeit()}; Netz, Umgebung und Uhr kommen von außen.
 */
public final class AnkunftTeilen {

    static final String OP_ETA = "eta";
    static final String OP_BEENDEN = "eta-beenden";
    /** Ohne neuen Stand der Führung so lange gilt: keine Führung. */
    static final long STAND_FRISCH_MS = 3 * 60_000L;
    static final long NEU_SENDEN_MS = 2 * 60_000L;
    static final long SPRUNG_S = 180;
    /** Planer nimmt höchstens 48 h voraus an. */
    static final long REST_MAX_S = 47L * 3600L;
    static final int NAME_MAX = 60;

    /** Umgebung (Laufzeit bzw. Test). */
    public interface Umgebung {
        String autoId();
        /** {Header, Wert} des Geräte-Schlüssels oder null. */
        String[] token();
        ZoneId zone();
    }

    private final AutoZustand.Netz netz;
    private final Umgebung env;
    private final ExecutorService hinten;

    // Stand der Führung (aus dem App-Prozess)
    private String ziel, stopp;
    private long ankunftMs = -1, standMs = -1;
    // Teilen
    private boolean teilt;
    private String link, gueltigBis;
    private long gesendetMs = -1, gesendetAnkunftMs = -1;
    private String letzterFehler;

    AnkunftTeilen(AutoZustand.Netz netz, Umgebung env, ExecutorService hinten) {
        this.netz = netz;
        this.env = env;
        this.hinten = hinten;
    }

    // ---------------------------------------------------------------- rein

    /** Rein: Name kürzen und glätten (Planer schneidet bei 60 Zeichen). */
    static String name(String s) {
        if (s == null) return "";
        String t = s.replaceAll("\\s+", " ").trim();
        return t.length() > NAME_MAX ? t.substring(0, NAME_MAX) : t;
    }

    /** Rein: Zeitpunkt als ISO mit Zeitzone, auf Sekunden. */
    static String iso(long ms, ZoneId zone) {
        return DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(
                Instant.ofEpochMilli(ms).truncatedTo(ChronoUnit.SECONDS).atZone(zone).toOffsetDateTime());
    }

    /** Rein: Anfrage {@code eta} laut Vertrag (Zeiten und Namen, keine Koordinaten). */
    static JSONObject anfrage(String autoId, String ziel, long ankunftMs, String stopp, ZoneId zone) throws Exception {
        JSONObject b = new JSONObject();
        b.put("auto", autoId);
        b.put("ziel", name(ziel));
        b.put("ankunft", iso(ankunftMs, zone));
        String s = name(stopp);
        if (!s.isEmpty()) b.put("naechster_stopp", new JSONObject().put("name", s));
        return b;
    }

    /** Rein: Link der Antwort zur ganzen Adresse; nur {@code /ev/eta/<id>} mit harmlosen Zeichen. */
    static String linkVoll(String link) {
        if (link == null || !link.matches("^/ev/eta/[A-Za-z0-9_-]{1,40}$")) return null;
        String basis = PlanerSchluessel.BASIS;
        int i = basis.indexOf("/ev/");
        return (i > 0 ? basis.substring(0, i) : basis) + link;
    }

    /** Rein: Stand der Führung gültig? */
    static boolean frisch(long standMs, long jetztMs) {
        return standMs > 0 && jetztMs - standMs >= 0 && jetztMs - standMs <= STAND_FRISCH_MS;
    }

    /** Rein: jetzt einen neuen Stand senden? */
    static boolean faellig(long gesendetMs, long gesendetAnkunftMs, long ankunftMs, long jetztMs) {
        if (gesendetMs < 0) return true;
        if (Math.abs(ankunftMs - gesendetAnkunftMs) > SPRUNG_S * 1000L) return true;
        return jetztMs - gesendetMs >= NEU_SENDEN_MS;
    }

    // ---------------------------------------------------------------- Ablauf

    /**
     * Stand der Führung aus dem App-Prozess: {@code {rest_s, ziel, stopp?}} oder {@code {ende:true}}.
     * Teilt das Auto gerade, geht (falls fällig) im Hintergrund ein neuer Stand hinaus.
     */
    public synchronized JSONObject stand(JSONObject req, long jetztMs) throws Exception {
        if (req == null) req = new JSONObject();
        if (req.optBoolean("ende", false)) {
            standMs = -1;
            ankunftMs = -1;
            if (teilt) {
                teilt = false;
                hinten.execute(this::beendenSenden);
            }
            return new JSONObject().put("ok", true);
        }
        long rest = req.optLong("rest_s", -1);
        String z = name(req.optString("ziel", ""));
        if (rest < 0 || rest > REST_MAX_S || z.isEmpty()) return new JSONObject().put("ok", false).put("grund", "ungueltig");
        ziel = z;
        stopp = name(req.optString("stopp", ""));
        ankunftMs = jetztMs + rest * 1000L;
        standMs = jetztMs;
        if (teilt && faellig(gesendetMs, gesendetAnkunftMs, ankunftMs, jetztMs)) {
            gesendetMs = jetztMs;   // nicht doppelt anstoßen, solange der Versand läuft
            final long an = ankunftMs;
            final String zz = ziel, ss = stopp;
            hinten.execute(() -> senden(zz, an, ss, jetztMs));
        }
        return new JSONObject().put("ok", true);
    }

    /** Tipp auf „Ankunft teilen“: sofort senden und den Link liefern. */
    public JSONObject teilen(long jetztMs) throws Exception {
        String z, s;
        long an;
        synchronized (this) {
            if (!frisch(standMs, jetztMs)) return status(jetztMs).put("ok", false).put("grund", "keine_fuehrung");
            z = ziel;
            s = stopp;
            an = ankunftMs;
        }
        String grund = senden(z, an, s, jetztMs);
        synchronized (this) {
            if (grund == null) teilt = true;
            JSONObject o = status(jetztMs).put("ok", grund == null);
            if (grund != null) o.put("grund", grund);
            return o;
        }
    }

    /** Tipp auf „Nicht mehr teilen“: Link am Planer beenden. */
    public JSONObject beenden(long jetztMs) throws Exception {
        synchronized (this) {
            teilt = false;
        }
        String grund = beendenSenden();
        JSONObject o = status(jetztMs).put("ok", grund == null);
        if (grund != null) o.put("grund", grund);
        return o;
    }

    /** Stand für navi.html. Keine Koordinaten, nur was die Seite zeigt. */
    public synchronized JSONObject status(long jetztMs) throws Exception {
        boolean fuehrung = frisch(standMs, jetztMs);
        JSONObject o = new JSONObject();
        o.put("fuehrung", fuehrung);
        o.put("teilt", teilt);
        o.put("verbunden", env.token() != null);
        if (fuehrung) {
            o.put("ziel", ziel);
            o.put("ankunft", iso(ankunftMs, env.zone()));
            if (stopp != null && !stopp.isEmpty()) o.put("stopp", stopp);
        }
        if (teilt && link != null) {
            o.put("link", link);
            if (gueltigBis != null) o.put("gueltig_bis", gueltigBis);
        }
        if (letzterFehler != null) o.put("fehler", letzterFehler);
        return o;
    }

    /** Sendet einen Stand; null = gut, sonst Grund (kein_schluessel, kein_netz, planer). */
    String senden(String z, long an, String s, long jetztMs) {
        String[] token = env.token();
        String autoId = env.autoId();
        if (token == null || autoId == null || !autoId.matches("^[A-Za-z0-9_-]{1,32}$")) return fehler("kein_schluessel");
        try {
            PlanerVerbindung.Antwort a = netz.post(OP_ETA, token, anfrage(autoId, z, an, s, env.zone()));
            if (a == null) return fehler("kein_netz");
            String voll = linkVoll(a.body.optString("link", null));
            if (a.code != 200 || !a.body.optBoolean("ok", false) || voll == null) {
                at.greenchili.surfmate.logging.DaemonLogger.getInstance("AnkunftTeilen")
                        .warn("eta: Planer antwortet " + a.code);
                return fehler("planer");
            }
            synchronized (this) {
                link = voll;
                gueltigBis = a.body.optString("gueltig_bis", null);
                gesendetMs = jetztMs;
                gesendetAnkunftMs = an;
                letzterFehler = null;
            }
            return null;
        } catch (Exception e) {
            at.greenchili.surfmate.logging.DaemonLogger.getInstance("AnkunftTeilen")
                    .warn("AnkunftTeilen.senden: Ausnahme ignoriert (" + e.getClass().getSimpleName() + ")");
            return fehler("kein_netz");
        }
    }

    private String beendenSenden() {
        String[] token = env.token();
        String autoId = env.autoId();
        synchronized (this) {
            link = null;
            gueltigBis = null;
            gesendetMs = -1;
            gesendetAnkunftMs = -1;
        }
        if (token == null || autoId == null) return fehler("kein_schluessel");
        try {
            PlanerVerbindung.Antwort a = netz.post(OP_BEENDEN, token, new JSONObject().put("auto", autoId));
            if (a == null) return fehler("kein_netz");
            if (a.code != 200) return fehler("planer");
            synchronized (this) {
                letzterFehler = null;
            }
            return null;
        } catch (Exception e) {
            at.greenchili.surfmate.logging.DaemonLogger.getInstance("AnkunftTeilen")
                    .warn("AnkunftTeilen.beenden: Ausnahme ignoriert (" + e.getClass().getSimpleName() + ")");
            return fehler("kein_netz");
        }
    }

    private synchronized String fehler(String g) {
        letzterFehler = g;
        return g;
    }

    // ---------------------------------------------------------------- Laufzeit

    private static volatile AnkunftTeilen instanz;

    public static AnkunftTeilen laufzeit() {
        AnkunftTeilen a = instanz;
        if (a != null) return a;
        synchronized (AnkunftTeilen.class) {
            if (instanz != null) return instanz;
            final AutoZustand.LaufzeitUmgebung lz = new AutoZustand.LaufzeitUmgebung();
            Umgebung env = new Umgebung() {
                public String autoId() { return lz.autoId(); }
                public String[] token() { return lz.geraeteToken(); }
                public ZoneId zone() { return ZoneId.systemDefault(); }
            };
            ExecutorService ex = Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "AnkunftTeilen");
                t.setDaemon(true);
                return t;
            });
            instanz = new AnkunftTeilen(AutoZustand::post, env, ex);
            return instanz;
        }
    }
}
