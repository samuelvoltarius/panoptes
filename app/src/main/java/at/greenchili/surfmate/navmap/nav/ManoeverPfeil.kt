package at.greenchili.surfmate.navmap.nav

import at.greenchili.surfmate.R

/**
 * Pfeil im Banner der eigenen Navigation zu einem Valhalla-Manoever (`DirectionsLeg.Maneuver.Type`).
 *
 * Amtliche Zaehlung (valhalla/proto/descriptors/directions.proto), ueberall in Panoptes dieselbe: 4-6 Ziel, 8 weiter,
 * 9 leicht rechts, 10 rechts, 11 scharf rechts, 12 wenden rechts, 13 wenden links, 14 scharf links, 15 links,
 * 16 leicht links, 17/18/19 Auffahrt gerade/rechts/links, 20/21 Ausfahrt rechts/links, 22/23/24 gerade/rechts/links
 * halten, 25 einfaedeln, 26/27 Kreisverkehr rein/raus, 37/38 einfaedeln rechts/links.
 * Bis 0.1.43.45 waren 10 bis 14 und 16 vertauscht (rechts abbiegen zeigte nach links).
 */
object ManoeverPfeil {
    /** 0 = kein Pfeil (Start, weiter, unbekannt); nie eine Richtung erfinden. */
    @JvmStatic
    fun res(typ: Int): Int = when (typ) {
        4, 5, 6 -> R.drawable.ic_man_arrive
        9, 18, 20, 23 -> R.drawable.ic_man_slight_right
        10 -> R.drawable.ic_man_turn_right
        11 -> R.drawable.ic_man_sharp_right
        12 -> R.drawable.ic_man_uturn
        13 -> R.drawable.ic_man_uturn_left
        14 -> R.drawable.ic_man_sharp_left
        15 -> R.drawable.ic_man_turn_left
        16, 19, 21, 24 -> R.drawable.ic_man_slight_left
        17, 22 -> R.drawable.ic_man_straight
        25, 37, 38 -> R.drawable.ic_man_merge
        26, 27 -> R.drawable.ic_man_roundabout
        else -> 0
    }
}
