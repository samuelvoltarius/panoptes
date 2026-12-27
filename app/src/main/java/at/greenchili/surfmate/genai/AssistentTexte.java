package at.greenchili.surfmate.genai;

import at.greenchili.surfmate.server.Messages;

/** Feste Sätze des Assistenten (Fragen, Rückmeldungen, Gründe) aus {@code server-i18n}, Abschnitt {@code assistent}. */
public final class AssistentTexte {

    private AssistentTexte() {}

    /** Satz in der Sprache {@code sprache}; Platzhalter {0}, {1}. */
    public static String t(String sprache, String schluessel, Object... werte) {
        return Messages.withLocale(sprache, () -> Messages.get("assistent." + schluessel, werte));
    }

    /** Frage zu einer Aktion am Autobildschirm mit festem Ziel ({@link AssistentAmAuto#ziel}). */
    public static String frage(String sprache, String aktion, String ziel) {
        String[] z = ziel.split(":");
        switch (aktion) {
            case "klima_stufe": return t(sprache, "frage.klima_stufe", ziel);
            case "sitzheizung": case "sitzlueftung": return sitz(sprache, aktion, z[0], z[1]);
            case AssistentAmAuto.FENSTER: return fenster(sprache, z[0], z[1]);
            default: return t(sprache, "frage." + aktion + (ziel.isEmpty() ? "" : "_" + ziel));
        }
    }

    public static String sitz(String sprache, String aktion, String sitz, String stufe) {
        String wer = t(sprache, "teil." + sitz);
        return "0".equals(stufe) ? t(sprache, "frage." + aktion + "_aus", wer) : t(sprache, "frage." + aktion, wer, stufe);
    }

    /** „Fenster vorne links öffnen?“, „Alle Fenster einen Spalt öffnen?“ */
    public static String fenster(String sprache, String teil, String ziel) {
        return t(sprache, "frage.fenster_" + ziel, t(sprache, "teil." + teil));
    }
}
