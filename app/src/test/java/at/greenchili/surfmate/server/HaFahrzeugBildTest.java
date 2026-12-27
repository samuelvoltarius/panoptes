package at.greenchili.surfmate.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.json.JSONObject;
import org.junit.Test;

/**
 * 0.1.43.28 (HA-Prüfung 03.12.): Home Assistant zeigt das offizielle BYD-Fahrzeugbild. Die Integration ruft nach
 * Regel A nie {@code /api/vehicle/*} auf, deshalb gibt es dieselben Daten unter {@code /api/ha/v1/fahrzeugbild},
 * nur lesend, ohne neues Recht.
 */
public class HaFahrzeugBildTest {

    @Test
    public void pfad_nurLesend_fuerKopplungen() {
        assertTrue(ExternGuard.erlaubt("GET", HaApiHandler.FAHRZEUGBILD_PFAD));
        for (String m : new String[] {"POST", "PUT", "DELETE", "PATCH"}) {
            assertFalse(m, ExternGuard.erlaubt(m, HaApiHandler.FAHRZEUGBILD_PFAD));
        }
    }

    @Test
    public void block_zeigtAufDenHaPfad_nurWennEinBildDaIst() throws Exception {
        JSONObject mit = HaApiHandler.bildPfadFuerHa(new JSONObject().put("fahrzeugBild", "/api/vehicle/fahrzeugbild"), false);
        assertEquals("/api/ha/v1/fahrzeugbild", mit.getString("fahrzeugBild"));

        JSONObject ohne = HaApiHandler.bildPfadFuerHa(new JSONObject().put("fahrzeugBild", JSONObject.NULL), false);
        assertTrue(ohne.isNull("fahrzeugBild"));
        // 0.1.43.60: eigenes Bild des gewählten Autos, auch ohne Bild aus dem BYD-Konto
        assertEquals("/api/ha/v1/fahrzeugbild", HaApiHandler.bildPfadFuerHa(new JSONObject().put("fahrzeugBild", JSONObject.NULL), true)
                .getString("fahrzeugBild"));
        JSONObject leer = HaApiHandler.bildPfadFuerHa(new JSONObject(), false);
        assertFalse(leer.has("fahrzeugBild"));
    }

    /** 0.1.43.60 (27.12.): Startseite und Launcher-Seite zeigen das eigene Auto, das BYD-Bild nur als Ersatz. */
    @Test
    public void seitenZeigenZuerstDasEigeneBild() throws Exception {
        String web = "app/src/main/assets/web/";
        String kern = lies(web + "shared/core.js");
        assertTrue(kern.contains("window.PanoptesAutoBild = function (img, id, farbe, byd, zeige)"));
        assertTrue(kern.indexOf("fetch('/api/models/art?id='") > kern.indexOf("if (!id) { ersatz(); return; }"));
        for (String s : new String[] {"local/index.html", "local/launcher.html"}) {
            String h = lies(web + s);
            assertTrue(s, h.contains("PanoptesAutoBild(img, ") && h.contains("core.js?v=pn11"));
            assertFalse(s, h.contains("img.src = '/api/vehicle/fahrzeugbild'") || h.contains("img.src = pfad"));
        }
    }

    /** 0.1.43.61 (27.12.): Autobild mittig über die ganze Karte, Akku heizen direkt auf der Startseite. */
    @Test
    public void startseite_bildMittig_undAkkuHeizenMitRueckfrage() throws Exception {
        String h = lies("app/src/main/assets/web/local/index.html").replace("\r\n", "\n");
        assertTrue(h.contains("data-home-widget=\"hero\">\n                <img class=\"h-bild\" id=\"hBydBild\""));
        assertTrue(h.contains(".h-bild { display: block; grid-column: 1 / -1; justify-self: center;"));
        assertTrue(h.contains("onclick=\"Home.batteryHeat(this,'/api/vehicle/battery-heat')\""));
        assertTrue(h.contains("this.command(btn, url, { enabled: an }, an ? 'home.confirm_battery_heat' : 'home.confirm_battery_heat_off')"));
        for (String l : new String[] {"de", "en", "fr", "it", "nl", "es", "pt", "tr", "pl", "hu"}) {
            JSONObject home = new JSONObject(lies("app/src/main/assets/web/i18n/" + l + ".json")).getJSONObject("home");
            for (String k : new String[] {"battery_heat", "battery_heat_off", "confirm_battery_heat", "confirm_battery_heat_off"}) {
                assertFalse(l + " " + k, home.getString(k).trim().isEmpty());
            }
        }
    }

    private static String lies(String rel) throws Exception {
        java.nio.file.Path p = at.greenchili.surfmate.testutil.RepoWurzel.hoch(java.nio.file.Paths.get("").toAbsolutePath()).resolve(rel);
        return new String(java.nio.file.Files.readAllBytes(p), java.nio.charset.StandardCharsets.UTF_8);
    }
}
