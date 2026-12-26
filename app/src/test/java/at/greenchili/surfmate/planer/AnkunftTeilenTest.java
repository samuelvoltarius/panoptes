package at.greenchili.surfmate.planer;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.json.JSONObject;
import org.junit.Test;

import java.io.File;
import java.time.ZoneId;
import java.util.concurrent.AbstractExecutorService;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * V-5 „Ankunft teilen“ (0.1.43.39): Anfrage und Antwort gegen die gemeinsamen Vertragsbeispiele
 * {@code vertraege/auto-planer/eta*.json} (panoptes-gemeinsam f7bd61d), Ablauf teilen/aktualisieren/beenden,
 * nie eine Position.
 */
public class AnkunftTeilenTest {

    private static final ZoneId WIEN = ZoneId.of("Europe/Vienna");
    private static final String[] TOKEN = {PlanerSchluessel.KOPF_GERAET, "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"};

    private static JSONObject vertrag(String name) throws Exception {
        return new JSONObject(GemeinsamFahrzeugeTest.lies(GemeinsamFahrzeugeTest.gemeinsam("vertraege/auto-planer/" + name)));
    }

    /** Führt sofort aus (Hintergrund im Test synchron). */
    static final class Sofort extends AbstractExecutorService {
        public void execute(Runnable r) { r.run(); }
        public void shutdown() { }
        public List<Runnable> shutdownNow() { return Collections.emptyList(); }
        public boolean isShutdown() { return false; }
        public boolean isTerminated() { return false; }
        public boolean awaitTermination(long l, TimeUnit u) { return true; }
    }

    static final class Netz implements AutoZustand.Netz {
        final List<String> ops = new ArrayList<>();
        final List<JSONObject> bodies = new ArrayList<>();
        int code = 200;
        boolean weg;
        public PlanerVerbindung.Antwort post(String op, String[] token, JSONObject body) {
            ops.add(op);
            bodies.add(body);
            if (weg) return null;
            try {
                if (op.equals(AnkunftTeilen.OP_BEENDEN)) return new PlanerVerbindung.Antwort(code, vertrag("eta-beenden.antwort.json"));
                JSONObject a = vertrag("eta.antwort.json");
                a.put("id", "AbC_12-xyz").put("link", "/ev/eta/AbC_12-xyz");
                return new PlanerVerbindung.Antwort(code, a);
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        }
    }

    static final class Env implements AnkunftTeilen.Umgebung {
        String[] token = TOKEN;
        public String autoId() { return "a-0123456789abcdef"; }
        public String[] token() { return token; }
        public ZoneId zone() { return WIEN; }
    }

    private static JSONObject stand(int restS, String ziel, String stopp) throws Exception {
        JSONObject o = new JSONObject().put("rest_s", restS).put("ziel", ziel);
        if (stopp != null) o.put("stopp", stopp);
        return o;
    }

    @Test
    public void anfrageWieVertrag() throws Exception {
        JSONObject soll = vertrag("eta.anfrage.json");
        long an = java.time.OffsetDateTime.parse(soll.getString("ankunft")).toInstant().toEpochMilli();
        JSONObject ist = AnkunftTeilen.anfrage(soll.getString("auto"), soll.getString("ziel"), an,
                soll.getJSONObject("naechster_stopp").getString("name"), WIEN);
        Iterator<String> it = ist.keys();
        while (it.hasNext()) {
            String k = it.next();
            assertTrue("Feld nicht im Vertrag: " + k, soll.has(k));
        }
        assertEquals(soll.getString("auto"), ist.getString("auto"));
        assertEquals(soll.getString("ziel"), ist.getString("ziel"));
        assertEquals(soll.getString("ankunft"), ist.getString("ankunft"));
        assertEquals(soll.getJSONObject("naechster_stopp").getString("name"), ist.getJSONObject("naechster_stopp").getString("name"));
        String text = ist.toString();
        for (String verboten : new String[]{"lat", "lng", "lon", "position"}) assertFalse(verboten, text.contains(verboten));
    }

    @Test
    public void beendenWieVertrag() throws Exception {
        JSONObject soll = vertrag("eta-beenden.anfrage.json");
        assertEquals(1, soll.length());
        assertTrue(soll.has("auto"));
    }

    @Test
    public void linkNurPlanerPfad() {
        assertEquals("https://byd.serveone.at/ev/eta/AbC_12-xyz", AnkunftTeilen.linkVoll("/ev/eta/AbC_12-xyz"));
        assertNull(AnkunftTeilen.linkVoll("https://fremd.example/ev/eta/x"));
        assertNull(AnkunftTeilen.linkVoll("/ev/eta/<link-id>"));
        assertNull(AnkunftTeilen.linkVoll("/ev/eta/a/../b"));
        assertNull(AnkunftTeilen.linkVoll(null));
    }

    @Test
    public void ohneFuehrungKeinTeilen() throws Exception {
        Netz n = new Netz();
        AnkunftTeilen a = new AnkunftTeilen(n, new Env(), new Sofort());
        JSONObject r = a.teilen(1_000_000L);
        assertFalse(r.getBoolean("ok"));
        assertEquals("keine_fuehrung", r.getString("grund"));
        assertTrue(n.ops.isEmpty());
    }

    @Test
    public void standAlleinSendetNichts() throws Exception {
        Netz n = new Netz();
        AnkunftTeilen a = new AnkunftTeilen(n, new Env(), new Sofort());
        a.stand(stand(1800, "Wien", null), 1_000_000L);
        a.stand(stand(1500, "Wien", null), 1_300_000L);
        assertTrue("ohne Tipp geht nichts hinaus", n.ops.isEmpty());
        JSONObject s = a.status(1_300_000L);
        assertTrue(s.getBoolean("fuehrung"));
        assertFalse(s.getBoolean("teilt"));
        assertFalse(s.has("link"));
    }

    @Test
    public void teilenAktualisierenBeenden() throws Exception {
        Netz n = new Netz();
        AnkunftTeilen a = new AnkunftTeilen(n, new Env(), new Sofort());
        long t = 1_765_000_000_000L;
        a.stand(stand(1800, "Wien", "Ladesäule Melk"), t);
        JSONObject r = a.teilen(t + 1000);
        assertTrue(r.toString(), r.getBoolean("ok"));
        assertEquals("https://byd.serveone.at/ev/eta/AbC_12-xyz", r.getString("link"));
        assertEquals(Collections.singletonList("eta"), n.ops);
        assertEquals("Ladesäule Melk", n.bodies.get(0).getJSONObject("naechster_stopp").getString("name"));

        // gleich darauf: nicht fällig
        a.stand(stand(1790, "Wien", "Ladesäule Melk"), t + 11_000);
        assertEquals(1, n.ops.size());
        // Sprung (Stau): sofort
        a.stand(stand(1790 + 600, "Wien", null), t + 21_000);
        assertEquals(2, n.ops.size());
        // nach 2 min: wieder
        a.stand(stand(2000, "Wien", null), t + 21_000 + AnkunftTeilen.NEU_SENDEN_MS);
        assertEquals(3, n.ops.size());

        // Führung zu Ende → einmal beenden
        a.stand(new JSONObject().put("ende", true), t + 300_000);
        assertEquals("eta-beenden", n.ops.get(n.ops.size() - 1));
        assertEquals(4, n.ops.size());
        JSONObject s = a.status(t + 300_000);
        assertFalse(s.getBoolean("fuehrung"));
        assertFalse(s.getBoolean("teilt"));
        assertFalse(s.has("link"));
    }

    @Test
    public void ohneSchluesselKlareMeldung() throws Exception {
        Netz n = new Netz();
        Env e = new Env();
        e.token = null;
        AnkunftTeilen a = new AnkunftTeilen(n, e, new Sofort());
        a.stand(stand(600, "Linz", null), 5_000L);
        JSONObject r = a.teilen(6_000L);
        assertFalse(r.getBoolean("ok"));
        assertEquals("kein_schluessel", r.getString("grund"));
        assertTrue(n.ops.isEmpty());
    }

    @Test
    public void netzWegKlareMeldung() throws Exception {
        Netz n = new Netz();
        n.weg = true;
        AnkunftTeilen a = new AnkunftTeilen(n, new Env(), new Sofort());
        a.stand(stand(600, "Linz", null), 5_000L);
        JSONObject r = a.teilen(6_000L);
        assertFalse(r.getBoolean("ok"));
        assertEquals("kein_netz", r.getString("grund"));
        assertFalse(r.getBoolean("teilt"));
    }

    @Test
    public void unsinnWirdAbgelehnt() throws Exception {
        AnkunftTeilen a = new AnkunftTeilen(new Netz(), new Env(), new Sofort());
        assertFalse(a.stand(stand(-1, "Wien", null), 1L).getBoolean("ok"));
        assertFalse(a.stand(stand(100, "  ", null), 1L).getBoolean("ok"));
        assertFalse(a.stand(stand((int) AnkunftTeilen.REST_MAX_S + 1, "Wien", null), 1L).getBoolean("ok"));
        assertEquals(60, AnkunftTeilen.name(new String(new char[100]).replace('\0', 'x')).length());
    }

    @Test
    public void standVerfaellt() throws Exception {
        AnkunftTeilen a = new AnkunftTeilen(new Netz(), new Env(), new Sofort());
        a.stand(stand(600, "Linz", null), 1_000L);
        assertTrue(a.status(1_000L + AnkunftTeilen.STAND_FRISCH_MS).getBoolean("fuehrung"));
        assertFalse(a.status(2_000L + AnkunftTeilen.STAND_FRISCH_MS).getBoolean("fuehrung"));
    }

    /** Web und Wege: Knopf nur über den Kern, Rechte NIE in der Web-Sitzung, Melder nur Loopback ohne Position. */
    @Test
    public void verdrahtung() throws Exception {
        File w = GemeinsamFahrzeugeTest.wurzel();
        String api = GemeinsamFahrzeugeTest.lies(new File(w, "app/src/main/java/at/greenchili/surfmate/server/NaviApiHandler.java"));
        int i = api.indexOf("\"/api/navi/ankunft\"");
        assertTrue(i > 0);
        assertTrue("nie extern", api.substring(i, i + 400).contains("isExternRequest()"));
        String rechte = GemeinsamFahrzeugeTest.lies(new File(w, "app/src/main/java/at/greenchili/surfmate/server/WebSitzungRechte.java"));
        assertTrue(rechte.contains("m.put(\"/api/navi/ankunft\", NIE);"));
        assertTrue(rechte.contains("m.put(\"/api/navi/ankunft/stand\", NIE);"));
        String melder = GemeinsamFahrzeugeTest.lies(new File(w, "app/src/main/java/at/greenchili/surfmate/navmap/nav/AnkunftMelder.kt"));
        assertTrue(melder.contains("http://127.0.0.1:8180/api/navi/ankunft/stand"));
        assertFalse(melder.contains("lat"));
        String navi = GemeinsamFahrzeugeTest.lies(new File(w, "app/src/main/assets/web/local/navi.html"));
        assertTrue(navi.contains("id=\"nAnk\""));
        assertTrue(navi.contains("../shared/ankunft-teilen.js"));
        assertTrue(navi.indexOf("qrcode-generator") < navi.indexOf("ankunft-teilen.js"));
        for (String l : new String[]{"de", "en", "fr", "it", "nl", "es", "pt", "tr", "pl", "hu"}) {
            JSONObject j = new JSONObject(GemeinsamFahrzeugeTest.lies(new File(w, "app/src/main/assets/web/i18n/" + l + ".json")));
            for (String k : new String[]{"ank_titel", "ank_an", "ank_frage", "ank_teilen", "ank_link_hinweis", "ank_beenden",
                    "ank_kein_schluessel", "ank_kein_netz", "ank_keine_fuehrung", "ank_gesperrt", "ank_fehler"}) {
                assertTrue(l + ":" + k, j.getJSONObject("navi").has(k));
            }
            assertTrue(j.getJSONObject("navi").getString("ank_an").contains("{zeit}"));
        }
    }
}
