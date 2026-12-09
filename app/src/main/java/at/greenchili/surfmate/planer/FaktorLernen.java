package at.greenchili.surfmate.planer;

import at.greenchili.surfmate.reichweite.Faktor;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * Rundgang 08.12. V-1: Der gelernte Verbrauchsfaktor des Autos geht an den Routenplaner (API_FUER_SURFMATE §2/§2a).
 *
 * <p>Nur mit eigener Einwilligung {@code planner.faktorSenden} (Standard AUS, Text {@code planer.faktorEinwilligung}),
 * nur mit Geräte-Schlüssel des Planers (wie „Zustand senden“) und nur mit gewähltem Fahrzeugprofil.
 * <ol>
 *   <li>Nach jeder Fahrt ohne Laden ({@link #fahrtBeendet}): km, Dauer, Außentemperatur, Höhenmeter auf/ab, Ladestand
 *       und kWh am Anfang/Ende merken – im Auto, ohne Ort und Uhrzeit. Höchstens {@link #MAX_OFFEN} offen.</li>
 *   <li>Im Takt: je offener Fahrt {@code POST modell-verbrauch} (Server speichert nichts) → Verhältnis
 *       {@link Faktor#verhaeltnis} (echte kWh ÷ Modell-kWh, sonst über den Ladestand). Wechselt die Rechenweise
 *       ({@code modell}), beginnt die Liste neu.</li>
 *   <li>Danach genau ein {@code POST mein-faktor} mit {@link Faktor#faktorMeldung} + {@code modell}. Kein Feld
 *       {@code community}: der Community-Median bleibt bei der Wahl im Konto (Standard aus).</li>
 * </ol>
 * Fahrten gehen nie an den Planer, nur der fertige Faktor. Rein bis auf {@link #laufzeit()}.
 *
 * <p><b>0.1.43.40 Autowerte</b> (AUTOWERTE_VERTRAG §1b/§5): derselbe Schalter, kein zweiter Versand. Hat der Fahrer den
 * neuen Satz bestätigt ({@link Umgebung#autowerte()}: Koppel-Seite, Hinweis-Karte oder Einschalten mit dem neuen Text),
 * geht je Fahrt statt {@code modell-verbrauch} genau ein {@code POST fahrt-kennzahlen} ({@link FahrtKennzahlen}:
 * km, kWh, Dauer, Temperatur, Höhenmeter, zufällige {@code fahrt_id}; nur ≥ 10 km und ≥ 8 min, ohne Laden). Das
 * Verhältnis kommt aus der Antwort und füllt dieselbe Liste wie bisher; {@code mein-faktor} bleibt. Netzfehler: später
 * mit derselben {@code fahrt_id}; 400 verwerfen; 404 (Planer ohne den Weg) einmal wie bisher über
 * {@code modell-verbrauch}; 409 = Lernen am Konto aus → Schalter im Auto aus. Schalter aus, nachdem der Planer
 * „an“ bestätigt hatte → einmal {@code autowerte/lernen {"an": false}} (Planer löscht das Gelernte sofort).
 */
public final class FaktorLernen {

    static final int MAX_OFFEN = 20;
    static final long BACKOFF_START_MS = 60_000L;
    static final long BACKOFF_MAX_MS = 60 * 60_000L;
    static final String QUELLE = "panoptes";

    /** Plausibilität wie beim Planer (modell-verbrauch: 10–1500 km, Ø 20–160 km/h). */
    static final double KM_MIN = 10, KM_MAX = 1500, KMH_MIN = 20, KMH_MAX = 160;

    /** Eine beendete Fahrt, nur die Werte für den Modellwert und den Verbrauch. */
    public static final class Fahrt {
        public double km, dauerMin, socStart, socEnde, kwhStart, kwhEnde;
        public Double tempC, aufM, abM;
    }

    public interface Umgebung {
        boolean einwilligung();
        /** Geräte-Schlüssel des Planers (Kopf, Wert) oder null. */
        String[] geraeteToken();
        /** Planer-Profilname oder null. */
        String fahrzeug();
        String autoId();
        JSONObject lade();
        void speichere(JSONObject zustand);
        /** 0.1.43.40: neuer Satz bestätigt – dann fahrt-kennzahlen statt modell-verbrauch (siehe Klassentext). */
        default boolean autowerte() { return false; }
        /** 0.1.43.40: 409 vom Planer (Lernen am Konto aus) – Schalter im Auto ausschalten. */
        default void einwilligungAus() { }
        /** Zufällige Kennung je Fahrt (nie aus Zeit oder Ort). */
        default String zufallsId() { return FahrtKennzahlen.zufall(); }
    }

    private final AutoZustand.Netz netz;
    private final Umgebung env;
    private int netzFehler;
    private long naechsterVersuchMs;
    private String status = "aus";
    /** 0.1.43.41 Versandstatus: letzter Versand je Fahrt (Zeit, Weg, HTTP-Code, Feldnamen), nie Werte. */
    private long letzterVersuchMs, letzterVersandMs;
    private int letzterCode = -1;
    private String letzterWeg;
    private JSONArray letzteTeile;

    public FaktorLernen(AutoZustand.Netz netz, Umgebung env) {
        this.netz = netz;
        this.env = env;
    }

    /** Rein: taugt die Fahrt zum Lernen? (Laden während der Fahrt, zu kurz, unplausibles Tempo → nein) */
    static boolean taugt(Fahrt f) {
        if (f == null || !(f.km >= KM_MIN) || f.km > KM_MAX || !(f.dauerMin > 0)) return false;
        double kmh = f.km / (f.dauerMin / 60.0);
        if (kmh < KMH_MIN || kmh > KMH_MAX) return false;
        if (!(f.socStart > 0) || !(f.socEnde >= 0) || f.socStart > 100) return false;
        return f.socStart > f.socEnde;   // Ladestand gestiegen = unterwegs geladen
    }

    /** Rein: Anfrage an modell-verbrauch (nur Zahlen, kein Ort, keine Zeit). */
    static JSONObject modellAnfrage(String fahrzeug, String autoId, Fahrt f) throws Exception {
        JSONObject b = new JSONObject();
        b.put("fahrzeug", fahrzeug);
        b.put("km", Math.round(f.km * 10) / 10.0);
        b.put("dauer_min", Math.round(f.dauerMin));
        if (f.tempC != null && f.tempC > -45 && f.tempC < 60) b.put("temp_c", Math.round(f.tempC));
        if (f.aufM != null && f.aufM >= 0 && f.aufM < 20_000) b.put("auf_m", Math.round(f.aufM));
        if (f.abM != null && f.abM >= 0 && f.abM < 20_000) b.put("ab_m", Math.round(f.abM));
        if (autoId != null && !autoId.isEmpty()) b.put("auto", autoId);
        return b;
    }

    static JSONObject fahrtJson(Fahrt f) throws Exception {
        JSONObject o = new JSONObject();
        o.put("km", f.km).put("dauer_min", f.dauerMin).put("soc_start", f.socStart).put("soc_ende", f.socEnde)
                .put("kwh_start", f.kwhStart).put("kwh_ende", f.kwhEnde);
        if (f.tempC != null) o.put("temp_c", f.tempC);
        if (f.aufM != null) o.put("auf_m", f.aufM);
        if (f.abM != null) o.put("ab_m", f.abM);
        return o;
    }

    static Fahrt fahrtAus(JSONObject o) {
        Fahrt f = new Fahrt();
        f.km = o.optDouble("km", 0);
        f.dauerMin = o.optDouble("dauer_min", 0);
        f.socStart = o.optDouble("soc_start", 0);
        f.socEnde = o.optDouble("soc_ende", 0);
        f.kwhStart = o.optDouble("kwh_start", 0);
        f.kwhEnde = o.optDouble("kwh_ende", 0);
        if (o.has("temp_c")) f.tempC = o.optDouble("temp_c");
        if (o.has("auf_m")) f.aufM = o.optDouble("auf_m");
        if (o.has("ab_m")) f.abM = o.optDouble("ab_m");
        return f;
    }

    /** Fahrt-Ende aus dem Fahrtenbuch. Ohne Einwilligung bleibt nichts liegen. */
    public synchronized void fahrtBeendet(Fahrt f) {
        if (!env.einwilligung()) return;
        boolean neu = autowerte();
        if (neu ? !FahrtKennzahlen.taugt(f) : !taugt(f)) return;
        try {
            JSONObject fj = fahrtJson(f);
            if (neu) {
                String id = env.zufallsId();
                if (!FahrtKennzahlen.idGueltig(id)) return;
                fj.put("fahrt_id", id);
            }
            JSONObject z = zustand();
            JSONArray offen = z.optJSONArray("offen");
            if (offen == null) offen = new JSONArray();
            JSONArray liste = new JSONArray();
            int ab = Math.max(0, offen.length() - (MAX_OFFEN - 1));
            for (int i = ab; i < offen.length(); i++) liste.put(offen.get(i));
            liste.put(fj);
            z.put("offen", liste);
            env.speichere(z);
            naechsterVersuchMs = 0;
        } catch (Exception ignored) {
            // nichts gemerkt – die nächste Fahrt kommt wieder
        }
    }

    private JSONObject zustand() {
        JSONObject z = null;
        try { z = env.lade(); } catch (Exception ignored) { at.greenchili.surfmate.logging.DaemonLogger.getInstance("FaktorLernen").warn("FaktorLernen.zustand: Ausnahme ignoriert (" + ignored.getClass().getSimpleName() + ")"); }
        return z == null ? new JSONObject() : z;
    }

    /** Ein Takt: offene Fahrten auswerten, dann (falls neu) den Faktor melden. */
    public synchronized void takt(long now) {
        if (!env.einwilligung()) {
            status = "aus";
            JSONObject z = zustand();
            boolean aendern = false;
            if (z.has("offen")) {   // Einwilligung zurückgenommen: liegengebliebene Fahrten verwerfen
                z.remove("offen");
                aendern = true;
            }
            // 0.1.43.40: hatte der Planer „lernen an“ bestätigt, das Gelernte dort einmal löschen lassen
            String[] t = env.geraeteToken();
            if ("an".equals(z.optString("server", "")) && t != null && now >= naechsterVersuchMs) {
                Integer c = lernen(t, false, now);
                if (c != null && (c == 200 || c == 409)) { setze(z, "server", "aus"); aendern = true; }
            }
            if (aendern) env.speichere(z);
            return;
        }
        if (now < naechsterVersuchMs) return;
        String[] token = env.geraeteToken();
        if (token == null) { status = "kein_schluessel"; return; }
        boolean neu = autowerte();
        String fz = env.fahrzeug();
        if (fz == null || fz.isEmpty()) { status = "kein_fahrzeug"; return; }
        String autoId = env.autoId();

        JSONObject z = zustand();
        JSONObject je = z.optJSONObject("profile");
        if (je == null) je = new JSONObject();
        JSONObject p = je.optJSONObject(fz);
        if (p == null) p = new JSONObject();
        List<Double> liste = new ArrayList<>();
        JSONArray v = p.optJSONArray("verhaeltnisse");
        for (int i = 0; v != null && i < v.length(); i++) liste.add(v.optDouble(i));
        String modell = p.optString("modell", "");
        boolean geaendert = p.optBoolean("ungemeldet", false);

        JSONArray offen = z.optJSONArray("offen");
        if (neu && !"an".equals(z.optString("server", ""))) {
            // 0.1.43.40: Lernen am Planer einschalten (einmal; z. B. nach Wieder-Einschalten im Auto)
            Integer c = lernen(token, true, now);
            if (c == null) return;
            if (c == 200) { setze(z, "server", "an"); env.speichere(z); }
        }
        try {
            while (offen != null && offen.length() > 0) {
                JSONObject fo = offen.getJSONObject(0);
                Fahrt f = fahrtAus(fo);
                String fahrtId = fo.optString("fahrt_id", "");
                boolean wieBisher = !neu || fahrtId.isEmpty();
                if (!wieBisher) {
                    // 0.1.43.40: ein Versand je Fahrt – fahrt-kennzahlen statt modell-verbrauch
                    JSONObject anf = FahrtKennzahlen.anfrage(autoId, f, fahrtId);
                    PlanerVerbindung.Antwort a = netz.post(FahrtKennzahlen.OP, token, anf);
                    merke(FahrtKennzahlen.OP, anf, a, now);
                    if (!antwortOk(a, now)) break;
                    if (a.code == 409) {
                        z.remove("offen");
                        setze(z, "server", "aus");
                        env.speichere(z);
                        env.einwilligungAus();
                        status = "am_konto_aus";
                        return;
                    }
                    if (a.code == 200 && !a.body.optBoolean("doppelt", false)) {
                        String m = a.body.optString("modell", "physik-1");
                        if (!m.equals(modell)) { liste.clear(); modell = m; }
                        double r = a.body.optDouble("verhaeltnis", Double.NaN);
                        if (!Double.isNaN(r) && r >= 0.5 && r <= 2.0) {
                            liste = Faktor.verhaeltnisAnhaengen(liste, r);
                            geaendert = true;
                        }
                        JSONObject g = a.body.optJSONObject("gelernt");
                        if (g != null) {
                            JSONObject kurz = new JSONObject();
                            if (g.has("faktor")) kurz.put("faktor", g.optDouble("faktor"));
                            kurz.put("fahrten", g.optInt("fahrten", 0));
                            kurz.put("aktiv", g.optBoolean("aktiv", false));
                            z.put("gelernt", kurz);
                        }
                    }
                    // 404: Planer kennt den Weg nicht – diese Fahrt wie bisher; sonst (200/400) erledigt
                    wieBisher = a.code == 404;
                }
                if (wieBisher) {
                    JSONObject anf = modellAnfrage(fz, autoId, f);
                    PlanerVerbindung.Antwort a = netz.post("modell-verbrauch", token, anf);
                    merke("modell-verbrauch", anf, a, now);
                    if (!antwortOk(a, now)) break;
                    if (a.code == 200) {
                        String m = a.body.optString("modell", "physik-1");
                        if (!m.equals(modell)) { liste.clear(); modell = m; }
                        Double kwh = f.kwhStart > 0 && f.kwhEnde > 0 && f.kwhStart > f.kwhEnde
                                ? f.kwhStart - f.kwhEnde : null;
                        Double r = Faktor.verhaeltnis(a.body.optDouble("modell_kwh", Double.NaN), kwh,
                                a.body.has("akku_kwh") ? a.body.optDouble("akku_kwh") : null, f.socStart, f.socEnde);
                        if (r != null) {
                            liste = Faktor.verhaeltnisAnhaengen(liste, r);
                            geaendert = true;
                        }
                    }
                }
                // 200 oder 400 (unplausibel/unbekanntes Profil): diese Fahrt ist erledigt
                offen.remove(0);
            }
            p.put("modell", modell);
            p.put("verhaeltnisse", new JSONArray(liste));
            p.put("ungemeldet", geaendert);
            je.put(fz, p);
            z.put("profile", je);
            if (offen != null) z.put("offen", offen);
            env.speichere(z);
        } catch (Exception e) {
            status = "fehler";
            return;
        }
        if (!geaendert || liste.isEmpty()) {
            if (!"planer_nicht_erreichbar".equals(status) && !"gebremst".equals(status)) status = "aktuell";
            return;
        }
        try {
            JSONObject meldung = Faktor.faktorMeldung(fz, liste, QUELLE, autoId);
            if (!modell.isEmpty()) meldung.put("modell", modell);
            PlanerVerbindung.Antwort a = netz.post("mein-faktor", token, meldung);
            if (!antwortOk(a, now)) return;
            if (a.code == 200) {
                p.put("ungemeldet", false);
                p.put("gemeldet", meldung.optDouble("faktor"));
                je.put(fz, p);
                z.put("profile", je);
                env.speichere(z);
                status = "gesendet";
            } else {
                status = "abgelehnt_" + a.code;
                naechsterVersuchMs = now + BACKOFF_MAX_MS;
            }
        } catch (Exception e) {
            status = "fehler";
        }
    }

    /** 0.1.43.41: Versuch je Fahrt merken; bei 200 einmal knapp loggen (Weg, Feldnamen – keine Werte). */
    private void merke(String weg, JSONObject anfrage, PlanerVerbindung.Antwort a, long now) {
        letzterVersuchMs = now;
        letzterCode = a == null ? 0 : a.code;
        letzterWeg = weg;
        letzteTeile = AutoZustand.teile(anfrage);
        if (a != null && a.code == 200) {
            letzterVersandMs = now;
            AutoZustand.log("Planer: Fahrt gesendet über " + weg + " (HTTP 200"
                    + (a.body != null && a.body.optBoolean("doppelt", false) ? ", schon bekannt" : "")
                    + ", Felder " + AutoZustand.teileText(letzteTeile) + ")");
        }
    }

    private boolean autowerte() {
        try {
            return env.autowerte();
        } catch (Throwable t) {
            return false;
        }
    }

    private static void setze(JSONObject z, String k, String v) {
        try { z.put(k, v); } catch (Exception ignored) { /* org.json: nur bei null-Schlüssel */ }
    }

    /** {@code autowerte/lernen {"an": …}}; null = später nochmal (Netz, 5xx, 429, 401). */
    private Integer lernen(String[] token, boolean an, long now) {
        try {
            PlanerVerbindung.Antwort a = netz.post(FahrtKennzahlen.OP_LERNEN, token, new JSONObject().put("an", an));
            if (!antwortOk(a, now)) return null;
            return a.code;
        } catch (Exception e) {
            return null;
        }
    }

    /** false = später nochmal (Netz, 5xx, 429, 401); true = Antwort auswerten. */
    private boolean antwortOk(PlanerVerbindung.Antwort a, long now) {
        if (a == null || a.code == 0 || a.code >= 500) {
            netzFehler++;
            naechsterVersuchMs = now + Math.min(BACKOFF_MAX_MS, BACKOFF_START_MS << Math.min(netzFehler - 1, 6));
            status = "planer_nicht_erreichbar";
            return false;
        }
        netzFehler = 0;
        if (a.code == 429) {
            naechsterVersuchMs = now + Math.max(60, a.body.optLong("warte_s", 300)) * 1000L;
            status = "gebremst";
            return false;
        }
        if (a.code == 401 || a.code == 403) {
            naechsterVersuchMs = now + BACKOFF_MAX_MS;
            status = "schluessel_ungueltig";
            return false;
        }
        return true;
    }

    /** Für Status/Diagnose: nur Zustand und der zuletzt gemeldete Faktor, nie Fahrten. */
    public synchronized JSONObject stand() {
        JSONObject o = new JSONObject();
        try {
            o.put("status", status);
            String fz = env.fahrzeug();
            JSONObject p = fz == null ? null : zustand().optJSONObject("profile");
            p = p == null ? null : p.optJSONObject(fz);
            if (p != null) {
                JSONArray v = p.optJSONArray("verhaeltnisse");
                o.put("fahrten", v == null ? 0 : v.length());
                if (p.has("gemeldet")) o.put("faktor", p.optDouble("gemeldet"));
            }
            JSONObject z = zustand();
            JSONArray offen = z.optJSONArray("offen");
            o.put("offen", offen == null ? 0 : offen.length());
            JSONObject g = z.optJSONObject("gelernt");   // 0.1.43.40: was der Planer zuletzt gelernt meldete
            if (g != null) o.put("gelernt", g);
            // 0.1.43.41 Versandstatus je Fahrt
            if (letzterVersandMs > 0) o.put("letzterVersand", letzterVersandMs);
            if (letzterVersuchMs > 0) o.put("letzterVersuch", letzterVersuchMs);
            if (letzterCode >= 0) o.put("code", letzterCode);
            if (letzterWeg != null) o.put("weg", letzterWeg);
            if (letzteTeile != null) o.put("teile", letzteTeile);
        } catch (Exception ignored) { at.greenchili.surfmate.logging.DaemonLogger.getInstance("FaktorLernen").warn("FaktorLernen.stand: Ausnahme ignoriert (" + ignored.getClass().getSimpleName() + ")"); }
        return o;
    }

    // ---------------------------------------------------------------- Laufzeit (Daemon)

    static final String DATEI = "planer_faktor.json";
    private static volatile FaktorLernen instanz;

    public static FaktorLernen laufzeit() {
        FaktorLernen f = instanz;
        if (f != null) return f;
        synchronized (FaktorLernen.class) {
            if (instanz != null) return instanz;
            FaktorLernen neu = new FaktorLernen(AutoZustand::post, new LaufzeitUmgebung());
            java.util.concurrent.ScheduledExecutorService ex =
                    java.util.concurrent.Executors.newSingleThreadScheduledExecutor(r -> {
                        Thread t = new Thread(r, "PlanerFaktor");
                        t.setDaemon(true);
                        return t;
                    });
            ex.scheduleWithFixedDelay(() -> {
                try { neu.takt(System.currentTimeMillis()); } catch (Throwable ignored) { at.greenchili.surfmate.logging.DaemonLogger.getInstance("FaktorLernen").warn("FaktorLernen.laufzeit: Ausnahme ignoriert (" + ignored.getClass().getSimpleName() + ")"); }
            }, 90, 120, java.util.concurrent.TimeUnit.SECONDS);
            instanz = neu;
            return neu;
        }
    }

    /** Fahrt aus dem Fahrtenbuch übernehmen (nur die Zahlen, die der Planer braucht). */
    public static Fahrt ausFahrt(at.greenchili.surfmate.trips.TripRecord t) {
        if (t == null) return null;
        Fahrt f = new Fahrt();
        f.km = t.distanceKm;
        f.dauerMin = t.durationSeconds / 60.0;
        f.socStart = t.socStart;
        f.socEnde = t.socEnd;
        f.kwhStart = t.kwhStart;
        f.kwhEnde = t.kwhEnd;
        if (t.extTempC != 0) f.tempC = (double) t.extTempC;   // 0 = im Fahrtenbuch oft „nicht gemessen“
        if (t.elevationGainM > 0 || t.elevationLossM > 0) {
            f.aufM = t.elevationGainM;
            f.abM = t.elevationLossM;
        }
        return f;
    }

    static final class LaufzeitUmgebung implements Umgebung {
        private static JSONObject planner() {
            try {
                JSONObject root = at.greenchili.surfmate.config.UnifiedConfigManager.loadConfig();
                return root == null ? null : root.optJSONObject("planner");
            } catch (Throwable t) {
                return null;
            }
        }
        @Override public boolean einwilligung() {
            JSONObject p = planner();
            return p != null && p.optBoolean("faktorSenden", false);
        }
        @Override public boolean autowerte() { return AutowerteWahl.aktiv(planner()); }
        @Override public void einwilligungAus() {
            try {
                java.util.Map<String, Object> m = new java.util.HashMap<>();
                m.put("faktorSenden", false);
                at.greenchili.surfmate.config.UnifiedConfigManager.updateValues("planner", m);
            } catch (Throwable ignored) { at.greenchili.surfmate.logging.DaemonLogger.getInstance("FaktorLernen").warn("FaktorLernen.einwilligungAus: Ausnahme ignoriert (" + ignored.getClass().getSimpleName() + ")"); }
        }
        @Override public String[] geraeteToken() {
            String[] k = PlanerSchluessel.kopf();
            return k != null && PlanerSchluessel.KOPF_GERAET.equals(k[0]) ? k : null;   // wie Vertrag 9
        }
        @Override public String fahrzeug() { return FahrzeugWahl.wirksamJetzt(); }
        @Override public String autoId() {
            JSONObject p = planner();
            String id = p == null ? "" : p.optString("autoId", "");
            if (!id.isEmpty()) return id;
            try {
                return at.greenchili.surfmate.server.EinstellungenApiHandler.autoId();   // dieselbe Kennung wie Vertrag 9
            } catch (Throwable t) {
                return null;
            }
        }
        @Override public JSONObject lade() {
            try {
                java.io.File d = new java.io.File(at.greenchili.surfmate.util.DaemonStorage.path(DATEI));
                if (!d.isFile() || d.length() > 256_000) return null;
                return new JSONObject(new String(java.nio.file.Files.readAllBytes(d.toPath()),
                        java.nio.charset.StandardCharsets.UTF_8));
            } catch (Throwable t) {
                return null;
            }
        }
        @Override public void speichere(JSONObject zustand) {
            try {
                java.io.File d = new java.io.File(at.greenchili.surfmate.util.DaemonStorage.path(DATEI));
                java.io.File tmp = new java.io.File(d.getPath() + ".neu");
                java.nio.file.Files.write(tmp.toPath(), zustand.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
                if (!tmp.renameTo(d)) {
                    java.nio.file.Files.move(tmp.toPath(), d.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                }
            } catch (Throwable ignored) { at.greenchili.surfmate.logging.DaemonLogger.getInstance("FaktorLernen").warn("FaktorLernen.speichere: Ausnahme ignoriert (" + ignored.getClass().getSimpleName() + ")"); }
        }
    }
}
