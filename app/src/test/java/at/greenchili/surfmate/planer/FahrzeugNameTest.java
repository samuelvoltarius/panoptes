package at.greenchili.surfmate.planer;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.File;

/**
 * V-3 (0.1.43.39): Namen kommen aus der gemeinsamen Fahrzeugliste (Alias je Teil, sonst Anzeigename ohne „BYD “),
 * und der HA-Zustand liefert {@code geraet.variante} für die Handy-App.
 */
public class FahrzeugNameTest {

    @Test
    public void nameJeTeil() throws Exception {
        FahrzeugKatalog k = GemeinsamFahrzeugeTest.katalog();
        assertEquals("Atto 3 EVO", k.nameFuer("atto3-evo", "community"));
        assertEquals("Dolphin Surf", k.nameFuer("seagull", "community"));
        // ohne Alias für den Teil: Anzeigename ohne „BYD “
        assertEquals("M6", k.nameFuer("m6", "community"));
        assertNull(k.nameFuer("gibtsnicht", "community"));
    }

    @Test
    public void haZustandMitVariante() throws Exception {
        File w = GemeinsamFahrzeugeTest.wurzel();
        String ha = GemeinsamFahrzeugeTest.lies(new File(w, "app/src/main/java/at/greenchili/surfmate/server/HaApiHandler.java"));
        assertTrue(ha.contains("g.put(\"variante\", nullSafe(varianteJetzt()));"));
        // Variante nur, wenn sie zum Modell passt (AutoZustand.Fahrzeug.aus), sonst leer statt geraten
        assertTrue(ha.contains("f.variante"));
    }
}
