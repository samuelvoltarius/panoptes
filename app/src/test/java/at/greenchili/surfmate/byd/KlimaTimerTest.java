package at.greenchili.surfmate.byd;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import at.greenchili.surfmate.byd.routing.VehicleCommandRouter;
import at.greenchili.surfmate.byd.routing.VehicleCommandRouter.CommandResult;
import at.greenchili.surfmate.byd.routing.VehicleCommandRouter.VehicleCommand;

import org.json.JSONObject;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.TimeZone;

/**
 * 0.1.43.25 (03.12.: „Klima aus geht ja eh automatisch über den Timer der Cloud“): gesperrtes Klima-Aus während
 * einer Fern-Sitzung → Hinweis „geht um HH:MM von selbst aus“, kein Fehler, kein Wiederholversuch; Restlaufzeit im Knopf.
 * Das Tor selbst bleibt unverändert (CloudGateAbschaltenTest).
 */
public class KlimaTimerTest {

    private static final TimeZone UTC = TimeZone.getTimeZone("UTC");
    // 2027-01-15 23:32:00 UTC
    private static final long START = 1_800_055_920_000L - (1_800_055_920_000L % 60_000L);

    private static JSONObject fern(long start, int minuten, long jetzt) {
        return FernKlima.json(FernKlima.Sitzung.neu(start, minuten, 20), jetzt);
    }

    @Test
    public void timerMitUhrzeitUndRest() throws Exception {
        long jetzt = START + 4 * 60_000L;
        JSONObject t = FernKlima.timer(fern(START, 10, jetzt), jetzt, UTC);
        java.text.SimpleDateFormat f = new java.text.SimpleDateFormat("HH:mm");
        f.setTimeZone(UTC);
        assertEquals(f.format(new java.util.Date(START + 10 * 60_000L)), t.getString("uhrzeit"));
        assertEquals(6, t.getLong("restMinuten"));
        assertTrue(t.getString("text").contains(t.getString("uhrzeit")));
        assertTrue(t.getString("restText").contains("6"));
        assertNull("abgelaufen: kein Timer", FernKlima.timer(fern(START, 10, START + 11 * 60_000L), START + 11 * 60_000L, UTC));
        assertNull(FernKlima.timer(null, jetzt, UTC));
    }

    @Test
    public void stoppKnopfZeigtRestlaufzeit() throws Exception {
        long jetzt = START + 4 * 60_000L;
        KlimaLaeuft.Ergebnis unbekannt = KlimaLaeuft.bewerte(false, 0, -1, -1, true);
        JSONObject s = StoppKnopf.json(unbekannt, fern(START, 10, jetzt), false, null, jetzt);
        assertTrue(s.getBoolean("zeigen"));
        assertEquals(6, s.getLong("restMinuten"));
        assertTrue(s.has("restText"));
        // belegtes Aus: kein Rest, kein Knopf
        JSONObject aus = StoppKnopf.json(KlimaLaeuft.bewerte(false, 0, 2, 1000, true), fern(START, 10, jetzt), false, null, jetzt);
        assertFalse(aus.has("restMinuten"));
        assertFalse(aus.getBoolean("zeigen"));
    }

    @Test
    public void gesperrtesCloseairImKnopf_hinweisMitUhrzeit_keinWiederholversuch() throws Exception {
        final List<String> befehle = new ArrayList<>();
        final long jetzt = System.currentTimeMillis();
        final JSONObject f = fern(jetzt - 4 * 60_000L, 10, jetzt);
        VorheizenEntfrosten v = new VorheizenEntfrosten(new VorheizenEntfrosten.Umgebung() {
            @Override public CommandResult ausfuehren(VehicleCommand cmd) {
                befehle.add(cmd.name());
                if (cmd instanceof VehicleCommandRouter.ClimateRemoteOffCommand) {
                    return CommandResult.blocked("Zustand des Autos veraltet – Cloud-Befehl gesperrt.");
                }
                return CommandResult.success(VehicleCommandRouter.Path.SDK, "ok", 1);
            }
            @Override public void spaeter(long ms, Runnable r) { }
            @Override public JSONObject fern() { return f; }
        });
        JSONObject r = v.stoppen();
        assertTrue("kein Fehler", r.getBoolean("ok"));
        assertFalse(r.getBoolean("gesendet"));
        assertTrue(r.getJSONObject("timer").has("uhrzeit"));
        assertTrue(r.getString("text").contains(r.getJSONObject("timer").getString("uhrzeit")));
        assertEquals("genau ein CLOSEAIR-Versuch", 1, befehle.stream().filter("climate-remote-off"::equals).count());
    }
}
