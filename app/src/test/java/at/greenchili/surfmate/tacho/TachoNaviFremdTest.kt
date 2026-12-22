package at.greenchili.surfmate.tacho

import at.greenchili.surfmate.navmap.oem.ExternalNavigationNotificationParser
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths

/**
 * 0.1.43.30 Navi im Tacho: Maps/Waze-Hinweise (Pfeil, Entfernung, Strasse, Limit) fuer die Tacho-Ansicht.
 * Die Benachrichtigungstexte sind KUENSTLICH (am Auto/mit echter Maps-App nicht abgenommen); getestet wird nur, dass der
 * Parser vorsichtig bleibt (nichts erfindet) und die Wege richtig getrennt sind.
 */
class TachoNaviFremdTest {
    private val maps = ExternalNavigationNotificationParser.MAPS
    private val waze = ExternalNavigationNotificationParser.WAZE

    @After fun aufraeumen() { TachoFremdNavi.loesche() }

    private fun d(pkg: String, vararg teile: String?) = ExternalNavigationNotificationParser.details(pkg, teile.toList())

    @Test fun strasseAusAbbiegeSatz() {
        assertEquals("Grazer Straße", d(maps, "In 300 m rechts abbiegen auf Grazer Straße")!!.strasse)
        assertEquals("Main Street", d(maps, "In 500 m turn left onto Main Street toward Graz")!!.strasse)
        assertEquals("Via Roma", d(waze, "Tra 200 m svolta a destra in Via Roma")!!.strasse)
        assertEquals("Rue de la Paix", d(maps, "Dans 150 m, tournez à gauche sur Rue de la Paix")!!.strasse)
    }

    @Test fun strasseAlsEigenerTeil() {
        // Titel nur Entfernung, Text nur der Name (Form unbelegt, aber moeglich)
        val x = d(maps, "200 m", "Rechts abbiegen", "Annenstraße")!!
        assertEquals("Annenstraße", x.strasse)
        assertEquals(200, x.frame.distanceMeters)
    }

    @Test fun keineStrasseErfinden() {
        assertNull(d(maps, "In 500 m turn right")!!.strasse)
        assertNull(d(maps, "In 2 km links abbiegen", "Ankunft 14:32 · 12 min")!!.strasse)
        // "in 200 m" ist keine Strasse
        assertNull(d(maps, "Rechts abbiegen in 200 m")!!.strasse)
    }

    @Test fun strasseWirdGekuerzt() {
        val lang = "A".repeat(10) + " " + "Sehr lange Straßenbezeichnung ohne jedes Ende in Sicht hier"
        val s = d(maps, "In 300 m rechts abbiegen auf $lang")!!.strasse!!
        assertTrue(s.length <= ExternalNavigationNotificationParser.STRASSE_MAX)
        assertTrue(s.endsWith("…"))
    }

    @Test fun limitNurAusdruecklich() {
        assertEquals(50, d(maps, "In 300 m rechts abbiegen", "Tempolimit 50")!!.limitKmh)
        assertEquals(80, d(waze, "In 1 km turn left", "Speed limit: 80 km/h")!!.limitKmh)
        assertNull("Entfernung ist kein Limit", d(maps, "In 50 m rechts abbiegen")!!.limitKmh)
        assertNull("unplausibel", d(maps, "In 50 m rechts", "Tempolimit 57")!!.limitKmh)
        assertNull(d(maps, "In 50 m rechts", "speed limit 300")!!.limitKmh)
    }

    @Test fun quelleUndAltesParseBleibt() {
        assertEquals("waze", d(waze, "In 0.5 mi turn left")!!.quelle)
        assertEquals("maps", d(maps, "In 0.5 mi turn left")!!.quelle)
        assertNull(d("example.nav", "In 500 m rechts auf Grazer Straße"))
        val f = ExternalNavigationNotificationParser.parse(maps, listOf("In 500m, turn right"))!!
        assertEquals(10, f.maneuverType)
    }

    @Test fun typFuerDenTachoRenderer() {
        // Parser und Renderer benutzen dieselbe Valhalla-Zaehlung
        assertEquals(10, TachoFremdNavi.tachoTyp(10))   // rechts
        assertEquals(15, TachoFremdNavi.tachoTyp(15))   // links
        assertEquals(9, TachoFremdNavi.tachoTyp(9))     // leicht rechts
        assertEquals(16, TachoFremdNavi.tachoTyp(16))   // leicht links
        assertEquals(11, TachoFremdNavi.tachoTyp(11))   // scharf rechts
        assertEquals(14, TachoFremdNavi.tachoTyp(14))   // scharf links
        assertEquals(13, TachoFremdNavi.tachoTyp(13))   // wenden
        assertEquals(26, TachoFremdNavi.tachoTyp(26))   // Kreisverkehr
        assertEquals(22, TachoFremdNavi.tachoTyp(22))
        assertEquals("unbekannt = geradeaus", 22, TachoFremdNavi.tachoTyp(999))
    }

    @Test fun standVeraltetUndJson() {
        val t = 1_000_000L
        TachoFremdNavi.setze(d(waze, "Dans 300 m, au rond-point prendre la 2e sortie sur Avenue Foch")!!, t)
        val j = TachoFremdNavi.json(TachoFremdNavi.aktuell(t + 1_000))!!
        assertEquals(26, j.getInt("typ"))
        assertEquals(300, j.getInt("distanzM"))
        assertEquals(2, j.getInt("ausfahrt"))
        assertEquals("waze", j.getString("quelle"))
        assertEquals("Avenue Foch", j.getString("strasse"))
        assertFalse("keine Position, keine Restzeit", j.has("skizze") || j.has("lat") || j.has("restS"))
        assertNull("nach 90 s ohne Meldung weg", TachoFremdNavi.aktuell(t + TachoFremdNavi.STALE_MS + 1))
        assertNull("Uhr rueckwaerts = weg", TachoFremdNavi.aktuell(t - 1))
    }

    @Test fun vorrangUndSchalter() {
        val t = 5_000_000L
        TachoFremdNavi.setze(d(maps, "In 300 m rechts abbiegen auf Grazer Straße", "Tempolimit 50")!!, t)
        val eigen = JSONObject().put("typ", 10).put("distanzM", 120)
        assertEquals("Panoptes-Navigation hat Vorrang", eigen, TachoFremdNavi.fuerSeite(eigen, true, t))
        assertNull("Schalter aus = nichts", TachoFremdNavi.fuerSeite(null, false, t))
        assertEquals("Grazer Straße", TachoFremdNavi.fuerSeite(null, true, t)!!.getString("strasse"))
        assertEquals(50, TachoFremdNavi.limitFuerKern(false, true, t))
        assertNull("eigene Route: Limit nur aus OSM", TachoFremdNavi.limitFuerKern(true, true, t))
        assertNull(TachoFremdNavi.limitFuerKern(false, false, t))
        TachoFremdNavi.loesche()
        assertNull(TachoFremdNavi.fuerSeite(null, true, t))
    }

    @Test fun optionenAbWerkAus() {
        val o = TachoOptionen.aus(null)
        assertFalse(o.naviFremd)
        assertFalse(o.blitzer)
        val j = o.json()
        assertFalse(j.getBoolean(TachoOptionen.NAVI_FREMD))
        assertFalse(j.getBoolean(TachoOptionen.BLITZER))
        val w = TachoOptionen.pruefen(JSONObject().put("naviFremd", true).put("blitzerAnzeigen", "ja").put("fremd", true))
        assertEquals(mapOf<String, Any>("naviFremd" to true), w)
        assertTrue(TachoOptionen.aus(JSONObject().put("naviFremd", true).put("blitzerAnzeigen", true)).blitzer)
    }

    @Test fun kernNimmtFremdLimitNurAlsRueckfall() {
        at.greenchili.surfmate.navmap.nav.TempolimitStand.loeschen()
        val an = TachoOptionen.aus(JSONObject().put("naviFremd", true))
        val r = JSONObject()
        TachoAnsicht.werte(r, null, null, Double.NaN, 70.0, 10.0, 60.0, an, 1_000L, 50, "waze")
        assertEquals(50, r.getInt("limit"))
        assertEquals("waze", r.getString("limitQuelle"))
        val aus = JSONObject()
        TachoAnsicht.werte(aus, null, null, Double.NaN, 70.0, 10.0, 60.0, TachoOptionen.aus(null), 1_000L, 50, "waze")
        assertFalse("Schalter aus: kein Fremd-Limit", aus.has("limit"))
        val schief = JSONObject()
        TachoAnsicht.werte(schief, null, null, Double.NaN, 70.0, 10.0, 60.0, an, 1_000L, 53, "x")
        assertFalse("unplausibles Limit faellt weg", schief.has("limit"))
        // OSM (Panoptes-Route) gewinnt
        val jetzt = System.currentTimeMillis()
        at.greenchili.surfmate.navmap.nav.TempolimitStand.setze(70, "osm", jetzt)
        try {
            val o = JSONObject()
            TachoAnsicht.werte(o, null, null, Double.NaN, 70.0, 10.0, 60.0, an, jetzt, 50, "maps")
            assertEquals(70, o.getInt("limit"))
            assertEquals("osm", o.getString("limitQuelle"))
        } finally {
            at.greenchili.surfmate.navmap.nav.TempolimitStand.loeschen()
        }
    }

    @Test fun strasseVerlaesstDenAppProzessNicht() {
        // Activity schickt dem Kern nur limitFremd/limitQuelle; der Kern liest keine Strasse aus dem Befehl.
        val act = lies("app/src/main/java/at/greenchili/surfmate/tacho/TachoAnsichtActivity.kt")
        assertTrue(act.contains("c.put(\"limitFremd\", l).put(\"limitQuelle\""))
        assertFalse(act.contains("c.put(\"strasse\""))
        val kern = lies("app/src/main/java/at/greenchili/surfmate/tacho/TachoAnsicht.java")
        assertFalse(kern.contains("\"strasse\""))
        // Kombi-Weg unveraendert: OEM-Client bekommt keine Strasse
        val oem = lies("app/src/main/java/at/greenchili/surfmate/navmap/oem/OemNavigationClient.kt")
        assertFalse(oem.contains("strasse"))
        // Tacho-Weg haengt nicht am Kombi-Schalter (Single-OS)
        val svc = lies("app/src/main/java/at/greenchili/surfmate/navmap/oem/ExternalNavigationNotificationService.kt")
        assertTrue(svc.contains("if (TachoFremdNavi.eingeschaltet()) TachoFremdNavi.setze(details) else TachoFremdNavi.loesche()"))
    }

    private fun lies(p: String): String {
        var pfad: Path = Paths.get(p)
        if (!Files.exists(pfad)) pfad = Paths.get("..").resolve(p)
        return String(Files.readAllBytes(pfad), Charsets.UTF_8)
    }
}
