package at.greenchili.surfmate.appupdate;

import static at.greenchili.surfmate.appupdate.FremdApkTestDaten.axml;
import static at.greenchili.surfmate.appupdate.FremdApkTestDaten.datei;
import static at.greenchili.surfmate.appupdate.FremdApkTestDaten.manifest;
import static at.greenchili.surfmate.appupdate.FremdApkTestDaten.zip;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** 0.1.43.30 Apps installieren: Manifest-Leser und Stand am Gerät (synthetische Test-APKs, keine echte App). */
public class FremdApkTest {

    @Test
    public void liestPaketVersionSdkUndRechteUtf8UndUtf16() throws Exception {
        for (boolean utf8 : new boolean[]{true, false}) {
            byte[] m = axml(manifest("org.beispiel.karte", 4211, "4.2.1", 21,
                    "android.permission.INTERNET", "android.permission.ACCESS_FINE_LOCATION"), utf8);
            FremdApk.Manifest x = FremdApk.manifest(m);
            assertEquals("org.beispiel.karte", x.paket);
            assertEquals(4211, x.versionCode);
            assertEquals("4.2.1", x.versionName);
            assertEquals(21, x.minSdk);
            assertEquals(29, x.targetSdk);
            assertFalse(x.split);
            assertFalse(x.googleDienste);
            assertNull(x.sharedUserId);
            assertTrue(x.rechte.contains("android.permission.ACCESS_FINE_LOCATION"));
            assertEquals(2, x.rechte.size());
        }
    }

    @Test
    public void erkenntSplitSharedUidUndGoogleDienste() throws Exception {
        FremdApkTestDaten.Element m = manifest("org.beispiel.teil", 1, "1", 21);
        m.attr("split", 0, FremdApk.TYPE_STRING, "config.arm64_v8a");
        assertTrue(FremdApk.manifest(axml(m, true)).split);

        FremdApkTestDaten.Element s = manifest("org.beispiel.sys", 1, "1", 21);
        s.attr("sharedUserId", FremdApk.ATTR_SHARED_USER_ID, FremdApk.TYPE_STRING, "android.uid.system");
        assertEquals("android.uid.system", FremdApk.manifest(axml(s, true)).sharedUserId);

        FremdApkTestDaten.Element g = manifest("org.beispiel.g", 1, "1", 21);
        g.kind(new FremdApkTestDaten.Element("meta-data")
                .attr("name", FremdApk.ATTR_NAME, FremdApk.TYPE_STRING, "com.google.android.gms.version"));
        assertTrue(FremdApk.manifest(axml(g, true)).googleDienste);
    }

    @Test
    public void kaputtesManifestWirdAbgelehntNieAusnahme() {
        byte[] gut = axml(manifest("org.beispiel.a", 1, "1", 21), true);
        List<byte[]> faelle = new ArrayList<>();
        faelle.add(new byte[0]);
        faelle.add("kein xml".getBytes(StandardCharsets.UTF_8));
        faelle.add(java.util.Arrays.copyOf(gut, gut.length / 2));
        byte[] falscheGroesse = gut.clone();
        falscheGroesse[4] = (byte) 0xff;
        falscheGroesse[5] = (byte) 0xff;
        faelle.add(falscheGroesse);
        for (int i = 8; i < gut.length; i += 7) {   // jedes 7. Byte verfälschen: nie eine andere Ausnahme
            byte[] b = gut.clone();
            b[i] ^= 0x5a;
            faelle.add(b);
        }
        for (byte[] b : faelle) {
            try {
                FremdApk.manifest(b);
            } catch (FremdApk.Fehler f) {
                assertEquals("manifest", f.grund);
            } catch (Throwable t) {
                fail("unerwartet: " + t);
            }
        }
    }

    @Test
    public void apkLesenUndKeinApk() throws Exception {
        byte[] m = axml(manifest("org.beispiel.a", 7, "0.7", 21), true);
        assertEquals("org.beispiel.a", FremdApk.lies(datei(zip(m, "classes.dex"))).paket);
        try {
            FremdApk.lies(datei(zip(null, "classes.dex")));
            fail();
        } catch (FremdApk.Fehler f) {
            assertEquals("kein_apk", f.grund);
        }
        try {
            FremdApk.lies(datei("nur text".getBytes(StandardCharsets.UTF_8)));
            fail();
        } catch (FremdApk.Fehler f) {
            assertEquals("kein_apk", f.grund);
        }
    }

    @Test
    public void standAmGeraetNurLesendUndFailClosed() {
        List<String> befehle = new ArrayList<>();
        LauncherPaket.Geraet g = (b, s) -> {
            befehle.add(b);
            if (b.startsWith("cmd package list packages -s")) return "package:org.beispiel.x\n" + FremdApk.ENDE;
            if (b.startsWith("cmd package list packages")) {
                return "package:org.beispiel.xy versionCode:9\npackage:org.beispiel.x versionCode:12\n" + FremdApk.ENDE;
            }
            if (b.startsWith("pm path")) return "package:/data/app/org.beispiel.x-1/base.apk\n";
            return null;
        };
        FremdApk.Stand s = FremdApk.stand(g, "org.beispiel.x");
        assertTrue(s.bekannt);
        assertTrue(s.installiert);
        assertTrue(s.system);
        assertEquals(12, s.versionCode);
        assertEquals("/data/app/org.beispiel.x-1/base.apk", s.apkPfad);
        for (String b : befehle) {
            assertFalse(b, b.contains("install") || b.contains("uninstall") || b.contains("disable"));
        }
        // nicht installiert
        FremdApk.Stand n = FremdApk.stand((b, x) -> FremdApk.ENDE, "org.beispiel.neu");
        assertTrue(n.bekannt);
        assertFalse(n.installiert);
        // abgebrochen / leer → unbekannt
        assertFalse(FremdApk.stand((b, x) -> "", "org.beispiel.neu").bekannt);
        assertFalse(FremdApk.stand((b, x) -> null, "org.beispiel.neu").bekannt);
        // ungültiger Name nie in die Shell
        befehle.clear();
        assertFalse(FremdApk.stand(g, "org.x; rm -rf /").bekannt);
        assertTrue(befehle.isEmpty());
    }
}
