package at.greenchili.surfmate.auth;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;

/**
 * Fernansicht ganzes Display (05.12.): Recht „fernansicht“ ab Werk aus, nie automatisch, nur am Display vergeben,
 * nie im Besitzer-Bündel; tragen können es nur Handy und PC.
 */
public class KopplungenFernansichtRechtTest {

    private static Kopplungen neu() {
        return new Kopplungen(new KopplungenTest.Mem());
    }

    @Test
    public void listen() {
        assertTrue(Kopplungen.RECHTE.contains(Kopplungen.RECHT_FERNANSICHT));
        assertTrue("nur das Display vergibt es", Kopplungen.NUR_DISPLAY_RECHTE.contains(Kopplungen.RECHT_FERNANSICHT));
        assertFalse(Kopplungen.HANDY_STANDARD.contains(Kopplungen.RECHT_FERNANSICHT));
        assertFalse(Kopplungen.BESITZER_BUENDEL.contains(Kopplungen.RECHT_FERNANSICHT));
        assertFalse("Besitzer-Handy schaltet es nicht selbst ein", Kopplungen.BESITZER_SELBST.contains(Kopplungen.RECHT_FERNANSICHT));
        // PC-Kopplungen tragen nie Rechte „nur am Display“; der PC nutzt die Fernansicht mit vollem Login über Tailscale
        assertFalse(Kopplungen.PC_RECHTE.contains(Kopplungen.RECHT_FERNANSICHT));
        for (String art : new String[]{"cockpit", "homeassistant", "dienst", "web", "pc"}) {
            assertFalse(art, Kopplungen.rechteDerArt(art).contains(Kopplungen.RECHT_FERNANSICHT));
        }
    }

    @Test
    public void neueKopplungOhneRecht() {
        Kopplungen k = neu();
        String erstes = k.anlegen("Handy", "handy", 1L, true);
        assertTrue("erstes Handy wird Besitzer", k.istBesitzer(erstes));
        assertFalse(k.hatRecht(erstes, Kopplungen.RECHT_FERNANSICHT));
        // per Code mitgegeben: verworfen (nur Display)
        String gebunden = k.anlegenGebunden("Handy 2", Kopplungen.ART_HANDY, Arrays.asList("push", "fernansicht"), 2L);
        assertFalse(k.hatRecht(gebunden, Kopplungen.RECHT_FERNANSICHT));
        assertEquals(Arrays.asList(Kopplungen.RECHT_FERNANSICHT),
                k.neueDisplayRechte(erstes, Arrays.asList("push", "fernansicht")));
    }

    @Test
    public void besitzerHandyGibtEsNichtWeiter() {
        Kopplungen k = neu();
        String besitzer = k.anlegen("Mein Handy", "handy", 1L, true);
        String zweit = k.anlegen("Zweithandy", "handy", 2L);
        assertTrue(k.istBesitzer(besitzer));
        assertEquals(Kopplungen.GERAET_NUR_DISPLAY,
                k.besitzerGeraetRechte(besitzer, zweit, Arrays.asList("push", "fernansicht")));
        assertFalse(k.hatRecht(zweit, Kopplungen.RECHT_FERNANSICHT));
        // am Display (rechteSetzen) geht es, Entziehen auch
        assertTrue(k.rechteSetzen(besitzer, Arrays.asList("besitzer", "fernansicht")));
        assertTrue(k.hatRecht(besitzer, Kopplungen.RECHT_FERNANSICHT));
        assertTrue(k.rechteSetzen(besitzer, Arrays.asList("besitzer")));
        assertFalse(k.hatRecht(besitzer, Kopplungen.RECHT_FERNANSICHT));
    }
}
