package at.greenchili.surfmate.webcam;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

public class UvcNutzlastTest {

    private final List<byte[]> bilder = new ArrayList<>();

    private static byte[] paket(int bits, int... daten) {
        byte[] p = new byte[2 + daten.length];
        p[0] = 2;
        p[1] = (byte) bits;
        for (int i = 0; i < daten.length; i++) p[2 + i] = (byte) daten[i];
        return p;
    }

    private UvcNutzlast mjpeg(int max) {
        return new UvcNutzlast(max, UvcBeschreibung.Format.MJPEG, 640, 480, bilder::add);
    }

    private static void rein(UvcNutzlast n, byte[] p) { n.paket(p, 0, p.length); }

    @Test
    public void bildEndetMitEof() {
        UvcNutzlast n = mjpeg(1000);
        rein(n, paket(0x00, 0xFF, 0xD8, 1, 2));
        rein(n, paket(0x00));                    // Füllpaket nur mit Kopf
        rein(n, paket(0x02, 3, 0xFF, 0xD9));      // EOF
        assertEquals(1, bilder.size());
        assertArrayEquals(new byte[]{(byte) 0xFF, (byte) 0xD8, 1, 2, 3, (byte) 0xFF, (byte) 0xD9}, bilder.get(0));
    }

    @Test
    public void bildEndetMitFidWechsel() {
        UvcNutzlast n = mjpeg(1000);
        rein(n, paket(0x00, 0xFF, 0xD8, 9, 8));
        rein(n, paket(0x01, 0xFF, 0xD8, 7, 6));   // FID kippt: erstes Bild fertig
        assertEquals(1, bilder.size());
        assertEquals(4, bilder.get(0).length);
        rein(n, paket(0x03));                  // EOF des zweiten
        assertEquals(2, bilder.size());
    }

    @Test
    public void fehlerbitVerwirft() {
        UvcNutzlast n = mjpeg(1000);
        rein(n, paket(0x40, 0xFF, 0xD8, 1));
        rein(n, paket(0x02, 2));
        assertEquals(0, bilder.size());
        assertEquals(1, n.verworfen);
        rein(n, paket(0x01, 0xFF, 0xD8, 5));
        rein(n, paket(0x03, 6));
        assertEquals("nach dem Fehler wieder gut", 1, bilder.size());
    }

    @Test
    public void ueberlaengeVerwirft() {
        UvcNutzlast n = mjpeg(1);   // Puffer mindestens 1024
        byte[] gross = new byte[1100];
        gross[0] = 2;
        gross[2] = (byte) 0xFF;
        gross[3] = (byte) 0xD8;
        rein(n, gross);
        rein(n, paket(0x02, 1));
        assertEquals(0, bilder.size());
        assertEquals(1, n.verworfen);
    }

    @Test
    public void keinJpegVerworfen() {
        UvcNutzlast n = mjpeg(1000);
        rein(n, paket(0x02, 1, 2, 3, 4));
        assertEquals(0, bilder.size());
    }

    @Test
    public void ungueltigerKopfIgnoriert() {
        UvcNutzlast n = mjpeg(1000);
        n.paket(new byte[]{9, 0, 1}, 0, 3);    // Kopflänge > Paket
        n.paket(new byte[]{1, 0, 1}, 0, 3);    // Kopflänge < 2
        n.paket(new byte[]{2}, 0, 1);
        n.paket(null, 0, 0);
        assertEquals(0, bilder.size());
        assertEquals(0, n.verworfen);
    }

    @Test
    public void yuy2MussGenauPassen() {
        UvcNutzlast n = new UvcNutzlast(0, UvcBeschreibung.Format.YUY2, 2, 2, bilder::add);
        rein(n, paket(0x02, 1, 2, 3, 4, 5, 6, 7, 8));   // 2×2×2 = 8
        rein(n, paket(0x03, 1, 2, 3));                  // zu kurz
        assertEquals(1, bilder.size());
        assertEquals(8, bilder.get(0).length);
        assertEquals(1, n.verworfen);
    }

    @Test
    public void versatzImPuffer() {
        UvcNutzlast n = mjpeg(1000);
        byte[] gross = new byte[10];
        gross[3] = 2;
        gross[4] = 0x02;
        gross[5] = (byte) 0xFF;
        gross[6] = (byte) 0xD8;
        gross[7] = 1;
        gross[8] = 2;
        n.paket(gross, 3, 6);
        assertEquals(1, bilder.size());
        assertEquals(4, bilder.get(0).length);
    }
}
