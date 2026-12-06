package at.greenchili.surfmate.automation;

import org.json.JSONArray;
import org.json.JSONObject;

import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * P3 (06.12.2026): Regeln für die Regel-Aktion „HTTP an fremde Adresse“ ({@code httpExtern}). Rein, ohne Netz.
 *
 * <ul>
 *   <li>ab Werk aus (Abschnitt {@code httpExtern}, Feld {@code aktiv});</li>
 *   <li>nur {@code https://}, ohne Benutzerdaten in der Adresse, ohne IP-Adresse als Ziel;</li>
 *   <li>der Rechnername muss genau in der Zielliste stehen (keine Platzhalter, keine Unterdomänen);</li>
 *   <li>aufgelöste Adressen ins eigene Netz (Loopback, privat, Link-Local, Tailscale 100.64/10, ULA) sind verboten;</li>
 *   <li>im Log steht nur der Rechnername und der Status, nie Pfad, Abfrage, Körper oder Kopfzeile.</li>
 * </ul>
 */
public final class HttpExternRegel {

    private HttpExternRegel() {}

    public static final String ABSCHNITT = "httpExtern";
    /** Höchstens so viele Ziele in der Liste. */
    public static final int MAX_ZIELE = 20;
    /** Körper höchstens so groß (Zeichen). */
    public static final int MAX_KOERPER = 4000;
    /** Adresse höchstens so lang. */
    public static final int MAX_URL = 512;
    /** Höchstens so viele Aufrufe je Minute über alle Regeln. */
    public static final int MAX_JE_MINUTE = 30;
    public static final int ZEITLIMIT_MS = 5000;

    public static final String OK = "ok";
    public static final String AUS = "aus";
    public static final String KEINE_URL = "keine_url";
    public static final String NUR_HTTPS = "nur_https";
    public static final String UNGUELTIG = "ungueltig";
    public static final String BENUTZERDATEN = "benutzerdaten_in_url";
    public static final String IP_ZIEL = "ip_als_ziel";
    public static final String NICHT_IN_LISTE = "nicht_in_zielliste";
    public static final String ZU_GROSS = "zu_gross";
    public static final String TAKT = "zu_oft";
    public static final String EIGENES_NETZ = "eigenes_netz";

    private static final Pattern NAME = Pattern.compile(
            "^(?=.{1,253}$)([a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?)(\\.[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?)+$");
    private static final Pattern IPV4 = Pattern.compile("^\\d{1,3}(\\.\\d{1,3}){3}$");

    /** Rechnername vereinheitlichen: klein, ohne Schlusspunkt. Null bei ungültig. */
    public static String host(String roh) {
        if (roh == null) return null;
        String h = roh.trim().toLowerCase(Locale.ROOT);
        while (h.endsWith(".")) h = h.substring(0, h.length() - 1);
        if (h.isEmpty() || h.contains(":") || IPV4.matcher(h).matches()) return null;
        if (!NAME.matcher(h).matches()) return null;
        if (h.equals("localhost") || h.endsWith(".localhost") || h.endsWith(".local")
                || h.endsWith(".internal") || h.endsWith(".lan") || h.endsWith(".home.arpa")
                || h.endsWith(".ts.net")) return null;
        return h;
    }

    /** Zielliste aus der Eingabe säubern: nur gültige Namen, ohne Doppelte, höchstens {@link #MAX_ZIELE}. */
    public static List<String> zielliste(JSONArray roh) {
        Set<String> s = new LinkedHashSet<>();
        if (roh != null) {
            for (int i = 0; i < roh.length() && s.size() < MAX_ZIELE; i++) {
                Object o = roh.opt(i);
                String h = host(o instanceof JSONObject ? ((JSONObject) o).optString("host", null) : String.valueOf(o));
                if (h != null) s.add(h);
            }
        }
        return new ArrayList<>(s);
    }

    /** Ergebnis der Prüfung einer Adresse. */
    public static final class Pruefung {
        public final String grund;
        public final URI uri;
        public final String host;

        Pruefung(String grund, URI uri, String host) {
            this.grund = grund;
            this.uri = uri;
            this.host = host;
        }

        public boolean ok() {
            return OK.equals(grund);
        }
    }

    /** Prüft eine (schon ersetzte) Adresse gegen Schalter und Zielliste. */
    public static Pruefung pruefe(String url, boolean aktiv, List<String> ziele) {
        if (!aktiv) return new Pruefung(AUS, null, null);
        if (url == null || url.trim().isEmpty()) return new Pruefung(KEINE_URL, null, null);
        String u = url.trim();
        if (u.length() > MAX_URL) return new Pruefung(ZU_GROSS, null, null);
        URI uri;
        try {
            uri = new URI(u);
        } catch (Exception e) {
            return new Pruefung(UNGUELTIG, null, null);
        }
        if (uri.getScheme() == null || !"https".equals(uri.getScheme().toLowerCase(Locale.ROOT))) {
            return new Pruefung(NUR_HTTPS, null, null);
        }
        if (uri.getRawUserInfo() != null) return new Pruefung(BENUTZERDATEN, null, null);
        String rohHost = uri.getHost();
        if (rohHost == null) return new Pruefung(UNGUELTIG, null, null);
        if (rohHost.startsWith("[") || rohHost.contains(":") || IPV4.matcher(rohHost).matches()) {
            return new Pruefung(IP_ZIEL, null, null);
        }
        String h = host(rohHost);
        if (h == null) return new Pruefung(UNGUELTIG, null, null);
        int port = uri.getPort();
        if (port == 0 || port > 65535) return new Pruefung(UNGUELTIG, null, null);
        if (ziele == null || !ziele.contains(h)) return new Pruefung(NICHT_IN_LISTE, null, h);
        return new Pruefung(OK, uri, h);
    }

    /** Aufgelöste Adresse ins Netz hinaus erlaubt? Nie ins eigene Netz, nie Tailscale, nie Loopback. */
    public static boolean adresseErlaubt(InetAddress a) {
        if (a == null) return false;
        if (a.isLoopbackAddress() || a.isAnyLocalAddress() || a.isLinkLocalAddress()
                || a.isSiteLocalAddress() || a.isMulticastAddress()) return false;
        byte[] b = a.getAddress();
        if (a instanceof Inet4Address) {
            int b0 = b[0] & 0xff, b1 = b[1] & 0xff;
            if (b0 == 0) return false;
            if (b0 == 100 && b1 >= 64 && b1 <= 127) return false;   // CGNAT / Tailscale
            if (b0 == 192 && b1 == 0 && (b[2] & 0xff) == 0) return false;
            if (b0 == 198 && (b1 == 18 || b1 == 19)) return false;
            if (b0 >= 224) return false;
            return true;
        }
        if (a instanceof Inet6Address) {
            int b0 = b[0] & 0xff;
            if ((b0 & 0xfe) == 0xfc) return false;                   // ULA fc00::/7
            if (((Inet6Address) a).isIPv4CompatibleAddress()) return false;
            // ::ffff:a.b.c.d → wie IPv4 prüfen
            boolean mapped = true;
            for (int i = 0; i < 10; i++) if (b[i] != 0) mapped = false;
            if (mapped && (b[10] & 0xff) == 0xff && (b[11] & 0xff) == 0xff) {
                try {
                    return adresseErlaubt(InetAddress.getByAddress(new byte[] {b[12], b[13], b[14], b[15]}));
                } catch (Exception e) {
                    return false;
                }
            }
            return true;
        }
        return false;
    }

    /** Alle aufgelösten Adressen müssen erlaubt sein (eine verbotene reicht zum Ablehnen). */
    public static boolean alleErlaubt(InetAddress[] alle) {
        if (alle == null || alle.length == 0) return false;
        for (InetAddress a : alle) if (!adresseErlaubt(a)) return false;
        return true;
    }

    /** Erlaubte Methoden. */
    public static String methode(String m) {
        String x = m == null ? "POST" : m.trim().toUpperCase(Locale.ROOT);
        return "GET".equals(x) || "PUT".equals(x) || "POST".equals(x) ? x : null;
    }

    /** Inhaltstyp nach dem Körper: JSON, wenn er so aussieht, sonst Text. */
    public static String inhaltstyp(String koerper) {
        String k = koerper == null ? "" : koerper.trim();
        return k.startsWith("{") || k.startsWith("[") ? "application/json; charset=utf-8" : "text/plain; charset=utf-8";
    }

    /** Zeile fürs Log: nur Rechnername und Ergebnis. Nie Pfad, Abfrage, Körper, Kopfzeile. */
    public static String logZeile(String methode, String host, String ergebnis) {
        return "httpExtern " + (methode == null ? "?" : methode) + " " + (host == null ? "?" : host) + " -> " + ergebnis;
    }

    /** Einfacher Takt: höchstens {@link #MAX_JE_MINUTE} Aufrufe in einem gleitenden Fenster von 60 s. */
    public static final class Takt {
        private final long[] zeiten = new long[MAX_JE_MINUTE];
        private int naechster;

        public synchronized boolean darf(long jetztMs) {
            long aeltester = zeiten[naechster];
            if (aeltester != 0 && jetztMs - aeltester < 60_000L) return false;
            zeiten[naechster] = jetztMs;
            naechster = (naechster + 1) % zeiten.length;
            return true;
        }
    }
}
