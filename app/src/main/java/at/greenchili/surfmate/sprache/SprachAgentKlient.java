package at.greenchili.surfmate.sprache;

import org.json.JSONObject;

/**
 * App-Seite des Assistenten: freie Fragen an den eigenen Kern über Loopback ({@code /api/sprache/v1/agent}). Der Kern
 * prüft Schalter und Zustimmung, hält den Schlüssel und entscheidet, was vorgeschlagen werden darf.
 */
final class SprachAgentKlient {

    private SprachAgentKlient() {}

    /** Stand des Assistenten oder null (Kern antwortet nicht). */
    static JSONObject stand() { return SprachCloudKlient.rufe("GET", "assistent", null, 3000); }

    static boolean bereit(JSONObject stand) { return stand != null && stand.optBoolean("bereit", false); }

    static JSONObject fragen(String text, String verlauf, String sprache) {
        try {
            return SprachCloudKlient.rufe("POST", "agent", new JSONObject().put("text", text)
                    .put("verlauf_id", verlauf == null ? "" : verlauf).put("sprache", sprache).toString(), 90_000);
        } catch (Exception e) {
            return null;
        }
    }

    /** {@code getippt}: nur ein echter Tipp auf „Ja“; ein gesprochenes „Ja“ ist hier false. */
    static JSONObject ausfuehren(JSONObject vorschlag, boolean getippt, String sprache) {
        try {
            return SprachCloudKlient.rufe("POST", "agent/aktion", new JSONObject()
                    .put("marke", vorschlag.optString("marke")).put("aktion", vorschlag.optString("aktion"))
                    .put("ziel", vorschlag.optString("ziel")).put("getippt", getippt).put("sprache", sprache).toString(), 30_000);
        } catch (Exception e) {
            return null;
        }
    }

    /** Fehlt etwas, das man unter „Einrichten“ beheben kann? */
    static boolean einrichten(String grund) {
        return "assistent_aus".equals(grund) || "agent_aus".equals(grund) || "freigabe_fehlt".equals(grund)
                || "fenster_aus".equals(grund);
    }

    /**
     * Antwort in kurze Stücke zum Vorlesen teilen: ganze Sätze, je Stück mindestens etwa 60 Zeichen. So beginnt die
     * Stimme nach dem ersten Satz, während der Rest noch geladen wird.
     */
    static java.util.List<String> saetze(String text) {
        java.util.List<String> l = new java.util.ArrayList<>();
        if (text == null) return l;
        StringBuilder b = new StringBuilder();
        for (String s : text.trim().split("(?<=[.!?…])\\s+(?=[\\p{Lu}\\p{N}¿¡„«“])")) {
            if (b.length() > 0) b.append(' ');
            b.append(s);
            if (b.length() >= 60) { l.add(b.toString()); b.setLength(0); }
        }
        if (b.toString().trim().isEmpty()) return l;
        if (b.length() < 25 && !l.isEmpty()) l.set(l.size() - 1, l.get(l.size() - 1) + " " + b);
        else l.add(b.toString());
        return l;
    }
}
