package at.greenchili.surfmate.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.json.JSONObject;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

/** 0.1.43.30: Sperre mit Passwort/Muster; das Overlay erfährt die Art, die API nimmt {code} und alt {pin}. */
public class ValetSperreArtTest {

    private final List<JSONObject> gesendet = new ArrayList<>();
    private String vorne;
    private final ValetSperreDienst d = new ValetSperreDienst(new ValetSperreDienst.Lage() {
        @Override public String bewegungsGrund() { return null; }
        @Override public boolean rueckwaerts() { return false; }
        @Override public String vordergrund() { return vorne; }
    }, gesendet::add);

    @Test
    public void overlayBekommtArtUndTexte() throws Exception {
        assertNull(d.anschalten("muster", "15963"));
        JSONObject b = gesendet.get(gesendet.size() - 1);
        assertEquals("muster", b.getString("art"));
        assertTrue(b.getBoolean("zeigen"));
        JSONObject t = b.getJSONObject("texte");
        for (String k : new String[]{"hilfe_passwort", "hilfe_muster", "passwort", "falsch_muster", "abbrechen"}) {
            assertFalse(k, t.optString(k, "").isEmpty());
        }
        assertEquals("muster", d.stand().getString("art"));
        vorne = "com.byd.airconditioning";
        d.tick();
        assertFalse("Klima-App bleibt frei", gesendet.get(gesendet.size() - 1).getBoolean("zeigen"));
        assertTrue(d.entsperren("15963", 1_000).entsperrt);
    }

    @Test
    public void codeAusAnfrage() throws Exception {
        assertEquals("abcd", DisplayApiHandler.code(new JSONObject().put("code", "abcd").put("pin", "1234")));
        assertEquals("1234", DisplayApiHandler.code(new JSONObject().put("pin", "1234")));
        assertEquals("", DisplayApiHandler.code(new JSONObject()));
    }
}
