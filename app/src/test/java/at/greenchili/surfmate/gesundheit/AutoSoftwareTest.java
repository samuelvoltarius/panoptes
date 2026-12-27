package at.greenchili.surfmate.gesundheit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import at.greenchili.surfmate.testutil.Quelltext;

import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;

/** 0.1.43.59: Wechsel der Auto-Software: erst merken, einmal melden, dann prüfen. */
public class AutoSoftwareTest {

    @Rule public TemporaryFolder tmp = new TemporaryFolder();

    String version;
    File basis;
    boolean meldenScheitert;
    final List<String> was = new ArrayList<>();

    @Before
    public void ordner() {
        basis = tmp.getRoot();
    }

    /** Ein Kern-Start mit zwei Takten. */
    void start(String v) {
        AutoSoftware a = neu();
        version = v;
        a.takt();
        a.takt();
    }

    AutoSoftware neu() {
        return new AutoSoftware(basis, new AutoSoftware.Wege() {
            @Override public String version() { return version; }
            @Override public void melden(String alt, String neu) {
                was.add(alt + ">" + neu);
                if (meldenScheitert) throw new IllegalStateException("kein Netz");
            }
            @Override public void pruefen() { was.add("pruefen"); }
        });
    }

    @Test
    public void erstesMalNurMerken_wechselGenauEinmal() {
        start("13.1.32.1.1");
        start("13.1.32.1.1");
        assertTrue(was.toString(), was.isEmpty());
        start("13.1.33");
        assertEquals("[13.1.32.1.1>13.1.33, pruefen]", was.toString());
        start("13.1.33");
        assertEquals(2, was.size());
    }

    @Test
    public void unlesbar_nichtsTun_spaeterWieder() {
        start("1.0.1");
        for (String s : new String[]{null, "", "  ", "unknown", "x", "1.0 beta;", "1.0\n2.0"}) start(s);
        assertTrue(was.isEmpty());
        AutoSoftware a = neu();
        version = null;
        a.takt();
        version = " 1.0.2\n";
        a.takt();
        assertEquals("[1.0.1>1.0.2, pruefen]", was.toString());
    }

    @Test
    public void unlesbarerErsterWertWirdNichtGemerkt() {
        start("unknown");
        start("1.0.2");
        assertTrue("erstes echtes Lesen meldet nicht", was.isEmpty());
    }

    @Test
    public void nichtMerkbar_keineDauermeldung() throws Exception {
        start("1.0.1");
        File da = basis;
        basis = new File(da, "gibtsnicht");
        start("1.0.2");
        assertTrue(was.isEmpty());
        // gemerkte Datei kaputt: wie beim ersten Mal
        basis = da;
        Files.write(new File(basis, AutoSoftware.DATEI).toPath(), new byte[]{0, 1, 2});
        start("1.0.2");
        assertTrue(was.isEmpty());
    }

    @Test
    public void meldungScheitert_pruefungLaeuftTrotzdem() {
        start("1.0.1");
        meldenScheitert = true;
        start("1.0.2");
        assertEquals("[1.0.1>1.0.2, pruefen]", was.toString());
    }

    @Test
    public void gueltig() {
        assertEquals("Di3.0_13.1.32", AutoSoftware.gueltig("Di3.0_13.1.32"));
        assertNull(AutoSoftware.gueltig("abc"));
    }

    @Test
    public void nutztNurVorhandeneWege() throws Exception {
        String q = Quelltext.lies(Paths.get("src/main/java/at/greenchili/surfmate/gesundheit/AutoSoftware.java"));
        assertTrue(q.contains("RechteHeilungsDienst.anstossen();") && q.contains("GesundheitsDienst.anstossen();"));
        assertTrue(q.contains("sendMessage(text, \"UPDATE\")") && q.contains("\"system.updates\""));
        assertEquals("apps.setting.product.outswver", AutoSoftware.EIGENSCHAFT);
        String d = Quelltext.lies(Paths.get("src/main/java/at/greenchili/surfmate/daemon/CameraDaemon.java"));
        assertTrue(d.contains("gesundheit.AutoSoftware.start();"));
        // ohne laufenden Dienst folgenlos
        RechteHeilungsDienst.anstossen();
        GesundheitsDienst.anstossen();
    }
}
