package at.greenchili.panoptes.launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 0.1.43.64 Navigieren im Launcher: Regeln, Lesen der Kern-Antworten, zehn Sprachen. */
class LauncherNaviZielTest {
    private val t = 1_800_000_000_000L

    private fun stand(route: String?, fuehrung: String?) = Fahrt3d.lesen(
        """{"ok":true,"pos":{"lat":49.9,"lng":0.1,"alterMs":100},"karte":"osm","kmh":50,"route":${route ?: "null"},"fuehrung":${fuehrung ?: "null"}}""", null, t)
    private val aktiv = """{"id":3,"ziel":"Beispielort","status":"aktiv","restM":2000,"restS":300,"manoever":{"typ":10,"text":"Rechts abbiegen","distM":180}}"""

    @Test
    fun tippenNurImStand() {
        assertTrue(NaviZiel.tippenErlaubt(0.0, "D")); assertTrue(NaviZiel.tippenErlaubt(5.4, "D")); assertFalse(NaviZiel.tippenErlaubt(6.0, "P"))
        assertTrue(NaviZiel.tippenErlaubt(null, "P")); assertTrue(NaviZiel.tippenErlaubt(null, null)); assertFalse(NaviZiel.tippenErlaubt(null, "D"))
    }

    @Test
    fun sucheLesen() {
        val s = NaviZiel.suche("""{"ok":true,"orte":[{"name":"A","zusatz":"A, Land","lat":49.9,"lon":0.1},{"name":"ohne Lage"}]}""")
        assertEquals(listOf("A"), s.orte!!.map { it.name }); assertEquals("A, Land", s.orte!![0].zusatz)
        assertEquals("fahrt", NaviZiel.suche("""{"ok":false,"grund":"fahrt"}""").grund)
        assertEquals("offline", NaviZiel.suche(null).grund)
    }

    @Test
    fun vorschauLesen() {
        val p = NaviZiel.vorschau("""{"ok":true,"nr":"ab","km":173.5,"min":133,"lade_min":21,"akku_an":31,"gefuehrt":1,"verbunden":true,"stopps":[{"name":"S","km":113,"akku_an":14,"akku_ab":58,"min":21,"kw":null}]}""").plan!!
        assertEquals("ab", p.nr); assertEquals(1, p.stopps.size); assertNull(p.stopps[0].kw); assertTrue(p.fahrbar)
        assertEquals(2 to 13, NaviZiel.dauer(p.min))
        val f = NaviZiel.vorschau("""{"ok":false,"grund":"kein_plan","text":"Bitte Auto wählen."}""")
        assertNull(f.plan); assertEquals("Bitte Auto wählen.", f.text)
        assertNull(NaviZiel.befehl("""{"ok":true}""")); assertEquals("plan_alt", NaviZiel.befehl("""{"ok":false,"grund":"plan_alt"}"""))
    }

    @Test
    fun streifenNurMitFuehrung() {
        assertFalse(NaviZiel.zeigen(null, t)); assertFalse(NaviZiel.zeigen(stand(null, null), t))
        assertTrue(NaviZiel.zeigen(stand(aktiv, """{"zustand":"laeuft","zwischen":1}"""), t))
        assertFalse("alte Antwort", NaviZiel.zeigen(stand(aktiv, null), t + Fahrt3d.ANTWORT_MAX_MS + 1))
        assertEquals(1, stand(aktiv, """{"zustand":"laeuft","zwischen":1}""")!!.fuehrung!!.zwischen)
        assertNull(NaviZiel.meldung(stand(aktiv, null), t))
        assertEquals(R.string.navi_rechnet, NaviZiel.meldung(stand(null, """{"zustand":"startet"}"""), t))
        assertEquals(R.string.navi_g_verbinden, NaviZiel.meldung(stand(null, """{"zustand":"fehler","grund":"planer_verbinden"}"""), t))
        assertEquals(R.string.fahrt3d_abseits_text, NaviZiel.meldung(stand("""{"id":3,"status":"abseits"}""", """{"zustand":"laeuft"}"""), t))
        assertEquals(R.string.navi_g_netz, NaviZiel.meldung(stand("""{"id":3,"status":"abseits"}""", """{"zustand":"fehler","grund":"kein_netz"}"""), t))
    }

    @Test
    fun zieleMitOrten() {
        val z = Wohin.parse("""{"zuhause":null,"arbeit":null,"orte":[{"name":"Garten","lat":49.9,"lon":0.1}]}""")!!
        assertEquals(listOf("Garten"), z.orte.map { it.name })
        assertEquals("älterer Kern", 0, Wohin.parse("""{"zuhause":null,"arbeit":null}""")!!.orte.size)
    }

    private fun datei(p: String) = listOf(File(p), File("panoptes-launcher/$p")).first { it.isFile }.readText().replace("\r\n", "\n")

    @Test
    fun zehnSprachenVollstaendig() {
        fun e(d: String) = Regex("""<string name="([^"]+)">(.*?)</string>""").findAll(datei("src/main/res/$d/strings_navi.xml")).associate { it.groupValues[1] to it.groupValues[2] }
        fun p(s: String) = Regex("""%\d\$[sd]""").findAll(s).map { it.value }.sorted().toList()
        val basis = e("values")
        for (d in listOf("de", "es", "fr", "hu", "it", "nl", "pl", "pt", "tr")) {
            val s = e("values-$d")
            assertEquals(d, basis.keys, s.keys)
            for ((k, v) in s) { assertEquals("$d $k", p(basis.getValue(k)), p(v)); assertTrue("$d $k", v.isNotBlank()) }
        }
    }

    @Test
    fun nichtsInAdresseOderLog() {
        val c = datei("src/main/java/at/greenchili/panoptes/launcher/PanoptesClient.kt")
        assertTrue(c.contains("\"/api/launcher/v1/navi/\$was\""))
        for (f in listOf("NaviZiel.kt", "MainActivityNavi.kt")) assertFalse(f, datei("src/main/java/at/greenchili/panoptes/launcher/$f").contains(" Log."))
        // Eigene Navi-App gilt weiter
        assertTrue(MainQuelle.text().contains("if (naviWahl() != null) karteMitStatus()"))
        assertNotNull(Raster.PANOPTES)
    }
}
