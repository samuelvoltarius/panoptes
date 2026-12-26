package at.greenchili.surfmate.navmap.oem

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotNull
import org.junit.Test

class ExternalNavigationNotificationParserTest {
    @Test fun rejectsPackagesOutsideAllowList() {
        assertNull(parse("example.navigation", "In 500 m turn right"))
    }

    @Test fun rejectsIncompleteOrDecorativeNotifications() {
        assertNull(parse("com.waze", "Turn right"))
        assertNull(parse("com.waze", "500 m to destination"))
    }

    @Test fun parsesCompactGoogleDistanceAndRightTurn() {
        val frame = parse("com.google.android.apps.maps", "In 500m, turn right")
        assertEquals(10, frame!!.maneuverType)
        assertEquals(500, frame.distanceMeters)
    }

    @Test fun parsesGermanLeftTurn() {
        val frame = parse("com.google.android.apps.maps", "In 1,2 km links abbiegen")
        assertEquals(15, frame!!.maneuverType)
        assertEquals(1_200, frame.distanceMeters)
    }

    @Test fun parsesFrenchRoundaboutExit() {
        val frame = parse("com.google.android.apps.maps", "Dans 300 m, au rond-point prendre la 2e sortie")
        assertNotNull(frame)
        assertEquals(26, frame!!.maneuverType)
        assertEquals(2, frame.roundaboutExit)
    }

    @Test fun parsesWazeImperialDistance() {
        val frame = parse("com.waze", "In 0.5 mi turn left")
        assertEquals(15, frame!!.maneuverType)
        assertEquals(805, frame.distanceMeters)
    }

    /** 0.1.43.55: spanische und portugiesische Google-Maps-Sätze; „derecha“/„direita“ rechts, „izquierda“/„esquerda“ links. */
    @Test fun parsesSpanishAndPortugueseTurns() {
        val rechts = listOf("En 300 m, gira a la derecha", "Em 300 m, vira à direita")
        val links = listOf("En 300 m, gira a la izquierda", "Em 300 m, vira à esquerda")
        for (s in rechts) assertEquals(s, 10, parse("com.google.android.apps.maps", s)!!.maneuverType)
        for (s in links) assertEquals(s, 15, parse("com.google.android.apps.maps", s)!!.maneuverType)
        for (s in rechts + links) assertEquals(s, 300, parse("com.google.android.apps.maps", s)!!.distanceMeters)
    }

    @Test fun parsesSpanishAndPortugueseRoundaboutExit() {
        for (s in listOf("En 300 m, en la rotonda toma la 2.ª salida", "Em 300 m, na rotunda, sai na 2.ª saída")) {
            val frame = parse("com.google.android.apps.maps", s)
            assertEquals(s, 26, frame!!.maneuverType)
            assertEquals(s, 2, frame.roundaboutExit)
        }
    }

    /** 0.1.43.57: türkische, polnische und ungarische Sätze; „Isola“ ist kein „sola“. */
    @Test fun parsesTurkishPolishHungarianTurns() {
        val rechts = listOf("300 m sonra sağa dön", "Za 300 m skręć w prawo", "300 m múlva fordulj jobbra")
        val links = listOf("300 m sonra sola dön", "Za 300 m skręć w lewo", "300 m múlva fordulj balra")
        for (s in rechts) assertEquals(s, 10, parse("com.google.android.apps.maps", s)!!.maneuverType)
        for (s in links) assertEquals(s, 15, parse("com.google.android.apps.maps", s)!!.maneuverType)
        for (s in rechts + links) assertEquals(s, 300, parse("com.google.android.apps.maps", s)!!.distanceMeters)
        assertEquals(11, parse("com.google.android.apps.maps", "Za 300 m skręć ostro w prawo")!!.maneuverType)
        assertEquals(16, parse("com.google.android.apps.maps", "300 m múlva fordulj enyhén balra")!!.maneuverType)
        for (s in listOf("300 m sonra dönel kavşakta 2. çıkış", "Za 300 m na rondzie 2. zjazd", "300 m múlva a körforgalomban 2. kijárat")) {
            val frame = parse("com.google.android.apps.maps", s)!!
            assertEquals(s, 26, frame.maneuverType)
            assertEquals(s, 2, frame.roundaboutExit)
        }
    }

    private fun parse(packageName: String, text: String) =
        ExternalNavigationNotificationParser.parse(packageName, listOf(text))
}
