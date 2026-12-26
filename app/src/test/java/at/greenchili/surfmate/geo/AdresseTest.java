package at.greenchili.surfmate.geo;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.json.JSONObject;
import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/** 0.1.43.54: Adresse zu einem Punkt vom eigenen Planer; 3D-Knopf kennt die Gebäude der Community-Karte. */
public class AdresseTest {

    private static String lies(String p) throws Exception {
        File f = new File(p);
        if (!f.exists()) f = new File("../" + p);
        return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8).replace("\r\n", "\n");
    }

    @Test
    public void planerAntwort() throws Exception {
        PlaceResult p = GeocodingResolver.ausPlaner(new JSONObject("{\"name\":\"Herrengasse 5, 8010 Graz, Österreich\","
                + "\"kurz\":\"Herrengasse 5\",\"ortsteil\":\"Innere Stadt\",\"ort\":\"Graz\",\"land\":\"Österreich\",\"land_code\":\"AT\"}"), "de");
        assertEquals("Innere Stadt", p.shortLabel());
        assertEquals("Herrengasse 5, 8010 Graz, Österreich", p.displayName);
        assertEquals("AT", p.countryCode);
        assertEquals(PlaceResult.Source.PLANER, p.source);
        PlaceResult ohne = GeocodingResolver.ausPlaner(new JSONObject("{\"name\":\"Hallstatt, Österreich\",\"ort\":\"Hallstatt\"}"), "de");
        assertEquals("Hallstatt", ohne.shortLabel());
        assertNull("nichts bekannt", GeocodingResolver.ausPlaner(null, "de"));
        assertNull(GeocodingResolver.ausPlaner(new JSONObject("{\"name\":\"\"}"), "de"));
    }

    @Test
    public void ersterWegIstDerEigeneServerUndNurMitSchalter() throws Exception {
        String g = lies("app/src/main/java/at/greenchili/surfmate/geo/GeocodingResolver.java");
        int schalter = g.indexOf("if (isOnlineAllowed(flow)) {"), eigen = g.indexOf("if (NOMINATIM_DEFAULT.equals(nominatimBaseUrl())) {");
        int planer = g.indexOf("NaviApiHandler.adresse("), fremd = g.indexOf("resolveNominatim(", planer);
        assertTrue(schalter > 0 && schalter < eigen && eigen < planer && planer < fremd);
    }

    @Test
    public void dreiDKnopfPasstZumKartenstil() throws Exception {
        String stil = lies("deploy/server/tiles/surfmate-dark.json");
        String k = lies("app/src/main/java/at/greenchili/surfmate/navmap/RoadSenseMapActivity.kt");
        for (String id : new String[] {"buildings-3d", "buildings-flat"}) {
            assertTrue(id, stil.contains("\"id\": \"" + id + "\"") && k.contains("_LAYER_ID = \"" + id + "\""));
        }
        assertTrue(k.contains("getBoolean(KEY_MAP_3D, community)"));
    }
}
