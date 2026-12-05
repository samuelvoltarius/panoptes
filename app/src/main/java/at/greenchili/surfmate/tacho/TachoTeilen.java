package at.greenchili.surfmate.tacho;

import org.json.JSONArray;
import org.json.JSONObject;
import org.json.JSONTokener;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * 0.1.43.30 Tacho-Designs teilen und laden (Link, Kennung oder QR aus der Tacho-Galerie).
 *
 * <p>Ein geteiltes Design ist dieselbe Datei wie beim Datei-Import ({@code panoptes-tacho-design} Version 1, 2 oder 3,
 * {@link TachoEigen#pruefenText}); das Format bleibt unverändert. Weil es aus fremder Hand kommt, gilt vorher eine
 * strengere Prüfung {@link #pruefeGeteilt}: Wer etwas Verbotenes einbaut, bekommt eine Ablehnung, kein stilles Weglassen.
 * <ul>
 *   <li>höchstens {@link TachoEigen#MAX_ZEICHEN} Zeichen, Verschachtelung höchstens {@link #MAX_TIEFE}, Schlüssel nur
 *       {@code [A-Za-z0-9_]}, nie {@code __proto__}, {@code constructor}, {@code prototype};</li>
 *   <li>keine Skripte, Auszeichnung oder Adressen in Texten ({@link #VERBOTEN}), keine Steuerzeichen;</li>
 *   <li>Bild nur oben als {@code bild}, nur JPEG/PNG-Daten mit passender Kennung im Inhalt, nie als Adresse.</li>
 * </ul>
 * Danach gelten wie immer die Erlaubnislisten von {@link TachoEigen}/{@link TachoFrei}. Gespeichert wird hier nichts:
 * Speichern bleibt {@code PUT /api/tacho/eigen} (nur im Stand).
 *
 * <p>Laden über das Netz nur per HTTPS, nur von Hosts aus {@link #ERLAUBTE_HOSTS}, nur unter {@link #GALERIE},
 * ohne Umleitung, mit Zeitlimit und Größengrenze. Ein geteilter Link mit dem Design im Anker ({@code #d=…}) braucht
 * gar kein Netz: der Anker wird nie an einen Server geschickt.
 */
public final class TachoTeilen {

    /** Feste Erlaubt-Liste der Galerie-Server. Nur exakte Hostnamen, keine Unterdomänen. */
    public static final List<String> ERLAUBTE_HOSTS = Collections.unmodifiableList(Arrays.asList("byd.serveone.at"));
    /** Pfad der Galerie auf dem Server. */
    public static final String GALERIE = "/tacho-galerie/";
    /** Design-Datei je Kennung: {@code GALERIE + "api/design/" + kennung + ".json"}. */
    public static final String DATEI = GALERIE + "api/design/";
    /** Seite eines Designs je Kennung (das zeigt der QR-Code der Galerie). */
    public static final String SEITE = GALERIE + "d/";
    /** Anker eines geteilten Links mit dem Design darin (Base64url, UTF-8). */
    public static final String ANKER = "d=";
    /**
     * Gemeinsames Link-Format mit dem Designer-Kit der Webseite (abgestimmt 05.12.): {@code https://<host>/panoptes/designer/empfang/#pt1.<CODE>}
     * oder nur {@code pt1.<CODE>}; CODE = Base64url ohne '=' von Deflate (RFC 1951, ohne zlib-Kopf) des UTF-8-JSON.
     * Panoptes selbst erzeugt es mit unkomprimierten Blöcken ({@code tacho-teilen.js}), die Webseite komprimiert.
     */
    public static final String EMPFANG = "/panoptes/designer/empfang/";
    public static final String PT1 = "pt1.";
    public static final int MAX_TIEFE = 6;
    public static final int MAX_LISTE = 200;
    public static final int MAX_TEXT = 200;
    /** Längste Eingabe (Link mit Design im Anker: Base64 ist ein Drittel länger als die Datei). */
    public static final int MAX_EINGABE = TachoEigen.MAX_ZEICHEN * 4 / 3 + 200;
    static final int ZEIT_MS = 8000;

    /** In Texten verboten (klein geschrieben verglichen). Skripte, Auszeichnung, Adressen, Vorlagen. */
    static final List<String> VERBOTEN = Collections.unmodifiableList(Arrays.asList(
            "<", ">", "\\", "://", "http", "www.", "javascript", "vbscript", "script", "data:", "file:", "blob:",
            "url(", "expression(", "@import", "&#", "%3c", "%3e", "{{", "${"));
    static final List<String> VERBOTENE_SCHLUESSEL = Collections.unmodifiableList(Arrays.asList(
            "__proto__", "constructor", "prototype"));

    private static final Pattern SCHLUESSEL = Pattern.compile("^[A-Za-z0-9_]{1,32}$");
    private static final Pattern KENNUNG = Pattern.compile("^[a-z0-9]{6,32}$");
    private static final Pattern BILD = Pattern.compile("^data:image/(jpeg|png);base64,([A-Za-z0-9+/]+={0,2})$");

    private TachoTeilen() {}

    /** Ergebnis: entweder {@code eigen} (geprüft, noch nicht gespeichert) oder {@code grund}. */
    public static final class Antwort {
        public final String grund;
        public final JSONObject eigen;
        public final List<String> warnungen;
        /** „link“ (Design im Link, kein Netz) oder der Host, von dem geladen wurde. */
        public final String quelle;

        Antwort(String grund, JSONObject eigen, List<String> warnungen, String quelle) {
            this.grund = grund;
            this.eigen = eigen;
            this.warnungen = warnungen == null ? Collections.<String>emptyList() : warnungen;
            this.quelle = quelle;
        }

        public boolean ok() { return grund == null; }

        public JSONObject alsJson() {
            try {
                JSONObject j = new JSONObject().put("ok", ok());
                if (!ok()) return j.put("grund", grund);
                return j.put("eigen", eigen).put("warnungen", new JSONArray(warnungen)).put("quelle", quelle);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }
    }

    static Antwort fehler(String grund) { return new Antwort(grund, null, null, null); }

    /** Wohin ein Link zeigt: Design im Anker ({@code text}) oder Datei zum Abrufen ({@code url}). */
    public static final class Ziel {
        public final String grund;
        public final String url;
        public final String text;
        public final String host;

        Ziel(String grund, String url, String text, String host) {
            this.grund = grund;
            this.url = url;
            this.text = text;
            this.host = host;
        }

        public boolean ok() { return grund == null; }
    }

    private static Ziel zielFehler(String grund) { return new Ziel(grund, null, null, null); }

    private static Ziel abruf(String host, String kennung) {
        return new Ziel(null, "https://" + host + DATEI + kennung + ".json", null, host);
    }

    /**
     * Eingabe → Ziel. Erlaubt (dazu {@code pt1.<CODE>} und {@code https://<host>/panoptes/designer/empfang/#pt1.<CODE>}): Kennung ({@code tg-abc123} oder {@code abc123}, dann vom ersten Host der Liste),
     * {@code https://<host>/tacho-galerie/d/<kennung>}, {@code https://<host>/tacho-galerie/api/design/<kennung>.json}
     * und {@code https://<host>/tacho-galerie/#d=<base64url>}. Alles andere wird abgelehnt.
     */
    public static Ziel ziel(String eingabe) {
        if (eingabe == null) return zielFehler("leer");
        String s = eingabe.trim();
        if (s.isEmpty()) return zielFehler("leer");
        if (s.length() > MAX_EINGABE) return zielFehler("zu_gross");
        String klein = s.toLowerCase(Locale.ROOT);
        String kennung = klein.startsWith("tg-") ? klein.substring(3) : klein;
        if (KENNUNG.matcher(kennung).matches()) return abruf(ERLAUBTE_HOSTS.get(0), kennung);
        if (s.startsWith(PT1)) return pt1(s.substring(PT1.length()));
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c <= 0x20 || c == 0x7f || c == '\\' || c > 0x7e) return zielFehler("link_ungueltig");
        }
        if (!klein.startsWith("https://")) return zielFehler(klein.contains(":") ? "kein_https" : "link_ungueltig");
        URI u;
        try {
            u = new URI(s);
        } catch (Exception e) {
            return zielFehler("link_ungueltig");
        }
        if (!"https".equalsIgnoreCase(u.getScheme()) || u.getRawAuthority() == null) return zielFehler("link_ungueltig");
        if (u.getRawUserInfo() != null || u.getRawAuthority().contains("@")) return zielFehler("link_ungueltig");
        String host = u.getHost() == null ? "" : u.getHost().toLowerCase(Locale.ROOT);
        if (!ERLAUBTE_HOSTS.contains(host)) return zielFehler("host_nicht_erlaubt");
        if (u.getPort() != -1 && u.getPort() != 443) return zielFehler("link_ungueltig");
        String pfad = u.getRawPath() == null ? "" : u.getRawPath();
        if (pfad.contains("..") || pfad.contains("//") || pfad.contains("%")) return zielFehler("link_ungueltig");
        if (u.getRawQuery() != null) return zielFehler("link_ungueltig");
        String anker = u.getRawFragment();

        if (pfad.equals(GALERIE) || pfad.equals(GALERIE + "index.html")) {
            if (anker == null || !anker.startsWith(ANKER)) return zielFehler("link_ungueltig");
            String b64 = anker.substring(ANKER.length());
            if (!b64.matches("^[A-Za-z0-9_-]+$")) return zielFehler("link_ungueltig");
            try {
                byte[] b = Base64.getUrlDecoder().decode(b64);
                if (b.length > TachoEigen.MAX_ZEICHEN * 3) return zielFehler("zu_gross");
                return new Ziel(null, null, new String(b, StandardCharsets.UTF_8), "link");
            } catch (IllegalArgumentException e) {
                return zielFehler("link_ungueltig");
            }
        }
        if (pfad.equals(EMPFANG) || pfad.equals(EMPFANG + "index.html")) {
            if (anker == null || !anker.startsWith(PT1)) return zielFehler("link_ungueltig");
            return pt1(anker.substring(PT1.length()));
        }
        if (pfad.startsWith(SEITE)) {
            String k = pfad.substring(SEITE.length());
            if (k.endsWith("/")) k = k.substring(0, k.length() - 1);
            if (KENNUNG.matcher(k).matches()) return abruf(host, k);
            return zielFehler("link_ungueltig");
        }
        if (pfad.startsWith(DATEI) && pfad.endsWith(".json")) {
            String k = pfad.substring(DATEI.length(), pfad.length() - ".json".length());
            if (KENNUNG.matcher(k).matches()) return abruf(host, k);
        }
        return zielFehler("link_ungueltig");
    }

    /** {@code pt1.<CODE>} entpacken: Base64url, dann Deflate ohne Kopf, höchstens {@link TachoEigen#MAX_ZEICHEN} * 3 Bytes. */
    static Ziel pt1(String code) {
        if (code.isEmpty() || !code.matches("^[A-Za-z0-9_-]+$")) return zielFehler("link_ungueltig");
        byte[] roh;
        try {
            roh = Base64.getUrlDecoder().decode(code);
        } catch (IllegalArgumentException e) {
            return zielFehler("link_ungueltig");
        }
        java.util.zip.Inflater inf = new java.util.zip.Inflater(true);
        try {
            inf.setInput(roh);
            int grenze = TachoEigen.MAX_ZEICHEN * 3;
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] puffer = new byte[4096];
            while (!inf.finished()) {
                int n = inf.inflate(puffer);
                if (n == 0 && (inf.needsInput() || inf.needsDictionary())) return zielFehler("link_ungueltig");
                out.write(puffer, 0, n);
                if (out.size() > grenze) return zielFehler("zu_gross");
            }
            return new Ziel(null, null, new String(out.toByteArray(), StandardCharsets.UTF_8), "link");
        } catch (java.util.zip.DataFormatException e) {
            return zielFehler("link_ungueltig");
        } finally {
            inf.end();
        }
    }

    /**
     * Strenge Prüfung eines geteilten Designs, danach die gewohnte Prüfung von {@link TachoEigen#pruefenText}.
     * Gründe: {@code zu_gross}, {@code kein_design}, {@code verboten}.
     */
    public static Antwort pruefeGeteilt(String text, String quelle) {
        if (text == null || text.trim().isEmpty()) return fehler("kein_design");
        if (text.length() > TachoEigen.MAX_ZEICHEN) return fehler("zu_gross");
        Object roh;
        try {
            JSONTokener tk = new JSONTokener(text.trim());
            roh = tk.nextValue();
            if (tk.more()) return fehler("kein_design");
        } catch (Exception e) {
            return fehler("kein_design");
        }
        if (!(roh instanceof JSONObject)) return fehler("kein_design");
        if (verboten(roh, 0, null, true)) return fehler("verboten");
        TachoEigen.Ergebnis e = TachoEigen.pruefenText(text);
        if (e == null) return fehler("kein_design");
        return new Antwort(null, e.eigen, e.warnungen, quelle);
    }

    /** true, wenn irgendwo etwas steht, das in einem geteilten Design nichts verloren hat. */
    static boolean verboten(Object o, int tiefe, String schluessel, boolean oben) {
        if (tiefe > MAX_TIEFE) return true;
        if (o instanceof JSONObject) {
            JSONObject j = (JSONObject) o;
            Iterator<String> it = j.keys();
            while (it.hasNext()) {
                String k = it.next();
                if (!SCHLUESSEL.matcher(k).matches() || VERBOTENE_SCHLUESSEL.contains(k.toLowerCase(Locale.ROOT))
                        || k.startsWith("__")) return true;
                if (verboten(j.opt(k), tiefe + 1, k, tiefe == 0)) return true;
            }
            return false;
        }
        if (o instanceof JSONArray) {
            JSONArray a = (JSONArray) o;
            if (a.length() > MAX_LISTE) return true;
            for (int i = 0; i < a.length(); i++) if (verboten(a.opt(i), tiefe + 1, null, false)) return true;
            return false;
        }
        if (o instanceof String) {
            String s = (String) o;
            if (oben && "bild".equals(schluessel)) return !s.isEmpty() && !bildOk(s);
            if (s.length() > MAX_TEXT) return true;
            for (int i = 0; i < s.length(); i++) {
                char c = s.charAt(i);
                if (c < 0x20 || c == 0x7f || (c >= 0x80 && c < 0xa0) || c == 0x2028 || c == 0x2029) return true;
            }
            String k = s.toLowerCase(Locale.ROOT);
            for (String v : VERBOTEN) if (k.contains(v)) return true;
            return false;
        }
        return !(o == null || o == JSONObject.NULL || o instanceof Number || o instanceof Boolean);
    }

    /** Bild nur als JPEG/PNG-Daten, nicht zu groß, und der Inhalt beginnt wirklich mit der Kennung der Bildart. */
    static boolean bildOk(String s) {
        if (s.length() > TachoFrei.MAX_BILD) return false;
        java.util.regex.Matcher m = BILD.matcher(s);
        if (!m.matches()) return false;
        byte[] b;
        try {
            b = Base64.getDecoder().decode(m.group(2));
        } catch (IllegalArgumentException e) {
            return false;
        }
        if ("png".equals(m.group(1))) {
            byte[] sig = {(byte) 0x89, 'P', 'N', 'G', 0x0d, 0x0a, 0x1a, 0x0a};
            if (b.length < sig.length) return false;
            for (int i = 0; i < sig.length; i++) if (b[i] != sig[i]) return false;
            return true;
        }
        return b.length >= 3 && (b[0] & 0xff) == 0xff && (b[1] & 0xff) == 0xd8 && (b[2] & 0xff) == 0xff;
    }

    /** Abruf einer Galerie-Datei (einsetzbar für Tests). */
    public interface Holer {
        /** Liefert den Inhalt oder wirft {@link Abgelehnt} mit Grund. */
        byte[] hole(String url, int maxBytes) throws Abgelehnt;
    }

    /** Abruf mit Grund abgelehnt ({@code nicht_gefunden}, {@code umleitung}, {@code server}, {@code netz}, {@code zu_gross}). */
    public static final class Abgelehnt extends Exception {
        public final String grund;

        public Abgelehnt(String grund) {
            super(grund);
            this.grund = grund;
        }
    }

    /** Ganzer Weg: Eingabe prüfen, bei Bedarf abrufen, Design streng prüfen. Speichert nichts. */
    public static Antwort laden(String eingabe, Holer holer) {
        Ziel z = ziel(eingabe);
        if (!z.ok()) return fehler(z.grund);
        if (z.text != null) return pruefeGeteilt(z.text, "link");
        try {
            byte[] b = holer.hole(z.url, TachoEigen.MAX_ZEICHEN * 3);
            return pruefeGeteilt(new String(b, StandardCharsets.UTF_8), z.host);
        } catch (Abgelehnt a) {
            return fehler(a.grund);
        }
    }

    /** Echter Abruf: nur HTTPS, Host erneut aus der Liste, keine Umleitung, Zeitlimit, Größengrenze, keine Cookies. */
    public static final Holer NETZ = new Holer() {
        @Override
        public byte[] hole(String url, int maxBytes) throws Abgelehnt {
            HttpURLConnection c = null;
            try {
                URL u = new URL(url);
                if (!"https".equals(u.getProtocol()) || !ERLAUBTE_HOSTS.contains(u.getHost().toLowerCase(Locale.ROOT))) {
                    throw new Abgelehnt("host_nicht_erlaubt");
                }
                c = (HttpURLConnection) u.openConnection();
                c.setInstanceFollowRedirects(false);
                c.setUseCaches(false);
                c.setConnectTimeout(ZEIT_MS);
                c.setReadTimeout(ZEIT_MS);
                c.setRequestProperty("Accept", "application/json");
                c.setRequestProperty("User-Agent", "Panoptes-Tacho");
                int code = c.getResponseCode();
                if (code >= 300 && code < 400) throw new Abgelehnt("umleitung");
                if (code == 404 || code == 410) throw new Abgelehnt("nicht_gefunden");
                if (code != 200) throw new Abgelehnt("server");
                if (c.getContentLengthLong() > maxBytes) throw new Abgelehnt("zu_gross");
                return lesen(c.getInputStream(), maxBytes);
            } catch (Abgelehnt a) {
                throw a;
            } catch (IOException | RuntimeException e) {
                throw new Abgelehnt("netz");
            } finally {
                if (c != null) c.disconnect();
            }
        }
    };

    static byte[] lesen(InputStream in, int maxBytes) throws IOException, Abgelehnt {
        try (InputStream i = in) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] puffer = new byte[4096];
            int n;
            while ((n = i.read(puffer)) > 0) {
                if (out.size() + n > maxBytes) throw new Abgelehnt("zu_gross");
                out.write(puffer, 0, n);
            }
            return out.toByteArray();
        }
    }

    /** Für die Oberfläche: alle Gründe, die {@link #laden} liefern kann. */
    static List<String> gruende() {
        return new ArrayList<>(Arrays.asList("leer", "zu_gross", "link_ungueltig", "kein_https", "host_nicht_erlaubt",
                "kein_design", "verboten", "nicht_gefunden", "umleitung", "server", "netz"));
    }
}
