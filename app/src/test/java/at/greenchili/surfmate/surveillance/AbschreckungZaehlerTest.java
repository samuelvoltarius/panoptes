package at.greenchili.surfmate.surveillance;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

/** 0.1.43.30: Zaehler der Bildschirm-Abschreckung fuer die Rueckkehr-Meldung (nur Zeitpunkte, begrenzt). */
public class AbschreckungZaehlerTest {

    @Test
    public void zaehltNurImZeitraumUndHoechstensPlaetze() {
        AbschreckungZaehler.leeren();
        assertEquals(0, AbschreckungZaehler.zwischen(0, Long.MAX_VALUE));
        AbschreckungZaehler.gezeigt(1_000);
        AbschreckungZaehler.gezeigt(2_000);
        AbschreckungZaehler.gezeigt(9_000);
        assertEquals(2, AbschreckungZaehler.zwischen(1_000, 2_000));
        assertEquals(1, AbschreckungZaehler.zwischen(5_000, 10_000));
        assertEquals(0, AbschreckungZaehler.zwischen(10_001, 20_000));
        for (int i = 0; i < AbschreckungZaehler.PLAETZE * 2; i++) AbschreckungZaehler.gezeigt(100_000 + i);
        assertEquals(AbschreckungZaehler.PLAETZE, AbschreckungZaehler.zwischen(0, Long.MAX_VALUE));
        AbschreckungZaehler.leeren();
    }
}
