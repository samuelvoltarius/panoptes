package at.greenchili.panoptes.launcher

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.bluetooth.BluetoothAdapter
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.location.LocationManager
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.SystemClock
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.Display
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.VideoView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

class MainActivity : AppCompatActivity() {
    internal val client = PanoptesClient()
    /** 0.1.43.3 (Rang 7): Assistent-Knopf, nur sichtbar mit eingeschalteten Sprachbefehlen (SprachKnopf.kt). */
    internal val sprachKnopf by lazy { SprachKnopf(this, client) }
    /** 0.1.43.3 (L3): Platz der Pille „Sprechen“ in der Statusleiste; ohne Statusleiste null (dann oben rechts). */
    private var sprachPlatz: FrameLayout? = null
    // 0.1.41 (Nachtest F1): nach dem Beenden keine Arbeit mehr annehmen, Rückrufe nur in einer lebenden Activity
    internal val io = SichererIo()
    internal val main: Handler = LebensHandler { !isFinishing && !isDestroyed }
    internal var stopped = false
    internal var cachedHistory = LauncherHistory(null, null)
    internal var lastHistoryFetch = 0L

    // A slow or half-available localhost endpoint must not queue another complete
    // refresh every five seconds. Otherwise the single IO worker can build an
    // unbounded backlog and paint minutes-old vehicle data after recovery.
    internal val refreshInFlight = AtomicBoolean(false)

    // Klima läuft getrennt: „an“ wartet im Kern einige Sekunden auf das Echo und darf die Anzeige nicht aufhalten.
    private val klimaIo = SichererIo()
    private val klimaLaeuft = AtomicBoolean(false)

    // Update-Karte (Stufe 4): Stand höchstens alle 5 min lesen, „Später“ gilt je Version.
    internal var updateStand: UpdateStand? = null
    /** 0.1.43.4 (Paket S): ohne Panoptes selbst gefundene Launcher-Version (öffentliches GitHub-Release). */
    @Volatile internal var eigenUpdate: EigenUpdate.Fund? = null
    @Volatile private var eigenUpdateLaedt = false
    /** Zuletzt gezeichnet: ohne Panoptes (Platzhalter) oder mit. */
    internal var ohneGezeigt = false
    internal var lastUpdateFetch = 0L
    private lateinit var updateHost: FrameLayout

    // ---------- Zustand ----------
    internal lateinit var ui: Ui
    private var dichteDpi = 0
    internal lateinit var layout: StartLayout
    internal var apps: List<InstallierteApp> = emptyList()
    internal var appsNachPaket: Map<String, InstallierteApp> = emptyMap()
    internal var summary: LauncherSummary? = null
    /** 0.1.44 (P3): letzter guter Kern-Stand (Kacheln bei Kern-Aus „zuletzt vor X min“) und Messpunkte ins Log. */
    internal val frische = Frische.Merker()
    internal val messUhr = Messpunkte.Uhr()
    internal var appearance: LauncherAppearance? = null
    internal var traffic = LauncherTraffic(0, 0)
    internal var online = false
    internal var bearbeiten = false
    internal var seite = 0
    /** 0.1.44 (P1): Zustand, dessen Startseite gerade gilt (Parken/Fahren/Laden, [LayoutZustand]). */
    internal var zustand = LayoutZustand.PARKEN
    internal val umschalter = LayoutZustand.Umschalter()
    /** 0.1.44 (P1): eine Steigungs-Kachel ist sichtbar → Zusammenfassung mit `?steigung=1` (Kern liest den Sensor). */
    @Volatile internal var steigungSichtbar = false
    /** 0.1.42 (L48): letzte Berührung (Sperre der Selbststeuerung, Stand-Uhr), Zustand der Selbststeuerung, Stand-Uhr. */
    private var letzteBedienung = System.currentTimeMillis()
    private val selbst = Selbststeuerung.Zustand()
    private var standUhr: View? = null
    internal var medien: Wiedergabe? = null
    /** 0.1.41 (E2E M1/G4): Android meldet Medienänderungen selbst, die Kachel zeichnet sofort neu. */
    private val medienBeobachter by lazy { MedienBeobachter(this, main) { medienNeu() } }
    // M1 (13.11.): Titel ohne Benachrichtigungszugriff über den Kern (KernMusik.kt); am BYD keine gesperrte Android-Seite
    internal val kernMusik by lazy { KernMusik { f -> if (KernVerbindung.verfuegbar()) client.musik(f) else null } }
    internal val byd by lazy { MusikAnzeige.BYD_PAKETE.any { p -> runCatching { packageManager.getPackageInfo(p, 0) }.isSuccess } }
    internal var stilSchluessel = ""

    // ---------- Ansichten ----------
    internal lateinit var root: FrameLayout
    internal lateinit var bild: ImageView
    internal lateinit var video: VideoView
    /** 0.1.40 (E2E M1): Schleier über dem eigenen Bild, damit Dock und Texte lesbar bleiben. */
    internal lateinit var schleier: View
    internal lateinit var seitenHost: Wischer
    internal lateinit var punkte: LinearLayout
    internal lateinit var hinweis: TextView
    internal var raster: FreiLayout? = null
    /** 0.1.44 (E2): freier Editor – Hilfslinien, Rückgängig/Wiederholen, Ziehen/Größe/Aussehen (FreiEditor.kt). */
    internal var linienAnsicht: HilfslinienAnsicht? = null
    internal val verlauf = Verlauf()
    internal val freiEditor by lazy {
        FreiEditor(this, ui, { layout }, { seite }, { raster }, { linienAnsicht }, { neu -> aendern(neu); main.post { zeichneSeite() } },
            { zeigeHinweis(it) }, { seitenHost.zieht = it })
    }
    internal var overlay: View? = null
    internal var webAuto: WebView? = null
    /** 0.1.43.30 Vorlage „Bühne“: ein WebView für die Drehbühne, überlebt das Neuzeichnen ([BuehnenKachel.Halter]). */
    private val buehnenHalter = BuehnenKachel.Halter()
    /** 0.1.43.52 Vorlage „Fahrt 3D“ (Fahrt3d.kt, FahrtAnsicht.kt): Fahr- und Parkansicht über den ganzen Bildschirm. */
    internal val fahrtAnsicht = FahrtAnsicht(this)
    internal val fuehrungsLeiste = FuehrungsLeiste(this)   // 0.1.43.64
    internal lateinit var spalteAnsicht: View
    internal var webAutoUrl: String? = null
    internal var bildGeladen = false
    /** 0.1.43.3 (L3): gerade gezeigte Motiv-/Szenen-Nummer (Stand-Szene oder Fahrt-Szene). */
    private var szeneJetzt: Int? = null
    internal var videoLaeuft = false
    internal val aktualisierer = mutableListOf<() -> Unit>()
    internal val statusAktualisierer = mutableListOf<() -> Unit>()

    internal val nf get() = NumberFormat.getNumberInstance().apply { maximumFractionDigits = 0 }
    internal val nf1 get() = NumberFormat.getNumberInstance().apply { maximumFractionDigits = 1 }

    // 0.1.38.8: Display oder Zündung aus → Launcher ruht, ohne Fokus kein Sekundentakt (Regeln in Ruhe)
    private var displayAn = true
    internal val bildAn get() = Ruhe.bildAn(displayAn, summary?.acc)
    internal var warBildAn = true
    internal var fokus = true
    private var taktStand = ""
    private val displayHoerer = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = Unit
        override fun onDisplayRemoved(displayId: Int) = Unit
        override fun onDisplayChanged(displayId: Int) {
            if (displayId != Display.DEFAULT_DISPLAY) return
            val an = Ruhe.displayAn(displayZustand())
            if (an != displayAn) { displayAn = an; zustandAnwenden() }
        }
    }

    private val poll = object : Runnable {
        override fun run() {
            refresh()
            if (Ruhe.abfrageLaeuft(stopped, displayAn)) main.postDelayed(this, Ruhe.abfrageMs(bildAn))
        }
    }

    /** Medien und Uhr laufen flüssiger als die Fahrzeugdaten, aber nur im Vordergrund und nur bei Änderung. */
    private val takt = object : Runnable {
        override fun run() {
            val m = medienLesen()
            medien = m
            MusikStart.gesehen(this@MainActivity, m?.paket, m?.spielt == true)   // 0.1.41 (LM)
            val stand = Ruhe.taktSchluessel(m?.paket, m?.titel, m?.kuenstler, m?.spielt, m?.positionMs, m?.dauerMs,
                m?.cover?.generationId, System.currentTimeMillis())
            if (stand != taktStand) {
                taktStand = stand
                aktualisierer.forEach { it() }
                statusAktualisierer.forEach { it() }
            }
            if (Ruhe.taktLaeuft(stopped, bildAn, fokus)) main.postDelayed(this, 1_000)
        }
    }

    // 0.1.38.14 (P4): Größe nach Bildschirm + Nutzerwahl, eine Stelle (LauncherGroesse)
    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(LauncherGroesse.anwenden(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Rundgang 08.12. (D-2): Abstürze zählen; nach 3 in 60 s statt des Startbildschirms die einfache Notansicht
        Notfall.anmelden(this)
        if (Notfall.istNotfall(this, System.currentTimeMillis())) {
            startActivity(Intent(this, NotfallActivity::class.java))
            notfallUmgeleitet = true
            finish(); return
        }
        main.postDelayed({ Notfall.vergessen(this) }, Notfall.SAUBER_MS)
        SzenenBilder.anmelden(this)   // 0.1.43.4: gerenderte Szenen laden ohne eigenen Kontext
        // 0.1.43.4 (Integration Rang 4 + Fahrzeugbild): Tippzonen nutzen die Ankerpunkte des gerenderten Modells
        FahrzeugTippen.ankerQuelle = { m -> FahrzeugBild.punkte(this, m)?.mapValues { FahrzeugTippen.Punkt(it.value.x, it.value.y, it.value.sichtbar) } }
        messUhr.start(System.currentTimeMillis())
        // 0.1.39 (L1-Nachbesserung): Karten-Split übersteht einen Neustart der Activity (Konfigwechsel)
        karteImSplit = savedInstanceState?.getString(ZUSTAND_KARTE_SPLIT)
        splitGewolltBeendet = savedInstanceState?.getBoolean(ZUSTAND_SPLIT_GEWOLLT) ?: false
        // E5 (13.11.): keine Layout-Frage mehr (Einfach.kt); erster Start = neu eingerichtet, Update zählt nicht
        val ersterStart = getSharedPreferences(PREFS, MODE_PRIVATE).let {
            Vorlagen.fragen(it.contains(KEY_LAYOUT), it.getBoolean(KEY_VORLAGE_GEFRAGT, false), launcherLief())
        }
        layout = ladeLayout()
        // Rundgang 08.12. (D-1): lässt sich das gespeicherte Layout nicht zeichnen, gilt das Standard-Layout (das alte
        // bleibt unter KEY_LAYOUT_KAPUTT zur Fehlersuche liegen) statt eines Absturzes in jeder Startschleife.
        try { baueAlles() } catch (t: Throwable) { layoutNotfall(t) }
        kernAbgleich()
        main.post { erstStart(ersterStart) }
        // 0.1.44 (P1): Haus-Taste startete den Launcher neu, während der Selbsttest darauf wartete
        if (intent?.hasCategory(Intent.CATEGORY_HOME) == true && Selbsttest.hausAngekommen(System.currentTimeMillis()))
            main.post { EinrichtungActivity.starten(this, Selbsttest.Schritt.ZURUECK) }
        displayAn = Ruhe.displayAn(displayZustand())
        runCatching { getSystemService(DisplayManager::class.java)?.registerDisplayListener(displayHoerer, main) }
        if (!isInMultiWindowMode) splitEndeGesehen()   // Split endete, während die Activity neu startete
        // 0.1.41 (LM): letzte Musik weiterspielen, nur wenn eingeschaltet (ab Werk aus), einmal je Start
        MusikStart.beimStart(this, main, { startbar(it) || rueckfallIntent(it) != null }) { starteVollbild(it) }
    }

    /** 0.1.44 (P1): Haus-Taste kam an; wartet der Selbsttest der Einrichtung darauf, geht es dort weiter. */
    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        if (intent?.hasCategory(Intent.CATEGORY_HOME) == true && Selbsttest.hausAngekommen(System.currentTimeMillis()))
            main.post { EinrichtungActivity.starten(this, Selbsttest.Schritt.ZURUECK) }
    }

    internal fun bedienhilfeErklaeren() {
        AlertDialog.Builder(this).setTitle(R.string.hilfe_einstellung).setMessage(R.string.hilfe_erklaerung)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                // 0.1.44 (V1 E1): fehlt die Android-Seite, sagt der Knopf es, statt still nichts zu tun
                if (!PanoptesBedienhilfe.einstellungOeffnen(this)) zeigeHinweis(getString(R.string.einstellung_fehlt))
            }
            .setNegativeButton(android.R.string.cancel, null).show()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(ZUSTAND_KARTE_SPLIT, karteImSplit)
        outState.putBoolean(ZUSTAND_SPLIT_GEWOLLT, splitGewolltBeendet)
    }

    override fun onStart() {
        super.onStart()
        messUhr.haus(System.currentTimeMillis())
        Messpunkte.beiSichtbar(window.decorView) { Messpunkte.log(messUhr.sichtbar(System.currentTimeMillis())) }
        stopped = false
        geraeteWidgets.start()                  // 0.1.41 (LO)
        schnellleiste.launcherVorn(true)        // 0.1.41 (LO): nie über dem Launcher selbst
        leiste?.aus()   // 0.1.39: Launcher wieder vorn → keine Leiste über ihm
        zustandAnwenden()
        ladeApps()
    }

    override fun onResume() {
        super.onResume()
        // 0.1.41 (E2E G4): Zugriff bei jeder Rückkehr neu prüfen (z. B. von der Android-Seite „Benachrichtigungszugriff“)
        medienBeobachter.start()
        medienNeu()
        // 0.1.43.3 (Rang 7): Schalter in Panoptes evtl. geändert; 0.1.43.4 (Paket S): ohne Panoptes nicht fragen
        if (!KernVerbindung.ohnePanoptes()) sprachKnopf.aktualisieren()
        KernVerbindung.anstossen(System.currentTimeMillis())   // Paket S: höchstens alle 15 s
    }

    /** M1: eigene Mediensitzung (mit Zugriff), sonst der letzte Stand vom Kern; stößt die Kern-Abfrage an. */
    internal fun medienLesen(): Wiedergabe? {
        val letztes = MusikStart.letztes(this)
        if (MedienQuelle.zugriffErlaubt(this)) return MedienQuelle.aktuell(this, letztes)
        val jetzt = System.currentTimeMillis()
        kernMusik.anstossen(jetzt, letztes) { main.post { if (!stopped) medienNeu() } }
        return kernMusik.wiedergabe(jetzt)
    }

    /** Mediensitzung neu lesen und Musik-Kachel + Statusleiste zeichnen (Meldung von Android oder Rückkehr). */
    private fun medienNeu() {
        val m = medienLesen()
        medien = m
        MusikStart.gesehen(this, m?.paket, m?.spielt == true)
        aktualisierer.forEach { it() }
        statusAktualisierer.forEach { it() }
    }

    override fun onStop() {
        gps.stop()   // 0.1.43.4 (Paket S): GPS nur, solange der Launcher vorn ist
        medienBeobachter.stop()
        stopped = true
        geraeteWidgets.stop()
        schnellleiste.launcherVorn(false)
        zustandAnwenden()
        super.onStop()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus != fokus) { fokus = hasFocus; zustandAnwenden() }
    }

    private fun displayZustand(): Int? =
        runCatching { getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY)?.state }.getOrNull()

    /** Abfrage, Sekundentakt, 3D und Video passend zu Sichtbarkeit, Display und Fokus starten oder anhalten. */
    internal fun zustandAnwenden() {
        main.removeCallbacks(poll)
        main.removeCallbacks(takt)
        warBildAn = bildAn
        Ruhe.bildAus = !bildAn
        if (Ruhe.abfrageLaeuft(stopped, displayAn)) main.post(poll)
        if (!stopped && bildAn) {
            webAuto?.onResume()
            buehnenHalter.pausieren(false)
            fahrtAnsicht.ruhen(false)
            fuehrungsLeiste.ruhen(false)
        } else {
            videoStopp()
            // 3D nur, wenn sichtbar: WebView anhalten (Renderer pausiert zusätzlich bei verdeckter Seite)
            webAuto?.onPause()
            buehnenHalter.pausieren(true)
            fahrtAnsicht.ruhen(true)
            fuehrungsLeiste.ruhen(true)
        }
        if (Ruhe.taktLaeuft(stopped, bildAn, fokus)) { taktStand = ""; main.post(takt) }
    }

    override fun onMultiWindowModeChanged(isInMultiWindowMode: Boolean, newConfig: Configuration) {
        super.onMultiWindowModeChanged(isInMultiWindowMode, newConfig)
        if (!isInMultiWindowMode) splitEndeGesehen()
        baueAlles()
    }

    /** Karten-Split ist zu Ende: gewollt („Start“) still, sonst loggen (grund=system/system_r) und bei R auf den Rückfall. */
    private fun splitEndeGesehen() {
        val p = karteImSplit
        if (p != null) {
            karteImSplit = null
            if (splitGewolltBeendet) { splitGewolltBeendet = false }
            else {
                // vom System beendet (z. B. Rückwärtsgang/Rückfahrkamera): loggen; bei R sicher auf den Rückfall
                val grund = KartenStatus.abbruchGrund(null, summary?.gear)
                splitAbbruchLoggen(p, grund)
                if (grund == "system_r") karteVollbildMitLeiste(p, nachR = true)
            }
        }
    }

    internal fun splitAbbruchLoggen(p: String, grund: String) =
        android.util.Log.w("PanoptesLauncher", "SPLIT_ABBRUCH paket=$p grund=$grund gang=${summary?.gear}")

    /** D-2: onCreate hat in die Notansicht umgeleitet; nichts ist aufgebaut. */
    private var notfallUmgeleitet = false

    override fun onDestroy() {
        if (!notfallUmgeleitet) {
            leiste?.aus()
            schnellleiste.aus()
            runCatching { getSystemService(DisplayManager::class.java)?.unregisterDisplayListener(displayHoerer) }
            io.shutdownNow()
            sprachKnopf.ende()
            klimaIo.shutdownNow()
            layoutIo.shutdown()
            webAuto?.destroy()
            buehnenHalter.weg()
            fahrtAnsicht.weg()
        }
        super.onDestroy()
    }

    /** 0.1.43.52: Braucht das Auto Speicher (CarPlay, Kamera), gibt der verdeckte Launcher die 3D-Seite „Fahrt 3D“ frei. */
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (stopped && level >= android.content.ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) fahrtAnsicht.weg()
    }

    /** Hell/Dunkel des Systems (Modus „auto“ wie theme.js) ohne Neustart der Ansicht übernehmen. */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // 0.1.41 G5: Dichtewechsel zur Laufzeit (im Auto nicht vorgesehen) → Activity sauber neu, statt halb alter Ansichten
        if (dichteDpi > 0 && newConfig.densityDpi != dichteDpi) { recreate(); return }
        if (overlay == null) baueAlles()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        when {
            frageEbene != null -> frageZu()   // U-8: offene Rückfrage zuerst
            overlay != null -> schliesseOverlay()
            bearbeiten -> { bearbeiten = false; baueAlles(); kernSpeichern() }
            else -> @Suppress("DEPRECATION") super.onBackPressed()
        }
    }

    // ==================== Aufbau ====================

    /** 0.1.40 (L2): eigenes Design + Akzent; „Wie Panoptes“ (ab Werk) = bisheriges Verhalten. Cockpit bleibt dunkel. */
    internal fun stilPalette(cockpit: Boolean, modus: String?): Palette =
        if (cockpit) PanoptesStil.DUNKEL else PanoptesStil.gestaltet(designJetzt(), modus, systemHell(), layout.akzent)

    /** 0.1.41 (LA): Design, das gerade gilt; mit „Tag/Nacht automatisch“ nachts „Nacht“ ([TagNacht]). */
    private fun designJetzt(): String {
        val an = TagNacht.an(this)
        if (!an) return layout.design
        val c = java.util.Calendar.getInstance()
        val nacht = TagNacht.istNacht(summary?.istNacht, c.get(java.util.Calendar.MONTH) + 1,
            c.get(java.util.Calendar.HOUR_OF_DAY), c.get(java.util.Calendar.MINUTE))
        return TagNacht.design(layout.design, an, nacht)
    }

    private fun systemHell() = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) != Configuration.UI_MODE_NIGHT_YES

    internal fun baueAlles() {
        val cockpit = layout.hintergrund == "cockpit"
        val pal = stilPalette(cockpit, appearance?.modus)
        ui = Ui(this, pal, cockpit, GrosseBedienung.faktor(this))   // 0.1.44 (P1): „Große Bedienung“
        dichteDpi = resources.configuration.densityDpi
        stilSchluessel = "${pal.hell}:$cockpit:${pal.aqua}:${pal.background}"
        aktualisierer.clear(); statusAktualisierer.clear()
        // 0.1.41 (Nachtest N2): der Takt vergleicht minutengenau; nach dem Neuaufbau beim nächsten Schlag sicher aktualisieren
        taktStand = ""
        overlay = null
        frageEbene = null   // U-8: hing an der alten Wurzel
        window.statusBarColor = if (cockpit) PanoptesStil.COCKPIT_SEITE[0] else pal.seiteVon
        window.navigationBarColor = window.statusBarColor
        if (pal.hell && !cockpit) window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
        else window.decorView.systemUiVisibility = 0

        standUhr = null
        sprachPlatz = null
        // 0.1.42 (L48): eigene Motive (per Code gezeichnet) auf dem Seitenverlauf des Designs
        // 0.1.43.3 (L3): auf einer Szene in Gang D die Fahrt-Szene (SzenenWechsel), Wechsel weich in hintergrundAnwenden()
        szeneJetzt = SzenenWechsel.nummer(Motive.nummer(layout.hintergrund), summary?.gear)
        root = FrameLayout(this).apply { background = szeneJetzt?.let { MotivHintergrund(it, pal) } ?: SeitenHintergrund(pal, cockpit) }
        bild = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP; visibility = View.GONE }
        root.addView(bild, FrameLayout.LayoutParams(-1, -1))
        schleier = View(this).apply { visibility = View.GONE }
        root.addView(schleier, FrameLayout.LayoutParams(-1, -1))
        video = VideoView(this).apply { visibility = View.GONE }
        root.addView(video, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))
        bildGeladen = false; videoLaeuft = false

        val spalte = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(ui.dp(20), ui.dp(6), ui.dp(20), 0) }
        root.addView(spalte, FrameLayout.LayoutParams(-1, -1))
        spalteAnsicht = spalte
        if (bearbeiten) spalte.addView(bearbeitenLeiste(), ui.lp(-1, ui.dp(72)))
        else if (layout.zeigeStatus) spalte.addView(statusLeiste(), ui.lp(-1, ui.dp(52)))

        updateHost = FrameLayout(this)
        spalte.addView(updateHost, ui.lp(-1, -2, oben = 4))
        zeichneUpdateKarte()
        val fuehrungHost = FrameLayout(this)   // 0.1.43.64: nächstes Abbiegen, solange Panoptes führt
        spalte.addView(fuehrungHost, ui.lp(-1, -2))
        seitenHost = Wischer()
        spalte.addView(seitenHost, ui.lp(-1, 0, 1f, oben = 6))
        punkte = LinearLayout(this).apply { gravity = Gravity.CENTER }
        spalte.addView(punkte, ui.lp(-1, ui.dp(18)))
        if (reiterZeileSichtbar()) spalte.addView(reiterZeile().also { if (szene()) FahrzeugKacheln.pillenLeiste(it, ui) }, ui.lp(-1, ui.bd(80), oben = 4))
        if (!Raster.hatWidget(layout, Kachel.DOCKLEISTE)) spalte.addView(dock(), ui.lp(-1, ui.bd(DockPlatz.HOEHE), oben = 8).apply { bottomMargin = ui.dp(Mass.S) })   // L3: Dock schwebt

        hinweis = ui.text("", 15f, 600, ui.p.onSurface).apply {
            visibility = View.GONE; gravity = Gravity.CENTER
            setPadding(ui.dp(20), ui.dp(12), ui.dp(20), ui.dp(12))
            background = GradientDrawable().apply { cornerRadius = ui.radius(Mass.RADIUS_MITTEL); setColor(ui.p.surface); setStroke(ui.dp(1), ui.p.aqua) }
        }
        root.addView(hinweis, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = ui.dp(110) })
        if (!bearbeiten && !isInMultiWindowMode) sprachKnopf.einhaengen(root, ui, sprachPlatz)   // 0.1.43.3 (Rang 7; L3: in der Statusleiste)
        // 0.1.39 (L1): neben der Karte (geteilter Bildschirm) statt der Startseite die schmale Statusspalte
        if (isInMultiWindowMode) {
            spalte.visibility = View.GONE
            root.addView(splitAnsicht(), root.indexOfChild(hinweis), FrameLayout.LayoutParams(-1, -1))
        }
        setContentView(root)
        seite = seite.coerceIn(0, layout.seiten.size - 1)
        zeichneSeite()
        steigungSichtbarSetzen()
        hintergrundAnwenden()
        fuehrungsLeiste.einhaengen(fuehrungHost)
        rueckBalkenZeigen()   // D-3: „Rückgängig“ übersteht Neuaufbau und Neustart der Activity
    }

    internal fun zeigeHinweis(text: String) {
        hinweis.text = text; hinweis.visibility = View.VISIBLE
        hinweis.bringToFront()   // auch über Klima-/Info-Feld sichtbar (Befund Emulator 04.11.)
        main.removeCallbacks(hinweisWeg); main.postDelayed(hinweisWeg, 4_000)
    }
    private val hinweisWeg = Runnable { if (::hinweis.isInitialized) hinweis.visibility = View.GONE }

    // ---------- Statusleiste ----------

    private fun statusLeiste(): View {
        val z = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        val glocke = statusIcon(R.drawable.ic_pn_bell)
        val wlan = statusIcon(R.drawable.ic_pn_wifi)
        val bt = statusIcon(R.drawable.ic_pn_bt)
        val ort = statusIcon(R.drawable.ic_pn_pin)
        val punkt = View(this).apply { background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(ui.p.lime) }; visibility = View.GONE }
        val glockeBox = FrameLayout(this).apply {
            addView(glocke); addView(punkt, FrameLayout.LayoutParams(ui.dp(9), ui.dp(9), Gravity.TOP or Gravity.END))
            setOnClickListener { if (!MedienQuelle.zugriffErlaubt(this@MainActivity)) zugriffErklaeren() }
        }
        // 0.1.43.3 (L3): links Logo, Uhr und Musik; rechts „Sprechen“ (falls an) und die Zustände Ort, Bluetooth, WLAN, Glocke
        z.addView(ImageView(this).apply {
            setImageDrawable(ContextCompat.getDrawable(this@MainActivity, R.drawable.logo_square))
            clipToOutline = true; outlineProvider = android.view.ViewOutlineProvider.BACKGROUND
            background = GradientDrawable().apply { cornerRadius = ui.radius(Mass.RADIUS_KLEIN); setColor(Color.TRANSPARENT) }
            contentDescription = getString(R.string.app_name)
        }, ui.lp(ui.dp(36), ui.dp(36), rechts = Mass.M))
        val uhr = ui.zahl("", 24f)
        z.addView(uhr, ui.lp(rechts = Mass.L))
        // 0.1.41 (G5): Musik steht in einer dehnbaren Box. Ein langer Titel wird gekürzt, statt Uhr und Logo
        // aus der Zeile zu drücken (vorher blieb nach der Musik-Umstellung nur ♫ statt der Uhr).
        val musikBox = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL or Gravity.START }
        val musikIcon = ui.icon(R.drawable.ic_pn_music, ui.p.onSurfaceVariant, 22)
        val musik = ui.text("", 16f, 600, ui.p.onSurfaceVariant).apply { maxLines = 1; maxWidth = ui.dp(380); ellipsize = android.text.TextUtils.TruncateAt.END }
        musikBox.addView(musikIcon, ui.lp(ui.dp(22), ui.dp(22), rechts = 8)); musikBox.addView(musik, ui.lp())
        z.addView(musikBox, ui.lp(0, -2, 1f, rechts = 22))
        // 0.1.44 (P3): Kern weg → die Kacheln zeigen alte Werte, hier steht wie alt (nie als frisch)
        val alt = ui.text("", 16f, 700, ui.p.warning).apply { maxLines = 1; visibility = View.GONE }
        z.addView(alt, ui.lp(rechts = 16))
        aktualisierer += {
            alt.text = frische.hinweis(this@MainActivity, online, System.currentTimeMillis())
            alt.visibility = if (alt.text.isEmpty()) View.GONE else View.VISIBLE
        }
        // 0.1.43.3 (L3, H2): Platz für die Pille „Sprechen“ (SprachKnopf), statt eines Knopfs über der Musik-Karte
        sprachPlatz = FrameLayout(this).also { z.addView(it, ui.lp(rechts = 14)) }
        listOf(ort, bt, wlan, glockeBox).forEachIndexed { i, v -> z.addView(v, ui.lp(ui.tipp(44), ui.tipp(44), rechts = if (i < 3) 14 else 0)) }
        // 0.1.41 (Nachtest N2): sofort einmal füllen. Vorher blieb die neu gebaute Leiste leer (keine Uhr, nur ♫),
        // bis sich Minute oder Musik änderten – bei pausierter Musik bis zu 60 s.
        val fuellen: () -> Unit = {
            val an = ui.p.onSurface; val aus = Color.argb(110, Color.red(ui.p.outline), Color.green(ui.p.outline), Color.blue(ui.p.outline))
            val n = MedienDienst.hatBenachrichtigungen()
            glocke.setColorFilter(if (n == null) aus else an); punkt.visibility = if (n == true) View.VISIBLE else View.GONE
            wlan.setColorFilter(if (wlanAn()) an else aus)
            bt.setColorFilter(when (btAn()) { true -> an; else -> aus })
            ort.setColorFilter(if (ortAn()) an else aus)
            val m = medien
            val zeigen = m != null && (m.titel != null)
            musikIcon.visibility = if (zeigen) View.VISIBLE else View.GONE
            musik.text = if (zeigen) listOfNotNull(appName(m!!.paket), m.titel).joinToString(" · ") else ""
            uhr.text = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())
        }
        statusAktualisierer += fuellen
        fuellen()
        return z
    }

    private fun statusIcon(res: Int) = ui.icon(res, ui.p.onSurface, 26).apply {
        layoutParams = LinearLayout.LayoutParams(ui.tipp(44), ui.tipp(44)); setPadding(ui.dp(9), ui.dp(9), ui.dp(9), ui.dp(9))
    }

    internal fun wlanAn(): Boolean = try {
        val cm = getSystemService(ConnectivityManager::class.java)
        cm.getNetworkCapabilities(cm.activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
    } catch (_: Throwable) { false }

    @SuppressLint("MissingPermission")
    internal fun btAn(): Boolean? = try { BluetoothAdapter.getDefaultAdapter()?.isEnabled } catch (_: Throwable) { null }

    private fun ortAn(): Boolean = try { getSystemService(LocationManager::class.java).isLocationEnabled } catch (_: Throwable) { false }

    // ---------- Bearbeiten-Leiste ----------

    private fun bearbeitenLeiste(): View {
        val z = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        z.addView(ui.titel(getString(R.string.bearbeiten_titel)), ui.lp(rechts = 16))
        // 0.1.44 (P1): Reiter Parken / Fahren / Laden – je Zustand eine eigene Startseite
        LayoutZustand.ALLE.forEach { zz ->
            z.addView(ui.pill(zustandName(zz), zz == zustand).apply {
                minimumHeight = ui.tipp(48); setOnClickListener { bearbeiteZustand(zz) }
                setOnLongClickListener { if (zz != LayoutZustand.PARKEN) zustandLoeschenFragen(zz); true }
            }, ui.lp(-2, -2, rechts = 6))
        }
        val knoepfe = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        fun k(res: Int, t: Int, f: () -> Unit) = knoepfe.addView(ui.act(res, getString(t)) { f() }.apply { orientation = LinearLayout.HORIZONTAL; (getChildAt(1) as? TextView)?.setPadding(ui.dp(8), 0, 0, 0) }, ui.lp(h = ui.dp(60), rechts = 10))
        k(R.drawable.ic_pn_plus, R.string.kachel_hinzu) { kachelHinzufuegen() }
        k(R.drawable.ic_pn_apps, R.string.app_hinzu) { schublade(Ziel.STARTSEITE) }
        k(R.drawable.ic_pn_plus, R.string.seite_neu) { aendern(Raster.seiteHinzufuegen(layout)); seite = layout.seiten.size - 1; zeichneSeite() }
        k(R.drawable.ic_pn_close, R.string.seite_weg) { seiteEntfernenFragen() }
        k(R.drawable.ic_pn_edit, R.string.hintergrund) { hintergrundWaehlen() }
        // 0.1.44 (E2): Rückgängig/Wiederholen, Einrasten, Beschriftung, Notausgang „auf Vorlage zurücksetzen“
        k(R.drawable.ic_pn_prev, R.string.rueckgaengig) { verlauf.zurueck(layout)?.let { aendern(it, merken = false); baueAlles() } ?: zeigeHinweis(getString(R.string.nichts_rueckgaengig)) }
        k(R.drawable.ic_pn_next, R.string.wiederholen) { verlauf.vor(layout)?.let { aendern(it, merken = false); baueAlles() } }
        k(R.drawable.ic_pn_resize, if (freiEditor.einrasten) R.string.einrasten_an else R.string.einrasten_aus) { freiEditor.einrasten = !freiEditor.einrasten; baueAlles() }
        k(R.drawable.ic_pn_edit, R.string.text_hinzu) {
            nameFragen(getString(R.string.text_hinzu), "") { n ->
                val neu = Frei.hinzufuegen(layout, seite, ElementTyp.TEXT, 12, 3, text = n)
                if (neu === layout) zeigeHinweis(getString(R.string.kein_platz)); aendern(neu); zeichneSeite()
            }
        }
        k(R.drawable.ic_pn_home, R.string.vorlage_zuruecksetzen) { vorlageWaehlen() }
        // Fixrunde 0.1.43b (G3): Scrollposition bleibt nach jeder Aktion (Platzregeln.kt), Abstand und weicher Rand vor „Fertig“
        z.addView(HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false; isHorizontalFadingEdgeEnabled = true; setFadingEdgeLength(ui.dp(36)); addView(knoepfe)
            Leistenlage.einhaengen(this)
        }, ui.lp(0, -2, 1f, rechts = 14))
        z.addView(ui.act(null, getString(R.string.fertig), primary = true) { bearbeiten = false; Leistenlage.zuruecksetzen(); verlauf.leeren(); baueAlles(); kernSpeichern() }, ui.lp(ui.dp(130), ui.dp(60)))
        return z
    }

    // ---------- Reiterzeile ----------

    /** 0.1.44 (D1): Hintergrund ist eine der eigenen Szenen (Motive 11–14)? */
    internal fun szene() = Szenen.ist(Motive.nummer(layout.hintergrund))

    private fun reiterZeileSichtbar() = layout.zeigeReiter && !bearbeiten && !Raster.hatWidget(layout, Kachel.REITERLEISTE)

    internal fun reiterZeile(): View {
        val z = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        // 0.1.43.3 (L3): Reiter als Pillen – Symbol links, Text rechts; aktiv in Akzent getönt mit Akzentrand, rund
        fun reiter(res: Int, t: Int, aktiv: Boolean, f: () -> Unit) = LinearLayout(this).apply {
            gravity = Gravity.CENTER; setPadding(ui.dp(Mass.M + 2), 0, ui.dp(Mass.M + 4), 0)
            addView(ui.icon(res, if (aktiv) ui.p.aqua else ui.p.onSurface, 24), ui.lp(ui.dp(24), ui.dp(24), rechts = 10))
            addView(ui.text(getString(t), 17f, if (aktiv) 700 else 600, if (aktiv) ui.p.aqua else ui.p.onSurface).apply { gravity = Gravity.CENTER; maxLines = 1 })
            if (aktiv) background = GradientDrawable().apply { cornerRadius = ui.radius(Mass.RADIUS_RUND); setColor(Farbe.alpha(ui.p.aqua, 36)); setStroke(ui.dp(1), Farbe.alpha(ui.p.aqua, 170)) }
            minimumHeight = ui.bd(Mass.TIPPFLAECHE - 8)
            isClickable = true; foreground = ui.welle(); setOnClickListener { f() }
        }
        z.addView(reiter(R.drawable.ic_pn_car, R.string.reiter_status, true) { seite = 0; zeichneSeite() }, ui.lp(-2, ui.bd(Mass.TIPPFLAECHE - 8), rechts = 4))
        z.addView(reiter(R.drawable.ic_pn_map, R.string.reiter_karte, false) { karteOeffnen() }, ui.lp(-2, ui.bd(Mass.TIPPFLAECHE - 8), rechts = 4))
        z.addView(reiter(R.drawable.ic_pn_fan, R.string.reiter_steuerung, false) { klimaFeld() }, ui.lp(-2, ui.bd(Mass.TIPPFLAECHE - 8), rechts = 4))
        z.addView(reiter(R.drawable.ic_pn_apps, R.string.reiter_apps, false) { schublade(null) }, ui.lp(-2, ui.bd(Mass.TIPPFLAECHE - 8), rechts = 4))
        z.addView(reiter(R.drawable.ic_pn_settings, R.string.reiter_einstellungen, false) { einstellungen() }, ui.lp(-2, ui.bd(Mass.TIPPFLAECHE - 8), rechts = 6))
        // 0.1.37 „Tacho wieder normal“: groß und rot, nur wenn am Fahrerdisplay gerade etwas läuft; ohne Rückfrage.
        val tachoNormal = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            addView(ui.icon(R.drawable.ic_pn_status, ui.p.danger, 28))
            addView(ui.text(getString(R.string.tacho_normal), 14f, 700, ui.p.danger).apply { setPadding(0, ui.dp(4), 0, 0); gravity = Gravity.CENTER; maxLines = 2 })
            background = GradientDrawable().apply { cornerRadius = ui.radius(Mass.RADIUS_MITTEL); setStroke(ui.dp(2), ui.p.danger) }
            contentDescription = getString(R.string.tacho_normal)
            isClickable = true; foreground = ui.welle(); setOnClickListener { tachoNormal() }
            visibility = if (summary?.tachoAktiv == true) View.VISIBLE else View.GONE
        }
        z.addView(tachoNormal, ui.lp(ui.dp(150), -1))
        aktualisierer += { tachoNormal.visibility = if (summary?.tachoAktiv == true) View.VISIBLE else View.GONE }
        z.addView(View(this), ui.lp(0, 1, 1f))
        layout.schnell.forEach { p ->
            z.addView(appKnopf(p, mitName = true, gross = 44) { lange -> if (lange) leistenMenue(p, schnell = true) else starteApp(p) }, ui.lp(ui.dp(96), -1, rechts = 4))
        }
        // U-8 (Rundgang 08.12.): „Hinzufügen“ steht schon im Dock; hier das Plus mit „App dazu“ (Ansage „App für die Leiste wählen“)
        z.addView(ui.act(R.drawable.ic_pn_plus, getString(R.string.leiste_app)) { if (darfBedienen()) schublade(Ziel.SCHNELL) }.apply { contentDescription = getString(R.string.waehle_schnell); (getChildAt(1) as? TextView)?.maxLines = 2 },
            ui.lp(ui.bd(112), ui.bd(80)))   // 0.1.43.63: feste Breite, vorher stand nur „App“ bzw. „Ajou“ da
        return z
    }

    // ---------- Dock ----------

    internal fun dock(): View {
        val z = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL; setPadding(ui.dp(12), 0, ui.dp(12), 0)
            // 0.1.43.3 (L3): schwebende Glas-Leiste, rundum Radius groß, mit weichem Schatten (Cockpit: eigene dichte Optik)
            background = if (ui.cockpit) GradientDrawable().apply {
                cornerRadius = ui.radius(Mass.RADIUS_GROSS)
                setColor(PanoptesStil.COCKPIT_KARTE_BIS); setStroke(ui.dp(1), PanoptesStil.COCKPIT_RAND)
            } else ui.glas(Mass.RADIUS_GROSS)
            elevation = ui.dpf(Glas.schatten(ui.p.hell).toFloat())
        }
        // U-8 (Rundgang 08.12.): „Apps“/„Einstellungen“ nicht doppelt (Reiterzeile darüber hat sie schon)
        val mitAppsEinstellungen = DockPlatz.appsEinstellungenImDock(reiterZeileSichtbar())
        // Fest als erstes Icon, nicht entfernbar: Rückweg zum BYD-Startbildschirm.
        z.addView(dockIcon(R.drawable.ic_pn_home, getString(R.string.byd_home), hervor = true, kurz = getString(R.string.dock_byd)) { zumBydStart() }, ui.lp(ui.bd(84), -1, rechts = 6))
        // 0.1.44 (P1): „Letzte App“ (Tasten.kt). „Zurück“ gehört in die Leiste über den Apps; über dem Launcher selbst gibt es nichts zurückzugehen.
        z.addView(dockIcon(R.drawable.ic_pn_wechsel, getString(R.string.taste_letzte)) { Tasten.druecken(this, Tasten.LETZTE, client) }, ui.lp(ui.bd(76), -1, rechts = 6))
        val favs = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        // Android Auto / CarPlay nur, wenn das BYD-Paket hier installiert und startbar ist (andere Autos: unsichtbar)
        layout.dock.filter { it !in Raster.PROJEKTION || startbar(it) }.forEach { p ->
            favs.addView(appKnopf(p, mitName = true, gross = Math.round(40 * ui.bedien), dock = true) { lange -> if (lange) leistenMenue(p, schnell = false) else starteApp(p) }, ui.lp(ui.bd(76), -1, rechts = 4))
        }
        favs.addView(dockIcon(R.drawable.ic_pn_plus, getString(R.string.hinzufuegen)) { if (darfBedienen()) schublade(Ziel.DOCK) }, ui.lp(ui.bd(76), -1))
        z.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(favs) }, ui.lp(0, -1, 1f))
        // Fixrunde 0.1.43b (G4): feste Breite (Platzregeln.kt DockPlatz), bei zu schmalem Dock die kompakte Form
        // 0.1.43.3 (Rang 3): feste Leiste Klima/Sitz/Luft. Sitz und Umluft nur, wenn Platz ist und der Kern den Wert liefert;
        // ihre Breite kommt erst dazu, wenn sie sichtbar sind (DockPlatz.komfortBreite), damit nie eine Lücke bleibt.
        if (layout.zeigeKlima && !KernVerbindung.ohnePanoptes()) {   // 0.1.43.4 (Paket S): ohne Panoptes keine leere Klima-Leiste
            val breiteDp = Math.round(resources.displayMetrics.widthPixels / resources.displayMetrics.density)
            val kompakt = DockPlatz.kompakt(breiteDp, ui.bedien, !mitAppsEinstellungen)
            val mitKomfort = DockPlatz.komfortPasst(breiteDp, ui.bedien, !mitAppsEinstellungen)
            z.addView(klimaBedienung(kompakt, mitKomfort), ui.lp(ui.dp(DockPlatz.klimaBreite(ui.bedien, kompakt)), ui.bd(DockPlatz.KLIMA_HOEHE), rechts = 10))
        }
        if (mitAppsEinstellungen) {
            z.addView(dockIcon(R.drawable.ic_pn_apps, getString(R.string.reiter_apps)) { schublade(null) }, ui.lp(ui.bd(76), -1, rechts = 4))
            z.addView(dockIcon(R.drawable.ic_pn_settings, getString(R.string.reiter_einstellungen)) { einstellungen() }, ui.lp(ui.bd(76), -1))
        }
        return z
    }

    /**
     * Klima im Dock (Stufe 4): Temperatur −/+, Gebläse −/+, an/aus über den eng begrenzten Kern-Weg `klima`.
     * Der Kern prüft, dass die Anfrage von dieser APK kommt, und führt nur über die Panoptes-Klimabefehle mit allen
     * Sperren aus. Tipp auf die Werte öffnet das große Klima-Feld im Launcher (0.1.38.5), nicht Panoptes.
     */
    private fun klimaBedienung(kompakt: Boolean = false, mitKomfort: Boolean = false): View {
        val z = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL; setPadding(ui.dp(6), 0, ui.dp(6), 0)
            // 0.1.43.3 (L3): Klima-Leiste als runde Fläche, Knöpfe als Kreise
            background = GradientDrawable().apply { cornerRadius = ui.radius(Mass.RADIUS_RUND); setColor(Farbe.alpha(ui.p.onSurface, if (ui.p.hell) 12 else 14)) }
            contentDescription = getString(R.string.klima_hinweis)
        }
        val tempKnoepfe = mutableListOf<View>()
        fun knopf(res: Int, beschreibung: Int, aktion: () -> String) = FrameLayout(this).apply {
            background = android.graphics.drawable.InsetDrawable(GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Farbe.alpha(ui.p.onSurface, if (ui.p.hell) 18 else 22)) }, ui.dp(8))
            addView(ui.icon(res, ui.p.onSurface, 24), FrameLayout.LayoutParams(ui.dp(24), ui.dp(24), Gravity.CENTER))
            contentDescription = getString(beschreibung); isClickable = true; foreground = ui.welle()
            setOnClickListener { klimaSenden(aktion()) }
        }
        fun wert(icon: Int, text: TextView) = LinearLayout(this).apply {
            gravity = Gravity.CENTER; setPadding(ui.dp(4), 0, ui.dp(4), 0)
            addView(ui.icon(icon, ui.p.aqua, 22))
            addView(text, ui.lp().apply { marginStart = ui.dp(4) })
            isClickable = true; foreground = ui.welle(); setOnClickListener { klimaFeld() }
        }
        val soll = ui.zahl("—", 21f).apply { minWidth = ui.dp(64); gravity = Gravity.CENTER; maxLines = 1 }
        val stufe = ui.zahl("—", 21f).apply { minWidth = ui.dp(20); gravity = Gravity.CENTER }
        val power = ui.icon(R.drawable.ic_pn_power, ui.p.onSurfaceVariant, 26)
        val powerGrund = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Farbe.alpha(ui.p.onSurface, 22)) }
        z.addView(knopf(R.drawable.ic_pn_minus, R.string.klima_temp_runter) { "temp_runter" }.also { tempKnoepfe += it }, ui.lp(ui.bd(DOCK_KNOPF), -1))
        z.addView(wert(R.drawable.ic_pn_thermo, soll), ui.lp(h = -1))
        z.addView(knopf(R.drawable.ic_pn_plus, R.string.klima_temp_hoch) { "temp_hoch" }.also { tempKnoepfe += it }, ui.lp(ui.bd(DOCK_KNOPF), -1, rechts = 6))
        if (!kompakt) {
            z.addView(knopf(R.drawable.ic_pn_minus, R.string.klima_luft_runter) { "luft_runter" }, ui.lp(ui.bd(DOCK_KNOPF), -1))
            z.addView(wert(R.drawable.ic_pn_fan, stufe), ui.lp(h = -1))
            z.addView(knopf(R.drawable.ic_pn_plus, R.string.klima_luft_hoch) { "luft_hoch" }, ui.lp(ui.bd(DOCK_KNOPF), -1, rechts = 6))
        }
        z.addView(FrameLayout(this).apply {
            addView(power, FrameLayout.LayoutParams(ui.dp(26), ui.dp(26), Gravity.CENTER))
            background = android.graphics.drawable.InsetDrawable(powerGrund, ui.dp(4))
            contentDescription = getString(R.string.klima_an_aus); isClickable = true; foreground = ui.welle()
            // Unbekannter Zustand: „an“ (aus schalten geht über die volle Steuerung in Panoptes)
            setOnClickListener { klimaSenden(if (summary?.klima?.an == true) "aus" else "an") }
        }, ui.lp(ui.dp(52), -1))
        // 0.1.43.3 (Rang 3): Sitzheizung Fahrer und Umluft in der festen Leiste, über denselben Kern-Weg wie die Komfort-Kacheln
        // (klimaSenden → Kern schaltet aus dem gelesenen Ist-Stand weiter). Unlesbar (null) = Knopf fehlt, keine Lücke.
        fun komfortKnopf(icon: Int, beschreibung: Int, aktion: String, wort: TextView): Pair<LinearLayout, ImageView> {
            val i = ui.icon(icon, ui.p.onSurfaceVariant, 24)
            val v = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; visibility = View.GONE
                addView(i, LinearLayout.LayoutParams(ui.dp(24), ui.dp(24)))
                addView(wort, LinearLayout.LayoutParams(-1, -2))
                contentDescription = getString(beschreibung); isClickable = true; foreground = ui.welle()
                setOnClickListener { klimaSenden(aktion) }
            }
            return v to i
        }
        val sitzWort = dockBeschriftung(getString(R.string.dock_sitz))
        val luftWort = dockBeschriftung(getString(R.string.dock_luft))
        val (sitz, sitzIcon) = komfortKnopf(R.drawable.ic_pn_sitz, R.string.komfort_sitz_fahrer, "sitz_fahrer", sitzWort)
        val (luft, luftIcon) = komfortKnopf(R.drawable.ic_pn_umluft, R.string.komfort_umluft, "umluft", luftWort)
        if (mitKomfort) {
            z.addView(sitz, ui.lp(ui.bd(DockPlatz.KOMFORT), -1))
            z.addView(luft, ui.lp(ui.bd(DockPlatz.KOMFORT), -1))
        }
        aktualisierer += {
            val k = summary?.klima
            if (mitKomfort) {
                val sStufe = k?.sitzFahrer
                val umluft = k?.umluft
                sitz.visibility = if (sStufe != null) View.VISIBLE else View.GONE
                luft.visibility = if (umluft != null) View.VISIBLE else View.GONE
                sitzWort.text = if (sStufe != null && sStufe > 0) getString(R.string.dock_sitz_stufe, sStufe) else getString(R.string.dock_sitz)
                sitzIcon.setColorFilter(if (sStufe != null && sStufe > 0) ui.p.lime else ui.p.onSurfaceVariant)
                luftWort.text = getString(if (umluft == true) R.string.komfort_umluft_ein else R.string.dock_luft)
                luftIcon.setColorFilter(if (umluft == true) ui.p.lime else ui.p.onSurfaceVariant)
                val n = (if (sStufe != null) 1 else 0) + (if (umluft != null) 1 else 0)
                val lp = z.layoutParams
                if (lp != null) {
                    val soll = ui.dp(DockPlatz.klimaBreite(ui.bedien, kompakt) + DockPlatz.komfortBreite(ui.bedien, n))
                    if (lp.width != soll) { lp.width = soll; z.layoutParams = lp }
                }
            }
            soll.text = sollText(k) ?: "—"
            tempKnoepfe.forEach { it.alpha = if (k?.tempArt == "unbekannt") 0.35f else 1f }
            stufe.text = k?.stufe?.toString() ?: "—"
            // 0.1.43.3 (L3): an = gefüllter Kreis in Akzentfarbe
            power.setColorFilter(if (k?.an == true) (if (ui.p.hell) Color.WHITE else Farbe.rgb(0x06121C)) else ui.p.onSurfaceVariant)
            powerGrund.setColor(if (k?.an == true) ui.p.aqua else Farbe.alpha(ui.p.onSurface, 22))
        }
        return z
    }

    /** 0.1.43.52: dieselbe Klima-Leiste für die schmale Leiste in „Fahrt 3D“ (an/aus, Temperatur, Gebläse). */
    internal fun klimaLeiste(kompakt: Boolean): View = klimaBedienung(kompakt).also { v ->
        // Hier ist die Leiste niedriger als im Dock: Ein/Aus so breit wie hoch, sonst wird der Kreis oval
        val an = ArrayList<View>(); v.findViewsWithText(an, getString(R.string.klima_an_aus), View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION)
        an.forEach { it.layoutParams = it.layoutParams.apply { width = ui.bd(66) } }
    }

    /** Eine Klimaaktion an den Kern; solange eine läuft, werden weitere Tipps verworfen (der Kern drosselt zusätzlich). */
    internal fun klimaSenden(aktion: String) {
        // 0.1.38.6: Modell weder als Stufen- noch als Grad-Modell bestätigt: keine Temperatur-Bedienung, nie raten
        if ((aktion == "temp_hoch" || aktion == "temp_runter") && summary?.klima?.tempArt == "unbekannt") {
            zeigeHinweis(getString(R.string.klima_temp_unbekannt)); return
        }
        if (!klimaLaeuft.compareAndSet(false, true)) return
        klimaIo.execute {
            val antwort = try {
                client.klima(aktion)
            } catch (_: Exception) {
                null
            } finally {
                klimaLaeuft.set(false)
            }
            main.post {
                when {
                    antwort == null -> zeigeHinweis(getString(R.string.offline))
                    antwort.ok -> {
                        antwort.klima?.let { k -> summary = summary?.copy(klima = k); aktualisierer.forEach { it() } }
                        klimaFeldZeichnen?.invoke()
                        klimaRueckmeldung(aktion, antwort.klima)
                    }
                    else -> klimaGrund(antwort.grund)?.let { zeigeHinweis(it) }
                }
            }
        }
    }

    /** „Tacho wieder normal“ an den Kern; Ergebnis als kurzer Hinweis. */
    internal fun tachoNormal() {
        klimaIo.execute {
            val ok = client.tachoNormal()
            main.post { zeigeHinweis(getString(if (ok) R.string.tacho_normal_ok else R.string.offline)) }
        }
    }

    /** Text zur Ablehnung; null = still (Ratenlimit, Grenze erreicht). */
    private fun klimaGrund(grund: String?): String? = when (grund) {
        "ratenlimit", "grenze" -> null
        "nicht_launcher", "signatur", "nicht_lokal" -> getString(R.string.klima_nicht_erlaubt)
        "stufe_unbekannt" -> getString(R.string.klima_stufe_unbekannt)
        "blocked_driving", "auth_required", "rate_limited" -> getString(R.string.klima_gesperrt)
        else -> getString(R.string.klima_keine_wirkung)
    }

    // ---------- Update-Karte (Stufe 4) ----------

    /** Panoptes und Launcher: Version, Größe, Installieren; „Später“ blendet diese Version aus. */
    internal fun zeichneUpdateKarte() {
        if (!::updateHost.isInitialized) return
        updateHost.removeAllViews()
        val u = updateStand ?: return eigenUpdateKarte()
        val spaeter = getSharedPreferences(PREFS, MODE_PRIVATE).getString(KEY_SPAETER, "").orEmpty()
        val eintraege = listOfNotNull(
            u.panoptes?.let { Triple("panoptes", it, getString(R.string.update_panoptes, it.version)) },
            u.launcher?.let { Triple("launcher", it, getString(R.string.update_launcher, it.version)) }
        ).filter { (paket, p, _) -> "$paket:${p.versionCode}" !in spaeter.split(',') }
        if (eintraege.isEmpty() || bearbeiten) return
        val karte = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            background = ui.karte(); setPadding(ui.dp(16), ui.dp(8), ui.dp(12), ui.dp(8))
        }
        karte.addView(ui.icon(R.drawable.ic_pn_download, ui.p.aqua, 28), ui.lp(rechts = 12))
        val texte = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        texte.addView(ui.titel(getString(R.string.update_titel)))
        eintraege.forEach { (_, p, name) ->
            val zusatz = listOfNotNull(p.groesseBytes?.let { mb(it) }, updateGrund(p)).joinToString(" · ")
            texte.addView(ui.text(if (zusatz.isEmpty()) name else "$name · $zusatz", 15f, 600).apply { maxLines = 2 })
        }
        karte.addView(texte, ui.lp(0, -2, 1f))
        eintraege.forEach { (paket, p, _) ->
            if (p.phase == null) karte.addView(ui.act(null, getString(R.string.update_installieren) + if (eintraege.size > 1) " · " + if (paket == "panoptes") "Panoptes" else "Launcher" else "", primary = true) {
                updateInstallieren(paket, p)
            }, ui.lp(h = ui.tipp(56), rechts = 8))
        }
        karte.addView(ui.act(null, getString(R.string.update_spaeter)) {
            val neu = (spaeter.split(',').filter { it.isNotBlank() } + eintraege.map { (paket, p, _) -> "$paket:${p.versionCode}" }).takeLast(6)
            getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString(KEY_SPAETER, neu.joinToString(",")).apply()
            zeichneUpdateKarte()
        }, ui.lp(h = ui.tipp(56)))
        updateHost.addView(karte, FrameLayout.LayoutParams(-1, -2))
    }

    /** 0.1.43.4 (Paket S): io-Thread. Ohne Kern höchstens einmal am Tag das öffentliche Release lesen. */
    internal fun eigenUpdatePruefen(jetzt: Long) {
        val p = getSharedPreferences(PREFS, MODE_PRIVATE)
        if (!EigenUpdate.faellig(KernVerbindung.verfuegbar(), p.getLong(KEY_EIGEN_UPDATE, 0L), p.getBoolean(KEY_EIGEN_UPDATE_FEHL, false), jetzt)) return
        val eigen = runCatching { packageManager.getPackageInfo(packageName, 0).longVersionCode.toInt() }.getOrDefault(Int.MAX_VALUE)
        val r = EigenUpdate.holen(eigen)
        p.edit().putLong(KEY_EIGEN_UPDATE, jetzt).putBoolean(KEY_EIGEN_UPDATE_FEHL, r.isFailure).apply()
        r.getOrNull()?.let { f -> main.post { if (f != eigenUpdate) { eigenUpdate = f; zeichneUpdateKarte() } } }
    }

    /** Hinweis „Neue Version“ ohne Panoptes: Laden (sha256 geprüft) und an den Android-Installer geben. Installiert nie selbst. */
    private fun eigenUpdateKarte() {
        val f = eigenUpdate ?: return
        val spaeter = getSharedPreferences(PREFS, MODE_PRIVATE).getString(KEY_SPAETER, "").orEmpty()
        if ("launcher:${f.versionCode}" in spaeter.split(',') || bearbeiten) return
        val karte = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            background = ui.karte(); setPadding(ui.dp(16), ui.dp(8), ui.dp(12), ui.dp(8))
        }
        karte.addView(ui.icon(R.drawable.ic_pn_download, ui.p.aqua, 28), ui.lp(rechts = 12))
        val texte = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        texte.addView(ui.titel(getString(R.string.update_titel)))
        texte.addView(ui.text(getString(R.string.update_launcher, f.versionName), 15f, 600).apply { maxLines = 1 })
        texte.addView(ui.leise(getString(if (eigenUpdateLaedt) R.string.eigen_update_laedt else R.string.eigen_update_text)).apply { maxLines = 2 })
        karte.addView(texte, ui.lp(0, -2, 1f))
        if (!eigenUpdateLaedt) karte.addView(ui.act(null, getString(R.string.eigen_update_laden), primary = true) { eigenUpdateLaden(f) }, ui.lp(h = ui.tipp(56), rechts = 8))
        karte.addView(ui.act(null, getString(R.string.update_spaeter)) {
            val neu = (spaeter.split(',').filter { it.isNotBlank() } + "launcher:${f.versionCode}").takeLast(6)
            getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString(KEY_SPAETER, neu.joinToString(",")).apply()
            zeichneUpdateKarte()
        }, ui.lp(h = ui.tipp(56)))
        updateHost.addView(karte, FrameLayout.LayoutParams(-1, -2))
    }

    private fun eigenUpdateLaden(f: EigenUpdate.Fund) {
        if (!darfBedienen()) return
        if (!EigenUpdate.darfInstallieren(this)) {
            AlertDialog.Builder(this).setTitle(R.string.update_titel).setMessage(R.string.eigen_update_erlaubnis)
                .setPositiveButton(android.R.string.ok) { _, _ -> if (!EigenUpdate.erlaubnisSeite(this)) zeigeHinweis(getString(R.string.launch_failed)) }
                .setNegativeButton(R.string.abbrechen, null).show()
            return
        }
        eigenUpdateLaedt = true; zeichneUpdateKarte()
        io.execute {
            val apk = EigenUpdate.laden(this, f)
            main.post {
                eigenUpdateLaedt = false; zeichneUpdateKarte()
                if (apk == null) zeigeHinweis(getString(R.string.eigen_update_fehler))
                else if (!EigenUpdate.installer(this, apk)) zeigeHinweis(getString(R.string.launch_failed))
            }
        }
    }

    private fun mb(b: Long) = "${nf1.format(b / 1_048_576.0)} MB"

    private fun updateGrund(p: UpdatePaket): String? = when {
        p.phase != null -> getString(R.string.update_laeuft)
        p.installierbar || p.mobilFrage -> null
        p.nichtWeil == "faehrt" || p.nichtWeil == "nicht_in_p" -> getString(R.string.update_nur_im_stand)
        p.nichtWeil == "zuendung_an" || p.nichtWeil == "zustand_unbekannt" -> getString(R.string.update_nach_parken)
        else -> null
    }

    /** Nicht während der Fahrt; ohne WLAN erst Rückfrage mit Größe (Einwilligung nur für diesen Download). */
    private fun updateInstallieren(paket: String, p: UpdatePaket) {
        if (!darfBedienen()) return
        if (p.mobilFrage) {
            AlertDialog.Builder(this).setTitle(R.string.update_titel)
                .setMessage(getString(R.string.update_mobil_frage, p.groesseBytes?.let { mb(it) } ?: getString(R.string.update_groesse_unbekannt)))
                .setPositiveButton(R.string.update_installieren) { _, _ -> updateSenden(paket, p, true) }
                .setNegativeButton(R.string.abbrechen, null).show()
        } else updateSenden(paket, p, false)
    }

    private fun updateSenden(paket: String, p: UpdatePaket, mobil: Boolean) {
        io.execute {
            val text = try {
                val r = org.json.JSONObject(client.installieren(paket, p, mobil))
                when {
                    r.optString("text").isNotBlank() -> r.optString("text")
                    r.optBoolean("ok", false) -> getString(R.string.update_gestartet)
                    else -> getString(R.string.update_fehler)
                }
            } catch (_: Exception) {
                getString(R.string.offline)
            }
            lastUpdateFetch = 0L
            main.post { zeigeHinweis(text) }
        }
    }

    /** 0.1.43.3 (Rang 3): Dock-Symbol mit Beschriftung darunter (wächst mit „Große Bedienung“), [kurz] = Text unter dem Symbol. */
    private fun dockIcon(res: Int, label: String, hervor: Boolean = false, kurz: String = label, f: () -> Unit) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
        val box = FrameLayout(this@MainActivity).apply {
            background = GradientDrawable().apply { cornerRadius = ui.radius(Mass.RADIUS_MITTEL); setColor(if (hervor) Farbe.alpha(ui.p.aqua, 30) else Farbe.alpha(ui.p.onSurface, if (ui.p.hell) 12 else 14)); if (hervor) setStroke(ui.dp(1), Farbe.alpha(ui.p.aqua, 170)) }
            val i = Math.round(28 * ui.bedien)
            addView(ui.icon(res, if (hervor) ui.p.aqua else ui.p.onSurface, i), FrameLayout.LayoutParams(ui.dp(i), ui.dp(i), Gravity.CENTER))
        }
        addView(box, LinearLayout.LayoutParams(ui.bd(DockPlatz.SYMBOL), ui.bd(DockPlatz.SYMBOL)))
        addView(dockBeschriftung(kurz), LinearLayout.LayoutParams(-1, -2))
        contentDescription = label; isClickable = true; foreground = ui.welle(); setOnClickListener { f() }
    }

    /** Beschriftung unter Dock-Symbolen: klein, gedämpft (bei „Große Bedienung“ kontrastreich), eine Zeile. */
    private fun dockBeschriftung(text: String) = ui.leise(text, DockPlatz.SCHRIFT).apply {
        maxLines = 1; gravity = Gravity.CENTER; setPadding(ui.dp(1), ui.dp(2), ui.dp(1), 0)
        // 0.1.43.3 (G1): lange Namen („Einstellungen“ bei 160 dpi) werden etwas kleiner statt abgeschnitten (nie unter 10 sp)
        setAutoSizeTextTypeUniformWithConfiguration(10, Math.round(DockPlatz.SCHRIFT * ui.bedien), 1, android.util.TypedValue.COMPLEX_UNIT_SP)
    }

    /** App-Icon (aus dem PackageManager) mit optionalem Namen; langer Druck meldet sich mit true. */
    internal fun appKnopf(paket: String, mitName: Boolean, gross: Int, dock: Boolean = false, klick: (Boolean) -> Unit) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
        val a = appsNachPaket[paket]
        val symbol = ImageView(this@MainActivity).apply {
            if (a?.icon != null) setImageDrawable(a.icon) else setImageDrawable(ContextCompat.getDrawable(this@MainActivity, R.drawable.ic_pn_apps)?.mutate()?.also { it.setTint(ui.p.outline) })
        }
        // 0.1.43.3 (G1): im Dock steht das App-Symbol im selben Kasten wie die anderen Symbole (DockPlatz.SYMBOL),
        // damit alle Namen auf einer Grundlinie liegen (vorher stand „Panoptes“ ~8 px zu hoch)
        if (dock) addView(FrameLayout(this@MainActivity).apply { addView(symbol, FrameLayout.LayoutParams(ui.dp(gross), ui.dp(gross), Gravity.CENTER)) },
            LinearLayout.LayoutParams(ui.bd(DockPlatz.SYMBOL), ui.bd(DockPlatz.SYMBOL)))
        else addView(symbol, LinearLayout.LayoutParams(ui.dp(gross), ui.dp(gross)))
        val name = AppName.anzeige(this@MainActivity, paket, a?.name)   // nie der Paketname
        if (mitName && dock) addView(dockBeschriftung(name), LinearLayout.LayoutParams(-1, -2))
        else if (mitName) addView(ui.text(name, 13f, 600, ui.p.onSurfaceVariant).apply {
            maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END; gravity = Gravity.CENTER; setPadding(ui.dp(2), ui.dp(4), ui.dp(2), 0)
        }, LinearLayout.LayoutParams(-1, -2))
        contentDescription = name
        isClickable = true; foreground = ui.welle()
        setOnClickListener { klick(false) }
        setOnLongClickListener { klick(true); true }
    }

    // ==================== Seiten und Kacheln ====================

    /** Wischen zwischen den Seiten (nicht während eine Kachel gezogen wird). */
    internal inner class Wischer : FrameLayout(this@MainActivity) {
        private var startX = 0f; private var startY = 0f
        private val schwelle = ViewConfiguration.get(context).scaledTouchSlop * 3
        var zieht = false
        override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { startX = e.x; startY = e.y }
                MotionEvent.ACTION_MOVE -> if (!zieht && abs(e.x - startX) > schwelle && abs(e.x - startX) > abs(e.y - startY) * 1.5f) return true
            }
            return false
        }
        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(e: MotionEvent): Boolean {
            if (e.actionMasked == MotionEvent.ACTION_UP) {
                val dx = e.x - startX
                if (dx < -ui.dp(80) && seite < layout.seiten.size - 1) { seite++; main.post { zeichneSeite(1) } }
                else if (dx > ui.dp(80) && seite > 0) { seite--; main.post { zeichneSeite(-1) } }
            }
            return true
        }
    }

    // ---------- 0.1.42 (L48): Selbststeuerung + Stand-Uhr (Logik in Selbststeuerung.kt / StandUhr.kt) ----------

    override fun onUserInteraction() {
        super.onUserInteraction()
        letzteBedienung = System.currentTimeMillis()
    }

    /** Nur Anzeige und Seitenwechsel, nie ein Fahrzeugbefehl. Gang nur frisch vom Kern (sonst null). */
    internal fun selbstSteuern() {
        val s = summary
        val ziel = Selbststeuerung.schritt(selbst, Selbststeuerung.wahl(this), s?.gear,
            Selbststeuerung.laedt(s?.acc, s?.charging?.active), System.currentTimeMillis(), letzteBedienung) ?: return
        if (bearbeiten || stopped) return
        main.post {
            when (ziel) {
                Selbststeuerung.Ziel.KARTE -> if (karteImSplit == null) { standUhrWeg(); karteMitStatus() }
                // R1: im Karten-Split erst den geteilten Bildschirm verlassen (Navi läuft weiter), sonst bliebe die Statusspalte
                Selbststeuerung.Ziel.START -> { schliesseOverlay(); seite = 0; zeichneSeite()
                    if (Selbststeuerung.splitVerlassen(ziel, karteImSplit)) splitVerlassen() }
                Selbststeuerung.Ziel.LADEN -> {
                    val i = layout.seiten.indexOfFirst { p -> p.any { it.kachel == Kachel.LADEN } }
                        .takeIf { it >= 0 } ?: layout.seiten.indexOfFirst { p -> p.any { it.kachel == Kachel.AKKU } }
                    if (i >= 0) { standUhrWeg(); schliesseOverlay(); seite = i; zeichneSeite() }
                }
            }
        }
    }

    private fun nachtJetzt(): Boolean {
        val c = java.util.Calendar.getInstance()
        return TagNacht.istNacht(summary?.istNacht, c.get(java.util.Calendar.MONTH) + 1,
            c.get(java.util.Calendar.HOUR_OF_DAY), c.get(java.util.Calendar.MINUTE))
    }

    internal fun standUhrPruefen() {
        val zeigen = StandUhr.zeigen(StandUhr.minuten(this), summary?.gear, bildAn && !stopped, overlay == null && !bearbeiten,
            System.currentTimeMillis(), letzteBedienung)
        if (zeigen && standUhr == null) {
            val v = StandUhr.ansicht(this, ui, nachtJetzt()) { standUhrWeg(); letzteBedienung = System.currentTimeMillis() }
            root.addView(v, FrameLayout.LayoutParams(-1, -1)); standUhr = v
        } else if (standUhr != null && summary?.gear != "P") standUhrWeg()
    }

    private fun standUhrWeg() { standUhr?.let { root.removeView(it) }; standUhr = null }

    internal fun standUhrName(m: Int) = if (m == 0) getString(R.string.aus) else getString(R.string.stand_uhr_minuten, m)

    internal fun formName(w: String) = getString(when (w) {
        "kompakt" -> R.string.form_kompakt; "suv" -> R.string.form_suv; "limousine" -> R.string.form_limousine; else -> R.string.form_auto
    })

    internal fun formWaehlen() {
        auswahl(getString(R.string.fahrzeug_form), FahrzeugStart.FORMEN.map { w ->
            (if (w == FahrzeugStart.formWahl(this)) "✓ " else "") + formName(w) to { FahrzeugStart.formSetzen(this, w); zeichneSeite(); einstellungen(erweitert = true) }
        })
    }

    internal fun standUhrWaehlen() {
        auswahl(getString(R.string.stand_uhr), StandUhr.MINUTEN.map { m ->
            (if (m == StandUhr.minuten(this)) "✓ " else "") + standUhrName(m) to { StandUhr.setzen(this, m); einstellungen(erweitert = true) }
        }, fuss = getString(R.string.stand_uhr_hinweis))
    }

    internal fun selbstWaehlen() {
        val w = Selbststeuerung.wahl(this)
        val an = booleanArrayOf(w.karteBeiD, w.startBeiP, w.ladenVorn)
        AlertDialog.Builder(this).setCustomTitle(auswahlKopf(getString(R.string.selbst_titel), getString(R.string.selbst_hinweis)))
            .setMultiChoiceItems(arrayOf(getString(R.string.selbst_d), getString(R.string.selbst_p), getString(R.string.selbst_laden)), an) { _, i, x ->
                Selbststeuerung.setzen(this, Selbststeuerung.SCHLUESSEL[i], x)
            }
            .setPositiveButton(R.string.fertig) { _, _ -> einstellungen(erweitert = true) }
            .setOnCancelListener { einstellungen(erweitert = true) }
            .show()
    }

    internal class KachelAktualisierer(val f: () -> Unit) : () -> Unit { override fun invoke() = f() }

    /** 0.1.44 (P1): Größenleiste über der Kachel – jede passende Größe ein Knopf, die aktuelle hervorgehoben. */
    internal fun groessenLeiste(box: FrameLayout, e: Element) {
        box.findViewWithTag<View>("p1_groessen")?.let { box.removeView(it); return }
        val reihe = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL; setPadding(ui.dp(6), ui.dp(6), ui.dp(6), ui.dp(6))
            background = GradientDrawable().apply { cornerRadius = ui.radius(Mass.RADIUS_MITTEL); setColor(ui.p.surface); setStroke(ui.dp(1), ui.p.lime) }
            elevation = ui.dpf(8f)
        }
        Raster.moeglicheGroessen(layout, e.id).forEach { (b, h) ->
            val jetzt = b == e.b && h == e.h
            reihe.addView(ui.pill("$b×$h", jetzt).apply {
                minimumHeight = ui.tipp(48); minimumWidth = ui.tipp(56); gravity = Gravity.CENTER
                setOnClickListener {
                    val alt = this@MainActivity.layout
                    val neu = Raster.groesseSetzen(alt, e.id, b, h)
                    if (neu === alt && !jetzt) zeigeHinweis(getString(R.string.kein_platz))
                    aendern(neu); main.post { zeichneSeite() }
                }
            }, ui.lp(-2, -2, rechts = 4))
        }
        box.addView(HorizontalScrollView(this).apply { tag = "p1_groessen"; isHorizontalScrollBarEnabled = false; addView(reihe) },
            FrameLayout.LayoutParams(-2, -2, Gravity.CENTER).apply { setMargins(ui.dp(8), 0, ui.dp(8), 0) })
    }

    // ---------- 0.1.41 (LO): Leiste über allen Apps und Android-Widgets (Logik in Schnellleiste.kt / GeraeteWidgets.kt)

    internal val schnellleiste by lazy { Schnellleiste(applicationContext, ui) }
    internal val geraeteWidgets by lazy { GeraeteWidgets(this) }

    /**
     * 0.1.43.4 (Paket S): Kachel, die Panoptes braucht, wenn Panoptes fehlt: ruhig „Mit Panoptes: …“ und ein Link
     * (Panoptes-App öffnen bzw. die Panoptes-Seite). Keine Fehlermeldung, keine leeren Werte. Kommt der Kern dazu, baut
     * neueDaten() die Seite neu und die echte Kachel erscheint von selbst.
     */
    internal fun mitPanoptesKachel(e: Element, k: Kachel, gross: Boolean): View = spalte(if (gross) 20 else 14).apply {
        gravity = Gravity.CENTER_VERTICAL
        // 0.1.43.4 (Integration, Nachtrag Design L3): Design-Bausteine statt ui.leise/ui.text-Groessen; keine Warnfarbe.
        // Die Flaeche (Glas auf einer Szene, sonst Karte) setzt baueElement schon am Rahmen, ausser bei der frei stehenden
        // Fahrzeug-Ansicht – nur dort bekommt der Platzhalter sie selbst.
        if (FahrzeugKacheln.frei(k)) background = if (szene()) ui.glas(Mass.RADIUS_GROSS) else ui.karte()
        addView(ui.stufe(Stufe.TEXT, getString(R.string.mit_panoptes, kachelName(k)), ui.leiseFarbe).apply { maxLines = 3 })
        addView(ui.text(getString(R.string.mit_panoptes_link), 15f, 600, ui.p.aqua).apply {
            maxLines = 1; gravity = Gravity.CENTER_VERTICAL; minimumHeight = ui.bd(Mass.TIPPFLAECHE - 8)
        }, ui.lp(oben = 8))
        contentDescription = getString(R.string.mit_panoptes, kachelName(k))
        isClickable = true; foreground = ui.welle()
        setOnClickListener { if (!KernVerbindung.panoptesOeffnen(this@MainActivity)) zeigeHinweis(getString(R.string.mit_panoptes_seite, KernVerbindung.PANOPTES_SEITE)) }
        setOnLongClickListener { langerDruck(e); true }
    }
    /** 0.1.41 (LK): Reifen, letzte Fahrt, Tempo – eigene Datei, hier nur eingehängt. */
    // ---------- 0.1.44 (P4): Haus-Kachel (nur lesen) und Fahrerprofile – Logik in HausKachel.kt / Fahrerprofile.kt ----------
    internal var hausStand: HausStand? = null
    internal var lastHausFetch = 0L
    internal var lastSitzFetch = 0L
    internal var letzteSitzId: String? = null
    internal val haus get() = HausKachel(this, ui, { reg(it) }, { hausAuswahl() }, { hausStand })
    internal val profilKachel get() = ProfilKachel(this, ui, { reg(it) }, { Fahrerprofile.stand(this) })

    /** 0.1.43.30 Vorlage „Bühne“ – eigene Dateien (Buehne.kt, BuehnenKachel.kt), hier nur eingehängt. */
    internal val buehnen get() = BuehnenKachel(this, ui, { reg(it) }, { summary }, { online }, buehnenHalter) { buehnenEinstellungen() }

    internal val zusatz get() = ZusatzKacheln(this, ui, { reg(it) }, { summary }, { cachedHistory })
    /** 0.1.44 (D1): Fahrzeug-Startseite – eigene Datei, hier nur eingehängt. Fenster nur über den engen Kern-Weg. */
    internal val fahrzeugStart get() = FahrzeugKacheln(this, ui, { reg(it) }, { summary }, { summary?.modelId }, { summary?.farbe },
        { f, ziel, fertig -> io.execute { val a = client.fenster(f, ziel); main.post { fertig(a) } } }, { zeigeHinweis(it) }, { online })
    internal val u get() = getString(R.string.unknown)

    /** Großes Fahrzeug-Feld: 3D-Modell aus dem Katalog, Datum/Uhr, Reifen, Gang, Tempo, Akku. */
    internal fun fahrzeugFeld(): View {
        val f = FrameLayout(this)
        // 3D-Fahrzeug aus Panoptes (WebView, gleicher Katalog und Renderer), bis es gezeichnet ist ein ruhiges Standardbild
        // 0.1.43.11 (3D-Hinweis): Bild und Namensnennung untereinander in einer eigenen Bühne. Die Bühne endet über der
        // Zeile Gang/Tempo/Akku (Abstand nach deren echter Höhe, auch mit „Große Bedienung“ und großer System-Schrift),
        // die Namensnennung steht unten rechts direkt unter dem Auto und überdeckt nichts.
        val buehne = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        f.addView(buehne, FrameLayout.LayoutParams(-1, -1).apply { setMargins(ui.dp(120), ui.dp(40), ui.dp(170), ui.dp(96)) })
        val mitte = FrameLayout(this)
        buehne.addView(mitte, LinearLayout.LayoutParams(-1, 0, 1f))
        val ersatz = ImageView(this).apply {
            setImageDrawable(ContextCompat.getDrawable(this@MainActivity, R.drawable.ic_pn_auto_seite)?.mutate()?.also { it.setTint(ui.p.outline) })
            scaleType = ImageView.ScaleType.FIT_CENTER; alpha = 0.8f
        }
        mitte.addView(ersatz, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))   // 0.1.38.14: eingepasst statt fest 360×144 dp
        // 0.1.43.5 (E2E_01434 H1): Namensnennung unter dem eigenen Bild (Rendering CC BY, Foto CC BY-SA), wie in „Fahrzeug“
        val nennung = ui.leise("", 11f).apply { visibility = View.GONE; gravity = Gravity.END; setPadding(0, ui.dp(2), 0, 0) }
        buehne.addView(nennung, LinearLayout.LayoutParams(-2, -2).apply { gravity = Gravity.END })
        standNennung = nennung
        // oben links: Datum, Uhr, Luft (nur mit echtem Wert)
        val links = spalte(18)
        val datum = ui.text("", 17f, 600, ui.p.onSurfaceVariant); val uhr = ui.zahl("", 34f)
        val luft = ui.leise("", 14f)
        links.addView(datum); links.addView(uhr); links.addView(luft, ui.lp(oben = 10))
        f.addView(links, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START))
        // oben rechts: Reifen rund ums Auto
        val reifen = GridLayout(this).apply { columnCount = 3; rowCount = 2; setPadding(ui.dp(12), ui.dp(16), ui.dp(18), ui.dp(12)) }
        val rz = Array(4) { ui.zahl("—", 20f).apply { gravity = Gravity.CENTER } }
        reifen.addView(rz[0]); reifen.addView(ui.icon(R.drawable.ic_pn_car, ui.p.onSurfaceVariant, 40).apply { rotation = 0f }, GridLayout.LayoutParams(GridLayout.spec(0, 2), GridLayout.spec(1)).apply { width = ui.dp(48); height = ui.dp(72); setGravity(Gravity.CENTER) })
        reifen.addView(rz[1]); reifen.addView(rz[2]); reifen.addView(rz[3])
        rz.forEach { (it.layoutParams as? GridLayout.LayoutParams)?.setMargins(ui.dp(6), ui.dp(4), ui.dp(6), ui.dp(4)) }
        val reifenBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.END }
        reifenBox.addView(ui.titel(getString(R.string.reifen)).apply { setPadding(0, ui.dp(16), ui.dp(18), 0) })
        reifenBox.addView(reifen)
        f.addView(reifenBox, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.END))
        // unten: Gang, Tempo, Akku
        val unten = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL or Gravity.CENTER_HORIZONTAL; setPadding(ui.dp(18), 0, ui.dp(18), ui.dp(14)) }
        val gaenge = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL; setPadding(ui.dp(8), ui.dp(6), ui.dp(8), ui.dp(6))
            background = GradientDrawable().apply { cornerRadius = ui.radius(Mass.RADIUS_RUND); setColor(ui.p.act); setStroke(ui.dp(1), ui.p.line) }
        }
        val gang = listOf("P", "R", "N", "D").associateWith { g -> ui.zahl(g, 22f).apply { setPadding(ui.dp(10), 0, ui.dp(10), 0) }.also { gaenge.addView(it) } }
        unten.addView(gaenge, ui.lp(rechts = 36))
        val tempoBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
        val tempo = ui.zahl("—", 60f); tempoBox.addView(tempo, LinearLayout.LayoutParams(-2, -2))   // WRAP_CONTENT, sonst nur das erste Zeichen
        // 0.1.43.12 (E2E_014311 H1): auch die Einheit WRAP_CONTENT. Ohne eigene Parameter bekam sie MATCH_PARENT und damit
        // nur die Breite der Zahl; mit „Große Bedienung“ (Text wächst, große Zahlen nicht) wurde „km/h“ bei „0“ zu „km/“.
        // So richtet sich die Spalte nach max(Zahl, Einheit).
        tempoBox.addView(ui.leise("km/h", 15f), LinearLayout.LayoutParams(-2, -2))
        unten.addView(tempoBox, ui.lp(rechts = 16))
        val tempoSchild = Tempolimit.schild(this, ui, 52)   // 0.1.44 (P3): nur mit belegtem Limit sichtbar
        unten.addView(tempoSchild, ui.lp(ui.dp(52), ui.dp(52), rechts = 36))
        val akkuBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
        akkuBox.addView(ui.icon(R.drawable.ic_pn_battery, ui.p.aqua, 34))
        val soc = ui.zahl("—", 34f); akkuBox.addView(soc, LinearLayout.LayoutParams(-2, -2))   // WRAP_CONTENT, sonst zeigt die Zahl nur die erste Ziffer
        // 0.1.38.8: Akku-Gesundheit wie die Web-Akku-Karte, „Auto x · Schätzung y“
        val gesundStart = ui.text("", 16f, 600, ui.p.onSurfaceVariant).apply { maxLines = 2; gravity = Gravity.CENTER }
        akkuBox.addView(gesundStart, LinearLayout.LayoutParams(-2, -2))
        unten.addView(akkuBox)
        // U-8 (Rundgang 08.12.): ohne Daten ein Satz statt drei Striche
        val ohneDaten = ui.text("", 19f, 600, ui.p.onSurfaceVariant).apply { visibility = View.GONE; gravity = Gravity.CENTER; maxLines = 2 }
        unten.addView(ohneDaten, ui.lp(-2, -2))
        f.addView(unten, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        unten.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ -> buehneUeber(buehne, v.height) }
        reg {
            val s = summary
            val jetzt = Date()
            datum.text = SimpleDateFormat("EEE, d. MMM", Locale.getDefault()).format(jetzt)
            uhr.text = SimpleDateFormat("HH:mm", Locale.getDefault()).format(jetzt)
            luft.text = s?.luft?.let { l -> getString(R.string.luft_format, l.innen?.let { nf.format(it) } ?: u, l.aussen?.let { nf.format(it) } ?: u) } ?: ""
            luft.visibility = if (s?.luft != null) View.VISIBLE else View.GONE
            val r = s?.reifen
            listOf(r?.vl, r?.vr, r?.hl, r?.hr).forEachIndexed { i, bar ->
                rz[i].text = bar?.let { nf1.format(it) } ?: "—"
                val warn = bar != null && ((r?.unten != null && bar < r.unten) || (r?.oben != null && bar > r.oben))
                rz[i].setTextColor(if (warn) ui.p.warning else ui.p.onSurface)
            }
            gang.forEach { (g, tv) -> tv.setTextColor(if (s?.gear == g) ui.p.aqua else ui.p.outline) }
            tempo.text = s?.speedKmh?.let { nf.format(it) } ?: "—"
            Tempolimit.setze(tempoSchild, tempo, s, online, ui.p.onSurface, ui.p.warning)
            soc.text = s?.socPct?.let { "${nf.format(it)}%" } ?: "—"
            // Zahl nie ohne Namen: „Akku-Gesundheit“ darüber (sonst steht nur „98 %“ unter dem Akkustand)
            gesundStart.text = gesundheitWerte(s)?.let { getString(R.string.akku_gesundheit_titel) + "\n" + it } ?: ""
            gesundStart.visibility = if (gesundStart.text.isEmpty()) View.GONE else View.VISIBLE
            reifenBox.visibility = if (DatenHinweis.reifenZeigen(r)) View.VISIBLE else View.GONE
            val grund = DatenHinweis.grund(s, online, KernVerbindung.ohnePanoptes())
            ohneDaten.text = when (grund) {
                DatenHinweis.Grund.OHNE_PANOPTES -> getString(R.string.daten_ohne_panoptes)
                DatenHinweis.Grund.KEINE_VERBINDUNG -> getString(R.string.daten_keine_verbindung)
                DatenHinweis.Grund.WARTET -> getString(R.string.daten_wartet)
                null -> ""
            }
            ohneDaten.visibility = if (grund != null) View.VISIBLE else View.GONE
            listOf(gaenge, tempoBox, akkuBox).forEach { it.visibility = if (grund != null) View.GONE else View.VISIBLE }
            if (grund != null) tempoSchild.visibility = View.GONE   // sonst gilt, was Tempolimit.setze entschieden hat
            fahrzeug3d(mitte, ersatz, s)
        }
        return f
    }

    internal var autoGezeichnet = false
    /** D-2: so oft ist der WebView-Renderer in diesem Lauf gestorben (3D-Fahrzeug und Bühne zusammen). */
    internal var renderTot = 0
    internal var standbildFuer: String? = null
    internal var standbild: Pair<String, android.graphics.Bitmap>? = null
    internal var standNennung: TextView? = null
    internal var autoErsatz: View? = null

    // ==================== Overlays: Schublade, Ordner, Einstellungen ====================

    internal enum class Ziel { DOCK, SCHNELL, STARTSEITE }

    /** App-Schublade: alle startbaren Apps mit Suche, Icons und Namen. [ziel] = Auswahl für Dock/Leiste/Startseite. */
    internal fun schublade(ziel: Ziel?) {
        teilbarLaden(apps.map { it.paket })
        val c = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(ui.dp(24), ui.dp(18), ui.dp(24), ui.dp(18)) }
        val suche = EditText(this).apply {
            hint = getString(if (darfBedienen(still = true)) R.string.suche else R.string.suche_nur_stand)
            isEnabled = darfBedienen(still = true); setSingleLine(); textSize = 18f; typeface = ui.manrope(500)
            setTextColor(ui.p.onSurface); setHintTextColor(ui.p.onSurfaceVariant)
            setCompoundDrawablesRelativeWithIntrinsicBounds(ContextCompat.getDrawable(this@MainActivity, R.drawable.ic_pn_search)?.mutate()?.also { it.setTint(ui.p.aqua) }, null, null, null)
            compoundDrawablePadding = ui.dp(10)
            background = GradientDrawable().apply { cornerRadius = ui.radius(Mass.RADIUS_MITTEL); setColor(ui.p.act); setStroke(ui.dp(1), ui.p.line) }
            setPadding(ui.dp(16), ui.dp(12), ui.dp(16), ui.dp(12))
        }
        val titel = getString(when (ziel) { Ziel.DOCK -> R.string.waehle_dock; Ziel.SCHNELL -> R.string.waehle_schnell; Ziel.STARTSEITE -> R.string.app_hinzu; null -> R.string.alle_apps })
        c.addView(kopf(titel, suche.also { it.minWidth = ui.dp(420) }))
        val gitter = GridLayout(this).apply { columnCount = 7 }
        c.addView(ScrollView(this).apply { addView(gitter) }, ui.lp(-1, 0, 1f, oben = 14))
        fun fuellen(q: String) {
            gitter.removeAllViews()
            val treffer = AppSuche.filter(apps.map { it.paket to it.name }, q).map { it.first }
            if (treffer.isEmpty()) gitter.addView(ui.leise(getString(if (apps.isEmpty()) R.string.apps_laden else R.string.apps_empty), 16f))
            treffer.forEach { p ->
                gitter.addView(appKnopf(p, mitName = true, gross = 64) { lange ->
                    if (lange) schubladenMenue(p)
                    else when (ziel) {
                        Ziel.DOCK -> { aendern(Raster.dockHinzufuegen(layout, p)); schliesseOverlay(); baueAlles() }
                        Ziel.SCHNELL -> { aendern(Raster.schnellHinzufuegen(layout, p)); schliesseOverlay(); baueAlles() }
                        Ziel.STARTSEITE -> { val n = Raster.appHinzufuegen(layout, seite, p); if (n === layout) zeigeHinweis(getString(R.string.kein_platz)); aendern(n); schliesseOverlay(); zeichneSeite() }
                        null -> { schliesseOverlay(); starteApp(p) }
                    }
                }, GridLayout.LayoutParams().apply { width = ui.dp(140); height = ui.dp(124); setMargins(ui.dp(4), ui.dp(4), ui.dp(4), ui.dp(4)) })
            }
        }
        suche.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) { fuellen(s?.toString().orEmpty()) }
        })
        fuellen("")
        zeigeOverlay(c)
    }

    internal val motivNamen = intArrayOf(R.string.motiv_1, R.string.motiv_2, R.string.motiv_3, R.string.motiv_4, R.string.motiv_5,
        R.string.motiv_6, R.string.motiv_7, R.string.motiv_8, R.string.motiv_9, R.string.motiv_10,
        R.string.motiv_11, R.string.motiv_12, R.string.motiv_13, R.string.motiv_14,   // 0.1.44 (D1): Szenen
        R.string.motiv_15, R.string.motiv_16, R.string.motiv_17, R.string.motiv_18, R.string.motiv_19, R.string.motiv_20)   // 0.1.43.4: gerenderte Szenen

    internal val akzentNamen = intArrayOf(R.string.akzent_tuerkis, R.string.akzent_gruen, R.string.akzent_orange, R.string.akzent_koralle,
        R.string.akzent_violett, R.string.akzent_blau, R.string.akzent_gelb, R.string.akzent_weiss)

    /** Rundgang 08.12. (U-8): Knopf einer [frage]. */
    internal class Frageknopf(val text: String, val hervor: Boolean = false, val f: () -> Unit)

    internal var frageEbene: View? = null

    /** E5: Angebot noch offen? Wird bei jedem neuen Kern-Stand erneut geprüft, bis es gezeigt oder unnötig ist. */
    internal var angebotPruefen = false

    /** 0.1.41 (E2E G2): Vorlage, die nach „Erst sichern“ gesetzt wird, sobald der Export geschrieben ist. */
    internal var vorlageNachExport: String? = null

    internal var rueckBalken: View? = null
    internal val rueckBalkenWeg = Runnable { rueckBalken?.let { (it.parent as? ViewGroup)?.removeView(it) }; rueckBalken = null; rueckwegMerken(null) }

    // ==================== 0.1.38 Layout im Panoptes-Kern ====================

    internal val layoutIo = SichererIo()
    internal val kernPrefs get() = getSharedPreferences(PREFS, MODE_PRIVATE)

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION") super.onActivityResult(requestCode, resultCode, data)
        if (geraeteWidgets.ergebnis(requestCode, resultCode)) return   // 0.1.41 (LO): Android-Widget binden/einrichten
        // 0.1.41 (E2E G2): Export abgebrochen = Vorlage wird nicht gesetzt; nur nach geschriebener Datei weiter
        val nachExport = if (requestCode == REQ_EXPORT) vorlageNachExport.also { vorlageNachExport = null } else null
        val uri = data?.data ?: return
        if (resultCode != RESULT_OK) return
        try {
            when (requestCode) {
                REQ_BILD -> {
                    zeigeHinweis(getString(R.string.bild_laeuft))
                    io.execute {
                        val ok = EigenesBild.uebernehmen(contentResolver, uri, filesDir)
                        main.post {
                            if (!ok) { zeigeHinweis(getString(R.string.bild_fehler)); return@post }
                            schliesseOverlay(); aendern(Raster.hintergrund(layout, "eigen")); bildGeladen = false; baueAlles()
                            zeigeHinweis(getString(R.string.bild_ok))
                        }
                    }
                }
                REQ_EXPORT -> {
                    val ok = contentResolver.openOutputStream(uri, "wt")?.use { it.write(Raster.toJson(layout).toByteArray(Charsets.UTF_8)); true } ?: false
                    if (ok) zeigeHinweis(getString(R.string.export_ok))
                    if (ok && nachExport != null && darfBedienen()) vorlageSetzen(nachExport)
                }
                REQ_IMPORT -> {
                    // Rundgang 08.12. (D-1): höchstens 256 kB + 1 Byte lesen, Tiefe prüfen, nie eine Ausnahme bis hier
                    val e = LayoutDatei.lesen(runCatching { contentResolver.openInputStream(uri) }.getOrNull())
                    val neu = e.layout
                    if (neu == null) zeigeHinweis(getString(if (e.fehler == LayoutDatei.Fehler.ZU_GROSS) R.string.import_zu_gross else R.string.import_fehler))
                    else layoutTauschen(neu, getString(R.string.import_ok))
                }
            }
        } catch (_: Throwable) {   // D-1: auch Speicher-/Stapelfehler beim Import werfen den Startbildschirm nicht um
            zeigeHinweis(getString(R.string.import_fehler))
        }
    }

    internal var homeFrageOffen = false
    internal var homeUebernahmeLaeuft = false

    /**
     * 0.1.43.3 (L3): Stand-Szene ↔ Fahrt-Szene bei Gang D. Blendet über [Bewegung.MITTEL] über; mit „Weniger Bewegung“
     * oder Android ohne Animationen sofort. Ohne gewählte Szene ändert sich nichts.
     */
    internal fun szeneWechseln() {
        if (!::root.isInitialized) return
        val soll = SzenenWechsel.nummer(Motive.nummer(layout.hintergrund), summary?.gear)
        if (soll == szeneJetzt || soll == null) return
        szeneJetzt = soll
        val neu = MotivHintergrund(soll, ui.p)
        val dauer = Bewegung.dauer(this, Bewegung.MITTEL).toInt()
        val alt = root.background
        if (dauer <= 0 || alt == null) { root.background = neu; return }
        val ueber = android.graphics.drawable.TransitionDrawable(arrayOf(alt, neu)).apply { isCrossFadeEnabled = true }
        root.background = ueber; ueber.startTransition(dauer)
    }

    /** 0.1.43.4 (Paket S): bis wann „Ich stehe“ gilt (nur ohne Panoptes, nur im Speicher). */
    internal var standBestaetigtBis = 0L

    /** GPS nur, solange der Launcher vorn ist und Panoptes fehlt (und der Nutzer den Standort erlaubt hat). */
    internal val gps by lazy {
        StandOhneKern.Quelle(this) { g ->
            if (StandOhneKern.bestaetigungVerfaellt(g, System.currentTimeMillis())) standBestaetigtBis = 0L
            bearbeitenSperren()
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_STANDORT) gpsAnwenden()
    }

    internal var klimaFeldZeichnen: (() -> Unit)? = null

    private var leiste: StatusLeiste? = null
    /** Navi-App, die gerade geteilt neben dem Launcher läuft (null = kein Karten-Split). */
    internal var karteImSplit: String? = null
    internal var splitGewolltBeendet = false

    internal fun karteVollbildMitLeiste(p: String, nachR: Boolean = false) {
        if (!Settings.canDrawOverlays(this)) { leisteErlaubenFragen(p); return }
        leiste?.aus()   // je Karten-Start eine neue Leiste (eigener Einmal-Versuch, richtiges Paket)
        val l = StatusLeiste(applicationContext, ui, object : StatusLeiste.Aktionen {
            override fun musik() = medienTaste(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
            override fun kamera() = oeffnePanoptes("live")
            override fun start() { leiste?.aus(); startActivity(Intent(this@MainActivity, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)) }
            override fun splitNochmal() {
                io.execute {
                    val r = client.nebenOeffnen(p)
                    main.post {
                        if (r == NebenErgebnis.OK) { karteImSplit = p; leiste?.aus() }
                        else splitAbbruchLoggen(p, "nochmal_" + KartenStatus.abbruchGrund(r, summary?.gear))
                    }
                }
            }
        }, layout.spalte).also { leiste = it }
        l.abbruchBeiR = nachR
        if (!nachR) starteVollbild(p)   // nach R läuft die Navi schon (das System hat nur die Teilung beendet)
        l.an()
    }

    // ---------- 0.1.41 (LC): Navi aufs Kombi, Seitenblick beim Blinken (Regeln in KombiSeitenblick.kt) ----------
    /** Antwort des Kerns zum Kombi: null = unbekannt, false = dieses Auto kann es nicht (Knopf weg). */
    internal var kombiAngeboten: Boolean? = null
    internal var kombiKnopf: View? = null

    internal val teilbarCache = java.util.concurrent.ConcurrentHashMap<String, String>()

    internal companion object {
        const val PREFS = "launcher"
        const val KEY_LAYOUT = "layout"
        /** Rundgang 08.12. (D-1/D-3): zuletzt nicht zeichenbares Layout; gesicherter Stand für „Rückgängig“. */
        const val KEY_LAYOUT_KAPUTT = "layout_kaputt"
        const val KEY_RUECK_LAYOUT = "rueck_layout"
        const val KEY_RUECK_GROESSE = "rueck_groesse"
        const val KEY_RUECK_ZUSTAND = "rueck_zustand"
        const val KEY_RUECK_TEXT = "rueck_text"
        const val KEY_RUECK_BIS = "rueck_bis"
        /** 0.1.38 Kern-Abgleich: zuletzt gekanntes `geaendert`, lokale Änderung offen, Zeit der lokalen Änderung. */
        const val KEY_BASIS = "layout_basis"
        const val KEY_OFFEN = "layout_offen"
        const val KEY_LOKAL_ZEIT = "layout_lokal_zeit"
        const val KEY_KENNT_KERN = "layout_kennt_kern"
        const val REQ_EXPORT = 41
        const val REQ_IMPORT = 42
        const val REQ_BILD = 43
        const val REQ_STANDORT = 44
        const val KEY_SPAETER = "update_spaeter"
        const val KEY_NAVI = "navi_app"
        const val KEY_PROJEKTION_ERGAENZT = "projektion_ergaenzt"
        /** 0.1.41 (LA): Vorlagen-Frage beim ersten Einrichten schon gestellt. */
        const val KEY_VORLAGE_GEFRAGT = "vorlage_gefragt"
        /** E5: Startbildschirm-Angebot wurde gezeigt (nur einmal). */
        const val KEY_HOME_ANGEBOTEN = "startbildschirm_angeboten"
        const val ZUSTAND_KARTE_SPLIT = "karte_im_split"
        const val ZUSTAND_SPLIT_GEWOLLT = "split_gewollt_beendet"
        /** REGEL 50+: Klima-Knöpfe im Dock mindestens 64 dp, im Klima-Feld 96 dp. */
        const val DOCK_KNOPF = 64
        const val GROSS_KNOPF = 96
        const val UPDATE_TAKT_MS = 5 * 60_000L
        /** 0.1.43.4 (Paket S): letzter eigener Blick ins GitHub-Release und ob er scheiterte. */
        const val KEY_EIGEN_UPDATE = "eigen_update_zeit"
        const val KEY_EIGEN_UPDATE_FEHL = "eigen_update_fehl"
    }
}
