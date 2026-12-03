package at.greenchili.surfmate.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import at.greenchili.surfmate.auth.Kopplungen;
import at.greenchili.surfmate.testutil.Quelltext;

import org.json.JSONObject;
import org.junit.After;
import org.junit.Test;

import java.nio.file.Paths;

/**
 * 0.1.43.28 (03.12.2026): „Vorheizen + Entfrosten“ aus Home Assistant – die einzige Fahrzeugaktion über
 * {@code /api/ha/v1/aktion}. Nur Art homeassistant mit Recht klima (vergibt nur das Display), nur preheat_defrost und
 * preheat_defrost_off, gleicher Einstieg wie der Knopf (VorheizenEntfrosten), höchstens ein Start je Minute.
 */
public class HaVorheizenTest {

    @After
    public void aufraeumen() {
        HaApiHandler.vorheizLimitZuruecksetzen();
    }

    @Test
    public void rechtKlima_fuerHomeAssistant_nurAmDisplay_standardAus() {
        assertTrue(Kopplungen.HA_RECHTE.contains(Kopplungen.RECHT_KLIMA));
        assertTrue(Kopplungen.rechteDerArt("homeassistant").contains(Kopplungen.RECHT_KLIMA));
        assertTrue(Kopplungen.NUR_DISPLAY_RECHTE.contains(Kopplungen.RECHT_KLIMA));
        // Cockpit, PC und Dienste bekommen es nicht
        assertFalse(Kopplungen.rechteDerArt("cockpit").contains(Kopplungen.RECHT_KLIMA));
        assertFalse(Kopplungen.rechteDerArt(Kopplungen.ART_PC).contains(Kopplungen.RECHT_KLIMA));
        assertFalse(Kopplungen.FREMD_RECHTE.contains(Kopplungen.RECHT_KLIMA));
    }

    @Test
    public void erlaubtNurHomeAssistantMitRecht() {
        assertNull(HaApiHandler.vorheizenGrund("kHa", "homeassistant", true));
        assertEquals("nicht_erlaubt", HaApiHandler.vorheizenGrund("kHa", "homeassistant", false));
        assertEquals("nicht_erlaubt", HaApiHandler.vorheizenGrund("kC", "cockpit", true));
        assertEquals("nicht_erlaubt", HaApiHandler.vorheizenGrund("kH", "handy", true));
        assertEquals("nicht_erlaubt", HaApiHandler.vorheizenGrund(null, null, true));
    }

    @Test
    public void ohneKopplung_webhookOderLogin_verboten_ohneBefehl() throws Exception {
        for (String a : new String[] {"preheat_defrost", "preheat_defrost_off"}) {
            JSONObject r = HaApiHandler.aktion("{\"aktion\":\"" + a + "\"}")[1];
            assertFalse(a, r.optBoolean("ok", true));
            assertEquals(a, "nicht_erlaubt", r.getString("grund"));
            assertEquals(a, 403, r.getInt("_status"));
        }
    }

    @Test
    public void andereKlimabefehle_bleibenUnbekannt() throws Exception {
        for (String a : new String[] {"klima_an", "klima_aus", "climate", "power_off", "vorheizen_entfrosten",
                "aufsperren", "preheat"}) {
            JSONObject r = HaApiHandler.aktion("{\"aktion\":\"" + a + "\"}", "kHa")[1];
            assertEquals(a, "unbekannt", r.getString("grund"));
            assertEquals(a, 400, r.getInt("_status"));
        }
    }

    @Test
    public void hoechstensEinStartJeMinute() {
        assertTrue(HaApiHandler.vorheizStartErlaubt(1_000_000L));
        assertFalse(HaApiHandler.vorheizStartErlaubt(1_000_000L + 30_000L));
        assertTrue(HaApiHandler.vorheizStartErlaubt(1_000_000L + 60_000L));
    }

    @Test
    public void gleicherEinstiegWieDerKnopf_keineFreienKlimabefehle() throws Exception {
        String h = Quelltext.lies(Paths.get("src/main/java/at/greenchili/surfmate/server/HaApiHandler.java"));
        assertTrue(h.contains("VorheizenEntfrosten.laufzeit()"));
        assertTrue(h.contains("Kopplungen.RECHT_KLIMA"));
        assertFalse(h.contains("ClimateOnCommand"));
        assertFalse(h.contains("ClimateRemoteOnCommand"));
        assertFalse(h.contains("ClimateOffCommand"));
    }
}
