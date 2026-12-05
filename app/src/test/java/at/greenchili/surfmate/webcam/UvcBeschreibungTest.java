package at.greenchili.surfmate.webcam;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.List;

public class UvcBeschreibungTest {

    @Test
    public void typischeWebcamWirdGelesen() {
        UvcBeschreibung b = UvcBeschreibung.lesen(UvcTestDeskriptor.typisch());
        assertNotNull(b);
        assertTrue(b.brauchbar());
        assertEquals(0, b.vcInterface);
        assertEquals(1, b.vsInterface);
        assertEquals(0x0110, b.bcdUvc);
        List<UvcBeschreibung.Bildgroesse> g = b.groessen();
        assertEquals("H.264 bleibt draußen, MJPEG×2 + YUY2", 3, g.size());
        assertEquals(UvcBeschreibung.Format.MJPEG, g.get(0).format);
        assertEquals(640, g.get(0).breite);
        assertEquals(480, g.get(0).hoehe);
        assertArrayEquals(new long[]{333333, 666666, 1000000}, g.get(0).intervalle);
        assertEquals(1280, g.get(1).breite);
        assertEquals(UvcBeschreibung.Format.YUY2, g.get(2).format);
        assertEquals(2, g.get(2).formatIndex);
        List<UvcBeschreibung.Alternative> a = b.alternativen();
        assertEquals(2, a.size());
        assertTrue(a.get(0).isochron);
        assertEquals(512, a.get(0).paketBytes);
        assertEquals("0x1400 = 1024 × 3 Transaktionen", 3072, a.get(1).paketBytes);
        assertEquals(1024, a.get(1).rohPaketBytes);
        assertEquals(0x81, a.get(1).endpunkt);
    }

    @Test
    public void ohneVideoInterfaceNull() {
        byte[] stick = new UvcTestDeskriptor().geraet().konfig()
                .b(9, 0x04, 0, 0, 2, 0x08, 0x06, 0x50, 0)   // Massenspeicher
                .endpunkt(0x81, 0x02, 512).endpunkt(0x02, 0x02, 512).bytes();
        assertNull(UvcBeschreibung.lesen(stick));
        assertNull(UvcBeschreibung.lesen(null));
        assertNull(UvcBeschreibung.lesen(new byte[1]));
    }

    @Test
    public void kaputteLaengeBrichtRuhigAb() {
        byte[] t = UvcTestDeskriptor.typisch();
        byte[] kurz = java.util.Arrays.copyOf(t, t.length - 3);   // letzter Endpunkt abgeschnitten
        UvcBeschreibung b = UvcBeschreibung.lesen(kurz);
        assertNotNull(b);
        assertEquals(1, b.alternativen().size());
        byte[] null0 = t.clone();
        null0[18] = 0;   // Länge 0 der Konfiguration: sofort Schluss, kein Endlos-Lauf
        assertNull(UvcBeschreibung.lesen(null0));
    }

    @Test
    public void bulkKameraUndKontinuierlicheIntervalle() {
        byte[] r = new UvcTestDeskriptor().geraet().konfig()
                .iface(0, 0, 0, 1).vcHeader(0x0100)
                .iface(1, 0, 1, 2).vsInputHeader()
                .yuy2Format(1, 1).frameKontinuierlich(0x05, 1, 320, 240, 333333, 2000000, 333333)
                .endpunkt(0x82, 0x02, 512)
                .bytes();
        UvcBeschreibung b = UvcBeschreibung.lesen(r);
        assertNotNull(b);
        assertTrue(b.brauchbar());
        assertTrue(b.groessen().get(0).kontinuierlich());
        assertEquals(2000000, b.groessen().get(0).maxIntervall);
        assertFalse(b.alternativen().get(0).isochron);
        assertEquals(0, b.alternativen().get(0).alt);
    }

    @Test
    public void superSpeedBegleiterZaehlt() {
        byte[] r = new UvcTestDeskriptor().geraet().konfig()
                .iface(0, 0, 0, 1).vcHeader(0x0150)
                .iface(1, 0, 0, 2).vsInputHeader().mjpegFormat(1, 1).frame(0x07, 1, 1920, 1080, 4147200, 333333)
                .iface(1, 1, 1, 2).endpunkt(0x81, 0x05, 1024).ssBegleiter(24576)
                .bytes();
        UvcBeschreibung b = UvcBeschreibung.lesen(r);
        assertEquals(24576, b.alternativen().get(0).paketBytes);
        assertEquals(48, UvcSteuerung.laenge(b.bcdUvc));
    }

    @Test
    public void videoGeraetErkennung() {
        assertTrue(UvcBeschreibung.istVideoGeraet(0x0E, null));
        assertTrue(UvcBeschreibung.istVideoGeraet(0xEF, new int[]{0x0E, 0x0E, 0x01}));
        assertFalse(UvcBeschreibung.istVideoGeraet(0x00, new int[]{0x08}));
        assertFalse(UvcBeschreibung.istVideoGeraet(0x00, null));
    }
}
