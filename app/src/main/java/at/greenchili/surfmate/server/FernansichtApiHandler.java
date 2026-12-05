package at.greenchili.surfmate.server;

import at.greenchili.surfmate.remote.FernansichtRegel;

import org.json.JSONObject;

import java.io.OutputStream;
import java.security.SecureRandom;

/**
 * Fernansicht des ganzen Zentraldisplays (05.12.): sehen (jede App) und im Stand bedienen, vom Handy (Besitzer +
 * Recht {@code fernansicht}) oder PC (Recht {@code fernansicht}) über Brücke oder Tailscale. Regeln in
 * {@link FernansichtRegel}.
 *
 * <p>Ablauf: {@code POST /start} → Rückfrage am Autobildschirm [Ablehnen][Erlauben] (MessageOverlayService, Pfad
 * {@code /api/fernansicht/r-<ref>}); mit Dauer-Erlaubnis (ab Werk aus, nur am Display einschaltbar) sofort. Solange
 * die Sitzung läuft, steht oben am Display ein Band „… sieht den Bildschirm“ mit [Beenden]; kann das Band nicht gezeigt
 * werden, gibt es kein Bild (fail-closed). Bilder holt der Client einzeln ({@code GET /bild}), begrenzt auf 4/s und
 * 3 MB/min. Eingaben nur im Stand. Höchstens eine Sitzung zugleich; Ende per Handy/PC, Band, Leerlauf (60 s), 30 min
 * oder entzogenem Recht. Bilder liegen nie auf der Platte.
 *
 * <p>Während eine Sitzung läuft, zählt eine Anfrage vom Autobildschirm nicht mehr als „direkt am Auto“
 * ({@link #fernbedienungLaeuft}, AuthMiddleware): wer fernbedient, könnte sonst am Display Rechte vergeben, die nur
 * das Display vergeben darf. Nur Ende und Rückfrage dieser Seite prüfen die rohe Loopback-Verbindung.
 */
public final class FernansichtApiHandler {

    static final String PFAD = "/api/fernansicht";
    static final String RUECKFRAGE_PRAEFIX = PFAD + "/r-";

    private FernansichtApiHandler() {}

    // ------------------------------------------------------------------ Gerät (im Test ersetzt)

    /** Ein Bild vom Display. */
    static final class Bild {
        final byte[] daten;
        final int breite, hoehe;
        final String fehler;

        Bild(byte[] daten, int breite, int hoehe, String fehler) {
            this.daten = daten;
            this.breite = breite;
            this.hoehe = hoehe;
            this.fehler = fehler;
        }
    }

    interface Geraet {
        boolean gangP();

        double kmh();

        Bild bild(int breite, int qualitaet);

        /** {breite, hoehe} des Zentraldisplays in Pixeln. */
        int[] displayGroesse();

        /** Eingabe ausführen (Pixel); null = ok, sonst Grund. */
        String eingabe(String art, int x, int y, int x2, int y2, long dauerMs, String taste, String text);

        /** Band am Display zeigen/auffrischen bzw. entfernen; true = sichtbar (beim Entfernen egal). */
        boolean band(boolean an, String text, String knopf);

        boolean rueckfrage(String ref, String titel, String text, String erlauben, String ablehnen, int sek);

        void rueckfrageWeg(String ref);

        boolean dauerErlaubnis();

        boolean dauerErlaubnisSetzen(boolean an);

        String art(String kid);

        boolean hatRecht(String kid, String recht);

        String name(String kid);
    }

    /** Wer fragt, über welchen Weg (aus AuthMiddleware und HttpServer). */
    static final class Anfrager {
        final boolean extern, handyWeb, direkt, direktRoh;
        final String kid, weg;

        Anfrager(boolean extern, boolean handyWeb, String kid, String weg, boolean direkt, boolean direktRoh) {
            this.extern = extern;
            this.handyWeb = handyWeb;
            this.kid = kid;
            this.weg = weg;
            this.direkt = direkt;
            this.direktRoh = direktRoh;
        }

        String wer() {
            return kid != null ? kid : "login";
        }
    }

    // ------------------------------------------------------------------ Sitzung

    static final class Sitzung {
        final String id, ref, wer, name, weg;
        final long start;
        long letzter, laeuftSeit, bandAufgefrischt;
        boolean laeuft;
        int eingaben;
        final FernansichtRegel.Bandbreite bandbreite = new FernansichtRegel.Bandbreite();

        Sitzung(String id, String ref, String wer, String name, String weg, long jetzt) {
            this.id = id;
            this.ref = ref;
            this.wer = wer;
            this.name = name;
            this.weg = weg;
            this.start = jetzt;
            this.letzter = jetzt;
        }
    }

    private static final Object SPERRE = new Object();
    private static Sitzung aktuell;
    /** Letzte beendete Sitzung (id → Grund), damit der Client sieht, warum es aus ist. */
    private static String endeId, endeGrund;
    private static final java.util.concurrent.atomic.AtomicBoolean BILD_LAEUFT = new java.util.concurrent.atomic.AtomicBoolean();
    private static final SecureRandom ZUFALL = new SecureRandom();
    private static volatile Geraet geraet;
    private static java.util.concurrent.ScheduledExecutorService pruefer;

    /** Für AuthMiddleware: läuft gerade eine bestätigte Fernansicht (jemand kann das Display bedienen)? */
    public static boolean fernbedienungLaeuft() {
        synchronized (SPERRE) {
            return aktuell != null && aktuell.laeuft;
        }
    }

    static Geraet geraet() {
        Geraet g = geraet;
        if (g == null) {
            synchronized (SPERRE) {
                if (geraet == null) geraet = new Echt();
                g = geraet;
            }
        }
        return g;
    }

    /** Nur für Tests. */
    static void setzeGeraetFuerTest(Geraet g) {
        synchronized (SPERRE) {
            geraet = g;
            aktuell = null;
            endeId = null;
            endeGrund = null;
        }
    }

    static Sitzung aktuellFuerTest() {
        synchronized (SPERRE) {
            return aktuell;
        }
    }

    // ------------------------------------------------------------------ Einstieg

    /** Weg der laufenden Anfrage, gesetzt von HttpServer vor dem Aufruf. */
    private static final ThreadLocal<String> WEG = new ThreadLocal<>();

    static void setzeWeg(String weg) {
        if (weg == null) WEG.remove();
        else WEG.set(weg);
    }

    public static boolean handle(String method, String path, String body, OutputStream out) throws Exception {
        String p = path.contains("?") ? path.substring(0, path.indexOf('?')) : path;
        if (!p.equals(PFAD) && !p.startsWith(PFAD + "/")) return false;
        boolean handyWeb = AuthMiddleware.isHandyWebRequest();
        Anfrager a = new Anfrager(AuthMiddleware.isExternRequest(), handyWeb,
                handyWeb ? AuthMiddleware.requestWebKopplungsId() : null,
                WEG.get() == null ? FernansichtRegel.WEG_NETZ : WEG.get(),
                AuthMiddleware.isDirektAmAuto(), AuthMiddleware.isLoopbackAmAuto());
        starteSicherPruefer();
        return route(method, p, query(path), body, out, a, System.currentTimeMillis());
    }

    static boolean route(String method, String p, String query, String body, OutputStream out, Anfrager a, long jetzt)
            throws Exception {
        pruefen(jetzt);
        JSONObject req = json(body);
        if (p.startsWith(RUECKFRAGE_PRAEFIX) && "POST".equals(method)) return entscheiden(p, a, out, jetzt);
        if (p.equals(PFAD) && "GET".equals(method)) return ueberblick(a, out, jetzt);
        if (p.equals(PFAD + "/dauer") && "POST".equals(method)) return dauer(req, a, out);
        if (p.equals(PFAD + "/ende") && "POST".equals(method)) return ende(req, a, out, jetzt);
        if (p.equals(PFAD + "/start") && "POST".equals(method)) return start(a, out, jetzt);
        if (p.equals(PFAD + "/status") && "GET".equals(method)) return status(param(query, "id"), a, out, jetzt);
        if (p.equals(PFAD + "/bild") && "GET".equals(method)) {
            return bild(param(query, "id"), zahl(param(query, "w")), zahl(param(query, "q")), a, out, jetzt);
        }
        if (p.equals(PFAD + "/eingabe") && "POST".equals(method)) return eingabe(req, a, out, jetzt);
        HttpResponse.sendJson(out, 404, fehler("unbekannt").toString());
        return true;
    }

    // ------------------------------------------------------------------ Zugang

    static String zugang(Anfrager a) {
        Geraet g = geraet();
        String art = a.kid == null ? null : g.art(a.kid);
        boolean besitzer = a.kid != null && g.hatRecht(a.kid, at.greenchili.surfmate.auth.Kopplungen.RECHT_BESITZER);
        boolean recht = a.kid != null && g.hatRecht(a.kid, at.greenchili.surfmate.auth.Kopplungen.RECHT_FERNANSICHT);
        return FernansichtRegel.zugang(a.extern, a.weg, a.handyWeb, art, besitzer, recht);
    }

    private static boolean abgelehnt(Anfrager a, OutputStream out) throws Exception {
        String grund = zugang(a);
        if (grund == null) return false;
        BefehlsLog.grund("fernansicht_" + grund);
        int status = FernansichtRegel.G_AM_DISPLAY.equals(grund) ? 409 : 403;
        JSONObject o = fehler(grund).put("text", text(grund));
        if (FernansichtRegel.G_RECHT.equals(grund)) o.put("recht", at.greenchili.surfmate.auth.Kopplungen.RECHT_FERNANSICHT);
        HttpResponse.sendJson(out, status, o.toString());
        return true;
    }

    // ------------------------------------------------------------------ Routen

    private static boolean ueberblick(Anfrager a, OutputStream out, long jetzt) throws Exception {
        Geraet g = geraet();
        JSONObject o = new JSONObject().put("ok", true);
        if (a.direktRoh && !a.extern && !a.handyWeb) {
            // Autobildschirm: läuft etwas, wer, Dauer-Erlaubnis
            synchronized (SPERRE) {
                o.put("aktiv", aktuell != null);
                if (aktuell != null) {
                    o.put("status", aktuell.laeuft ? "laeuft" : "wartet").put("seit", aktuell.start);
                    if (aktuell.name != null) o.put("name", aktuell.name);
                }
            }
            o.put("dauerErlaubnis", g.dauerErlaubnis());
            o.put("amDisplay", true);
        } else {
            String grund = zugang(a);
            o.put("darf", grund == null);
            if (grund != null) o.put("grund", grund).put("text", text(grund));
            synchronized (SPERRE) {
                o.put("belegt", aktuell != null && !aktuell.wer.equals(a.wer()));
            }
        }
        HttpResponse.sendJson(out, o.toString());
        return true;
    }

    private static boolean start(Anfrager a, OutputStream out, long jetzt) throws Exception {
        if (abgelehnt(a, out)) return true;
        Geraet g = geraet();
        Sitzung s;
        boolean sofort = g.dauerErlaubnis();
        synchronized (SPERRE) {
            if (aktuell != null) {
                if (aktuell.wer.equals(a.wer())) {
                    // derselbe Aufrufer fragt neu: alte Sitzung endet, neue beginnt (z. B. Seite neu geladen)
                    beendeGesperrt(FernansichtRegel.ENDE_NUTZER, jetzt);
                } else {
                    BefehlsLog.grund("fernansicht_belegt");
                    HttpResponse.sendJson(out, 409, fehler("belegt").put("text", text("belegt")).toString());
                    return true;
                }
            }
            String name = a.kid == null ? null : g.name(a.kid);
            s = new Sitzung(hex(16), hex(8), a.wer(), name, a.weg, jetzt);
            aktuell = s;
        }
        if (sofort) {
            if (!anschalten(s, jetzt)) {
                HttpResponse.sendJson(out, 503, fehler(FernansichtRegel.ENDE_HINWEIS)
                        .put("text", text(FernansichtRegel.ENDE_HINWEIS)).toString());
                return true;
            }
            BefehlsLog.ereignis("fernansicht.start.dauer_erlaubnis", "gestartet", a.kid, s.name);
        } else {
            String wer = s.name != null ? s.name : Messages.text("fernansicht.wer_login", "Angemeldeter Browser");
            boolean gezeigt = g.rueckfrage(s.ref,
                    Messages.text("fernansicht.frage_titel", "Fernansicht"),
                    Messages.text("fernansicht.frage_text",
                            "{0} möchte den ganzen Bildschirm sehen und im Stand bedienen. Erlauben?", wer),
                    Messages.text("fernansicht.frage_erlauben", "Erlauben"),
                    Messages.text("fernansicht.frage_ablehnen", "Ablehnen"),
                    (int) (FernansichtRegel.BESTAETIGEN_MS / 1000));
            if (!gezeigt) {
                synchronized (SPERRE) {
                    if (aktuell == s) aktuell = null;
                }
                HttpResponse.sendJson(out, 503, fehler("display_nicht_erreichbar")
                        .put("text", text("display_nicht_erreichbar")).toString());
                return true;
            }
            BefehlsLog.ereignis("fernansicht.anfrage", "ok", a.kid, s.name);
        }
        HttpResponse.sendJson(out, new JSONObject().put("ok", true).put("id", s.id)
                .put("status", s.laeuft ? "laeuft" : "wartet")
                .put("bestaetigenMs", FernansichtRegel.BESTAETIGEN_MS).toString());
        return true;
    }

    /** Sitzung bestätigt: Band an (ohne Band kein Bild). */
    private static boolean anschalten(Sitzung s, long jetzt) {
        Geraet g = geraet();
        boolean sichtbar = g.band(true, bandText(s), Messages.text("fernansicht.band_beenden", "Beenden"));
        synchronized (SPERRE) {
            if (aktuell != s) return false;
            if (!sichtbar) {
                beendeGesperrt(FernansichtRegel.ENDE_HINWEIS, jetzt);
                return false;
            }
            s.laeuft = true;
            s.laeuftSeit = jetzt;
            s.letzter = jetzt;
            s.bandAufgefrischt = jetzt;
        }
        return true;
    }

    private static String bandText(Sitzung s) {
        return s.name != null
                ? Messages.text("fernansicht.band_text", "{0} sieht diesen Bildschirm", s.name)
                : Messages.text("fernansicht.band_text_login", "Fernansicht: jemand sieht diesen Bildschirm");
    }

    private static boolean entscheiden(String p, Anfrager a, OutputStream out, long jetzt) throws Exception {
        // nur der Autobildschirm selbst (Knopf der Rückfrage im App-Prozess), roh geprüft
        if (!a.direktRoh || a.extern || a.handyWeb) {
            BefehlsLog.grund("fernansicht_nur_display");
            HttpResponse.sendJson(out, 403, fehler("nur_display").toString());
            return true;
        }
        String rest = p.substring(RUECKFRAGE_PRAEFIX.length());
        int slash = rest.indexOf('/');
        String ref = slash < 0 ? rest : rest.substring(0, slash);
        String was = slash < 0 ? "" : rest.substring(slash + 1);
        if (!FernansichtRegel.griffGueltig(ref) || !("erlauben".equals(was) || "ablehnen".equals(was))) {
            HttpResponse.sendJson(out, 400, fehler("ungueltig").toString());
            return true;
        }
        Sitzung s;
        synchronized (SPERRE) {
            s = aktuell;
            if (s == null || s.laeuft || !s.ref.equals(ref)) {
                HttpResponse.sendJson(out, 410, fehler("vorbei").toString());
                return true;
            }
            if ("ablehnen".equals(was)) {
                beendeGesperrt(FernansichtRegel.ENDE_ABGELEHNT, jetzt);
                HttpResponse.sendJson(out, new JSONObject().put("ok", true).put("status", "abgelehnt").toString());
                return true;
            }
        }
        boolean an = anschalten(s, jetzt);
        if (an) BefehlsLog.ereignis("fernansicht.start", "erlaubt", s.wer.equals("login") ? null : s.wer, s.name);
        HttpResponse.sendJson(out, an ? 200 : 503, (an ? new JSONObject().put("ok", true).put("status", "laeuft")
                : fehler(FernansichtRegel.ENDE_HINWEIS)).toString());
        return true;
    }

    private static boolean dauer(JSONObject req, Anfrager a, OutputStream out) throws Exception {
        // einschalten nur am Autobildschirm (nicht während jemand fernbedient: dann ist direkt=false), aus geht auch so
        boolean an = req.optBoolean("an", false);
        boolean darf = !a.extern && !a.handyWeb && (a.direkt || (!an && a.direktRoh));
        if (!darf) {
            BefehlsLog.grund("fernansicht_nur_display");
            HttpResponse.sendJson(out, 403, fehler("nur_display").put("text", text("nur_display")).toString());
            return true;
        }
        boolean ok = geraet().dauerErlaubnisSetzen(an);
        BefehlsLog.ereignis("fernansicht.dauer_erlaubnis." + (an ? "an" : "aus"), ok ? "gesetzt" : "fehler", null, null);
        HttpResponse.sendJson(out, ok ? 200 : 500, (ok ? new JSONObject().put("ok", true).put("dauerErlaubnis", an)
                : fehler("nicht_gespeichert")).toString());
        return true;
    }

    private static boolean ende(JSONObject req, Anfrager a, OutputStream out, long jetzt) throws Exception {
        boolean display = a.direktRoh && !a.extern && !a.handyWeb;
        synchronized (SPERRE) {
            Sitzung s = aktuell;
            if (s == null) {
                HttpResponse.sendJson(out, new JSONObject().put("ok", true).put("status", "beendet").toString());
                return true;
            }
            if (!display && !(s.id.equals(req.optString("id", "")) && s.wer.equals(a.wer()))) {
                HttpResponse.sendJson(out, 403, fehler("sitzung_ungueltig").toString());
                return true;
            }
            beendeGesperrt(display ? FernansichtRegel.ENDE_DISPLAY : FernansichtRegel.ENDE_NUTZER, jetzt);
        }
        HttpResponse.sendJson(out, new JSONObject().put("ok", true).put("status", "beendet").toString());
        return true;
    }

    /** Sitzung des Aufrufers, aufgefrischt; sonst Antwort gesendet und null. */
    private static Sitzung meine(String id, Anfrager a, OutputStream out, long jetzt, boolean muss) throws Exception {
        String grund = zugang(a);
        synchronized (SPERRE) {
            Sitzung s = aktuell;
            if (s != null && s.id.equals(id) && s.wer.equals(a.wer())) {
                if (grund != null) {
                    beendeGesperrt(FernansichtRegel.ENDE_RECHT, jetzt);
                    s = null;
                } else {
                    s.letzter = jetzt;
                    if (!muss || s.laeuft) return s;
                    HttpResponse.sendJson(out, 409, fehler("wartet").put("status", "wartet").toString());
                    return null;
                }
            }
            String g = id != null && id.equals(endeId) ? endeGrund : "sitzung_ungueltig";
            HttpResponse.sendJson(out, 410, fehler(g).put("status", "beendet").put("text", text(g)).toString());
            return null;
        }
    }

    private static boolean status(String id, Anfrager a, OutputStream out, long jetzt) throws Exception {
        Sitzung s = meine(id, a, out, jetzt, false);
        if (s == null) return true;
        Geraet g = geraet();
        boolean bedienbar = FernansichtRegel.bedienbar(g.gangP(), g.kmh());
        JSONObject o = new JSONObject().put("ok", true).put("status", s.laeuft ? "laeuft" : "wartet")
                .put("bedienbar", bedienbar);
        if (!bedienbar) o.put("grund", "fahrt").put("text", text("fahrt"));
        synchronized (SPERRE) {
            o.put("bytesMinute", s.bandbreite.imFenster(jetzt)).put("bytesGesamt", s.bandbreite.gesamt())
                    .put("grenzeMinute", FernansichtRegel.BYTES_JE_MINUTE)
                    .put("restMs", Math.max(0, s.start + FernansichtRegel.HOECHSTENS_MS - jetzt));
        }
        HttpResponse.sendJson(out, o.toString());
        return true;
    }

    private static boolean bild(String id, int w, int q, Anfrager a, OutputStream out, long jetzt) throws Exception {
        Sitzung s = meine(id, a, out, jetzt, true);
        if (s == null) return true;
        long warten;
        boolean auffrischen;
        synchronized (SPERRE) {
            warten = s.bandbreite.warten(jetzt);
            auffrischen = jetzt - s.bandAufgefrischt >= FernansichtRegel.BAND_AUFFRISCHEN_MS || jetzt < s.bandAufgefrischt;
        }
        if (warten > 0 || !BILD_LAEUFT.compareAndSet(false, true)) {
            HttpResponse.sendJson(out, 429, fehler("langsamer").put("wartenMs", Math.max(warten, 100)).toString());
            return true;
        }
        try {
            Geraet g = geraet();
            if (auffrischen) {
                // das Band ist die Bedingung fürs Bild: lässt es sich nicht (mehr) zeigen, endet die Sitzung
                boolean sichtbar = g.band(true, bandText(s), Messages.text("fernansicht.band_beenden", "Beenden"));
                synchronized (SPERRE) {
                    if (!sichtbar) {
                        if (aktuell == s) beendeGesperrt(FernansichtRegel.ENDE_HINWEIS, jetzt);
                        HttpResponse.sendJson(out, 410, fehler(FernansichtRegel.ENDE_HINWEIS).put("status", "beendet")
                                .put("text", text(FernansichtRegel.ENDE_HINWEIS)).toString());
                        return true;
                    }
                    s.bandAufgefrischt = jetzt;
                }
            }
            Bild b = g.bild(FernansichtRegel.breite(w), FernansichtRegel.qualitaet(q));
            synchronized (SPERRE) {
                if (aktuell != s || !s.laeuft) {
                    HttpResponse.sendJson(out, 410, fehler("beendet").put("status", "beendet").toString());
                    return true;
                }
                s.bandbreite.verbuche(b == null || b.daten == null ? 0 : b.daten.length, jetzt);
            }
            if (b == null || b.daten == null) {
                HttpResponse.sendJson(out, 503, fehler("kein_bild").put("text", text("kein_bild")).toString());
                return true;
            }
            java.util.Map<String, String> kopf = new java.util.LinkedHashMap<>();
            kopf.put("X-Panoptes-Breite", Integer.toString(b.breite));
            kopf.put("X-Panoptes-Hoehe", Integer.toString(b.hoehe));
            HttpResponse.sendBinaryNoStore(out, "image/jpeg", b.daten, kopf);
            return true;
        } finally {
            BILD_LAEUFT.set(false);
        }
    }

    private static boolean eingabe(JSONObject req, Anfrager a, OutputStream out, long jetzt) throws Exception {
        Sitzung s = meine(req.optString("id", ""), a, out, jetzt, true);
        if (s == null) return true;
        Geraet g = geraet();
        if (!FernansichtRegel.bedienbar(g.gangP(), g.kmh())) {
            BefehlsLog.grund("fernansicht_fahrt");
            HttpResponse.sendJson(out, 409, fehler("fahrt").put("text", text("fahrt")).toString());
            return true;
        }
        String art = req.optString("art", "");
        double x = req.optDouble("x", Double.NaN), y = req.optDouble("y", Double.NaN);
        double x2 = req.optDouble("x2", Double.NaN), y2 = req.optDouble("y2", Double.NaN);
        String taste = req.optString("taste", "");
        String text = req.optString("text", "");
        String ungueltig = FernansichtRegel.eingabeGueltig(art, x, y, x2, y2, taste, text);
        if (ungueltig != null) {
            HttpResponse.sendJson(out, 400, fehler(ungueltig).toString());
            return true;
        }
        int[] d = g.displayGroesse();
        int px = Double.isNaN(x) ? 0 : FernansichtRegel.pixel(x, d[0]);
        int py = Double.isNaN(y) ? 0 : FernansichtRegel.pixel(y, d[1]);
        int px2 = Double.isNaN(x2) ? px : FernansichtRegel.pixel(x2, d[0]);
        int py2 = Double.isNaN(y2) ? py : FernansichtRegel.pixel(y2, d[1]);
        long dauer = FernansichtRegel.E_HALTEN.equals(art) ? FernansichtRegel.HALTEN_MS
                : FernansichtRegel.wischDauer(req.optLong("dauerMs", 0));
        String grund = g.eingabe(art, px, py, px2, py2, dauer, taste, text);
        synchronized (SPERRE) {
            s.eingaben++;
        }
        if (grund != null) {
            HttpResponse.sendJson(out, 503, fehler(grund).put("text", text(grund)).toString());
            return true;
        }
        HttpResponse.sendJson(out, new JSONObject().put("ok", true).toString());
        return true;
    }

    // ------------------------------------------------------------------ Ende und Prüfung

    /** Abläufe prüfen (Bestätigung verpasst, Leerlauf, Höchstdauer). Läuft je Anfrage und alle 5 s. */
    static void pruefen(long jetzt) {
        synchronized (SPERRE) {
            Sitzung s = aktuell;
            if (s == null) return;
            String grund = FernansichtRegel.ablauf(s.laeuft, s.laeuft ? s.laeuftSeit : s.start, s.letzter, jetzt);
            if (grund != null) beendeGesperrt(grund, jetzt);
        }
    }

    /** Unter {@link #SPERRE}: Sitzung beenden, Band weg, Rückfrage weg, Protokoll. */
    private static void beendeGesperrt(String grund, long jetzt) {
        Sitzung s = aktuell;
        if (s == null) return;
        aktuell = null;
        endeId = s.id;
        endeGrund = grund;
        Geraet g = geraet();
        final boolean warLaufend = s.laeuft;
        final String ref = s.ref;
        // Band und Rückfrage nicht unter der Sperre schließen (Brücke/am-Aufruf kann dauern)
        Thread t = new Thread(() -> {
            try {
                if (warLaufend) g.band(false, null, null);
                else g.rueckfrageWeg(ref);
            } catch (Throwable ignored) {
            }
        }, "fernansicht-ende");
        t.setDaemon(true);
        t.start();
        BefehlsLog.ereignis("fernansicht.ende." + grund, "ok", s.wer.equals("login") ? null : s.wer, s.name);
    }

    private static synchronized void starteSicherPruefer() {
        if (pruefer != null) return;
        pruefer = java.util.concurrent.Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "fernansicht-pruefer");
            t.setDaemon(true);
            return t;
        });
        pruefer.scheduleWithFixedDelay(() -> {
            try {
                pruefen(System.currentTimeMillis());
            } catch (Throwable ignored) {
            }
        }, 5, 5, java.util.concurrent.TimeUnit.SECONDS);
    }

    // ------------------------------------------------------------------ Hilfen

    static String text(String grund) {
        switch (grund) {
            case FernansichtRegel.G_RECHT:
                return Messages.text("fernansicht.recht_fehlt",
                        "Fernansicht-Recht fehlt – am Autobildschirm unter Gekoppelte Geräte einschalten (nur Besitzer-Handy).");
            case FernansichtRegel.G_UNVERSCHLUESSELT:
                return Messages.text("fernansicht.unverschluesselt",
                        "Fernansicht nur verschlüsselt über die Panoptes-Brücke oder Tailscale.");
            case FernansichtRegel.G_AM_DISPLAY:
                return Messages.text("fernansicht.am_display", "Am Autobildschirm selbst braucht es keine Fernansicht.");
            case FernansichtRegel.G_KOPPLUNG:
                return Messages.text("fernansicht.kopplung", "Nicht für gekoppelte Dienste.");
            case "belegt":
                return Messages.text("fernansicht.belegt", "Gerade sieht schon jemand anderes zu.");
            case "fahrt":
                return Messages.text("fernansicht.fahrt", "Während der Fahrt nur ansehen – bedienen geht, wenn das Auto in P steht.");
            case "display_nicht_erreichbar":
                return Messages.text("fernansicht.display_fehlt", "Die Rückfrage konnte am Autobildschirm nicht gezeigt werden.");
            case FernansichtRegel.ENDE_HINWEIS:
                return Messages.text("fernansicht.hinweis_fehlt",
                        "Der Hinweis am Autobildschirm lässt sich nicht zeigen – deshalb keine Fernansicht.");
            case "kein_bild":
                return Messages.text("fernansicht.kein_bild", "Kein Bild – ist der Bildschirm im Auto aus?");
            case "kein_eingabefeld":
                return Messages.text("fernansicht.kein_eingabefeld", "Erst ein Eingabefeld antippen, dann Text senden.");
            case "a11y_fehlt":
                return Messages.text("fernansicht.text_geht_nicht", "Text eingeben geht nur mit eingeschaltetem Panoptes-Bedienungsdienst.");
            case FernansichtRegel.ENDE_ABGELEHNT:
                return Messages.text("fernansicht.abgelehnt", "Am Autobildschirm abgelehnt.");
            case FernansichtRegel.ENDE_ABGELAUFEN:
                return Messages.text("fernansicht.nicht_bestaetigt", "Am Autobildschirm nicht rechtzeitig bestätigt.");
            case FernansichtRegel.ENDE_DISPLAY:
                return Messages.text("fernansicht.am_display_beendet", "Am Autobildschirm beendet.");
            case FernansichtRegel.ENDE_LEERLAUF:
            case FernansichtRegel.ENDE_ZEIT:
                return Messages.text("fernansicht.zeit_um", "Fernansicht beendet (Zeit abgelaufen). Bitte neu starten.");
            case FernansichtRegel.ENDE_RECHT:
                return Messages.text("fernansicht.recht_entzogen", "Fernansicht beendet: Recht entzogen.");
            case "nur_display":
                return Messages.text("fernansicht.nur_display", "Das geht nur direkt am Autobildschirm.");
            default:
                return Messages.text("fernansicht.beendet", "Fernansicht beendet.");
        }
    }

    private static JSONObject fehler(String grund) throws Exception {
        return new JSONObject().put("ok", false).put("grund", grund);
    }

    private static JSONObject json(String body) {
        try {
            return new JSONObject(body == null || body.trim().isEmpty() ? "{}" : body);
        } catch (Exception e) {
            return new JSONObject();
        }
    }

    private static String query(String path) {
        int q = path.indexOf('?');
        return q < 0 ? "" : path.substring(q + 1);
    }

    static String param(String query, String name) {
        if (query == null) return null;
        for (String teil : query.split("&")) {
            int e = teil.indexOf('=');
            if (e > 0 && teil.substring(0, e).equals(name)) return teil.substring(e + 1);
        }
        return null;
    }

    private static int zahl(String s) {
        try {
            return s == null ? 0 : Integer.parseInt(s);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static String hex(int bytes) {
        byte[] b = new byte[bytes];
        ZUFALL.nextBytes(b);
        StringBuilder sb = new StringBuilder(bytes * 2);
        for (byte x : b) sb.append(String.format(java.util.Locale.ROOT, "%02x", x & 0xFF));
        return sb.toString();
    }

    // ------------------------------------------------------------------ Gerät (Daemon)

    static final class Echt implements Geraet {
        private static final String DATEI = "fernansicht.json";

        public boolean gangP() {
            try {
                return at.greenchili.surfmate.communication.VehicleCommunicationSafety.isParked();
            } catch (Throwable t) {
                return false;
            }
        }

        public double kmh() {
            try {
                return at.greenchili.surfmate.byd.Stillstand.tempoJetzt(
                        at.greenchili.surfmate.byd.BydDataCollector.getInstance().getData());
            } catch (Throwable t) {
                return Double.NaN;
            }
        }

        public Bild bild(int breite, int qualitaet) {
            at.greenchili.surfmate.surveillance.DisplayScreenshot.Jpeg j =
                    at.greenchili.surfmate.surveillance.DisplayScreenshot.headUnitJpeg(
                            at.greenchili.surfmate.daemon.CameraDaemon.getAppContext(), breite, qualitaet);
            return new Bild(j.daten, j.breite, j.hoehe, j.fehler);
        }

        public int[] displayGroesse() {
            android.graphics.Point p = at.greenchili.surfmate.surveillance.DisplayScreenshot.headUnitGroesse(
                    at.greenchili.surfmate.daemon.CameraDaemon.getAppContext());
            return new int[]{p.x, p.y};
        }

        public String eingabe(String art, int x, int y, int x2, int y2, long dauerMs, String taste, String text) {
            // zuerst der vorhandene Bedienungsdienst im App-Prozess (dispatchGesture), sonst „input“ als shell
            try {
                JSONObject b = new JSONObject().put("command", "fernansicht_eingabe").put("art", art)
                        .put("x", x).put("y", y).put("x2", x2).put("y2", y2).put("dauerMs", dauerMs)
                        .put("taste", taste).put("text", text);
                RemoteDevViewBridgeClient.Response r = new RemoteDevViewBridgeClient().send(b);
                if (r != null && r.metadata.optBoolean("success", false)) return null;
                // Dienst da, Eingabe ging aber nicht (z. B. kein Eingabefeld): ehrlich melden, nicht doppelt tippen
                if (r != null && !"a11y_fehlt".equals(r.metadata.optString("grund", "a11y_fehlt"))) {
                    return r.metadata.optString("grund", "fehlgeschlagen");
                }
            } catch (Throwable ignored) {
            }
            if (FernansichtRegel.E_TEXT.equals(art)) return "a11y_fehlt";
            String[] cmd = FernansichtRegel.inputBefehl(art, x, y, x2, y2, dauerMs, taste);
            if (cmd == null) return "eingabe_ungueltig";
            try {
                Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
                boolean fertig = p.waitFor(5, java.util.concurrent.TimeUnit.SECONDS);
                if (!fertig) {
                    p.destroyForcibly();
                    return "fehlgeschlagen";
                }
                return p.exitValue() == 0 ? null : "fehlgeschlagen";
            } catch (Throwable t) {
                return "fehlgeschlagen";
            }
        }

        public boolean band(boolean an, String text, String knopf) {
            try {
                JSONObject b = new JSONObject().put("command", "fernansicht_band").put("an", an);
                if (text != null) b.put("text", text);
                if (knopf != null) b.put("knopf", knopf);
                RemoteDevViewBridgeClient.Response r = new RemoteDevViewBridgeClient().send(b);
                return r != null && r.metadata.optBoolean("sichtbar", false);
            } catch (Throwable t) {
                return false;
            }
        }

        public boolean rueckfrage(String ref, String titel, String text, String erlauben, String ablehnen, int sek) {
            return at.greenchili.surfmate.byd.MessageOverlayController.showRueckfrage(ref, RUECKFRAGE_PRAEFIX + ref,
                    titel, text, erlauben, ablehnen, sek);
        }

        public void rueckfrageWeg(String ref) {
            at.greenchili.surfmate.byd.MessageOverlayController.dismissKopplung(ref);
        }

        private static java.io.File datei() {
            return new java.io.File(at.greenchili.surfmate.util.DaemonStorage.path(DATEI));
        }

        /** Eigene Datei statt Gesamt-Konfiguration: so kann kein Einstellungs-Weg sie aus der Ferne einschalten. */
        public boolean dauerErlaubnis() {
            try {
                java.io.File f = datei();
                if (!f.isFile() || f.length() > 4096) return false;
                String s = new String(java.nio.file.Files.readAllBytes(f.toPath()), java.nio.charset.StandardCharsets.UTF_8);
                return new JSONObject(s).optBoolean("dauerErlaubnis", false);
            } catch (Throwable t) {
                return false;
            }
        }

        public boolean dauerErlaubnisSetzen(boolean an) {
            try {
                java.io.File f = datei();
                java.io.File tmp = new java.io.File(f.getPath() + ".tmp");
                java.nio.file.Files.write(tmp.toPath(), new JSONObject().put("dauerErlaubnis", an).toString()
                        .getBytes(java.nio.charset.StandardCharsets.UTF_8));
                return tmp.renameTo(f) && dauerErlaubnis() == an;
            } catch (Throwable t) {
                return false;
            }
        }

        public String art(String kid) {
            return at.greenchili.surfmate.auth.Kopplungen.get().art(kid);
        }

        public boolean hatRecht(String kid, String recht) {
            return at.greenchili.surfmate.auth.Kopplungen.get().hatRecht(kid, recht);
        }

        public String name(String kid) {
            return at.greenchili.surfmate.auth.Kopplungen.get().anzeigeName(kid);
        }
    }
}
