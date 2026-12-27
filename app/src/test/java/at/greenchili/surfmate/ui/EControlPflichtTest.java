package at.greenchili.surfmate.ui;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/**
 * Pflichtangaben der E-Control (Nutzungsbedingungen der Ladestellen-API, Punkt 3 c, d, e; gelesen 26.12.2026).
 * Der Wortlaut ist vorgegeben – wer ihn ändert, muss vorher die Bedingungen neu lesen. Darum steht er hier ein zweites Mal.
 */
public class EControlPflichtTest {

    private static final String HAFTUNG = "Die Dateneingaben der angegebenen Standorte und Informationen werden ausschließlich durch die Betreiber der Ladepunkte direkt und selbst vorgenommen. Diese Betreiber haben die Möglichkeit, die Informationen tagesaktuell zu halten. Für die Richtigkeit, Vollständigkeit und Aktualität der von den Betreibern selbst vorgenommenen Angaben kann keine Haftung übernommen werden. Für Schäden, die sich aus fehlerhaften Inhalten oder Handlungen ergeben, welche im Vertrauen auf die Richtigkeit des Inhaltes gemacht wurden, übernimmt die E-Control keine Haftung";

    private static File web(String pfad) {
        File b = new File("src/main/assets").isDirectory() ? new File(".") : new File("app");
        return new File(b, "src/main/assets/web/" + pfad);
    }

    private static String lies(String pfad) throws Exception {
        return new String(Files.readAllBytes(web(pfad).toPath()), StandardCharsets.UTF_8).replace("\r\n", "\n");
    }

    private static int zahl(String text, String such) { return text.split(java.util.regex.Pattern.quote(such), -1).length - 1; }

    @Test
    public void wortlautLogoUndLink() throws Exception {
        String js = lies("shared/econtrol.js");
        assertTrue(js.contains("'" + HAFTUNG + "'"));
        assertTrue(js.contains("'Datenquelle: E-Control'"));
        assertTrue("gespeicherte Ladung: id ist die laufende Nummer, stationId zählt",
                js.contains("/^AT\\*/.test(String(s.id)) || /^AT\\*/.test(String(s.stationId))"));
        assertTrue(js.contains("href=\"https://www.e-control.at\""));
        assertEquals("PNG", new String(Files.readAllBytes(web("shared/e-control-logo.png").toPath()), 1, 3, StandardCharsets.US_ASCII));
    }

    @Test
    public void ueberallWoSaeulenStehen() throws Exception {
        String navi = lies("local/navi.html");
        assertEquals("Stoppliste, Nächste, Günstigste", 3, zahl(navi, "ecZeile(s)\n") + zahl(navi, "ecZeile(s) + ") + zahl(navi, "ecZeile(x.s)"));
        assertEquals("Kasten unter Route, Umkreisliste und Unterwegs-Karte", 3, zahl(navi, "PanoptesEControl.kasten("));
        assertTrue(lies("shared/ladesaeule.js").contains("PanoptesEControl.kasten()"));
        assertTrue(lies("shared/charging.js").contains("ecBox.innerHTML = PanoptesEControl.kasten("));
        assertTrue(lies("local/charging.html").contains("id=\"sessionEControl\""));
        assertTrue(lies("local/about.html").contains("PanoptesEControl.kasten()"));
        for (String s : new String[] {"navi", "charging", "about"}) {
            assertTrue(s, lies("local/" + s + ".html").contains("../shared/econtrol.js"));
        }
        assertTrue("Kartenzeile", lies("shared/panoptes-map.js").contains("quellen: function (text) { quellenZeigen(api, text); }"));
    }
}
