package at.greenchili.surfmate.power;

import org.json.JSONObject;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/**
 * 0.1.43.45 „Wachhalten nur bei Bedarf“ (ANALYSE_STROM_STAND Hebel 1, 5, 10). Rein entscheidbar, testbar.
 *
 * <p>Bei abgestelltem Auto ({@code onAndOff}) halten Panoptes-Teile die Headunit wach: die 10-s-Schleife mit künstlicher
 * Aktivität ({@code AccSentryDaemon}), die WakeLocks {@code AccSentry:Core} und {@code SurfMate:DaemonKeepalive} und
 * das Unterdrücken des MCU-Schlafs ({@code BatteryVoltageMonitorV2}). Das bleibt nur, wenn mindestens eins gilt:
 * <ul>
 *   <li>Wächter eingeschaltet und nicht durch den Wächter-Stopp (v12, soc, park) gestoppt,</li>
 *   <li>Telegram „auch abgestellt erreichbar“,</li>
 *   <li>Camping- oder Tiermodus aktiv,</li>
 *   <li>eine Aufnahme, ein Update oder ein Fernzugriff läuft,</li>
 *   <li>Smarthome: MQTT eingeschaltet oder Home Assistant gekoppelt (sonst verlören HA/MQTT-Nutzer ihre Werte im
 *   Stand),</li>
 *   <li>EV-Cockpit oder Besitzer-Handy gekoppelt (in den letzten 30 Tagen benutzt).</li>
 * </ul>
 *
 * <p><b>Batterieschutz geht vor:</b> Hat der Wächter-Stopp mit Grund {@code v12} oder {@code soc} gestoppt, halten nur
 * noch Aufnahme, Update, Fernzugriff und der Tiermodus wach (Tierschutz: der Tiermodus läuft bei 12 V LOW/Akku-Grenze
 * bewusst weiter und meldet wiederholt „Klima AUS – Tier prüfen!“). Telegram (eigener 12-V-Schlaf), Smarthome,
 * Kopplungen und Camping (heizt dann ohnehin nicht mehr) halten dann nicht mehr wach. Beim Stopp-Grund {@code park}
 * gelten alle anderen Gründe weiter.
 * Sonst darf das Gerät schlafen wie im Modus {@code onOnly}. Das Unterspannungs-Wecken (12-V-Schutz) bleibt davon
 * unberührt.
 *
 * <p>Der Wächter-Stopp mit Grund {@code window} oder {@code quietzone} zählt bewusst nicht: {@code window} hebt sich
 * zeitgesteuert auf, ein schlafendes Gerät würde das Wieder-Einschalten verpassen.
 *
 * <p><b>Schlafen in Ruhezonen</b> (0.1.43.51, {@link #SCHLAF_SCHALTER}, ab Werk aus): Steht das Auto in einer aktiven
 * Ruhezone (dort pausiert der Wächter ohnehin) und läuft die Kamera nicht, halten Wächter, Telegram, Smarthome und
 * Kopplungen nicht mehr wach. Das Auto ist dort dann nicht erreichbar. Was gerade läuft (Aufnahme, Update, Fernzugriff,
 * Camping, Tiermodus), hält weiter wach. Beim nächsten Start ist {@code accAus} falsch und die Regel gilt nicht mehr;
 * an jedem anderen Ort ändert sich nichts.
 *
 * <p>Den Laufzeit-Zustand (Wächter-Stopp, Camping, Tiermodus, Aufnahme, Kamera, Fernzugriff) kennt nur der
 * Kamera-Daemon. Er schreibt ihn alle {@link #SCHREIB_TAKT_MS} in {@link #DATEI}. Ist die Datei älter als
 * {@link #FRISCH_MS} oder fehlt sie, gilt „unbekannt“ und es bleibt wie bisher (wach).
 *
 * <p>Alter in <b>Wachzeit</b> ({@code SystemClock.uptimeMillis}, systemweit, steht im Tiefschlaf): Weckt der
 * Revival-Alarm das Gerät nach 5 min Schlaf, ist die Datei nur Sekunden Wachzeit alt und gilt weiter. Sonst wäre sie
 * nach jedem Schlaf „unbekannt“ → wach → 15 s später frisch → schlafen (Pendeln). Zusätzlich höchstens
 * {@link #WAND_MAX_MS} Wanduhr-Alter, danach einmal neu schreiben lassen.
 */
public final class StandWachBedarf {

    private StandWachBedarf() {}

    /** Option in {@code energie}: in Ruhezonen schlafen, auch wenn etwas das Auto erreichbar halten soll. */
    public static final String SCHLAF_SCHALTER = "schlafenInRuhezonen";

    /** Zustand des Kamera-Daemons für AccSentry-Daemon und App (gleicher Ordner, für alle lesbar). */
    public static final String DATEI = at.greenchili.surfmate.util.DaemonStorage.rebase(
            "/data/user_de/0/com.android.shell/surfmate/stand_wach.json");
    public static final long SCHREIB_TAKT_MS = 15_000L;
    /** Älter = unbekannt (Kamera-Daemon tot oder Gerät hat geschlafen und noch nicht neu geschrieben). */
    public static final long FRISCH_MS = 60_000L;
    /** Obergrenze Wanduhr-Alter, wenn die Wachzeit gilt (Schutz gegen Neustart mit zufällig passender Uptime). */
    public static final long WAND_MAX_MS = 24L * 60 * 60_000L;
    /** So lange nach der letzten Anfrage aus der Ferne (Web-Sitzung, Fern-Vollzugriff, Fernansicht) bleibt es wach. */
    public static final long FERN_HALTEN_MS = 10 * 60_000L;
    /** Update-/Deploy-Sperren älter als das gelten als liegen geblieben. */
    static final long UPDATE_SPERRE_MAX_MS = 2 * 60 * 60_000L;

    /** Gründe des Wächter-Stopps, nach denen die Wachhalter wegfallen (Hebel 10). */
    public static boolean stoppZaehlt(String grund) {
        return "v12".equals(grund) || "soc".equals(grund) || "park".equals(grund);
    }

    /** Eingaben der Entscheidung. */
    public static final class Lage {
        public boolean waechterAn;
        public boolean waechterGestoppt;
        public boolean telegramErreichbar;
        public boolean camping;
        public boolean tiermodus;
        public boolean aufnahme;
        public boolean update;
        public boolean fernzugriff;
        /** MQTT eingeschaltet (laut Kamera-Daemon, gleiche Bedingung wie der Start der Verbindungen). */
        public boolean mqtt;
        /** Home Assistant gekoppelt (Kopplungsliste, Art {@code homeassistant}, in den letzten 30 Tagen benutzt). */
        public boolean haGekoppelt;
        /** EV-Cockpit oder Besitzer-Handy gekoppelt (in den letzten 30 Tagen benutzt). */
        public boolean gekoppelt;
        /** Wächter-Stopp mit Grund v12 oder soc (nur gültig, wenn {@link #zustandBekannt}): Batterieschutz geht vor. */
        public boolean batterieStopp;
        /** Laufzeit-Zustand des Kamera-Daemons frisch gelesen? */
        public boolean zustandBekannt;
        /** Kamera-Pipeline läuft wirklich (nur gültig, wenn {@link #zustandBekannt}). */
        public boolean kameraLaeuft;
        /** ACC aus laut Kamera-Daemon (autoritativ). */
        public boolean accAus;
        /** Auto steht nachweislich in einer aktiven Ruhezone ({@link #ruhezoneBelegt}). */
        public boolean ruhezone;
        /** Option {@link #SCHLAF_SCHALTER}. */
        public boolean schlafOption;
    }

    /** Hebel 1 + 10: Wachhalter (Schleife, künstliche Aktivität, WakeLocks, MCU wach) behalten? */
    public static boolean wachHalten(Lage l) {
        return grund(l) != null;
    }

    /** Erster Grund fürs Wachhalten (für Logs) oder null = darf schlafen. */
    public static String grund(Lage l) {
        if (l == null) return "unbekannt";
        if (schlafOrt(l)) {
            if (l.camping && !batterieschutz(l)) return "camping";
            return l.tiermodus ? "tiermodus" : l.aufnahme ? "aufnahme" : l.update ? "update"
                    : l.fernzugriff ? "fernzugriff" : null;
        }
        if (l.waechterAn && !l.waechterGestoppt) return "waechter";
        if (batterieschutz(l)) {
            // Batterieschutz: nur, was gerade läuft oder ausdrücklich gewollt ist (und der Tiermodus, Tierschutz)
            if (l.aufnahme) return "aufnahme";
            if (l.update) return "update";
            if (l.fernzugriff) return "fernzugriff";
            if (l.tiermodus) return "tiermodus";
            return null;
        }
        if (l.telegramErreichbar) return "telegram";
        if (l.camping) return "camping";
        if (l.tiermodus) return "tiermodus";
        if (l.aufnahme) return "aufnahme";
        if (l.update) return "update";
        if (l.fernzugriff) return "fernzugriff";
        if (smarthome(l)) return "smarthome";
        if (l.gekoppelt) return "gekoppelt";
        if (l.zustandBekannt && l.kameraLaeuft) return "kamera";   // Kamera läuft (auch ohne Wächter): nicht abwürgen
        if (!l.zustandBekannt) return "unbekannt";   // wie bisher: im Zweifel wach
        return null;
    }

    /** Schlafen in Ruhezonen gilt jetzt: nur mit frischem Zustand, sicher abgestellt und ohne laufende Kamera. */
    public static boolean schlafOrt(Lage l) {
        return l != null && l.schlafOption && l.zustandBekannt && l.accAus && l.ruhezone && !l.kameraLaeuft;
    }

    /** So alt darf der GPS-Ort beim Abstellen höchstens sein, damit er als „hier in der Ruhezone“ zählt. */
    public static final long ORT_FRISCH_MS = 2 * 60_000L;

    /**
     * Steht das Auto nachweislich in der Ruhezone? Nur mit einem GPS-Ort von kurz vor oder nach dem Abstellen: Ohne
     * GPS auf der ganzen Fahrt oder nach einem Neustart gälte sonst noch der alte Ort, das Auto schliefe woanders ein
     * und der Wächter würde nie scharf. Einmal belegt gilt es bis zum nächsten Start (in der Garage gibt es kein GPS).
     *
     * @param fixAlterMs Alter des letzten echten GPS-Orts, negativ = keiner
     */
    public static boolean ruhezoneBelegt(boolean bisher, boolean accAus, boolean inRuhezone, long fixAlterMs) {
        return accAus && inRuhezone && (bisher || (fixAlterMs >= 0 && fixAlterMs <= ORT_FRISCH_MS));
    }

    /** Wächter-Stopp v12/soc bekannt: Batterieschutz geht vor. */
    public static boolean batterieschutz(Lage l) {
        return l != null && l.zustandBekannt && l.batterieStopp;
    }

    /** HA oder MQTT: im Stand erreichbar bleiben (0.1.43.45, keine Rückschritte für Smarthome-Nutzer). */
    public static boolean smarthome(Lage l) {
        return l != null && (l.haGekoppelt || (l.zustandBekannt && l.mqtt));
    }

    /** Hebel 5: ISP-Stimme (alle 5 min) nur, wenn die Kamera-Pipeline wirklich läuft. Unbekannt = wie bisher. */
    public static boolean ispWecken(Lage l) {
        return l == null || !l.zustandBekannt || l.kameraLaeuft;
    }

    /**
     * Hebel 5: MCU-/Rail-Wecken alle 8 min (inkl. SD-Rettung) nur, wenn die Kamera-Pipeline wirklich läuft. Ausnahme:
     * Telegram „erreichbar“, Fernzugriff oder Update brauchen das Netz, das an derselben Schiene hängt. Unbekannt = wie
     * bisher.
     */
    public static boolean mcuWecken(Lage l) {
        if (l == null || !l.zustandBekannt) return true;
        if (l.kameraLaeuft || l.fernzugriff || l.update || l.tiermodus) return true;
        if (batterieschutz(l)) return false;
        if (schlafOrt(l)) return l.camping;
        // Netz (an derselben Schiene) für Telegram, Smarthome, Kopplungen und Camping-Meldungen
        return l.telegramErreichbar || smarthome(l) || l.gekoppelt || l.camping;
    }

    /**
     * EV-Cockpit (Art {@code cockpit}) oder Besitzer-Handy (Art {@code handy} mit Recht {@code besitzer}) gekoppelt und
     * in den letzten 30 Tagen benutzt (gleiche Gültigkeit wie {@code Kopplungen.pruefe}).
     */
    public static boolean gekoppelt(JSONObject root, long now) {
        JSONObject k = root == null ? null : root.optJSONObject("kopplungen");
        org.json.JSONArray g = k == null ? null : k.optJSONArray("geraete");
        if (g == null) return false;
        for (int i = 0; i < g.length(); i++) {
            JSONObject e = g.optJSONObject(i);
            if (e == null) continue;
            String art = e.optString("art");
            boolean zaehlt = "cockpit".equals(art)
                    || ("handy".equals(art) && enthaelt(e.optJSONArray("rechte"),
                            at.greenchili.surfmate.auth.Kopplungen.RECHT_BESITZER));
            if (!zaehlt) continue;
            long zuletzt = e.optLong("zuletzt", e.optLong("angelegt", 0L));
            if (now - zuletzt <= at.greenchili.surfmate.auth.Kopplungen.GUELTIG_OHNE_NUTZUNG_MS) return true;
        }
        return false;
    }

    private static boolean enthaelt(org.json.JSONArray a, String w) {
        if (a == null) return false;
        for (int i = 0; i < a.length(); i++) if (w.equals(a.optString(i))) return true;
        return false;
    }

    /** Home Assistant gekoppelt: Eintrag der Art {@code homeassistant} in {@code kopplungen.geraete}, noch gültig. */
    public static boolean haGekoppelt(JSONObject root, long now) {
        JSONObject k = root == null ? null : root.optJSONObject("kopplungen");
        org.json.JSONArray g = k == null ? null : k.optJSONArray("geraete");
        if (g == null) return false;
        for (int i = 0; i < g.length(); i++) {
            JSONObject e = g.optJSONObject(i);
            if (e == null || !"homeassistant".equals(e.optString("art"))) continue;
            long zuletzt = e.optLong("zuletzt", e.optLong("angelegt", 0L));
            if (now - zuletzt <= at.greenchili.surfmate.auth.Kopplungen.GUELTIG_OHNE_NUTZUNG_MS) return true;
        }
        return false;
    }

    /** Telegram „auch abgestellt erreichbar“: gleiche Regel wie {@code UnifiedTelegramConfig.shouldStartOnAccOff}. */
    public static boolean telegramErreichbar(JSONObject telegram) {
        if (telegram == null) return false;
        if (telegram.optString("botToken", "").isEmpty()) return false;
        return at.greenchili.surfmate.telegram.config.ErreichbarStandard.an(telegram)
                || telegram.optBoolean("daemonEnabled", false);
    }

    /** Laufzeit-Zustand ({@link #DATEI}) übernehmen. */
    static void uebernehmen(Lage l, JSONObject z, long now) {
        uebernehmen(l, z, now, -1L);
    }

    /** Frische: mit {@code upNow ≥ 0} und Feld {@code up} in Wachzeit (siehe Klassenkommentar), sonst Wanduhr. */
    static void uebernehmen(Lage l, JSONObject z, long now, long upNow) {
        l.zustandBekannt = frisch(z, now, upNow);
        if (!l.zustandBekannt) return;
        l.mqtt = z.optBoolean("mqtt", false);
        String gs = z.isNull("guardStop") ? "" : z.optString("guardStop", "");
        l.waechterGestoppt = stoppZaehlt(gs);
        l.batterieStopp = "v12".equals(gs) || "soc".equals(gs);
        l.camping = z.optBoolean("camping", false);
        l.tiermodus = z.optBoolean("tiermodus", false);
        l.aufnahme = z.optBoolean("aufnahme", false);
        l.kameraLaeuft = z.optBoolean("kamera", false);
        l.accAus = z.optBoolean("accAus", false);
        l.ruhezone = z.optBoolean("ruhezone", false);
        long fernBis = z.optLong("fernBis", 0L);
        l.fernzugriff = fernBis > now;
    }

    /** Zustandszeile frisch? Rein. */
    static boolean frisch(JSONObject z, long now, long upNow) {
        long ms = z == null ? 0L : z.optLong("ms", 0L);
        if (ms <= 0L || ms > now + 5_000L) return false;
        long up = z.optLong("up", -1L);
        if (upNow >= 0L && up >= 0L) {
            // Wachzeit: Neustart (up > upNow) = unbekannt; Wanduhr nur als grobe Obergrenze
            return up <= upNow && upNow - up <= FRISCH_MS && now - ms <= WAND_MAX_MS;
        }
        return now - ms <= FRISCH_MS;
    }

    /** Lage aus Konfiguration ({@code loadConfig()}), Zustandsdatei und Update-Sperren. */
    public static Lage lage(JSONObject root, JSONObject zustand, boolean updateLaeuft, long now) {
        return lage(root, zustand, updateLaeuft, now, -1L);
    }

    public static Lage lage(JSONObject root, JSONObject zustand, boolean updateLaeuft, long now, long upNow) {
        Lage l = new Lage();
        l.haGekoppelt = haGekoppelt(root, now);
        l.gekoppelt = gekoppelt(root, now);
        JSONObject s = root == null ? null : root.optJSONObject("surveillance");
        l.waechterAn = s != null && s.optBoolean("surveillanceEnabled", false);
        l.telegramErreichbar = telegramErreichbar(root == null ? null : root.optJSONObject("telegram"));
        l.update = updateLaeuft;
        JSONObject e = root == null ? null : root.optJSONObject("energie");
        l.schlafOption = e != null && e.optBoolean(SCHLAF_SCHALTER, false);
        uebernehmen(l, zustand, now, upNow);
        return l;
    }

    /** Aktuelle Lage (Daemon oder App). Fehler beim Lesen der Konfiguration → null (= wach, wie bisher). */
    public static Lage jetzt() {
        long now = System.currentTimeMillis();
        try {
            JSONObject root = at.greenchili.surfmate.config.UnifiedConfigManager.loadConfig();
            return lage(root, leseZustand(), updateLaeuft(now), now, android.os.SystemClock.uptimeMillis());
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * 0.1.43.57 Verlust im Stand nach Verursacher: Wird das Gerät laut diesem frisch erzeugten Zustand wach gehalten?
     * Gleiche Regel wie überall, ohne die Datei erneut zu lesen. Nicht bestimmbar = ja (dann bleibt es auch wach).
     */
    public static boolean wachHalten(JSONObject zustand, long now, long upNow) {
        try {
            JSONObject root = at.greenchili.surfmate.config.UnifiedConfigManager.loadConfig();
            return wachHalten(lage(root, zustand, updateLaeuft(now), now, upNow));
        } catch (Throwable t) {
            return true;
        }
    }

    /** Kurzform für Aufrufer, die nur ja/nein brauchen. */
    public static boolean wachHaltenJetzt() {
        return wachHalten(jetzt());
    }

    static JSONObject leseZustand() {
        try {
            File f = new File(DATEI);
            if (!f.isFile() || f.length() > 4096) return null;
            return new JSONObject(new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8));
        } catch (Throwable t) {
            return null;
        }
    }

    /** Update/Deploy läuft: {@code .deploy.lock} oder {@code surfmate_update_in_progress}, jeweils nicht liegen geblieben. */
    static boolean updateLaeuft(long now) {
        return frischeDatei(new File(at.greenchili.surfmate.util.DaemonStorage.rebase(
                        "/data/user_de/0/com.android.shell/surfmate/.deploy.lock")), now)
                || frischeDatei(new File(at.greenchili.surfmate.util.DaemonStorage.rebase(
                        "/data/user_de/0/com.android.shell/surfmate/surfmate_update_in_progress")), now);
    }

    static boolean frischeDatei(File f, long now) {
        try {
            if (!f.exists()) return false;
            long m = f.lastModified();
            return m > 0L && now - m <= UPDATE_SPERRE_MAX_MS;
        } catch (Throwable t) {
            return false;
        }
    }

    // ------------------------------------------------------------------ Kamera-Daemon: Zustand schreiben

    /** Letzte Anfrage aus der Ferne (nur im Prozess des Web-Servers gesetzt). */
    private static volatile long letzterFernzugriffMs;

    /** Vom Web-Server: eine Anfrage aus der Ferne (Web-Sitzung, Fern-Vollzugriff, Tunnel), keine Kopplung. */
    public static void fernzugriff(long now) {
        letzterFernzugriffMs = now;
    }

    /** Zeile für {@link #DATEI}. {@code guardStop} = Grund oder null. */
    public static JSONObject zustand(long now, boolean kamera, boolean aufnahme, String guardStop, boolean camping,
                                     boolean tiermodus, boolean fernansicht, boolean accAus) {
        return zustand(now, -1L, kamera, aufnahme, guardStop, camping, tiermodus, fernansicht, accAus, false);
    }

    /** Mit Wachzeit {@code up} ({@code SystemClock.uptimeMillis}, &lt; 0 = weglassen) und MQTT-Schalter. */
    public static JSONObject zustand(long now, long up, boolean kamera, boolean aufnahme, String guardStop,
                                     boolean camping, boolean tiermodus, boolean fernansicht, boolean accAus,
                                     boolean mqtt) {
        return zustand(now, up, kamera, aufnahme, guardStop, camping, tiermodus, fernansicht, accAus, mqtt, false);
    }

    /** Dazu: Auto steht in einer aktiven Ruhezone. */
    public static JSONObject zustand(long now, long up, boolean kamera, boolean aufnahme, String guardStop,
                                     boolean camping, boolean tiermodus, boolean fernansicht, boolean accAus,
                                     boolean mqtt, boolean ruhezone) {
        JSONObject o = new JSONObject();
        try {
            o.put("ms", now);
            if (up >= 0L) o.put("up", up);
            o.put("mqtt", mqtt);
            o.put("kamera", kamera);
            o.put("aufnahme", aufnahme);
            o.put("guardStop", guardStop == null ? JSONObject.NULL : guardStop);
            o.put("camping", camping);
            o.put("tiermodus", tiermodus);
            long fern = letzterFernzugriffMs;
            o.put("fernBis", fernansicht ? now + FERN_HALTEN_MS : fern > 0L ? fern + FERN_HALTEN_MS : 0L);
            o.put("accAus", accAus);
            o.put("ruhezone", ruhezone);
        } catch (Exception ignored) {
        }
        return o;
    }

    /** Atomar schreiben (tmp + rename), für alle lesbar (die App läuft unter einer anderen UID). */
    public static void schreibe(JSONObject z) {
        try {
            byte[] b = z.toString().getBytes(StandardCharsets.UTF_8);
            File dest = new File(DATEI);
            File tmp = new File(DATEI + ".tmp");
            Files.write(tmp.toPath(), b);
            if (!tmp.renameTo(dest)) {
                Files.write(dest.toPath(), b);
                tmp.delete();
            }
            dest.setReadable(true, false);
        } catch (Throwable ignored) {
            // Fehlt die Datei, gilt „unbekannt“ = wach wie bisher
        }
    }
}
