package at.greenchili.surfmate.appupdate;

import static at.greenchili.surfmate.appupdate.FremdApkTestDaten.axml;
import static at.greenchili.surfmate.appupdate.FremdApkTestDaten.manifest;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Collections;

/** 0.1.43.30 Apps installieren: die eine Entscheidung (rein). */
public class FremdApkRegelTest {

    static final String Z = "a1b2c3d4e5f60718293a4b5c6d7e8f90a1b2c3d4e5f60718293a4b5c6d7e8f90";
    static final String Z2 = "0000000000000000000000000000000000000000000000000000000000000001";
    static final FremdApk.Stand NEU = new FremdApk.Stand(true, false, false, 0, null);

    static FremdApk.Manifest m(String paket, long vc, int minSdk, String... rechte) throws Exception {
        return FremdApk.manifest(axml(manifest(paket, vc, "1.0", minSdk, rechte), true));
    }

    static FremdApkRegel.Urteil pruefe(FremdApk.Manifest m, FremdApk.Stand s, String zertInst) {
        return FremdApkRegel.pruefe(1000, m, Z, s, zertInst, 29, Collections.<String>emptySet());
    }

    @Test
    public void neueAppGehtMitWarnungHerkunftUnbekannt() throws Exception {
        FremdApkRegel.Urteil u = pruefe(m("org.beispiel.karte", 5, 21), NEU, null);
        assertNull(u.grund);
        assertFalse(u.update);
        assertEquals(Collections.singletonList("herkunft_unbekannt"), u.warnungen);
        // steht der Fingerabdruck belegt im Katalog, fällt nur diese Warnung weg
        FremdApkRegel.Urteil k = FremdApkRegel.pruefe(1000, m("org.beispiel.karte", 5, 21), Z, NEU, null, 29,
                Collections.singleton(Z));
        assertTrue(k.warnungen.isEmpty());
    }

    @Test
    public void geschuetztePaketeNie() throws Exception {
        for (String p : new String[]{"at.greenchili.surfmate", "at.greenchili.panoptes.launcher", "com.byd.launcher",
                "com.bydauto.x", "com.android.settings", "android.ext.x", "com.google.android.gms",
                "com.tailscale.ipn", "moe.shizuku.privileged.api", "at.greenchili.irgendwas"}) {
            assertTrue(p, FremdApkRegel.geschuetzt(p));
            assertEquals(p, "geschuetzt", pruefe(m(p, 5, 21), NEU, null).grund);
        }
        assertFalse(FremdApkRegel.geschuetzt("net.osmand.plus"));
    }

    @Test
    public void ablehnungen() throws Exception {
        FremdApk.Manifest ok = m("org.beispiel.a", 5, 21);
        assertEquals("leer", FremdApkRegel.pruefe(0, ok, Z, NEU, null, 29, null).grund);
        assertEquals("zu_gross", FremdApkRegel.pruefe(FremdApkRegel.MAX_BYTES + 1, ok, Z, NEU, null, 29, null).grund);
        assertEquals("kein_apk", FremdApkRegel.pruefe(10, null, Z, NEU, null, 29, null).grund);
        assertEquals("signatur_unlesbar", FremdApkRegel.pruefe(10, ok, null, NEU, null, 29, null).grund);
        assertEquals("signatur_unlesbar", FremdApkRegel.pruefe(10, ok, "xyz", NEU, null, 29, null).grund);
        assertEquals("android_zu_alt", pruefe(m("org.beispiel.a", 5, 30), NEU, null).grund);
        assertEquals("version_fehlt", pruefe(m("org.beispiel.a", 0, 21), NEU, null).grund);
        assertEquals("stand_unbekannt", pruefe(ok, null, null).grund);
        assertEquals("stand_unbekannt", pruefe(ok, new FremdApk.Stand(false, false, false, 0, null), null).grund);
        FremdApkTestDaten.Element sp = manifest("org.beispiel.s", 1, "1", 21);
        sp.attr("split", 0, FremdApk.TYPE_STRING, "config.de");
        assertEquals("split_apk", pruefe(FremdApk.manifest(axml(sp, true)), NEU, null).grund);
        FremdApkTestDaten.Element su = manifest("org.beispiel.s", 1, "1", 21);
        su.attr("sharedUserId", FremdApk.ATTR_SHARED_USER_ID, FremdApk.TYPE_STRING, "android.uid.system");
        assertEquals("system_uid", pruefe(FremdApk.manifest(axml(su, true)), NEU, null).grund);
    }

    @Test
    public void updatesNurMitGleicherSignaturNieAelterNieSystem() throws Exception {
        FremdApk.Stand inst = new FremdApk.Stand(true, true, false, 5, "/data/app/x/base.apk");
        assertEquals("fremde_signatur", pruefe(m("org.beispiel.a", 6, 21), inst, Z2).grund);
        assertEquals("signatur_installiert_unlesbar", pruefe(m("org.beispiel.a", 6, 21), inst, null).grund);
        assertEquals("aelter", pruefe(m("org.beispiel.a", 4, 21), inst, Z).grund);
        FremdApk.Stand sys = new FremdApk.Stand(true, true, true, 5, "/system/app/x.apk");
        assertEquals("system_app", pruefe(m("org.beispiel.a", 6, 21), sys, Z).grund);
        FremdApkRegel.Urteil u = pruefe(m("org.beispiel.a", 6, 21), inst, Z);
        assertNull(u.grund);
        assertTrue(u.update);
        FremdApkRegel.Urteil gleich = pruefe(m("org.beispiel.a", 5, 21), inst, Z);
        assertNull(gleich.grund);
        assertTrue(gleich.warnungen.contains("gleiche_version"));
    }

    @Test
    public void sensibleRechteUndGoogleWerdenGewarnt() throws Exception {
        FremdApkRegel.Urteil u = pruefe(m("org.beispiel.a", 5, 21, "android.permission.INTERNET",
                "android.permission.CAMERA", "android.permission.REQUEST_INSTALL_PACKAGES"), NEU, null);
        assertNull(u.grund);
        assertTrue(u.warnungen.contains("rechte"));
        assertEquals(2, u.sensibleRechte.size());
        assertFalse(u.sensibleRechte.contains("android.permission.INTERNET"));
    }

    @Test
    public void katalogNurOffizielleQuellenUndKeineFremdenApks() throws Exception {
        assertTrue(ApkKatalog.LISTE.size() >= 5);
        for (ApkKatalog.Eintrag e : ApkKatalog.LISTE) {
            assertTrue(e.id, e.fdroid != null || e.hersteller != null);
            for (String u : new String[]{e.fdroid, e.hersteller}) {
                if (u == null) continue;
                assertTrue(u, u.startsWith("https://"));
                assertFalse("keine APK-Spiegel: " + u, u.toLowerCase().endsWith(".apk"));
                assertFalse("kein Google Play: " + u, u.contains("play.google") || u.contains("apkpure")
                        || u.contains("apkmirror") || u.contains("aurora"));
            }
            assertFalse(e.paket, FremdApkRegel.geschuetzt(e.paket));
            assertTrue("nur ohne Google-Dienste", "nein".equals(e.google) || "teilweise".equals(e.google));
        }
        assertEquals("osmand", ApkKatalog.zuPaket("net.osmand.plus").id);
        assertTrue(ApkKatalog.zertifikate("net.osmand.plus").isEmpty());
    }
}
