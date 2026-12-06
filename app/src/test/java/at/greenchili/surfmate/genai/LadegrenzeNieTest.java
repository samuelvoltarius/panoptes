package at.greenchili.surfmate.genai;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import at.greenchili.surfmate.sprache.SprachBefehle;

import org.json.JSONObject;
import org.junit.Test;

/**
 * Projektinhaber 06.12.2026: „Ladegrenze gar nicht per Sprache, auch nicht im Stand.“ Weder KI noch Sprachbefehle noch die
 * Cloud-Stufe dürfen die Ladegrenze (oder Ladeziel, Akku halten, AC-Ladestrom) auslösen.
 */
public class LadegrenzeNieTest {

    @Test
    public void kiDarfLadegrenzeNie() {
        assertTrue(KiSperre.NIE.contains("charge_cap_percent"));
        assertTrue(KiSperre.NIE.contains("charge_cap_enabled"));
        assertTrue(KiSperre.NIE.contains("target_soc"));
        for (String typ : KiSperre.NIE) {
            assertFalse(typ, KiSperre.erlaubterTyp(typ));
            assertFalse(typ, KiSperre.erlaubterTyp(typ.toUpperCase(java.util.Locale.ROOT)));
            assertFalse(typ + " darf nicht in ERLAUBT stehen", KiSperre.ERLAUBT.contains(typ));
        }
    }

    @Test
    public void kiRegelMitLadegrenzeGesperrt() throws Exception {
        KiSperre.Quelle leer = new KiSperre.Quelle() {
            @Override public JSONObject automationen() { return new JSONObject(); }
            @Override public JSONObject gruppen() { return new JSONObject(); }
        };
        for (String typ : KiSperre.NIE) {
            JSONObject regel = new JSONObject().put("actions", new org.json.JSONArray()
                    .put(new JSONObject().put("type", "seat"))
                    .put(new JSONObject().put("type", typ).put("payload", 80)));
            assertEquals(typ, KiSperre.regelGesperrt(regel, leer));
        }
    }

    @Test
    public void spracheKenntKeineLadegrenze() {
        assertTrue(SprachBefehle.NIE_PER_SPRACHE.contains("ladegrenze"));
        for (String nie : SprachBefehle.NIE_PER_SPRACHE) {
            assertFalse(nie, SprachBefehle.BEFEHLE.contains(nie));
            assertFalse(nie, SprachBefehle.KERN.contains(nie));
            assertFalse(nie, SprachBefehle.FAHRZEUG.contains(nie));
        }
        for (String sp : SprachBefehle.SPRACHEN) {
            String g = SprachBefehle.grammatik(sp, false).toLowerCase(java.util.Locale.ROOT);
            assertFalse(sp, g.contains("ladegrenze") || g.contains("charge limit") || g.contains("ladelimit"));
        }
    }
}
