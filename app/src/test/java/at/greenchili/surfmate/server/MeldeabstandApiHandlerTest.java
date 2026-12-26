package at.greenchili.surfmate.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import at.greenchili.surfmate.auth.Kopplungen;
import at.greenchili.surfmate.notifications.MeldeAbstand;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.ByteArrayOutputStream;

/** 0.1.43.57 Meldeabstand: eigenes Handy oder Autobildschirm, sonst niemand; Werte werden geprüft und zurückgelesen. */
public class MeldeabstandApiHandlerTest {

    static final String BT = "0123456789abcdef";
    final JSONArray[] gespeichert = {new JSONArray()};
    boolean schreibt = true;
    Kopplungen k;
    String a, b, pc;

    @Before
    public void auf() throws Exception {
        k = new Kopplungen(new Kopplungen.Speicher() {
            public JSONArray lade() { return gespeichert[0]; }
            public boolean speichere(JSONArray g) { if (schreibt) gespeichert[0] = g; return schreibt; }
        });
        MeldeabstandApiHandler.kopplungen = k;
        MeldeabstandApiHandler.amAuto = () -> true;
        MeldeabstandApiHandler.geraete = () -> {
            try {
                return new JSONObject().put("ok", true).put("geraete", new JSONArray()
                        .put(new JSONObject().put("h", BT).put("name", "Mein Telefon").put("da", true)));
            } catch (Exception e) { return null; }
        };
        a = k.anlegen("A", Kopplungen.ART_HANDY, 1L);
        b = k.anlegen("B", Kopplungen.ART_HANDY, 2L);
        pc = k.anlegen("PC", "cockpit", 3L);
    }

    @After
    public void ab() {
        MeldeabstandApiHandler.kopplungen = null;
        MeldeabstandApiHandler.amAuto = AuthMiddleware::isDirektAmAuto;
        MeldeabstandApiHandler.geraete = () -> at.greenchili.surfmate.ble.HandyBluetooth.fragen(0L, true);
    }

    static String text(ByteArrayOutputStream o) throws Exception { return o.toString("UTF-8"); }

    static JSONObject json(String antwort) throws Exception { return new JSONObject(antwort.substring(antwort.indexOf("\r\n\r\n") + 4)); }

    String handy(String methode, String rumpf, String kid) throws Exception {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        MeldeabstandApiHandler.handy(methode, rumpf, o, kid);
        return text(o);
    }

    String auto(String methode, String rumpf) throws Exception {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        MeldeabstandApiHandler.auto(methode, rumpf, o);
        return text(o);
    }

    @Test
    public void abWerkAusUndNurFuerSichSelbst() throws Exception {
        JSONObject d = json(handy("GET", null, a));
        assertTrue(d.getBoolean("ok"));
        assertFalse(d.getBoolean("nahStill"));
        assertEquals(0, d.getInt("abstandMin"));
        assertFalse(d.getBoolean("bluetooth"));
        d = json(handy("POST", "{\"nahStill\":true,\"abstandMin\":15,\"id\":\"" + b + "\"}", a));
        assertTrue(d.getBoolean("nahStill"));
        assertEquals(15, d.getInt("abstandMin"));
        assertFalse("fremde id im Rumpf zählt nicht", k.meldeabstand(b).nahStill);
        assertEquals("fehlende Felder bleiben", 15, json(handy("POST", "{\"nahStill\":false}", a)).getInt("abstandMin"));
    }

    @Test
    public void nurHandysUndNurGueltigeWerte() throws Exception {
        assertTrue(handy("GET", null, pc).contains(" 403 "));
        assertTrue(handy("GET", null, null).contains(" 403 "));
        assertTrue(handy("DELETE", null, a).contains(" 405 "));
        for (String r : new String[]{"kaputt", "{\"abstandMin\":7}", "{\"abstandMin\":\"15\"}", "{\"nahStill\":1}",
                "{\"nahStill\":null}", "{\"bt\":\"" + BT + "\"}"}) {
            assertTrue(r, handy("POST", r, a).contains(" 400 "));
        }
        assertFalse(k.meldeabstand(a).nahStill);
        assertEquals("", k.meldeabstand(a).bt);
    }

    @Test
    public void autobildschirmWaehltBluetoothUndNamenBleibenDort() throws Exception {
        JSONObject d = json(auto("GET", null));
        assertEquals("nur Handys", 2, d.getJSONArray("handys").length());
        assertEquals("Mein Telefon", d.getJSONArray("geraete").getJSONObject(0).getString("name"));
        assertTrue(json(auto("POST", "{\"id\":\"" + a + "\",\"bt\":\"" + BT + "\",\"nahStill\":true}")).getBoolean("ok"));
        assertEquals(BT, k.meldeabstand(a).bt);
        String h = handy("GET", null, a);
        assertTrue(json(h).getBoolean("bluetooth"));
        assertFalse(h.contains(BT) || h.contains("Telefon"));
        handy("POST", "{\"abstandMin\":30}", a);
        assertEquals("das Handy verliert die Zuordnung nicht", BT, k.meldeabstand(a).bt);
        assertTrue(auto("POST", "{\"id\":\"" + a + "\",\"bt\":\"AA:BB\"}").contains(" 400 "));
        assertTrue(auto("POST", "{\"id\":\"" + pc + "\",\"nahStill\":true}").contains(" 404 "));
        assertTrue(auto("POST", "{}").contains(" 404 "));
    }

    @Test
    public void nichtAmAutoIstZu() throws Exception {
        MeldeabstandApiHandler.amAuto = () -> false;
        assertTrue(auto("GET", null).contains(" 403 "));
        assertTrue(auto("POST", "{\"id\":\"" + a + "\",\"nahStill\":true}").contains(" 403 "));
        assertFalse(k.meldeabstand(a).nahStill);
        for (String m : new String[]{"GET", "POST"}) {
            assertFalse(ExternGuard.erlaubt(m, MeldeabstandApiHandler.AUTO));
            assertTrue(WebHandyGuard.blocks(m, MeldeabstandApiHandler.AUTO));
        }
    }

    @Test
    public void bluetoothNichtLesbarIstKeinFehler() throws Exception {
        MeldeabstandApiHandler.geraete = () -> null;
        JSONObject d = json(auto("GET", null));
        assertFalse(d.getBoolean("geraeteBekannt"));
        assertEquals(2, d.getJSONArray("handys").length());
    }

    @Test
    public void speicherfehlerWirdGesagtUndAltbestandBleibtWerk() throws Exception {
        schreibt = false;
        assertTrue(handy("POST", "{\"nahStill\":true}", a).contains(" 500 "));
        assertFalse("nichts gilt, was nicht gespeichert ist", k.meldeabstand(a).nahStill);
        schreibt = true;
        k.pushSetzen(a, "abo1");
        assertEquals(a, k.idZuPush("abo1"));
        assertNull(k.idZuPush("browser"));
        assertNull(k.idZuPush(""));
        assertNull(k.idZuPush(null));
        assertFalse(k.meldeabstand("gibtsnicht").nahStill);
        assertFalse(k.meldeabstandSetzen(pc, new MeldeAbstand.Wahl(true, 5, "")));
        assertNotEquals(a, b);
    }
}
