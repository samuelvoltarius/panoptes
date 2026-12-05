package at.greenchili.surfmate.webcam;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class UvcAuswahlTest {

    private final UvcBeschreibung typisch = UvcBeschreibung.lesen(UvcTestDeskriptor.typisch());

    @Test
    public void stufeNiedrigNimmtMjpeg640() {
        int[] g = UvcAuswahl.grenze("niedrig");
        UvcAuswahl.Wahl w = UvcAuswahl.waehle(typisch, g[0], g[1], 10);
        assertEquals(UvcBeschreibung.Format.MJPEG, w.groesse.format);
        assertEquals(640, w.groesse.breite);
        assertEquals("10 fps: genau 1 000 000 × 100 ns", 1000000, w.intervall);
        assertEquals(10, w.fps());
    }

    @Test
    public void stufeMittelNimmtMjpeg720() {
        int[] g = UvcAuswahl.grenze("mittel");
        UvcAuswahl.Wahl w = UvcAuswahl.waehle(typisch, g[0], g[1], 10);
        assertEquals(1280, w.groesse.breite);
        assertEquals("nur 30 und 15 fps da: das langsamste, nie schneller als nötig", 666666, w.intervall);
    }

    @Test
    public void unbekannteStufeIstNiedrig() {
        assertEquals(640, UvcAuswahl.grenze(null)[0]);
        assertEquals(640, UvcAuswahl.grenze("quatsch")[0]);
        assertEquals(1920, UvcAuswahl.grenze("hoch")[0]);
    }

    @Test
    public void yuy2HoechstensVga() {
        byte[] r = new UvcTestDeskriptor().geraet().konfig()
                .iface(0, 0, 0, 1).vcHeader(0x0100)
                .iface(1, 0, 0, 2).vsInputHeader().yuy2Format(1, 2)
                .frame(0x05, 1, 1280, 720, 1843200, 1000000)
                .frame(0x05, 2, 640, 480, 614400, 333333, 1000000)
                .iface(1, 1, 1, 2).endpunkt(0x81, 0x05, 1024).bytes();
        UvcBeschreibung b = UvcBeschreibung.lesen(r);
        int[] g = UvcAuswahl.grenze("hoch");
        UvcAuswahl.Wahl w = UvcAuswahl.waehle(b, g[0], g[1], 10);
        assertEquals(UvcBeschreibung.Format.YUY2, w.groesse.format);
        assertEquals(640, w.groesse.breite);
    }

    @Test
    public void nichtsPasstDannKleinste() {
        UvcAuswahl.Wahl w = UvcAuswahl.waehle(typisch, 320, 240, 5);
        assertEquals(UvcBeschreibung.Format.MJPEG, w.groesse.format);
        assertEquals(640, w.groesse.breite);
        assertNull(UvcAuswahl.waehle(null, 640, 480, 10));
    }

    @Test
    public void kontinuierlichAufSchrittGerundet() {
        byte[] r = new UvcTestDeskriptor().geraet().konfig()
                .iface(0, 0, 0, 1).vcHeader(0x0100)
                .iface(1, 0, 1, 2).vsInputHeader()
                .yuy2Format(1, 1).frameKontinuierlich(0x05, 1, 320, 240, 333333, 2000000, 333333)
                .endpunkt(0x82, 0x02, 512).bytes();
        UvcBeschreibung.Bildgroesse g = UvcBeschreibung.lesen(r).groessen().get(0);
        assertEquals("Ziel 10 fps = 1 000 000, aufgerundet auf 333333 + 3 × 333333", 1333332,
                UvcAuswahl.intervall(g, 10));
        assertEquals("schneller als min geht nicht", 333333, UvcAuswahl.intervall(g, 60));
        assertEquals("langsamer als max geht nicht", 2000000, UvcAuswahl.intervall(g, 1));
    }

    @Test
    public void alternativeKleinsteDieReicht() {
        assertEquals(3072, UvcAuswahl.alternative(typisch.alternativen(), 1000).paketBytes);
        assertEquals(512, UvcAuswahl.alternative(typisch.alternativen(), 400).paketBytes);
        assertEquals("reicht keine: die größte", 3072, UvcAuswahl.alternative(typisch.alternativen(), 9000).paketBytes);
        assertNull(UvcAuswahl.alternative(java.util.Collections.emptyList(), 1));
    }

    @Test
    public void bulkGewinnt() {
        byte[] r = new UvcTestDeskriptor().geraet().konfig()
                .iface(0, 0, 0, 1).vcHeader(0x0100)
                .iface(1, 0, 1, 2).vsInputHeader().mjpegFormat(1, 1).frame(0x07, 1, 640, 480, 614400, 333333)
                .endpunkt(0x82, 0x02, 512).bytes();
        UvcBeschreibung.Alternative a = UvcAuswahl.alternative(UvcBeschreibung.lesen(r).alternativen(), 100000);
        assertFalse(a.isochron);
        assertTrue(a.alt == 0);
    }

    @Test
    public void probeBlock() {
        byte[] p = UvcSteuerung.probe(34, 1, 2, 1000000);
        assertEquals(34, p.length);
        assertEquals(1, p[0]);
        assertEquals(1, p[2]);
        assertEquals(2, p[3]);
        assertEquals(1000000, UvcBeschreibung.u32(p, 4));
        assertEquals(26, UvcSteuerung.laenge(0x0100));
        assertEquals(34, UvcSteuerung.laenge(0x0110));
        assertEquals(0x0100, UvcSteuerung.wert(UvcSteuerung.VS_PROBE));
        assertEquals(0x0200, UvcSteuerung.wert(UvcSteuerung.VS_COMMIT));
        UvcSteuerung.schreibe32(p, 18, 614400);
        UvcSteuerung.schreibe32(p, 22, 3072);
        UvcSteuerung.Antwort a = UvcSteuerung.lesen(p, 34);
        assertEquals(614400, a.maxBildBytes);
        assertEquals(3072, a.maxNutzlast);
        assertNull(UvcSteuerung.lesen(p, 10));
        assertNull(UvcSteuerung.lesen(p, -1));
    }
}
