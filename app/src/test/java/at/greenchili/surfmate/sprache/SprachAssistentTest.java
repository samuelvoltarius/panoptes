package at.greenchili.surfmate.sprache;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;

/** Freies Sprechen, App-Seite: Satzende, Vorlesen in Stücken, Tipp statt gesprochenem Ja, nur Loopback. */
public class SprachAssistentTest {

    private static String lies(String p) throws Exception {
        Path a = Paths.get(p);
        if (!Files.exists(a)) a = Paths.get("app").resolve(p);
        return new String(Files.readAllBytes(a), StandardCharsets.UTF_8).replace("\r\n", "\n");
    }

    private static final String PKG = "src/main/java/at/greenchili/surfmate/sprache/";

    private static short[] ton(int amplitude) {
        short[] b = new short[1600];
        for (int i = 0; i < b.length; i++) b[i] = (short) (i % 2 == 0 ? amplitude : -amplitude);
        return b;
    }

    private static int stuecke(SprachStille s, int amplitude, int n) {
        for (int i = 0; i < n; i++) if (s.dazu(ton(amplitude), 1600)) return i + 1;
        return -1;
    }

    @Test
    public void satzendeAuchMitFahrgeraeusch() {
        for (int geraeusch : new int[]{20, 400, 1200}) {
            SprachStille s = new SprachStille(16000);
            assertEquals("Stille allein ist kein Satz", -1, stuecke(s, geraeusch, 20));
            assertFalse(s.gesprochen());
            assertEquals(-1, stuecke(s, geraeusch * 4 + 1000, 15));
            assertTrue(s.gesprochen());
            assertEquals("kurze Pause beendet nicht", -1, stuecke(s, geraeusch, 6));
            assertEquals(-1, stuecke(s, geraeusch * 4 + 1000, 5));
            int n = stuecke(s, geraeusch, 30);
            assertTrue("Ende nach gut einer Sekunde: " + n, n >= 12 && n <= 13);
        }
    }

    @Test
    public void einKnallIstKeinSatz() {
        SprachStille s = new SprachStille(16000);
        stuecke(s, 50, 10);
        stuecke(s, 9000, 1);
        assertEquals(-1, stuecke(s, 50, 40));
        assertFalse(s.gesprochen());
    }

    @Test
    public void vorlesenInStuecken() {
        assertTrue(SprachAgentKlient.saetze("").isEmpty());
        assertTrue(SprachAgentKlient.saetze(null).isEmpty());
        assertEquals(Arrays.asList("Ja."), SprachAgentKlient.saetze("Ja."));
        String a = "Du bist diese Woche 214 km gefahren und hast dabei 31 kWh gebraucht.";
        String b = "Das sind im Schnitt 14,5 kWh auf 100 km, etwas weniger als sonst.";
        assertEquals(Arrays.asList(a, b), SprachAgentKlient.saetze(a + " " + b));
        assertEquals("Kurzer Rest hängt am letzten Stück", Arrays.asList(a + " Gute Fahrt!"), SprachAgentKlient.saetze(a + " Gute Fahrt!"));
        assertEquals(Arrays.asList("Um 14.30 Uhr."), SprachAgentKlient.saetze("Um 14.30 Uhr."));
    }

    @Test
    public void gueltigeZiele() {
        assertTrue(SprachZiel.gueltig(48.5, 9.5));
        for (double[] p : new double[][]{{0, 0}, {91, 1}, {1, 181}, {Double.NaN, 1}, {1, Double.NaN}}) assertFalse(SprachZiel.gueltig(p[0], p[1]));
    }

    /** Bei Fenster/Kofferraum geht das Mikrofon nicht auf, und „getippt“ kommt nur vom Knopf. */
    @Test
    public void tippIstNieEinGesprochenesJa() throws Exception {
        String act = lies(PKG + "SprachActivity.java");
        assertTrue(act.contains("boolean nurTippen = v.optBoolean(\"nurTippen\", true);"));
        assertTrue(act.contains("antwort = nurTippen ? tippAbwarten() : antwortHolen();"));
        assertTrue(act.contains("boolean getippt = rueckfrageAntwort != null;"));
        assertTrue(act.contains("SprachAgentKlient.ausfuehren(v, getippt, sprache)"));
        String tipp = act.substring(act.indexOf("private String tippAbwarten()"));
        tipp = tipp.substring(0, tipp.indexOf("\n    }"));
        assertFalse(tipp.contains("SprachErkenner") || tipp.contains("antwortHolen"));
        // rueckfrageAntwort setzen nur Knöpfe (JA/NEIN), alles andere setzt nur zurück
        for (String z : act.split("\n")) if (z.contains("rueckfrageAntwort = ")) assertTrue(z, z.contains("knopf(") || z.contains("= null;"));
    }

    /** Assistent aus = Verhalten wie bisher; nichts geht direkt ins Netz; Ton nie auf Platte. */
    @Test
    public void nurMitAssistentUndNurLoopback() throws Exception {
        String act = lies(PKG + "SprachActivity.java");
        assertTrue(act.contains("if (befehl == null && gehoert != null && !gehoert.trim().isEmpty() && assistent) { fragen(gehoert); return; }"));
        for (String f : new String[]{"SprachAgentKlient.java", "SprachZiel.java", "SprachStille.java", "SprachMitschnitt.java", "SprachCloudKlient.java"}) {
            String q = lies(PKG + f);
            for (String v : new String[]{"FileOutputStream", "openFileOutput", "https://", "Log.", "BefehlsLog", "piKey"}) assertFalse(f + ": " + v, q.contains(v));
        }
        String man = lies("src/main/AndroidManifest.xml");
        String e = man.substring(man.indexOf("sprache.SprachZiel\""));
        assertTrue(e.substring(0, e.indexOf("/>")).contains("android:exported=\"false\""));
    }
}
