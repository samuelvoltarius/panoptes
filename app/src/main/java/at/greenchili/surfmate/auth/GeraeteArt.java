package at.greenchili.surfmate.auth;

import java.util.Locale;

/**
 * 0.1.43.36 Fern-Vollzugriff einfach: grobe Herkunft einer Anfrage aus dem User-Agent, damit der Besitzer in Telegram
 * nicht blind „Ja“ tippt („Browser am PC, Windows, Chrome“). Rein. Gibt nur feste Kennwörter zurück, nie Teile des
 * User-Agents selbst (kein Markdown, keine Kennungen, keine Adressen).
 */
public final class GeraeteArt {

    private GeraeteArt() {}

    public static final String HANDY = "handy", TABLET = "tablet", PC = "pc", UNBEKANNT = "unbekannt";

    /** {art (handy|tablet|pc|unbekannt), system (Android, iPhone, …, leer), browser (Chrome, …, leer)}. */
    public static String[] aus(String userAgent) {
        String u = userAgent == null ? "" : userAgent;
        if (u.length() > 600) u = u.substring(0, 600);
        String l = u.toLowerCase(Locale.ROOT);
        String system = "", art = UNBEKANNT;
        if (l.contains("ipad")) {
            system = "iPad";
            art = TABLET;
        } else if (l.contains("iphone")) {
            system = "iPhone";
            art = HANDY;
        } else if (l.contains("android")) {
            system = "Android";
            art = l.contains("mobile") ? HANDY : TABLET;
        } else if (l.contains("windows")) {
            system = "Windows";
            art = PC;
        } else if (l.contains("cros")) {
            system = "ChromeOS";
            art = PC;
        } else if (l.contains("mac os") || l.contains("macintosh")) {
            system = "Mac";
            art = PC;
        } else if (l.contains("linux")) {
            system = "Linux";
            art = PC;
        }
        String browser = "";
        if (l.contains("edg/") || l.contains("edga/") || l.contains("edgios/")) browser = "Edge";
        else if (l.contains("samsungbrowser")) browser = "Samsung Internet";
        else if (l.contains("opr/") || l.contains("opera")) browser = "Opera";
        else if (l.contains("firefox/") || l.contains("fxios/")) browser = "Firefox";
        else if (l.contains("chrome/") || l.contains("crios/") || l.contains("chromium/")) browser = "Chrome";
        else if (l.contains("safari/")) browser = "Safari";
        return new String[]{art, system, browser};
    }
}
