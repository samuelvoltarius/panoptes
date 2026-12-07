package at.greenchili.surfmate.daemon.telegram;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Locale;

/**
 * {@code /vollzugriff}, {@code /vollzugriff beenden}, {@code /vollzugriff aus} (Fern-Vollzugriff). Zeigt den Schalter
 * „Fernvollzugriff erlauben“ und die aktiven Sitzungen, beendet alle Sitzungen oder schaltet den Schalter AUS (beendet
 * damit ebenfalls alles). <b>Einschalten geht hier nie</b> – nur am Autobildschirm bzw. mit Zugangscode-Login. Nur im
 * Besitzer-Chat (der Bot leitet Befehle nur von dort an den Router). Der Befehl geht über die IPC des Kerns
 * ({@code FERNVOLL}), der auch das Befehlsprotokoll schreibt.
 */
public class VollzugriffCommandHandler implements TelegramCommandHandler {

    private static final int CAMERA_IPC_PORT = 19977;

    @Override
    public boolean canHandle(String command) {
        return "/vollzugriff".equals(command);
    }

    @Override
    public void handle(long chatId, String[] args, CommandContext ctx) {
        String aktion = aktion(args);
        JSONObject r = ipc(aktion, ctx);
        if (r == null || !r.optBoolean("success", false)) {
            ctx.sendMessage(chatId, ctx.tr("vollzugriff.failed"));
            return;
        }
        StringBuilder sb = new StringBuilder();
        if ("aus".equals(aktion)) sb.append(ctx.tr("vollzugriff.aus_ok", r.optInt("beendet", 0))).append("\n\n");
        if ("beenden".equals(aktion)) sb.append(ctx.tr("vollzugriff.beendet_ok", r.optInt("beendet", 0))).append("\n\n");
        boolean an = r.optBoolean("schalter", false);
        JSONArray l = r.optJSONArray("sitzungen");
        int n = l == null ? 0 : l.length();
        sb.append(ctx.tr("vollzugriff.status")).append("\n")
                .append(ctx.tr(an ? "vollzugriff.schalter_an" : "vollzugriff.schalter_aus")).append("\n")
                .append(ctx.tr("vollzugriff.sitzungen", n));
        for (int i = 0; i < n; i++) {
            JSONObject s = l.optJSONObject(i);
            if (s == null) continue;
            String name = ohneMarkdown(s.optString("name", ""));
            sb.append("\n• ").append(ctx.tr("vollzugriff.weg_" + ("handy".equals(s.optString("weg")) ? "handy" : "telegram")))
                    .append(name.isEmpty() ? "" : " – " + name);
        }
        sb.append("\n\n").append(ctx.tr("vollzugriff.nur_auto"));
        if (!an) {
            ctx.sendMessage(chatId, sb.toString());
            return;
        }
        String[] aus = {ctx.tr("vollzugriff.btn_aus"), "cmd:/vollzugriff aus"};
        ctx.sendMessageWithButtons(chatId, sb.toString(), n > 0
                ? new String[][][]{{{ctx.tr("vollzugriff.btn_beenden"), "cmd:/vollzugriff beenden"}}, {aus}}
                : new String[][][]{{aus}});
    }

    /** {@code status} | {@code beenden} | {@code aus}. Bewusst kein „an“. */
    public static String aktion(String[] args) {
        StringBuilder sb = new StringBuilder();
        for (int i = 1; args != null && i < args.length; i++) sb.append(i > 1 ? " " : "").append(args[i]);
        String a = sb.toString().toLowerCase(Locale.ROOT).trim();
        switch (a) {
            case "aus": case "off": case "stopp": case "stop": case "uit": case "spento": case "désactiver":
                return "aus";
            case "beenden": case "abmelden": case "end": case "logout": case "alle beenden": case "end all":
                return "beenden";
            default:
                return "status";
        }
    }

    private static String ohneMarkdown(String s) {
        return s.replaceAll("[*_`\\[\\]]", "");
    }

    private JSONObject ipc(String aktion, CommandContext ctx) {
        try {
            JSONObject cmd = new JSONObject();
            cmd.put("command", "FERNVOLL");
            cmd.put("aktion", aktion);
            return ctx.sendIpcCommand(CAMERA_IPC_PORT, cmd);
        } catch (Exception e) {
            return null;
        }
    }
}
