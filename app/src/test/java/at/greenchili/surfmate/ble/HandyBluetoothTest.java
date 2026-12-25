package at.greenchili.surfmate.ble;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.util.Collections;
import java.util.Set;

/** 0.1.43.51: gekoppelte Handys nur als Kurzwert; unklar ist nie „nicht da“. */
public class HandyBluetoothTest {

    private static final String A = "0123456789abcdef";
    private static final Set<String> WAHL = Collections.singleton(A);

    private static JSONObject antwort(String h, boolean da) throws Exception {
        return new JSONObject().put("ok", true).put("geraete", new JSONArray().put(new JSONObject().put("h", h).put("da", da)));
    }

    @Test
    public void kurzwertOhneAdresse() {
        String h = HandyBluetooth.kurzwert("02:00:00:aa:bb:cc");
        assertTrue(h.matches("[0-9a-f]{16}"));
        assertEquals("Groß/klein egal", h, HandyBluetooth.kurzwert("02:00:00:AA:BB:CC"));
        assertNotEquals(h, HandyBluetooth.kurzwert("02:00:00:AA:BB:CD"));
        assertEquals("", HandyBluetooth.kurzwert("quatsch"));
        assertEquals("", HandyBluetooth.kurzwert(null));
    }

    @Test
    public void dabeiKennt_unklar() throws Exception {
        assertEquals(Boolean.TRUE, HandyBluetooth.dabei(antwort(A, true), WAHL));
        assertEquals(Boolean.FALSE, HandyBluetooth.dabei(antwort(A, false), WAHL));
        assertNull("App antwortet nicht", HandyBluetooth.dabei(null, WAHL));
        assertNull("Bluetooth aus", HandyBluetooth.dabei(BleZaehlung.nicht(BleZaehlung.BT_AUS), WAHL));
        assertNull("Handy nicht mehr gekoppelt", HandyBluetooth.dabei(antwort("ffffffffffffffff", true), WAHL));
    }

    @Test
    public void kuerzlichVerbundenGiltNurImZeitraum() {
        String adr = "02:00:00:00:00:01";
        HandyBluetooth.verbunden(adr, 100_000);
        String h = HandyBluetooth.kurzwert(adr);
        assertTrue(HandyBluetooth.kuerzlich(h, 150_000, 60_000));
        assertFalse(HandyBluetooth.kuerzlich(h, 170_000, 60_000));
        assertFalse(HandyBluetooth.kuerzlich("anderes", 150_000, 60_000));
    }

    @Test
    public void befehlOhneFremdeEingaben() {
        assertTrue(HandyBluetooth.befehl(-5, false).endsWith(" --el seitMs 0"));
        assertTrue(HandyBluetooth.befehl(7, true).contains("--ez namen true"));
    }
}
