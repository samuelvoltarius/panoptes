package at.greenchili.surfmate.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import at.greenchili.surfmate.testutil.Quelltext;
import at.greenchili.surfmate.testutil.RepoWurzel;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import org.json.JSONObject;
import org.junit.Test;

/**
 * 0.1.43.23: {@code GET /api/hotspot} liefert das Hotspot-Passwort nie mehr im Klartext. Es gibt nur
 * {@code activePasswordSet}; den Klartext liefert allein {@code POST /api/hotspot/password} mit
 * {@code {"zeigen":true}} nach einem Klick auf „Zeigen“.
 */
public class HotspotPasswortTest {

    private static final String HANDLER = "app/src/main/java/at/greenchili/surfmate/server/HotspotApiHandler.java";
    private static final String MANAGER = "app/src/main/java/at/greenchili/surfmate/network/HotspotManager.kt";
    private static final String SEITE_JS = "app/src/main/assets/web/shared/network.js";

    @Test
    public void statusTraegtNurFlags() throws Exception {
        JSONObject status = new JSONObject();
        HotspotApiHandler.putPasswordFlags(status, "geheim-1234", new JSONObject());
        assertTrue(status.getBoolean("activePasswordSet"));
        assertTrue(status.getBoolean("hasPassword"));
        assertFalse(status.has("activePassword"));
        assertFalse("Klartext darf in keinem Feld stehen", status.toString().contains("geheim-1234"));
        assertFalse("auch keine Länge", status.toString().contains("11"));
    }

    @Test
    public void ohneLivePasswortZaehltDasGespeicherte() throws Exception {
        JSONObject status = new JSONObject();
        HotspotApiHandler.putPasswordFlags(status, "", new JSONObject().put("password", "abcdefgh"));
        assertFalse(status.getBoolean("activePasswordSet"));
        assertTrue(status.getBoolean("hasPassword"));
        assertFalse(status.toString().contains("abcdefgh"));

        JSONObject leer = new JSONObject();
        HotspotApiHandler.putPasswordFlags(leer, null, null);
        assertFalse(leer.getBoolean("activePasswordSet"));
        assertFalse(leer.getBoolean("hasPassword"));
    }

    @Test
    public void klartextNurNachAusdruecklichemZeigen() {
        assertTrue(HotspotApiHandler.zeigenBestaetigt("{\"zeigen\":true}"));
        assertFalse(HotspotApiHandler.zeigenBestaetigt(null));
        assertFalse(HotspotApiHandler.zeigenBestaetigt(""));
        assertFalse(HotspotApiHandler.zeigenBestaetigt("{}"));
        assertFalse(HotspotApiHandler.zeigenBestaetigt("{\"zeigen\":false}"));
        assertFalse(HotspotApiHandler.zeigenBestaetigt("{\"zeigen\":\"ja\"}"));
        assertFalse(HotspotApiHandler.zeigenBestaetigt("kein json"));
    }

    @Test
    public void passwortWegLiegtHinterDenselbenWaechternWieDerStatus() {
        assertEquals("/api/hotspot/password", HotspotApiHandler.PFAD_PASSWORT);
        // Handy-Web: Präfix /api/hotspot gesperrt
        assertTrue(WebHandyGuard.blocks("POST", HotspotApiHandler.PFAD_PASSWORT));
        // PC-Web: schreibende Wege nur per Erlaubnisliste, dieser ist nicht darin
        assertTrue(WebHandyGuard.pcBlocks("POST", HotspotApiHandler.PFAD_PASSWORT));
        // Kopplungen: Erlaubnisliste, Pfad nicht geöffnet
        assertTrue(ExternGuard.blocks("POST", HotspotApiHandler.PFAD_PASSWORT));
        assertTrue(ExternGuard.blocks("GET", "/api/hotspot"));
    }

    @Test
    public void quelltextGibtDenSchluesselNurImEigenenWegAus() throws Exception {
        String handler = lies(HANDLER);
        String status = handler.substring(handler.indexOf("private static boolean handleStatus"),
                handler.indexOf("static String[] resolveCredentials"));
        assertFalse(status.contains("\"activePassword\""));
        assertFalse(status.contains("creds[1])"));
        assertTrue(status.contains("putPasswordFlags(status, creds[1], cfg)"));
        // Der Klartext-Weg antwortet nur same-origin und ohne Cache
        String weg = handler.substring(handler.indexOf("private static boolean handlePassword"),
                handler.indexOf("static boolean zeigenBestaetigt"));
        assertTrue(weg.contains("zeigenBestaetigt(body)"));
        assertTrue(weg.contains("sendJsonNoCors"));
        assertFalse("kein Wert ins Log", weg.contains("creds[1]);\n            logger"));

        String manager = lies(MANAGER);
        String snapshot = manager.substring(manager.indexOf("fun snapshot()"), manager.indexOf("fun enable("));
        assertFalse(snapshot.contains("out.put(\"activePassword\""));
        assertTrue(snapshot.contains("activePasswordSet"));

        String js = lies(SEITE_JS);
        assertFalse(js.contains("s.activePassword ||"));
        assertTrue(js.contains("/api/hotspot/password"));
        assertTrue(js.contains("zeigen: true"));
        // keine Teilmaske mehr (früher: letzte zwei Zeichen sichtbar)
        assertFalse(js.contains("pw.slice(-2)"));
    }

    private static String lies(String rel) throws Exception {
        Path p = Paths.get(System.getProperty("user.dir")).toAbsolutePath().normalize();
        while (p != null) {
            Path c = p.resolve(rel);
            if (Files.isRegularFile(c)) return Quelltext.lies(c);
            Path m = p.resolve(rel.replaceFirst("^app/", ""));
            if (Files.isRegularFile(m)) return Quelltext.lies(m);
            p = RepoWurzel.hoch(p);
        }
        throw new AssertionError("nicht gefunden: " + rel);
    }
}
