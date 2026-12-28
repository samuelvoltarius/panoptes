package at.greenchili.surfmate.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import at.greenchili.surfmate.byd.routing.CloudPowerGate;
import at.greenchili.surfmate.byd.routing.VehicleCommandRouter;
import at.greenchili.surfmate.testutil.Quelltext;

import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;

/** 0.1.43.63: Launcher-Weg „auto“ – nur Zusperren/Akku heizen, nur bei belegt ausgeschaltetem Auto. */
public class LauncherAutoBefehlTest {

    private static final long JETZT = 10_000_000L;
    private final List<String> gesendet = new ArrayList<>();
    private LauncherAutoBefehl.Auto vorher;
    private int power;
    private long gelesen;
    private boolean acc;

    @Before
    public void vor() {
        vorher = LauncherAutoBefehl.auto;
        LauncherAutoBefehl.ratenlimitLeeren();
        power = 0; gelesen = JETZT - 1_000; acc = false;
        LauncherAutoBefehl.auto = new LauncherAutoBefehl.Auto() {
            @Override public CloudPowerGate.Decision gate(String b) {
                return CloudPowerGate.evaluate(b, power, gelesen, true, acc, JETZT);
            }
            @Override public LauncherKlimaBefehl.Ergebnis ausfuehren(VehicleCommandRouter.VehicleCommand c) {
                gesendet.add(c.name());
                return new LauncherKlimaBefehl.Ergebnis("success", "cloud");
            }
        };
    }

    @After
    public void nach() {
        LauncherAutoBefehl.auto = vorher;
        LauncherAutoBefehl.ratenlimitLeeren();
    }

    private JSONObject los(String aktion, long t, int status) throws Exception {
        Object[] r = LauncherAutoBefehl.ausfuehren("{\"aktion\":\"" + aktion + "\"}", t);
        assertEquals(status, (int) r[0]);
        return (JSONObject) r[1];
    }

    @Test
    public void nurDreiBefehle() throws Exception {
        for (String n : new String[]{"aufsperren", "unlock", "hupe", "licht", "kofferraum", ""}) {
            assertNull(n, LauncherAutoBefehl.befehl(n));
            assertEquals("aktion", los(n, 1_000, 400).optString("grund"));
        }
        assertTrue(gesendet.isEmpty());
        assertTrue(los("zusperren", 10_000, 200).optBoolean("ok"));
        assertTrue(los("akku_an", 20_000, 200).optBoolean("ok"));
        assertTrue(los("akku_aus", 30_000, 200).optBoolean("ok"));
        assertEquals("[lock, battery-heat, battery-heat]", gesendet.toString());
    }

    @Test
    public void beiLaufendemOderUnklaremAutoNichts() throws Exception {
        acc = true;
        assertEquals("auto_laeuft", los("zusperren", 1_000, 409).optString("grund"));
        acc = false; power = 2;
        assertEquals("auto_laeuft", los("akku_an", 1_000, 409).optString("grund"));
        power = 0; gelesen = JETZT - 600_000;
        assertEquals("zustand_unklar", los("zusperren", 1_000, 409).optString("grund"));
        assertTrue(gesendet.isEmpty());
    }

    @Test
    public void ratenlimit() throws Exception {
        los("zusperren", 10_000, 200);
        assertEquals("ratenlimit", los("zusperren", 11_000, 429).optString("grund"));
        assertEquals(1, gesendet.size());
    }

    @Test
    public void verdrahtung() throws Exception {
        String s = "src/main/java/at/greenchili/surfmate/server/";
        String h = Quelltext.lies(Paths.get(s + "LauncherApiHandler.java"));
        String weg = h.substring(h.indexOf("if (cleanPath.equals(AUTO_PFAD)"));
        assertTrue("erst der Absender, dann der Befehl", weg.indexOf("launcherDarf(out)") < weg.indexOf("LauncherAutoBefehl.ausfuehren"));
        for (String f : new String[]{"BefehlsLog.java", "DemoProfil.java", "WerkstattGuard.java"})
            assertTrue(f, Quelltext.lies(Paths.get(s + f)).contains("\"/api/launcher/v1/auto\""));
        assertFalse(Quelltext.lies(Paths.get(s + "LauncherAutoBefehl.java")).contains("UnlockCommand"));
    }
}
