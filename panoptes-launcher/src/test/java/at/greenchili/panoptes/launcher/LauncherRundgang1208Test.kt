package at.greenchili.panoptes.launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream

/**
 * Rundgang 08.12.2026, Abschnitt D (Launcher) und U-8. Verhalten zuerst (reine Klassen), dazu die Verdrahtung in
 * MainActivity/Manifest als Quelltext-Prüfung.
 */
class LauncherRundgang1208Test {

    private fun quelle(rel: String): String =
        listOf(File(rel), File("panoptes-launcher/$rel")).first { it.isFile }.readText().replace("\r\n", "\n")

    private val main by lazy { MainQuelle.text() }

    /** Stream, der unendlich viele Bytes liefert und zählt, wie viele gelesen wurden. */
    private class Endlos : InputStream() {
        var gelesen = 0L
        override fun read(): Int { gelesen++; return '['.code }
        override fun read(b: ByteArray, off: Int, len: Int): Int { java.util.Arrays.fill(b, off, off + len, '['.code.toByte()); gelesen += len; return len }
    }

    // ---------------- D-1: Import ----------------

    @Test fun d1GrosseDateiWirdNachGrenzePlusEinemByteAbgebrochen() {
        val s = Endlos()
        val e = LayoutDatei.lesen(s)
        assertNull(e.layout)
        assertEquals(LayoutDatei.Fehler.ZU_GROSS, e.fehler)
        assertTrue("liest höchstens 256 kB + 1 Byte (gelesen: ${s.gelesen})", s.gelesen <= LayoutDatei.MAX_BYTES + 1L)
    }

    @Test fun d1GenauAnDerGrenzeIstErlaubtDanachNicht() {
        assertEquals(LayoutDatei.MAX_BYTES, LayoutDatei.begrenztLesen(ByteArrayInputStream(ByteArray(LayoutDatei.MAX_BYTES)))!!.size)
        assertNull(LayoutDatei.begrenztLesen(ByteArrayInputStream(ByteArray(LayoutDatei.MAX_BYTES + 1))))
        // Stream, der in kleinen Stücken liefert
        val stueckig = object : InputStream() {
            var n = 0
            override fun read(): Int = if (n++ < 1000) 'a'.code else -1
            override fun read(b: ByteArray, off: Int, len: Int): Int { val r = read(); if (r < 0) return -1; b[off] = r.toByte(); return 1 }
        }
        assertEquals(1000, LayoutDatei.begrenztLesen(stueckig)!!.size)
    }

    @Test fun d1TiefVerschachteltWirdVorDemParsenAbgelehnt() {
        val tief = "{\"format\":\"panoptes-launcher-layout\",\"version\":1,\"x\":" + "[".repeat(100_000) + "]".repeat(100_000) + "}"
        val e = LayoutDatei.ausText(tief)
        assertNull(e.layout)
        assertEquals(LayoutDatei.Fehler.ZU_TIEF, e.fehler)
        assertNull("gespeichert genauso", LayoutDatei.gespeichert(tief))
        // Klammern in Zeichenketten zählen nicht
        assertEquals(1, LayoutDatei.tiefe("{\"a\":\"[[[[[[[[[[[[[[[[[[[[[[\\\"[[[\"}"))
        assertEquals(3, LayoutDatei.tiefe("{\"s\":[[1]]}"))
    }

    @Test fun d1GueltigesLayoutUndKaputteDateien() {
        val std = Raster.standard(null)
        val e = LayoutDatei.lesen(ByteArrayInputStream(Raster.toJson(std).toByteArray(Charsets.UTF_8)))
        assertNull(e.fehler)
        assertEquals(Raster.toJson(std), Raster.toJson(e.layout!!))
        assertTrue("echtes Layout weit unter der Tiefengrenze", LayoutDatei.tiefe(Raster.toJson(std)) <= 4)
        assertEquals(LayoutDatei.Fehler.FORMAT, LayoutDatei.ausText("kein json").fehler)
        assertEquals(LayoutDatei.Fehler.FORMAT, LayoutDatei.ausText("{\"format\":\"anderes\"}").fehler)
        assertEquals(LayoutDatei.Fehler.FORMAT, LayoutDatei.ausText("").fehler)
        assertEquals(LayoutDatei.Fehler.LESEN, LayoutDatei.lesen(null).fehler)
        val kaputt = object : InputStream() { override fun read(): Int = throw IOException("weg") }
        assertEquals(LayoutDatei.Fehler.LESEN, LayoutDatei.lesen(kaputt).fehler)
        assertNull(LayoutDatei.gespeichert(null))
    }

    @Test fun d1RiesigeKoordinatenLaufenNichtUeber() {
        fun datei(element: String) = "{\"format\":\"panoptes-launcher-layout\",\"version\":${Raster.VERSION},\"seiten\":[[${element}]]}"
        // fein: fx + fb lief als Int über und kam so durch die Randprüfung
        val fein = LayoutDatei.ausText(datei("{\"id\":\"w1\",\"typ\":\"widget\",\"kachel\":\"uhr\",\"x\":0,\"y\":0,\"b\":2,\"h\":1,\"fx\":2147483640,\"fy\":0,\"fb\":100,\"fh\":8}"))
        assertNotNull(fein.layout)
        assertTrue("Element mit Überlauf fällt weg", fein.layout!!.seiten[0].isEmpty())
        // grob: x * 8 ergab 0 (2^29 * 8 = 2^32)
        val grob = LayoutDatei.ausText(datei("{\"id\":\"a1\",\"typ\":\"app\",\"paket\":\"com.example.app\",\"x\":536870912,\"y\":0}"))
        assertTrue(grob.layout!!.seiten[0].isEmpty())
        assertFalse(Frei.imRand(intArrayOf(Int.MAX_VALUE - 5, 0, 100, 8)))
        assertTrue(Frei.imRand(intArrayOf(0, 0, Frei.BREITE, Frei.HOEHE)))
    }

    @Test fun d1ImportUndStartSindVerdrahtet() {
        val imp = main.substringAfter("REQ_IMPORT -> {").substringBefore("}\n            }")
        assertTrue(imp.contains("LayoutDatei.lesen("))
        assertFalse("nie mehr ganz einlesen", imp.contains("readBytes()"))
        assertTrue("Fehler fangen auch Error (Speicher/Stapel)", main.contains("} catch (_: Throwable) {   // D-1"))
        val c = main.substringAfter("override fun onCreate(").substringBefore("override fun onNewIntent(")
        assertTrue("Start: nicht zeichenbar = Standard-Layout", c.contains("try { baueAlles() } catch (t: Throwable) { layoutNotfall(t) }"))
        val lade = main.substringAfter("internal fun MainActivity.ladeLayout()").substringBefore("internal fun MainActivity.aendern(")
        assertFalse(lade.contains("Raster.fromJson("))
        assertTrue(lade.contains("LayoutDatei.gespeichert(") && lade.contains("?: Raster.standard(null)"))
        val notfall = main.substringAfter("internal fun MainActivity.layoutNotfall(").substringBefore("internal fun MainActivity.sicherZeichnen(")
        assertTrue(notfall.contains("aendern(Raster.standard(null))") && notfall.contains("KEY_LAYOUT_KAPUTT"))
        assertTrue("Kern-Stand zeichnet mit Rückfall", main.substringAfter("internal fun MainActivity.uebernimmKern(").substringBefore("internal fun MainActivity.kernSpeichern(").contains("sicherZeichnen()"))
    }

    // ---------------- D-2: Sicherheitsnetz ----------------

    @Test fun d2DreiAbstuerzeIn60SekundenOeffnenDieNotansicht() {
        val t = 1_000_000L
        assertFalse(Notfall.notansicht(emptyList(), t))
        assertFalse("zwei reichen nicht", Notfall.notansicht(listOf(t - 10_000, t - 5_000), t))
        assertTrue(Notfall.notansicht(listOf(t - 50_000, t - 20_000, t - 1_000), t))
        assertFalse("älter als 60 s zählt nicht", Notfall.notansicht(listOf(t - 70_000, t - 20_000, t - 1_000), t))
        assertFalse("Zukunft (Uhr verstellt) zählt nicht", Notfall.notansicht(listOf(t + 5_000, t + 6_000, t + 7_000), t))
    }

    @Test fun d2ListeBleibtKleinUndUnlesbaresFaelltWeg() {
        var roh: String? = null
        repeat(20) { roh = Notfall.anhaengen(roh, it.toLong()) }
        assertEquals((12L..19L).toList(), Notfall.lesen(roh))
        assertEquals(listOf(5L, 7L), Notfall.lesen("5,x,,7"))
        assertEquals(emptyList<Long>(), Notfall.lesen(null))
    }

    @Test fun d2RendererTodNimmtDieAppNichtMit() {
        assertFalse(RendererWache.aus(0)); assertFalse(RendererWache.aus(1)); assertTrue(RendererWache.aus(2))
        assertTrue(main.contains("override fun onRenderProcessGone(") && main.contains("RendererWache.aus(renderTot)"))
        val b = quelle("src/main/java/at/greenchili/panoptes/launcher/BuehnenKachel.kt")
        assertTrue(b.contains("override fun onRenderProcessGone(") && b.contains("RendererWache.aus(halter.renderTot)"))
        listOf(main, b).forEach { q ->
            val r = q.substringAfter("override fun onRenderProcessGone(").substringBefore("\n                }\n")
            assertTrue("behandelt = true, sonst beendet Android die App", r.contains("return true"))
        }
    }

    @Test fun d2NotansichtIstVerdrahtet() {
        val c = main.substringAfter("override fun onCreate(").substringBefore("override fun onNewIntent(")
        assertTrue(c.indexOf("Notfall.anmelden(this)") in 0 until c.indexOf("layout = ladeLayout()"))
        assertTrue(c.contains("Notfall.istNotfall(this, System.currentTimeMillis())") && c.contains("NotfallActivity::class.java"))
        assertTrue("sauberer Lauf leert die Liste", c.contains("Notfall.vergessen(this) }, Notfall.SAUBER_MS"))
        assertTrue(main.substringAfter("override fun onDestroy()").substringBefore("super.onDestroy()").contains("if (!notfallUmgeleitet) {"))
        val manifest = quelle("src/main/AndroidManifest.xml")
        assertTrue(manifest.contains("android:name=\".NotfallActivity\"\n            android:exported=\"false\""))
        val n = quelle("src/main/java/at/greenchili/panoptes/launcher/NotfallActivity.kt")
        assertFalse("Notansicht ohne WebView/Kern/Layout-Bau", n.contains("import android.webkit") || n.contains("PanoptesClient(") || n.contains("baueAlles("))
        assertTrue("Rückweg zu BYD schaltet den eigenen HOME-Alias ab", n.contains("HomeSchalter.setze(this, false)"))
    }

    // ---------------- D-3: Rückgängig ----------------

    @Test fun d3RueckgaengigZehnSekundenImSelbenZustand() {
        val s = Rueckweg.neu("{}", LauncherGroesse.AUTO, LayoutZustand.PARKEN, "x", 1_000L)
        assertTrue(Rueckweg.offen(s, LayoutZustand.PARKEN, 1_000L))
        assertTrue(Rueckweg.offen(s, LayoutZustand.PARKEN, 10_999L))
        assertFalse("abgelaufen", Rueckweg.offen(s, LayoutZustand.PARKEN, 11_000L))
        assertFalse("anderer Zustand", Rueckweg.offen(s, LayoutZustand.FAHREN, 2_000L))
        assertFalse("Uhr zurückgestellt", Rueckweg.offen(s, LayoutZustand.PARKEN, -50_000L))
        assertFalse(Rueckweg.offen(null, LayoutZustand.PARKEN, 1_000L))
        assertEquals(4_000L, Rueckweg.rest(s, 7_000L)); assertEquals(0L, Rueckweg.rest(s, 20_000L))
    }

    @Test fun d3ImportVorlageUndZuruecksetzenSichernVorher() {
        val t = main.substringAfter("internal fun MainActivity.layoutTauschen(").substringBefore("internal fun MainActivity.layoutNotfall(")
        assertTrue("erst sichern, dann ersetzen", t.indexOf("rueckwegMerken(Rueckweg.neu(") in 0 until t.indexOf("aendern(neu)"))
        assertTrue("nicht zeichenbar = altes bleibt", t.contains("aendern(alt); baueAlles()"))
        assertTrue(main.substringAfter("REQ_IMPORT -> {").substringBefore("}\n            }").contains("layoutTauschen(neu, getString(R.string.import_ok))"))
        assertTrue(main.substringAfter("internal fun MainActivity.zuruecksetzenFragen()").substringBefore("internal class Frageknopf").contains("layoutTauschen(Raster.standard("))
        assertTrue(main.substringAfter("internal fun MainActivity.vorlageSetzen(").substringBefore("// ====").contains("layoutTauschen(Vorlagen.anwenden(layout, neu)"))
        assertTrue("erster Start ohne Rückgängig", main.contains("vorlageSetzen(v, rueckweg = false)"))
        assertTrue("Balken übersteht den Neuaufbau", main.substringAfter("internal fun baueAlles()").substringBefore("internal fun zeigeHinweis(").contains("rueckBalkenZeigen()"))
        val r = main.substringAfter("internal fun MainActivity.rueckgaengigAusfuehren()").substringBefore("// ====")
        assertTrue("alte Größe wieder (Vorlage mit Größe)", r.contains("LauncherGroesse.speichern(this, s.groesse); recreate()"))
        assertTrue("nur im Stand", r.contains("!darfBedienen()"))
    }

    // ---------------- D-4 ----------------

    @Test fun d4TippflaechenSchrumpfenNichtUnter085() {
        assertEquals(1f, LauncherGroesse.bedienAusgleich(1f), 1e-4f)
        assertEquals(1f, LauncherGroesse.bedienAusgleich(0.85f), 1e-4f)
        assertEquals(0.85f / 0.7f, LauncherGroesse.bedienAusgleich(0.7f), 1e-4f)
        assertEquals("Tippfläche bei 0,7 so groß wie bei 0,85", 0.85f, 0.7f * LauncherGroesse.bedienAusgleich(0.7f), 1e-4f)
        assertEquals(1f, LauncherGroesse.bedienAusgleich(Float.NaN), 1e-4f)
        assertEquals(1f, LauncherGroesse.bedienAusgleich(0f), 1e-4f)
        val ui = quelle("src/main/java/at/greenchili/panoptes/launcher/Bausteine.kt")
        assertTrue(ui.contains("fun bd(v: Int) = dp(Math.round(v * bedien * ausgleich))"))
        assertTrue(ui.contains("fun tipp(v: Int) = dp(Math.round(v * ausgleich))"))
        assertFalse("Statussymbole sind Tippflächen", main.contains("ui.lp(ui.dp(44), ui.dp(44)"))
    }

    @Test fun d4KlartextNurZumKernAufDemGeraet() {
        val manifest = quelle("src/main/AndroidManifest.xml")
        assertFalse(manifest.contains("usesCleartextTraffic"))
        assertTrue(manifest.contains("android:networkSecurityConfig=\"@xml/netz_sicherheit\""))
        val n = quelle("src/main/res/xml/netz_sicherheit.xml")
        assertTrue(n.contains("<base-config cleartextTrafficPermitted=\"false\" />"))
        val erlaubt = Regex("<domain[^>]*>([^<]+)</domain>").findAll(n).map { it.groupValues[1] }.toSet()
        assertEquals(setOf("127.0.0.1", "localhost"), erlaubt)
        // jede http-Adresse im Launcher zeigt auf 127.0.0.1
        File(listOf(File("src/main/java"), File("panoptes-launcher/src/main/java")).first { it.isDirectory }, "at/greenchili/panoptes/launcher")
            .listFiles()!!.filter { it.name.endsWith(".kt") }.forEach { f ->
                Regex("\"http://([^\"/:]+)").findAll(f.readText()).forEach { m ->
                    val host = m.groupValues[1]
                    assertTrue("${f.name}: $host", host == "127.0.0.1" || host == "www.w3.org" || host.startsWith("\$") || host.startsWith("("))
                }
            }
    }

    @Test fun d4AlleSprachenHabenAlleTexte() {
        val res = listOf(File("src/main/res"), File("panoptes-launcher/src/main/res")).first { it.isDirectory }
        val sprachen = res.listFiles()!!.filter { it.name == "values" || it.name.matches(Regex("values-[a-z]{2}")) }
        assertEquals(10, sprachen.size)
        fun namen(f: File) = Regex("<string name=\"([^\"]+)\"").findAll(f.readText()).map { it.groupValues[1] }.toSet()
        listOf("strings_sprache.xml", "strings_rundgang.xml", "strings_p1.xml", "strings_buehne.xml").forEach { datei ->
            val basis = namen(File(res, "values/$datei"))
            sprachen.forEach { s ->
                val f = File(s, datei)
                assertTrue("${s.name}/$datei fehlt", f.isFile)
                assertEquals("${s.name}/$datei", basis, namen(f))
            }
        }
    }

    // ---------------- U-8 ----------------

    @Test fun u8ErsteFrageImLauncherStil() {
        val a = main.substringAfter("internal fun MainActivity.startAngebot()").substringBefore("internal fun MainActivity.istStartbildschirm()")
        assertFalse(a.contains("AlertDialog"))
        val f = main.substringAfter("internal fun MainActivity.frage(").substringBefore("// ====")
        assertTrue("große Knöpfe", f.contains("ui.bd(Mass.TIPPFLAECHE)") && f.contains("ui.act(null, k.text, primary = k.hervor)"))
        assertTrue("eigene Ebene über offenen Fenstern", f.contains("root.addView(ebene, FrameLayout.LayoutParams(-1, -1))") && !f.contains("schliesseOverlay()"))
        assertTrue("Zurück schließt zuerst die Frage", main.substringAfter("override fun onBackPressed()").substringBefore("// ====").contains("frageEbene != null -> frageZu()"))
    }

    @Test fun u8AppsUndEinstellungenNurEinmal() {
        assertTrue(DockPlatz.appsEinstellungenImDock(reiterZeileSichtbar = false))
        assertFalse(DockPlatz.appsEinstellungenImDock(reiterZeileSichtbar = true))
        assertTrue("ohne die zwei ist das Dock schmaler", DockPlatz.fest(1f, ohneAppsEinstellungen = true) < DockPlatz.fest(1f))
        assertEquals(DockPlatz.fest(1f) - 2 * 76 - 10, DockPlatz.fest(1f, true))
        val d = main.substringAfter("internal fun dock(").substringBefore("private fun klimaBedienung(")
        assertTrue(d.contains("DockPlatz.appsEinstellungenImDock(reiterZeileSichtbar())") && d.contains("if (mitAppsEinstellungen) {"))
        val r = main.substringAfter("internal fun reiterZeile(").substringBefore("// ---------- Dock")
        assertFalse("„Hinzufügen“ nur im Dock", r.contains("getString(R.string.hinzufuegen)"))
        assertTrue("Plus mit Ansage", r.contains("contentDescription = getString(R.string.waehle_schnell)"))
        assertTrue("Dock-Beschriftung größer als 12 sp", DockPlatz.SCHRIFT >= 14f)
    }

    @Test fun u8OhneDatenEinSatzStattStriche() {
        val leer = LauncherSummary(null, null, null, null, null)
        assertEquals(DatenHinweis.Grund.OHNE_PANOPTES, DatenHinweis.grund(null, online = false, ohnePanoptes = true))
        assertEquals(DatenHinweis.Grund.KEINE_VERBINDUNG, DatenHinweis.grund(null, online = false, ohnePanoptes = false))
        assertEquals(DatenHinweis.Grund.WARTET, DatenHinweis.grund(leer, online = true, ohnePanoptes = false))
        assertNull(DatenHinweis.grund(leer.copy(socPct = 55.0), online = true, ohnePanoptes = false))
        assertNull(DatenHinweis.grund(leer.copy(speedKmh = 0.0), online = false, ohnePanoptes = false))
        assertFalse(DatenHinweis.reifenZeigen(null))
        assertFalse(DatenHinweis.reifenZeigen(LauncherReifen(null, null, null, null, 2.0, 3.0)))
        assertTrue(DatenHinweis.reifenZeigen(LauncherReifen(null, 2.4, null, null, null, null)))
        val f = main.substringAfter("internal fun fahrzeugFeld()").substringBefore("internal fun MainActivity.buehneUeber(")
        assertTrue(f.contains("DatenHinweis.grund(s, online, KernVerbindung.ohnePanoptes())") && f.contains("DatenHinweis.reifenZeigen(r)"))
    }
}
