package at.greenchili.surfmate.byd;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/** P3: Sitzmemory nach Teilen (Sitz, Spiegel, Lenkrad, Innenlicht). */
public class PositionTeileTest {

    private static Map<String, Float> alle() {
        Map<String, Float> m = new LinkedHashMap<>();
        for (BodyworkSeatProbe.Axis a : BodyworkSeatProbe.fullAxes()) m.put(a.label, 10f);
        return m;
    }

    @Test
    public void jedeAchseHatEinenTeil() {
        for (BodyworkSeatProbe.Axis a : BodyworkSeatProbe.fullAxes()) {
            assertTrue(a.label, PositionTeile.teil(a.label) != null);
        }
        assertEquals(PositionTeile.LENKRAD, PositionTeile.teil("ST_H"));
        assertEquals(PositionTeile.SPIEGEL, PositionTeile.teil("right_v"));
        assertEquals(PositionTeile.SITZ, PositionTeile.teil("HEADREST_V"));
        assertNull(PositionTeile.teil("UNBEKANNT"));
    }

    @Test
    public void ohneAngabeAllesWieBisher() {
        Set<String> t = PositionTeile.waehle(null);
        assertEquals(4, t.size());
        assertEquals(PositionTeile.waehle("alle"), t);
        assertEquals(alle().size(), PositionTeile.filter(alle(), t).size());
    }

    @Test
    public void nurLenkrad() {
        Map<String, Float> f = PositionTeile.filter(alle(), PositionTeile.waehle("lenkrad"));
        assertEquals(2, f.size());
        assertTrue(f.containsKey("ST_H") && f.containsKey("ST_V"));
    }

    @Test
    public void kombinationenUndFehler() {
        assertEquals(6, PositionTeile.filter(alle(), PositionTeile.waehle("spiegel_lenkrad")).size());
        assertEquals(9, PositionTeile.filter(alle(), PositionTeile.waehle("sitz,lenkrad")).size());
        assertNull(PositionTeile.waehle("sitz,tuer"));
        assertFalse(PositionTeile.hatGeometrie(alle(), PositionTeile.waehle("licht")));
    }
}
