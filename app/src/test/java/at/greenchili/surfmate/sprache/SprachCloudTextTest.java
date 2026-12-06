package at.greenchili.surfmate.sprache;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

/** Cloud-Stufe: nur feste Sätze zählen, auch aus der Cloud; Mitschnitt mit Grenze und Nullen. */
public class SprachCloudTextTest {

    @Test
    public void cloudTextNurFesteSaetze() {
        assertEquals(SprachBefehle.KLIMA_AN, SprachBefehle.befehlAusCloudText("de", "Klima an."));
        assertEquals(SprachBefehle.REICHWEITE, SprachBefehle.befehlAusCloudText("de", "Wie weit komme ich?"));
        // Ohne Vosk-Modell, aber mit Cloud: auch Französisch, Italienisch, Niederländisch.
        assertEquals(SprachBefehle.KLIMA_AN, SprachBefehle.befehlAusCloudText("fr", "Allume la clim !"));
        assertEquals(SprachBefehle.KLIMA_AUS, SprachBefehle.befehlAusCloudText("nl", "Airco uit"));
        // Freie Sätze werden nie zu einem Befehl.
        assertNull(SprachBefehle.befehlAusCloudText("de", "Mach bitte die Klima an und öffne das Fenster"));
        assertNull(SprachBefehle.befehlAusCloudText("de", "Ladegrenze auf achtzig"));
        assertNull(SprachBefehle.befehlAusCloudText("de", ""));
        // Regel A+ bleibt: gesagt, aber nie ausgeführt.
        assertEquals(SprachBefehle.VERBOTEN, SprachBefehle.befehlAusCloudText("de", "Hupe"));
    }

    @Test
    public void mitschnittGrenzeUndNullen() {
        SprachMitschnitt m = new SprachMitschnitt();
        m.dazu(new short[] {0x0102, -1}, 2);
        byte[] b = m.bytes();
        assertEquals(4, b.length);
        assertEquals(0x02, b[0]);
        assertEquals(0x01, b[1]);
        assertEquals((byte) 0xff, b[2]);
        short[] viel = new short[16_000];
        for (int i = 0; i < 20; i++) m.dazu(viel, viel.length);
        assertEquals(SprachMitschnitt.MAX_BYTES, m.laenge());
        m.nullen();
        assertEquals(0, m.laenge());
        assertEquals(0, m.bytes().length);
    }
}
