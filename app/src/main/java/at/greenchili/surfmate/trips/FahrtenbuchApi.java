package at.greenchili.surfmate.trips;

import at.greenchili.surfmate.config.UnifiedConfigManager;
import at.greenchili.surfmate.server.HttpResponse;
import at.greenchili.surfmate.server.Messages;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 0.1.43.51 Fahrtenbuch mit Zweck. Nur für die angemeldete Oberfläche; keine dieser Routen steht in der Erlaubnisliste von
 * {@link at.greenchili.surfmate.server.ExternGuard}, Cockpit, Home Assistant und andere Kopplungen bekommen 403.
 * <ul>
 *   <li>{@code GET /api/trips/zweck?monat=JJJJ-MM} – Fahrten mit Angaben, Lücken, Summen, Einstellungen</li>
 *   <li>{@code GET|POST /api/trips/{id}/zweck} – Angaben einer Fahrt {@code {art, zweck, von, nach}}</li>
 *   <li>{@code POST /api/trips/zweck/einstellungen} {@code {satz, waehrung, orte}}</li>
 *   <li>{@code POST /api/trips/zweck/orte-loeschen}</li>
 *   <li>{@code GET|POST /api/trips/zaehler} {@code {nr: 1|2, was: "start"|"zurueck"}} – Trip 1 / Trip 2</li>
 *   <li>{@code GET /api/trips/{id}/gpx} – Strecke dieser Fahrt als Datei, nur auf Knopfdruck</li>
 *   <li>{@code GET /api/trips/fahrtenbuch?monat=|jahr=|von=&bis=&format=csv|druck|protokoll&sprache=}</li>
 * </ul>
 * Zweck und Orte stehen in keiner Protokollzeile und in keiner anderen Antwort.
 */
public final class FahrtenbuchApi {

    private static final Pattern FAHRT = Pattern.compile("^/api/trips/(\\d{1,18})/zweck$");
    private static final Pattern GPX = Pattern.compile("^/api/trips/(\\d{1,18})/gpx$");
    private static final int HOECHSTENS = 20_000;

    /** Umgebung, damit alles ohne Auto prüfbar ist. */
    interface Umgebung {
        /** null = Fahrtenbuch noch nicht bereit. */
        TripDatabase db();

        JSONObject abschnitt(String name);

        boolean speichern(String name, JSONObject werte);

        /** Eigene Orte (siehe {@code OrteDaemon}); null = keine. */
        JSONArray orte();

        long jetzt();

        /** Kilometerstand jetzt oder {@code <= 0}. */
        double km();

        ZoneId zone();
    }

    private static final Umgebung ECHT = new Umgebung() {
        @Override public TripDatabase db() {
            TripAnalyticsManager m = at.greenchili.surfmate.daemon.CameraDaemon.getTripAnalyticsManager();
            return m == null ? null : m.getDatabase();
        }

        @Override public JSONObject abschnitt(String name) {
            return UnifiedConfigManager.loadConfig().optJSONObject(name);
        }

        @Override public boolean speichern(String name, JSONObject werte) {
            return UnifiedConfigManager.updateSection(name, werte);
        }

        @Override public JSONArray orte() {
            return at.greenchili.surfmate.orte.OrteDaemon.listeOhneAbgleich();
        }

        @Override public long jetzt() {
            return System.currentTimeMillis();
        }

        @Override public double km() {
            return OdometerReader.getInstance().readOdometerKm();
        }

        @Override public ZoneId zone() {
            return ZoneId.systemDefault();
        }
    };

    private FahrtenbuchApi() {}

    private static String pfad(String path) {
        return path.contains("?") ? path.substring(0, path.indexOf('?')) : path;
    }

    public static boolean zustaendig(String path) {
        String p = pfad(path);
        return p.equals("/api/trips/zweck") || p.startsWith("/api/trips/zweck/") || p.equals("/api/trips/fahrtenbuch") || p.equals("/api/trips/zaehler")
                || FAHRT.matcher(p).matches() || GPX.matcher(p).matches();
    }

    public static boolean handle(String method, String path, String body, OutputStream out) throws Exception {
        return handle(method, path, body, out, ECHT);
    }

    static boolean handle(String method, String path, String body, OutputStream out, Umgebung u) throws Exception {
        String p = pfad(path);
        boolean get = "GET".equals(method), post = "POST".equals(method);
        TripDatabase db = u.db();
        if (db == null) return fehler(out, 503, "nicht_bereit");
        FahrtenbuchEinstellung e = FahrtenbuchEinstellung.aus(u.abschnitt(FahrtenbuchEinstellung.ABSCHNITT));
        Matcher m = FAHRT.matcher(p);
        if (m.matches()) {
            if (!get && !post) return fehler(out, 405, "methode");
            TripRecord t = db.getTrip(Long.parseLong(m.group(1)));
            if (t == null) return fehler(out, 404, "fahrt");
            if (post) {
                JSONObject req = json(body);
                FahrtAngaben neu = req == null ? null
                        : FahrtAngabenSpeicher.speichern(db, t.startTime, req, e.orte, u.jetzt());
                if (neu == null) return fehler(out, 400, "eingabe");
            }
            return ok(out, fahrt(db, t, e, u));
        }
        Matcher g = GPX.matcher(p);
        if (g.matches()) {
            if (!get) return fehler(out, 405, "methode");
            TripRecord t = db.getTrip(Long.parseLong(g.group(1)));
            if (t == null) return fehler(out, 404, "fahrt");
            java.io.File f = strecke(t);
            if (f == null) return fehler(out, 410, "datei");
            String name = Gpx.dateiname(t.startTime, u.zone());
            String gpx = Gpx.aus(TelemetryStore.readFromFile(f), name.substring(0, name.length() - 4));
            if (gpx == null) return fehler(out, 404, "punkte");
            HttpResponse.sendBinaryNoStore(out, "application/gpx+xml; charset=utf-8", gpx.getBytes(StandardCharsets.UTF_8),
                    Collections.singletonMap("Content-Disposition", "attachment; filename=\"" + name + "\""));
            return true;
        }
        if (p.equals("/api/trips/zweck") && get) {
            Bereich b = bereich(FahrtenbuchDatei.abfrage(path), u);
            if (b == null) return fehler(out, 400, "zeitraum");
            return ok(out, liste(db, b, e));
        }
        if (p.equals("/api/trips/zweck/einstellungen") && post) {
            JSONObject req = json(body), n = req == null ? null : FahrtenbuchEinstellung.aenderung(req);
            if (n == null) return fehler(out, 400, "eingabe");
            if (!u.speichern(FahrtenbuchEinstellung.ABSCHNITT, n)) return fehler(out, 500, "speichern");
            return ok(out, new JSONObject().put("einstellung",
                    FahrtenbuchEinstellung.aus(u.abschnitt(FahrtenbuchEinstellung.ABSCHNITT)).json()));
        }
        if (p.equals("/api/trips/zweck/orte-loeschen") && post) {
            return ok(out, new JSONObject().put("fahrten", FahrtAngabenSpeicher.orteLoeschen(db)));
        }
        if (p.equals("/api/trips/zaehler") && (get || post)) return zaehler(post ? json(body) : null, post, db, u, out);
        if (p.equals("/api/trips/fahrtenbuch") && get) {
            Map<String, String> a = FahrtenbuchDatei.abfrage(path);
            Bereich b = bereich(a, u);
            if (b == null) return fehler(out, 400, "zeitraum");
            datei(out, blatt(db, b, e), b, a, u.zone());
            return true;
        }
        return fehler(out, get || post ? 404 : 405, "methode");
    }

    private static boolean zaehler(JSONObject req, boolean post, TripDatabase db, Umgebung u, OutputStream out) throws Exception {
        double km = u.km();
        if (post) {
            String k = req == null ? null : TripZaehler.schluessel(req.optInt("nr"));
            String was = k == null ? "" : req.optString("was", "");
            if (!"start".equals(was) && !"zurueck".equals(was)) return fehler(out, 400, "eingabe");
            JSONObject a = u.abschnitt(TripZaehler.ABSCHNITT), alt = a == null ? null : a.optJSONObject(k);
            JSONObject neu = "start".equals(was) ? TripZaehler.start(alt, u.jetzt(), km) : TripZaehler.zurueck(alt);
            if (neu == null) return fehler(out, 409, "kein_voriger");
            if (!u.speichern(TripZaehler.ABSCHNITT, new JSONObject().put(k, neu))) return fehler(out, 500, "speichern");
        }
        JSONObject a = u.abschnitt(TripZaehler.ABSCHNITT), o = new JSONObject();
        for (int nr = 1; nr <= 2; nr++) {
            String k = TripZaehler.schluessel(nr);
            JSONObject z = a == null ? null : a.optJSONObject(k);
            long seit = z == null ? 0 : z.optLong("seit");
            o.put(k, TripZaehler.stand(z, seit > 0 ? fahrten(db, seit, Long.MAX_VALUE) : Collections.emptyList(), km));
        }
        return ok(out, o);
    }

    // ------------------------------------------------------------------ Zeitraum

    static final class Bereich {
        final long von, bis;
        final String marke;

        Bereich(long von, long bis, String marke) {
            this.von = von;
            this.bis = bis;
            this.marke = marke;
        }
    }

    private static Bereich bereich(Map<String, String> a, Umgebung u) {
        String monat = a.get("monat"), jahr = a.get("jahr");
        if (monat != null) {
            long[] g = FahrtenbuchDatei.monat(monat, u.zone());
            return g == null ? null : new Bereich(g[0], g[1], monat);
        }
        String von = a.get("von"), bis = a.get("bis");
        if (jahr != null) {
            if (!jahr.matches("\\d{4}")) return null;
            von = jahr + "-01-01";
            bis = jahr + "-12-31";
        }
        if (von == null || bis == null) return null;
        long[] g = at.greenchili.surfmate.charging.LadeCsv.bereich(von, bis, u.jetzt(), u.zone());
        return g == null ? null : new Bereich(g[0], g[1], jahr != null ? jahr : von + "_" + bis);
    }

    // ------------------------------------------------------------------ Daten

    static List<TripRecord> fahrten(TripDatabase db, long von, long bis) {
        List<TripRecord> l = new ArrayList<>(db.getTripsBetween(von, bis, HOECHSTENS, 0));
        Collections.reverse(l);   // älteste zuerst
        return l;
    }

    /** Lücken, die im Zeitraum bemerkt wurden, samt der Fahrten davor und einer laufenden Fahrt. */
    static List<KilometerLuecke> luecken(TripDatabase db, List<TripRecord> imBereich, long von, long bis) {
        List<TripRecord> l = new ArrayList<>(imBereich);
        l.addAll(db.getTripsBetween(0, von - 1, 20, 0));
        for (TripRecord t : db.getUnfinalizedTrips()) if (t.startTime >= von && t.startTime <= bis) l.add(t);
        List<KilometerLuecke> aus = new ArrayList<>();
        for (KilometerLuecke k : KilometerLuecke.finde(l)) if (k.bisMs >= von && k.bisMs <= bis) aus.add(k);
        return aus;
    }

    /** Summe der nicht aufgezeichneten Kilometer im Zeitraum (Jahresrückblick). */
    public static double nichtAufgezeichnetKm(TripDatabase db, long von, long bis) {
        double km = 0;
        for (KilometerLuecke k : luecken(db, fahrten(db, von, bis), von, bis)) km += k.km();
        return km;
    }

    private static FahrtenbuchZweckDatei.Blatt blatt(TripDatabase db, Bereich b, FahrtenbuchEinstellung e) throws Exception {
        List<TripRecord> f = fahrten(db, b.von, b.bis);
        return FahrtenbuchZweckDatei.blatt(f, FahrtAngabenSpeicher.lesen(db, b.von, b.bis), luecken(db, f, b.von, b.bis),
                FahrtAngabenSpeicher.protokoll(db, b.von, b.bis), e);
    }

    private static JSONObject liste(TripDatabase db, Bereich b, FahrtenbuchEinstellung e) throws Exception {
        List<TripRecord> f = fahrten(db, b.von, b.bis);
        TreeMap<Long, FahrtAngaben> angaben = FahrtAngabenSpeicher.lesen(db, b.von, b.bis);
        List<KilometerLuecke> luecken = luecken(db, f, b.von, b.bis);
        FahrtenbuchZweckDatei.Blatt s = FahrtenbuchZweckDatei.blatt(f, angaben, luecken, Collections.emptyList(), e);
        JSONArray fa = new JSONArray(), lu = new JSONArray();
        for (TripRecord t : f) {
            fa.put(new JSONObject().put("id", t.id).put("start", t.startTime).put("ende", t.endTime)
                    .put("km", FahrtenbuchZweckDatei.km1(t.distanceKm))
                    .put("angaben", FahrtAngabenSpeicher.zu(angaben, t.startTime).json(e.orte)));
        }
        for (KilometerLuecke k : luecken) {
            lu.put(new JSONObject().put("von", k.vonMs).put("bis", k.bisMs).put("km", FahrtenbuchZweckDatei.km1(k.km())));
        }
        return new JSONObject().put("fahrten", fa).put("luecken", lu)
                .put("summe", new JSONObject().put("dienstlich", FahrtenbuchZweckDatei.km1(s.kmDienst))
                        .put("privat", FahrtenbuchZweckDatei.km1(s.kmPrivat)).put("offen", FahrtenbuchZweckDatei.km1(s.kmOffen))
                        .put("offenAnzahl", s.offen).put("luecke", FahrtenbuchZweckDatei.km1(s.kmLuecke)).put("geld", s.geld))
                .put("einstellung", e.json());
    }

    private static JSONObject fahrt(TripDatabase db, TripRecord t, FahrtenbuchEinstellung e, Umgebung u) throws Exception {
        FahrtAngaben a = FahrtAngabenSpeicher.zu(FahrtAngabenSpeicher.lesen(db, t.startTime, t.startTime), t.startTime);
        JSONArray p = new JSONArray();
        for (FahrtAngaben.Aenderung x : FahrtAngabenSpeicher.protokoll(db, t.startTime, t.startTime)) {
            boolean ort = "von".equals(x.feld) || "nach".equals(x.feld);
            if (ort && !e.orte) continue;
            p.put(new JSONObject().put("zeit", x.zeit).put("feld", x.feld).put("alt", x.alt).put("neu", x.neu));
        }
        JSONObject o = new JSONObject().put("angaben", a.json(e.orte)).put("protokoll", p).put("orte", e.orte)
                .put("gpx", t.endTime > 0 && t.startLat != 0 && strecke(t) != null)
                .put("zwecke", new JSONArray(FahrtAngabenSpeicher.letzteZwecke(db, 6)));
        if (e.orte) {
            JSONArray orte = u.orte();
            o.put("vorschlagVon", ortName(orte, t.startLat, t.startLon)).put("vorschlagNach", ortName(orte, t.endLat, t.endLon));
        }
        return o;
    }

    /** Aufzeichnung der Fahrt oder null, wenn die Datei fehlt. */
    private static java.io.File strecke(TripRecord t) {
        if (t.telemetryFilePath == null || t.telemetryFilePath.isEmpty()) return null;
        java.io.File f = new java.io.File(t.telemetryFilePath);
        return f.isFile() ? f : null;
    }

    /** Name des eigenen Orts, in dem der Punkt liegt; "" ohne Treffer oder bei einem als privat markierten Ort. */
    static String ortName(JSONArray orte, double lat, double lon) {
        if (orte == null || lat == 0 || lon == 0) return "";
        String name = "";
        double nah = Double.MAX_VALUE;
        for (int i = 0; i < orte.length(); i++) {
            JSONObject o = orte.optJSONObject(i);
            if (o == null) continue;
            double la = o.optDouble("lat"), dx = Math.toRadians(o.optDouble("lon") - lon) * Math.cos(Math.toRadians(lat));
            double m = Math.hypot(Math.toRadians(la - lat), dx) * 6_371_000;
            if (!(m <= o.optDouble("r", 0)) || m >= nah) continue;
            nah = m;
            JSONObject eig = o.optJSONObject("eigenschaften");
            name = eig != null && eig.optBoolean("privat") ? "" : FahrtAngaben.text(o.optString("name", ""), FahrtAngaben.ORT_MAX);
        }
        return name;
    }

    // ------------------------------------------------------------------ Antworten

    private static void datei(OutputStream out, FahrtenbuchZweckDatei.Blatt b, Bereich z, Map<String, String> a, ZoneId zone)
            throws Exception {
        String s = a.getOrDefault("sprache", "de").toLowerCase(Locale.ROOT);
        final String sprache = s.matches("de|en|fr|it|nl") ? s : "de";
        String format = a.getOrDefault("format", "csv");
        if ("druck".equals(format)) {
            String zeitraum = z.marke.replace("_", " – ");
            byte[] d = Messages.withLocale(sprache, () -> FahrtenbuchZweckDatei.druck(b, zeitraum, sprache, zone))
                    .getBytes(StandardCharsets.UTF_8);
            HttpResponse.sendBinaryNoStore(out, "text/html; charset=utf-8", d, null);
            return;
        }
        boolean protokoll = "protokoll".equals(format);
        byte[] d = Messages.withLocale(sprache, () -> protokoll ? FahrtenbuchZweckDatei.protokollCsv(b, sprache, zone)
                : FahrtenbuchZweckDatei.csv(b, sprache, zone));
        HttpResponse.sendBinaryNoStore(out, "text/csv; charset=utf-8", d, Collections.singletonMap("Content-Disposition",
                "attachment; filename=\"fahrtenbuch-" + (protokoll ? "aenderungen-" : "zweck-") + z.marke + ".csv\""));
    }

    private static JSONObject json(String body) {
        try {
            return new JSONObject(body == null || body.isEmpty() ? "{}" : body);
        } catch (JSONException e) {
            return null;
        }
    }

    private static boolean ok(OutputStream out, JSONObject o) throws Exception {
        HttpResponse.sendJsonNoCors(out, o.put("ok", true).toString());
        return true;
    }

    private static boolean fehler(OutputStream out, int status, String grund) throws Exception {
        HttpResponse.sendJsonNoCors(out, status, "{\"ok\":false,\"grund\":\"" + grund + "\"}");
        return true;
    }
}
