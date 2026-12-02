package at.greenchili.surfmate.byd.cloud;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;

/** 0.1.43.25 Punkt 8: nur https unter byd.auto, nur echte Bilder, Größe begrenzt. Kein Netz. */
public class FahrzeugBildTest {

    @Test
    public void nurHttpsUnterBydAuto() {
        assertTrue(FahrzeugBild.urlErlaubt("https://yunservice-storage-eu-gcp.byd.auto/autoPic/prod/x_0.png"));
        assertTrue(FahrzeugBild.urlErlaubt("https://byd.auto/a.png"));
        assertFalse(FahrzeugBild.urlErlaubt("http://yunservice-storage-eu-gcp.byd.auto/a.png"));
        assertFalse(FahrzeugBild.urlErlaubt("https://byd.auto.example.com/a.png"));
        assertFalse(FahrzeugBild.urlErlaubt("https://evilbyd.auto/a.png"));
        assertFalse(FahrzeugBild.urlErlaubt("https://user@x.byd.auto/a.png"));
        assertFalse(FahrzeugBild.urlErlaubt("https://x.byd.auto:8443/a.png"));
        assertFalse(FahrzeugBild.urlErlaubt("file:///etc/passwd"));
        assertFalse(FahrzeugBild.urlErlaubt(""));
        assertFalse(FahrzeugBild.urlErlaubt(null));
    }

    @Test
    public void bildArtAmKopf() {
        byte[] png = {(byte) 0x89, 'P', 'N', 'G', 13, 10, 26, 10, 0, 0, 0, 13};
        byte[] jpg = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 0, 0, 0, 0, 0, 0, 0, 0};
        byte[] webp = {'R', 'I', 'F', 'F', 0, 0, 0, 0, 'W', 'E', 'B', 'P'};
        assertEquals("image/png", FahrzeugBild.bildArt(png));
        assertEquals("image/jpeg", FahrzeugBild.bildArt(jpg));
        assertEquals("image/webp", FahrzeugBild.bildArt(webp));
        assertNull(FahrzeugBild.bildArt("<html>hallo</html>".getBytes()));
        assertNull(FahrzeugBild.bildArt(new byte[3]));
        assertNull(FahrzeugBild.bildArt(null));
    }

    @Test(expected = IOException.class)
    public void lesenBegrenzt_zuGross() throws Exception {
        FahrzeugBild.lesenBegrenzt(new ByteArrayInputStream(new byte[2000]), 1000);
    }

    @Test
    public void lesenBegrenzt_passt() throws Exception {
        assertEquals(1000, FahrzeugBild.lesenBegrenzt(new ByteArrayInputStream(new byte[1000]), 1000).length);
    }

    @Test(expected = IOException.class)
    public void ladenVerweigertFremdeAdresseOhneNetz() throws Exception {
        FahrzeugBild.laden("https://example.com/a.png");
    }
}
