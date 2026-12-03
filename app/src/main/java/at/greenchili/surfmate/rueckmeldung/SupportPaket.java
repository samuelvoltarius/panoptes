package at.greenchili.surfmate.rueckmeldung;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.text.ParsePosition;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TimeZone;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Support-Paket (0.1.43.28, 03.12.2026): Der Fahrer stellt im Stand ein Paket für eine Fehlermeldung zusammen,
 * sieht jeden Teil und gibt es bewusst frei. Es bleibt im Auto (ZIP zum Herunterladen) oder geht auf ausdrücklichen
 * Wunsch an den eigenen Telegram-Bot. Nie ein automatischer Upload an einen Server.
 *
 * <p>Rein (ohne Android): Bereinigung, Zeitfenster, Teile, Übersicht, ZIP mit Größengrenze. Die Bereinigung nimmt
 * dieselben Schritte wie „Fehler melden“ und „Frag Panoptes“ ({@code LogUploader}, {@code GenAiContext},
 * {@link FehlerMelden#nachschwaerzen}) und ergänzt Telefonnummern, IPv6 und MAC-Adressen.
 */
public final class SupportPaket {

    private SupportPaket() {}

    public static final String SOFTWARE = "software", BESCHREIBUNG = "beschreibung", PROTOKOLL = "protokoll",
            BILDSCHIRM = "bildschirm";
    /** Reihenfolge der Teile in Vorschau, Übersicht und ZIP. */
    public static final List<String> TEILE = Collections.unmodifiableList(
            Arrays.asList(SOFTWARE, BESCHREIBUNG, PROTOKOLL, BILDSCHIRM));
    /**
     * Sensible Teile sind nie vorausgewählt: Bildschirmfoto (kann fremde Apps, Karte, Namen zeigen) und Protokoll
     * (bereinigt, aber personenbezogen). Software und Beschreibung sind vorausgewählt, abwählbar.
     */
    public static final Set<String> SENSIBEL = Collections.unmodifiableSet(
            new LinkedHashSet<>(Arrays.asList(PROTOKOLL, BILDSCHIRM)));

    public static final int TEXT_MAX = 1000;
    public static final int PROTOKOLL_MAX = 256 * 1024;
    public static final int BILD_MAX = 3 * 1024 * 1024;
    public static final int ZIP_MAX = 4 * 1024 * 1024;
    public static final int ZEILE_MAX = 600;
    /** So viele Zeilen je Quelle höchstens. */
    public static final int ZEILEN_JE_QUELLE = 400;
    /** Zeitfenster um den gewählten Zeitpunkt. */
    public static final long VOR_MS = 10 * 60_000L, NACH_MS = 5 * 60_000L;
    /** Gewählter Zeitpunkt darf höchstens so weit zurückliegen (die Logs reichen nicht weiter). */
    public static final long ZEIT_MAX_ALTER_MS = 7L * 24 * 3600_000L;
    /** So viele fertige Pakete höchstens im Auto; danach erst einzeln löschen (nie still). */
    public static final int PAKETE_MAX = 10;

    public static final Pattern NAME = Pattern.compile("panoptes-support-\\d{8}-\\d{6}\\.zip");

    // ------------------------------------------------------------------ Bereinigung

    /** Erkennt Bereinigungs-Stempel, damit Tests und Übersicht sie zählen können. */
    static final Pattern STEMPEL = Pattern.compile("\\[(?:REDACTED[A-Z_]*|GESCHWAERZT)\\]");

    private static final Pattern TELEFON_INTL = Pattern.compile("(?<![\\w.+])(?:\\+|00)[1-9]\\d{0,2}[ \\-/]?(?:\\(0\\))?\\d{1,4}(?:[ \\-/]?\\d{2,8}){1,4}(?![\\w.])");
    private static final Pattern TELEFON_NATIONAL = Pattern.compile("(?<![\\w.:+\\-])0[1-9]\\d{1,4}[ /\\-]\\d{3,10}(?:[ \\-]\\d{2,6})?(?![\\w.:])");
    private static final Pattern IPV6 = Pattern.compile(
            "(?i)(?<![0-9a-f:])(?:(?:[0-9a-f]{1,4}:){4,7}[0-9a-f]{1,4}|(?:[0-9a-f]{1,4}:){1,6}:(?:[0-9a-f]{1,4}(?::[0-9a-f]{1,4}){0,5})?)(?![0-9a-f:])");
    private static final Pattern MAC = Pattern.compile("(?i)\\b[0-9a-f]{2}(?:[:-][0-9a-f]{2}){5}\\b");
    private static final Pattern TAILNET = Pattern.compile("(?i)\\b(?:tailnet|magicdns|hostname|peer|node)\\s*[=:]\\s*[\"']?[a-z0-9][a-z0-9.-]{1,62}");
    private static final Pattern IPV4 = Pattern.compile("\\b(?:\\d{1,3}\\.){3}\\d{1,3}(?::\\d{1,5})?\\b");
    private static final Pattern BEARER = Pattern.compile("(?i)\\b(bearer|basic)\\s+[A-Za-z0-9._~+/=-]{8,}");
    private static final Pattern SCHLUESSEL = Pattern.compile(
            "(?i)(-----BEGIN [A-Z ]*PRIVATE KEY-----|\\bssh-(?:rsa|ed25519)\\s+[A-Za-z0-9+/=]{20,}|eyJ[A-Za-z0-9_-]{8,}\\.[A-Za-z0-9_-]{8,}(?:\\.[A-Za-z0-9_-]+)?|(?:tskey|sk|pk|ghp|gho|xox[abp])[-_][A-Za-z0-9_-]{12,})");
    private static final Pattern WERT_SCHLUESSEL = Pattern.compile(
            "(?i)((?:pin|code|vin|fin|key|schluessel|passwort|kennwort|pass|session|sitzung|jwt|cookie|signatur|signature)[\"']?\\s*[=:]\\s*[\"']?)[^\\s\"',;}]{4,}");
    private static final Pattern VIN = Pattern.compile("\\b[A-HJ-NPR-Z0-9]{17}\\b");

    /** Schritte aus anderen Paketen (im Daemon gesetzt; im Test die echten, da alles rein ist). */
    public interface Schritt { String an(String zeile); }

    static volatile Schritt vorher = zeile -> zeile;

    /** Im Daemon: die vorhandene Bereinigung aus LogUploader und GenAiContext vorschalten. */
    public static void setzeVorhandeneBereinigung(Schritt s) {
        vorher = s == null ? (zeile -> zeile) : s;
    }

    /**
     * Eine Zeile bereinigen: vorhandene Schritte (Tokens, Schlüssel, URLs, E-Mails, IPv4, FIN, Pfade, Koordinaten,
     * Chat-IDs, Tailnet-Namen) und dazu Telefonnummern, IPv6, MAC, Bearer, private Schlüssel, JWT. Lieber zu viel als
     * zu wenig. Nie null.
     */
    public static String bereinigen(String zeile) {
        return bereinigen(zeile, ZEILE_MAX);
    }

    /**
     * Versionsnummern mit führender 0 (0.1.43.28) sehen aus wie IPv4, sind aber nie eine Adresse (0.x ist nicht
     * routbar). Sie werden vor der Bereinigung geschützt und danach wieder eingesetzt.
     */
    private static final Pattern VERSION_0 = Pattern.compile("(?<![\\d.])0\\.\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}(?![\\d.:])");
    private static final char MARKE = '\u0001';
    private static final Pattern PLATZHALTER = Pattern.compile(MARKE + "(\\d{1,3})" + MARKE);

    static String bereinigen(String zeile, int max) {
        if (zeile == null) return "";
        List<String> versionen = new ArrayList<>();
        Matcher vm = VERSION_0.matcher(zeile.replace(MARKE, ' '));
        StringBuffer geschuetzt = new StringBuffer();
        while (vm.find()) {
            versionen.add(vm.group());
            vm.appendReplacement(geschuetzt, MARKE + String.valueOf(versionen.size() - 1) + MARKE);
        }
        vm.appendTail(geschuetzt);
        String v = geschuetzt.toString();
        try {
            v = vorher.an(v);
        } catch (Throwable t) {
            v = geschuetzt.toString();
        }
        if (v == null) v = "";
        v = FehlerMelden.nachschwaerzen(v);
        v = SCHLUESSEL.matcher(v).replaceAll("[REDACTED_KEY]");
        v = BEARER.matcher(v).replaceAll("$1 [REDACTED]");
        v = WERT_SCHLUESSEL.matcher(v).replaceAll("$1[REDACTED]");
        v = VIN.matcher(v).replaceAll("[REDACTED_VIN]");
        v = TAILNET.matcher(v).replaceAll("[GESCHWAERZT]");
        v = MAC.matcher(v).replaceAll("[REDACTED_MAC]");
        v = IPV6.matcher(v).replaceAll("[REDACTED_IP]");
        v = IPV4.matcher(v).replaceAll("[REDACTED_IP]");
        v = TELEFON_INTL.matcher(v).replaceAll("[REDACTED_TEL]");
        v = TELEFON_NATIONAL.matcher(v).replaceAll("[REDACTED_TEL]");
        if (!versionen.isEmpty()) {
            Matcher pm = PLATZHALTER.matcher(v);
            StringBuffer zurueck = new StringBuffer();
            while (pm.find()) {
                int i = Integer.parseInt(pm.group(1));
                pm.appendReplacement(zurueck, Matcher.quoteReplacement(i < versionen.size() ? versionen.get(i) : ""));
            }
            pm.appendTail(zurueck);
            v = zurueck.toString();
        }
        v = v.replace(String.valueOf(MARKE), "");
        int cp = v.codePointCount(0, v.length());
        if (cp > max) v = v.substring(0, v.offsetByCodePoints(0, max)) + " …";
        return v;
    }

    private static final int STUECK = 600;

    /** Freitext des Fahrers: gleiche Bereinigung, höchstens {@link #TEXT_MAX} Zeichen. Null bei leer. */
    public static String beschreibung(String text) {
        if (text == null) return null;
        String t = text.replace("\r", "").trim();
        if (t.isEmpty()) return null;
        if (t.codePointCount(0, t.length()) > TEXT_MAX) t = t.substring(0, t.offsetByCodePoints(0, TEXT_MAX));
        StringBuilder sb = new StringBuilder();
        for (String z : t.split("\n", -1)) {
            // Die vorhandene Schwärzung kürzt eine Zeile auf 800 Zeichen: lange Zeilen an Leerzeichen teilen
            while (z.length() > STUECK) {
                int cut = z.lastIndexOf(' ', STUECK);
                if (cut < STUECK / 2) cut = STUECK;
                sb.append(bereinigen(z.substring(0, cut), TEXT_MAX));
                z = z.substring(cut);
            }
            sb.append(bereinigen(z, TEXT_MAX)).append('\n');
        }
        String b = sb.toString().trim();
        // Ersetzungen können länger sein als das Original: höchstens TEXT_MAX Zeichen
        return b.codePointCount(0, b.length()) > TEXT_MAX ? b.substring(0, b.offsetByCodePoints(0, TEXT_MAX)) : b;
    }

    // ------------------------------------------------------------------ Zeitfenster

    /**
     * Zeitstempel am Zeilenanfang oder nach einem kurzen Präfix ohne Ziffern: DaemonLogger schreibt
     * {@code CameraDaemon: [2026-12-03 20:46:13.575] …}, LauncherEreignisse {@code 2026-12-03 20:46:13 …}.
     */
    private static final Pattern ZEIT_VOLL = Pattern.compile(
            "^\\s*(?:[A-Za-z0-9_.$-]{1,40}:\\s*)?\\[?(\\d{4}-\\d{2}-\\d{2})[ T](\\d{2}:\\d{2}:\\d{2})");
    private static final Pattern ZEIT_LOGCAT = Pattern.compile("^\\s*(\\d{2}-\\d{2}) (\\d{2}:\\d{2}:\\d{2})");

    /** Zeitstempel am Zeilenanfang (Daemon-Log, Launcher-Ereignisse, logcat -v year / -v time), sonst -1. */
    static long zeitstempel(String zeile, TimeZone tz, int jahr) {
        if (zeile == null) return -1;
        String datum = null, uhr = null;
        Matcher m = ZEIT_VOLL.matcher(zeile);
        if (m.find()) {
            datum = m.group(1);
            uhr = m.group(2);
        } else {
            Matcher l = ZEIT_LOGCAT.matcher(zeile);
            if (l.find()) {
                datum = jahr + "-" + l.group(1);
                uhr = l.group(2);
            }
        }
        if (datum == null) return -1;
        SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT);
        f.setTimeZone(tz);
        f.setLenient(false);
        Date d = f.parse(datum + " " + uhr, new ParsePosition(0));
        return d == null ? -1 : d.getTime();
    }

    /**
     * Zeilen im Fenster [zeit − vor, zeit + nach], bereinigt. Zeilen ohne Zeitstempel (Stacktrace) folgen der Zeile
     * davor. Höchstens {@code max} Zeilen (die nächsten zum Zeitpunkt bleiben: vorne wird gekürzt).
     */
    public static List<String> fenster(String roh, long zeitMs, long vorMs, long nachMs, int max, TimeZone tz) {
        List<String> out = new ArrayList<>();
        if (roh == null || roh.isEmpty() || max <= 0) return out;
        java.util.Calendar c = java.util.Calendar.getInstance(tz, Locale.ROOT);
        c.setTimeInMillis(zeitMs);
        int jahr = c.get(java.util.Calendar.YEAR);
        boolean drin = false;
        for (String z : roh.split("\\r?\\n")) {
            if (z.trim().isEmpty()) continue;
            long t = zeitstempel(z, tz, jahr);
            if (t >= 0) drin = t >= zeitMs - vorMs && t <= zeitMs + nachMs;
            if (drin) out.add(bereinigen(z));
        }
        if (out.size() > max) out = new ArrayList<>(out.subList(out.size() - max, out.size()));
        return out;
    }

    /** Ist der gewählte Fehlerzeitpunkt plausibel (nicht in der Zukunft, nicht älter als 7 Tage)? */
    public static boolean zeitOk(long zeitMs, long jetztMs) {
        return zeitMs > 0 && zeitMs <= jetztMs + 60_000L && jetztMs - zeitMs <= ZEIT_MAX_ALTER_MS;
    }

    // ------------------------------------------------------------------ logcat

    private static final Pattern LOGCAT_PID = Pattern.compile(
            "^\\s*(?:\\d{4}-)?\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2}\\.\\d{3}\\s+(?:\\S+\\s+)?(\\d+)\\s+\\d+\\s+[VDIWEF]\\s");
    private static final String[] LOGCAT_RELEVANT = {
            "AndroidRuntime", "FATAL EXCEPTION", " ANR in ", "am_anr", "am_crash", "lowmemorykiller", "libc    :",
            "DEBUG   :", "at.greenchili.surfmate", "surfmate", "Panoptes", "app_process"};

    /** PID einer logcat-Zeile (Format {@code -v year} oder {@code -v threadtime}), sonst -1. */
    static int logcatPid(String zeile) {
        Matcher m = LOGCAT_PID.matcher(zeile == null ? "" : zeile);
        if (!m.find()) return -1;
        try {
            return Integer.parseInt(m.group(1));
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /**
     * Teilt eine logcat-Ausgabe in App-Log (Zeilen der App-PID) und „relevante“ Zeilen anderer Prozesse (Abstürze,
     * ANR, Speicherkiller, Zeilen, die Panoptes nennen). Ungefiltert, gleich danach durch {@link #fenster}.
     */
    public static String[] logcatTeilen(String roh, Set<Integer> appPids) {
        StringBuilder app = new StringBuilder(), rel = new StringBuilder();
        if (roh != null) {
            for (String z : roh.split("\\r?\\n")) {
                int pid = logcatPid(z);
                if (pid > 0 && appPids != null && appPids.contains(pid)) {
                    app.append(z).append('\n');
                    continue;
                }
                for (String r : LOGCAT_RELEVANT) {
                    if (z.contains(r)) {
                        rel.append(z).append('\n');
                        break;
                    }
                }
            }
        }
        return new String[]{app.toString(), rel.toString()};
    }

    // ------------------------------------------------------------------ Software

    /**
     * Softwarestand: nur Versionen und Modell, nie FIN/Kennung. Werte werden auf ein harmloses Zeichenset gekürzt.
     */
    public static JSONObject software(String panoptes, String launcher, Integer dilink, String firmware, String modell,
                                      String android, String geraet) {
        JSONObject s = new JSONObject();
        try {
            s.put("panoptes", kurz(panoptes));
            s.put("launcher", kurz(launcher));
            s.put("dilink", dilink == null ? JSONObject.NULL : dilink);
            s.put("firmware", kurz(firmware));
            s.put("modell", kurz(modell));
            s.put("android", kurz(android));
            s.put("geraet", kurz(geraet));
        } catch (org.json.JSONException ignored) { }
        return s;
    }

    private static final Pattern HARMLOS = Pattern.compile("[^A-Za-z0-9 ._()+/-]");

    static Object kurz(String v) {
        if (v == null || v.trim().isEmpty()) return JSONObject.NULL;
        // eigene Werte (Versionen, Modell): nur FIN und Fremdzeichen weg, keine IP-Regel (0.1.43.28 ist keine Adresse)
        String t = HARMLOS.matcher(VIN.matcher(v.trim()).replaceAll("")).replaceAll("").trim();
        if (t.length() > 60) t = t.substring(0, 60);
        return t.isEmpty() ? JSONObject.NULL : t;
    }

    // ------------------------------------------------------------------ Entwurf und Paket

    /** Ein Entwurf: alles, was die Vorschau zeigt. Erst {@link #zip} macht daraus das Paket (nur gewählte Teile). */
    public static final class Entwurf {
        public final String id;
        public final long erstellt;
        public final long zeitMs;
        public final String beschreibung;
        public final JSONObject software;
        /** Quelle → bereinigte Zeilen (in Anzeigereihenfolge). */
        public final java.util.LinkedHashMap<String, List<String>> protokoll;
        public volatile byte[] bild;
        public volatile String bildGrund;

        public Entwurf(String id, long erstellt, long zeitMs, String beschreibung, JSONObject software,
                       java.util.LinkedHashMap<String, List<String>> protokoll) {
            this.id = id;
            this.erstellt = erstellt;
            this.zeitMs = zeitMs;
            this.beschreibung = beschreibung;
            this.software = software;
            this.protokoll = protokoll == null ? new java.util.LinkedHashMap<>() : protokoll;
        }

        public String protokollText() {
            StringBuilder sb = new StringBuilder();
            for (java.util.Map.Entry<String, List<String>> e : protokoll.entrySet()) {
                sb.append("[").append(e.getKey()).append("] ").append(e.getValue().size()).append(" Zeilen\n");
                for (String z : e.getValue()) sb.append(z).append('\n');
                sb.append('\n');
            }
            return kuerzeVorne(sb.toString(), PROTOKOLL_MAX);
        }

        public int protokollZeilen() {
            int n = 0;
            for (List<String> l : protokoll.values()) n += l.size();
            return n;
        }

        /** Vorschau für die Seite: jeder Teil mit Inhalt, sensibel, vorausgewählt. Das Bild nur als Größe. */
        public JSONObject vorschau(TimeZone tz) throws org.json.JSONException {
            JSONObject o = new JSONObject().put("id", id).put("zeit", zeitMs).put("zeitText", zeitText(zeitMs, tz));
            JSONArray t = new JSONArray();
            for (String teil : TEILE) {
                JSONObject x = new JSONObject().put("teil", teil).put("sensibel", SENSIBEL.contains(teil))
                        .put("vorausgewaehlt", !SENSIBEL.contains(teil));
                switch (teil) {
                    case SOFTWARE: x.put("inhalt", software.toString(2)).put("da", true); break;
                    case BESCHREIBUNG:
                        x.put("inhalt", beschreibung == null ? "" : beschreibung).put("da", beschreibung != null);
                        x.put("zeitText", zeitText(zeitMs, tz));
                        break;
                    case PROTOKOLL:
                        x.put("inhalt", protokollText()).put("da", protokollZeilen() > 0).put("zeilen", protokollZeilen());
                        break;
                    default:
                        x.put("da", bild != null).put("bytes", bild == null ? 0 : bild.length);
                        if (bildGrund != null) x.put("grund", bildGrund);
                }
                t.put(x);
            }
            return o.put("teile", t);
        }
    }

    /** Nur bekannte, vorhandene Teile; Reihenfolge wie {@link #TEILE}. */
    public static List<String> auswahl(JSONArray gewaehlt, Entwurf e) {
        List<String> out = new ArrayList<>();
        if (gewaehlt == null || e == null) return out;
        Set<String> g = new LinkedHashSet<>();
        for (int i = 0; i < gewaehlt.length(); i++) g.add(gewaehlt.optString(i));
        for (String t : TEILE) {
            if (!g.contains(t)) continue;
            if (t.equals(BESCHREIBUNG) && e.beschreibung == null) continue;
            if (t.equals(PROTOKOLL) && e.protokollZeilen() == 0) continue;
            if (t.equals(BILDSCHIRM) && e.bild == null) continue;
            out.add(t);
        }
        return out;
    }

    /** Dateiname aus der Freigabezeit (lokal). */
    public static String name(long ms, TimeZone tz) {
        SimpleDateFormat f = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT);
        f.setTimeZone(tz);
        return "panoptes-support-" + f.format(new Date(ms)) + ".zip";
    }

    static String zeitText(long ms, TimeZone tz) {
        SimpleDateFormat f = new SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.ROOT);
        f.setTimeZone(tz);
        return f.format(new Date(ms));
    }

    public static final class Paket {
        public final byte[] zip;
        public final List<String> teile;
        public final String uebersichtText;
        Paket(byte[] zip, List<String> teile, String uebersichtText) {
            this.zip = zip;
            this.teile = teile;
            this.uebersichtText = uebersichtText;
        }
    }

    /**
     * Baut das ZIP nur aus den gewählten Teilen, plus {@code uebersicht.txt} und {@code uebersicht.html}. Wird es
     * größer als {@link #ZIP_MAX}, wird das Protokoll vorne gekürzt; reicht das nicht, null (das Bild ist schon beim
     * Aufnehmen auf {@link #BILD_MAX} begrenzt, also nur bei kaputten Grenzen).
     */
    public static Paket zip(Entwurf e, List<String> teile, long freigabeMs, TimeZone tz) throws Exception {
        if (e == null || teile == null || teile.isEmpty()) return null;
        int protokollMax = PROTOKOLL_MAX;
        for (int versuch = 0; versuch < 6; versuch++) {
            String txt = uebersichtText(e, teile, freigabeMs, tz);
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            try (ZipOutputStream z = new ZipOutputStream(bos)) {
                eintrag(z, "uebersicht.txt", txt.getBytes(StandardCharsets.UTF_8));
                eintrag(z, "uebersicht.html", uebersichtHtml(e, teile, freigabeMs, tz).getBytes(StandardCharsets.UTF_8));
                if (teile.contains(SOFTWARE)) eintrag(z, "software.json", e.software.toString(2).getBytes(StandardCharsets.UTF_8));
                if (teile.contains(BESCHREIBUNG)) {
                    eintrag(z, "beschreibung.txt", ("Fehlerzeitpunkt: " + zeitText(e.zeitMs, tz) + "\n\n" + e.beschreibung + "\n")
                            .getBytes(StandardCharsets.UTF_8));
                }
                if (teile.contains(PROTOKOLL)) {
                    eintrag(z, "protokoll.txt", kuerzeVorne(e.protokollText(), protokollMax).getBytes(StandardCharsets.UTF_8));
                }
                if (teile.contains(BILDSCHIRM) && e.bild != null) eintrag(z, "bildschirm.png", e.bild);
            }
            byte[] b = bos.toByteArray();
            if (b.length <= ZIP_MAX) return new Paket(b, Collections.unmodifiableList(new ArrayList<>(teile)), txt);
            if (!teile.contains(PROTOKOLL)) return null;
            protokollMax /= 2;
        }
        return null;
    }

    private static void eintrag(ZipOutputStream z, String name, byte[] daten) throws Exception {
        ZipEntry ze = new ZipEntry(name);
        ze.setTime(0L);
        z.putNextEntry(ze);
        z.write(daten);
        z.closeEntry();
    }

    static final String BEREINIGT_SATZ = "Bereinigt im Auto: Token, Schlüssel, Passwörter, Telefonnummern, E-Mail-Adressen, "
            + "IP-Adressen, Tailnet-Namen, Fahrzeug-Identnummer, Pfade und genaue Koordinaten sind ersetzt "
            + "([REDACTED_…] bzw. [GESCHWAERZT]).";

    static String teilName(String t) {
        switch (t) {
            case SOFTWARE: return "Softwarestand (software.json)";
            case BESCHREIBUNG: return "Fehlerzeitpunkt und Beschreibung (beschreibung.txt)";
            case PROTOKOLL: return "Protokollauszug, bereinigt (protokoll.txt)";
            default: return "Bildschirmfoto (bildschirm.png)";
        }
    }

    public static String uebersichtText(Entwurf e, List<String> teile, long freigabeMs, TimeZone tz) {
        StringBuilder sb = new StringBuilder();
        sb.append("Panoptes Support-Paket\n======================\n\n");
        sb.append("Freigegeben: ").append(zeitText(freigabeMs, tz)).append(" (vom Fahrer, im Stand)\n");
        sb.append("Fehlerzeitpunkt: ").append(zeitText(e.zeitMs, tz)).append('\n');
        sb.append("Panoptes: ").append(e.software.opt("panoptes")).append('\n');
        sb.append("Modell: ").append(e.software.opt("modell")).append('\n');
        sb.append("\nEnthalten:\n");
        for (String t : teile) sb.append("- ").append(teilName(t)).append('\n');
        sb.append("\nNicht enthalten:\n");
        for (String t : TEILE) if (!teile.contains(t)) sb.append("- ").append(teilName(t)).append('\n');
        sb.append("- Fahrzeug-Identnummer (FIN), Zugangsdaten, Standortverlauf, Fahrtenbuch\n");
        if (teile.contains(PROTOKOLL)) {
            sb.append("\nProtokoll: ").append(e.protokollZeilen()).append(" Zeilen aus ")
                    .append(String.join(", ", e.protokoll.keySet()))
                    .append(", 10 min vor bis 5 min nach dem Fehlerzeitpunkt.\n");
        }
        if (teile.contains(BILDSCHIRM)) {
            sb.append("\nBildschirmfoto: Panoptes-Seiten mit Datenschutz-Modus aufgenommen. Andere Apps (z. B. die BYD-Karte) "
                    + "sind nicht geschwärzt.\n");
        }
        sb.append('\n').append(BEREINIGT_SATZ).append('\n');
        sb.append("Das Paket wurde nicht automatisch hochgeladen. Weitergeben entscheidet nur der Fahrer.\n");
        return sb.toString();
    }

    public static String uebersichtHtml(Entwurf e, List<String> teile, long freigabeMs, TimeZone tz)
            throws org.json.JSONException {
        StringBuilder sb = new StringBuilder("<!DOCTYPE html><html lang=\"de\"><head><meta charset=\"utf-8\">"
                + "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\"><title>Panoptes Support-Paket</title>"
                + "<style>body{font-family:sans-serif;max-width:46em;margin:2em auto;padding:0 1em;line-height:1.45}"
                + "pre{background:#f3f3f3;padding:.8em;overflow:auto;white-space:pre-wrap}h2{margin-top:1.6em}"
                + "img{max-width:100%;border:1px solid #ccc}.k{color:#555}</style></head><body>");
        sb.append("<h1>Panoptes Support-Paket</h1>");
        sb.append("<p class=\"k\">Freigegeben ").append(esc(zeitText(freigabeMs, tz)))
                .append(" vom Fahrer im Stand. Fehlerzeitpunkt ").append(esc(zeitText(e.zeitMs, tz))).append(".</p>");
        sb.append("<p>").append(esc(BEREINIGT_SATZ)).append("</p>");
        for (String t : teile) {
            sb.append("<h2>").append(esc(teilName(t))).append("</h2>");
            switch (t) {
                case SOFTWARE: sb.append("<pre>").append(esc(e.software.toString(2))).append("</pre>"); break;
                case BESCHREIBUNG: sb.append("<pre>").append(esc(e.beschreibung)).append("</pre>"); break;
                case PROTOKOLL:
                    sb.append("<p>").append(e.protokollZeilen()).append(" Zeilen, Datei <code>protokoll.txt</code>.</p>");
                    break;
                default: sb.append("<p><img src=\"bildschirm.png\" alt=\"Bildschirmfoto\"></p>");
            }
        }
        sb.append("<p class=\"k\">Nicht automatisch hochgeladen. Weitergeben entscheidet nur der Fahrer.</p></body></html>");
        return sb.toString();
    }

    static String esc(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }

    /** Behält das Ende, höchstens {@code max} Bytes (UTF-8, ganze Zeilen). */
    static String kuerzeVorne(String s, int max) {
        byte[] b = s.getBytes(StandardCharsets.UTF_8);
        if (b.length <= max) return s;
        String kopf = "[... gekürzt]\n";
        int platz = Math.max(0, max - kopf.getBytes(StandardCharsets.UTF_8).length);
        String r = new String(b, b.length - platz, platz, StandardCharsets.UTF_8).replace("\uFFFD", "");
        int nl = r.indexOf('\n');
        return kopf + (nl >= 0 ? r.substring(nl + 1) : r);
    }

    /** PNG-Kopf prüfen (nur echte PNG-Bilder ins Paket). */
    public static boolean istPng(byte[] b) {
        return b != null && b.length > 8 && (b[0] & 0xff) == 0x89 && b[1] == 'P' && b[2] == 'N' && b[3] == 'G';
    }
}
