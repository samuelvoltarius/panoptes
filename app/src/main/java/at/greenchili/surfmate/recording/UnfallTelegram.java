package at.greenchili.surfmate.recording;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * 0.1.43.28 (03.12.2026): Unfall-Clips sofort an Telegram.
 *
 * <p>„Wenn ich nicht mehr an die Einheit im Auto komme oder sie kaputt ist, nützt der Clip sonst nichts.“
 * Ein Ereignis-Clip (Vollbremsung, Stoß, Schleudern, Überschlag; {@link EreignisMonitor}) geht deshalb
 * an den Telegram-Chat des Besitzers:
 * <ol>
 *   <li>sofort beim Erkennen eine kurze Textmeldung mit Zeit und Ort, „Video folgt“;</li>
 *   <li>nach dem Sichern das Video. Ist es größer als die Telegram-Grenze, zuerst das Stück um den Auslöser,
 *       dann der Rest in Teilen, jedes unter der Grenze.</li>
 * </ol>
 * Beides über die Critical-Lane und mit Spool: ohne Netz wird es später nachgeholt (bis {@link #NACHHOLEN_MS}).
 *
 * <p>Schalter {@code recording.unfallTelegram}, Standard AN (auch bei Lesefehler: lieber senden als verlieren).
 * Ziel ist nur der eigene, gekoppelte Telegram-Chat; alle anderen Wege (Brücke, Cockpit, KI-Paket,
 * Auto-Upload, gewöhnliches {@code sendVideo}) bleiben für Ereignis-Clips gesperrt.
 *
 * <p>Die Teile hier sind rein (ohne Android) und im Test geprüft.
 */
public final class UnfallTelegram {

    public static final String ABSCHNITT = EreignisClip.ABSCHNITT;
    public static final String SCHALTER = "unfallTelegram";
    /** Standard ohne bewusste Wahl. */
    public static final boolean STANDARD = true;

    /** Telegram-Bot-API: Datei-Upload höchstens 50 MB. */
    public static final long TELEGRAM_GRENZE_BYTES = 50L * 1000L * 1000L;
    /**
     * Zielgröße je Teil. Reserve gegen die Grenze: der Schnitt beginnt am vorigen Schlüsselbild
     * (bis ~2 s früher) und die Bitrate schwankt.
     */
    public static final long ZIEL_BYTES = 40L * 1000L * 1000L;
    /** Kürzer schneiden wir nicht (Sekunden-Bruchstücke nützen niemandem). */
    public static final long MIN_TEIL_US = 3_000_000L;
    /** Höchstens so viele Teile je Clip. */
    public static final int MAX_TEILE = 8;
    /** So lange holt der Spool Unfall-Meldungen und -Videos nach (der Clip selbst bleibt 30 Tage). */
    public static final long NACHHOLEN_MS = 7L * 24L * 60L * 60L * 1000L;
    /** Höchstens so viele Nachhol-Versuche (jeder Wiederanlauf des Netzes ist einer). */
    public static final int MAX_VERSUCHE = 500;

    /** IPC-Befehle an den Telegram-Dienst. */
    public static final String CMD_TEXT = "sendUnfallText";
    public static final String CMD_VIDEO = "sendUnfallVideo";
    /** Unterordner (versteckt) im Ereignis-Ordner für geschnittene Teile; nach dem Senden gelöscht. */
    public static final String TEIL_ORDNER = ".telegram";

    private UnfallTelegram() {}

    // ---------------------------------------------------------------- Schalter

    /** Wirksamer Schalter; {@code root} null oder Wert kein Boolean = Standard (AN). */
    public static boolean an(JSONObject root) {
        JSONObject r = root == null ? null : root.optJSONObject(ABSCHNITT);
        if (r != null && r.has(SCHALTER) && !r.isNull(SCHALTER)) {
            Object v = r.opt(SCHALTER);
            if (v instanceof Boolean) return (Boolean) v;
        }
        return STANDARD;
    }

    /** Laufzeit: Schalter jetzt aus der Config; Lesefehler = AN. */
    public static boolean an() {
        try {
            return an(at.greenchili.surfmate.config.UnifiedConfigManager.forceReload());
        } catch (Throwable t) {
            return STANDARD;
        }
    }

    /** Unfall-Befehl (Text oder Video)? Für Spool-Alter, Verdrängung und Nachholen. */
    public static boolean istUnfallBefehl(JSONObject cmd) {
        if (cmd == null) return false;
        String c = cmd.optString("cmd", "");
        return CMD_TEXT.equals(c) || CMD_VIDEO.equals(c);
    }

    // ---------------------------------------------------------------- Texte

    /** Art des Auslösers (Name aus {@link EreignisErkenner.Grund}) → Text-Schlüssel. */
    static String artSchluessel(String grund) {
        if (grund == null) return "bremsen";
        switch (grund) {
            case "STOSS": return "stoss";
            case "SCHLEUDERN": return "schleudern";
            case "UEBERSCHLAG": return "ueberschlag";
            default: return "bremsen";
        }
    }

    static String artText(String grund) {
        String k = artSchluessel(grund);
        String rueck;
        switch (k) {
            case "stoss": rueck = "Impact"; break;
            case "schleudern": rueck = "Skid"; break;
            case "ueberschlag": rueck = "Rollover"; break;
            default: rueck = "Hard braking"; break;
        }
        return at.greenchili.surfmate.server.Messages.text("telegram.unfall.art." + k, rueck);
    }

    static String zeitText(long ms) {
        return new SimpleDateFormat("dd.MM.yyyy HH:mm:ss", Locale.ROOT).format(new Date(ms));
    }

    /** Kartenlink (ohne Fix leer). Punkt als Dezimaltrenner, 5 Stellen (~1 m). */
    static String ortLink(double lat, double lng) {
        if (Double.isNaN(lat) || Double.isNaN(lng)) return "";
        return String.format(Locale.ROOT, "https://maps.google.com/?q=%.5f,%.5f", lat, lng);
    }

    /**
     * Vorab-Meldung beim Erkennen: Art, Zeit, Ort (Kartenlink oder „unbekannt“), Tempo, „Video folgt“.
     * Datum steht mit dabei, weil die Meldung auch Stunden später nachgeholt werden kann.
     */
    public static String vorabText(String grund, long ereignisMs, double lat, double lng, double kmh) {
        return vorabText(grund, ereignisMs, lat, lng, kmh, true);
    }

    /** {@code videoFolgt} false: „Nur Wächter“ ist an, es gibt kein Video. */
    public static String vorabText(String grund, long ereignisMs, double lat, double lng, double kmh,
                                   boolean videoFolgt) {
        String ort = ortLink(lat, lng);
        if (ort.isEmpty()) {
            ort = at.greenchili.surfmate.server.Messages.text("telegram.unfall.ort_unbekannt", "unknown (no GPS fix)");
        }
        String tempo = Double.isNaN(kmh) || kmh < 0 ? "–" : String.format(Locale.ROOT, "%.0f", kmh);
        if (!videoFolgt) {
            return at.greenchili.surfmate.server.Messages.text("telegram.unfall.vorab_ohne_video",
                    "🚨 Panoptes: {0} at {1}\nLocation: {2}\nSpeed: {3} km/h\nNo video, because “Guardian only” is on.",
                    artText(grund), zeitText(ereignisMs), ort, tempo);
        }
        return at.greenchili.surfmate.server.Messages.text("telegram.unfall.vorab",
                "🚨 Panoptes: {0} at {1}\nLocation: {2}\nSpeed: {3} km/h\nThe video follows.",
                artText(grund), zeitText(ereignisMs), ort, tempo);
    }

    /** Bildunterschrift eines Teils: „Teil 1/3 (um den Auslöser)“ bzw. ohne Teil bei einem einzigen Video. */
    public static String videoText(String grund, long ereignisMs, Stueck s, int teile) {
        String kopf = at.greenchili.surfmate.server.Messages.text("telegram.unfall.video",
                "🎥 Panoptes: {0} at {1}", artText(grund), zeitText(ereignisMs));
        if (teile <= 1) return kopf;
        String teil = at.greenchili.surfmate.server.Messages.text(
                s.kern ? "telegram.unfall.teil_kern" : "telegram.unfall.teil",
                s.kern ? "Part {0}/{1} (around the trigger, {2}–{3} s)" : "Part {0}/{1} ({2}–{3} s)",
                String.valueOf(s.nummer), String.valueOf(teile),
                String.valueOf(s.startUs / 1_000_000L), String.valueOf((s.endeUs + 999_999L) / 1_000_000L));
        return kopf + "\n" + teil;
    }

    // ---------------------------------------------------------------- Teile planen

    /** Ein zu sendendes Stück des Clips, Zeiten relativ zum Clip-Anfang. */
    public static final class Stueck {
        public final int nummer;
        public final long startUs;
        public final long endeUs;
        /** Das Stück um den Auslöser (geht zuerst). */
        public final boolean kern;
        /** Ganzer Clip, kein Schnitt nötig. */
        public final boolean ganz;

        Stueck(int nummer, long startUs, long endeUs, boolean kern, boolean ganz) {
            this.nummer = nummer;
            this.startUs = startUs;
            this.endeUs = endeUs;
            this.kern = kern;
            this.ganz = ganz;
        }

        public long dauerUs() {
            return endeUs - startUs;
        }

        @Override
        public String toString() {
            return nummer + ":" + startUs + "-" + endeUs + (kern ? "K" : "") + (ganz ? "G" : "");
        }
    }

    /**
     * Sendefolge für einen Clip.
     *
     * <ul>
     *   <li>Passt der Clip ({@code groesse ≤ zielBytes}) oder ist Dauer/Größe unbekannt: ein Stück, ganz.</li>
     *   <li>Sonst: Spanne je Teil aus der mittleren Bitrate ({@code dauer · ziel / groesse}). Zuerst das Stück um
     *       den Auslöser (mittig, am Clip-Rand eingerückt), danach der Rest in zeitlicher Reihenfolge
     *       (davor, dann danach), jedes Stück höchstens eine Spanne lang.</li>
     *   <li>Reste unter {@link #MIN_TEIL_US} werden dem Nachbarstück zugeschlagen, solange es dadurch nicht über
     *       das 1,15-Fache der Spanne wächst; sonst bleiben sie eigenes Stück. Höchstens {@link #MAX_TEILE}.</li>
     * </ul>
     */
    public static List<Stueck> plane(long dauerUs, long ausloeserUs, long groesseBytes, long zielBytes) {
        List<Stueck> out = new ArrayList<>();
        if (dauerUs <= 0 || groesseBytes <= 0 || zielBytes <= 0 || groesseBytes <= zielBytes) {
            out.add(new Stueck(1, 0, Math.max(0, dauerUs), true, true));
            return out;
        }
        long spanne = (long) ((double) dauerUs * zielBytes / groesseBytes);
        spanne = Math.max(MIN_TEIL_US, Math.min(spanne, dauerUs));
        long a = Math.max(0, Math.min(ausloeserUs, dauerUs));
        long kernStart = a - spanne / 2;
        kernStart = Math.max(0, Math.min(kernStart, dauerUs - spanne));
        long kernEnde = kernStart + spanne;

        List<long[]> davor = zerlege(0, kernStart, spanne);
        List<long[]> danach = zerlege(kernEnde, dauerUs, spanne);

        // Kleine Ränder an den Kern hängen, wenn er dadurch nicht zu groß wird.
        long grenze = spanne + spanne * 15 / 100;
        if (davor.size() == 1 && davor.get(0)[1] - davor.get(0)[0] < MIN_TEIL_US
                && kernEnde - davor.get(0)[0] <= grenze) {
            kernStart = davor.get(0)[0];
            davor.clear();
        }
        if (danach.size() == 1 && danach.get(0)[1] - danach.get(0)[0] < MIN_TEIL_US
                && danach.get(0)[1] - kernStart <= grenze) {
            kernEnde = danach.get(0)[1];
            danach.clear();
        }

        int n = 1;
        out.add(new Stueck(n++, kernStart, kernEnde, true, false));
        for (long[] t : davor) {
            if (out.size() >= MAX_TEILE) break;
            out.add(new Stueck(n++, t[0], t[1], false, false));
        }
        for (long[] t : danach) {
            if (out.size() >= MAX_TEILE) break;
            out.add(new Stueck(n++, t[0], t[1], false, false));
        }
        return out;
    }

    /** [von, bis) in Stücke höchstens {@code spanne}; ein Rest unter MIN_TEIL_US wird dem Vorgänger zugeschlagen. */
    static List<long[]> zerlege(long von, long bis, long spanne) {
        List<long[]> l = new ArrayList<>();
        if (bis - von <= 0) return l;
        long s = von;
        while (s < bis) {
            long e = Math.min(bis, s + spanne);
            l.add(new long[] {s, e});
            s = e;
        }
        if (l.size() >= 2) {
            long[] letzter = l.get(l.size() - 1);
            if (letzter[1] - letzter[0] < MIN_TEIL_US) {
                l.remove(l.size() - 1);
                l.get(l.size() - 1)[1] = letzter[1];
            }
        }
        return l;
    }

    /**
     * Wo im Clip liegt der Auslöser? Der Clip endet {@code nachherS} Sekunden nach dem Auslöser (oder früher, wenn
     * der Nachlauf vor dem Abbau abgekürzt wurde); daher vom Ende her rechnen und auf den Clip begrenzen.
     */
    public static long ausloeserImClipUs(long dauerUs, int nachherS) {
        if (dauerUs <= 0) return 0;
        long a = dauerUs - Math.max(0, nachherS) * 1_000_000L;
        return Math.max(0, Math.min(a, dauerUs));
    }

    // ---------------------------------------------------------------- IPC-Befehle

    /** Befehl für die Vorab-Meldung. */
    public static JSONObject textBefehl(String text, long ereignisMs) throws Exception {
        JSONObject cmd = new JSONObject();
        cmd.put("cmd", CMD_TEXT);
        cmd.put("text", text);
        cmd.put("ereignisMs", ereignisMs);
        return cmd;
    }

    /**
     * Befehl für alle Teile eines Clips, in Sendefolge. Der Dienst sendet sie nacheinander; was ohne Netz nicht
     * ankommt, puffert er (nur die restlichen Teile) und holt es nach.
     *
     * @param teile je {@code {pfad, bildunterschrift, temp}}; {@code temp} = nach dem Senden löschen
     */
    public static JSONObject videoBefehl(List<String[]> teile, long ereignisMs) throws Exception {
        JSONObject cmd = new JSONObject();
        cmd.put("cmd", CMD_VIDEO);
        cmd.put("ereignisMs", ereignisMs);
        JSONArray a = new JSONArray();
        for (String[] t : teile) {
            JSONObject o = new JSONObject();
            o.put("path", t[0]);
            o.put("caption", t[1] == null ? "" : t[1]);
            o.put("temp", "1".equals(t[2]));
            a.put(o);
        }
        cmd.put("teile", a);
        return cmd;
    }

    /**
     * Nur Pfade im Ereignis-Ordner sind erlaubt (Schutz: ein gepufferter oder gefälschter Befehl darf keine
     * beliebige Datei aus dem Auto an Telegram schicken).
     */
    public static boolean erlaubterPfad(String pfad) {
        if (pfad == null || pfad.isEmpty()) return false;
        String p = pfad.replace('\\', '/');
        if (p.contains("/../") || p.endsWith("/..") || !p.endsWith(".mp4")) return false;
        return p.contains("/" + EreignisClip.UNTERORDNER + "/");
    }

    /** Darf ein Unfall-Befehl (noch) nachgeholt werden? Alter ab dem Ereignis, nicht ab dem Puffern. */
    public static boolean nochNachholen(JSONObject cmd, long jetzt) {
        if (cmd == null) return false;
        if (cmd.optInt("versuch", 0) >= MAX_VERSUCHE) return false;
        long e = cmd.optLong("ereignisMs", 0L);
        if (e <= 0) return true;
        long alter = jetzt - e;
        return alter <= NACHHOLEN_MS;   // negativ (Uhr zurückgestellt) = nachholen
    }
}
