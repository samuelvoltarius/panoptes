package at.greenchili.surfmate.tacho;

import org.json.JSONObject;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Panoptes-Tacho-Ansicht (0.1.37): eine eigene Panoptes-Seite, die wie jede andere App ueber die
 * vorhandene Appwahl ({@link TachoNaviApp#fahrtSperre}) und {@code ClusterCast} →
 * {@code ClusterProjectionController} auf das Fahrerdisplay kommt. Kein eigener Projektionsweg
 * und keine eigenen Befehle an den Tacho.
 *
 * <p>Inhalt: Tempo, Akku %, Reichweite und das naechste Manoever der Panoptes-Navigation. Kein
 * Video, keine Kamera, keine Position. Gilt als Navigation ({@link TachoNaviApp#NAVI_PAKETE}
 * enthaelt das Panoptes-Paket) und darf daher nach Freigabe auch in der Fahrt laufen.
 *
 * <p><b>Flaeche:</b> Die Projektion ist laut {@code ClusterProjectionController} eine volle
 * Uebernahme des Fahrerdisplays. Ein Beleg, wo die BYD-Warnleuchten dabei liegen, fehlt. Deshalb
 * zeichnet die Ansicht ihren Inhalt nur im verkleinerten Mittelbereich ({@link #inhalt}); der
 * Rest bleibt schwarz. Ab 0.1.37 gibt es keine Pflicht-Probe mehr: Der Tacho-Hinweis sagt, beim ersten
 * Start auf Tempo und Warnleuchten zu achten, sonst „Tacho wieder normal“ ({@link TachoNaviApp#tachoNormal}).
 */
public final class TachoAnsicht {

    /** Unter diesem Paketnamen steht die Ansicht in der Appwahl und in den Freigaben. */
    public static final String PAKET = "at.greenchili.surfmate";
    /** Fester Start-Komponentenname. Wird nur von {@code ClusterCast.start} benutzt. */
    public static final String KOMPONENTE = PAKET + "/.tacho.TachoAnsichtActivity";
    public static final String NAME = "Panoptes-Tacho (Tempo, Akku, Navi)";

    public static final String KLAR = "klar", SPORT = "sport", NACHT = "nacht",
            HORIZONT = "horizont", ROUTE = "route";
    /**
     * Designs (0.1.37): alle zeichnet derselbe Renderer {@code web/shared/tacho-designs.js}, am
     * Fahrerdisplay in {@code web/local/tacho-ansicht.html} und in der Web-Vorschau.
     */
    /**
     * 0.1.42 (T2 Tacho-Galerie): 15 weitere eigene Designs aus {@code web/shared/tacho-galerie.js}, gleiche Reihenfolge
     * (Vertragstest vergleicht beide Listen).
     */
    public static final List<String> GALERIE = Collections.unmodifiableList(Arrays.asList(
            "analog", "retro", "minimal", "futur", "rennen", "eco", "gross", "sonne", "karte", "abbiegen",
            "bogen", "saeulen", "chrono", "kacheln", "tunnel", "kombi", "kasten", "navi"));
    /**
     * 0.1.43.30: 12 Tacho-Vorlagen aus {@code web/shared/tacho-vorlagen.js}, jede ein Design der Version 2 (Dateien unter
     * {@code docs/tacho-vorlagen/}). Gleiche Reihenfolge wie die JS-Anmeldung (Vertragstest {@code TachoVorlagenTest}).
     */
    public static final List<String> VORLAGEN = Collections.unmodifiableList(Arrays.asList(
            "klassik", "sprint", "mitternacht", "effizienz", "kartenblick", "reise", "lcd", "familie", "deutlich",
            "winter", "ladestand", "lotse"));
    public static final List<String> DESIGNS;
    static {
        List<String> alle = new java.util.ArrayList<>(Arrays.asList(KLAR, SPORT, NACHT, HORIZONT, ROUTE));
        alle.addAll(GALERIE);
        // P2 (06.12.2026): Design „Zwilling“ mit Seiten-Reitern (TachoSeiten), Renderer tacho-zwilling.js
        alle.addAll(TachoSeiten.DESIGNS);
        alle.addAll(VORLAGEN);
        DESIGNS = Collections.unmodifiableList(alle);
    }
    /** Seite fuer die Ansicht, nur aus den App-Assets (kein Netz). */
    public static final String SEITE = "file:///android_asset/web/local/tacho-ansicht.html";
    static final String DESIGN_KEY = "ansichtDesign";

    /** Verkleinerter Bereich: Anteil von Breite und Hoehe, mittig. Nie groesser. */
    public static final double BREITE_ANTEIL = 0.50;
    public static final double HOEHE_ANTEIL = 0.60;

    private TachoAnsicht() {}

    public static boolean istAnsicht(String paket) {
        return paket != null && PAKET.equals(paket.trim());
    }

    /**
     * 0.1.43.9 (F, B2): Bestaetigung der Tacho-Seite (Rueckgabe von {@code tachoSetze}, JSON) lesen.
     * Ergebnis {eigenStand, "1"/"0" App-Kasten}. Kennung nur, solange die Seite das eigene Design zeigt; App-Kasten
     * nur mit Kennung. Alles Unklare (Seite nicht bereit, kein JSON, fremde Werte) = leer, also nichts bestaetigt.
     */
    public static String[] seitenStand(String js) {
        String[] leer = {"", "0"};
        if (js == null) return leer;
        try {
            Object o = new org.json.JSONTokener(js.trim()).nextValue();
            if (!(o instanceof JSONObject)) return leer;
            JSONObject s = (JSONObject) o;
            if (!TachoEigen.NAME.equals(s.optString("design", ""))) return leer;
            String st = s.optString("eigenStand", "");
            if (!st.matches("^[0-9a-f-]{1,16}$")) return leer;
            return new String[] {st, s.optBoolean("app", false) ? "1" : "0"};
        } catch (Throwable t) {
            return leer;
        }
    }

    /**
     * 0.1.43.9 (F, B2): Lage der Seite fuer das App-Fenster nur, wenn die Ansicht bestaetigt, dass ihre Seite genau
     * das gespeicherte eigene Design zeigt ({@code eigenStand} gleich). Sonst null: Der Kern legt keine App an bzw.
     * nimmt sie weg, auch wenn die Seite das Design verloren hat und das Standard-Design zeigt.
     */
    static org.json.JSONArray appFlaeche(JSONObject cmd, String stand) {
        if (cmd == null || stand == null || stand.isEmpty()) return null;
        return stand.equals(cmd.optString("eigenStand", "")) ? cmd.optJSONArray("flaeche") : null;
    }

    /**
     * Gueltiges Design (die fuenf, 0.1.41 {@link TachoEigen#NAME} oder 0.1.43.28 {@link TachoAbschnitte#NAME}),
     * sonst {@link #KLAR}.
     */
    public static String design(String wert) {
        String d = wert == null ? "" : wert.trim().toLowerCase(Locale.ROOT);
        return DESIGNS.contains(d) || TachoEigen.NAME.equals(d) || TachoAbschnitte.NAME.equals(d) ? d : KLAR;
    }

    public static String design() {
        return design(TachoNaviApp.sektion().optString(DESIGN_KEY, KLAR));
    }

    public static boolean setzeDesign(String wert) {
        String d = wert == null ? "" : wert.trim().toLowerCase(Locale.ROOT);
        if (!DESIGNS.contains(d) && !TachoEigen.NAME.equals(d) && !TachoAbschnitte.NAME.equals(d)) return false;
        java.util.Map<String, Object> w = new java.util.HashMap<>();
        w.put(DESIGN_KEY, d);
        try {
            return at.greenchili.surfmate.config.UnifiedConfigManager.updateValues(TachoNaviApp.SEKTION, w);
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * Inhaltsrechteck {links, oben, breite, hoehe} in Pixeln der Projektionsflaeche: mittig und
     * hoechstens {@link #BREITE_ANTEIL} x {@link #HOEHE_ANTEIL}. Bei ungueltiger Groesse leer.
     */
    public static int[] inhalt(int breite, int hoehe) {
        if (breite <= 0 || hoehe <= 0) return new int[] {0, 0, 0, 0};
        int w = (int) Math.floor(breite * BREITE_ANTEIL);
        int h = (int) Math.floor(hoehe * HOEHE_ANTEIL);
        return new int[] {(breite - w) / 2, (hoehe - h) / 2, w, h};
    }

    /**
     * Antwort an die Ansicht (TCP-Befehl {@code tachoAnsicht}). Nur Tempo, Akku, Reichweite,
     * Design und ob die Ansicht gerade die aktive Projektion ist. Keine Position, keine Kennung.
     */
    static JSONObject antwort(boolean aktiv, double kmh, double soc, double reichweiteKm, String design)
            throws Exception {
        return antwort(aktiv, kmh, soc, reichweiteKm, design, Double.NaN, 0, Double.NaN, -1);
    }

    /**
     * Wie oben, dazu Leistung (kW, negativ = Rekuperation), Gang, Aussentemperatur und
     * km-Stand. Werte ausserhalb plausibler Grenzen fallen weg.
     */
    static JSONObject antwort(boolean aktiv, double kmh, double soc, double reichweiteKm, String design,
                              double kw, int gang, double aussenC, long kmStand) throws Exception {
        JSONObject r = new JSONObject().put("status", "ok").put("aktiv", aktiv).put("design", design(design));
        if (!Double.isNaN(kmh) && kmh >= 0 && kmh < 400) r.put("kmh", (int) Math.round(kmh));
        if (!Double.isNaN(soc) && soc > 0 && soc <= 100) r.put("soc", (int) Math.round(soc));
        if (!Double.isNaN(reichweiteKm) && reichweiteKm > 0 && reichweiteKm < 3000)
            r.put("reichweiteKm", (int) Math.round(reichweiteKm));
        if (!Double.isNaN(kw) && kw > -500 && kw < 800) r.put("kw", Math.round(kw * 10) / 10.0);
        String g = gang(gang);
        if (g != null) r.put("gang", g);
        if (!Double.isNaN(aussenC) && aussenC > -50 && aussenC < 70) r.put("aussenC", (int) Math.round(aussenC));
        if (kmStand > 0 && kmStand < 3_000_000) r.put("kmStand", kmStand);
        return r;
    }

    /**
     * 0.1.43.30 (Format v3): Akku-Temperatur und Fahrmodus, nur aus belegter Quelle, sonst weglassen (Ansicht zeigt „–“).
     * {@code akkuTempC} = Mittel der Zelltemperaturen aus dem BMS ({@code avgCellTempC}, sonst Mitte aus hoechster und
     * niedrigster Zelle), nie die Kuehlmittel- oder Innentemperatur. {@code fahrmodus} = Fahrmodus auf der
     * Einstellungsachse des Sammlers ({@code operationMode} 1 normal, 2 eco, 3 sport, 4 Schnee), wie die Automation
     * {@code DRIVE_MODE}; alles andere = unbekannt.
     */
    static void akkuUndModus(JSONObject r, double avgZelle, double hoechste, double niedrigste, int modus) throws Exception {
        double t = !Double.isNaN(avgZelle) ? avgZelle
                : !Double.isNaN(hoechste) && !Double.isNaN(niedrigste) ? (hoechste + niedrigste) / 2 : Double.NaN;
        if (!Double.isNaN(t) && t >= -40 && t <= 80) r.put("akkuTempC", (int) Math.round(t));
        String m = fahrmodus(modus);
        if (m != null) r.put("fahrmodus", m);
    }

    /** Fahrmodus-Wort (Erlaubnisliste {@link TachoFrei#MODI}) oder null. */
    static String fahrmodus(int modus) {
        switch (modus) {
            case 1: return "normal";
            case 2: return "eco";
            case 3: return "sport";
            case 4: return "schnee";
            default: return null;
        }
    }

    /** Ganganzeige nach {@code GearMonitor} (1..6), sonst null. */
    static String gang(int g) {
        switch (g) {
            case 1: return "P";
            case 2: return "R";
            case 3: return "N";
            case 4: return "D";
            case 5: return "M";
            case 6: return "S";
            default: return null;
        }
    }

    /** Daemon-Seite des TCP-Befehls. Nur lesend. */
    public static JSONObject daten() throws Exception {
        return daten(null);
    }

    /** Wie oben; 0.1.42: {@code cmd.bereich} = freies Feld der Ansicht fuer Kamera/Video (sonst keins). */
    public static JSONObject daten(JSONObject cmd) throws Exception {
        // 0.1.43.28 (Punkt 4): Ansicht am Mittelbildschirm nur, wenn eingeschaltet (Standard aus); sonst schliesst sie sich.
        boolean mitte = cmd != null && cmd.optBoolean("mitte", false);
        TachoOptionen opt = TachoOptionen.jetzt();
        if (mitte && !opt.mitteAn) return new JSONObject().put("status", "aus");
        long jetzt = System.currentTimeMillis();
        int[] reifenKpa = null;
        double verbrauchAuto = Double.NaN;
        boolean aktiv = false;
        try {
            aktiv = at.greenchili.surfmate.launcher.ClusterCast.isActive()
                    && istAnsicht(at.greenchili.surfmate.launcher.ClusterCast.getCastPackage());
        } catch (Throwable ignored) { }
        double kmh = Double.NaN, soc = Double.NaN, rw = Double.NaN, kw = Double.NaN, aussen = Double.NaN;
        int gang = 0;
        long km = -1;
        double zelleMittel = Double.NaN, zelleHoch = Double.NaN, zelleTief = Double.NaN;
        int modus = -1;
        double steigungGrad = Double.NaN;
        try {
            at.greenchili.surfmate.byd.BydVehicleData v =
                    at.greenchili.surfmate.byd.BydDataCollector.getInstance().getData();
            if (v != null) {
                kmh = v.speedKmh;
                soc = v.socPercent;
                rw = v.elecRangeKm;
                kw = v.hvBatteryPowerKw;
                gang = v.gearMode;
                aussen = v.outsideTempC;
                if (v.totalMileageKm != at.greenchili.surfmate.byd.BydVehicleData.UNAVAILABLE)
                    km = v.totalMileageKm;
                reifenKpa = v.tyrePressure;
                verbrauchAuto = v.avgElecConPer100Km;
                zelleMittel = v.avgCellTempC;
                zelleHoch = v.highCellTempC;
                zelleTief = v.lowCellTempC;
                modus = v.operationMode;
                steigungGrad = v.slopeDegrees;
            }
        } catch (Throwable ignored) { }
        JSONObject r = antwort(aktiv, kmh, soc, rw, design(), kw, gang, aussen, km);
        akkuUndModus(r, zelleMittel, zelleHoch, zelleTief, modus);
        JSONObject eigenDesign = null;
        String eigenKennung = "";
        // 0.1.43.28 (Punkt 3): „3 Abschnitte“ ist fuer die Seite ein ganz normales eigenes Design (Version 2).
        boolean abschnitte = TachoAbschnitte.NAME.equals(r.optString("design"));
        if (abschnitte) r.put("design", TachoEigen.NAME).put("abschnitte", true);
        // 0.1.41: Eigenes Design (geprueft, nur Farben und Anordnung) geht mit, wenn es gewaehlt ist.
        if (TachoEigen.NAME.equals(r.optString("design"))) {
            JSONObject e = abschnitte ? TachoAbschnitte.design(TachoAbschnitte.aktuell()) : TachoEigen.gespeichert();
            if (e == null) e = TachoEigen.standard();
            eigenDesign = e;
            // 0.1.44 (E1): Das Design (bis 40000 Zeichen) geht nur mit, wenn die Ansicht es noch nicht hat.
            String stand = TachoEigen.stand(e);
            eigenKennung = stand;
            r.put("eigenStand", stand);
            if (cmd == null || !stand.equals(cmd.optString("eigenStand", ""))) r.put("eigen", e);
        }
        // 0.1.43.28 (Punkt 1/2/5b): neue Werte, Warnungen, Kartenstil.
        // 0.1.43.30 (Navi im Tacho): Tempolimit aus Maps/Waze nur als Rueckfall (cmd.limitFremd, nur mit Schalter).
        werte(r, eigenDesign, reifenKpa, verbrauchAuto, kmh, kw, soc, opt, jetzt,
                cmd != null ? cmd.optInt("limitFremd", -1) : -1, cmd != null ? cmd.optString("limitQuelle", "") : "");
        naviUndBlitzer(r, opt, jetzt);
        // 0.1.43.30: Waechter-Meldung nach dem Parken (TachoWaechter), nur mit Element im Design oder Hinweis-Schalter.
        waechter(r, cmd, eigenDesign, opt, gang(gang), jetzt);
        // P2: Seiten des Designs „Zwilling“, Live-Steigung, Live-Umgebung (nur sichtbar und nur auf ihrer Seite).
        try { TachoSeiten.daten(r, aktiv || mitte, steigungGrad); } catch (Throwable ignored) { }
        if (mitte) {
            // Mittelbildschirm: nie Video oder App-Fenster (die gehoeren nur zur Projektion), Karte und Werte ja.
            // 0.1.43.30: Kamera nur mit eigenem Schalter (TachoKameraAnsicht.K_MITTE, ab Werk aus), gleiche Regeln wie im
            // Kombi, und nur ohne laufende Projektion (die hat Vorrang); siehe TachoKameraAnsicht.schrittMitte.
            r.put("mitte", true).put("kombi", kombiErreichbar(jetzt));
            String kameraMitte = "";
            try {
                kameraMitte = TachoKameraAnsicht.schrittMitte(aktiv, gang(gang),
                        TachoKameraAnsicht.bereich(cmd != null ? cmd.optJSONArray("bereich") : null)).optString("kamera", "");
            } catch (Throwable ignored) { }
            r.put("kamera", kameraMitte).put("video", false).put("videoId", "");
            r.put("appFenster", new JSONObject().put("zustand", TachoAppFenster.AUS));
            karteNacht(r, cmd, opt, jetzt);
            return r;
        }
        // 0.1.42 (T3): Kamera-/Video-Ansicht nach den Regeln in TachoKameraAnsicht (ab Werk aus).
        try {
            JSONObject k = TachoKameraAnsicht.schritt(aktiv, gang(gang), kmh,
                    TachoKameraAnsicht.bereich(cmd != null ? cmd.optJSONArray("bereich") : null));
            r.put("kamera", k.optString("kamera", "")).put("video", k.optBoolean("video", false))
                    .put("videoId", k.optString("videoId", ""));
        } catch (Throwable ignored) {
            r.put("kamera", "").put("video", false).put("videoId", "");
        }
        karteNacht(r, cmd, opt, jetzt);
        // 0.1.43.9 (T2): App-Fenster aus dem eigenen Design (Regeln in TachoAppFenster); cmd.flaeche = Lage der Seite,
        // 0.1.43.9 (F, B2) nur mit Bestaetigung, dass die Seite genau dieses Design zeigt.
        try {
            r.put("appFenster", TachoAppFenster.schritt(aktiv, eigenDesign, appFlaeche(cmd, eigenKennung),
                    cmd != null ? cmd.optInt("appDisplay", -1) : -1));
        } catch (Throwable ignored) {
            r.put("appFenster", new JSONObject().put("zustand", TachoAppFenster.AUS));
        }
        return r;
    }

    /**
     * 0.1.43.9 (T3): Position nur auf Anfrage der Ansicht (Karte im Design, Quelle gewaehlt), nur an die Activity.
     * 0.1.43.28 (Punkt 5b): dazu {@code karteNacht} = Kartenstil nach Sonnenstand bzw. Einstellung ({@link TachoNacht}).
     */
    private static void karteNacht(JSONObject r, JSONObject cmd, TachoOptionen opt, long jetzt) throws Exception {
        double lat = Double.NaN, lon = Double.NaN;
        if (cmd != null && cmd.optBoolean("karte", false)) {
            try {
                at.greenchili.surfmate.monitor.GpsMonitor.GpsFixSnapshot f =
                        at.greenchili.surfmate.monitor.GpsMonitor.getInstance().getFixSnapshot();
                JSONObject p = f == null ? null : TachoKachelKarte.position(f.latitude, f.longitude,
                        f.speed > 0.5f ? f.heading : Double.NaN, f.lastUpdate, jetzt);
                if (p != null) {
                    r.put("kartePos", p);
                    lat = f.latitude;
                    lon = f.longitude;
                }
            } catch (Throwable ignored) { }
        }
        r.put("karteNacht", TachoNacht.kern(opt.karteStil, lat, lon, jetzt));
    }

    /** Reifendruck kPa → bar (eine Nachkommastelle), unplausibel oder unbekannt = NaN. */
    static double[] reifenBar(int[] kpa) {
        double[] b = {Double.NaN, Double.NaN, Double.NaN, Double.NaN};
        if (kpa == null || kpa.length < 4) return b;
        for (int i = 0; i < 4; i++) if (kpa[i] >= 50 && kpa[i] <= 600) b[i] = Math.round(kpa[i] / 10.0) / 10.0;
        return b;
    }

    /** Hat das Design ein Element dieses Typs? */
    static boolean hatTyp(JSONObject eigen, String typ) {
        org.json.JSONArray el = eigen == null ? null : eigen.optJSONArray("elemente");
        for (int i = 0; el != null && i < el.length(); i++) {
            JSONObject e = el.optJSONObject(i);
            if (e != null && typ.equals(e.optString("typ"))) return true;
        }
        return false;
    }

    /** Text fuer die Ansicht: hoechstens {@code max} Zeichen, ohne Steuerzeichen. */
    static String kurz(String s, int max) {
        if (s == null) return null;
        String t = s.replaceAll("[\\p{Cntrl}]", " ").trim();
        if (t.isEmpty()) return null;
        return t.length() <= max ? t : t.substring(0, max - 1) + "…";
    }

    /**
     * 0.1.43.28: neue Werte fuer die Ansicht. {@code reifen} [4] in bar, {@code verbrauch} {fahrt, gleitend, auto}
     * in kWh/100 km, {@code limit} km/h (nur belegt, {@code TempolimitStand}), {@code medien} {titel, interpret} nur,
     * wenn das Design ein Medienfeld hat (gelesen wie die Launcher-Musikkarte, {@code dumpsys media_session}), und
     * {@code warn} ({@link TachoWarnung}, Hysterese 10 s).
     */
    static void werte(JSONObject r, JSONObject eigen, int[] reifenKpa, double verbrauchAuto, double kmh, double kw,
                      double soc, TachoOptionen opt, long jetzt) throws Exception {
        werte(r, eigen, reifenKpa, verbrauchAuto, kmh, kw, soc, opt, jetzt, -1, "");
    }

    /**
     * 0.1.43.30 (Navi im Tacho): gueltiges Tempolimit aus der Benachrichtigung von Maps/Waze (5..130, Vielfaches von 5) oder
     * -1. Kommt nur von der eigenen Ansicht (App-Prozess), nur eine Zahl.
     */
    static int limitFremd(int kmh) {
        return kmh >= 5 && kmh <= 130 && kmh % 5 == 0 ? kmh : -1;
    }

    /** Quelle des Fremd-Limits: nur "maps" oder "waze". */
    static String quelleFremd(String q) {
        return "waze".equals(q) ? "waze" : "maps";
    }

    /** 0.1.43.30: Schalterstand fuer die Ansicht und Blitzer-Hinweis (nur mit Schalter, nur waehrend einer Warnung). */
    static void naviUndBlitzer(JSONObject r, TachoOptionen opt, long jetzt) throws Exception {
        r.put("naviFremd", opt.naviFremd);
        if (!opt.blitzer) return;
        try {
            JSONObject b = at.greenchili.surfmate.blitzer.BlitzerDienst.tachoHinweis(jetzt);
            if (b != null) r.put("blitzer", b);
        } catch (Throwable ignored) { }
    }

    /** Wie oben, mit Tempolimit aus Maps/Waze als Rueckfall (nur mit Schalter {@link TachoOptionen#naviFremd}). */
    static void werte(JSONObject r, JSONObject eigen, int[] reifenKpa, double verbrauchAuto, double kmh, double kw,
                      double soc, TachoOptionen opt, long jetzt, int limitFremdKmh, String limitQuelle) throws Exception {
        double[] bar = reifenBar(reifenKpa);
        org.json.JSONArray ra = new org.json.JSONArray();
        boolean einer = false;
        for (double b : bar) {
            if (Double.isNaN(b)) ra.put(JSONObject.NULL); else { ra.put(b); einer = true; }
        }
        if (einer) r.put("reifen", ra);
        TachoVerbrauch.KERN.schritt(kw, kmh, jetzt);
        JSONObject vb = new JSONObject();
        double f = TachoVerbrauch.KERN.fahrt(), g = TachoVerbrauch.KERN.gleitend();
        if (!Double.isNaN(f)) vb.put("fahrt", f);
        if (!Double.isNaN(g)) vb.put("gleitend", g);
        if (!Double.isNaN(verbrauchAuto) && verbrauchAuto > 0 && verbrauchAuto <= 100) vb.put("auto", Math.round(verbrauchAuto * 10) / 10.0);
        if (vb.length() > 0) r.put("verbrauch", vb);
        int limit = -1;
        try {
            JSONObject l = at.greenchili.surfmate.navmap.nav.TempolimitStand.json(jetzt);
            if (l != null) limit = l.optInt("kmh", -1);
        } catch (Throwable ignored) { }
        String quelle = limit > 0 ? "osm" : null;
        if (limit <= 0 && opt.naviFremd && limitFremd(limitFremdKmh) > 0) {
            limit = limitFremd(limitFremdKmh);
            quelle = quelleFremd(limitQuelle);
        }
        if (limit > 0) r.put("limit", limit).put("limitQuelle", quelle);
        if (hatTyp(eigen, "medien")) {
            try {
                JSONObject m = at.greenchili.surfmate.server.LauncherMusik.lesen(jetzt, null);
                String titel = m.isNull("titel") ? null : kurz(m.optString("titel", null), 80);
                String interpret = m.isNull("kuenstler") ? null : kurz(m.optString("kuenstler", null), 80);
                if (titel != null) {
                    JSONObject mo = new JSONObject().put("titel", titel);
                    if (interpret != null) mo.put("interpret", interpret);
                    r.put("medien", mo);
                }
            } catch (Throwable ignored) { }
        }
        r.put("warn", TachoWarnung.kern(bar, soc, kmh, limit, opt, jetzt));
    }

    /**
     * 0.1.43.30: {@code waechter} = Meldung „Waehrend du weg warst“ ({@link TachoWaechter#kern}), nur wenn das Design ein
     * Element {@code waechter} hat oder der Hinweis eingeschaltet ist; das Vorschaubild nur in P und nur, wenn die
     * Ansicht es noch nicht hat ({@code cmd.waechterStand}).
     */
    static void waechter(JSONObject r, JSONObject cmd, JSONObject eigen, TachoOptionen opt, String gang, long jetzt) {
        if (!hatTyp(eigen, "waechter") && !opt.waechterHinweis) return;
        try {
            JSONObject w = TachoWaechter.kern(jetzt, gang, cmd != null ? cmd.optString("waechterStand", "") : "");
            if (w != null) r.put("waechter", w.put("hinweis", opt.waechterHinweis));
        } catch (Throwable ignored) { }
    }

    private static volatile long kombiZeit;
    private static volatile boolean kombiWert;
    static final long KOMBI_MS = 10 * 60_000L;

    /** Ist das Fahrerdisplay ueberhaupt erreichbar (Plattformurteil, nur lesend)? Hoechstens alle 10 min neu erhoben. */
    static boolean kombiErreichbar(long jetzt) {
        if (kombiZeit != 0 && jetzt - kombiZeit < KOMBI_MS && jetzt >= kombiZeit) return kombiWert;
        boolean k = false;
        try { k = TachoFaehigkeit.karteVerfuegbar(); } catch (Throwable ignored) { }
        kombiWert = k;
        kombiZeit = jetzt;
        return k;
    }
}
