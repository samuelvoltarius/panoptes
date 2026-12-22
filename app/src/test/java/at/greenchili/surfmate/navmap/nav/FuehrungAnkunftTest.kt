package at.greenchili.surfmate.navmap.nav

import at.greenchili.surfmate.navmap.RoadSenseHazardApiClient.LatLngFix
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 0.1.43.46: Ankunft, Rundfahrt, abgehakte Zwischenstopps, alte Position. */
class FuehrungAnkunftTest {
    private val grad = 1.0 / 111_195.0   // 1 m in Breitengrad (Feld nahe 0/0, keine echte Gegend)

    /** Quadrat 2 km Kante, alle 50 m ein Punkt, Ende = Start. */
    private fun rundfahrt(): NavRoute {
        val p = ArrayList<GeoPoint>()
        for (i in 0 until 40) p.add(GeoPoint(i * 50 * grad, 0.0))
        for (i in 0 until 40) p.add(GeoPoint(2000 * grad, i * 50 * grad))
        for (i in 0 until 40) p.add(GeoPoint((2000 - i * 50) * grad, 2000 * grad))
        for (i in 0..40) p.add(GeoPoint(0.0, (2000 - i * 50) * grad))
        return route(p)
    }

    private fun route(p: List<GeoPoint>) = NavRoute(points = p, maneuvers = emptyList(), totalDistanceMeters = 8000.0, totalDurationSeconds = 600.0)

    @Test fun rundfahrtEndetNichtAmStart() {
        val e = NavGuidanceEngine(); e.start(rundfahrt())
        // Der erste Fix liegt naeher am Ende (Suedkante) als am Anfang der Route
        val s = e.update(1 * grad, 6 * grad, 0.0, 5.0, 1_000L)
        assertFalse(s.arrived)
        assertTrue("Rest ${s.remainingDistanceM}", s.remainingDistanceM > 7_000)
    }

    @Test fun rundfahrtEndetAmZiel() {
        val e = NavGuidanceEngine(); e.start(rundfahrt())
        var t = 1_000L
        var letzter = e.update(0.0, 0.0, 0.0, 14.0, t)
        val r = rundfahrt().points
        for (i in 1 until r.size) {
            t += 3_500
            letzter = e.update(r[i].lat, r[i].lng, null, 14.0, t)
            if (i < r.size - 4) assertFalse("zu frueh bei Punkt $i", letzter.arrived)
        }
        assertTrue(letzter.arrived)
    }

    @Test fun zielAnDerParallelstrasseEndetNichtVorher() {
        // 500 m hin, 30 m quer, 500 m zurueck: das Ziel liegt beim Start 30 m Luftlinie daneben
        val p = ArrayList<GeoPoint>()
        for (i in 0..50) p.add(GeoPoint(i * 10 * grad, 0.0))
        for (i in 50 downTo 0) p.add(GeoPoint(i * 10 * grad, 30 * grad))
        val e = NavGuidanceEngine(); e.start(route(p))
        assertFalse(e.update(0.0, 0.0, 0.0, 10.0, 1_000L).arrived)
    }

    @Test fun zwischenstoppNurDerNaechsteNieDasZiel() {
        assertTrue(ZwischenStopps.naechsterErreicht(2, 60.0))
        assertFalse(ZwischenStopps.naechsterErreicht(2, 61.0))
        assertFalse("Ziel", ZwischenStopps.naechsterErreicht(1, 0.0))
        assertFalse(ZwischenStopps.naechsterErreicht(0, 0.0))
        assertFalse(ZwischenStopps.naechsterErreicht(3, Double.NaN))
    }

    @Test fun altePositionZaehltNurInFahrt() {
        fun fix(alter: Long?, kmh: Double) = LatLngFix(0.0, 0.0, null, null, canSpeedKmh = kmh, fixAlterMs = alter).veraltetInFahrt
        assertTrue(fix(9_000, 80.0))
        assertFalse(fix(2_000, 80.0))
        assertFalse("an der Ampel", fix(60_000, 0.0))
        assertFalse("unbekannt", fix(null, 80.0))
        assertEquals(false, fix(8_000, 80.0))
    }
}
