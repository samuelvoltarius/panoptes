package at.greenchili.surfmate.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import at.greenchili.surfmate.byd.FernKlima;

import org.json.JSONObject;
import org.junit.Test;

/** 0.1.43.25: Handy klima_aus / heizen_stoppen – gesperrtes Aus bei laufender Fern-Sitzung ist ein Timer-Hinweis. */
public class HandyKlimaTimerTest {

    @Test
    public void gesperrtMitFernSitzung_hinweisStattFehler() throws Exception {
        long jetzt = System.currentTimeMillis();
        JSONObject fern = FernKlima.json(FernKlima.Sitzung.neu(jetzt - 4 * 60_000L, 10, 20), jetzt);
        JSONObject gesperrt = new JSONObject().put("ok", false).put("fehler", "cloud_gate_state_stale");
        JSONObject r = HandyApiHandler.timerStattFehler(gesperrt, fern, jetzt);
        assertTrue(r.getBoolean("ok"));
        assertFalse(r.getBoolean("gesendet"));
        assertEquals("cloud_gate_state_stale", r.getString("gesperrt"));
        assertEquals(6, r.getJSONObject("timer").getLong("restMinuten"));
        assertTrue(r.getString("text").contains(r.getJSONObject("timer").getString("uhrzeit")));
    }

    @Test
    public void ohneFernSitzungBleibtDerFehler_erfolgUnveraendert() throws Exception {
        long jetzt = System.currentTimeMillis();
        JSONObject gesperrt = new JSONObject().put("ok", false).put("fehler", "cloud_gate_car_on");
        assertSame(gesperrt, HandyApiHandler.timerStattFehler(gesperrt, null, jetzt));
        JSONObject abgelaufen = FernKlima.json(FernKlima.Sitzung.neu(jetzt - 20 * 60_000L, 10, 20), jetzt);
        assertSame(gesperrt, HandyApiHandler.timerStattFehler(gesperrt, abgelaufen, jetzt));
        JSONObject ok = new JSONObject().put("ok", true);
        assertSame(ok, HandyApiHandler.timerStattFehler(ok, null, jetzt));
    }
}
