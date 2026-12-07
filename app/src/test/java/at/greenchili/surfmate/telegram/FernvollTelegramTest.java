package at.greenchili.surfmate.telegram;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** 0.1.43.36 Fern-Vollzugriff einfach: Telegram [Ja, ich]/[Nein] statt drei Zahlen, Herkunft ohne fremden Text. */
public class FernvollTelegramTest {

    @Test
    public void jaNeinKnoepfe() {
        String ja = AnmeldungsKnopf.datenVoll("0123456789abcdef", true);
        String nein = AnmeldungsKnopf.datenVoll("0123456789abcdef", false);
        assertTrue(ja.length() <= 64);
        assertArrayEquals(new String[]{"0123456789abcdef", "vj"}, AnmeldungsKnopf.lies(ja));
        assertArrayEquals(new String[]{"0123456789abcdef", "vn"}, AnmeldungsKnopf.lies(nein));
        assertTrue(AnmeldungsKnopf.erlauben("vj"));
        assertFalse(AnmeldungsKnopf.erlauben("vn"));
        assertTrue(AnmeldungsKnopf.voll("vn"));
        assertFalse(AnmeldungsKnopf.voll("j"));
        assertEquals("/api/telegram-anmeldung/0123456789abcdef/erlauben", AnmeldungsKnopf.pfad("0123456789abcdef", "vj"));
        assertEquals("/api/telegram-anmeldung/0123456789abcdef/ablehnen", AnmeldungsKnopf.pfad("0123456789abcdef", "vn"));
        assertNull("alte Zahl-Knöpfe gelten nicht mehr", AnmeldungsKnopf.lies("ta:0123456789abcdef:z42"));
        assertEquals("fernvoll.erlaubt", AnmeldungsKnopf.ergebnisSchluesselVoll(200, true));
        assertEquals("Nein → Warnung", "fernvoll.abgelehnt", AnmeldungsKnopf.ergebnisSchluesselVoll(200, false));
        assertEquals("kopplung.abgelaufen", AnmeldungsKnopf.ergebnisSchluesselVoll(410, true));
        // normale Anmeldung unverändert
        assertEquals("anmeldung.erlaubt", AnmeldungsKnopf.ergebnisSchluessel(200, true));
    }

    @Test
    public void herkunftNurFesteWoerter() {
        java.util.function.Function<String, String> tr = k -> "<" + k + ">";
        assertEquals("<fernvoll.art_pc>, Windows, Chrome", FernvollHerkunft.text("pc", "Windows", "Chrome", tr));
        assertEquals("<fernvoll.art_handy>, Android, Samsung Internet",
                FernvollHerkunft.text("handy", "Android", "Samsung Internet", tr));
        assertEquals("<fernvoll.art_unbekannt>", FernvollHerkunft.text("*x*", "[a](b)", "10.0.0.1", tr));
        assertEquals("12:05", FernvollHerkunft.zeit("12:05"));
        assertEquals("", FernvollHerkunft.zeit("12:05 *"));
    }
}
