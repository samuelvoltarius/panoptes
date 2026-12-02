package at.greenchili.surfmate.auth;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import at.greenchili.surfmate.testutil.Quelltext;
import at.greenchili.surfmate.testutil.RepoWurzel;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Base64;

import org.junit.Test;

/**
 * 0.1.43.23 (aus upstream #1729, von Hand, ohne Shortcut-Tokens): {@code validateJwt} nimmt nach der
 * Signaturprüfung nur {@code typ "JWT"} an. Bilder-Token ({@code typ "THM"}) sind mit demselben Gerätegeheimnis
 * signiert, gelten aber nie als Sitzung; sie laufen weiter über {@code validateThumbToken}.
 */
public class JwtTypPruefungTest {

    private static String b64(String json) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(json.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    public void sitzungsHeaderWirdAngenommen() {
        // genau die Form aus generateJwt
        assertTrue(AuthManager.istSitzungsToken(b64("{\"alg\":\"HS256\",\"typ\":\"JWT\"}")));
        assertTrue(AuthManager.istSitzungsToken(b64("{\"typ\":\"JWT\",\"alg\":\"HS256\"}")));
        assertTrue(AuthManager.isSessionTokenType("JWT"));
    }

    @Test
    public void bilderTokenUndAndereTypenWerdenAbgelehnt() {
        assertFalse(AuthManager.istSitzungsToken(b64("{\"alg\":\"HS256\",\"typ\":\"THM\"}")));
        assertFalse(AuthManager.istSitzungsToken(b64("{\"alg\":\"HS256\",\"typ\":\"SCT\"}")));
        assertFalse(AuthManager.istSitzungsToken(b64("{\"alg\":\"HS256\",\"typ\":\"jwt\"}")));
        assertFalse(AuthManager.istSitzungsToken(b64("{\"alg\":\"HS256\",\"typ\":\"JWT \"}")));
        assertFalse(AuthManager.istSitzungsToken(b64("{\"alg\":\"HS256\"}")));
        assertFalse(AuthManager.istSitzungsToken(b64("{\"alg\":\"HS256\",\"typ\":1}")));
        assertFalse(AuthManager.istSitzungsToken(b64("{\"alg\":\"HS256\",\"typ\":null}")));
        assertFalse(AuthManager.isSessionTokenType(null));
        assertFalse(AuthManager.isSessionTokenType("THM"));
    }

    @Test
    public void kaputterHeaderIstKeineSitzung() {
        assertFalse(AuthManager.istSitzungsToken(null));
        assertFalse(AuthManager.istSitzungsToken(""));
        assertFalse(AuthManager.istSitzungsToken("%%%"));
        assertFalse(AuthManager.istSitzungsToken(b64("kein json")));
        assertFalse(AuthManager.istSitzungsToken(b64("[\"JWT\"]")));
    }

    @Test
    public void validateJwtPrueftTypNachDerSignaturUndVorDenClaims() throws Exception {
        String am = lies("app/src/main/java/at/greenchili/surfmate/auth/AuthManager.java");
        int start = am.indexOf("public static JwtValidation validateJwt(String jwt)");
        int ende = am.indexOf("static boolean isSessionTokenType", start);
        String v = am.substring(start, ende);
        int sig = v.indexOf("\"Invalid signature\"");
        int typ = v.indexOf("istSitzungsToken(parts[0])");
        int claims = v.indexOf("base64UrlDecode(parts[1])");
        assertTrue("Signaturprüfung vorhanden", sig > 0);
        assertTrue("typ-Prüfung nach der Signatur", typ > sig);
        assertTrue("typ-Prüfung vor den Claims", claims > typ);
        assertTrue(v.contains("\"Invalid token type\""));

        // Erzeuger: Sitzungen JWT, Bilder THM; die Bilder-Prüfung bleibt eigen
        assertTrue(am.contains("header.put(\"typ\", \"JWT\");"));
        assertTrue(am.contains("header.put(\"typ\", \"THM\");"));
        assertTrue(am.contains("if (!\"THM\".equals(header.optString(\"typ\"))) return false;"));
        // Shortcut-Tokens aus #1729 sind nicht übernommen
        assertFalse(am.contains("ShortcutToken"));
    }

    @Test
    public void bilderTokenLaufenWeiterUeberIhrenEigenenWeg() throws Exception {
        String mw = lies("app/src/main/java/at/greenchili/surfmate/server/AuthMiddleware.java");
        assertTrue(mw.contains("AuthManager.validateThumbToken(decoded, token)"));
        // Alle Aussteller von Bilder-Links nutzen signThumbToken, nie generateJwt
        for (String rel : new String[] {
                "app/src/main/java/at/greenchili/surfmate/surveillance/SurveillanceEngineGpu.java",
                "app/src/main/java/at/greenchili/surfmate/proximity/ProximityRecordingHandler.java",
                "app/src/main/java/at/greenchili/surfmate/parking/DaemonParkingEnvironment.java"}) {
            String q = lies(rel);
            assertTrue(rel, q.contains("signThumbToken("));
            assertFalse(rel, q.contains("AuthManager.generateJwt("));
            assertFalse(rel, q.contains(".generateJwt("));
        }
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
