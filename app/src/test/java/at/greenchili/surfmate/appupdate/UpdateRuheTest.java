package at.greenchili.surfmate.appupdate;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

import java.time.LocalDateTime;
import java.time.ZoneId;

/** 0.1.43.59: Ruhezeiten für Installationen von selbst. */
public class UpdateRuheTest {

    static final ZoneId WIEN = ZoneId.of("Europe/Vienna");

    static long um(String zeit) {
        return LocalDateTime.parse(zeit).atZone(WIEN).toInstant().toEpochMilli();
    }

    static String fenster(String hhmm, long neustart) {
        return UpdateRuhe.fenster(um("2026-12-27T" + hhmm), WIEN, neustart);
    }

    @Test
    public void festeZeitenMitGrenzen() {
        assertNull(fenster("01:44:59", -1));
        assertEquals("nacht", fenster("01:45:00", -1));
        assertEquals("der Fall vom Auto", "nacht", fenster("02:18:29", -1));
        assertEquals("nacht", fenster("03:15:59", -1));
        assertNull(fenster("03:16:00", -1));
        assertNull(fenster("21:59:59", -1));
        assertEquals("abend", fenster("22:00:00", -1));
        assertEquals("abend", fenster("22:20:00", -1));
        assertNull(fenster("22:21:00", -1));
        assertNull(fenster("12:00:00", -1));
    }

    @Test
    public void neustartPlusMinus45() {
        long n = 1_798_305_359L;   // am Auto gelesen: 26.12.2026 18:15:59
        assertEquals(um("2026-12-26T18:15:59"), n * 1000);
        assertNull(fenster("17:29:00", n));
        assertEquals("neustart", fenster("17:30:00", n));
        assertEquals("neustart", fenster("19:00:00", n));
        assertNull(fenster("19:01:00", n));
        assertEquals("feste Zeiten gelten weiter", "nacht", fenster("02:00:00", n));
    }

    @Test
    public void neustartUeberMitternacht() {
        long n = um("2026-12-26T23:50:00") / 1000;
        assertEquals("neustart", fenster("00:35:00", n));
        assertNull(fenster("00:36:00", n));
        assertEquals("neustart", fenster("23:05:00", n));
        n = um("2026-12-26T00:10:00") / 1000;
        assertEquals("neustart", fenster("23:25:00", n));
        assertNull(fenster("23:24:00", n));
    }

    @Test
    public void unlesbarerNeustart_nurFesteZeiten() {
        for (String s : new String[]{null, "", " ", "abc", "0", "-1", "123456789", "99999999999", "1798305359000", "1798305359x"}) {
            assertEquals(String.valueOf(s), -1, UpdateRuhe.neustartSek(s));
        }
        assertEquals(1_798_305_359L, UpdateRuhe.neustartSek(" 1798305359\n"));
        assertNull(fenster("18:15:00", UpdateRuhe.neustartSek("abc")));
        assertEquals("nacht", fenster("02:00:00", UpdateRuhe.neustartSek("abc")));
    }

    @Test
    public void nichtKurzVorherAnfangen() {
        assertNull(UpdateRuhe.sperre(um("2026-12-27T01:34:59"), WIEN, -1));
        assertEquals("nacht", UpdateRuhe.sperre(um("2026-12-27T01:35:00"), WIEN, -1));
        assertEquals("abend", UpdateRuhe.sperre(um("2026-12-27T21:55:00"), WIEN, -1));
        assertNull("ohne Zone keine Ruhezeit", UpdateRuhe.sperre(um("2026-12-27T02:00:00"), null, -1));
    }

    @Test
    public void freiAb() {
        long mittag = um("2026-12-27T12:00:30");
        assertEquals(mittag, UpdateRuhe.freiAb(mittag, WIEN, -1));
        assertEquals(um("2026-12-27T03:16:00"), UpdateRuhe.freiAb(um("2026-12-27T02:18:29"), WIEN, -1));
        // Neustart 03:26: direkt anschließend, also erst nach 04:11
        assertEquals(um("2026-12-27T04:12:00"),
                UpdateRuhe.freiAb(um("2026-12-27T02:18:29"), WIEN, um("2026-12-26T03:26:00") / 1000));
    }

    @Test
    public void sommerzeit() {
        // 28.03.2027: 02:00 → 03:00; nach der Uhr am Auto
        assertEquals("nacht", UpdateRuhe.fenster(um("2027-03-28T03:10:00"), WIEN, -1));
        assertEquals(um("2027-03-28T03:16:00"), UpdateRuhe.freiAb(um("2027-03-28T01:50:00"), WIEN, -1));
    }
}
