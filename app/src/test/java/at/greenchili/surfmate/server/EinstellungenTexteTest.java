package at.greenchili.surfmate.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * 0.1.43.27 (Speicher, SPEICHER_ANLAUF_014327): GET /api/einstellungen/schema parste vorher für jede fehlende
 * Übersetzung den ganzen Web-Katalog neu (im Emulator ~220 MB Allokation je Aufruf, Heap-Spitze des Kamera-Daemons
 * beim App-Start). Jetzt wird jeder Katalog je Anfrage höchstens einmal gelesen.
 */
public class EinstellungenTexteTest {

    @Test
    public void katalogeJeAnfrageHoechstensEinmalGelesen() {
        EinstellungenApiHandler.KatalogTexte t = new EinstellungenApiHandler.KatalogTexte("fr");
        for (int i = 0; i < 500; i++) {
            t.text("gibt.es.nicht." + i);
            t.unter("auch.nicht." + i);
        }
        // Web-Katalog einmal, Server-Katalog je Sprache (fr, de, en) einmal – egal wie viele Schlüssel
        assertTrue("Ladevorgänge: " + t.ladeVorgaenge, t.ladeVorgaenge <= 4);
        assertEquals("", t.text("gibt.es.nicht"));
        assertEquals(0, t.unter("gibt.es.nicht").length());
    }

    @Test
    public void neueAnfrageLiestNeu() {
        EinstellungenApiHandler.KatalogTexte a = new EinstellungenApiHandler.KatalogTexte("de");
        a.text("x.y");
        EinstellungenApiHandler.KatalogTexte b = new EinstellungenApiHandler.KatalogTexte("de");
        assertEquals("frisch je Anfrage", 0, b.ladeVorgaenge);
        assertTrue(a.ladeVorgaenge >= 1);
    }

    @Test
    public void schemaNutztDieGemerktenKataloge() throws Exception {
        String s = lies("app/src/main/java/at/greenchili/surfmate/server/EinstellungenApiHandler.java");
        assertTrue(s.contains("return new KatalogTexte(lang);"));
        int k = s.indexOf("static final class KatalogTexte");
        String klasse = s.substring(k, s.indexOf("\n    }\n", k));
        assertFalse("kein Parsen pro Schlüssel", klasse.contains("webKatalog(lang)") && !klasse.contains("webGeladen"));
        assertFalse(s.contains("private static String webText("));
    }

    private static String lies(String rel) throws Exception {
        Path p = Paths.get(System.getProperty("user.dir")).toAbsolutePath().normalize();
        while (p != null) {
            for (Path c : new Path[] {p.resolve(rel), p.resolve(rel.replaceFirst("^app/", ""))}) {
                if (Files.isRegularFile(c)) return new String(Files.readAllBytes(c), "UTF-8").replace("\r\n", "\n");   // CRLF-Checkout (autocrlf)
            }
            p = at.greenchili.surfmate.testutil.RepoWurzel.hoch(p);
        }
        throw new java.io.FileNotFoundException(rel);
    }
}
