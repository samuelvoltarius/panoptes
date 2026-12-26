package at.greenchili.panoptes.launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Locale

/** 0.1.44 (P1 Lücken-Paket): Zustände, Größenleiste, dritter Bereich, Steigung, Wohin, Studio. */
class LauncherP1LueckenTest {

    private fun datei(p: String): File = listOf(File(p), File("panoptes-launcher/$p")).first { it.exists() }

    // ---------- Zustände Parken / Fahren / Laden ----------

    @Test
    fun zustandAusDemKernStand() {
        assertEquals(LayoutZustand.LADEN, LayoutZustand.ermitteln("P", "charging", true, 0.0))
        assertEquals(LayoutZustand.LADEN, LayoutZustand.ermitteln(null, "charging", null, null))
        assertEquals(LayoutZustand.FAHREN, LayoutZustand.ermitteln("D", "on", false, 0.0))
        assertEquals(LayoutZustand.FAHREN, LayoutZustand.ermitteln(null, "on", false, 30.0))
        assertEquals(LayoutZustand.PARKEN, LayoutZustand.ermitteln("P", "on", false, 0.0))
        assertEquals(LayoutZustand.PARKEN, LayoutZustand.ermitteln(null, "off", null, null))
        // Rangieren (R) und Unbekanntes ändern nichts
        assertNull(LayoutZustand.ermitteln("R", "on", false, 2.0))
        assertNull(LayoutZustand.ermitteln(null, "on", null, null))
    }

    @Test
    fun ohneEigenesLayoutGiltParken() {
        assertEquals(LayoutZustand.PARKEN, LayoutZustand.ziel(LayoutZustand.FAHREN, emptySet()))
        assertEquals(LayoutZustand.FAHREN, LayoutZustand.ziel(LayoutZustand.FAHREN, setOf(LayoutZustand.FAHREN)))
        assertEquals(LayoutZustand.PARKEN, LayoutZustand.ziel(LayoutZustand.LADEN, setOf(LayoutZustand.FAHREN)))
        assertEquals("layout", LayoutZustand.schluessel(LayoutZustand.PARKEN, "layout"))
        assertEquals("layout_fahren", LayoutZustand.schluessel(LayoutZustand.FAHREN, "layout"))
        assertEquals("layout", LayoutZustand.schluessel("quatsch", "layout"))
    }

    @Test
    fun umschalterWartetAufStabilenZustandUndNieBeimBearbeiten() {
        val u = LayoutZustand.Umschalter(4_000)
        assertNull(u.melde("fahren", "parken", 0, false))
        assertNull(u.melde("fahren", "parken", 3_000, false))
        // kurz wieder P (Ampel/Rangieren) → von vorn
        assertNull(u.melde("parken", "parken", 3_500, false))
        assertNull(u.melde("fahren", "parken", 4_000, false))
        assertNull(u.melde("fahren", "parken", 7_900, false))
        assertEquals("fahren", u.melde("fahren", "parken", 8_000, false))
        // gesperrt (Bearbeiten/Fenster offen): nie umschalten
        val g = LayoutZustand.Umschalter(1_000)
        g.melde("laden", "parken", 0, true)
        assertNull(g.melde("laden", "parken", 5_000, true))
        assertEquals("laden", g.melde("laden", "parken", 6_000, false))
        // null (unbekannt) hält den Zustand
        assertNull(g.melde(null, "laden", 9_000, false))
    }

    // ---------- Editor: genaue Größen ----------

    private fun eins() = StartLayout(listOf(listOf(
        Element("w1", ElementTyp.WIDGET, 0, 0, 2, 2, kachel = Kachel.AKKU),
        Element("w2", ElementTyp.WIDGET, 2, 0, 2, 1, kachel = Kachel.UHR))), emptyList(), "panoptes", 2)

    @Test
    fun groesseSetzenAmPlatzSonstFreierPlatzSonstUnveraendert() {
        val l = eins()
        val a = Raster.groesseSetzen(l, "w2", 4, 1)
        assertEquals(4 to 1, Raster.finde(a, "w2")!!.second.let { it.b to it.h })
        assertEquals(2 to 0, Raster.finde(a, "w2")!!.second.let { it.x to it.y })
        // 6×1 passt nicht am Platz (Akku liegt links), aber in Zeile 2
        val b = Raster.groesseSetzen(l, "w2", 6, 1)
        assertEquals(Triple(0, 2, 6), Raster.finde(b, "w2")!!.second.let { Triple(it.x, it.y, it.b) })
        // ungültige Größe / kein Platz / keine Kachel = unverändert
        assertSame(l, Raster.groesseSetzen(l, "w2", 5, 1))
        assertSame(l, Raster.groesseSetzen(l, "w2", 6, 3))
        assertSame(l, Raster.groesseSetzen(l, "fehlt", 2, 2))
    }

    @Test
    fun moeglicheGroessenUndEtikett() {
        val l = eins()
        val m = Raster.moeglicheGroessen(l, "w2")
        assertTrue(m.contains(2 to 1) && m.contains(4 to 1) && m.contains(6 to 1))
        assertFalse(m.contains(6 to 3))
        assertEquals(Raster.WAHL_GROESSEN.first(), 1 to 1)
        assertEquals("Uhr · 2×1", Raster.etikett("Uhr", Raster.finde(l, "w2")!!.second))
    }

    @Test
    fun streifenGroessenUeberlebenDieDatei() {
        val l = Raster.groesseSetzen(eins(), "w2", 4, 1)
        val zurueck = Raster.fromJson(Raster.toJson(l))!!
        assertEquals(4 to 1, Raster.finde(zurueck, "w2")!!.second.let { it.b to it.h })
        // Durchschalten bleibt bei den alten Größen (Streifen nur über die Leiste)
        assertFalse(Raster.GROESSEN.contains(4 to 1))
    }

    // ---------- dritter Bereich im Split ----------

    @Test
    fun splitDritteNurAusDerListeUndInDerDatei() {
        assertNull(eins().splitDritte)
        val l = SplitDrei.setzen(eins(), Kachel.STEIGUNG)
        assertEquals(Kachel.STEIGUNG, Raster.fromJson(Raster.toJson(l))!!.splitDritte)
        assertNull(SplitDrei.setzen(eins(), Kachel.BUEHNE).splitDritte)
        assertNull(Raster.fromJson(Raster.toJson(eins()))!!.splitDritte)
        assertFalse(Raster.toJson(eins()).contains("splitDritte"))
        assertNull(SplitDrei.lesen("dockleiste"))
        assertTrue(SplitDrei.nebeneinander(900, 700))
        assertFalse(SplitDrei.nebeneinander(480, 700))
    }

    @Test
    fun kernKenntDieSelbeSplitListeUndDieNeuenKacheln() {
        val t = datei("../app/src/main/java/at/greenchili/surfmate/server/LauncherLayoutPruefung.java").readText()
        for (k in SplitDrei.WAHL) assertTrue(k.name, t.contains("\"" + k.name.lowercase() + "\""))
        for (k in listOf("steigung", "wohin", "studio")) assertTrue(k, t.contains("\"$k\""))
        for ((b, h) in Raster.ZUSATZ_GROESSEN) assertTrue("$b×$h", t.contains("{$b, $h}"))
    }

    // ---------- Steigung ----------

    @Test
    fun steigungNurFrischUndPlausibel() {
        val s = LauncherContract.parseSummary("""{"steigung":{"pct":6.2,"grad":3.5,"alterMs":200}}""").steigung
        assertNotNull(s)
        assertEquals("6,2 %", Steigung.text(s, Locale.GERMANY))
        assertEquals(Steigung.Richtung.BERGAUF, Steigung.richtung(s))
        assertEquals(Steigung.Richtung.BERGAB, Steigung.richtung(LauncherSteigung(-12.0, -6.8)))
        assertEquals("12 %", Steigung.text(LauncherSteigung(-12.4, -7.0)))
        assertEquals(Steigung.Richtung.EBEN, Steigung.richtung(LauncherSteigung(0.4, 0.2)))
        assertEquals("0 %", Steigung.text(LauncherSteigung(0.4, 0.2)))
        assertNull(LauncherContract.parseSummary("""{"steigung":null}""").steigung)
        assertNull(LauncherContract.parseSummary("{}").steigung)
        assertNull(Steigung.parse(org.json.JSONObject("""{"pct":80,"grad":38}""")))
        assertEquals(ZusatzKacheln.STRICH, Steigung.text(null))
        assertEquals(R.string.p1_steigung_kein_wert, Steigung.richtungText(null))
    }

    // ---------- Wohin ----------

    @Test
    fun wohinZieleUndNavigationsAdresse() {
        val z = Wohin.parse("""{"zuhause":{"name":"Daheim","lat":47.1,"lon":15.4},"arbeit":null}""")!!
        assertEquals("Daheim", z.zuhause!!.name)
        assertNull(z.arbeit)
        assertNull(Wohin.parse("kaputt"))
        assertNull(Wohin.parse("""{"zuhause":{"lat":120,"lon":0}}""")!!.zuhause)
        assertEquals("google.navigation:q=47.100000,15.400000", Wohin.uri(z.zuhause!!, Wohin.GOOGLE_MAPS))
        assertEquals("geo:0,0?q=47.100000,15.400000(Daheim)", Wohin.uri(z.zuhause!!, "com.waze"))
        assertEquals("geo:0,0?q=1.000000,2.000000(Mein%20B%C3%BCro)", Wohin.uri(Wohin.Ziel("Mein (Büro)", 1.0, 2.0), null))
    }

    // ---------- Studio ----------

    @Test
    fun studioGrussZustandUndBalken() {
        assertEquals(R.string.p1_gruss_morgen, Studio.gruss(7))
        assertEquals(R.string.p1_gruss_tag, Studio.gruss(13))
        assertEquals(R.string.p1_gruss_abend, Studio.gruss(19))
        assertEquals(R.string.p1_gruss_nacht, Studio.gruss(2))
        assertEquals(listOf<Any>(R.string.p1_zustand_versperrt, "P"), Studio.zustandTeile(true, "P", false))
        assertEquals(listOf<Any>(R.string.p1_zustand_laedt), Studio.zustandTeile(null, null, true))
        assertEquals(emptyList<Any>(), Studio.zustandTeile(null, "X", false))
        assertEquals(0.47f, Studio.balken(47.0)!!, 0.001f)
        assertNull(Studio.balken(null)); assertNull(Studio.balken(140.0))
    }

    @Test
    fun studioWerteSitzenAnDenRadAnkern() {
        val anker = FahrzeugBild.ankerLesen(datei("src/main/assets/fahrzeug/dolphin_punkte.json").readText())
        val r = LauncherReifen(2.4, 2.5, null, 2.3, null, null, listOf(null, null, null, "niedrig"))
        val raeder = Studio.raeder(r, Buehne.BAR, anker, Locale.GERMANY)
        assertEquals(4, raeder.size)
        val vl = raeder.first { it.anker == "rad_vl" }
        assertEquals("2,4", vl.wert); assertEquals(anker["rad_vl"]!!.x, vl.x, 0f); assertTrue(vl.sichtbar)
        assertEquals(ZusatzKacheln.STRICH, raeder.first { it.anker == "rad_hl" }.wert)
        assertTrue(raeder.first { it.anker == "rad_hr" }.warn)
        // ohne Ankerpunkte (Foto/Form): keine Werte am Bild, dann die Reihe darunter
        assertTrue(Studio.raeder(r, Buehne.BAR, null).isEmpty())
        assertEquals(listOf("35", "36"), Studio.raeder(r, Buehne.PSI, anker).take(2).map { it.wert })
    }

    @Test
    fun studioZeichenNurBekannteWerte() {
        val s = LauncherContract.parseSummary("""{"state":{"locked":true},"koerper":{"tueren":{"lf":false,"trunk":true},"fenster":{"vl":0},"dach":false}}""")
        assertEquals(false, Studio.zeichen(Studio.Zeichen.SCHLOSS, s))
        assertEquals(true, Studio.zeichen(Studio.Zeichen.KOFFERRAUM, s))
        assertNull(Studio.zeichen(Studio.Zeichen.SCHLOSS, null))
    }

    @Test
    fun vorlageStudioIstGueltigUndOhneFremdesBild() {
        assertTrue(Vorlagen.STUDIO in Vorlagen.WAHL)
        val l = Vorlagen.lesen(Vorlagen.STUDIO, datei("src/main/assets/vorlagen/studio.json").readText())!!
        val kacheln = l.seiten.flatten().mapNotNull { it.kachel }
        assertTrue(kacheln.containsAll(listOf(Kachel.STUDIO, Kachel.WOHIN, Kachel.MUSIK, Kachel.STEIGUNG)))
        assertEquals("motiv-15", l.hintergrund)
        assertEquals(11, l.seiten.flatten().size)   // nichts fiel bei der Prüfung weg
        assertTrue(FahrzeugKacheln.frei(Kachel.STUDIO))
    }

    // ---------- Texte ----------

    @Test
    fun p1TexteInAllenAchtSprachenMitGleichenPlatzhaltern() {
        fun eintraege(d: String) = Regex("""<string name="([^"]+)">(.*?)</string>""", RegexOption.DOT_MATCHES_ALL)
            .findAll(datei("src/main/res/$d/strings_p1.xml").readText()).associate { it.groupValues[1] to it.groupValues[2] }
        val basis = eintraege("values")
        assertTrue(basis.size >= 30)
        for (d in listOf("values-de", "values-fr", "values-it", "values-nl", "values-es", "values-pt", "values-tr", "values-pl", "values-hu")) {
            val e = eintraege(d)
            assertEquals(d, basis.keys, e.keys)
            for ((k, v) in e) {
                assertEquals("$d $k", Regex("%\\d\\$[sd]").findAll(basis.getValue(k)).count(), Regex("%\\d\\$[sd]").findAll(v).count())
                assertFalse("$d $k: nacktes '", Regex("""(?<!\\)'""").containsMatchIn(v))
            }
        }
        // keine Wörter, die hier nicht hingehören
        for (d in listOf("values", "values-de")) {
            val t = datei("src/main/res/$d/strings_p1.xml").readText()
            for (w in listOf("Yol" + "da", "Erpro" + "bung", "Test" + "version")) assertFalse(w, t.contains(w))
        }
    }
}
