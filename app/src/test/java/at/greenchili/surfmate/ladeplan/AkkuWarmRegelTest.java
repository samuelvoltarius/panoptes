package at.greenchili.surfmate.ladeplan;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import at.greenchili.surfmate.byd.BydVehicleData;

import org.json.JSONObject;
import org.junit.Test;

/** 0.1.43.57 „Akku warm zur Abfahrt“: reine Entscheidung, auch bei fehlenden, veralteten und springenden Werten. */
public class AkkuWarmRegelTest {

    static final long T0 = 1_800_000_000_000L;
    static final double NAN = Double.NaN;

    static AkkuWarmRegel.Lage lage(Boolean an, double temp, double soc, Boolean kabel) {
        AkkuWarmRegel.Lage l = new AkkuWarmRegel.Lage();
        l.autoAn = an;
        l.tempC = temp;
        l.soc = soc;
        l.kabel = kabel;
        return l;
    }

    static String start(Boolean an, double temp, double soc, Boolean kabel) {
        return AkkuWarmRegel.start(lage(an, temp, soc, kabel), 10, 50);
    }

    @Test
    public void startNurWennAllesBelegtIst() {
        assertEquals("start", start(false, 3, 30, true));
        assertEquals("start", start(false, 3, 50, false));
        assertEquals("zustand_unklar", start(null, 3, 80, true));
        assertEquals("auto_an", start(true, 3, 80, true));
        assertEquals("temperatur_unbekannt", start(false, NAN, 80, true));
        assertEquals("warm_genug", start(false, 10, 80, true));
        assertEquals("start", start(false, 9.9, 80, true));
    }

    @Test
    public void ohneKabelGiltDieUntergrenze() {
        assertEquals("akku_niedrig", start(false, 3, 49, false));
        assertEquals("Kabel unbekannt zählt nicht als Kabel", "akku_niedrig", start(false, 3, 49, null));
        assertEquals("akku_unbekannt", start(false, 3, NAN, false));
        assertEquals("am Kabel reicht unbekannter Akkustand", "start", start(false, 3, NAN, true));
        assertEquals("auch am Kabel nie unter 20 %", "akku_niedrig", start(false, 3, 19, true));
        assertEquals("kein_kabel", AkkuWarmRegel.start(lage(false, 3, 90, false), 10, 0));
        assertEquals("kein_kabel", AkkuWarmRegel.start(lage(false, 3, 90, null), 10, 0));
        assertEquals("start", AkkuWarmRegel.start(lage(false, 3, 90, true), 10, 0));
    }

    @Test
    public void ende() {
        assertNull(AkkuWarmRegel.ende(lage(false, 5, 60, false), true, 50, T0 + 1, T0));
        assertEquals("abfahrt", AkkuWarmRegel.ende(lage(false, 5, 60, false), true, 50, T0, T0));
        assertEquals("abgeschaltet", AkkuWarmRegel.ende(lage(false, 5, 60, false), false, 50, T0 + 1, T0));
        assertEquals("warm", AkkuWarmRegel.ende(lage(false, 20, 60, true), true, 50, T0 + 1, T0));
        assertEquals("akku_grenze", AkkuWarmRegel.ende(lage(false, 5, 49, false), true, 50, T0 + 1, T0));
        assertEquals("Kabel abgezogen, ohne Kabel nie", "akku_grenze",
                AkkuWarmRegel.ende(lage(false, 5, 90, false), true, 0, T0 + 1, T0));
        assertNull("am Kabel weiter", AkkuWarmRegel.ende(lage(false, 5, 30, true), true, 50, T0 + 1, T0));
        assertNull("Lücke beendet nicht", AkkuWarmRegel.ende(lage(null, NAN, NAN, null), true, 50, T0 + 1, T0));
    }

    @Test
    public void lageAusFahrzeugdaten() {
        AkkuWarmRegel.Lage l = AkkuWarmRegel.lage(null, 3, T0);
        assertNull(l.autoAn);
        assertNull(l.kabel);
        assertTrue(Double.isNaN(l.soc));
        assertEquals(Boolean.FALSE, von(0, T0 - 1000, 2).autoAn);
        assertEquals(Boolean.TRUE, von(2, T0 - 1000, 2).autoAn);
        assertNull("veraltet", von(0, T0 - 181_000, 2).autoAn);
        assertNull("Uhr zurückgesprungen", von(0, T0 + 1000, 2).autoAn);
        assertNull("ohne Zeit", von(0, 0, 2).autoAn);
        assertEquals(Boolean.TRUE, von(0, T0, 4).kabel);
        assertEquals(Boolean.FALSE, von(0, T0, 1).kabel);
        assertEquals("Auto gibt Strom ab, das ist kein Netz", Boolean.FALSE, von(0, T0, 5).kabel);
        assertNull(von(0, T0, BydVehicleData.UNAVAILABLE).kabel);
    }

    static AkkuWarmRegel.Lage von(int power, long um, int gun) {
        return AkkuWarmRegel.lage(new BydVehicleData.Builder().powerLevel(power, um).chargingGunState(gun).socPercent(60).build(), 3, T0);
    }

    static double zell(double tief, double avg, double hoch) {
        return AkkuWarmRegel.zellTemp(new BydVehicleData.Builder().lowCellTempC(tief).avgCellTempC(avg).highCellTempC(hoch).build());
    }

    @Test
    public void zelltemperaturNurPlausibel() {
        assertTrue(Double.isNaN(AkkuWarmRegel.zellTemp(null)));
        assertEquals(4, zell(3, 4, 5), 0);
        assertEquals(4, zell(NAN, 4, NAN), 0);
        assertEquals(4, zell(3, NAN, 5), 0);
        assertTrue("nur ein Rand", Double.isNaN(zell(3, NAN, NAN)));
        assertTrue("Mittel außerhalb", Double.isNaN(zell(3, 12, 5)));
        assertTrue("verdreht", Double.isNaN(zell(8, 6, 5)));
        assertTrue("Rohwert 0", Double.isNaN(zell(-40, -40, -40)));
    }

    @Test
    public void temperaturErstNachZweiPassendenLesungen() {
        AkkuWarmRegel.TempReihe r = new AkkuWarmRegel.TempReihe();
        assertTrue(Double.isNaN(r.wert(T0)));
        r.melde(4, T0);
        r.melde(4, T0);
        assertTrue("dieselbe Lesung zählt einmal", Double.isNaN(r.wert(T0)));
        r.melde(5, T0 + 90_000);
        assertEquals(5, r.wert(T0 + 90_000), 0);
        assertTrue("veraltet", Double.isNaN(r.wert(T0 + 90_000 + AkkuWarmRegel.TEMP_MAX_ALTER_MS + 1)));
        assertTrue("Uhr zurück", Double.isNaN(r.wert(T0)));
        r.melde(-20, T0 + 180_000);
        assertTrue("Sprung", Double.isNaN(r.wert(T0 + 180_000)));
        r.melde(5, T0 + 270_000);
        assertTrue("Rücksprung", Double.isNaN(r.wert(T0 + 270_000)));
        r.melde(5, T0 + 360_000);
        assertEquals(5, r.wert(T0 + 360_000), 0);
        r.melde(NAN, T0 + 400_000);
        assertTrue("Lücke beginnt neu", Double.isNaN(r.wert(T0 + 400_000)));
        r.melde(5, T0 + 410_000);
        r.melde(5, T0 + 410_000 + AkkuWarmRegel.TEMP_PAAR_MS + 1);
        assertTrue("zu weit auseinander", Double.isNaN(r.wert(T0 + 410_000 + AkkuWarmRegel.TEMP_PAAR_MS + 1)));
    }

    @Test
    public void einstellungen() throws Exception {
        assertNull(AkkuWarmRegel.pruefe(AkkuWarmRegel.standard()));
        assertFalse(AkkuWarmRegel.standard().getBoolean("an"));
        assertNotNull(AkkuWarmRegel.pruefe(null));
        for (Object[] f : new Object[][]{{"an", "ja"}, {"vorlaufMin", 25}, {"vorlaufMin", "30"}, {"unterC", 20}, {"unterC", 9.5}, {"ohneKabelAb", 10}}) {
            JSONObject v = AkkuWarmRegel.standard().put((String) f[0], f[1]);
            assertEquals("akkuwarm_ungueltig", AkkuWarmRegel.pruefe(v));
        }
    }
}
