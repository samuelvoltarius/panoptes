package at.greenchili.surfmate.wallbox;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import at.greenchili.surfmate.server.ExternGuard;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;

/** 0.1.43.41 Rundgang V-9c: Wallbox einmal im Auto einrichten, Cockpit und HA übernehmen; eine Modellliste. */
public class WallboxEinrichtungTest {

    @Rule public TemporaryFolder tmp = new TemporaryFolder();

    private static final String KLAR = "0123456789abcdef";

    private static final WallboxKonfig.Geheim GEHEIM = new WallboxKonfig.Geheim() {
        @Override public String ver(String klar) { return "enc:" + klar; }
        @Override public String ent(String gespeichert) { return gespeichert.startsWith("enc:") ? gespeichert.substring(4) : ""; }
    };

    private static JSONObject konfig() throws Exception {
        JSONObject k = WallboxKonfig.leer();
        k.put("quelle", "tuya");
        k.getJSONObject("evcc").put("url", "http://192.168.1.20:7070").put("apiKey", "enc:evcc-geheim");
        k.getJSONObject("ha").put("token", "enc:ha-token").put("refresh", "enc:ha-refresh");
        JSONObject d = new JSONObject().put("schluessel", "garage").put("titel", "Garage").put("geraeteId", "bf9988776655443322")
                .put("ip", "192.168.1.30").put("version", "3.3").put("modell", "qccdz-standard").put("zuordnung", JSONObject.NULL)
                .put("localKey", "enc:" + KLAR);
        k.getJSONObject("tuya").put("zugang", "lan").put("geraete", new JSONArray().put(d));
        k.getJSONObject("tuya").put("cloud", new JSONObject().put("secret", "enc:cloud-geheim"));
        return k;
    }

    @Test
    public void ohneSchalterNieEinGeheimnis() throws Exception {
        JSONObject o = WallboxEinrichtung.ausfuhr(konfig(), false, GEHEIM, new JSONObject().put("version", 1), "abc");
        String s = o.toString();
        assertEquals(WallboxEinrichtung.VERTRAG, o.getString("vertrag"));
        assertEquals("tuya", o.getString("quelle"));
        JSONObject g = o.getJSONObject("tuya").getJSONArray("geraete").getJSONObject(0);
        assertEquals("bf9988776655443322", g.getString("geraeteId"));
        assertEquals("192.168.1.30", g.getString("ip"));
        assertEquals("qccdz-standard", g.getString("modell"));
        assertTrue(g.getBoolean("localKeyGesetzt"));
        assertFalse(g.has("localKey"));
        for (String geheim : new String[] {KLAR, "evcc-geheim", "ha-token", "ha-refresh", "cloud-geheim", "enc:"}) {
            assertFalse(geheim, s.contains(geheim));
        }
        assertFalse("keine Freigaben", o.has("freigaben"));
        assertEquals("abc", o.getJSONObject("modelle").getString("tuyaSha256"));
    }

    @Test
    public void mitSchalterNurDerTuyaSchluessel() throws Exception {
        JSONObject o = WallboxEinrichtung.ausfuhr(konfig(), true, GEHEIM, null, null);
        assertEquals(KLAR, o.getJSONObject("tuya").getJSONArray("geraete").getJSONObject(0).getString("localKey"));
        String s = o.toString();
        for (String geheim : new String[] {"evcc-geheim", "ha-token", "ha-refresh", "cloud-geheim"}) assertFalse(geheim, s.contains(geheim));
        assertTrue(o.getBoolean("schluesselGeteilt"));
    }

    @Test
    public void nurCockpitUndHaUndSchalterNieUeberKopplung() {
        assertTrue(WallboxEinrichtung.artDarf("cockpit"));
        assertTrue(WallboxEinrichtung.artDarf("homeassistant"));
        for (String art : new String[] {"handy", "pc", "dienst", "web", null}) assertFalse(String.valueOf(art), WallboxEinrichtung.artDarf(art));
        assertFalse(ExternGuard.blocks("GET", "/api/wallbox/einrichtung", "cockpit"));
        assertFalse(ExternGuard.blocks("GET", "/api/wallbox/einrichtung", "homeassistant"));
        assertTrue(ExternGuard.blocks("GET", "/api/wallbox/einrichtung", "handy"));
        assertTrue(ExternGuard.blocks("POST", "/api/wallbox/teilen", "cockpit"));
        assertTrue(ExternGuard.blocks("POST", "/api/wallbox/teilen", "homeassistant"));
        assertFalse("Modellliste lesbar", ExternGuard.blocks("GET", "/api/wallbox/modelle", "cockpit"));
        assertTrue(ExternGuard.blocks("POST", "/api/wallbox/modelle", "cockpit"));
    }

    @Test
    public void schalterStandardAusUndRoundtrip() throws Exception {
        File f = new File(tmp.getRoot(), WallboxEinrichtung.DATEI);
        assertFalse(WallboxEinrichtung.teilenAn(f));
        assertTrue(WallboxEinrichtung.teilenSetzen(f, true, 1234L));
        assertTrue(WallboxEinrichtung.teilenAn(f));
        assertEquals(1234L, WallboxEinrichtung.teilenStand(f).getLong("seit"));
        assertTrue(WallboxEinrichtung.teilenSetzen(f, false, 2000L));
        assertFalse(WallboxEinrichtung.teilenAn(f));
        Files.write(f.toPath(), "kaputt".getBytes(StandardCharsets.UTF_8));
        assertFalse("unlesbar = aus", WallboxEinrichtung.teilenAn(f));
    }

    @Test
    public void eineModelllisteMitGleichemHashUnabhaengigVomZeilenende() throws Exception {
        String lf = new String(Files.readAllBytes(Paths.get("src/main/assets/web/shared/wallbox-tuya-modelle.json")),
                StandardCharsets.UTF_8).replace("\r\n", "\n");
        assertEquals(WallboxEinrichtung.sha256(lf), WallboxEinrichtung.sha256(lf.replace("\n", "\r\n")));
        String modbus = new String(Files.readAllBytes(Paths.get("src/main/assets/web/shared/wallbox-modbus-modelle.json")),
                StandardCharsets.UTF_8);
        JSONObject m = WallboxEinrichtung.modelle(lf, modbus);
        assertTrue(m.getJSONObject("tuya").getJSONArray("modelle").length() >= 1);
        assertNotNull(m.getString("tuyaSha256"));
        assertEquals(64, m.getString("modbusSha256").length());
    }

    @Test
    public void handlerSperrtSchalterFuerKopplungUndHandyWeb() throws Exception {
        String h = new String(Files.readAllBytes(Paths.get("src/main/java/at/greenchili/surfmate/server/WallboxApiHandler.java")),
                StandardCharsets.UTF_8);
        int i = h.indexOf("case \"POST /api/wallbox/teilen\"");
        assertTrue(i > 0);
        assertTrue(h.substring(i, i + 400).contains("AuthMiddleware.isExternRequest() || AuthMiddleware.isHandyWebRequest()"));
        assertTrue("Schlüssel nur extern + Schalter", h.contains("extern && teilen"));
        String u = new String(Files.readAllBytes(Paths.get("src/main/java/at/greenchili/surfmate/uebergabe/Uebergabe.java")),
                StandardCharsets.UTF_8);
        assertTrue("Besitzerwechsel löscht den Schalter", u.contains("WallboxEinrichtung.DATEI"));
    }
}
