package at.greenchili.surfmate.tacho;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * 0.1.43.30 Tacho-Designs teilen/laden: Kern-Prüfung {@link TachoTeilen}. Die Fälle stehen in
 * {@code tacho-teilen-faelle.json} und gelten genauso für die Oberfläche ({@code TachoTeilenWebTest}, Node).
 */
public class TachoTeilenTest {

    static JSONObject faelle() throws Exception {
        Path p = Paths.get("src/test/resources/tacho-teilen-faelle.json");
        if (!Files.exists(p)) p = Paths.get("app/src/test/resources/tacho-teilen-faelle.json");
        return new JSONObject(new String(Files.readAllBytes(p), StandardCharsets.UTF_8));
    }

    private static final TachoTeilen.Holer KEIN_NETZ = new TachoTeilen.Holer() {
        @Override
        public byte[] hole(String url, int maxBytes) {
            throw new AssertionError("darf nicht ins Netz: " + url);
        }
    };

    @Test
    public void jederDesignFallHatDenErwartetenGrund() throws Exception {
        JSONArray a = faelle().getJSONArray("designs");
        assertTrue(a.length() >= 25);
        for (int i = 0; i < a.length(); i++) {
            JSONObject f = a.getJSONObject(i);
            TachoTeilen.Antwort r = TachoTeilen.pruefeGeteilt(f.getString("text"), "link");
            String erwartet = f.isNull("grund") ? null : f.getString("grund");
            assertEquals(f.getString("name"), erwartet, r.grund);
            if (erwartet == null) {
                assertNotNull(f.getString("name"), r.eigen);
                assertEquals(TachoEigen.FORMAT, r.eigen.getString("format"));
            } else {
                assertNull(r.eigen);
            }
        }
    }

    @Test
    public void jederLinkFallHatDasErwarteteZiel() throws Exception {
        JSONArray a = faelle().getJSONArray("links");
        for (int i = 0; i < a.length(); i++) {
            JSONObject f = a.getJSONObject(i);
            TachoTeilen.Ziel z = TachoTeilen.ziel(f.getString("eingabe"));
            String name = f.getString("name");
            if (!f.isNull("grund")) {
                assertEquals(name, f.getString("grund"), z.grund);
                continue;
            }
            assertNull(name + " " + z.grund, z.grund);
            if ("abruf".equals(f.getString("art"))) {
                assertEquals(name, f.getString("url"), z.url);
                assertEquals("byd.serveone.at", z.host);
                assertNull(z.text);
            } else {
                assertNull(name, z.url);
                assertTrue(name, z.text.contains("panoptes-tacho-design"));
            }
        }
    }

    @Test
    public void geteilterLinkLaedtOhneNetz() throws Exception {
        JSONObject f = faelle();
        JSONArray links = f.getJSONArray("links");
        String link = null;
        for (int i = 0; i < links.length(); i++) {
            if ("geteilt_im_anker".equals(links.getJSONObject(i).getString("name"))) link = links.getJSONObject(i).getString("eingabe");
        }
        TachoTeilen.Antwort a = TachoTeilen.laden(link, KEIN_NETZ);
        assertTrue(a.grund, a.ok());
        assertEquals("link", a.quelle);
        assertEquals(2, a.eigen.getInt("version"));
        assertTrue(a.alsJson().getBoolean("ok"));
    }

    @Test
    public void boeserInhaltImAnkerWirdAbgelehnt() throws Exception {
        TachoTeilen.Antwort a = TachoTeilen.laden(faelle().getString("boese_im_anker"), KEIN_NETZ);
        assertFalse(a.ok());
        assertEquals("verboten", a.grund);
        assertFalse(a.alsJson().getBoolean("ok"));
        assertEquals("verboten", a.alsJson().getString("grund"));
        assertFalse(a.alsJson().has("eigen"));
    }

    @Test
    public void pt1FormatDesDesignerKits() throws Exception {
        JSONObject f = faelle();
        assertEquals("verboten", TachoTeilen.laden(f.getString("pt1_boese"), KEIN_NETZ).grund);
        assertEquals("Deflate-Bombe", "zu_gross", TachoTeilen.laden(f.getString("pt1_bombe"), KEIN_NETZ).grund);
        assertEquals("link_ungueltig", TachoTeilen.laden(f.getString("pt1_nicht_deflate"), KEIN_NETZ).grund);
        JSONArray l = f.getJSONArray("links");
        for (int i = 0; i < l.length(); i++) {
            JSONObject x = l.getJSONObject(i);
            if (!x.getString("name").startsWith("pt1_") || !x.isNull("grund")) continue;
            TachoTeilen.Antwort a = TachoTeilen.laden(x.getString("eingabe"), KEIN_NETZ);
            assertTrue(x.getString("name") + " " + a.grund, a.ok());
            assertEquals("link", a.quelle);
        }
    }

    @Test
    public void abrufGehtNurAnDieGalerieUndPrueftStreng() throws Exception {
        final String[] gefragt = new String[1];
        final String boese = faelle().getJSONArray("designs").getJSONObject(3).getString("text");
        TachoTeilen.Antwort a = TachoTeilen.laden("TG-abc123", new TachoTeilen.Holer() {
            @Override
            public byte[] hole(String url, int maxBytes) {
                gefragt[0] = url;
                return boese.getBytes(StandardCharsets.UTF_8);
            }
        });
        assertEquals("https://byd.serveone.at/tacho-galerie/api/design/abc123.json", gefragt[0]);
        assertEquals("verboten", a.grund);

        // fremder Host: der Holer wird gar nicht gefragt
        TachoTeilen.Antwort b = TachoTeilen.laden("https://boese.example/tacho-galerie/d/abc123", KEIN_NETZ);
        assertEquals("host_nicht_erlaubt", b.grund);
    }

    @Test
    public void abrufFehlerKommenAlsGrund() {
        for (final String g : new String[] {"umleitung", "nicht_gefunden", "server", "netz", "zu_gross"}) {
            TachoTeilen.Antwort a = TachoTeilen.laden("TG-abc123", new TachoTeilen.Holer() {
                @Override
                public byte[] hole(String url, int maxBytes) throws TachoTeilen.Abgelehnt {
                    throw new TachoTeilen.Abgelehnt(g);
                }
            });
            assertEquals(g, a.grund);
            assertTrue(TachoTeilen.gruende().contains(g));
        }
    }

    @Test
    public void netzHolerVerweigertFremdeHostsOhneVerbindung() {
        try {
            TachoTeilen.NETZ.hole("https://boese.example/x.json", 100);
            fail();
        } catch (TachoTeilen.Abgelehnt a) {
            assertEquals("host_nicht_erlaubt", a.grund);
        }
        try {
            TachoTeilen.NETZ.hole("http://byd.serveone.at/tacho-galerie/api/design/abc123.json", 100);
            fail();
        } catch (TachoTeilen.Abgelehnt a) {
            assertEquals("host_nicht_erlaubt", a.grund);
        }
    }

    @Test
    public void lesenBrichtBeiZuGrossAb() throws Exception {
        byte[] gross = new byte[5000];
        try {
            TachoTeilen.lesen(new ByteArrayInputStream(gross), 4096);
            fail();
        } catch (TachoTeilen.Abgelehnt a) {
            assertEquals("zu_gross", a.grund);
        }
        assertEquals(4096, TachoTeilen.lesen(new ByteArrayInputStream(new byte[4096]), 4096).length);
    }

    @Test
    public void erlaubtListeIstFestUndNurHttps() {
        assertEquals(1, TachoTeilen.ERLAUBTE_HOSTS.size());
        assertEquals("byd.serveone.at", TachoTeilen.ERLAUBTE_HOSTS.get(0));
        try {
            TachoTeilen.ERLAUBTE_HOSTS.add("boese.example");
            fail("Liste muss unveränderlich sein");
        } catch (UnsupportedOperationException erwartet) {
            // gut
        }
    }

    @Test
    public void bildPruefungSchautInDenInhalt() {
        String png = "data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg==";
        assertTrue(TachoTeilen.bildOk(png));
        assertFalse(TachoTeilen.bildOk(png.replace("image/png", "image/jpeg")));
        assertFalse(TachoTeilen.bildOk("data:image/png;base64,PHN2Zz4="));
        assertTrue(TachoTeilen.bildOk("data:image/jpeg;base64,/9j/4AAQSkZJRgABAQ=="));
    }

    @Test
    public void routeSpeichertNichtsUndIstFuerHandyWebGesperrt() throws Exception {
        Path h = Paths.get("src/main/java/at/greenchili/surfmate/server/TachoApiHandler.java");
        if (!Files.exists(h)) h = Paths.get("app/src/main/java/at/greenchili/surfmate/server/TachoApiHandler.java");
        String s = new String(Files.readAllBytes(h), StandardCharsets.UTF_8);
        int i = s.indexOf("\"/api/tacho/eigen/link\"");
        assertTrue(i > 0);
        String block = s.substring(i, s.indexOf("return true;", i));
        assertTrue(block.contains("TachoTeilen.laden"));
        assertFalse("Link-Laden darf nicht speichern", block.contains("TachoEigen.speichern"));
        // /api/tacho/eigen ist für Handy-Web als Präfix gesperrt, das schließt /eigen/link ein.
        assertTrue(at.greenchili.surfmate.server.WebHandyGuard.blocks("POST", "/api/tacho/eigen/link"));
    }
}
