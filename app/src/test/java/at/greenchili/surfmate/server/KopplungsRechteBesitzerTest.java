package at.greenchili.surfmate.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import at.greenchili.surfmate.auth.Kopplungen;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.util.Arrays;
import java.util.List;

/**
 * 0.1.43.28 (03.12.): Rechte gekoppelter Geräte auch vom Besitzer-Handy (iPhone-Web-App) setzen, Art {@code web}
 * trägt „route“. Erlaubt und verboten: nur Besitzer + Signatur, nie sich selbst, nie {@code besitzer}, nie neue
 * Nur-Display-Rechte, nie einen anderen Besitzer; alle anderen gekoppelten Geräte 403; ExternGuard sonst unverändert.
 */
public class KopplungsRechteBesitzerTest {

    static final long JETZT = 1_800_000_000_000L;
    static final String P = BesitzerApiHandler.GERAET_RECHTE;

    private Kopplungen k;
    private final java.util.List<String> meldungen = new java.util.ArrayList<>();
    private String besitzer, zweit, web, cockpit, ha, pc;

    @Before
    public void auf() {
        Kopplungen.besitzerMelder = null;
        Kopplungen.besitzerFrageMelder = null;
        k = new Kopplungen(new BesitzerHandyTest.Mem());
        besitzer = k.anlegen("Projektinhaber iPhone", "handy", JETZT - 60_000L, true);
        zweit = k.anlegen("Zweit", "handy", JETZT - 50_000L, true);
        web = k.anlegen("Browser (Telegram)", "web", JETZT - 40_000L);
        cockpit = k.anlegen("Cockpit", "cockpit", JETZT - 30_000L);
        ha = k.anlegen("Home Assistant", "homeassistant", JETZT - 20_000L);
        pc = k.anlegen("PC", "pc", JETZT - 10_000L);
        BesitzerApiHandler.kopplungen = k;
        BesitzerApiHandler.wirkung = new BesitzerApiHandler.Wirkung() {
            @Override public void melde(String text) { meldungen.add(text); }
        };
        BesitzerApiHandler.ratenlimitLeeren();
    }

    @After
    public void ab() {
        BesitzerApiHandler.kopplungen = null;
        BesitzerApiHandler.wirkung = new BesitzerApiHandler.Wirkung() { };
        BesitzerApiHandler.ratenlimitLeeren();
    }

    private static JSONObject body(String id, String... rechte) throws Exception {
        return new JSONObject().put("bestaetigt", true).put("id", id).put("rechte", new JSONArray(Arrays.asList(rechte)));
    }

    private JSONObject signiert(String kid, JSONObject b) throws Exception {
        return BesitzerApiHandler.antwort("POST", P,
                BesitzerSignaturHilfe.signiert(k, kid, P, b, JETZT).toString(), kid, JETZT);
    }

    // ------------------------------------------------------------------ Grundlagen

    @Test
    public void nurErsteHandyKopplungIstBesitzer() {
        assertTrue(k.istBesitzer(besitzer));
        assertFalse(k.istBesitzer(zweit));
        assertFalse(k.istBesitzer(web));
    }

    @Test
    public void webTraegtNurRouteStandardAus() {
        assertEquals(Arrays.asList(Kopplungen.RECHT_ROUTE), Kopplungen.rechteDerArt("web"));
        assertFalse(k.hatRecht(web, Kopplungen.RECHT_ROUTE));
        assertTrue(k.rechte(web).isEmpty());
        // Display / Login: wie bisher über rechteSetzen
        assertTrue(k.rechteSetzen(web, Arrays.asList("route", "kamera", "web", "besitzer", "klima")));
        assertEquals(Arrays.asList("route"), k.rechte(web));
        assertTrue(k.hatRecht(web, Kopplungen.RECHT_ROUTE));
        // Web-Sitzung hängt weiter an der Art, nicht am gespeicherten „web“
        assertTrue(k.darfWebSitzung(web));
        assertTrue(k.rechteSetzen(web, Arrays.<String>asList()));
        assertFalse(k.hatRecht(web, Kopplungen.RECHT_ROUTE));
        assertTrue(k.darfWebSitzung(web));
    }

    @Test
    public void webUmkreisInDerWebSitzungNurMitRoute() throws Exception {
        assertEquals(Kopplungen.RECHT_ROUTE, WebSitzungRechte.noetig("POST", "/api/navi/umkreis"));
        assertEquals(403, WebSitzungRechte.pruefe("POST", "/api/navi/umkreis", "{}", web, k, JETZT).optInt("status"));
        k.rechteSetzen(web, Arrays.asList("route"));
        assertEquals(null, WebSitzungRechte.pruefe("POST", "/api/navi/umkreis", "{}", web, k, JETZT));
    }

    // ------------------------------------------------------------------ erlaubt

    @Test
    public void besitzerSetztRouteFuerWebMitSignatur() throws Exception {
        JSONObject r = signiert(besitzer, body(web, "route"));
        assertTrue(r.toString(), r.optBoolean("ok"));
        assertEquals(Arrays.asList("route"), k.rechte(web));
        assertEquals("[\"route\"]", r.optJSONArray("rechte").toString());
        assertEquals(1, meldungen.size());
        assertTrue(meldungen.get(0), meldungen.get(0).contains("Browser (Telegram)"));
        // und wieder aus (Entziehen)
        assertTrue(signiert(besitzer, body(web)).optBoolean("ok"));
        assertTrue(k.rechte(web).isEmpty());
    }

    @Test
    public void besitzerSetztRechteAndererArten() throws Exception {
        assertTrue(signiert(besitzer, body(cockpit, "tacho", "launcher")).optBoolean("ok"));
        assertEquals(Arrays.asList("tacho", "launcher"), k.rechte(cockpit));
        assertTrue(signiert(besitzer, body(ha, "geraete")).optBoolean("ok"));
        assertEquals(Arrays.asList("geraete"), k.rechte(ha));
        assertTrue(signiert(besitzer, body(pc, "web", "einstellungen")).optBoolean("ok"));
        assertTrue(signiert(besitzer, body(zweit, "push", "route", "kamera")).optBoolean("ok"));
        assertEquals(new java.util.HashSet<>(Arrays.asList("push", "route", "kamera")), new java.util.HashSet<>(k.rechte(zweit)));
    }

    @Test
    public void nurDisplayRechteBleibenWennSchonDaUndDuerfenWeg() throws Exception {
        // zweit hat klima/zusperren aus dem Handy-Standard (am Auto vergeben)
        assertTrue(k.rechte(zweit).contains("klima"));
        assertTrue(signiert(besitzer, body(zweit, "klima", "push")).optBoolean("ok"));
        assertEquals(Arrays.asList("klima", "push"), k.rechte(zweit));
        assertTrue(signiert(besitzer, body(zweit, "push")).optBoolean("ok"));
        assertFalse(k.hatRecht(zweit, "klima"));
    }

    // ------------------------------------------------------------------ verboten

    @Test
    public void ohneSignaturOderBestaetigungNicht() throws Exception {
        BesitzerSignaturHilfe.paar(k, besitzer);
        JSONObject r = BesitzerApiHandler.antwort("POST", P, body(web, "route").toString(), besitzer, JETZT);
        assertEquals("signatur_noetig", r.optString("grund"));
        assertEquals(403, r.optInt("_status"));
        JSONObject ohne = body(web, "route").put("bestaetigt", false);
        assertEquals("bestaetigung", BesitzerApiHandler.antwort("POST", P, ohne.toString(), besitzer, JETZT).optString("grund"));
        assertTrue(k.rechte(web).isEmpty());
    }

    @Test
    public void signaturGiltNurFuerGenauDiesesZielUndDieseRechte() throws Exception {
        // Weg dazwischen tauscht Ziel bzw. Rechte nach dem Signieren
        JSONObject s = BesitzerSignaturHilfe.signiert(k, besitzer, P, body(web, "route"), JETZT);
        JSONObject getauscht = new JSONObject(s.toString()).put("id", cockpit).put("rechte", new JSONArray().put("kamera"));
        JSONObject r = BesitzerApiHandler.antwort("POST", P, getauscht.toString(), besitzer, JETZT);
        assertFalse(r.optBoolean("ok"));
        assertEquals(403, r.optInt("_status"));
        assertTrue(k.rechte(cockpit).isEmpty());
        assertEquals("besitzer.geraeterechte:id=abc;rechte=kamera,route", BesitzerSignatur.zweck(P,
                new JSONObject().put("id", "abc").put("rechte", new JSONArray().put("route").put("kamera"))));
    }

    @Test
    public void nichtBesitzerBekommt403() throws Exception {
        for (String kid : new String[]{zweit, web, cockpit, ha, pc, null, "unbekannt"}) {
            JSONObject r = BesitzerApiHandler.antwort("POST", P,
                    body(web, "route").toString(), kid, JETZT);
            assertEquals(String.valueOf(kid), 403, r.optInt("_status"));
            assertFalse(r.optBoolean("ok"));
        }
        assertTrue(k.rechte(web).isEmpty());
        // auch direkt in Kopplungen
        assertEquals(Kopplungen.GERAET_NICHT_BESITZER, k.besitzerGeraetRechte(zweit, web, Arrays.asList("route")));
    }

    @Test
    public void keinSelbstHochstufen() throws Exception {
        // Besitzer nicht über diesen Weg (eigene Rechte: /besitzer/rechte)
        JSONObject r = signiert(besitzer, body(besitzer, "klima", "aufsperren", "kamera"));
        assertEquals("selbst", r.optString("grund"));
        assertEquals(403, r.optInt("_status"));
        // Nicht-Besitzer gibt sich nichts (auch nicht mit eigener Signatur)
        JSONObject z = signiert(zweit, body(zweit, "kamera", "besitzer"));
        assertEquals("nur_besitzer", z.optString("grund"));
        assertFalse(k.hatRecht(zweit, "kamera"));
        assertFalse(k.istBesitzer(zweit));
        assertEquals(Kopplungen.GERAET_NICHT_BESITZER, k.besitzerGeraetRechte(zweit, zweit, Arrays.asList("kamera")));
    }

    @Test
    public void besitzerRechtNieVergebbarUndKeinAndererBesitzer() throws Exception {
        assertEquals("recht", signiert(besitzer, body(zweit, "besitzer")).optString("grund"));
        assertFalse(k.istBesitzer(zweit));
        // zweiter Besitzer (weitergegeben) bleibt unangetastet
        k.besitzerWeitergeben(besitzer, zweit);
        assertTrue(k.istBesitzer(zweit));
        assertEquals("besitzer_ziel", signiert(besitzer, body(zweit, "push")).optString("grund"));
        assertTrue(k.istBesitzer(zweit));
    }

    @Test
    public void nurRechteDerArtUndNieNeueDisplayRechte() throws Exception {
        assertEquals("recht", signiert(besitzer, body(web, "kamera")).optString("grund"));
        assertEquals("recht", signiert(besitzer, body(web, "web")).optString("grund"));
        assertEquals("recht", signiert(besitzer, body(cockpit, "klima")).optString("grund"));
        assertEquals("recht", signiert(besitzer, body(ha, "unbekannt")).optString("grund"));
        assertEquals("recht_nur_display", signiert(besitzer, body(ha, "geraete", "geraete_steuern")).optString("grund"));
        k.rechteSetzen(zweit, Arrays.asList("push"));
        for (String x : Kopplungen.NUR_DISPLAY_RECHTE) {
            if (!Kopplungen.rechteDerArt("handy").contains(x)) continue;
            BesitzerApiHandler.ratenlimitLeeren();   // eigenes Ratenlimit (10/min) nicht mitprüfen
            assertEquals(x, "recht_nur_display", signiert(besitzer, body(zweit, "push", x)).optString("grund"));
        }
        assertEquals(Arrays.asList("push"), k.rechte(zweit));
        assertTrue(k.rechte(web).isEmpty());
        assertTrue(k.rechte(cockpit).isEmpty());
        assertTrue(k.rechte(ha).isEmpty());
    }

    @Test
    public void supportNieFuerAndereGeraete() throws Exception {
        assertTrue(Kopplungen.NIE_FUER_ANDERE.contains("support"));
        assertEquals("recht", signiert(besitzer, body(zweit, "push", "support")).optString("grund"));
        assertEquals("recht", signiert(besitzer, body(cockpit, "support")).optString("grund"));
        assertFalse(k.rechte(zweit).contains("support"));
        assertEquals(Kopplungen.GERAET_RECHT, k.besitzerGeraetRechte(besitzer, zweit, Arrays.asList("support")));
    }

    @Test
    public void unbekanntesZielUndFehlendeListe() throws Exception {
        assertEquals(404, signiert(besitzer, body("gibtsnicht", "route")).optInt("_status"));
        JSONObject ohneListe = new JSONObject().put("bestaetigt", true).put("id", web);
        assertEquals("rechte", signiert(besitzer, ohneListe).optString("grund"));
        assertEquals(405, BesitzerApiHandler.antwort("GET", P, "", besitzer, JETZT).optInt("_status"));
    }

    // ------------------------------------------------------------------ Guards: sonst unverändert streng

    @Test
    public void externGuardNurHandyErreichtDenPfad() {
        assertFalse(ExternGuard.blocks("POST", P, "handy"));
        for (String art : new String[]{"cockpit", "homeassistant", "dienst", "pc", "web", null}) {
            assertTrue(String.valueOf(art), ExternGuard.blocks("POST", P, art));
        }
        assertTrue(ExternGuard.blocks("GET", P, "handy"));
        assertEquals(null, ExternGuard.noetigesRecht(P));
        // Kopplungsverwaltung bleibt für jede Kopplung zu
        for (String art : new String[]{"handy", "cockpit", "homeassistant", "dienst", "pc", "web"}) {
            assertTrue(art, ExternGuard.blocks("POST", "/api/kopplung/rechte", art));
            assertTrue(art, ExternGuard.blocks("GET", "/api/kopplungen", art));
            assertTrue(art, ExternGuard.blocks("POST", "/api/kopplung/widerrufen", art));
            assertTrue(art, ExternGuard.blocks("POST", "/api/system/tailscale", art));
            assertTrue(art, ExternGuard.blocks("POST", "/api/notzugang", art));
        }
        // umkreis wie bisher: nur Handy-Kopplung, Recht „route“
        assertFalse(ExternGuard.blocks("POST", "/api/navi/umkreis", "handy"));
        assertTrue(ExternGuard.blocks("POST", "/api/navi/umkreis", "web"));
        assertEquals(Kopplungen.RECHT_ROUTE, ExternGuard.noetigesRecht("/api/navi/umkreis"));
    }

    @Test
    public void webSitzungKommtNieAnDieVerwaltung() {
        assertTrue(WebHandyGuard.blocks("POST", P));
        assertTrue(WebHandyGuard.blocks("POST", "/api/kopplung/rechte"));
        assertTrue(WebHandyGuard.blocks("GET", "/api/kopplungen"));
        assertTrue(WebHandyGuard.pcBlocks("POST", P));
        assertTrue(WebHandyGuard.pcBlocks("POST", "/api/kopplung/rechte"));
    }

    @Test
    public void loginWegUnveraendertNurOhneKopplung() throws Exception {
        String e = at.greenchili.surfmate.testutil.Quelltext.lies(java.nio.file.Paths.get(
                "src/main/java/at/greenchili/surfmate/server/EinstellungenApiHandler.java"));
        int i = e.indexOf("pathOnly.equals(\"/api/kopplung/rechte\")");
        String block = e.substring(i, i + 1200);
        assertTrue(block.contains("if (AuthMiddleware.isExternRequest()) return verboten(out);"));
        assertTrue(block.contains("!AuthMiddleware.isDirektAmAuto()"));
    }

    @Test
    public void befehlsLogNimmtZielUndRechte() throws Exception {
        String b = at.greenchili.surfmate.testutil.Quelltext.lies(java.nio.file.Paths.get(
                "src/main/java/at/greenchili/surfmate/server/BefehlsLog.java"));
        assertTrue(b.contains("pfad.equals(BesitzerApiHandler.GERAET_RECHTE)"));
        String kq = at.greenchili.surfmate.testutil.Quelltext.lies(java.nio.file.Paths.get(
                "src/main/java/at/greenchili/surfmate/auth/Kopplungen.java"));
        assertTrue(kq.contains("BefehlsLog.ereignis(\"besitzer.geraeterechte\""));
    }

    @Test
    public void systemSeiteHatWebBlockUndHinweis() throws Exception {
        String s = at.greenchili.surfmate.testutil.Quelltext.lies(java.nio.file.Paths.get(
                "src/main/assets/web/local/system.html"));
        assertTrue(s.contains("['cockpit', 'homeassistant', 'dienst', 'web'].indexOf(g.art) >= 0 ? self.fremdBlock(g)"));
        assertTrue(s.contains("g.art === 'web' ? ['route']"));
        assertTrue(s.contains("id=\"pairNurLogin\""));
        List<String> sprachen = Arrays.asList("de", "en", "fr", "it", "nl", "es", "pt", "tr", "pl", "hu");
        for (String l : sprachen) {
            JSONObject j = new JSONObject(at.greenchili.surfmate.testutil.Quelltext.lies(java.nio.file.Paths.get(
                    "src/main/assets/web/i18n/" + l + ".json")));
            JSONObject sys = j.getJSONObject("system");
            for (String key : new String[]{"web_recht_route", "web_route_confirm", "paired_nur_login"}) {
                assertTrue(l + ":" + key, sys.optString(key).length() > 10);
            }
            JSONObject srv = new JSONObject(at.greenchili.surfmate.testutil.Quelltext.lies(java.nio.file.Paths.get(
                    "src/main/assets/server-i18n/" + l + ".json")));
            assertTrue(l, srv.getJSONObject("besitzer").optString("rechte_geraet").contains("{2}"));
        }
    }
}
