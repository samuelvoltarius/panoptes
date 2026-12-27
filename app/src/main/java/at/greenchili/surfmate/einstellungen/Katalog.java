package at.greenchili.surfmate.einstellungen;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Alle Einstellungen, die das Schema ausliefert (Vertrag EINSTELLUNGEN_SCHEMA.md v1.1).
 * Nur Felder, die der Daemon wirklich auswertet; neue Felder hier ergänzen.
 */
public final class Katalog {

    private Katalog() {}

    /** Laufzeit-Kontext für Standards, Sperren und Sichtbarkeit. */
    public static final class Kontext {
        public Laenderprofil.Land land = Laenderprofil.Land.UNBEKANNT;
        public String akkuChemie = AkkuChemie.BLEI;
        public boolean cluster;
        public boolean hud;
        /** Nachweislich höchste HAL-Rate, wenn der HAL die Rate nicht setzen kann (0 = unbekannt/setzbar). */
        public int kameraHalMaxFps;
        /** DiLink 4/5: Kamera bleibt dort ohnehin dauerhaft offen, der Park-Schalter wäre wirkungslos. */
        public boolean kameraDauerhaft;
    }

    public static final class Gruppe {
        public final String id, bereich;
        public final int reihenfolge;
        Gruppe(String id, String bereich, int reihenfolge) {
            this.id = id; this.bereich = bereich; this.reihenfolge = reihenfolge;
        }
    }

    /** Aktuelle Textversion der Haftungshinweise (DISCLAIMER.md, Neubau). Bei Textänderung hochzählen. */
    public static final String HINWEISE_VERSION = "2026-10-21";

    /**
     * 0.1.38.8: Textversion des Wächter-Rechtshinweises (guardLegal). Beim Bestätigen in {@code surveillance.guardLegalVersion}
     * festgehalten, damit „Rechtshinweis gesehen" verlässlich belegt ist (bei Textänderung hochzählen).
     */
    public static final String GUARD_LEGAL_VERSION = "2026-11-04";

    /** E4 (0.1.44): Schlüssel und Werte des Modus „Einfach / Alle Funktionen“. */
    public static final String UMFANG = "anzeige.umfang";
    public static final String UMFANG_EINFACH = "einfach";
    public static final String UMFANG_ALLE = "alle";
    /** 0.1.43.6 (14.11.): Aussehen der Weboberfläche für alle Geräte. Standard „panoptes“ = das bisherige Design. */
    public static final String STIL = "anzeige.stil";
    public static final String STIL_PANOPTES = "panoptes";
    public static final String STIL_LAUNCHER = "launcher";

    /** Gespeicherter Stil; ohne gültigen Wert „panoptes“ – Bestandsnutzer sehen nichts Neues, bis sie umschalten. */
    public static String stil(JSONObject root) {
        JSONObject a = root == null ? null : root.optJSONObject("anzeige");
        String w = a == null ? "" : a.optString("stil", "");
        return STIL_LAUNCHER.equals(w) ? STIL_LAUNCHER : STIL_PANOPTES;
    }

    /** E4: Wert für den ersten Start – Neuinstallation „einfach“, Bestand „alle“ (nie still umschalten). */
    public static String umfangFuerErstenStart(boolean bestand) {
        return bestand ? UMFANG_ALLE : UMFANG_EINFACH;
    }

    /** E4: gespeicherter Umfang; ohne gültigen Wert „alle“, damit nie etwas still verschwindet. */
    public static String umfang(JSONObject root) {
        JSONObject a = root == null ? null : root.optJSONObject("anzeige");
        String w = a == null ? "" : a.optString("umfang", "");
        return UMFANG_EINFACH.equals(w) ? UMFANG_EINFACH : UMFANG_ALLE;
    }

    public static final List<Gruppe> GRUPPEN = Collections.unmodifiableList(java.util.Arrays.asList(
            new Gruppe("waechter", "waechter", 30),
            new Gruppe("auto", "auto", 40),
            new Gruppe("camping", "auto", 45),
            new Gruppe("tiermodus", "auto", 46),
            new Gruppe(LadenKatalog.ABSCHNITT, "fahren", 50),
            new Gruppe("system", "system", 90),
            new Gruppe("update", "system", 95),
            new Gruppe("energie", "system", 92),
            new Gruppe("datenschutz", "system", 85)));

    /** Abschnitt-ID → Reihenfolge. */
    public static final Map<String, Integer> ABSCHNITTE = new HashMap<>();
    static {
        ABSCHNITTE.put("fahrt", 5);
        ABSCHNITTE.put("aufnahme", 10);
        ABSCHNITTE.put("abschreckung", 20);
        ABSCHNITTE.put("stopp", 30);
    }

    public static List<Feld> felder(Kontext k) {
        List<Feld> l = new ArrayList<>();
        int r = 0;

        // ---------------------------------------------------------------- Wächter: Fahrt
        // Ereignis-Clip (0.1.27, Koordination 29.10.2026): nicht gesetzt = Standard nach Land
        // (Schweiz aus, sonst an); bewusst gesetzt gilt überall. Nur lokal, nie hochladen.
        Feld ereignis = new Feld("recording." + at.greenchili.surfmate.recording.EreignisClip.SCHALTER,
                Feld.Typ.BOOL);
        ereignis.gruppe = "waechter"; ereignis.abschnitt = "fahrt"; ereignis.reihenfolge = r += 10;
        ereignis.standard = at.greenchili.surfmate.recording.EreignisClip.standard(k.land);
        if (k.land == Laenderprofil.Land.SCHWEIZ) ereignis.hilfeKey = "settings.recording.ereignisClip.helpCH";
        l.add(ereignis);

        // 0.1.43.28 (03.12.2026): Unfall-Clips sofort an den eigenen Telegram-Chat (Text mit Ort + Video).
        // Standard an. Eigene Reihenfolge zwischen den beiden Nachbarn, damit sich die übrigen Felder nicht
        // verschieben. Kopplungen ohne Besitzer dürfen den Schalter nur lesen.
        Feld unfallTg = new Feld("recording." + at.greenchili.surfmate.recording.UnfallTelegram.SCHALTER,
                Feld.Typ.BOOL);
        unfallTg.gruppe = "waechter"; unfallTg.abschnitt = "fahrt"; unfallTg.reihenfolge = r + 5;
        unfallTg.standard = at.greenchili.surfmate.recording.UnfallTelegram.STANDARD;
        unfallTg.nurLesendExtern = true;
        l.add(unfallTg);

        // 0.1.43.51 „Nur Wächter“: beim Fahren keine Kamera-Arbeit. Ab Werk aus; eigener Platz oben auf der
        // Wächter-Seite. Vor den Nachbarn einsortiert, damit deren Reihenfolge gleich bleibt.
        Feld nurW = new Feld("recording." + at.greenchili.surfmate.recording.NurWaechter.SCHALTER, Feld.Typ.BOOL);
        nurW.gruppe = "waechter"; nurW.abschnitt = "fahrt"; nurW.reihenfolge = 5;
        nurW.standard = at.greenchili.surfmate.recording.NurWaechter.STANDARD;
        nurW.nurLesendExtern = true;
        l.add(nurW);

        Feld ereignisTg = new Feld("recording." + at.greenchili.surfmate.recording.EreignisClip.TELEGRAM,
                Feld.Typ.BOOL);
        ereignisTg.gruppe = "waechter"; ereignisTg.abschnitt = "fahrt"; ereignisTg.reihenfolge = r += 10;
        ereignisTg.standard = false; ereignisTg.erweitert = true;
        l.add(ereignisTg);

        // ---------------------------------------------------------------- Wächter: Aufnahme
        // 0.1.38.8 Besitzer-Handy (Telegram-Gleichstand /waechter an|aus): Hauptschalter. Wirkung wie Telegram und HA
        // (SurveillanceApiHandler.waechterSetzen in EinstellungenApiHandler.nachwirkungen; Zündung an → erst beim Parken).
        Feld waechterAn = new Feld("surveillance.surveillanceEnabled", Feld.Typ.BOOL);
        waechterAn.gruppe = "waechter"; waechterAn.abschnitt = "aufnahme"; waechterAn.reihenfolge = r += 10;
        waechterAn.standard = false; waechterAn.nurLesendExtern = true;   // Kopplungen ohne Besitzer: nur lesen
        l.add(waechterAn);

        Feld trig = new Feld("surveillance.triggerMode", Feld.Typ.AUSWAHL);
        trig.gruppe = "waechter"; trig.abschnitt = "aufnahme"; trig.reihenfolge = r += 10;
        trig.standard = null;   // nicht gesetzt = „nicht gewählt“: bis zur Wahl nur Erschütterung (0.1.9.1)
        trig.bestaetigung = "guardLegal.trigger";
        trig.bestaetigungZeitKey = "surveillance.triggerConsentAt";
        trig.optionen.add(new Feld.Option(TriggerModus.SHOCK, "guardLegal.trigger.a.label"));
        Feld.Option b = new Feld.Option(TriggerModus.AI_EVERYWHERE, "guardLegal.trigger.b.label");
        if (k.land == Laenderprofil.Land.SCHWEIZ) {
            b.gesperrt = true;
            b.gesperrtGrundKey = "guardLegal.trigger.blockedCH";
        }
        trig.optionen.add(b);
        trig.optionen.add(new Feld.Option(TriggerModus.AI_PRIVATE, "guardLegal.trigger.c.label"));
        trig.optionen.add(new Feld.Option(TriggerModus.AUS, "guardLegal.trigger.aus.label"));
        l.add(trig);

        Feld zonen = new Feld("surveillance.privateZones", Feld.Typ.GEOZONE);
        zonen.gruppe = "waechter"; zonen.abschnitt = "aufnahme"; zonen.reihenfolge = r += 10;
        zonen.standard = new JSONArray();
        zonen.maxEintraege = 20;
        zonen.min = 20.0; zonen.max = 500.0; zonen.schritt = 5.0; zonen.einheit = "m";
        zonen.nurWenn = obj("key", "surveillance.triggerMode", "gleich", TriggerModus.AI_PRIVATE);
        l.add(zonen);

        Feld shock = new Feld("surveillance.shockSensitivity", Feld.Typ.AUSWAHL);
        shock.gruppe = "waechter"; shock.abschnitt = "aufnahme"; shock.reihenfolge = r += 10;
        shock.standard = "auto";   // an (mittel), sobald ein Auslöser gewählt ist; Alt-Installation aus
        for (String o : new String[] {"auto", "aus", "niedrig", "mittel", "hoch"}) {
            shock.optionen.add(new Feld.Option(o, "settings.surveillance.shockSensitivity." + o));
        }
        l.add(shock);

        // Aufbewahrung (RECHTSLAGE Nr. 7): empfohlen 72 h, „Behalten“ bis 30 Tage, danach Rückfrage.
        // Nicht gesetzt (Alt-Installation) = 0 = unbegrenzt (nur Speicherplatz); 72 setzt die Einrichtung.
        Feld halten = new Feld("surveillance.clipRetentionHours", Feld.Typ.INT);
        halten.gruppe = "waechter"; halten.abschnitt = "aufnahme"; halten.reihenfolge = r += 10;
        halten.standard = 0; halten.min = 0.0; halten.max = 720.0; halten.schritt = 1.0; halten.einheit = "h";
        halten.nullIstAus = true;
        halten.empfohlen = 72;
        halten.erweitert = true;   // E4 (0.1.44): im Modus „Einfach“ ausgeblendet, unter „Alle Funktionen“
        l.add(halten);

        Feld keep = new Feld("surveillance.keepDays", Feld.Typ.INT);
        keep.gruppe = "waechter"; keep.abschnitt = "aufnahme"; keep.reihenfolge = r += 10;
        keep.standard = 30; keep.min = 1.0; keep.max = 90.0; keep.schritt = 1.0; keep.einheit = "d";
        keep.erweitert = true;   // E4 (0.1.44): im Modus „Einfach“ ausgeblendet, unter „Alle Funktionen“
        l.add(keep);

        // Kamera-Rate im Stand (0.1.9, mit Neubau 2 abgestimmt): nicht gesetzt = Energie-Profil, gesetzt gewinnt.
        // Wo der HAL eine Stufe nachweislich nicht liefert, ist sie gesperrt (Grund im Text).
        for (String name : new String[] {"fpsRuhe", "fpsBewegung"}) {
            Feld f = new Feld("kamera." + name, Feld.Typ.AUSWAHL);
            f.gruppe = "waechter"; f.abschnitt = "aufnahme"; f.reihenfolge = r += 10;
            f.standard = null; f.erweitert = true;
            for (int stufe : Energie.KAMERA_STUFEN) {
                Feld.Option o = new Feld.Option(String.valueOf(stufe), "settings.kamera.fps." + stufe);
                if (k.kameraHalMaxFps > 0 && stufe > k.kameraHalMaxFps + 1) {
                    o.gesperrt = true;
                    o.gesperrtGrundKey = "settings.kamera.fps.gesperrtHal";
                }
                f.optionen.add(o);
            }
            l.add(f);
        }
        // Hilfsthreads der Erkennung (0.1.43.51): 1 spart Rechenzeit, 4 = wie früher, falls es am Auto schlechter ist
        Feld kiThreads = new Feld("surveillance." + at.greenchili.surfmate.ai.KiThreads.SCHALTER, Feld.Typ.AUSWAHL);
        kiThreads.gruppe = "waechter"; kiThreads.abschnitt = "aufnahme"; kiThreads.reihenfolge = r + 5;
        kiThreads.standard = String.valueOf(at.greenchili.surfmate.ai.KiThreads.STANDARD);
        kiThreads.erweitert = true; kiThreads.neustartNoetig = true;
        for (int n : new int[] {at.greenchili.surfmate.ai.KiThreads.STANDARD, at.greenchili.surfmate.ai.KiThreads.FRUEHER}) {
            kiThreads.optionen.add(new Feld.Option(String.valueOf(n), "settings.surveillance.kiThreads." + n));
        }
        l.add(kiThreads);

        // ---------------------------------------------------------------- Wächter: Abschreckung
        Feld disp = new Feld("deterrent.display", Feld.Typ.BOOL);
        disp.gruppe = "waechter"; disp.abschnitt = "abschreckung"; disp.reihenfolge = r += 10;
        disp.standard = false;
        disp.alias = "surveillance.screenDeterrentEnabled";
        disp.zugriff = Feld.standardZugriff("surveillance.screenDeterrentEnabled");
        l.add(disp);

        Feld light = new Feld("deterrent.light", Feld.Typ.BOOL);
        light.gruppe = "waechter"; light.abschnitt = "abschreckung"; light.reihenfolge = r += 10;
        light.standard = false; light.gefahr = true;
        light.alias = "surveillance.deterrentAction";
        light.zugriff = aktionAlias("flash_lights");
        l.add(light);

        Feld horn = new Feld("deterrent.horn", Feld.Typ.BOOL);
        horn.gruppe = "waechter"; horn.abschnitt = "abschreckung"; horn.reihenfolge = r += 10;
        horn.standard = false; horn.gefahr = true; horn.erweitert = true;
        horn.alias = "surveillance.deterrentAction";
        horn.zugriff = aktionAlias("find_car");
        l.add(horn);

        Feld ruhe = new Feld("surveillance.deterrentQuietSeconds", Feld.Typ.INT);
        ruhe.gruppe = "waechter"; ruhe.abschnitt = "abschreckung"; ruhe.reihenfolge = r += 10;
        ruhe.standard = 120; ruhe.min = 30.0; ruhe.max = 1800.0; ruhe.schritt = 10.0; ruhe.einheit = "s";
        ruhe.erweitert = true;   // E4 (0.1.44): im Modus „Einfach“ ausgeblendet, unter „Alle Funktionen“
        l.add(ruhe);

        // ---------------------------------------------------------------- Wächter: Stopp
        double[] v12 = AkkuChemie.v12Standard(k.akkuChemie);
        l.add(zahl("guardStop.enabled", Feld.Typ.BOOL, true, null, null, null, null, r += 10));
        l.add(nullAus(zahl("guardStop.socBelow", Feld.Typ.INT, 20, 0.0, 80.0, 1.0, "%", r += 10)));
        l.add(nullAus(zahl("guardStop.v12Below", Feld.Typ.ZAHL, v12[0], 0.0, 13.5, 0.1, "V", r += 10)));
        l.add(zahl("guardStop.v12Resume", Feld.Typ.ZAHL, v12[1], 11.5, 13.8, 0.1, "V", r += 10));
        l.add(nullAus(zahl("guardStop.maxParkHours", Feld.Typ.INT, 24, 0.0, 720.0, 1.0, "h", r += 10)));
        Feld win = new Feld("guardStop.windows", Feld.Typ.ZEITFENSTER);
        win.standard = new JSONArray(); win.maxEintraege = 7; win.reihenfolge = r += 10;
        win.listeVon = obj("days", "int[1..7]", "from", "HH:MM", "to", "HH:MM");
        stopp(win);
        win.erweitert = true;   // E4 (0.1.44): im Modus „Einfach“ ausgeblendet, unter „Alle Funktionen“
        l.add(win);
        l.add(zahl("guardStop.useQuietZones", Feld.Typ.BOOL, true, null, null, null, null, r += 10));
        l.add(zahl("guardStop.reenable", Feld.Typ.BOOL, true, null, null, null, null, r += 10));
        l.add(zahl("guardStop.notify", Feld.Typ.BOOL, true, null, null, null, null, r += 10));

        // ---------------------------------------------------------------- Auto
        Feld chem = new Feld("auto.akkuChemie", Feld.Typ.AUSWAHL);
        chem.gruppe = "auto"; chem.reihenfolge = 10; chem.standard = AkkuChemie.AUTO; chem.erweitert = true;
        chem.optionen.add(new Feld.Option(AkkuChemie.AUTO, "settings.auto.akkuChemie.auto"));
        chem.optionen.add(new Feld.Option(AkkuChemie.LFP, "settings.auto.akkuChemie.lfp"));
        chem.optionen.add(new Feld.Option(AkkuChemie.BLEI, "settings.auto.akkuChemie.blei"));
        chem.optionen.add(new Feld.Option(AkkuChemie.AGM, "settings.auto.akkuChemie.agm"));
        l.add(chem);

        // 0.1.38.8 Fahrzeug-Aktionen (04.11.2026): außen Sicht-/Hörbares nur als eigene Nutzerwahl. Standard AUS,
        // Einschalten mit Warnsatz, aus der Ferne nur lesbar (Handy-Web: Abschnitt gesperrt). Auslösen nur mit Rückfrage,
        // Prüfung zentral in FahrzeugAktionen (Router).
        int ra = 20;
        for (String f : at.greenchili.surfmate.byd.routing.FahrzeugAktionen.FUNKTIONEN) {
            Feld a = new Feld(at.greenchili.surfmate.byd.routing.FahrzeugAktionen.ABSCHNITT + "." + f, Feld.Typ.BOOL);
            a.gruppe = "auto"; a.abschnitt = "aktionen"; a.reihenfolge = ra += 2; a.standard = false; a.gefahr = true;
            // 0.1.38.8 Integration (Koordination): Einschalten nur am Display oder mit vollem Login, nie über eine Kopplung
            // (auch nicht vom Besitzer-Handy). Ausschalten aus der Ferne läuft eigene Wege (FahrzeugAktionen.allesAus).
            a.nurLesendExtern = true; a.nieExtern = true; a.bestaetigung = "aktionen.hinweis." + f;
            l.add(a);
        }
        // Automatik „Aufsperren beim Annähern“: nur zusammen mit Aufsperren, Warnsatz samt Funk-Verstärker-Risiko
        Feld nah = new Feld(at.greenchili.surfmate.byd.routing.FahrzeugAktionen.ABSCHNITT + "."
                + at.greenchili.surfmate.byd.routing.FahrzeugAktionen.ANNAEHERUNG, Feld.Typ.BOOL);
        nah.gruppe = "auto"; nah.abschnitt = "aktionen"; nah.reihenfolge = ra += 2; nah.standard = false; nah.gefahr = true;
        nah.nurLesendExtern = true; nah.nieExtern = true; nah.bestaetigung = "aktionen.hinweis.annaeherung";
        nah.nurWenn = obj("key", at.greenchili.surfmate.byd.routing.FahrzeugAktionen.ABSCHNITT + "."
                + at.greenchili.surfmate.byd.routing.FahrzeugAktionen.AUFSPERREN, "gleich", true);
        l.add(nah);

        // ---------------------------------------------------------------- System
        Feld id = new Feld("planner.autoId", Feld.Typ.TEXT);
        id.gruppe = "system"; id.reihenfolge = 10; id.nurLesend = true; id.nurLesendExtern = true;
        id.erweitert = true;   // E4 (0.1.44): im Modus „Einfach“ ausgeblendet, unter „Alle Funktionen“
        l.add(id);
        // planner.reserve ist in laden.ankunftSocMin aufgegangen (LADEN_VERTRAG A2, Doppelung).
        // F1 „Reicht es noch?“: Band am Mittelschirm (nur Anzeige) und Ansage (Standard aus, Koordination 21.10.)
        Feld band = new Feld("planner.band", Feld.Typ.BOOL);
        band.gruppe = "system"; band.reihenfolge = 16; band.standard = true;
        l.add(band);
        Feld ansage = new Feld("planner.ansage", Feld.Typ.BOOL);
        ansage.gruppe = "system"; ansage.reihenfolge = 17; ansage.standard = false;
        l.add(ansage);
        // 0.1.39 G5 (Regel A+): Sprachansagen der Panoptes-Führung nur auf Wunsch, Standard aus (Quelle NaviAnsagen).
        // Hörbar im Auto → über Kopplungen nur lesen.
        Feld naviSprache = new Feld(at.greenchili.surfmate.navmap.nav.NaviAnsagen.SCHLUESSEL, Feld.Typ.BOOL);
        naviSprache.gruppe = "system"; naviSprache.reihenfolge = 18;
        naviSprache.standard = at.greenchili.surfmate.navmap.nav.NaviAnsagen.STANDARD;
        naviSprache.nurLesendExtern = true;
        l.add(naviSprache);
        Feld member = new Feld("planner.memberToken", Feld.Typ.GEHEIM);
        member.nieExtern = true;   // 0.1.38.8 harte Ausnahme: nie über eine Kopplung
        member.gruppe = "system"; member.reihenfolge = 20; member.nurLesendExtern = true;
        member.erweitert = true;   // E4 (0.1.44): im Modus „Einfach“ ausgeblendet, unter „Alle Funktionen“
        l.add(member);
        // Community (Regeln teilen + Straßenzustand gemeinsam): Standard aus, ohne Einschalten kein Aufruf.
        Feld comm = new Feld("community.enabled", Feld.Typ.BOOL);
        comm.gruppe = "system"; comm.reihenfolge = 30; comm.standard = false;
        l.add(comm);
        // Blitzer-Warnung beim Fahren: wirkt nur in Österreich (sonst immer aus); Ansage Standard aus.
        Feld blitz = new Feld("speedcam.enabled", Feld.Typ.BOOL);
        blitz.gruppe = "system"; blitz.reihenfolge = 40; blitz.standard = false;
        // Nutzung während der Fahrt ist in mehreren Ländern verboten (DE § 23 Abs. 1c StVO, CH, FR …) – Hinweis
        // vor dem Einschalten; Text liefert das Web unter speedcam.rechtshinweis.*
        blitz.bestaetigung = "speedcam.rechtshinweis";
        l.add(blitz);
        // 0.1.9.1: Ton aus | hinweiston | ansage (speedcam.ansage geht darin auf; Bestand ansage=true wirkt als ansage).
        // Nur sichtbar mit eingeschaltetem Blitzer; dessen Rechtshinweis deckt den Ton mit ab.
        Feld blitzTon = new Feld("speedcam.ton", Feld.Typ.AUSWAHL);
        blitzTon.gruppe = "system"; blitzTon.reihenfolge = 41; blitzTon.standard = "aus";
        for (String o : new String[] {"aus", "hinweiston", "ansage"}) {
            blitzTon.optionen.add(new Feld.Option(o, "settings.speedcam.ton." + o));
        }
        blitzTon.nurWenn = obj("key", "speedcam.enabled", "gleich", true);
        l.add(blitzTon);
        // Datenschutz Regel Nr. 2: Telegram-Parknachricht enthält die Position. Bestand bleibt (Standard wie bisher an),
        // neue Einrichtungen setzen sie aus (OnboardingHost). Verborgen: die Telegram-Seite hat eigene Schalter.
        Feld park = new Feld("telegram.parkingMessages", Feld.Typ.BOOL);
        park.gruppe = "system"; park.reihenfolge = 70; park.standard = true; park.verborgen = true;
        park.nurLesendExtern = true;
        l.add(park);
        // 0.1.21: Telegram „zurück am Auto“ beim Einschalten nach einer Parkzeit (ohne Ort). Standard aus.
        Feld zurueck = new Feld("telegram.zurueckAmAuto", Feld.Typ.BOOL);
        zurueck.gruppe = "system"; zurueck.reihenfolge = 71; zurueck.standard = false; zurueck.nurLesendExtern = true;
        l.add(zurueck);
        // 03.11.2026 Abschaltbericht (Projektinhaber freigegeben): beim Abstellen Fahrt, Akku, Reichweite, 12 V, Wächter,
        // Schloss – ohne Ort. Standard an; wirkt nur mit eingerichtetem Telegram. Rangierfahrten zählen nicht.
        Feld abschalt = new Feld("telegram.abschaltBericht", Feld.Typ.BOOL);
        abschalt.gruppe = "system"; abschalt.reihenfolge = 72; abschalt.standard = true; abschalt.nurLesendExtern = true;
        l.add(abschalt);
        Feld abschaltM = new Feld("telegram.abschaltBerichtMinMeter", Feld.Typ.INT);
        abschaltM.gruppe = "system"; abschaltM.reihenfolge = 73; abschaltM.erweitert = true; abschaltM.nurLesendExtern = true;
        abschaltM.standard = 300; abschaltM.min = 0.0; abschaltM.max = 5000.0; abschaltM.schritt = 50.0; abschaltM.einheit = "m";
        abschaltM.nurWenn = obj("key", "telegram.abschaltBericht", "gleich", true);
        l.add(abschaltM);
        Feld abschaltMin = new Feld("telegram.abschaltBerichtMinMinuten", Feld.Typ.INT);
        abschaltMin.gruppe = "system"; abschaltMin.reihenfolge = 74; abschaltMin.erweitert = true;
        abschaltMin.nurLesendExtern = true;
        abschaltMin.standard = 2; abschaltMin.min = 0.0; abschaltMin.max = 30.0; abschaltMin.schritt = 1.0;
        abschaltMin.einheit = "min";
        abschaltMin.nurWenn = obj("key", "telegram.abschaltBericht", "gleich", true);
        l.add(abschaltMin);
        // 0.1.22 Gewohnheiten (GEWOHNHEITEN_KONZEPT §2): merkt sich NUR im Auto, was der Nutzer oft gleich macht. Regel 2:
        // Standard aus bis zur Antwort im Einrichten (Schritt extra_gewohnheiten, dort „Ja“ vorgewählt); Bestand erst nach
        // der Frage. Nie an einen Server. „Alles vergessen“ löscht Log und abgelehnte Gewohnheiten.
        // Weckwort-Messung Stufe 1 (nur Messbaustein): erlaubt, die Messung am Autobildschirm zu starten. Standard AUS,
        // aus der Ferne nur lesbar; einschalten startet nichts. Kein Audio wird gespeichert oder gesendet, nur Zahlen.
        Feld weckMess = new Feld(at.greenchili.surfmate.weckwort.WeckwortMessRegeln.SCHALTER, Feld.Typ.BOOL);
        weckMess.gruppe = "system"; weckMess.reihenfolge = 78; weckMess.standard = false;
        weckMess.erweitert = true; weckMess.nurLesendExtern = true;
        l.add(weckMess);
        // 0.1.44 (P2) Sprachbefehle ohne eigenen KI-Schlüssel: feste Kommandos offline (Vosk), Standard AUS, aus der Ferne nur
        // lesbar. Mikrofon nur mit Android-Erlaubnis; Fahrzeugbefehle nur nach Rückfrage; nichts wird aufgenommen.
        Feld sprBef = new Feld(at.greenchili.surfmate.sprache.SprachBefehle.SCHALTER, Feld.Typ.BOOL);
        sprBef.gruppe = "system"; sprBef.reihenfolge = 79; sprBef.standard = false; sprBef.nurLesendExtern = true;
        l.add(sprBef);
        Feld sprWeck = new Feld(at.greenchili.surfmate.sprache.SprachBefehle.SCHALTER_WECKWORT, Feld.Typ.BOOL);
        sprWeck.gruppe = "system"; sprWeck.reihenfolge = 82; sprWeck.standard = false; sprWeck.nurLesendExtern = true;
        sprWeck.erweitert = true;
        sprWeck.nurWenn = obj("key", at.greenchili.surfmate.sprache.SprachBefehle.SCHALTER, "gleich", true);
        l.add(sprWeck);
        Feld gew = new Feld("gewohnheiten.an", Feld.Typ.BOOL);
        gew.gruppe = "system"; gew.reihenfolge = 75; gew.standard = false; gew.nurLesendExtern = true;
        l.add(gew);
        Feld gewTage = new Feld("gewohnheiten.aufbewahrungTage", Feld.Typ.INT);
        gewTage.gruppe = "system"; gewTage.reihenfolge = 76; gewTage.erweitert = true; gewTage.nurLesendExtern = true;
        gewTage.standard = at.greenchili.surfmate.gewohnheiten.GewohnheitsLog.AUFBEWAHRUNG_TAGE;
        gewTage.min = (double) at.greenchili.surfmate.gewohnheiten.GewohnheitsLog.TAGE_MIN;
        gewTage.max = (double) at.greenchili.surfmate.gewohnheiten.GewohnheitsLog.TAGE_MAX;
        gewTage.schritt = 1.0; gewTage.einheit = "d";
        gewTage.nurWenn = obj("key", "gewohnheiten.an", "gleich", true);
        l.add(gewTage);
        Feld gewVergessen = new Feld("gewohnheiten.vergessen", Feld.Typ.AUSWAHL);
        gewVergessen.gruppe = "system"; gewVergessen.reihenfolge = 77; gewVergessen.standard = "behalten";
        gewVergessen.nurLesendExtern = true;
        gewVergessen.optionen.add(new Feld.Option("behalten", "settings.gewohnheiten.vergessen.behalten"));
        gewVergessen.optionen.add(new Feld.Option("loeschen", "settings.gewohnheiten.vergessen.loeschen"));
        gewVergessen.zugriff = gewohnheitenVergessen();
        l.add(gewVergessen);
        // Datenschutz Regel Nr. 2: Wetter über Open-Meteo nur mit Einwilligung (Position grob, ≈ 1 km)
        Feld wetter = new Feld("wetter.online", Feld.Typ.BOOL);
        wetter.gruppe = "system"; wetter.reihenfolge = 60; wetter.standard = false; wetter.nurLesendExtern = true;
        l.add(wetter);
        // Darstellung am Display (Neubau 2, 0.1.9): „leicht“ spart Grafiklast im Auto (2D-Karte, keine
        // Dauer-Animationen …). Gilt nur fürs Display; Handy/PC zeigen lokal immer „voll“.
        // E4 (0.1.44, 13.11.): Umfang der App. „einfach“ zeigt nur die nötigen Reiter und Felder (erweitert = aus),
        // „alle“ alles. Festgeschrieben beim ersten Start (PreferencesManager): Neuinstallation „einfach“, Bestand „alle“ –
        // nie still umschalten. Fehlt der Wert, gilt „alle“ (nichts verschwindet). Suche und Direktlinks finden immer alles.
        Feld umfang = new Feld(UMFANG, Feld.Typ.AUSWAHL);
        umfang.gruppe = "system"; umfang.reihenfolge = 1; umfang.standard = UMFANG_ALLE;
        umfang.optionen.add(new Feld.Option(UMFANG_EINFACH, "settings.anzeige.umfang.einfach"));
        umfang.optionen.add(new Feld.Option(UMFANG_ALLE, "settings.anzeige.umfang.alle"));
        l.add(umfang);
        Feld darst = new Feld("anzeige.darstellung", Feld.Typ.AUSWAHL);
        darst.gruppe = "system"; darst.reihenfolge = 5; darst.standard = "leicht";
        // 0.1.38.7: vom PC/Handy aus änderbar (Login und Recht „web“ wie bei allen Einstellungen); gilt für das Auto-Display
        darst.optionen.add(new Feld.Option("leicht", "settings.anzeige.darstellung.leicht"));
        darst.optionen.add(new Feld.Option("voll", "settings.anzeige.darstellung.voll"));
        l.add(darst);
        // Hell/Dunkel für das Auto-Display (0.1.38.7): auto = die Wahl in den Android-Einstellungen der App gilt, dark/light
        // setzt der Kern (auch vom PC/Handy aus). Das Display fragt kurz nach und übernimmt ohne Neuladen.
        Feld thema = new Feld("anzeige.thema", Feld.Typ.AUSWAHL);
        thema.gruppe = "system"; thema.reihenfolge = 5; thema.standard = "auto";
        thema.optionen.add(new Feld.Option("auto", "settings.anzeige.thema.auto"));
        thema.optionen.add(new Feld.Option("dark", "settings.anzeige.thema.dark"));
        thema.optionen.add(new Feld.Option("light", "settings.anzeige.thema.light"));
        l.add(thema);
        // 0.1.43.6: Aussehen der Weboberfläche (Auto, PC, Handy). Nur CSS-Variablen/Klasse an <html>, keine Funktion ändert sich.
        Feld stil = new Feld(STIL, Feld.Typ.AUSWAHL);
        stil.gruppe = "system"; stil.reihenfolge = 5; stil.standard = STIL_PANOPTES;
        stil.optionen.add(new Feld.Option(STIL_PANOPTES, "settings.anzeige.stil.panoptes"));
        stil.optionen.add(new Feld.Option(STIL_LAUNCHER, "settings.anzeige.stil.launcher"));
        l.add(stil);
        // Befehle-Ansicht (Seite Steuerung): automatisch = je nach Bildschirmbreite (Handy Kacheln, sonst Auto), sonst fest.
        Feld befAns = new Feld("anzeige.befehleAnsicht", Feld.Typ.AUSWAHL);
        befAns.gruppe = "system"; befAns.reihenfolge = 5; befAns.standard = "automatisch";
        befAns.optionen.add(new Feld.Option("automatisch", "settings.anzeige.befehleAnsicht.automatisch"));
        befAns.optionen.add(new Feld.Option("auto", "settings.anzeige.befehleAnsicht.auto"));
        befAns.optionen.add(new Feld.Option("kacheln", "settings.anzeige.befehleAnsicht.kacheln"));
        befAns.erweitert = true;   // E4 (0.1.44): im Modus „Einfach“ ausgeblendet, unter „Alle Funktionen“
        l.add(befAns);
        // Fahrzeugseite: einfach (nur Bedienung) oder 3D (laedt die 3D-Ansicht, kostet am Display Leistung).
        Feld fzAns = new Feld("anzeige.fahrzeugAnsicht", Feld.Typ.AUSWAHL);
        fzAns.gruppe = "system"; fzAns.reihenfolge = 5; fzAns.standard = "lite";
        fzAns.optionen.add(new Feld.Option("lite", "settings.anzeige.fahrzeugAnsicht.lite"));
        fzAns.optionen.add(new Feld.Option("immersive", "settings.anzeige.fahrzeugAnsicht.immersive"));
        fzAns.erweitert = true;   // E4 (0.1.44): im Modus „Einfach“ ausgeblendet, unter „Alle Funktionen“
        l.add(fzAns);
        // Startseite: dieselben Widgets, je nach Einsatz anders geordnet. Am Auto dauerhaft im Kern;
        // Handy/PC verwenden browserlokal denselben Katalog der vier Werte.
        Feld startAnsicht = new Feld("anzeige.startAnsicht", Feld.Typ.AUSWAHL);
        startAnsicht.gruppe = "system"; startAnsicht.reihenfolge = 5; startAnsicht.standard = "panoptes";
        startAnsicht.optionen.add(new Feld.Option("panoptes", "settings.anzeige.startAnsicht.panoptes"));
        startAnsicht.optionen.add(new Feld.Option("fahren", "settings.anzeige.startAnsicht.fahren"));
        startAnsicht.optionen.add(new Feld.Option("fahrzeug", "settings.anzeige.startAnsicht.fahrzeug"));
        startAnsicht.optionen.add(new Feld.Option("kompakt", "settings.anzeige.startAnsicht.kompakt"));
        startAnsicht.optionen.add(new Feld.Option("cockpit", "settings.anzeige.startAnsicht.cockpit"));
        startAnsicht.erweitert = true;   // E4 (0.1.44): im Modus „Einfach“ ausgeblendet, unter „Alle Funktionen“
        l.add(startAnsicht);
        // Panoptes Launcher (eigene APK): Video-Hintergrund. Standard aus; der Launcher spielt ihn nur in Gang P.
        Feld launcherVideo = new Feld("anzeige.launcherVideo", Feld.Typ.BOOL);
        launcherVideo.gruppe = "system"; launcherVideo.reihenfolge = 8; launcherVideo.standard = false;
        launcherVideo.nurLesendExtern = true;
        l.add(launcherVideo);
        // Band am Display (Blitzer, „Reicht es noch?“), 0.1.9.1 nach Alfreds Fahrt: Standard groß und oben Mitte
        Feld bandG = new Feld("anzeige.bandGroesse", Feld.Typ.AUSWAHL);
        bandG.gruppe = "system"; bandG.reihenfolge = 6; bandG.standard = "gross";
        bandG.optionen.add(new Feld.Option("normal", "settings.anzeige.bandGroesse.normal"));
        bandG.optionen.add(new Feld.Option("gross", "settings.anzeige.bandGroesse.gross"));
        bandG.erweitert = true;   // E4 (0.1.44): im Modus „Einfach“ ausgeblendet, unter „Alle Funktionen“
        l.add(bandG);
        Feld bandP = new Feld("anzeige.bandPosition", Feld.Typ.AUSWAHL);
        bandP.gruppe = "system"; bandP.reihenfolge = 7; bandP.standard = "oben_mitte";
        bandP.optionen.add(new Feld.Option("oben_rechts", "settings.anzeige.bandPosition.oben_rechts"));
        bandP.optionen.add(new Feld.Option("oben_mitte", "settings.anzeige.bandPosition.oben_mitte"));
        bandP.erweitert = true;   // E4 (0.1.44): im Modus „Einfach“ ausgeblendet, unter „Alle Funktionen“
        l.add(bandP);
        // Unterwegs-Hilfe (F1, Koordination 0.1.9): eigener Schalter, holt beim Fahren die geplante Route vom
        // Planer. Neue Installation aus; Bestand mit Planer-Schlüssel wird beim ersten Start „an“ festgeschrieben.
        Feld unterwegs = new Feld("planner.unterwegs", Feld.Typ.BOOL);
        unterwegs.gruppe = "datenschutz"; unterwegs.reihenfolge = 15; unterwegs.standard = false;
        unterwegs.nurLesendExtern = true;
        l.add(unterwegs);
        // 0.1.16 Planer §17: Neuplanung unterwegs – Route, Position (~100 m) und Akku alle 10 min an plan-abweichung
        // (zustandslos). Eigene Einwilligung, Standard aus, nur sichtbar mit Unterwegs-Hilfe.
        Feld abweichung = new Feld("planner.abweichung", Feld.Typ.BOOL);
        abweichung.gruppe = "datenschutz"; abweichung.reihenfolge = 16; abweichung.standard = false;
        abweichung.nurLesendExtern = true;
        abweichung.nurWenn = obj("key", "planner.unterwegs", "gleich", true);
        l.add(abweichung);
        // Vertrag 9 (Planer, 0.1.9): Zustand an den Routenplaner senden – Regel 2, Standard AUS, Einwilligung
        // beim Einschalten (Text planer.zustandEinwilligung.*). Ausschalten löscht am Server.
        Feld zust = new Feld("planner.zustandSenden", Feld.Typ.BOOL);
        zust.gruppe = "datenschutz"; zust.reihenfolge = 20; zust.standard = false;
        zust.nurLesendExtern = true; zust.bestaetigung = "planer.zustandEinwilligung";
        l.add(zust);
        // Vertrag 9, Nachtrag Position (0.1.9): EIGENE Einwilligung, Standard AUS; nur zusammen mit dem Zustand.
        Feld pos = new Feld("planner.positionSenden", Feld.Typ.BOOL);
        pos.gruppe = "datenschutz"; pos.reihenfolge = 21; pos.standard = false;
        pos.nurLesendExtern = true; pos.bestaetigung = "planer.positionEinwilligung";
        l.add(pos);
        // LADEN_VERTRAG A7 (Planer §14): Lade-Vorlieben für /ev/ im Browser, EIGENE Einwilligung, Standard AUS;
        // nur zusammen mit dem Zustand, beim Planer nur im RAM (bis 24 h). Ausschalten löscht sofort.
        Feld vorl = new Feld("planner.vorliebenSenden", Feld.Typ.BOOL);
        vorl.gruppe = "datenschutz"; vorl.reihenfolge = 22; vorl.standard = false;
        vorl.nurLesendExtern = true; vorl.bestaetigung = "planer.vorliebenEinwilligung";
        l.add(vorl);
        // Rundgang 08.12. V-1: Verbrauchsfaktor lernen und an den Planer senden (planer/FaktorLernen). EIGENE
        // Einwilligung, Standard AUS; Fahrten bleiben im Auto, zum Planer geht nur der fertige Faktor.
        Feld faktor = new Feld("planner.faktorSenden", Feld.Typ.BOOL);
        faktor.gruppe = "datenschutz"; faktor.reihenfolge = 23; faktor.standard = false;
        faktor.nurLesendExtern = true; faktor.bestaetigung = "planer.faktorEinwilligung";
        // 0.1.43.40 Autowerte (AUTOWERTE_VERTRAG §3): derselbe Schalter, Text nennt jetzt auch Akku, Akku-Gesundheit,
        // Temperatur und fahrt-kennzahlen. Wer mit dem neuen Text einschaltet, hat den Satz gesehen
        // (planer/AutowerteWahl.aktiv); ein schon vorher eingeschaltetes Auto fragt einmal per Hinweis-Karte.
        faktor.bestaetigungZeitKey = "planner.faktorBestaetigtAm";
        l.add(faktor);
        // 0.1.17 „Anonym mitzählen“ (27.10.2026): Standard AUS, Frage im Einrichten („Daten teilen“).
        // Einmal am Tag nur Zufallskennung + Version (analytics/Mitzaehlen). Kennung neu/löschen über kennungAktion.
        // 0.1.31: Einschalten nur mit dem Text, der Modell und DiLink nennt; alte Zustimmungen gelten dafür nicht.
        Feld zaehlen = new Feld("zaehlen.an", Feld.Typ.BOOL);
        zaehlen.gruppe = "datenschutz"; zaehlen.reihenfolge = 30; zaehlen.standard = false;
        zaehlen.nurLesendExtern = true; zaehlen.bestaetigung = "planer.zaehlenEinwilligung";
        zaehlen.bestaetigungZeitKey = "zaehlen.zustimmungAm";
        zaehlen.zugriff = at.greenchili.surfmate.analytics.Mitzaehlen.anZugriff();
        l.add(zaehlen);
        Feld kennung = new Feld("zaehlen.kennung", Feld.Typ.TEXT);
        kennung.gruppe = "datenschutz"; kennung.reihenfolge = 31; kennung.nurLesend = true; kennung.nurLesendExtern = true;
        kennung.erweitert = true;   // E4 (0.1.44): im Modus „Einfach“ ausgeblendet, unter „Alle Funktionen“
        l.add(kennung);
        Feld kennungAktion = new Feld("zaehlen.kennungAktion", Feld.Typ.AUSWAHL);
        kennungAktion.gruppe = "datenschutz"; kennungAktion.reihenfolge = 32; kennungAktion.standard = "behalten";
        kennungAktion.nurLesendExtern = true;
        kennungAktion.optionen.add(new Feld.Option("behalten", "settings.zaehlen.kennungAktion.behalten"));
        kennungAktion.optionen.add(new Feld.Option("neu", "settings.zaehlen.kennungAktion.neu"));
        kennungAktion.optionen.add(new Feld.Option("loeschen", "settings.zaehlen.kennungAktion.loeschen"));
        kennungAktion.zugriff = kennungAktion();
        kennungAktion.erweitert = true;   // E4 (0.1.44): im Modus „Einfach“ ausgeblendet, unter „Alle Funktionen“
        l.add(kennungAktion);
        Feld zaehlenUrl = new Feld("zaehlen.url", Feld.Typ.TEXT);
        zaehlenUrl.nieExtern = true;   // 0.1.38.8 harte Ausnahme: nie über eine Kopplung
        zaehlenUrl.gruppe = "datenschutz"; zaehlenUrl.reihenfolge = 33; zaehlenUrl.erweitert = true;
        zaehlenUrl.nurLesendExtern = true; zaehlenUrl.standard = at.greenchili.surfmate.analytics.Mitzaehlen.STANDARD_URL;
        l.add(zaehlenUrl);
        // 0.1.19 „Ladekurve anonym teilen“ (Regel 2): Standard AUS, Frage im Einrichten („Daten teilen“). Höchstens 1×/Tag
        // je Modell SoC-Bänder + Median-kW + Anzahl, ohne Ort/Zeit/VIN/Konto (ladekurve/LadekurveTeilen). Aus = löschen.
        Feld kurve = new Feld("ladekurve.teilen", Feld.Typ.BOOL);
        kurve.gruppe = "datenschutz"; kurve.reihenfolge = 34; kurve.standard = false;
        kurve.nurLesendExtern = true; kurve.bestaetigung = "planer.ladekurveEinwilligung";
        l.add(kurve);
        Feld kurveKennung = new Feld("ladekurve.kennung", Feld.Typ.TEXT);
        kurveKennung.gruppe = "datenschutz"; kurveKennung.reihenfolge = 35; kurveKennung.nurLesend = true;
        kurveKennung.nurLesendExtern = true;
        kurveKennung.erweitert = true;   // E4 (0.1.44): im Modus „Einfach“ ausgeblendet, unter „Alle Funktionen“
        l.add(kurveKennung);
        Feld kurveUrl = new Feld("ladekurve.url", Feld.Typ.TEXT);
        kurveUrl.nieExtern = true;   // 0.1.38.8 harte Ausnahme: nie über eine Kopplung
        kurveUrl.gruppe = "datenschutz"; kurveUrl.reihenfolge = 36; kurveUrl.erweitert = true;
        kurveUrl.nurLesendExtern = true; kurveUrl.standard = at.greenchili.surfmate.ladekurve.LadekurveTeilen.STANDARD_URL;
        l.add(kurveUrl);
        // Datenschutz Regel Nr. 2: Kartenquelle wählt der Nutzer (Web kartenquelle.js + native Karte).
        // Nicht gesetzt = keine (auch Bestand), kein stiller Rückfall auf einen anderen Anbieter.
        Feld karte = new Feld("karte.quelle", Feld.Typ.AUSWAHL);
        karte.gruppe = "datenschutz"; karte.reihenfolge = 10; karte.standard = Kartenquelle.KEINE;
        karte.nurLesendExtern = true;
        karte.titelKey = "kartenquelle.karte_titel";
        karte.optionen.add(new Feld.Option(Kartenquelle.COMMUNITY, "kartenquelle.q_community"));
        karte.optionen.add(new Feld.Option(Kartenquelle.OSM, "kartenquelle.q_osm"));
        karte.optionen.add(new Feld.Option(Kartenquelle.KEINE, "kartenquelle.q_keine"));
        l.add(karte);
        // 0.1.32.1 Regel Nr. 2: Kartensuche fragt fremde Dienste; bisher ohne Schalter, Standard wie bisher an
        Feld suche = new Feld("karte.sucheInternet", Feld.Typ.BOOL);
        suche.gruppe = "datenschutz"; suche.reihenfolge = 11; suche.standard = true;
        suche.nurLesendExtern = true;
        l.add(suche);
        // Energie (ENERGIE_INTERVALLE.md): Profil + Einzelwerte; nicht gesetzt = normal (bisheriges Verhalten)
        Feld prof = new Feld("energie.profil", Feld.Typ.AUSWAHL);
        prof.gruppe = "energie"; prof.reihenfolge = 10; prof.standard = Energie.NORMAL; prof.empfohlen = Energie.SPARSAM;
        prof.optionen.add(new Feld.Option(Energie.NORMAL, "settings.energie.profil.normal"));
        prof.optionen.add(new Feld.Option(Energie.SPARSAM, "settings.energie.profil.sparsam"));
        prof.optionen.add(new Feld.Option(Energie.MINIMAL, "settings.energie.profil.minimal"));
        prof.erweitert = true;   // E4 (0.1.44): im Modus „Einfach“ ausgeblendet, unter „Alle Funktionen“
        l.add(prof);
        Feld gps = new Feld("energie.gpsStandSekunden", Feld.Typ.INT);
        gps.gruppe = "energie"; gps.reihenfolge = 20; gps.standard = null; gps.min = 1.0; gps.max = 60.0;
        gps.schritt = 1.0; gps.einheit = "s"; gps.erweitert = true;
        l.add(gps);
        Feld weck = new Feld("energie.weckMinuten", Feld.Typ.INT);
        weck.gruppe = "energie"; weck.reihenfolge = 30; weck.standard = null; weck.min = 5.0; weck.max = 10.0;
        weck.schritt = 1.0; weck.einheit = "min"; weck.erweitert = true;
        l.add(weck);
        Feld parkLesen = new Feld("energie.parkLeseSekunden", Feld.Typ.INT);
        parkLesen.gruppe = "energie"; parkLesen.reihenfolge = 40; parkLesen.standard = 90; parkLesen.min = 90.0; parkLesen.max = 180.0;
        parkLesen.schritt = 10.0; parkLesen.einheit = "s"; parkLesen.erweitert = true;
        l.add(parkLesen);
        // 0.1.43.51: Auto ist dort dann nicht erreichbar, deshalb ab Werk aus und nicht über eine Kopplung schaltbar
        Feld ruheSchlaf = new Feld("energie." + at.greenchili.surfmate.power.StandWachBedarf.SCHLAF_SCHALTER, Feld.Typ.BOOL);
        ruheSchlaf.gruppe = "energie"; ruheSchlaf.reihenfolge = 50; ruheSchlaf.standard = false;
        ruheSchlaf.erweitert = true; ruheSchlaf.nurLesendExtern = true;
        l.add(ruheSchlaf);
        // Kamera im Stand ausruhen (Opt-in, Standard aus; Totwinkel = Sicherheit). Nur DiLink 3: auf DiLink 4/5
        // hält der Code die Kamera ohnehin dauerhaft offen, dort ausgeblendet (wirkungslos).
        Feld parkFrei = new Feld("kamera.parkFreigeben", Feld.Typ.BOOL);
        parkFrei.gruppe = "waechter"; parkFrei.abschnitt = "aufnahme"; parkFrei.reihenfolge = r += 10;
        parkFrei.standard = false;
        parkFrei.verborgen = k.kameraDauerhaft;
        l.add(parkFrei);
        // 0.1.43.51 Warnungen am geparkten Auto: Stoß und „offen gelassen“ ab Werk an; die übrigen aus.
        // Eigene Reihenfolge, damit sich die übrigen Felder nicht verschieben. Aus der Ferne nur lesbar.
        int rw = 900;
        for (String w : new String[] {at.greenchili.surfmate.surveillance.WarnungenKonfig.STOSS,
                at.greenchili.surfmate.surveillance.WarnungenKonfig.OFFEN_GELASSEN,
                at.greenchili.surfmate.surveillance.WarnungenKonfig.AUFGESPERRT,
                at.greenchili.surfmate.surveillance.WarnungenKonfig.FREMDFAHRT,
                at.greenchili.surfmate.surveillance.WarnungenKonfig.ABSCHLEPPEN}) {
            Feld warn = new Feld(at.greenchili.surfmate.surveillance.WarnungenKonfig.ABSCHNITT + "." + w, Feld.Typ.BOOL);
            warn.gruppe = "waechter"; warn.abschnitt = "warnungen"; warn.reihenfolge = rw += 10;
            warn.standard = at.greenchili.surfmate.surveillance.WarnungenKonfig.standard(w);
            warn.nurLesendExtern = true;
            l.add(warn);
        }
        // 0.1.43.30 USB-Webcam zusätzlich zu den Fahrzeugkameras: ab Werk aus. Aus = kein USB-Empfänger, keine Rückfrage,
        // keine Last. An = beim Anstecken Rückfrage zur USB-Berechtigung, Bild nur, solange jemand zuschaut.
        Feld webcam = new Feld("webcam.aktiv", Feld.Typ.BOOL);
        webcam.gruppe = "waechter"; webcam.abschnitt = "webcam"; webcam.reihenfolge = r += 10;
        webcam.standard = false;
        l.add(webcam);
        Feld webcamAufl = new Feld("webcam.aufloesung", Feld.Typ.AUSWAHL);
        webcamAufl.gruppe = "waechter"; webcamAufl.abschnitt = "webcam"; webcamAufl.reihenfolge = r += 10;
        webcamAufl.standard = "niedrig";
        for (String o : new String[] {"niedrig", "mittel", "hoch"}) {
            webcamAufl.optionen.add(new Feld.Option(o, "settings.webcam.aufloesung." + o));
        }
        l.add(webcamAufl);
        // Panoptes Launcher als Standard-Startbildschirm (0.1.38.7): Opt-in, Standard aus. Der Wächter im Daemon
        // (launcher.HomeWaechter) setzt bei Totmann/Absturz/Schalter aus den BYD-Startbildschirm wieder ein.
        Feld startbild = new Feld("launcher.startbildschirm", Feld.Typ.BOOL);
        startbild.gruppe = "system"; startbild.reihenfolge = 86; startbild.standard = false;
        l.add(startbild);
        // 0.1.44 (P3): leise Warnung im Launcher beim Überschreiten eines belegten Tempolimits (nur Anzeige, kein Ton).
        // Ab Werk aus; über eine Kopplung nur lesen.
        Feld tempoWarn = new Feld("launcher.tempoWarnung", Feld.Typ.BOOL);
        tempoWarn.gruppe = "system"; tempoWarn.reihenfolge = 87; tempoWarn.standard = false; tempoWarn.nurLesendExtern = true;
        l.add(tempoWarn);
        // 0.1.36 Log-Archiv (03.11.: Logs dürfen auch bei Updates nicht überschrieben werden): je Art höchstens
        // so viele Tage und MB, älteste zuerst; bei wenig freiem Platz enger (logging.LogArchiv).
        Feld logTage = new Feld("logs.tage", Feld.Typ.INT);
        logTage.gruppe = "system"; logTage.reihenfolge = 80; logTage.standard = at.greenchili.surfmate.logging.LogArchiv.STANDARD_TAGE;
        logTage.min = (double) at.greenchili.surfmate.logging.LogArchiv.MIN_TAGE;
        logTage.max = (double) at.greenchili.surfmate.logging.LogArchiv.MAX_TAGE;
        logTage.schritt = 1.0; logTage.erweitert = true;
        l.add(logTage);
        // 0.1.39 PC über die Brücke (PLAN_BRUECKE_PC_0139): Zugang, also Standard AUS und nie über eine Kopplung
        // (Regel Nr. 2, harte Grenze). Aus = alle PC-Kopplungen widerrufen (EinstellungenApiHandler.nachwirkungen).
        Feld pcAn = new Feld(at.greenchili.surfmate.auth.PcZugang.SCHALTER, Feld.Typ.BOOL);
        pcAn.gruppe = "system"; pcAn.reihenfolge = 90; pcAn.standard = false;
        pcAn.nieExtern = true; pcAn.nurLesendExtern = true;
        // 0.1.38.9 schlafend: nicht in der Oberfläche, bis Server und Handy-Teil live sind (Freischaltung 0.1.39)
        pcAn.verborgen = true;
        l.add(pcAn);
        Feld pcMb = new Feld(at.greenchili.surfmate.auth.PcZugang.TAGES_MB_SCHLUESSEL, Feld.Typ.INT);
        pcMb.gruppe = "system"; pcMb.reihenfolge = 91; pcMb.standard = at.greenchili.surfmate.auth.PcZugang.TAGES_MB;
        pcMb.min = (double) at.greenchili.surfmate.auth.PcZugang.TAGES_MB_MIN;
        pcMb.max = (double) at.greenchili.surfmate.auth.PcZugang.TAGES_MB_MAX;
        pcMb.schritt = 10.0; pcMb.einheit = "MB"; pcMb.erweitert = true;
        pcMb.nieExtern = true; pcMb.nurLesendExtern = true;
        pcMb.verborgen = true;
        pcMb.nurWenn = obj("key", at.greenchili.surfmate.auth.PcZugang.SCHALTER, "gleich", true);
        l.add(pcMb);
        Feld logMb = new Feld("logs.mb", Feld.Typ.INT);
        logMb.gruppe = "system"; logMb.reihenfolge = 81; logMb.standard = at.greenchili.surfmate.logging.LogArchiv.STANDARD_MB;
        logMb.min = (double) at.greenchili.surfmate.logging.LogArchiv.MIN_MB;
        logMb.max = (double) at.greenchili.surfmate.logging.LogArchiv.MAX_MB;
        logMb.schritt = 5.0; logMb.einheit = "MB"; logMb.erweitert = true;
        l.add(logMb);
        // In-App-Updater (NEUBAU2 §1): Kanal stabil/test, Modus melden/korrekturen/automatisch (Standard melden =
        // Bestand ohne Wert; neue Einrichtungen bekommen ab 0.1.38.6 „korrekturen“, siehe EinrichtungApiHandler)
        Feld kanal = new Feld("update.kanal", Feld.Typ.AUSWAHL);
        kanal.nieExtern = true;   // 0.1.38.8 harte Ausnahme: nie über eine Kopplung
        kanal.gruppe = "update"; kanal.reihenfolge = 10; kanal.standard = "stabil";
        kanal.optionen.add(new Feld.Option("stabil", "settings.update.kanal.stabil"));
        kanal.optionen.add(new Feld.Option("test", "settings.update.kanal.test"));
        l.add(kanal);
        Feld modus = new Feld("update.modus", Feld.Typ.AUSWAHL);
        modus.gruppe = "update"; modus.reihenfolge = 20; modus.standard = "melden";
        modus.optionen.add(new Feld.Option("melden", "settings.update.modus.melden"));
        modus.optionen.add(new Feld.Option("korrekturen", "settings.update.modus.korrekturen"));
        modus.optionen.add(new Feld.Option("automatisch", "settings.update.modus.automatisch"));
        l.add(modus);
        campingFelder(l, k);
        tiermodusFelder(l);
        // Prüfen alle 6 h bei GitHub: nicht gesetzt = Bestand = an; die Ersteinrichtung fragt ohne Vorauswahl
        Feld pruefen = new Feld("update.pruefen", Feld.Typ.BOOL);
        pruefen.gruppe = "update"; pruefen.reihenfolge = 5; pruefen.standard = true;
        l.add(pruefen);
        // 0.1.31: Karte am Display bei neuer Version, nur im Stand (appupdate.UpdateHinweis); aus = nur noch Abzeichen
        Feld hinweis = new Feld("update.hinweis", Feld.Typ.BOOL);
        hinweis.gruppe = "update"; hinweis.reihenfolge = 25; hinweis.standard = true;
        hinweis.erweitert = true;   // E4 (0.1.44): im Modus „Einfach“ ausgeblendet, unter „Alle Funktionen“
        l.add(hinweis);
        // Projektinhaber 21.10.: viele Autos haben nur die SIM → Mobilfunk Standard an; aus = nur im WLAN laden
        Feld mobil = new Feld("update.mobilfunk", Feld.Typ.BOOL);
        mobil.gruppe = "update"; mobil.reihenfolge = 30; mobil.standard = true;
        l.add(mobil);
        // Update-Quelle (0.1.15): Standard öffentliches Repo ohne Token; „eigen“ = anderes Repo, optional Lese-Token.
        // Zugangs-Einstellung (Regel B): von gekoppelten Geräten nur lesbar. Signatur + sha256 gelten für jede Quelle.
        Feld quelle = new Feld("update.quelle", Feld.Typ.AUSWAHL);
        quelle.nieExtern = true;   // 0.1.38.8 harte Ausnahme: nie über eine Kopplung
        quelle.gruppe = "update"; quelle.reihenfolge = 40; quelle.standard =
                at.greenchili.surfmate.appupdate.UpdateQuelle.OEFFENTLICH;
        quelle.erweitert = true; quelle.nurLesendExtern = true;
        quelle.optionen.add(new Feld.Option(at.greenchili.surfmate.appupdate.UpdateQuelle.OEFFENTLICH,
                "settings.update.quelle.oeffentlich"));
        quelle.optionen.add(new Feld.Option(at.greenchili.surfmate.appupdate.UpdateQuelle.EIGEN,
                "settings.update.quelle.eigen"));
        l.add(quelle);
        Feld repo = new Feld("update.repo", Feld.Typ.TEXT);
        repo.nieExtern = true;   // 0.1.38.8 harte Ausnahme: nie über eine Kopplung
        repo.gruppe = "update"; repo.reihenfolge = 41; repo.standard = null;
        repo.erweitert = true; repo.nurLesendExtern = true; repo.nullErlaubt = true;
        repo.nurWenn = obj("key", "update.quelle", "gleich", at.greenchili.surfmate.appupdate.UpdateQuelle.EIGEN);
        repo.pruefer = v -> {
            if (!(v instanceof String) || !at.greenchili.surfmate.appupdate.UpdateQuelle.gueltigesRepo((String) v)) {
                throw new IllegalArgumentException("typ");
            }
            return ((String) v).trim();
        };
        l.add(repo);
        Feld token = new Feld("update.token", Feld.Typ.GEHEIM);
        token.nieExtern = true;   // 0.1.38.8 harte Ausnahme: nie über eine Kopplung
        token.gruppe = "update"; token.reihenfolge = 42;
        token.erweitert = true; token.nurLesendExtern = true;
        token.nurWenn = obj("key", "update.quelle", "gleich", at.greenchili.surfmate.appupdate.UpdateQuelle.EIGEN);
        l.add(token);
        // Fahrtenbuch auf /ev/ ansehen (Planer §8): nur Chiffretext verlässt das Auto; Standard aus
        Feld fb = new Feld("fahrtenbuch.planer", Feld.Typ.BOOL);
        fb.gruppe = "system"; fb.reihenfolge = 25; fb.standard = false; fb.nurLesendExtern = true;
        l.add(fb);
        // Home Assistant (HA_VERTRAG.md): Position nur doppelt freiwillig, mDNS Standard aus (Koordination 21.10.)
        Feld haPos = new Feld("ha.positionTeilen", Feld.Typ.BOOL);
        haPos.gruppe = "system"; haPos.reihenfolge = 50; haPos.standard = false; haPos.nurLesendExtern = true;
        l.add(haPos);
        Feld haMdns = new Feld("ha.mdns", Feld.Typ.BOOL);
        haMdns.gruppe = "system"; haMdns.reihenfolge = 51; haMdns.standard = false; haMdns.nurLesendExtern = true;
        haMdns.neustartNoetig = true; haMdns.erweitert = true;
        l.add(haMdns);
        // 0.1.43.21: MQTT-Discovery nur ohne gekoppelte HA-Integration (sonst doppelte Entitäten), HaMqttDiscovery
        Feld haDisc = new Feld(at.greenchili.surfmate.ha.HaMqttDiscovery.SCHLUESSEL, Feld.Typ.AUSWAHL);
        haDisc.gruppe = "system"; haDisc.reihenfolge = 52; haDisc.standard = at.greenchili.surfmate.ha.HaMqttDiscovery.AUTOMATISCH;
        haDisc.optionen.add(new Feld.Option(at.greenchili.surfmate.ha.HaMqttDiscovery.AUTOMATISCH, "settings.ha.mqttDiscovery.automatisch"));
        haDisc.optionen.add(new Feld.Option(at.greenchili.surfmate.ha.HaMqttDiscovery.AN, "settings.ha.mqttDiscovery.an"));
        haDisc.optionen.add(new Feld.Option(at.greenchili.surfmate.ha.HaMqttDiscovery.AUS, "settings.ha.mqttDiscovery.aus"));
        haDisc.erweitert = true; haDisc.nurLesendExtern = true;
        l.add(haDisc);
        // Haftungshinweise (DISCLAIMER.md): Web fragt, solange wert ≠ aktuell; Bestätigung mit Zeitstempel.
        Feld hinweise = new Feld("hinweise.version", Feld.Typ.TEXT);
        hinweise.gruppe = "system"; hinweise.reihenfolge = 90; hinweise.standard = null;
        hinweise.aktuell = HINWEISE_VERSION;
        hinweise.bestaetigung = "disclaimer.setup";
        hinweise.bestaetigungZeitKey = "hinweise.bestaetigtAm";
        hinweise.verborgen = true;
        hinweise.nurLesendExtern = true;
        l.add(hinweise);
        // 0.1.20 P7: Panoptes bei jedem ACC an nach vorn holen (BYD-Autostart greift nur beim Hochfahren). Standard aus;
        // nicht vor CarPlay/Android Auto, nur die Activity (A+). Gefragt im Einrichtungsschritt „Autostart“.
        Feld beiZuendung = new Feld("autostart.beiZuendung", Feld.Typ.BOOL);
        beiZuendung.gruppe = "system"; beiZuendung.reihenfolge = 94; beiZuendung.standard = false;
        l.add(beiZuendung);
        // Autostart-Weg (Koordination 22.10., AUTOSTART_BEFUND): sichtbar = BYD-Dialog (heute); settings =
        // ssc_whitelist ergänzen (SscWhitelist, vorbereitet). Verborgen, nur lokal; aktiviert erst nach Befund (a) + GO.
        Feld asWeg = new Feld("autostart.weg", Feld.Typ.AUSWAHL);
        asWeg.gruppe = "system"; asWeg.reihenfolge = 95; asWeg.standard = "sichtbar";
        asWeg.optionen.add(new Feld.Option("sichtbar", "settings.autostart.weg.sichtbar"));
        asWeg.optionen.add(new Feld.Option("settings", "settings.autostart.weg.settings"));
        asWeg.verborgen = true;
        asWeg.nurLesendExtern = true;
        l.add(asWeg);
        // Eigene Angabe (Koordination 22.10.): „Ich sehe Panoptes-Hinweise über CarPlay/Android Auto“ –
        // überschreibt die Tabelle faehigkeiten_belegt.json für das eigene Auto. Standard unbekannt = aus.
        for (String[] p : new String[][] {{"faehigkeiten.ueberCarPlay", "96"}, {"faehigkeiten.ueberAndroidAuto", "97"}}) {
            Feld u = new Feld(p[0], Feld.Typ.AUSWAHL);
            u.gruppe = "system"; u.reihenfolge = Integer.parseInt(p[1]); u.standard = "unbekannt"; u.erweitert = true;
            for (String o : new String[] {"unbekannt", "ja", "nein"}) {
                u.optionen.add(new Feld.Option(o, "settings." + p[0] + "." + o));
            }
            l.add(u);
        }
        l.addAll(LadenKatalog.felder());
        return l;
    }

    /**
     * Camping-Modus (0.1.16, CAMPING_PLAN.md 2.1/3/5). Nicht gesetzt = Standard; ausgewertet in
     * {@code camping.Camping}. In Stufe 2a heizt nichts (Trockenlauf) – die Heizwerte steuern nur Plan und Budget.
     */
    private static void campingFelder(List<Feld> l, Kontext k) {
        int r = 0;
        Feld w = new Feld("camping.waerme", Feld.Typ.AUSWAHL);
        w.gruppe = "camping"; w.reihenfolge = r += 10; w.standard = "warm";
        for (String o : new String[]{"aus", "sparen", "mild", "warm", "sehr_warm"}) {
            w.optionen.add(new Feld.Option(o, "settings.camping.waerme." + o));
        }
        l.add(w);
        // 0.1.16 Stufe 2b: wie geheizt wird. auto_an = nur lokal bei eingeschaltetem Auto (am Surf belegt);
        // auto_an_und_cloud = zusätzlich Fernklima-Sitzungen über die BYD-Cloud bei ausgeschaltetem Auto.
        // Standard Probelauf (Koordination 23.10.2026): echtes Heizen erst nach dem Test mit Projektinhaber bzw. auf
        // ausdrückliche Wahl – im Freeze 0.1.16 schaltet ohne diese Wahl nichts.
        Feld weg = new Feld("camping.heizweg", Feld.Typ.AUSWAHL);
        weg.standard = "probelauf";
        for (String o : new String[]{"probelauf", "auto_an", "auto_an_und_cloud"}) {
            weg.optionen.add(new Feld.Option(o, "settings.camping.heizweg." + o));
        }
        l.add(camping(weg, r += 5));
        // 0.1.43.59: nur für Cloud-Sitzungen; ab Werk aus, noch nicht am echten Auto geprüft
        l.add(camping(zahlOhneStopp("camping.cloudGeblaese", Feld.Typ.BOOL, false, null, null, null, null), r += 1));
        l.add(camping(zahlOhneStopp("camping.vorheizenMinuten", Feld.Typ.INT, 30, 0.0, 60.0, 5.0, "min"), r += 10));
        l.add(camping(zahlOhneStopp("camping.morgensHeizen", Feld.Typ.BOOL, false, null, null, null, null), r += 10));
        Feld weck = new Feld("camping.weckzeit", Feld.Typ.ZEIT);
        weck.standard = null;
        l.add(camping(weck, r += 10));
        l.add(camping(zahlOhneStopp("camping.socGrenze", Feld.Typ.INT, 20, 5.0, 80.0, 1.0, "%"), r += 10));
        double[] v12 = AkkuChemie.v12Standard(k.akkuChemie);
        l.add(camping(nullAus(zahlOhneStopp("camping.v12Warnung", Feld.Typ.ZAHL, v12[0], 0.0, 13.5, 0.1, "V")), r += 10));
        l.add(camping(zahlOhneStopp("camping.hoechstdauerStunden", Feld.Typ.INT, 12, 1.0, 24.0, 1.0, "h"), r += 10));
        // 0.1.17: Ende = Weckzeit + Nachlauf (ohne ausdrückliches Plan-Ende), spätestens Höchstdauer
        l.add(camping(zahlOhneStopp("camping.nachlaufMinuten", Feld.Typ.INT, 60, 0.0, 240.0, 5.0, "min"), r += 5));
        l.add(camping(zahlOhneStopp("camping.waechterBewohnt", Feld.Typ.BOOL, true, null, null, null, null), r += 10));
        Feld aussen = new Feld("camping.aussenBewegung", Feld.Typ.AUSWAHL);
        aussen.standard = "nichts";
        aussen.optionen.add(new Feld.Option("nichts", "settings.camping.aussenBewegung.nichts"));
        aussen.optionen.add(new Feld.Option("notiz", "settings.camping.aussenBewegung.notiz"));
        l.add(camping(aussen, r += 10));
        l.add(camping(zahlOhneStopp("camping.nachtNachSekunden", Feld.Typ.INT, 30, 10.0, 600.0, 10.0, "s"), r += 10));
    }

    /**
     * Tiermodus (03.11.2026), ausgewertet in {@code camping.Tiermodus}. Grenzen aus {@code TiermodusRegel}: die
     * Akku-Grenze nie unter 15 % (über dem SoC-Abschalt-Schutz), der 12-V-Schutz ist nicht abschaltbar.
     */
    private static void tiermodusFelder(List<Feld> l) {
        int r = 0;
        l.add(tier(zahlOhneStopp("tiermodus.wunsch", Feld.Typ.INT, at.greenchili.surfmate.camping.TiermodusRegel.WUNSCH_STANDARD,
                (double) at.greenchili.surfmate.camping.TiermodusRegel.WUNSCH_MIN,
                (double) at.greenchili.surfmate.camping.TiermodusRegel.WUNSCH_MAX, 1.0, "°C"), r += 10));
        l.add(tier(zahlOhneStopp("tiermodus.alarmC", Feld.Typ.INT, at.greenchili.surfmate.camping.TiermodusRegel.ALARM_STANDARD,
                (double) at.greenchili.surfmate.camping.TiermodusRegel.ALARM_MIN,
                (double) at.greenchili.surfmate.camping.TiermodusRegel.ALARM_MAX, 1.0, "°C"), r += 10));
        l.add(tier(zahlOhneStopp("tiermodus.socGrenze", Feld.Typ.INT, at.greenchili.surfmate.camping.TiermodusRegel.SOC_GRENZE_STANDARD,
                (double) at.greenchili.surfmate.camping.TiermodusRegel.SOC_GRENZE_MIN,
                (double) at.greenchili.surfmate.camping.TiermodusRegel.SOC_GRENZE_MAX, 1.0, "%"), r += 10));
        l.add(tier(zahlOhneStopp("tiermodus.wiederholenMinuten", Feld.Typ.INT,
                at.greenchili.surfmate.camping.TiermodusRegel.WIEDERHOLEN_STANDARD,
                (double) at.greenchili.surfmate.camping.TiermodusRegel.WIEDERHOLEN_MIN,
                (double) at.greenchili.surfmate.camping.TiermodusRegel.WIEDERHOLEN_MAX, 1.0, "min"), r += 10));
        l.add(tier(zahlOhneStopp("tiermodus.cloud", Feld.Typ.BOOL, false, null, null, null, null), r += 10));
    }

    private static Feld tier(Feld f, int reihenfolge) {
        f.gruppe = "tiermodus";
        f.abschnitt = null;
        f.reihenfolge = reihenfolge;
        return f;
    }

    private static Feld camping(Feld f, int reihenfolge) {
        f.gruppe = "camping";
        f.abschnitt = null;
        f.reihenfolge = reihenfolge;
        return f;
    }

    private static Feld zahlOhneStopp(String key, Feld.Typ typ, Object std, Double min, Double max,
                                      Double schritt, String einheit) {
        Feld f = new Feld(key, typ);
        f.standard = std; f.min = min; f.max = max; f.schritt = schritt; f.einheit = einheit;
        return f;
    }

    private static Feld zahl(String key, Feld.Typ typ, Object std, Double min, Double max,
                             Double schritt, String einheit, int reihenfolge) {
        Feld f = new Feld(key, typ);
        f.standard = std; f.min = min; f.max = max; f.schritt = schritt; f.einheit = einheit;
        f.reihenfolge = reihenfolge;
        stopp(f);
        return f;
    }

    private static Feld nullAus(Feld f) {
        f.nullIstAus = true;
        return f;
    }

    private static void stopp(Feld f) {
        f.gruppe = "waechter";
        f.abschnitt = "stopp";
    }

    /** deterrent.light / .horn ⇔ surveillance.deterrentAction (eine Wahrheit). */
    private static Feld.Zugriff aktionAlias(final String aktion) {
        return new Feld.Zugriff() {
            public Object lese(JSONObject root) {
                JSONObject s = root == null ? null : root.optJSONObject("surveillance");
                if (s == null || !s.has("deterrentAction")) return null;
                return aktion.equals(s.optString("deterrentAction"));
            }
            public Map<String, Map<String, Object>> schreibe(Object wert, JSONObject root) {
                JSONObject s = root == null ? null : root.optJSONObject("surveillance");
                String jetzt = s == null ? "silent" : s.optString("deterrentAction", "silent");
                String neu;
                if (Boolean.TRUE.equals(wert)) neu = aktion;
                else neu = aktion.equals(jetzt) ? "silent" : jetzt;
                Map<String, Object> v = new HashMap<>();
                v.put("deterrentAction", neu);
                Map<String, Map<String, Object>> out = new HashMap<>();
                out.put("surveillance", v);
                return out;
            }
        };
    }

    /**
     * zaehlen.kennungAktion: wirkt beim Speichern und liest sich immer als „behalten“. „neu“ = neue Zufallskennung,
     * „loeschen“ = Kennung weg und Mitzählen aus; die alte Kennung kommt jeweils in die Löschliste (Regel 2).
     */
    static Feld.Zugriff kennungAktion() {
        return new Feld.Zugriff() {
            public Object lese(JSONObject root) {
                return "behalten";
            }
            public Map<String, Map<String, Object>> schreibe(Object wert, JSONObject root) {
                JSONObject z = root == null ? null : root.optJSONObject(at.greenchili.surfmate.analytics.Mitzaehlen.ABSCHNITT);
                String alt = z == null ? "" : z.optString("kennung", "");
                String liste = z == null ? "" : z.optString("loeschen", "");
                Map<String, Object> v = new HashMap<>();
                if ("neu".equals(wert) || "loeschen".equals(wert)) {
                    v.put("loeschen", at.greenchili.surfmate.analytics.Mitzaehlen.loeschenDazu(liste, alt));
                    v.put("letzterTag", "");
                    if ("neu".equals(wert)) {
                        // aus: keine Kennung auf Vorrat (der Takt erzeugt sie beim Einschalten)
                        v.put("kennung", z != null && z.optBoolean("an", false)
                                ? at.greenchili.surfmate.analytics.Mitzaehlen.neueKennung() : "");
                    } else {
                        v.put("kennung", "");
                        v.put("an", false);
                        v.put("version", 1);
                        v.put("frageErledigt", false);
                    }
                }
                Map<String, Map<String, Object>> out = new HashMap<>();
                out.put(at.greenchili.surfmate.analytics.Mitzaehlen.ABSCHNITT, v);
                return out;
            }
        };
    }

    /**
     * 0.1.22 gewohnheiten.vergessen: wirkt beim Speichern und liest sich immer als „behalten“. „loeschen“ setzt
     * {@code gewohnheiten.vergessenAm}; die Laufzeit (Gewohnheiten.pflege) löscht daraufhin Log und Sperrliste.
     */
    static Feld.Zugriff gewohnheitenVergessen() {
        return new Feld.Zugriff() {
            public Object lese(JSONObject root) {
                return "behalten";
            }
            public Map<String, Map<String, Object>> schreibe(Object wert, JSONObject root) {
                Map<String, Map<String, Object>> out = new HashMap<>();
                if ("loeschen".equals(wert)) {
                    Map<String, Object> v = new HashMap<>();
                    v.put("vergessenAm", System.currentTimeMillis());
                    out.put(at.greenchili.surfmate.gewohnheiten.Gewohnheiten.ABSCHNITT, v);
                }
                return out;
            }
        };
    }

    static JSONObject obj(Object... kv) {
        JSONObject o = new JSONObject();
        try {
            for (int i = 0; i + 1 < kv.length; i += 2) o.put((String) kv[i], kv[i + 1]);
        } catch (Exception ignored) {
        }
        return o;
    }

    public static Feld finde(List<Feld> felder, String key) {
        for (Feld f : felder) if (f.key.equals(key)) return f;
        return null;
    }
}
