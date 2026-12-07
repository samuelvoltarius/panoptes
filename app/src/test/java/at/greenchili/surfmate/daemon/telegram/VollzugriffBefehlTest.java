package at.greenchili.surfmate.daemon.telegram;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

/** Telegram /vollzugriff: Stand, „beenden“, „aus“ über die IPC FERNVOLL; Einschalten gibt es hier nicht. */
public class VollzugriffBefehlTest {

    /** Merkt die IPC-Befehle und antwortet mit einer festen Antwort. */
    static class IpcCtx extends TelegramUpdateKnopfTest.Ctx {
        final List<JSONObject> ipc = new ArrayList<>();
        JSONObject ipcAntwort;

        @Override
        public JSONObject sendIpcCommand(int port, JSONObject command) {
            ipc.add(command);
            return ipcAntwort;
        }
    }

    private static JSONObject antwort(boolean an, int sitzungen, int beendet) throws Exception {
        JSONArray l = new JSONArray();
        for (int i = 0; i < sitzungen; i++) {
            l.put(new JSONObject().put("weg", i == 0 ? "handy" : "telegram").put("name", "*Mein* Handy"));
        }
        return new JSONObject().put("success", true).put("schalter", an).put("beendet", beendet).put("sitzungen", l);
    }

    @Test
    public void aktionNieEinschalten() {
        assertEquals("aus", VollzugriffCommandHandler.aktion(new String[]{"/vollzugriff", "aus"}));
        assertEquals("aus", VollzugriffCommandHandler.aktion(new String[]{"/vollzugriff", "OFF"}));
        assertEquals("beenden", VollzugriffCommandHandler.aktion(new String[]{"/vollzugriff", "beenden"}));
        assertEquals("beenden", VollzugriffCommandHandler.aktion(new String[]{"/vollzugriff", "alle", "beenden"}));
        for (String a : new String[]{"an", "on", "ein", "erlauben", ""}) {
            assertEquals(a, "status", VollzugriffCommandHandler.aktion(new String[]{"/vollzugriff", a}));
        }
        assertEquals("status", VollzugriffCommandHandler.aktion(new String[]{"/vollzugriff"}));
    }

    @Test
    public void ausSchicktIpcUndBestaetigt() throws Exception {
        IpcCtx ctx = new IpcCtx();
        ctx.ipcAntwort = antwort(false, 0, 2);
        new VollzugriffCommandHandler().handle(1L, new String[]{"/vollzugriff", "aus"}, ctx);
        assertEquals(1, ctx.ipc.size());
        assertEquals("FERNVOLL", ctx.ipc.get(0).getString("command"));
        assertEquals("aus", ctx.ipc.get(0).getString("aktion"));
        String t = ctx.letzterText();
        assertTrue(t, t.startsWith("tr:vollzugriff.aus_ok|2"));
        assertTrue(t.contains("tr:vollzugriff.schalter_aus"));
        assertNull("Schalter aus: keine Knöpfe", ctx.letzteKnoepfe());
    }

    @Test
    public void standMitSitzungenZeigtKnoepfeOhneMarkdownAusNamen() throws Exception {
        IpcCtx ctx = new IpcCtx();
        ctx.ipcAntwort = antwort(true, 2, 0);
        new VollzugriffCommandHandler().handle(1L, new String[]{"/vollzugriff"}, ctx);
        assertEquals("status", ctx.ipc.get(0).getString("aktion"));
        String t = ctx.letzterText();
        assertTrue(t.contains("tr:vollzugriff.sitzungen|2"));
        assertTrue(t.contains("tr:vollzugriff.weg_handy"));
        assertFalse("kein Markdown aus Namen", t.contains("*Mein*"));
        String[][][] k = ctx.letzteKnoepfe();
        assertEquals("cmd:/vollzugriff beenden", k[0][0][1]);
        assertEquals("cmd:/vollzugriff aus", k[1][0][1]);
        for (String[][] reihe : k) for (String[] knopf : reihe) assertFalse(knopf[1].contains(" an"));
    }

    @Test
    public void ohneAntwortFehlermeldung() {
        IpcCtx ctx = new IpcCtx();
        new VollzugriffCommandHandler().handle(1L, new String[]{"/vollzugriff", "aus"}, ctx);
        assertEquals("tr:vollzugriff.failed", ctx.letzterText());
    }

    @Test
    public void befehlIstBekannt() {
        assertEquals("/vollzugriff", CommandRouter.canonical("/vollzugriff"));
        assertEquals("/vollzugriff", CommandRouter.canonical("/FullAccess@MeinBot"));
        assertNull("keine Rechte-Sperre: Abschalten geht immer", CommandRouter.requiredPermission("/vollzugriff"));
    }
}
