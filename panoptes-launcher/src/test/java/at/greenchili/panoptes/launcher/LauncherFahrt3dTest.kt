package at.greenchili.panoptes.launcher

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Locale

/**
 * 0.1.43.52 Vorlage „Fahrt 3D“: Lesen der Fahrt-Abfrage, veraltete und fehlende Werte, Wechsel Fahren/Parken, Takt,
 * Nachricht an die 3D-Seite, Skizze ohne 3D, Vorlage, sichere Verdrahtung und alle Sprachen.
 */
class LauncherFahrt3dTest {
    private fun wurzel(): File {
        var d: File? = File(System.getProperty("user.dir")).absoluteFile
        while (d != null) { if (File(d, "settings.gradle.kts").isFile) return d; d = d.parentFile }
        throw AssertionError("Wurzel nicht gefunden")
    }

    private fun lies(rel: String) = File(wurzel(), rel).readText().replace("\r\n", "\n")
    private val l = "panoptes-launcher/src/main/"
    private val kt = l + "java/at/greenchili/panoptes/launcher/"

    private val voll = """{"ok":true,"kmh":48,"pos":{"lat":49.9,"lng":0.1,"alterMs":400,"kurs":90.5},"karte":"community",
        "route":{"id":7,"ziel":"Beispielplatz","form":"abc","status":"aktiv","restM":7000,"restS":630,"limit":50,
        "manoever":{"typ":10,"text":"Rechts abbiegen","distM":140}}}"""

    private fun stand(text: String = voll, alt: FahrtStand? = null, zeit: Long = 1_000L) = Fahrt3d.lesen(text, alt, zeit)!!

    // ---------- Lesen ----------

    @Test
    fun antwortLesen() {
        val s = stand()
        assertEquals(49.9, s.lat!!, 1e-9); assertEquals(90.5, s.kurs!!, 1e-9); assertEquals(48.0, s.kmh!!, 1e-9)
        assertEquals("community", s.karte)
        assertEquals(10, s.route!!.manoever!!.typ); assertEquals(50, s.route!!.limit)
        assertEquals("die Linie muss nicht noch einmal kommen", 7L, Fahrt3d.bekannt(s))
    }

    @Test
    fun linieBleibtNurBeiDerselbenRoute() {
        val alt = stand()
        val ohneForm = voll.replace("\"form\":\"abc\",", "")
        assertEquals("abc", stand(ohneForm, alt).route!!.form)
        val andere = stand(ohneForm.replace("\"id\":7", "\"id\":8"), alt)
        assertNull("alte Linie nie an einer neuen Route", andere.route!!.form)
        assertEquals("Linie neu anfordern", 0L, Fahrt3d.bekannt(andere))
        assertEquals(0L, Fahrt3d.bekannt(null))
    }

    @Test
    fun kaputteUndLeereAntworten() {
        assertNull(Fahrt3d.lesen(null, null, 0)); assertNull(Fahrt3d.lesen("", null, 0)); assertNull(Fahrt3d.lesen("[]", null, 0))
        assertNull(Fahrt3d.lesen("""{"ok":false}""", null, 0))
        val leer = Fahrt3d.lesen("""{"ok":true,"pos":null,"karte":"fremd","route":null,"kmh":null}""", null, 0)!!
        assertNull(leer.lat); assertNull(leer.route); assertNull(leer.kmh); assertEquals("keine", leer.karte)
        // nur halbe oder unmögliche Position = keine
        assertNull(Fahrt3d.lesen("""{"ok":true,"pos":{"lat":49.9,"alterMs":1}}""", null, 0)!!.lat)
        assertNull(Fahrt3d.lesen("""{"ok":true,"pos":{"lat":149.9,"lng":2,"alterMs":1}}""", null, 0)!!.lat)
        // Position ohne Alter gilt nicht als frisch
        assertFalse(Fahrt3d.positionDa(Fahrt3d.lesen("""{"ok":true,"pos":{"lat":49.9,"lng":0.1}}""", null, 0), 0))
    }

    // ---------- Veraltet ----------

    @Test
    fun alteWerteGeltenNicht() {
        val s = stand()
        assertEquals(Fahrt3d.Hinweis.ANWEISUNG, Fahrt3d.hinweis(s, 2_000))
        assertEquals("Kern antwortet nicht mehr: kein Pfeil stehen lassen", Fahrt3d.Hinweis.OHNE_POSITION, Fahrt3d.hinweis(s, 1_000 + Fahrt3d.ANTWORT_MAX_MS + 1))
        assertEquals("Uhr zurückgestellt", Fahrt3d.Hinweis.OHNE_POSITION, Fahrt3d.hinweis(s, 0))
        assertEquals(Fahrt3d.Hinweis.OHNE_POSITION, Fahrt3d.hinweis(null, 0))
        val alt = stand(voll.replace("\"alterMs\":400", "\"alterMs\":29000"))
        assertTrue(Fahrt3d.positionDa(alt, 1_500)); assertFalse("altert hier weiter", Fahrt3d.positionDa(alt, 3_000))
        // Tempo: frische Fahrt-Abfrage gilt, auch wenn sie „kein Wert“ sagt; sonst die normale Abfrage
        assertEquals(48.0, Fahrt3d.tempo(s, 30.0, 1_500)!!, 0.0)
        assertNull(Fahrt3d.tempo(stand(voll.replace("\"kmh\":48", "\"kmh\":null")), 30.0, 1_500))
        assertEquals(30.0, Fahrt3d.tempo(s, 30.0, 60_000)!!, 0.0)
        assertEquals(50, Fahrt3d.limit(s, null, 1_500)); assertNull(Fahrt3d.limit(s, null, 60_000)); assertEquals(30, Fahrt3d.limit(s, 30, 60_000))
    }

    @Test
    fun hinweiseJeZustand() {
        fun mit(status: String) = Fahrt3d.hinweis(stand(voll.replace("\"status\":\"aktiv\"", "\"status\":\"$status\"")), 1_500)
        assertEquals(Fahrt3d.Hinweis.ABSEITS, mit("abseits")); assertEquals(Fahrt3d.Hinweis.ANGEKOMMEN, mit("angekommen"))
        assertEquals(Fahrt3d.Hinweis.OHNE_POSITION, mit("ohne_position")); assertEquals(Fahrt3d.Hinweis.OHNE_POSITION, mit("neu_unbekannt"))
        assertEquals("CarPlay oder keine Navigation", Fahrt3d.Hinweis.OHNE_ROUTE,
            Fahrt3d.hinweis(stand("""{"ok":true,"pos":{"lat":49.9,"lng":0.1,"alterMs":1},"karte":"osm","route":null}"""), 1_500))
        assertNull("Limit nur auf der Route", Fahrt3d.limit(stand(voll.replace("aktiv", "abseits")), null, 1_500))
    }

    // ---------- Fahren / Parken ----------

    @Test
    fun wechselFahrenSofortParkenMitRuhe() {
        val w = Fahrt3d.Wechsel()
        assertEquals(Fahrt3d.PARKEN, w.ansicht)
        assertFalse("ohne Daten bleibt es ruhig", w.melde(true, null, null, null, null, null, 0))
        assertTrue(w.melde(true, null, "D", "on", false, 0.0, 1_000)); assertEquals(Fahrt3d.FAHREN, w.ansicht)
        assertFalse(w.melde(true, null, "P", "on", false, 0.0, 2_000))
        assertFalse("beim Rangieren nicht springen", w.melde(true, null, "R", "on", false, 0.0, 4_000))
        assertFalse(w.melde(true, null, "P", "on", false, 0.0, 7_000))
        assertFalse(w.melde(true, null, "P", "on", false, 0.0, 10_900))
        assertTrue(w.melde(true, null, "P", "on", false, 0.0, 11_000)); assertEquals(Fahrt3d.PARKEN, w.ansicht)
        assertTrue("Tempo zählt auch ohne Gang", w.melde(true, null, null, "on", false, 12.0, 12_000))
        assertFalse(w.melde(true, null, "P", "on", true, 0.0, 13_000)); assertTrue("am Kabel = Parken", w.melde(true, null, "P", "on", true, 0.0, 17_000))
    }

    @Test
    fun wechselAbschaltbar() {
        val w = Fahrt3d.Wechsel()
        assertFalse(w.melde(false, null, "D", "on", false, 80.0, 0)); assertEquals("ausgeschaltet gilt nur die Wahl", Fahrt3d.PARKEN, w.ansicht)
        assertTrue(w.melde(false, Fahrt3d.FAHREN, "P", "on", false, 0.0, 1)); assertFalse(w.melde(false, Fahrt3d.FAHREN, "P", "off", false, 0.0, 99_000))
        assertEquals(Fahrt3d.FAHREN, w.ansicht)
    }

    @Test
    fun taktRuhtBeimParkenUndVerdeckt() {
        assertNull("beim Parken keine laufende Abfrage", Fahrt3d.taktMs(Fahrt3d.PARKEN, true, 0.0))
        assertNull("hinter CarPlay keine Abfrage", Fahrt3d.taktMs(Fahrt3d.FAHREN, false, 80.0))
        assertEquals(1_000L, Fahrt3d.taktMs(Fahrt3d.FAHREN, true, 50.0)); assertEquals(1_000L, Fahrt3d.taktMs(Fahrt3d.FAHREN, true, null))
        assertEquals(3_000L, Fahrt3d.taktMs(Fahrt3d.FAHREN, true, 0.0))
    }

    // ---------- Texte, Pfeile ----------

    @Test
    fun streckeUndZeit() {
        assertEquals("—", Fahrt3d.strecke(null)); assertEquals("40 m", Fahrt3d.strecke(42.0)); assertEquals("150 m", Fahrt3d.strecke(140.0))
        assertEquals("950 m", Fahrt3d.strecke(974.0)); assertEquals("1.0 km", Fahrt3d.strecke(990.0, Locale.ROOT))
        assertEquals("1,2 km", Fahrt3d.strecke(1_240.0, Locale.GERMANY)); assertEquals("14 km", Fahrt3d.strecke(13_900.0))
        assertEquals(0 to 1, Fahrt3d.restzeit(5.0)); assertEquals(1 to 5, Fahrt3d.restzeit(3_900.0)); assertNull(Fahrt3d.restzeit(null))
    }

    @Test
    fun zielNichtZuFruehMelden() {
        assertEquals("Rechts abbiegen", Fahrt3d.anweisung(stand().route))
        val ziel = voll.replace("\"typ\":10,\"text\":\"Rechts abbiegen\"", "\"typ\":4,\"text\":\"Ziel erreicht\"")
        assertEquals("Beispielplatz", Fahrt3d.anweisung(stand(ziel).route))
        assertEquals("", Fahrt3d.anweisung(null))
    }

    @Test
    fun pfeileWieInPanoptes() {
        // dieselbe Zählung wie ManoeverPfeil im Kern: rechts nie gespiegelt, links immer
        val app = lies("app/src/main/java/at/greenchili/surfmate/navmap/nav/ManoeverPfeil.kt")
        for (typ in 0..45) {
            val zeile = Regex("""^\s*([\d, ]+) -> R\.drawable\.(\w+)""", RegexOption.MULTILINE).findAll(app)
                .firstOrNull { m -> m.groupValues[1].split(',').any { it.trim() == typ.toString() } }?.groupValues?.get(2)
            val p = Fahrt3d.pfeil(typ)
            assertEquals("Typ $typ: Pfeil genau dann, wenn Panoptes einen hat", zeile != null, p != null)
            if (typ in 12..13) continue   // Wenden ist nach links gezeichnet, siehe unten
            if (zeile != null && zeile.endsWith("_left")) assertTrue("$typ nach links", p!!.second)
            if (zeile != null && zeile.endsWith("_right")) assertFalse("$typ nach rechts", p!!.second)
        }
        assertEquals("wenden rechts/links verschieden", true to false, Fahrt3d.pfeil(12)!!.second to Fahrt3d.pfeil(13)!!.second)
    }

    // ---------- Seite ----------

    @Test
    fun adresseOhneStandort() {
        val u = Fahrt3d.url("seagull", "#112233")
        assertTrue(u.startsWith("http://127.0.0.1:8180/local/launcher-fahrt.html?")); assertTrue(u.contains("modell=seagull") && u.contains("farbe=%23112233"))
        assertTrue("fremde Farbe wird ersetzt", Fahrt3d.url(null, "x&lat=1").endsWith("farbe=%23E8E8EC"))
    }

    @Test
    fun nachrichtAnDieSeite() {
        val f = Fahrt3d.farben(PanoptesStil.DUNKEL); val s = stand()
        val o = JSONObject(Fahrt3d.nachricht(Fahrt3d.FAHREN, s, f, 76, true, 1_500))
        assertEquals("abc", o.getJSONObject("route").getString("form")); assertEquals(49.9, o.getJSONObject("pos").getDouble("lat"), 1e-9)
        assertFalse(JSONObject(Fahrt3d.nachricht(Fahrt3d.FAHREN, s, f, 76, false, 1_500)).getJSONObject("route").has("form"))
        assertFalse("alte Position nie als aktuelle", JSONObject(Fahrt3d.nachricht(Fahrt3d.FAHREN, s, f, 76, true, 90_000)).has("pos"))
        val p = JSONObject(Fahrt3d.nachricht(Fahrt3d.PARKEN, s, f, 76, true, 1_500))
        assertFalse("beim Parken braucht die Seite keinen Standort", p.has("pos") || p.has("route"))
        val weg = JSONObject(Fahrt3d.nachricht(Fahrt3d.FAHREN, stand(voll.replace("aktiv", "angekommen")), f, 76, true, 1_500))
        assertTrue("am Ziel verschwindet die Linie", weg.isNull("route"))
        assertTrue(Fahrt3d.farben(PanoptesStil.HELL).getBoolean("hell"))
    }

    @Test
    fun linieWirdNachUnterbrechungNeuGeschickt() {
        val s = stand()
        assertEquals(7L, Fahrt3d.linieBeiSeite(s, 0L, 1_500))
        assertEquals("ohne Position kann die Seite sie nicht verorten", 0L, Fahrt3d.linieBeiSeite(s, 0L, 90_000))
        assertEquals("Route weg: Seite hat sie vergessen", 0L, Fahrt3d.linieBeiSeite(s.copy(route = null), 7L, 1_500))
        assertEquals(0L, Fahrt3d.linieBeiSeite(stand(voll.replace("aktiv", "angekommen")), 7L, 1_500))
        assertEquals(7L, Fahrt3d.linieBeiSeite(null, 7L, 1_500))
    }

    @Test
    fun seitenstandLesen() {
        val s = Fahrt3d.seitenstand("\"{\\\"strasse\\\":\\\"Amselweg\\\",\\\"karte\\\":\\\"ok\\\",\\\"auto\\\":\\\"bereit\\\"}\"")!!
        assertEquals("Amselweg", s.strasse); assertEquals("bereit", s.auto)
        assertNull(Fahrt3d.seitenstand("null")); assertNull(Fahrt3d.seitenstand(null)); assertNull(Fahrt3d.seitenstand("kaputt"))
    }

    @Test
    fun kartenhinweisImmerBeiKarte() {
        assertTrue(Fahrt3d.nennung("osm")!!.contains("OpenStreetMap")); assertTrue(Fahrt3d.nennung("community")!!.contains("OpenStreetMap"))
        assertNull(Fahrt3d.nennung("keine"))
    }

    // ---------- Skizze ohne 3D ----------

    @Test
    fun linieEntschluesseln() {
        // amtliches Beispiel der Polyline-Kodierung (38.5,-120.2 …), hier mit 6 Stellen gelesen
        val p = Fahrt3d.linie("_p~iF~ps|U_ulLnnqC_mqNvxq`@")
        assertEquals(6, p.size); assertEquals(3.85, p[0], 1e-9); assertEquals(-12.02, p[1], 1e-9); assertEquals(4.3252, p[4], 1e-9); assertEquals(-12.6453, p[5], 1e-9)
        assertEquals(0, Fahrt3d.linie(null).size); assertEquals("abgeschnitten statt Absturz", 0, Fahrt3d.linie("_p~iF").size); Fahrt3d.linie("\u0001~~~~~~~~~~~~~~~~")
        val u = Fahrt3d.umkreis(doubleArrayOf(0.0, 0.001, 0.5, 0.5, 0.0, 0.002), 0.0, 0.0, 1_000.0)
        assertEquals(6, u.size); assertEquals(111.3f, u[0], 0.1f); assertTrue("Lücke statt falscher Strich", u[2].isNaN())
    }

    // ---------- Vorlage, Verdrahtung ----------

    @Test
    fun vorlageUndStandard() {
        assertTrue(Fahrt3d.VORLAGE in Vorlagen.WAHL)
        val v = Vorlagen.lesen(Vorlagen.FAHRT3D, lies(l + "assets/" + Vorlagen.datei(Vorlagen.FAHRT3D)))
        assertNotNull(v)
        assertTrue(Fahrt3d.seiteGefuellt(v!!.seiten[0])); assertTrue("zweite Seite mit Kacheln", v.seiten.size >= 2 && v.seiten[1].size > 1)
        for (d in listOf("standard", "einfach", "cockpit", "fahrzeug", "buehne", "studio")) assertFalse(d, lies(l + "assets/vorlagen/$d.json").contains("fahrt3d"))
        assertTrue("Kern lässt die Kachel zu", lies("app/src/main/java/at/greenchili/surfmate/server/LauncherLayoutPruefung.java").contains("\"fahrt3d\""))
        assertFalse(Fahrt3d.seiteGefuellt(emptyList())); assertFalse("nie über andere Kacheln", Fahrt3d.seiteGefuellt(v.seiten[0] + v.seiten[1]))
    }

    @Test
    fun ansichtBleibtSicher() {
        val a = lies(kt + "FahrtAnsicht.kt")
        assertTrue("Rendererabsturz reißt den Launcher nicht mit", a.contains("onRenderProcessGone") && a.contains("RendererWache.aus(renderTot)"))
        assertTrue(a.contains("BuehnenKachel.speicherOk(a)"))
        assertFalse("keine Brücke von der Seite in den Launcher", a.contains("addJavascriptInterface"))
        // Klima nur über die vorhandene Leiste; keine weiteren Fahrzeugbefehle, kein Protokoll mit Standort
        for (verboten in listOf("client.fenster", "client.klima", "klimaSenden", "client.layout", "Log.", "ObjectAnimator", "marquee", "MARQUEE")) assertFalse(verboten, a.contains(verboten))
        assertTrue(a.contains("a.klimaLeiste("))
        val m = lies(kt + "MainActivity.kt")
        assertTrue(m.contains("fahrtAnsicht.ruhen(true)") && m.contains("fahrtAnsicht.ruhen(false)") && m.contains("fahrtAnsicht.weg()"))
        assertTrue("Schalter nur im Stand", Regex("fahrt3d_auto.*\\n\\s*if \\(darfBedienen\\(\\)\\)").containsMatchIn(lies(kt + "MainActivityEinstellungen.kt")))
    }

    @Test
    fun seiteZeichnetNurBelegtes() {
        val js = lies("app/src/main/assets/web/shared/launcher-fahrt.js")
        assertTrue("Bildrate begrenzt", js.contains("1000 / FPS[stufe]")); assertTrue(js.contains("document.hidden"))
        assertTrue("Rückfall", js.contains("melde('fehler')"))
        // Straßenname nachtragen, wenn die Karte erst nach dem Anhalten geladen ist
        assertTrue(js.contains("kachelNeu && letzteP"))
        val a = lies(kt + "FahrtAnsicht.kt")
        val streifen = Regex("STREIFEN = (0?\\.\\d+)")
        assertEquals("Texte und Bilder teilen gleich auf", 0.36, streifen.find(a)!!.groupValues[1].toDouble(), 1e-9)
        assertTrue(lies("app/src/main/assets/web/local/launcher-fahrt.html").contains("--s: 36%"))
    }

    @Test
    fun alleSprachen() {
        val ordner = listOf("values", "values-de", "values-es", "values-fr", "values-it", "values-nl", "values-pt", "values-tr", "values-pl", "values-hu")
        fun e(d: String) = Regex("""<string name="([^"]+)">(.*?)</string>""").findAll(lies(l + "res/$d/strings_fahrt3d.xml")).associate { it.groupValues[1] to it.groupValues[2] }
        val basis = e("values"); assertTrue(basis.size >= 30)
        for (d in ordner) {
            val s = e(d); assertEquals(d, basis.keys, s.keys)
            for ((k, v) in s) {
                assertTrue("$d $k", v.isNotBlank()); assertFalse("$d $k: nacktes Apostroph", Regex("(?<!\\\\)'").containsMatchIn(v))
                assertEquals("$d $k Platzhalter", Regex("%\\d\\$[sd]").findAll(basis.getValue(k)).count(), Regex("%\\d\\$[sd]").findAll(v).count())
            }
        }
    }
}
