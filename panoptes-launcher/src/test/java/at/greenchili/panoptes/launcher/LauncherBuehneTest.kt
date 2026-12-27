package at.greenchili.panoptes.launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.json.JSONObject
import java.io.File
import java.util.Locale

/**
 * 0.1.43.30 Vorlage „Bühne“: 3D-Auto auf der Drehbühne, Szenen, runde Schnellknöpfe, Reichweite + Reifen.
 * Belegt: Regeln ([Buehne]), sichere Wege der Knöpfe, Leistungsgrenzen der Seite, Vorlage, Kern-Liste, alle Sprachen.
 */
class LauncherBuehneTest {

    private fun wurzel(): File {
        var dir: File? = File(System.getProperty("user.dir")).absoluteFile
        while (dir != null) {
            if (File(dir, "settings.gradle.kts").isFile) return dir
            dir = dir.parentFile
        }
        throw AssertionError("Wurzel nicht gefunden")
    }

    private fun lies(rel: String) = File(wurzel(), rel).readText().replace("\r\n", "\n")
    private val l = "panoptes-launcher/src/main/"
    private val kt = l + "java/at/greenchili/panoptes/launcher/"

    private fun summary(
        locked: Boolean? = null, koerper: LauncherKoerper? = null, gear: String? = "P", acc: String? = "on",
        speed: Double? = 0.0, reifen: LauncherReifen? = null, laden: Boolean? = null
    ) = LauncherSummary("Surf", 312.0, 80.0, acc, gear, charging = laden?.let { LauncherCharging(it, null, null, null) },
        speedKmh = speed, reifen = reifen, locked = locked, koerper = koerper)

    // ---------- Regeln ----------

    @Test
    fun knoepfeLesenSchreibenAnordnen() {
        assertEquals(Buehne.STANDARD_KNOEPFE, Buehne.knoepfeLesen(null))
        assertEquals(Buehne.STANDARD_KNOEPFE, Buehne.knoepfeLesen("fremd,,"))
        assertEquals(listOf("ton", "schloss"), Buehne.knoepfeLesen(" ton,schloss,ton,hupe"))
        assertEquals("ton,schloss", Buehne.knoepfeSchreiben(listOf("ton", "schloss", "ton", "hupe")))
        val a = listOf("schloss", "fenster", "klima")
        assertEquals(listOf("fenster", "schloss", "klima"), Buehne.verschieben(a, "fenster", -1))
        assertEquals(a, Buehne.verschieben(a, "schloss", -1))           // Rand
        assertEquals(a, Buehne.verschieben(a, "klima", 1))
        assertEquals(a, Buehne.verschieben(a, "fenster", 2))            // nur ein Schritt
        assertEquals(listOf("schloss", "klima"), Buehne.umschalten(a, "fenster"))
        assertEquals(a + "ton", Buehne.umschalten(a, "ton"))
        assertEquals(listOf("ton"), Buehne.umschalten(listOf("ton"), "ton"))   // nie leer
        assertEquals(a, Buehne.umschalten(a, "hupe"))                   // nur bekannte Knöpfe
        assertFalse("keine Hupe, kein Licht", Buehne.KNOEPFE.any { it in listOf("hupe", "licht", "blinker", "aufsperren") })
    }

    @Test
    fun reifendruckBarUndPsi() {
        assertEquals("2.5", Buehne.druck(2.5, Buehne.BAR, Locale.ROOT))
        assertEquals("2,5", Buehne.druck(2.5, Buehne.BAR, Locale.GERMANY))
        assertEquals("36", Buehne.druck(2.5, Buehne.PSI))            // 36,26 psi
        assertEquals("—", Buehne.druck(null, Buehne.PSI))
        assertEquals("—", Buehne.druck(0.0, Buehne.BAR))
        assertEquals("—", Buehne.druck(25.0, Buehne.BAR))            // unplausibel
        assertEquals(Buehne.BAR, Buehne.standardEinheit(Locale.GERMANY))
        assertEquals(Buehne.PSI, Buehne.standardEinheit(Locale.US))
        assertEquals("312", Buehne.reichweite(311.6))
        assertEquals("—", Buehne.reichweite(null))
        assertEquals("—", Buehne.reichweite(-1.0))
    }

    @Test
    fun dreiDNurMitGenugSpeicher() {
        assertTrue(Buehne.dreiDErlaubt(false, false, 256, 900))
        assertFalse("Low-RAM-Gerät", Buehne.dreiDErlaubt(true, false, 256, 900))
        assertFalse("System meldet knapp", Buehne.dreiDErlaubt(false, true, 256, 900))
        assertFalse("kleine Speicherklasse", Buehne.dreiDErlaubt(false, false, 96, 900))
        assertFalse("wenig frei", Buehne.dreiDErlaubt(false, false, 256, 200))
        assertTrue("Bildrate begrenzt", Buehne.FPS in 10..30)
    }

    @Test
    fun adresseTraegtNurModellFarbeAkzentDrehenBildrate() {
        val u = Buehne.url("seagull", "#C8D2DC", 0xFF5FD6E6.toInt(), drehen = true)
        assertTrue(u.startsWith("http://127.0.0.1:8180/local/launcher-fahrzeug.html?buehne=1&"))
        val teile = u.substringAfter('?').split('&').map { it.substringBefore('=') }
        assertEquals(listOf("buehne", "modell", "farbe", "akzent", "drehen", "fps"), teile)
        assertTrue(u.contains("akzent=%235FD6E6")); assertTrue(u.contains("drehen=1"))
        assertTrue("kaputte Farbe → Standard", Buehne.url("seagull", "rot", 0, false).contains("farbe=%23E8E8EC"))
        assertTrue(Buehne.url("seagull", null, 0, false).contains("drehen=0"))
    }

    @Test
    fun zustandNurBelegteWerte() {
        assertEquals("{}", Buehne.zustand(null))
        assertEquals("{}", Buehne.zustand(summary()))
        val k = LauncherKoerper(mapOf("lf" to true, "trunk" to false, "fremd" to true), mapOf("vl" to 40, "vr" to 1, "dach" to 50), dach = false)
        val z = JSONObject(Buehne.zustand(summary(locked = false, koerper = k, laden = true)))
        assertTrue(z.getJSONObject("tueren").getBoolean("lf"))
        assertFalse(z.getJSONObject("tueren").getBoolean("trunk"))
        assertFalse("unbekannte Tür fällt weg", z.getJSONObject("tueren").has("fremd"))
        assertTrue(z.getJSONObject("fenster").getBoolean("vl"))
        assertFalse("1 % ist zu", z.getJSONObject("fenster").getBoolean("vr"))
        assertFalse("Dach nur, wenn das Auto eins meldet", z.getJSONObject("fenster").has("dach"))
        assertTrue(z.getBoolean("laedt")); assertFalse(z.getBoolean("zu"))
    }

    @Test
    fun knopfZustandUndSperren() {
        val k = LauncherKoerper(mapOf("trunk" to true), mapOf("vl" to 0, "vr" to 30, "dach" to 0), dach = true)
        val s = summary(locked = true, koerper = k)
        assertEquals(false, Buehne.knopfAn(Buehne.SCHLOSS, s))
        assertEquals(true, Buehne.knopfAn(Buehne.FENSTER, s))
        assertEquals(false, Buehne.knopfAn(Buehne.DACH, s))
        assertEquals(true, Buehne.knopfAn(Buehne.KOFFERRAUM, s))
        assertNull("unbekannt bleibt neutral", Buehne.knopfAn(Buehne.SCHLOSS, summary()))
        assertNull(Buehne.knopfAn(Buehne.TON, s))
        assertTrue(Buehne.dachDa(s)); assertFalse(Buehne.dachDa(summary()))
        assertNull("in P frei", Buehne.sperre(Buehne.FENSTER, s))
        assertEquals(FahrzeugStart.FensterSperre.FAHRT, Buehne.sperre(Buehne.DACH, summary(gear = "D", speed = 30.0)))
        assertNotNull("unbekannter Gang bei Zündung an sperrt", Buehne.sperre(Buehne.DACH, summary(gear = null, speed = null)))
        assertNull("Seitenfenster auch während der Fahrt", Buehne.sperre(Buehne.FENSTER, summary(gear = "D", speed = 90.0)))
        assertNull("Ton/Klima ohne Fenster-Sperre", Buehne.sperre(Buehne.TON, summary(gear = "D", speed = 30.0)))
    }

    // ---------- sichere Wege ----------

    @Test
    fun knoepfeNutzenNurVorhandeneSichereWege() {
        val m = MainQuelle.text()
        val block = m.substring(m.indexOf("internal fun MainActivity.buehnenKnopf("), m.indexOf("internal fun MainActivity.buehnenEinstellungen("))
        assertFalse("kein direkter Kern-Befehl aus den Knöpfen", block.contains("client."))
        assertTrue(block.contains("fahrzeugStart.alleTipp()"))                       // Rückfrage + Stand-Sperre
        assertTrue(block.contains("fahrzeugStart.fensterTipp(FahrzeugStart.DACH)"))
        assertTrue(block.contains("schlossFrage()"))
        assertTrue("Kofferraum nur über Panoptes", block.contains("oeffnePanoptes(\"vehicle\")"))
        assertTrue(block.contains("klimaFeld()"))
        assertTrue("Ton ändert nichts, zeigt nur den Regler", block.contains("ADJUST_SAME"))
        assertTrue(block.contains("oeffnePanoptes(\"display\")"))
        assertTrue("erst darfBedienen", block.contains("darfBedienen()"))
        val k = lies(kt + "BuehnenKachel.kt")
        assertFalse("keine JS-Brücke", k.contains("addJavascriptInterface"))
        assertFalse(k.contains("client."))
        assertTrue("Pause im Hintergrund", MainQuelle.text().contains("buehnenHalter.pausieren(true)"))
        assertTrue(m.contains("buehnenHalter.weg()"))
    }

    // ---------- Panoptes-Seite ----------

    @Test
    fun seiteNutztPanoptesRendererUndBegrenzt() {
        val html = lies("app/src/main/assets/web/local/launcher-fahrzeug.html")
        assertTrue(html.contains("../shared/ev-card-3d.js"))
        assertTrue("nur im Bühnen-Modus", html.contains("if (q.buehne === '1') {") && html.contains("'../shared/launcher-buehne.js?v=1'"))
        val js = lies("app/src/main/assets/web/shared/launcher-buehne.js")
        assertFalse("keine Dauerschleife", js.contains("setInterval("))
        assertTrue("höchstens 30 Bilder/s", js.contains("Math.min(30,"))
        assertTrue(js.contains("api.pause = function"))
        assertTrue(js.contains("document.hidden"))
        assertTrue("Rückfall ohne WebGL", js.contains("webglOk()") && js.contains("melde('fehler')"))
        assertTrue(js.contains("diagnostics.runnable === false"))
        assertTrue("gemeinsamer Renderer bleibt unverändert", js.contains("karte._autoFit = einpassen;"))
        assertFalse("keine Daten aus dem Netz", js.contains("XMLHttpRequest") || js.contains("fetch("))
        // Launcher-APK bleibt ohne three.js und ohne Modelle
        val assets = File(wurzel(), l + "assets").walkTopDown().filter { it.isFile }.map { it.name.lowercase() }.toList()
        assertFalse(assets.any { it.endsWith(".glb") || it.contains("three") })
    }

    // ---------- Vorlage, Szenen, Kern ----------

    @Test
    fun vorlageBuehne() {
        assertTrue(Buehne.VORLAGE in Vorlagen.WAHL)
        val l0 = Vorlagen.lesen(Vorlagen.BUEHNE, lies(l + "assets/" + Vorlagen.datei(Vorlagen.BUEHNE)))
        assertNotNull(l0)
        val s1 = l0!!.seiten[0].mapNotNull { it.kachel }
        assertEquals(listOf(Kachel.BUEHNE, Kachel.SCHNELLKNOEPFE, Kachel.UHR, Kachel.MUSIK), s1)
        assertEquals(Buehne.STANDARD_SZENE, l0.hintergrund)
        assertTrue(l0.zeige3d)
        // Szenen sind die eigenen Blender-Renderings 15–20 (keine Fremdbilder, Quelle in QUELLEN.md)
        Buehne.SZENEN.forEach { assertTrue(it, SzenenBilder.ist(Motive.nummer(it))) }
        assertEquals(6, Buehne.SZENEN.toSet().size)
        assertTrue(lies(l + "assets/fahrzeug/QUELLEN.md").contains("assets/szenen/"))
        // Standard-Launcher unverändert
        assertFalse(lies(l + "assets/vorlagen/standard.json").contains("buehne"))
        assertEquals(LauncherGroesse.AUTO, Vorlagen.groesse(Vorlagen.BUEHNE))
    }

    @Test
    fun kernKenntDieKacheln() {
        val k = lies("app/src/main/java/at/greenchili/surfmate/server/LauncherLayoutPruefung.java")
        assertTrue(k.contains("\"buehne\", \"schnellknoepfe\""))
        assertTrue(FahrzeugKacheln.frei(Kachel.BUEHNE))
        assertFalse("Knopfreihe auf Glas, damit auf hellen Szenen lesbar", FahrzeugKacheln.frei(Kachel.SCHNELLKNOEPFE))
    }

    // ---------- Sprachen, Symbole ----------

    @Test
    fun alleSprachenVollstaendig() {
        val ordner = listOf("values", "values-de", "values-es", "values-fr", "values-it", "values-nl", "values-pt", "values-tr", "values-pl", "values-hu")
        fun eintraege(d: String) = Regex("""<string name="([^"]+)">(.*?)</string>""").findAll(lies(l + "res/$d/strings_buehne.xml"))
            .associate { it.groupValues[1] to it.groupValues[2] }
        val basis = eintraege("values")
        assertTrue(basis.size >= 30)
        for (d in ordner) {
            val e = eintraege(d)
            assertEquals(d, basis.keys, e.keys)
            for ((k, v) in e) {
                assertTrue("$d $k leer", v.isNotBlank())
                assertEquals("$d $k Platzhalter", Regex("%\\d\\$[sd]").findAll(basis.getValue(k)).count(), Regex("%\\d\\$[sd]").findAll(v).count())
                assertFalse("$d $k: nacktes Apostroph", Regex("(?<!\\\\)'").containsMatchIn(v))
            }
        }
        for (s in listOf("fenster", "dach", "kofferraum", "ton", "tacho")) assertTrue(File(wurzel(), l + "res/drawable/ic_pn_$s.xml").isFile)
    }
}
