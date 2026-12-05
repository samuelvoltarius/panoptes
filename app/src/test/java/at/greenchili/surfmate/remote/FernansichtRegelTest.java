package at.greenchili.surfmate.remote;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** Fernansicht ganzes Display (05.12.): reine Regeln. */
public class FernansichtRegelTest {

    private static final String BR = FernansichtRegel.WEG_BRUECKE, TS = FernansichtRegel.WEG_TAILSCALE,
            DI = FernansichtRegel.WEG_DISPLAY, NE = FernansichtRegel.WEG_NETZ;

    @Test
    public void wegNachHerkunft() {
        assertEquals(BR, FernansichtRegel.weg(true, null, true, false, false, null));
        // tailscale serve --tcp mit PROXY-Kopf: Quelle im Tailnet
        assertEquals(TS, FernansichtRegel.weg(false, "100.101.102.103", true, false, false, null));
        assertEquals(NE, FernansichtRegel.weg(false, "192.168.1.20", true, false, false, null));
        // fremder Tunnel (Cloudflare, ngrok): nicht als verschlüsselt bis zum Auto belegt
        assertEquals(NE, FernansichtRegel.weg(false, null, true, false, false, null));
        // tailscaled (userspace) reicht über Loopback weiter
        assertEquals(TS, FernansichtRegel.weg(false, null, false, false, true, "127.0.0.1"));
        // echte Loopback-Verbindung = Autobildschirm
        assertEquals(DI, FernansichtRegel.weg(false, null, false, true, false, "127.0.0.1"));
        // Klartext im WLAN/Hotspot
        assertEquals(NE, FernansichtRegel.weg(false, null, false, false, false, "192.168.43.7"));
        assertEquals(TS, FernansichtRegel.weg(false, null, false, false, false, "100.64.0.1"));
    }

    @Test
    public void tailnetAdressen() {
        assertTrue(FernansichtRegel.tailnetAdresse("100.64.0.0"));
        assertTrue(FernansichtRegel.tailnetAdresse("100.127.255.255"));
        assertTrue(FernansichtRegel.tailnetAdresse("/100.80.1.2"));
        assertTrue(FernansichtRegel.tailnetAdresse("fd7a:115c:a1e0::1"));
        assertFalse(FernansichtRegel.tailnetAdresse("100.63.255.255"));
        assertFalse(FernansichtRegel.tailnetAdresse("100.128.0.1"));
        assertFalse(FernansichtRegel.tailnetAdresse("10.0.0.1"));
        assertFalse(FernansichtRegel.tailnetAdresse("100.64.0"));
        assertFalse(FernansichtRegel.tailnetAdresse("100.64.0.300"));
        assertFalse(FernansichtRegel.tailnetAdresse(null));
        assertFalse(FernansichtRegel.tailnetAdresse("fd00::1"));
    }

    @Test
    public void zugangNurBesitzerMitRechtUndVerschluesselt() {
        // Besitzer-Handy mit Recht über Brücke oder Tailscale: ja
        assertNull(FernansichtRegel.zugang(false, BR, true, "handy", true, true));
        assertNull(FernansichtRegel.zugang(false, TS, true, "handy", true, true));
        // Handy ohne Besitzer oder ohne Recht: nein
        assertEquals(FernansichtRegel.G_RECHT, FernansichtRegel.zugang(false, BR, true, "handy", false, true));
        assertEquals(FernansichtRegel.G_RECHT, FernansichtRegel.zugang(false, BR, true, "handy", true, false));
        // PC-Kopplung nie (trägt keine Display-Rechte); der PC kommt per vollem Login über Tailscale
        assertEquals(FernansichtRegel.G_RECHT, FernansichtRegel.zugang(false, BR, true, "pc", false, true));
        assertEquals(FernansichtRegel.G_RECHT, FernansichtRegel.zugang(false, BR, true, "pc", false, false));
        // Telegram-Browser und unbekannte Arten nie, auch mit Recht
        assertEquals(FernansichtRegel.G_RECHT, FernansichtRegel.zugang(false, BR, true, "web", true, true));
        assertEquals(FernansichtRegel.G_RECHT, FernansichtRegel.zugang(false, BR, true, null, true, true));
        // voller Login über Tailscale: ja (PIN/Passwort = Besitzer)
        assertNull(FernansichtRegel.zugang(false, TS, false, null, false, false));
        // Kopplungs-JWT (Cockpit, HA, Dienste): nie
        assertEquals(FernansichtRegel.G_KOPPLUNG, FernansichtRegel.zugang(true, BR, false, "cockpit", true, true));
        // Display selbst: nie; Klartext: nie
        assertEquals(FernansichtRegel.G_AM_DISPLAY, FernansichtRegel.zugang(false, DI, false, null, false, false));
        assertEquals(FernansichtRegel.G_UNVERSCHLUESSELT, FernansichtRegel.zugang(false, NE, true, "handy", true, true));
        assertEquals(FernansichtRegel.G_UNVERSCHLUESSELT, FernansichtRegel.zugang(false, NE, false, null, false, false));
        assertEquals(FernansichtRegel.G_UNVERSCHLUESSELT, FernansichtRegel.zugang(false, null, false, null, false, false));
    }

    @Test
    public void bedienenNurImSicherenStand() {
        assertTrue(FernansichtRegel.bedienbar(true, 0));
        assertTrue(FernansichtRegel.bedienbar(true, 0.5));
        assertFalse(FernansichtRegel.bedienbar(true, 3));
        assertFalse(FernansichtRegel.bedienbar(false, 0));
        // Tempo unbekannt zählt als Fahrt
        assertFalse(FernansichtRegel.bedienbar(true, Double.NaN));
        assertFalse(FernansichtRegel.bedienbar(true, -1));
    }

    @Test
    public void ablaufZeiten() {
        long t = 1_000_000L;
        assertNull(FernansichtRegel.ablauf(false, t, t, t + FernansichtRegel.BESTAETIGEN_MS));
        assertEquals(FernansichtRegel.ENDE_ABGELAUFEN, FernansichtRegel.ablauf(false, t, t, t + FernansichtRegel.BESTAETIGEN_MS + 1));
        assertNull(FernansichtRegel.ablauf(true, t, t + 10, t + 20));
        assertEquals(FernansichtRegel.ENDE_LEERLAUF, FernansichtRegel.ablauf(true, t, t, t + FernansichtRegel.LEERLAUF_MS + 1));
        long spaet = t + FernansichtRegel.HOECHSTENS_MS + 1;
        assertEquals(FernansichtRegel.ENDE_ZEIT, FernansichtRegel.ablauf(true, t, spaet - 5, spaet));
        // Uhr zurück: lieber beenden als ewig laufen
        assertEquals(FernansichtRegel.ENDE_LEERLAUF, FernansichtRegel.ablauf(true, t, t, t - 1));
        assertEquals(FernansichtRegel.ENDE_ABGELAUFEN, FernansichtRegel.ablauf(false, t, t, t - 1));
    }

    @Test
    public void bandVerschwindetOhneAuffrischen() {
        long t = 5_000_000L;
        assertTrue(FernansichtRegel.bandSichtbar(t, t + FernansichtRegel.BAND_OHNE_AUFFRISCHEN_MS));
        assertFalse(FernansichtRegel.bandSichtbar(t, t + FernansichtRegel.BAND_OHNE_AUFFRISCHEN_MS + 1));
        assertFalse(FernansichtRegel.bandSichtbar(0, t));
        assertFalse(FernansichtRegel.bandSichtbar(t, t - 1));
        assertTrue("auffrischen öfter als verschwinden",
                FernansichtRegel.BAND_AUFFRISCHEN_MS * 2 < FernansichtRegel.BAND_OHNE_AUFFRISCHEN_MS);
    }

    @Test
    public void bandbreiteBegrenzt() {
        FernansichtRegel.Bandbreite b = new FernansichtRegel.Bandbreite();
        long t = 10_000_000L;
        assertEquals(0, b.warten(t));
        b.verbuche(100_000, t);
        // höchstens 4 Bilder je Sekunde
        assertEquals(FernansichtRegel.MIN_ABSTAND_MS, b.warten(t));
        assertEquals(0, b.warten(t + FernansichtRegel.MIN_ABSTAND_MS));
        // Minutengrenze: nach 3 MB ist Schluss, bis das älteste Stück aus dem Fenster fällt
        long u = t;
        while (b.imFenster(u) < FernansichtRegel.BYTES_JE_MINUTE) {
            u += FernansichtRegel.MIN_ABSTAND_MS;
            assertEquals(0, b.warten(u));
            b.verbuche(200_000, u);
        }
        long w = b.warten(u + FernansichtRegel.MIN_ABSTAND_MS);
        assertTrue("wartet " + w, w > FernansichtRegel.MIN_ABSTAND_MS);
        assertTrue(w <= 60_000L);
        assertEquals(0, b.warten(u + 61_000L));
        assertTrue(b.gesamt() >= FernansichtRegel.BYTES_JE_MINUTE);
    }

    @Test
    public void bildGroesseUndQualitaetGeklemmt() {
        assertEquals(FernansichtRegel.BREITE_STANDARD, FernansichtRegel.breite(0));
        assertEquals(FernansichtRegel.BREITE_MAX, FernansichtRegel.breite(4000));
        assertEquals(FernansichtRegel.BREITE_MIN, FernansichtRegel.breite(10));
        assertEquals(FernansichtRegel.QUALITAET_STANDARD, FernansichtRegel.qualitaet(-3));
        assertEquals(FernansichtRegel.QUALITAET_MAX, FernansichtRegel.qualitaet(100));
        assertEquals(FernansichtRegel.QUALITAET_MIN, FernansichtRegel.qualitaet(1));
    }

    @Test
    public void eingabenGeprueft() {
        assertNull(FernansichtRegel.eingabeGueltig("tippen", 0.5, 0.5, Double.NaN, Double.NaN, "", ""));
        assertNull(FernansichtRegel.eingabeGueltig("halten", 0, 1, Double.NaN, Double.NaN, "", ""));
        assertNull(FernansichtRegel.eingabeGueltig("wischen", 0.1, 0.1, 0.9, 0.9, "", ""));
        assertNotNull(FernansichtRegel.eingabeGueltig("wischen", 0.1, 0.1, Double.NaN, 0.9, "", ""));
        assertNotNull(FernansichtRegel.eingabeGueltig("tippen", 1.2, 0.5, 0, 0, "", ""));
        assertNotNull(FernansichtRegel.eingabeGueltig("tippen", Double.NaN, 0.5, 0, 0, "", ""));
        assertNull(FernansichtRegel.eingabeGueltig("taste", 0, 0, 0, 0, "zurueck", ""));
        assertNotNull(FernansichtRegel.eingabeGueltig("taste", 0, 0, 0, 0, "power", ""));
        assertNull(FernansichtRegel.eingabeGueltig("text", 0, 0, 0, 0, "", "Grünstraße 5"));
        assertNotNull(FernansichtRegel.eingabeGueltig("text", 0, 0, 0, 0, "", ""));
        assertNotNull(FernansichtRegel.eingabeGueltig("text", 0, 0, 0, 0, "", "a\nb"));
        assertNotNull(FernansichtRegel.eingabeGueltig("text", 0, 0, 0, 0, "", new String(new char[201]).replace('\0', 'x')));
        assertNotNull(FernansichtRegel.eingabeGueltig("shell", 0, 0, 0, 0, "", ""));
    }

    @Test
    public void pixelImmerAufDemDisplay() {
        assertEquals(0, FernansichtRegel.pixel(0, 1920));
        assertEquals(1919, FernansichtRegel.pixel(1, 1920));
        assertEquals(960, FernansichtRegel.pixel(0.5, 1921));
        assertEquals(1079, FernansichtRegel.pixel(2, 1080));
    }

    @Test
    public void inputRueckfallOhneShell() {
        assertArrayEquals(new String[]{"input", "tap", "10", "20"},
                FernansichtRegel.inputBefehl("tippen", 10, 20, 0, 0, 0, null));
        assertArrayEquals(new String[]{"input", "swipe", "10", "20", "10", "20", "700"},
                FernansichtRegel.inputBefehl("halten", 10, 20, 0, 0, 0, null));
        assertArrayEquals(new String[]{"input", "swipe", "1", "2", "3", "4", "2000"},
                FernansichtRegel.inputBefehl("wischen", 1, 2, 3, 4, 99_999, null));
        assertArrayEquals(new String[]{"input", "keyevent", "4"}, FernansichtRegel.inputBefehl("taste", 0, 0, 0, 0, 0, "zurueck"));
        assertArrayEquals(new String[]{"input", "keyevent", "3"}, FernansichtRegel.inputBefehl("taste", 0, 0, 0, 0, 0, "start"));
        assertArrayEquals(new String[]{"input", "keyevent", "187"}, FernansichtRegel.inputBefehl("taste", 0, 0, 0, 0, 0, "uebersicht"));
        // Text nie über input (keine Umlaute, kein Einschleusen)
        assertNull(FernansichtRegel.inputBefehl("text", 0, 0, 0, 0, 0, null));
        assertNull(FernansichtRegel.inputBefehl("taste", 0, 0, 0, 0, 0, "power"));
    }

    @Test
    public void kennungen() {
        assertTrue(FernansichtRegel.griffGueltig("0123456789abcdef"));
        assertFalse(FernansichtRegel.griffGueltig("0123456789ABCDEF"));
        assertFalse(FernansichtRegel.griffGueltig("0123"));
        assertTrue(FernansichtRegel.kennungGueltig("0123456789abcdef0123456789abcdef"));
        assertFalse(FernansichtRegel.kennungGueltig(null));
    }
}
