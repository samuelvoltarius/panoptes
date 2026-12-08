package at.greenchili.surfmate.auth;

import java.util.List;
import java.util.Map;

/**
 * 0.1.43.28 „Alles verbinden“ vom PC: Rückfrage NUR am Auto-Display (Overlay mit Prüfzahl, [Ablehnen] [Erlauben]), nur
 * im Stand, ohne Ton. Kein Telegram: die eine Bestätigung gehört ans Auto. Der Erlauben-Knopf ruft im App-Prozess
 * {@code POST /api/kopplung/buendel/b-<ref>/erlauben}; der Handler lässt das nur direkt am Auto zu. Fällt das Overlay
 * aus, zeigt die Karte „Alles verbinden“ am Display dasselbe ({@code GET /api/kopplung/buendel/wartend}).
 */
final class KopplungsBuendelMelder implements KopplungsBuendel.Beobachter {
    private static final at.greenchili.surfmate.logging.DaemonLogger logger =
            at.greenchili.surfmate.logging.DaemonLogger.getInstance("KopplungsBuendelMelder");

    @Override
    public void wartet(String ref, String pruefzahl, Map<String, List<String>> teile) {
        try {
            if (at.greenchili.surfmate.byd.routing.DrivingSafetyGuard.isMovementBlocked()) return;
            String hex = ref.startsWith("b-") ? ref.substring(2) : ref;
            at.greenchili.surfmate.byd.MessageOverlayController.showRueckfrage(hex, "/api/kopplung/buendel/" + ref,
                    at.greenchili.surfmate.server.Messages.get("notifications.buendel_titel", namen(teile)),
                    at.greenchili.surfmate.server.Messages.get("notifications.buendel_text", pruefzahl),
                    at.greenchili.surfmate.server.Messages.get("notifications.kopplung_erlauben"),
                    at.greenchili.surfmate.server.Messages.get("notifications.kopplung_ablehnen"),
                    (int) (KopplungsBuendel.WARTEN_MS / 1000));
        } catch (Throwable ignored) {
            logger.warn("KopplungsBuendelMelder.wartet: Ausnahme ignoriert (" + ignored.getClass().getSimpleName() + ")");
        }
    }

    @Override
    public void entschieden(String ref, boolean erlaubt) {
        try {
            at.greenchili.surfmate.byd.MessageOverlayController.dismissKopplung(ref.startsWith("b-") ? ref.substring(2) : ref);
        } catch (Throwable ignored) {
            logger.warn("KopplungsBuendelMelder.entschieden: Ausnahme ignoriert (" + ignored.getClass().getSimpleName() + ")");
        }
    }

    /** „Handy (Klima, Zusperren, …), EV-Cockpit (nur lesen)“: wer mit welchen Rechten kommt. */
    static String namen(Map<String, List<String>> teile) {
        StringBuilder s = new StringBuilder();
        for (Map.Entry<String, List<String>> e : teile.entrySet()) {
            s.append(s.length() == 0 ? "" : ", ").append(beschreibung(e.getKey(), e.getValue()));
        }
        return s.toString();
    }

    /** Art mit Rechten in Worten, für Rückfrage und Meldung „Neues Gerät gekoppelt“. Nur bekannte Kennungen. */
    static String beschreibung(String art, List<String> rechte) {
        String n = Kopplungen.ART_HANDY.equals(art) ? at.greenchili.surfmate.server.Messages.get("notifications.buendel_art_handy")
                : "cockpit".equals(art) ? "EV-Cockpit"
                : KopplungsBuendel.ART_COCKPIT_PLANER.equals(art)
                        ? at.greenchili.surfmate.server.Messages.get("notifications.buendel_cockpit_planer")
                : "homeassistant".equals(art) ? "Home Assistant" : "?";
        StringBuilder r = new StringBuilder();
        if (rechte != null) {
            for (String x : rechte) {
                if (!Kopplungen.RECHTE.contains(x) && !Kopplungen.RECHT_GERAETE.equals(x)) continue;
                r.append(r.length() == 0 ? "" : ", ")
                        .append(at.greenchili.surfmate.server.Messages.text("websitzung.recht_wort." + x, x));
            }
        }
        return n + " (" + (r.length() == 0 ? at.greenchili.surfmate.server.Messages.get("notifications.buendel_nur_lesen") : r) + ")";
    }
}
