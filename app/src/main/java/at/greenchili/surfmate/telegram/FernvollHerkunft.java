package at.greenchili.surfmate.telegram;

import java.util.function.Function;

/**
 * 0.1.43.36 Fern-Vollzugriff einfach: Herkunft für „bist du das?“ in Telegram („Browser am PC, Windows, Chrome“). Rein.
 * Nimmt nur die festen Kennwörter aus {@code GeraeteArt}; alles andere fällt weg (kein Markdown, keine Kennungen).
 */
public final class FernvollHerkunft {

    private FernvollHerkunft() {}

    private static final String WORT = "^[A-Za-z][A-Za-z ]{0,19}$";

    /** z. B. „Browser am PC, Windows, Chrome“; {@code tr} übersetzt {@code fernvoll.art_<art>}. */
    public static String text(String art, String system, String browser, Function<String, String> tr) {
        String a = art == null ? "" : art;
        if (!a.equals("handy") && !a.equals("tablet") && !a.equals("pc")) a = "unbekannt";
        StringBuilder sb = new StringBuilder(tr.apply("fernvoll.art_" + a));
        if (system != null && system.matches(WORT)) sb.append(", ").append(system);
        if (browser != null && browser.matches(WORT)) sb.append(", ").append(browser);
        return sb.toString();
    }

    /** Uhrzeit nur als HH:mm, sonst leer. */
    public static String zeit(String z) {
        return z != null && z.matches("^[0-2][0-9]:[0-5][0-9]$") ? z : "";
    }
}
