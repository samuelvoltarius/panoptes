package at.greenchili.surfmate.navmap.nav

import at.greenchili.surfmate.navmap.FuehrungsBesitz
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 0.1.43.64: Führung ohne offene Karte. Erfundene Punkte im Nichts (49,9 / 0,1). */
class FuehrungsLaufTest {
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

    private val laden = FuehrungsLauf.Halt("Ladepark", 49.909, 0.1)
    private val ziel = FuehrungsLauf.Halt("Ziel", 49.918, 0.114)
    private fun lauf(vararg h: FuehrungsLauf.Halt) = FuehrungsLauf().apply { start(route(), h.toList()) }
    private fun fix(lat: Double, lng: Double, kurs: Double = 0.0, mps: Double = 12.0, alt: Boolean = false) = FuehrungsLauf.Fix(lat, lng, kurs, mps, alt)

    @Test
    fun ansageGenauEinmalUndNichtNachDerUebergabe() {
        val l = lauf(ziel)
        var t = 1000L
        val texte = ArrayList<String>()
        var lat = 49.9145
        while (lat < 49.9179) { l.schritt(fix(lat, 0.1), t).ansage?.let { texte += it }; lat += 0.0001; t += 1000 }
        assertEquals(1, texte.count { it.contains("Lindenweg") })
        // Die Karte hat schon angesagt, der Dienst übernimmt: keine zweite Ansage
        val d = FuehrungsLauf().apply { start(route(), listOf(ziel), l.gesprochen) }
        assertNull(d.schritt(fix(49.9175, 0.1), 1000).ansage)
    }

    @Test
    fun ansageBeiTempoFrueherUndMitEntfernung() {
        assertEquals("Stadt", 180.0, FuehrungsLauf.ansageAbM(12.0, 10), 0.01)
        assertEquals("Landstraße", 375.0, FuehrungsLauf.ansageAbM(25.0, 10), 0.01)
        assertEquals("Autobahn 130", 541.7, FuehrungsLauf.ansageAbM(130 / 3.6, 20), 0.1)
        assertEquals(600.0, FuehrungsLauf.ansageAbM(80.0, 20), 0.01)
        assertEquals("Ziel nie früher", 180.0, FuehrungsLauf.ansageAbM(36.0, 4), 0.01)
        assertEquals("Rechts abbiegen", FuehrungsLauf.ansageText("Rechts abbiegen", 175.0))
        assertEquals("550 m: Ausfahrt nehmen", FuehrungsLauf.ansageText("Ausfahrt nehmen", 541.0))
    }

    @Test
    fun falscherWegRechnetNurEinmalUndMitAbstand() {
        val l = lauf(ziel)
        var t = 1000L
        var erste = 0L
        while (erste == 0L && t < 60_000) { if (l.schritt(fix(49.909, 0.11, 90.0), t).neuBerechnen) erste = t; t += 1000 }
        assertTrue("abseits wird erkannt", erste > 0)
        l.neuBegonnen(erste)
        assertFalse("läuft schon", l.schritt(fix(49.909, 0.111, 90.0), erste + 20_000).neuBerechnen)
        l.neuFehlgeschlagen(erste + 20_000, 30)
        assertFalse("verlangte Wartezeit", l.schritt(fix(49.909, 0.111, 90.0), erste + 40_000).neuBerechnen)
        assertTrue(l.schritt(fix(49.909, 0.111, 90.0), erste + 51_000).neuBerechnen)
    }

    @Test
    fun alteOderAbseitigePositionOhneLimitUndNeuberechnung() {
        val l = lauf(ziel)
        assertEquals(50, l.schritt(fix(49.909, 0.1), 1000).limitKmh)
        var t = 2000L
        repeat(20) {
            val s = l.schritt(fix(49.909, 0.11, 90.0, alt = true), t)
            assertFalse(s.neuBerechnen); assertNull(s.limitKmh); t += 1000
        }
    }

    @Test
    fun stoppWirdAbgehaktUndAuslassenLaesstDasZiel() {
        val l = lauf(laden, ziel)
        assertEquals(listOf("Ladepark", "Ziel"), l.stopps.map { it.name })
        assertTrue(l.schritt(fix(49.909, 0.1), 1000).stoppErreicht)
        assertEquals(listOf("Ziel"), l.stopps.map { it.name })
        assertFalse("das Ziel bleibt", l.auslassen())
        val m = lauf(laden, ziel)
        assertTrue(m.auslassen())
        assertEquals(2, m.punkteAb(49.905, 0.1).size)
        // Neuberechnung übergibt die eigene Liste
        m.start(route(), m.stopps)
        assertEquals(listOf("Ziel"), m.stopps.map { it.name })
    }

    @Test
    fun ankunftAuchWennDasAutoNebenDemZielSteht() {
        val l = lauf(ziel)
        l.schritt(fix(49.918, 0.112, 90.0), 1000)
        val a = l.schritt(fix(49.918, 0.1133, 90.0, 0.0), 2000)
        val b = l.schritt(fix(49.918, 0.1133, 90.0, 0.0), 3000)
        assertTrue(a.angekommen || b.angekommen)
        assertNull(b.ansage); assertFalse(b.neuBerechnen)
    }

    @Test
    fun taktRuhtWennDasAutoLangeSteht() {
        assertEquals(1_000L, FuehrungsLauf.taktMs(0)); assertEquals(1_000L, FuehrungsLauf.taktMs(9 * 60_000L))
        assertEquals(10_000L, FuehrungsLauf.taktMs(10 * 60_000L))
    }

    @Test
    fun esFuehrtNurEiner() {
        class F : FuehrungsBesitz.Fuehrer { override fun fuehrungBeenden() {}; override fun stoppAuslassen() {} }
        val karte = F(); val dienst = F()
        FuehrungsBesitz.nimm(karte); FuehrungsBesitz.nimm(dienst)
        assertFalse("der Abgelöste ändert nichts", FuehrungsBesitz.gibAb(karte))
        assertTrue(FuehrungsBesitz.hat(dienst)); assertFalse(FuehrungsBesitz.hat(karte))
        assertTrue(FuehrungsBesitz.gibAb(dienst)); assertNull(FuehrungsBesitz.wer)
    }

    @Test
    fun ankunftBleibtImKernStehenAbbruchNicht() {
        val t0 = 1_800_000_000_000L
        fun f() = FahrtRoute().apply { setze(FahrtRouteCodec.schreibe(route(), "Ziel"), t0) }
        val a = f(); assertTrue(a.fuehrt())
        a.setze(FahrtRouteCodec.schreibe(null, "", true), t0 + 1000)
        assertFalse(a.fuehrt()); assertTrue(a.aktiv())
        assertEquals("angekommen", a.antwort(FahrtRoute.Fix(49.918, 0.114, 0.0, 0.0, t0 + 1000, false), "osm", 0, t0 + 1000).getJSONObject("route").getString("status"))
        val b = f(); b.setze(FahrtRouteCodec.schreibe(null, ""), t0 + 1000); assertFalse(b.aktiv())
        val leer = FahrtRoute(); leer.setze(FahrtRouteCodec.schreibe(null, "", true), t0); assertFalse("ohne Route kein „angekommen“", leer.aktiv())
    }

    private fun quelle(rel: String): String =
        (listOf(File("src/main/$rel"), File("app/src/main/$rel")).first { it.isFile }).readText().replace("\r\n", "\n")

    @Test
    fun dienstNurUeberDenKernOhneGpsAboUndOhneWachhalter() {
        val m = quelle("AndroidManifest.xml")
        val i = m.indexOf("at.greenchili.surfmate.navmap.NaviDienst")
        assertTrue(m.substring(i, m.indexOf("</service>", i)).contains("android.permission.DUMP"))
        val d = quelle("java/at/greenchili/surfmate/navmap/NaviDienst.kt")
        for (x in listOf("LocationManager", "requestLocationUpdates", "WakeLock", "PowerManager")) assertFalse(x, d.contains(x))
        val k = quelle("java/at/greenchili/surfmate/navmap/RoadSenseMapActivity.kt")
        val stop = k.substring(k.indexOf("override fun onStop()"))
        assertTrue("onStop übergibt", stop.substring(0, stop.indexOf("override fun onDestroy()")).contains("anDienstGeben()"))
        assertTrue("onResume holt zurück", k.substring(k.indexOf("override fun onResume()")).substringBefore("override fun onNewIntent").contains("vomDienstHolen()"))
    }
}
