package at.greenchili.surfmate.navmap.nav

import at.greenchili.surfmate.navmap.NavSession
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 0.1.43.52: laufende Route im Kern für die Launcher-Vorlage „Fahrt 3D“. Erfundene Punkte im Nichts (49,9 / 0,1). */
class FahrtRouteTest {
    private val t0 = 1_800_000_000_000L

    private fun quelle(rel: String): String =
        (listOf(File("src/main/$rel"), File("app/src/main/$rel")).first { it.isFile }).readText().replace("\r\n", "\n")

    /** 2 km nach Norden, dann 1 km nach Osten; Abbiegen am Knick (Index 20). */
    private fun route(): NavRoute {
        val p = ArrayList<GeoPoint>()
        for (i in 0..20) p.add(GeoPoint(49.9 + i * 0.0009, 0.1))
        for (i in 1..10) p.add(GeoPoint(49.918, 0.1 + i * 0.0014))
        return NavRoute(p, listOf(
            RouteManeuver("Losfahren", 1, 0, 2000.0, 150.0, p[0].lat, p[0].lng),
            RouteManeuver("Rechts abbiegen auf Lindenweg", 10, 20, 1000.0, 90.0, p[20].lat, p[20].lng),
            RouteManeuver("Ziel erreicht", 4, 30, 0.0, 0.0, p[30].lat, p[30].lng)),
            3000.0, 240.0, listOf(TempoAbschnitt(0, 20, 50)))
    }

    private fun fix(lat: Double, lng: Double, t: Long, kurs: Double = 0.0, mps: Double = 12.0, speicher: Boolean = false) =
        FahrtRoute.Fix(lat, lng, kurs, mps, t, speicher)

    private fun gesetzt() = FahrtRoute().apply { assertTrue(setze(FahrtRouteCodec.schreibe(route(), "Beispielziel"), t0)) }

    @Test
    fun hinUndZurueck() {
        val (r, ziel) = FahrtRouteCodec.lesen(JSONObject(FahrtRouteCodec.schreibe(route(), "Beispielziel")))!!
        assertEquals("Beispielziel", ziel)
        assertEquals(31, r.points.size)
        r.points.zip(route().points).forEach { (a, b) -> assertEquals(b.lat, a.lat, 1e-6); assertEquals(b.lng, a.lng, 1e-6) }
        assertEquals(listOf(1, 10, 4), r.maneuvers.map { it.type })
        assertEquals(50, Tempolimits.fuer(r.tempolimits, 3))
    }

    @Test
    fun faehrtMitPfeilUndLimit() {
        val f = gesetzt()
        val o = f.antwort(fix(49.909, 0.1, t0), "community", 0, t0)
        val r = o.getJSONObject("route")
        assertEquals("aktiv", r.getString("status"))
        assertEquals("Rechts abbiegen auf Lindenweg", r.getJSONObject("manoever").getString("text"))
        assertEquals(1000.0, r.getJSONObject("manoever").getDouble("distM"), 15.0)
        assertEquals(2000.0, r.getDouble("restM"), 30.0)
        assertEquals(50, r.getInt("limit"))
        assertTrue(r.has("form"))
        // Form nur einmal je Route
        assertFalse(f.antwort(fix(49.9095, 0.1, t0 + 1000), "community", r.getLong("id"), t0 + 1000).getJSONObject("route").has("form"))
    }

    @Test
    fun veralteterFixZeigtWederPositionNochPfeil() {
        val f = gesetzt()
        for (x in listOf(fix(49.909, 0.1, t0 - 31_000), fix(49.909, 0.1, t0, speicher = true), fix(0.0, 0.0, t0), fix(Double.NaN, 0.1, t0), null)) {
            val o = f.antwort(x, "keine", 0, t0)
            assertTrue(o.isNull("pos"))
            val r = o.getJSONObject("route")
            assertEquals("ohne_position", r.getString("status"))
            assertFalse(r.has("manoever")); assertFalse(r.has("restM")); assertFalse(r.has("limit"))
        }
    }

    @Test
    fun abseitsOhnePfeilUndSpaeterVergessen() {
        val f = gesetzt()
        var t = t0
        var st = ""
        repeat(20) { st = f.antwort(fix(49.909, 0.11, t, 90.0), "community", 0, t).getJSONObject("route").getString("status"); t += 1000 }
        assertEquals("abseits", st)
        val o = f.antwort(fix(49.909, 0.11, t, 90.0), "community", 0, t).getJSONObject("route")
        assertFalse("nie ein Pfeil abseits der Route", o.has("manoever")); assertFalse(o.has("limit"))
        t += FahrtRoute.ABSEITS_MS + 1
        assertTrue(f.antwort(fix(49.909, 0.11, t, 90.0), "community", 0, t).isNull("route"))
        assertFalse(f.aktiv())
    }

    @Test
    fun ankunftUndEnde() {
        val f = gesetzt()
        f.antwort(fix(49.918, 0.1126, t0, 90.0), "community", 0, t0)
        val r = f.antwort(fix(49.918, 0.114, t0 + 1000, 90.0), "community", 0, t0 + 1000).getJSONObject("route")
        assertEquals("angekommen", r.getString("status")); assertFalse(r.has("manoever"))
        val spaeter = t0 + 2000 + FahrtRoute.ANGEKOMMEN_MS
        assertTrue(f.antwort(fix(49.918, 0.114, spaeter), "community", 0, spaeter).isNull("route"))
        val g = gesetzt()
        assertTrue(g.setze("{\"form\":null}", t0)); assertFalse(g.aktiv())
        val h = gesetzt()
        val alt = t0 + FahrtRoute.MAX_ALTER_MS + 1
        assertTrue("App ohne Abmeldung gestorben", h.antwort(fix(49.909, 0.1, alt), "community", 0, alt).isNull("route"))
    }

    @Test
    fun kaputterKoerperAendertNichts() {
        val f = gesetzt()
        for (k in listOf(null, "", "[]", "{\"form\":\"\"}", "{\"form\":\"?\"}", "{\"form\":")) assertFalse("$k", f.setze(k, t0))
        assertTrue(f.aktiv())
    }

    @Test
    fun kursNurInBewegung() {
        val f = FahrtRoute()
        assertFalse(f.antwort(fix(49.9, 0.1, t0, 90.0, 0.2), "osm", 0, t0).getJSONObject("pos").has("kurs"))
        val o = f.antwort(fix(49.9, 0.1, t0, 90.0, 8.0), "osm", 0, t0)
        assertEquals(90.0, o.getJSONObject("pos").getDouble("kurs"), 0.01)
        assertEquals("osm", o.getString("karte")); assertTrue(o.isNull("route"))
    }

    @Test
    fun nurLaufendeFuehrungNieDieVorschau() {
        val r = route()
        assertNull(FahrtRouteMelder.soll(NavSession.State(r, "x", false)))
        assertSame(r, FahrtRouteMelder.soll(NavSession.State(r, "x", true)))
    }

    @Test
    fun verdrahtung() {
        assertTrue(FahrtRouteMelder.URL.startsWith("http://127.0.0.1:8180/"))
        val navi = quelle("java/at/greenchili/surfmate/server/NaviApiHandler.java")
        assertTrue(navi.substring(navi.indexOf("\"/api/navi/fahrt\"")).take(500).contains("isExternRequest()"))
        assertTrue(quelle("java/at/greenchili/surfmate/server/WebSitzungRechte.java").contains("m.put(\"/api/navi/fahrt\", NIE);"))
        val l = quelle("java/at/greenchili/surfmate/server/LauncherApiHandler.java")
        val teil = l.substring(l.indexOf("cleanPath.equals(FAHRT_PFAD)")).take(400)
        assertTrue(teil.contains("launcherDarf(out)")); assertTrue(teil.contains("nur_lesen"))
        assertTrue(quelle("java/at/greenchili/surfmate/navmap/RoadSenseMapActivity.kt").contains("if (!clusterMode) at.greenchili.surfmate.navmap.nav.FahrtRouteMelder.anmelden()"))
        val melder = quelle("java/at/greenchili/surfmate/navmap/nav/FahrtRouteMelder.kt")
        assertEquals("eine Logzeile, nur der Fehlertyp", 1, Regex("Log\\.[a-z]\\(").findAll(melder).count())
    }
}
