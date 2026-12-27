package at.greenchili.surfmate.server;

/**
 * Fern-Vollzugriff (scope {@code fernvoll}, 07.12.2026): gilt wie der Login mit Zugangscode – mit wenigen Ausnahmen, die
 * eine Sitzung sonst über ihren Widerruf hinaus verlängern oder den Bestätigungsweg selbst übernehmen könnten:
 * <ul>
 *   <li>Sicherung ({@code /api/backup/}): enthält den Geräteschlüssel, mit dem sich jede Sitzung selbst ausstellen ließe;
 *       Einspielen könnte ihn ersetzen.</li>
 *   <li>Telegram-Besitzer, -Token, -PIN, Löschen: das ist der Bestätigungsweg.</li>
 *   <li>Weitere Anmeldungen erlauben ({@code /api/telegram-anmeldung}), die BYD-Cloud-Übergabe und „weiteres Gerät“
 *       bestätigen bleiben beim Auto bzw. Zugangscode.</li>
 *   <li>Roh-Konfiguration {@code /api/settings/unified} für {@link #ROH_GESPERRT} (Schlüssel, Kopplungen ohne Meldung,
 *       der Schalter selbst, Telegram).</li>
 * </ul>
 * Alles „nur am Autobildschirm“ hängt an {@code AuthMiddleware.isDirektAmAuto()}, das Vollzugriff ausschließt. Den
 * Schalter einschalten prüft {@code FernVollzugriffApiHandler}.
 */
public final class FernVollGuard {

    private FernVollGuard() {}

    static final String[] GESPERRT_PRAEFIX = {
            "/api/backup/",
            "/api/telegram/token", "/api/telegram/owner", "/api/telegram/clear", "/api/telegram/pin",
            "/api/telegram-anmeldung",
            "/api/cloud-uebergabe",
            "/api/kopplung/weiteres-geraet",
    };

    /** Config-Abschnitte, die eine Vollzugriff-Sitzung roh nicht schreiben darf. */
    static final String[] ROH_GESPERRT = {"auth", "kopplungen", "telegram", "fernvoll", "nativeShell", AssistentSchalter.ABSCHNITT};

    /** true = für eine Vollzugriff-Sitzung gesperrt. */
    public static boolean blocks(String method, String pathOnly, String body) {
        if (pathOnly == null) return true;
        String p = pathOnly;
        int q = p.indexOf('?');
        if (q >= 0) p = p.substring(0, q);
        if (p.contains("..") || p.contains("//")) return true;
        for (String g : GESPERRT_PRAEFIX) if (p.startsWith(g)) return true;
        if ("/api/settings/unified".equals(p) && !"GET".equals(method) && !"HEAD".equals(method)) {
            try {
                String a = new org.json.JSONObject(body == null || body.isEmpty() ? "{}" : body).optString("section", "");
                if (a.isEmpty()) return true;
                for (String g : ROH_GESPERRT) if (g.equalsIgnoreCase(a)) return true;
            } catch (Exception e) {
                return true;
            }
        }
        return false;
    }

    /** 403 {@code nicht_mit_vollzugriff}: nur am Auto oder mit Zugangscode. */
    public static void sendeGesperrt(java.io.OutputStream out) throws Exception {
        HttpResponse.sendJson(out, 403, new org.json.JSONObject().put("ok", false).put("grund", "nicht_mit_vollzugriff")
                .put("text", Messages.get("fernvoll.nicht_mit_vollzugriff")).toString());
    }
}
