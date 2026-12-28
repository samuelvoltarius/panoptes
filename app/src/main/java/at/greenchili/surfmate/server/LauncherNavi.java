package at.greenchili.surfmate.server;

import at.greenchili.surfmate.logging.DaemonLogger;
import at.greenchili.surfmate.navmap.nav.FahrtRoute;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * 0.1.43.64 Navigieren im Launcher (28.12.2026). Nur für die Launcher-APK ({@link LauncherAufrufer}), nur am Auto:
 *
 * <ul>
 *   <li>{@code POST /api/launcher/v1/navi/suche {q}}: Ortssuche über den eigenen Planer, nur im Stand (409 {@code fahrt});</li>
 *   <li>{@code POST …/plan {ziel}}: Vorschau. Start und Ladestand setzt der Kern ein; zurück kommen nur Zahlen, Namen der
 *       Ladestopps und eine Nummer. Der Plan selbst bleibt hier im Speicher;</li>
 *   <li>{@code POST …/start {nr}} bzw. {@code {ziel}}: Führungsdienst der App starten; {@code …/auslassen}, {@code …/ende}.</li>
 * </ul>
 *
 * Ladestopps des Plans gehen als Zwischenziele mit (höchstens {@link #MAX_ZWISCHEN}, Grenze des Planers); hat der Plan mehr,
 * sagt {@code gefuehrt} dem Launcher, wie viele die Führung anfährt.
 *
 * Suchtext und Koordinaten stehen nur im Körper der Anfragen und im Speicher, nie in URL, Log oder Befehlszeile: Der Dienst
 * bekommt über {@code am} nur eine Einmal-Kennung und holt sich den Auftrag damit über Loopback ({@link #auftragAbholen}).
 * Keine Fahrzeugbefehle.
 */
final class LauncherNavi {

    static final String PFAD = "/api/launcher/v1/navi/";
    static final int MAX_ZWISCHEN = 5;
    static final long PLAN_GILT_MS = 30 * 60_000L;
    static final long KENNUNG_GILT_MS = 60_000L;
    /** So lange darf es vom „Los“ bis zur ersten Meldung des Dienstes dauern (App-Start, Route über LTE). */
    static final long START_MAX_MS = 90_000L;
    static final long FEHLER_ZEIGEN_MS = 60_000L;
    /** Wie navi.html: ab 1,5 m/s keine Texteingabe. */
    static final double FAHRT_AB_KMH = 5.4;
    private static final int MAX_KOERPER = 2048;

    private static final DaemonLogger logger = DaemonLogger.getInstance("LauncherNavi");

    /** Außenwelt, im Test nachgebaut. */
    interface Welt {
        /** Antwort von {@code /api/navi/<op>}: {Code, Text}. */
        Object[] planer(String op, JSONObject koerper);
        double[] position();
        Double ladestand();
        /** Tempo in km/h, null = unbekannt. */
        Double tempo(long jetzt);
        boolean planerVerbunden();
        void dienst(String aktion, String kennung);
        boolean routeAktiv();
        /** Am Ziel steht die Route noch kurz da; „Beenden“ räumt sie gleich weg. */
        void angekommenWeg();
    }

    static volatile Welt welt = new Echt();

    private static final Map<String, Deque<Long>> ZEITEN = new HashMap<>();
    private static final SecureRandom ZUFALL = new SecureRandom();

    private static String planNr;
    private static JSONObject planAuftrag;
    private static long planMs;
    private static String kennung;
    private static String auftrag;
    private static long auftragMs;
    private static String zustand;
    private static String grund;
    private static long zustandMs;
    private static int zwischen;

    private LauncherNavi() {}

    static synchronized void leerenFuerTest() {
        ZEITEN.clear();
        planNr = null; planAuftrag = null; kennung = null; auftrag = null; zustand = null; grund = null; zwischen = 0;
    }

    /** Antwort {@code {status, json}}. */
    static Object[] ausfuehren(String teil, String body, long jetzt) throws Exception {
        JSONObject b;
        try {
            b = body == null || body.isEmpty() ? new JSONObject() : body.length() > MAX_KOERPER ? null : new JSONObject(body);
        } catch (Exception e) {
            b = null;
        }
        if (b == null) return nein(400, "json");
        switch (teil) {
            case "suche": return suche(b, jetzt);
            case "plan": return plan(b, jetzt);
            case "start": return start(b, jetzt);
            case "auslassen":
                if (!ratenlimit("auslassen", 6, jetzt)) return nein(429, "zu_oft");
                welt.dienst("AUSLASSEN", null);
                return ja();
            case "ende":
                synchronized (LauncherNavi.class) { zustand = null; grund = null; kennung = null; auftrag = null; }
                welt.angekommenWeg();
                welt.dienst("ENDE", null);
                return ja();
            default: return nein(404, "pfad");
        }
    }

    private static Object[] ja() throws Exception { return new Object[]{200, new JSONObject().put("ok", true)}; }

    private static Object[] nein(int code, String grund) throws Exception {
        return new Object[]{code, new JSONObject().put("ok", false).put("grund", grund)};
    }

    /** Höchstens {@code je Minute} Aufrufe je Art. */
    private static synchronized boolean ratenlimit(String art, int jeMinute, long jetzt) {
        Deque<Long> z = ZEITEN.get(art);
        if (z == null) ZEITEN.put(art, z = new ArrayDeque<>());
        while (!z.isEmpty() && jetzt - z.peekFirst() > 60_000L) z.pollFirst();
        if (z.size() >= jeMinute) return false;
        z.addLast(jetzt);
        return true;
    }

    // ---------- Suche ----------

    private static Object[] suche(JSONObject b, long jetzt) throws Exception {
        Double kmh = welt.tempo(jetzt);
        if (kmh != null && kmh > FAHRT_AB_KMH) return nein(409, "fahrt");
        String q = b.optString("q", "").trim();
        if (q.length() < 3 || q.length() > 80) return nein(400, "text");
        if (!ratenlimit("suche", 30, jetzt)) return nein(429, "zu_oft");
        Object[] r = welt.planer("orte", new JSONObject().put("q", q).put("limit", 6));
        if ((int) r[0] != 200) return nein((int) r[0] == 429 ? 429 : 502, (int) r[0] == 429 ? "zu_oft" : "kein_netz");
        JSONArray roh = json((String) r[1]).optJSONArray("orte");
        JSONArray orte = new JSONArray();
        for (int i = 0; roh != null && i < roh.length() && orte.length() < 6; i++) {
            JSONObject o = roh.optJSONObject(i);
            String kurz = o == null ? "" : o.optString("kurz", "").trim(), voll = o == null ? "" : o.optString("name", "").trim();
            JSONObject z = punkt(o, kurz.isEmpty() ? voll : kurz);
            if (z == null) continue;
            if (!voll.isEmpty() && !voll.equals(z.optString("name"))) z.put("zusatz", kuerze(voll, 120));
            orte.put(z);
        }
        return new Object[]{200, new JSONObject().put("ok", true).put("orte", orte)};
    }

    // ---------- Vorschau ----------

    private static Object[] plan(JSONObject b, long jetzt) throws Exception {
        JSONObject ziel = punkt(b.optJSONObject("ziel"), null);
        if (ziel == null) return nein(400, "ziel");
        double[] pos = welt.position();
        if (pos == null) return nein(409, "keine_position");
        if (!ratenlimit("plan", 8, jetzt)) return nein(429, "zu_oft");
        Double soc = welt.ladestand();
        JSONObject k = new JSONObject()
                .put("start", new JSONArray().put(runde5(pos[0])).put(runde5(pos[1])))
                .put("ziel", new JSONArray().put(runde5(ziel.getDouble("lat"))).put(runde5(ziel.getDouble("lon"))))
                .put("soc_start", "auto").put("_soc_jetzt", soc == null ? JSONObject.NULL : (Object) Math.round(soc))
                .put("soc_ziel_min", 10).put("fahrzeug", JSONObject.NULL);
        Object[] r = welt.planer("plan", k);
        JSONObject d = json((String) r[1]);
        if ((int) r[0] != 200 || d.optJSONObject("route") == null) {
            if ((int) r[0] == 429) return nein(429, "zu_oft");
            Object[] aus = nein(502, "kein_plan");
            String text = d.optString("fehler", "").trim();
            if (!text.isEmpty()) ((JSONObject) aus[1]).put("text", kuerze(text, 200));
            return aus;
        }
        JSONObject a = vorschau(d);
        List<JSONObject> halte = ladestopps(d);
        JSONArray etappen = new JSONArray();
        for (JSONObject h : halte.subList(0, Math.min(MAX_ZWISCHEN, halte.size())))
            etappen.put(new JSONObject().put("art", "zwischenziel").put("name", h.optString("name")).put("lat", h.get("lat")).put("lon", h.get("lon")));
        JSONObject auftragNeu = new JSONObject().put("ziel", ziel).put("etappen", etappen);
        if (!d.isNull("plan_id") && !d.optString("plan_id").isEmpty()) auftragNeu.put("plan_id", d.optString("plan_id"));
        String nr = zufall(8);
        synchronized (LauncherNavi.class) { planNr = nr; planAuftrag = auftragNeu; planMs = jetzt; }
        return new Object[]{200, a.put("ok", true).put("nr", nr).put("ziel", ziel.optString("name"))
                .put("gefuehrt", etappen.length()).put("verbunden", welt.planerVerbunden())};
    }

    /** Nur Zahlen und Namen aus der Planer-Antwort, keine Koordinate. Fahrzeit und Ladezeit zusammen = Dauer. */
    static JSONObject vorschau(JSONObject d) throws Exception {
        JSONObject route = d.optJSONObject("route");
        JSONArray stopps = new JSONArray();
        double laden = 0;
        for (JSONObject h : ladestopps(d)) {
            JSONObject s = new JSONObject().put("name", h.optString("name"));
            for (String f : new String[]{"km", "kw", "akku_an", "akku_ab", "min"}) s.put(f, h.has(f) ? h.get(f) : JSONObject.NULL);
            laden += h.optDouble("min", 0);
            stopps.put(s);
        }
        double fahrt = route == null ? Double.NaN : route.optDouble("minuten", Double.NaN);
        double km = route == null ? Double.NaN : route.optDouble("km", Double.NaN);
        // Reicht der Akku nicht, liefert der Planer nicht_fahrbar (Objekt mit Begründung); soc_ankunft sagt dann nichts mehr aus
        boolean fahrbar = d.isNull("nicht_fahrbar");
        double an = fahrbar ? d.optDouble("soc_ankunft", Double.NaN) : Double.NaN;
        return new JSONObject().put("km", zahl(km)).put("min", zahl(fahrt + laden)).put("lade_min", Math.round(laden))
                .put("akku_an", zahl(an)).put("stopps", stopps).put("fahrbar", fahrbar);
    }

    /** Ladestopps mit gültiger Lage in Fahrreihenfolge. */
    private static List<JSONObject> ladestopps(JSONObject d) throws Exception {
        JSONArray roh = d.optJSONArray("stopps");
        List<JSONObject> l = new ArrayList<>();
        for (int i = 0; roh != null && i < roh.length(); i++) {
            JSONObject st = roh.optJSONObject(i), s = st == null ? null : st.optJSONObject("saeule");
            JSONObject p = punkt(s, null);
            if (p == null) continue;
            lege(p, "km", s, "km_auf_route"); lege(p, "kw", s, "kw");
            lege(p, "akku_an", st, "soc_vorher"); lege(p, "akku_ab", st, "soc_nachher"); lege(p, "min", st, "ladedauer_min");
            l.add(p);
        }
        Collections.sort(l, (x, y) -> Double.compare(x.optDouble("km", 0), y.optDouble("km", 0)));
        return l;
    }

    private static void lege(JSONObject ziel, String name, JSONObject quelle, String feld) throws Exception {
        double v = quelle.optDouble(feld, Double.NaN);
        if (!Double.isNaN(v) && !Double.isInfinite(v) && v >= 0) ziel.put(name, Math.round(v * 10) / 10.0);
    }

    private static Object zahl(double v) {
        return Double.isNaN(v) || Double.isInfinite(v) || v < 0 ? JSONObject.NULL : (Object) (Math.round(v * 10) / 10.0);
    }

    // ---------- Führung ----------

    private static Object[] start(JSONObject b, long jetzt) throws Exception {
        JSONObject a;
        String nr = b.optString("nr", "");
        if (!nr.isEmpty()) {
            synchronized (LauncherNavi.class) {
                a = nr.equals(planNr) && jetzt - planMs >= 0 && jetzt - planMs <= PLAN_GILT_MS ? planAuftrag : null;
            }
            if (a == null) return nein(409, "plan_alt");
        } else {
            JSONObject ziel = punkt(b.optJSONObject("ziel"), null);
            if (ziel == null) return nein(400, "ziel");
            a = new JSONObject().put("ziel", ziel).put("etappen", new JSONArray());
        }
        if (!welt.planerVerbunden()) return nein(409, "planer_verbinden");
        if (welt.position() == null) return nein(409, "keine_position");
        if (!ratenlimit("start", 6, jetzt)) return nein(429, "zu_oft");
        String k = zufall(16);
        synchronized (LauncherNavi.class) {
            kennung = k; auftrag = a.toString(); auftragMs = jetzt;
            zustand = "startet"; grund = null; zustandMs = jetzt; zwischen = a.optJSONArray("etappen").length();
        }
        welt.dienst("START", k);
        return ja();
    }

    /** Der Führungsdienst holt seinen Auftrag: genau einmal, nur mit der Kennung aus dem Start, höchstens eine Minute lang. */
    static synchronized String auftragAbholen(String k, long jetzt) {
        if (kennung == null || k == null || !kennung.equals(k)) return null;
        String a = jetzt - auftragMs >= 0 && jetzt - auftragMs <= KENNUNG_GILT_MS ? auftrag : null;
        kennung = null; auftrag = null;
        return a;
    }

    /** Meldung des Dienstes: {@code {zustand: laeuft|fehler, grund?, zwischen?}}; nur Kennwörter. */
    static synchronized boolean melden(JSONObject j, long jetzt) {
        String z = j.optString("zustand", ""), g = j.optString("grund", "");
        if (!"laeuft".equals(z) && !"fehler".equals(z)) return false;
        if (!g.isEmpty() && !g.matches("[a-z_]{1,30}")) return false;
        zustand = z; grund = g.isEmpty() ? null : g; zustandMs = jetzt;
        if (j.has("zwischen")) zwischen = Math.max(0, Math.min(MAX_ZWISCHEN, j.optInt("zwischen")));
        return true;
    }

    /** Die Führung hat aufgehört ({@code form: null}); ein Fehler bleibt noch kurz lesbar. */
    static synchronized void routeWeg() {
        if ("laeuft".equals(zustand)) { zustand = null; grund = null; zwischen = 0; }
    }

    /** {@code fuehrung} in {@code GET /api/launcher/v1/fahrt}: {@code {zustand, grund, zwischen}} oder null. */
    static synchronized JSONObject stand(long jetzt) throws Exception {
        if (zustand == null) return null;
        long alter = jetzt - zustandMs;
        // Die Route läuft, nur die Meldung „läuft“ ging verloren: kein Fehler
        if ("startet".equals(zustand) && alter > START_MAX_MS && welt.routeAktiv()) { zustand = "laeuft"; zustandMs = jetzt; alter = 0; }
        if ("startet".equals(zustand) && alter > START_MAX_MS) { zustand = "fehler"; grund = "keine_antwort"; zustandMs = jetzt; alter = 0; }
        if ("fehler".equals(zustand) && alter > FEHLER_ZEIGEN_MS) {
            if (!welt.routeAktiv()) { zustand = null; grund = null; return null; }
            zustand = "laeuft"; grund = null;
        }
        return new JSONObject().put("zustand", zustand).put("grund", grund == null ? JSONObject.NULL : grund).put("zwischen", zwischen);
    }

    /** {@code summary.fuehrung}: soll der Launcher den Fahrtstand abfragen? Kein Ort, kein Name. */
    static synchronized boolean aktiv() {
        return zustand != null || welt.routeAktiv();
    }

    // ---------- Hilfen ----------

    private static JSONObject punkt(JSONObject o, String name) throws Exception {
        if (o == null) return null;
        double lat = o.optDouble("lat", Double.NaN), lon = o.optDouble("lon", o.optDouble("lng", Double.NaN));
        if (Double.isNaN(lat) || Double.isNaN(lon) || Math.abs(lat) > 90 || Math.abs(lon) > 180 || (lat == 0 && lon == 0)) return null;
        return new JSONObject().put("name", kuerze(name == null ? o.optString("name", "").trim() : name, 80)).put("lat", lat).put("lon", lon);
    }

    private static String kuerze(String s, int max) { return s.length() > max ? s.substring(0, max) : s; }

    private static double runde5(double v) { return Math.round(v * 1e5) / 1e5; }

    private static JSONObject json(String s) {
        try { return new JSONObject(s == null ? "{}" : s); } catch (Exception e) { return new JSONObject(); }
    }

    private static String zufall(int bytes) {
        byte[] r = new byte[bytes];
        ZUFALL.nextBytes(r);
        StringBuilder sb = new StringBuilder();
        for (byte x : r) sb.append(String.format(java.util.Locale.ROOT, "%02x", x & 0xff));
        return sb.toString();
    }

    /** Körper aus einer Antwort, wie {@link HttpResponse#sendJson} sie schreibt: {Code, Text}. */
    static Object[] zerlege(byte[] roh) {
        String s = new String(roh, StandardCharsets.UTF_8);
        int i = s.indexOf("\r\n\r\n");
        int code = 502;
        try { code = Integer.parseInt(s.split(" ", 3)[1]); } catch (Exception ignored) { }
        return new Object[]{code, i < 0 ? "" : s.substring(i + 4)};
    }

    /** Befehl für den Führungsdienst; {@code am} bekommt nur Aktion und Kennung. */
    static List<String> befehl(String aktion, String kennung) {
        List<String> l = new ArrayList<>(java.util.Arrays.asList("am", "start-foreground-service", "-n",
                at.greenchili.surfmate.BuildConfig.APPLICATION_ID + "/at.greenchili.surfmate.navmap.NaviDienst",
                "-a", "at.greenchili.surfmate.navi." + aktion));
        if (kennung != null) { l.add("--es"); l.add("kennung"); l.add(kennung); }
        return l;
    }

    private static final class Echt implements Welt {
        @Override
        public Object[] planer(String op, JSONObject koerper) {
            try {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                NaviApiHandler.handle("POST", "/api/navi/" + op, koerper.toString(), out);
                return zerlege(out.toByteArray());
            } catch (Exception e) {
                logger.warn("Planer (" + op + "): " + e.getClass().getSimpleName());
                return new Object[]{502, ""};
            }
        }

        @Override
        public double[] position() { return NaviApiHandler.autoPosition(); }

        @Override
        public Double ladestand() {
            try {
                at.greenchili.surfmate.monitor.BatterySocData s =
                        at.greenchili.surfmate.monitor.VehicleDataMonitor.getInstance().getBatterySoc();
                return s == null ? null : (Double) (double) s.socPercent;
            } catch (Throwable t) {
                return null;
            }
        }

        @Override
        public Double tempo(long jetzt) {
            try {
                at.greenchili.surfmate.byd.BydVehicleData vd = at.greenchili.surfmate.byd.BydDataCollector.getInstance().getData();
                Object v = LauncherApiHandler.speedOrNull(vd == null ? Double.NaN : vd.speedKmh);
                if (v instanceof Number) return ((Number) v).doubleValue();
            } catch (Throwable ignored) { }
            try {
                at.greenchili.surfmate.monitor.GpsMonitor g = at.greenchili.surfmate.monitor.GpsMonitor.getInstance();
                long alter = jetzt - g.getLastUpdate();
                if (g.getLastUpdate() > 0 && alter >= 0 && alter < 15_000L) return g.getSpeed() * 3.6;
            } catch (Throwable ignored) { }
            return null;
        }

        @Override
        public boolean planerVerbunden() { return NaviApiHandler.kopfQuelle.get() != null; }

        @Override
        public boolean routeAktiv() { return FahrtRoute.LAUFZEIT.aktiv(); }

        @Override
        public void angekommenWeg() { if (!FahrtRoute.LAUFZEIT.fuehrt()) FahrtRoute.LAUFZEIT.leeren(); }

        @Override
        public void dienst(String aktion, String kennung) {
            Thread t = new Thread(() -> {
                Process p = null;
                try {
                    p = new ProcessBuilder(befehl(aktion, kennung)).redirectErrorStream(true)
                            .redirectOutput(new java.io.File("/dev/null")).start();
                    if (!p.waitFor(15, TimeUnit.SECONDS)) {
                        p.destroyForcibly();
                        logger.warn("Führungsdienst " + aktion + ": am antwortet nicht");
                    } else if (p.exitValue() != 0) {
                        logger.warn("Führungsdienst " + aktion + ": am Ende " + p.exitValue());
                    }
                } catch (Exception e) {
                    if (p != null) p.destroyForcibly();
                    logger.warn("Führungsdienst " + aktion + ": " + e.getClass().getSimpleName());
                }
            }, "LauncherNavi");
            t.setDaemon(true);
            t.start();
        }
    }
}
