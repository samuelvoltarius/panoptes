package at.greenchili.surfmate.navmap.nav

import at.greenchili.surfmate.R
import at.greenchili.surfmate.navmap.oem.ExternalNavigationNotificationParser
import at.greenchili.surfmate.tacho.oem.AmapServiceBroadcast
import at.greenchili.surfmate.tacho.oem.OemTurnIcon
import org.junit.Assert.assertEquals
import org.junit.Test

/** 0.1.43.46: Rechts abbiegen (Valhalla 10) zeigte „leicht links“. Alle Anzeigen muessen dieselbe Seite zeigen. */
class ManoeverPfeilTest {
    private val rechts = listOf(9, 10, 11, 18, 20, 23)
    private val links = listOf(14, 15, 16, 19, 21, 24)

    @Test fun bannerNachAmtlicherTabelle() {
        val soll = mapOf(
            9 to R.drawable.ic_man_slight_right, 10 to R.drawable.ic_man_turn_right, 11 to R.drawable.ic_man_sharp_right,
            12 to R.drawable.ic_man_uturn, 13 to R.drawable.ic_man_uturn_left, 14 to R.drawable.ic_man_sharp_left,
            15 to R.drawable.ic_man_turn_left, 16 to R.drawable.ic_man_slight_left, 26 to R.drawable.ic_man_roundabout,
            4 to R.drawable.ic_man_arrive, 0 to 0, 1 to 0, 8 to 0, 99 to 0)
        soll.forEach { (typ, res) -> assertEquals("Typ $typ", res, ManoeverPfeil.res(typ)) }
    }

    @Test fun alleAnzeigenGleicheSeite() {
        val bannerRechts = setOf(R.drawable.ic_man_slight_right, R.drawable.ic_man_turn_right, R.drawable.ic_man_sharp_right)
        val bannerLinks = setOf(R.drawable.ic_man_slight_left, R.drawable.ic_man_turn_left, R.drawable.ic_man_sharp_left)
        val symbolRechts = setOf(3, 5, 7)   // Werkstacho und Gaode zaehlen hier gleich
        val symbolLinks = setOf(2, 4, 6)
        for (t in rechts) {
            assertEquals("Banner $t", true, ManoeverPfeil.res(t) in bannerRechts)
            assertEquals("Werk $t", true, OemTurnIcon.fromValhalla(t) in symbolRechts)
            assertEquals("AMap $t", true, AmapServiceBroadcast.gaodeSymbol(t) in symbolRechts)
        }
        for (t in links) {
            assertEquals("Banner $t", true, ManoeverPfeil.res(t) in bannerLinks)
            assertEquals("Werk $t", true, OemTurnIcon.fromValhalla(t) in symbolLinks)
            assertEquals("AMap $t", true, AmapServiceBroadcast.gaodeSymbol(t) in symbolLinks)
        }
    }

    @Test fun mapsUndWazeLiefernDieselbeZaehlung() {
        val soll = mapOf("scharf rechts" to 11, "scharf links" to 14, "leicht rechts" to 9, "leicht links" to 16,
            "rechts abbiegen" to 10, "links abbiegen" to 15, "wenden" to 13, "Kreisverkehr" to 26)
        soll.forEach { (text, typ) ->
            val f = ExternalNavigationNotificationParser.parse(ExternalNavigationNotificationParser.MAPS, listOf("In 200 m $text"))
            assertEquals(text, typ, f!!.maneuverType)
        }
    }
}
