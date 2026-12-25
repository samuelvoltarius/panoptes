package at.greenchili.surfmate.geo;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

/** 0.1.43.51: GPS-Stempel nach dem Tiefschlaf. */
public class GpsZeitTest {

    private static final long H = 3_600_000L;
    private static final long WELT = 1_800_000_000_000L;
    /** 10 h seit dem Einschalten, davon 8 h geschlafen. */
    private static final long START = 10 * H, SCHLAF = 8 * H;

    private static long rechne(String anbieter, long stempel, long weltzeit) {
        return GpsZeit.seitStart(anbieter, stempel, weltzeit, START, SCHLAF, WELT);
    }

    @Test
    public void frischerFixMitWachzeitWirdUmgerechnet() {
        assertEquals(START - 500, rechne("gps", START - SCHLAF - 500, WELT - 500));
        assertEquals("nie in der Zukunft", START, rechne("gps", START - SCHLAF + 1_000, WELT));
    }

    @Test
    public void richtigerStempelBleibt() {
        assertEquals(START - 500, rechne("gps", START - 500, WELT - 500));
        assertEquals(START - 25_000, rechne("gps", START - 25_000, WELT - 25_000));
    }

    @Test
    public void alterFixBleibtAlt() {
        // letzter Ort vor dem Schlaf, richtiger Stempel: 8 h alt; als Wachzeit gelesen sähe er frisch aus
        long vorher = START - SCHLAF - 5_000;
        assertEquals(vorher, rechne("gps", vorher, WELT - SCHLAF - 5_000));
        // Wachzeit-Stempel von vor dem Schlaf: Weltzeit sagt alt
        assertEquals(vorher, rechne("gps", vorher, WELT - SCHLAF));
    }

    @Test
    public void ohneBelegUnveraendert() {
        long s = START - SCHLAF - 500;
        assertEquals("Netz-Ort", s, rechne("network", s, WELT - 500));
        assertEquals(s, rechne(null, s, WELT - 500));
        assertEquals("keine Weltzeit", s, rechne("gps", s, 0));
        assertEquals("Geräteuhr falsch", s, rechne("gps", s, WELT + 40 * 24 * H));
        assertEquals("Alter widersprechen sich", s, rechne("gps", s, WELT - 20_000));
        assertEquals("kein Stempel", 0, rechne("gps", 0, WELT));
        assertEquals("kaum geschlafen", 100_000,
                GpsZeit.seitStart("gps", 100_000, WELT, 130_000, 30_000, WELT));
    }

    @Test
    public void schlafZaehltOhneZittern() {
        assertEquals(500, GpsZeit.schlaf(-1, 500));
        assertEquals(0, GpsZeit.schlaf(-1, -1));
        assertEquals(500, GpsZeit.schlaf(500, 501));
        assertEquals(500, GpsZeit.schlaf(500, -3));
        assertEquals(SCHLAF, GpsZeit.schlaf(500, SCHLAF));
    }
}
