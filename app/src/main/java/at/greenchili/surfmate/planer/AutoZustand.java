package at.greenchili.surfmate.planer;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;

/**
 * Vertrag 9 „Auto-Zustand an den Planer“ (PLANER_AUTO_ZUSTAND.md, 0.1.9). Nur mit der Einwilligung
 * {@code planner.zustandSenden} (Regel 2, Standard AUS).
 *
 * <ul>
 *   <li>Gesendet werden SoC, Reichweite laut Auto, ob/mit wie viel kW geladen wird und die Messzeit.
 *       Position kommt ausschließlich mit eigener Einwilligung hinzu; VIN und Kennzeichen nie.</li>
 *   <li>Bei Änderung (SoC ±1 %, Wechsel laedt, Ladeleistung ±1 kW), höchstens alle 5 min; nicht, solange
 *       das Auto schläft (keine frische Messung).</li>
 *   <li>0.1.43.25 (02.12.): Beim Fahren (ACC an) zusätzlich spätestens alle 5 min auch ohne Änderung. Beim
 *       Abstellen (ACC an → aus) genau eine Meldung mit {@code abgestellt:true}, {@code zustand:"geparkt"} aus der
 *       Messung des Abstellens; scheitert sie, höchstens einmal nachsenden. Im Stand sonst nichts (kein Herzschlag,
 *       kein Auffrischen der Position). Ist ACC unbekannt, gilt die Regel „bei Änderung“ wie bisher.</li>
 *   <li>Netzfehler (DNS/Socket): Backoff 1 → 30 min, ehrlicher Status; 429 → warte_s abwarten.</li>
 *   <li>Einwilligung zurückgenommen → einmal {@link #WIDERRUF_OP} ({@code auto-zustand/loeschen}, Planer d40ec1a)
 *       mit {@code auto}: löscht Zustand und Position am Server, das Gerät bleibt. Nur Position zurückgenommen →
 *       {@code "nur":"position"}. Bei Netzfehler später wiederholen.
 *       NIE {@code geraet/abmelden} – das entfernt laut Planer (21.10.) auch das Gerät selbst.</li>
 *   <li>Nachtrag Position: nur mit eigener Einwilligung {@code planner.positionSenden} (Standard AUS) zusätzlich
 *       {@code "position":{"lat","lon"}}; beim Abstellen einmal senden. Server hält sie nur 15 min im RAM, eine
 *       abgestellte bis zur nächsten Fahrt.</li>
 *   <li>0.1.43.28: „frisch“ heißt echter GPS-Fix ≤ 2 min ({@link #fixZeitMs}), nicht Empfangszeit; im Stand trägt jede
 *       Meldung {@code abgestellt:true}, damit keine Park-Position zur verfallenden Fahrt-Position wird.</li>
 *   <li>0.1.43.40 Autowerte (AUTOWERTE_VERTRAG §1a/§5): mit {@code planner.faktorSenden} und bestätigtem Satz
 *       ({@link AutowerteWahl#aktiv}) zusätzlich {@code soh}, {@code aussen_c} und {@code akku_c} – Werte wie für ABRP
 *       ({@code AbrpTelemetryService.planerWerte}); die beiden Temperaturen nur zusammen. Eine Temperatur-Änderung
 *       ≥ 1 °C zählt als Änderung. Jede Meldung sagt {@code zustand} „geparkt“ oder „faehrt“, sobald ACC belegt ist,
 *       und {@code fahrzeug} geht immer mit, wenn ein Profil gewählt ist. Keine Position dadurch, keine VIN.</li>
 * </ul>
 * Rein bis auf {@link #laufzeit()}; Netz, Messung, Einwilligung und Uhr kommen von außen.
 */
public final class AutoZustand {

    static final long MIN_ABSTAND_MS = 5 * 60_000L;
    static final long FRISCH_MS = 3 * 60_000L;
    static final long BACKOFF_START_MS = 60_000L;
    static final long BACKOFF_MAX_MS = 30 * 60_000L;
    /** Server-Bremse: mindestens so viel Abstand, auch beim Abstell-Versand. */
    static final long SERVER_BREMSE_MS = 60_000L;
    static final long GPS_FRISCH_MS = 2 * 60_000L;
    /** Kürzer als die 15-minütige RAM-Gültigkeit des Planers, damit „Mein Auto“ nicht verschwindet. */
    static final long POSITION_AUFFRISCHEN_MS = 10 * 60_000L;
    /** Löschen des Zustands bei Widerruf – eigener Aufruf, der das Gerät NICHT entfernt (mit dem Planer abzustimmen). */
    static final String WIDERRUF_OP = "auto-zustand/loeschen";

    /** Eine Messung am Auto. NaN = unbekannt. */
    public static final class Messung {
        public final double soc, reichweiteKm, ladeKw;
        public final boolean laedt;
        public final long zeitMs;
        /** Position (NaN = keine) und ihr Alter; accAn null = unbekannt. */
        public double lat = Double.NaN, lon = Double.NaN;
        public long gpsZeitMs;
        public Boolean accAn;
        /** 0.1.43.40 Autowerte: SoH in %, Außen- und Akkutemperatur in °C; NaN = unbekannt. */
        public double soh = Double.NaN, aussenC = Double.NaN, akkuC = Double.NaN;
        public Messung(double soc, double reichweiteKm, boolean laedt, double ladeKw, long zeitMs) {
            this.soc = soc; this.reichweiteKm = reichweiteKm; this.laedt = laedt; this.ladeKw = ladeKw; this.zeitMs = zeitMs;
        }
        public Messung mitPosition(double lat, double lon, long gpsZeitMs) {
            this.lat = lat; this.lon = lon; this.gpsZeitMs = gpsZeitMs;
            return this;
        }
        public Messung mitAcc(Boolean an) {
            this.accAn = an;
            return this;
        }
        public Messung mitAutowerten(double soh, double aussenC, double akkuC) {
            this.soh = soh; this.aussenC = aussenC; this.akkuC = akkuC;
            return this;
        }
    }

    /** Planer-Aufruf mit Geräte-Schlüssel; null bei Netzfehler. */
    public interface Netz {
        PlanerVerbindung.Antwort post(String op, String[] token, JSONObject body);
    }

    /** Umgebung (Laufzeit bzw. Test). */
    public interface Umgebung {
        boolean einwilligung();
        /** Eigene Einwilligung „Position für den Routenstart senden“ (Standard AUS). */
        boolean positionEinwilligung();
        String autoId();
        String[] geraeteToken();
        Messung messung();
        /** Dauerhaft gemerkt: Hat dieses Auto schon einmal erfolgreich gesendet? (nur dann gibt es etwas zu widerrufen) */
        boolean hatGesendet();
        void merkeGesendet(boolean v);
        /** Dauerhaft gemerkt: Wurde je eine Position gesendet? (nur dann gibt es sie zu widerrufen) */
        boolean hatPositionGesendet();
        void merkePositionGesendet(boolean v);
        /**
         * Kern 5, LADEN_VERTRAG A7: Lade-Vorlieben (planer-Stück) für /ev/ im Browser, nur mit eigener Einwilligung
         * {@code planner.vorliebenSenden} (Standard AUS); null = keine Einwilligung oder nichts gespeichert.
         * Der Planer hält sie nur im RAM (bis 24 h).
         */
        default JSONObject vorlieben() { return null; }
        /** Dauerhaft gemerkt: Wurden je Vorlieben gesendet? (nur dann gibt es sie zu widerrufen) */
        default boolean hatVorliebenGesendet() { return false; }
        default void merkeVorliebenGesendet(boolean v) { }
        /** Planer-Profilname (Stammdaten „fahrzeug“, Vertrag 9; Teil der Einwilligung „Zustand senden“) oder null. */
        default String fahrzeug() { return null; }
        /** Rundgang 08.12. (V-3): Modell-/Varianten-Kennung und Akkugröße mit Herkunft, oder null. */
        default Fahrzeug fahrzeugDaten() { return null; }
        /**
         * 0.1.43.40: Einwilligung „Planer rechnet mit den Werten meines Autos“ ({@link AutowerteWahl#aktiv}: Schalter
         * {@code planner.faktorSenden} und bestätigter Satz). Nur dann gehen {@code soh}, {@code aussen_c} und {@code akku_c} mit.
         */
        default boolean autowerteEinwilligung() { return false; }
    }

    /**
     * Rundgang 08.12. (V-3): Stammdaten nach der gemeinsamen Fahrzeugliste – nur Kennungen ({@code modell_id},
     * {@code variante} = Varianten-Kennung), nie Anzeigenamen; {@code akku_kwh} mit {@code akku_quelle} „auto“ (aus der
     * SoH-Schätzung) bzw. „katalog“ (Herstellerangabe der Variante). Der Planer nimmt die Felder an (Vertrag auto-zustand).
     */
    public static final class Fahrzeug {
        public final String modellId, variante, akkuQuelle;
        public final double akkuKwh;

        Fahrzeug(String modellId, String variante, double akkuKwh, String akkuQuelle) {
            this.modellId = modellId; this.variante = variante; this.akkuKwh = akkuKwh; this.akkuQuelle = akkuQuelle;
        }

        /**
         * Aus gespeichertem Modell (Kennung oder alter Name), Planer-Profilname und geschätzter Akkugröße (≤ 0 / NaN =
         * keine Schätzung). Eine Variante zählt nur, wenn sie zum Modell passt; null, wenn nichts bekannt ist.
         */
        public static Fahrzeug aus(String modellRoh, String profil, double sohKwh, FahrzeugKatalog k) {
            String modell = modellRoh == null || modellRoh.trim().isEmpty() ? null : modellRoh.trim();
            String variante = null;
            if (k != null) {
                String id = modell == null ? null : k.modellId(modell);
                if (id != null) modell = id;
                variante = k.varianteId(profil);
                String vm = k.modellVonVariante(variante);
                if (modell == null) modell = vm;
                else if (vm != null && !vm.equals(modell)) variante = null;   // fremdes Profil: nie mischen
            }
            double kwh = Double.NaN;
            String quelle = null;
            if (sohKwh > 0 && !Double.isNaN(sohKwh) && !Double.isInfinite(sohKwh)) {
                kwh = Math.round(sohKwh * 10) / 10.0;
                quelle = "auto";
            } else if (k != null && variante != null && k.akkuBruttoKwh(variante) > 0) {
                kwh = k.akkuBruttoKwh(variante);
                quelle = "katalog";
            }
            if (modell == null && variante == null && quelle == null) return null;
            return new Fahrzeug(modell, variante, kwh, quelle);
        }

        void einsetzen(JSONObject b) throws Exception {
            if (modellId != null) b.put("modell_id", modellId);
            if (variante != null) b.put("variante", variante);
            if (akkuQuelle != null && !Double.isNaN(akkuKwh)) {
                b.put("akku_kwh", Math.round(akkuKwh * 100) / 100.0);
                b.put("akku_quelle", akkuQuelle);
            }
        }
    }

    private final Netz netz;
    private final Umgebung env;
    private Messung zuletzt;
    private long letzterVersandMs, naechsterVersuchMs;
    private int netzFehler;
    private String status = "aus";
    private Boolean letzteAcc;
    /** 0.1.43.25: offene Abstell-Meldung (Messung beim Abstellen) und ihre Versuche. */
    private Messung abstellMessung;
    private long abstellZeitMs;
    private int abstellVersuche;
    /** Erster Versand plus höchstens ein Nachsenden. */
    static final int ABSTELL_VERSUCHE_MAX = 2;
    private String vorliebenGesendet;   // Inhalt der zuletzt gesendeten Vorlieben (Vergleich „geändert“)
    /** 0.1.43.41 Versandstatus: letzter Versuch (Zeit, HTTP-Code, 0 = kein Netz) und welche Felder mitgingen. */
    private long letzterVersuchMs;
    private int letzterCode = -1;
    private JSONArray letzteTeile;

    public AutoZustand(Netz netz, Umgebung env) {
        this.netz = netz;
        this.env = env;
    }

    /** Lohnt ein Versand? (reine Entscheidung) */
    static boolean geaendert(Messung neu, Messung alt) {
        return geaendert(neu, alt, false);
    }

    /** Wie oben; mit Autowerten zählt auch eine Temperatur-Änderung ≥ 1 °C (Vertrag §1a). */
    static boolean geaendert(Messung neu, Messung alt, boolean mitTemperatur) {
        if (alt == null) return true;
        if (mitTemperatur && (tempGeaendert(neu.aussenC, alt.aussenC) || tempGeaendert(neu.akkuC, alt.akkuC))) return true;
        if (neu.laedt != alt.laedt) return true;
        if (!Double.isNaN(neu.soc) && (Double.isNaN(alt.soc) || Math.abs(neu.soc - alt.soc) >= 1.0)) return true;
        return neu.laedt && !Double.isNaN(neu.ladeKw)
                && (Double.isNaN(alt.ladeKw) || Math.abs(neu.ladeKw - alt.ladeKw) >= 1.0);
    }

    /** Body nach Vertrag 9 – ausschließlich erlaubte Felder. */
    static JSONObject body(String autoId, Messung m) throws Exception {
        return body(autoId, m, false, 0L);
    }

    /** Wie oben; Position nur mit Einwilligung, gültigen Koordinaten und frischem Fix (genau lat/lon). */
    static JSONObject body(String autoId, Messung m, boolean mitPosition, long now) throws Exception {
        return body(autoId, m, mitPosition, now, null);
    }

    /** Wie oben, dazu die Fahrzeug-Stammdaten (V-3), wenn bekannt. */
    static JSONObject body(String autoId, Messung m, boolean mitPosition, long now, Fahrzeug fz) throws Exception {
        JSONObject b = new JSONObject();
        b.put("auto", autoId);
        if (!Double.isNaN(m.soc)) b.put("soc", Math.round(m.soc * 10) / 10.0);
        if (!Double.isNaN(m.reichweiteKm) && m.reichweiteKm > 0) b.put("reichweite_km", Math.round(m.reichweiteKm));
        b.put("laedt", m.laedt);
        if (m.laedt && !Double.isNaN(m.ladeKw) && m.ladeKw > 0) b.put("ladeleistung_kw", Math.round(m.ladeKw * 10) / 10.0);
        SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.ROOT);
        f.setTimeZone(TimeZone.getTimeZone("UTC"));
        b.put("zeit", f.format(new Date(m.zeitMs)));
        if (mitPosition && gueltig(m.lat, m.lon) && now - m.gpsZeitMs <= GPS_FRISCH_MS) {
            b.put("position", new JSONObject()
                    .put("lat", Math.round(m.lat * 1e4) / 1e4)
                    .put("lon", Math.round(m.lon * 1e4) / 1e4));
        }
        if (fz != null) fz.einsetzen(b);
        return b;
    }

    static boolean tempGeaendert(double neu, double alt) {
        if (Double.isNaN(neu)) return false;
        return Double.isNaN(alt) || Math.abs(neu - alt) >= 1.0;
    }

    /**
     * 0.1.43.40 Autowerte (Vertrag §1a): {@code soh} (50–100) und die beiden Temperaturen – nur zusammen, sonst keine
     * (außen −45…60, Akku −40…80). Gerundet auf eine Nachkommastelle. Rein.
     */
    static void autowerteEinsetzen(JSONObject b, Messung m) throws Exception {
        if (!Double.isNaN(m.soh) && m.soh >= 50 && m.soh <= 100) b.put("soh", Math.round(m.soh * 10) / 10.0);
        boolean aussen = !Double.isNaN(m.aussenC) && m.aussenC >= -45 && m.aussenC <= 60;
        boolean akku = !Double.isNaN(m.akkuC) && m.akkuC >= -40 && m.akkuC <= 80;
        if (aussen && akku) {
            b.put("aussen_c", Math.round(m.aussenC * 10) / 10.0);
            b.put("akku_c", Math.round(m.akkuC * 10) / 10.0);
        }
    }

    /**
     * 0.1.43.28 (EV-Seite „Auto hat seit 16 min keine Position gemeldet“, 03.12.): Wanduhr-Zeit des echten GPS-Fixes,
     * 0 = unbekannt (gilt nie als frisch). {@code GpsMonitor.lastUpdate} ist die <i>Empfangszeit</i>: der Sidecar
     * schickt den letzten Fix jede Sekunde neu und nach einem App-Neustart auch den aus seinem Cache, jeweils mit
     * {@code time = jetzt}. Daran gemessen war jede alte Position „frisch“ – nach dem Neustart ging die Park-Position
     * ohne {@code abgestellt} als Fahrt-Position an den Planer, der sie nach 15 min verwarf. Gemessen wird deshalb an
     * der monotonen Fix-Zeit (seit Systemstart): aus dem Daemon-Cache geladen, ohne Stempel oder aus einem früheren
     * Systemstart (größer als die Laufzeit) = unbekannt.
     */
    static long fixZeitMs(long jetztMs, long laufzeitMs, long fixLaufzeitMs, boolean ausCache) {
        if (ausCache || fixLaufzeitMs <= 0 || fixLaufzeitMs > laufzeitMs) return 0L;
        return jetztMs - (laufzeitMs - fixLaufzeitMs);
    }

    static boolean gueltig(double lat, double lon) {
        return !Double.isNaN(lat) && !Double.isNaN(lon) && Math.abs(lat) <= 90 && Math.abs(lon) <= 180
                && !(lat == 0 && lon == 0);
    }

    /** Ein Takt (z. B. jede Minute). */
    public synchronized void takt(long now) {
        String autoId = env.autoId();
        String[] token = env.geraeteToken();
        if (!env.einwilligung()) {
            // Widerruf: einmal am Server löschen (auch Ladestand/Faktor/Route dieses Autos).
            // NUR wenn je gesendet wurde – sonst würden Planer-Daten von Nutzern ohne Einwilligung gelöscht.
            if (env.hatGesendet() && token != null && autoId != null && now >= naechsterVersuchMs) {
                try {
                    PlanerVerbindung.Antwort a = netz.post(WIDERRUF_OP, token, new JSONObject().put("auto", autoId));
                    if (a != null && a.code == 200) { env.merkeGesendet(false); env.merkePositionGesendet(false); }
                    else naechsterVersuchMs = now + BACKOFF_START_MS;
                } catch (Exception ignored) { at.greenchili.surfmate.logging.DaemonLogger.getInstance("AutoZustand").warn("AutoZustand.takt: Ausnahme ignoriert (" + ignored.getClass().getSimpleName() + ")"); }
            }
            if (env.hatVorliebenGesendet() && token != null && autoId != null && now >= naechsterVersuchMs) {
                vorliebenWiderrufen(token, autoId, now);
            }
            zuletzt = null;
            vorliebenGesendet = null;
            status = "aus";
            return;
        }
        if (token == null || autoId == null || !autoId.matches("^[A-Za-z0-9_-]{1,32}$")) { status = "kein_schluessel"; return; }
        if (!env.positionEinwilligung() && env.hatPositionGesendet() && now >= naechsterVersuchMs) {
            // Planer d40ec1a: nur die Position löschen, Gerät und Zustand bleiben.
            try {
                PlanerVerbindung.Antwort w = netz.post(WIDERRUF_OP, token,
                        new JSONObject().put("auto", autoId).put("nur", "position"));
                if (w != null && w.code == 200) env.merkePositionGesendet(false);
                else { naechsterVersuchMs = now + BACKOFF_START_MS; return; }
            } catch (Exception ignored) {
                return;
            }
        }
        JSONObject vorlieben = env.vorlieben();
        if (vorlieben == null && env.hatVorliebenGesendet() && now >= naechsterVersuchMs) {
            // Widerruf „Vorlieben senden“: vorlieben:null löscht die RAM-Kopie beim Planer sofort.
            if (!vorliebenWiderrufen(token, autoId, now)) return;
        }
        if (now < naechsterVersuchMs) return;
        Messung m = env.messung();
        boolean frisch = m != null && !Double.isNaN(m.soc) && now - m.zeitMs <= FRISCH_MS;
        // 0.1.43.25 (02.12.): Abstellen = ACC an → aus. Genau EINE Meldung „abgestellt“ mit der Messung
        // dieses Augenblicks; der Server hält sie bis zum nächsten Start. Neue Fahrt (ACC an) verwirft sie.
        if (m != null && m.accAn != null) {
            if (Boolean.TRUE.equals(letzteAcc) && Boolean.FALSE.equals(m.accAn) && frisch) {
                abstellMessung = m;
                abstellZeitMs = now;
                abstellVersuche = 0;
            } else if (Boolean.TRUE.equals(m.accAn)) {
                abstellMessung = null;
            }
            letzteAcc = m.accAn;
        }
        if (abstellMessung != null) {
            abstellenSenden(autoId, token, vorlieben, now);
            return;
        }
        if (!frisch) { status = "auto_schlaeft"; return; }
        boolean geparkt = Boolean.FALSE.equals(m.accAn);
        boolean faehrt = Boolean.TRUE.equals(m.accAn);
        boolean frischePosition = env.positionEinwilligung()
                && gueltig(m.lat, m.lon)
                && now - m.gpsZeitMs <= GPS_FRISCH_MS;
        boolean positionNeu = frischePosition && !env.hatPositionGesendet();
        // Im Stand (ACC belegt aus) kein Auffrischen und kein Herzschlag mehr – die Abstell-Meldung genügt.
        boolean positionAuffrischen = !geparkt && frischePosition && env.hatPositionGesendet()
                && zuletzt != null && now - letzterVersandMs >= POSITION_AUFFRISCHEN_MS;
        boolean vorliebenNeu = vorlieben != null && !vorlieben.toString().equals(vorliebenGesendet);
        if (geparkt) {
            // Nur eine ausdrückliche Änderung der Nutzerin/des Nutzers (Vorlieben, neue Positions-Einwilligung) geht raus.
            if (!vorliebenNeu && !positionNeu) { status = "geparkt"; return; }
            if (zuletzt != null && now - letzterVersandMs < SERVER_BREMSE_MS) return;
        } else if (vorliebenNeu || positionNeu || positionAuffrischen) {
            // Einwilligung/Position/Vorlieben: bald senden, aber die Server-Bremse (60 s) beachten.
            if (zuletzt != null && now - letzterVersandMs < SERVER_BREMSE_MS) return;
        } else {
            if (zuletzt != null && now - letzterVersandMs < MIN_ABSTAND_MS) return;
            // Beim Fahren spätestens alle 5 min, auch ohne Änderung (Herzschlag nur während der Fahrt).
            if (!faehrt && !geaendert(m, zuletzt, autowerte())) return;
        }
        JSONObject b;
        try {
            b = body(autoId, m, env.positionEinwilligung(), now, fahrzeugDaten());
            // 0.1.43.28: Im Stand (ACC belegt aus) sagt jede Meldung „geparkt“. Sonst macht der Planer aus der
            // Park-Position eine Fahrt-Position, die nach 15 min verfällt – z. B. nach einem App-Neustart, wenn die
            // Abstell-Meldung (nur im Speicher) schon vorbei ist. Ohne neue Position behält er die gemeldete.
            if (geparkt) b.put("abgestellt", true).put("zustand", "geparkt");
            else if (faehrt && autowerte()) b.put("zustand", "faehrt");
            if (autowerte()) autowerteEinsetzen(b, m);
        } catch (Exception e) {
            return;
        }
        senden(b, m, vorlieben, now);
    }

    private boolean autowerte() {
        try {
            return env.autowerteEinwilligung();
        } catch (Throwable t) {
            return false;
        }
    }

    private Fahrzeug fahrzeugDaten() {
        try {
            return env.fahrzeugDaten();
        } catch (Throwable t) {
            return null;
        }
    }

    /** Abstell-Meldung: einmal, bei Fehler höchstens einmal nachsenden (nach dem Backoff). */
    private void abstellenSenden(String autoId, String[] token, JSONObject vorlieben, long now) {
        if (zuletzt != null && now - letzterVersandMs < SERVER_BREMSE_MS && letzterVersandMs <= now) return;
        Messung am = abstellMessung;
        JSONObject b;
        try {
            // Positions-Frische gilt zum Zeitpunkt des Abstellens (auch beim Nachsenden).
            b = body(autoId, am, env.positionEinwilligung(), abstellZeitMs, fahrzeugDaten());
            b.put("abgestellt", true);
            b.put("zustand", "geparkt");
            if (autowerte()) autowerteEinsetzen(b, am);
        } catch (Exception e) {
            abstellMessung = null;
            return;
        }
        abstellVersuche++;
        boolean ok = senden(b, am, vorlieben, now);
        if (ok || abstellVersuche >= ABSTELL_VERSUCHE_MAX || "schluessel_ungueltig".equals(status)
                || status.startsWith("abgelehnt_")) {
            abstellMessung = null;
            if (ok) {
                status = "abgestellt_gesendet";
                // 0.1.43.41: je Fahrt einmal knapp ins Log – nur Feldnamen, nie Werte oder Orte
                log("Planer: Abstell-Meldung gesendet (HTTP 200, Felder " + teileText(letzteTeile) + ")");
            }
        }
    }

    /** Ein Versand an {@code auto-zustand}; true bei 200. Fehlerbehandlung (Backoff, 429, 401) wie bisher. */
    private boolean senden(JSONObject b, Messung m, JSONObject vorlieben, long now) {
        PlanerVerbindung.Antwort a;
        boolean gesendetMitPosition = b.has("position");
        try {
            if (vorlieben != null) b.put("vorlieben", vorlieben);
            String fz = env.fahrzeug();
            if (fz != null && !fz.isEmpty()) b.put("fahrzeug", fz);   // Planer 3: Modell je auto-Kennung
            letzteTeile = teile(b);
            a = netz.post("auto-zustand", env.geraeteToken(), b);
        } catch (Exception e) {
            a = null;
        }
        letzterVersuchMs = now;
        letzterCode = a == null ? 0 : a.code;
        if (a == null || a.code == 0 || a.code >= 500) {
            netzFehler++;
            naechsterVersuchMs = now + Math.min(BACKOFF_MAX_MS, BACKOFF_START_MS << Math.min(netzFehler - 1, 5));
            status = "planer_nicht_erreichbar";
            return false;
        }
        netzFehler = 0;
        if (a.code == 429) {
            long warte = Math.max(60, a.body.optLong("warte_s", 300)) * 1000L;
            naechsterVersuchMs = now + warte;
            status = "gebremst";
            return false;
        }
        if (a.code == 401) { status = "schluessel_ungueltig"; naechsterVersuchMs = now + BACKOFF_MAX_MS; return false; }
        if (a.code != 200) { status = "abgelehnt_" + a.code; naechsterVersuchMs = now + BACKOFF_MAX_MS; return false; }
        zuletzt = m;
        letzterVersandMs = now;
        if (!env.hatGesendet()) env.merkeGesendet(true);
        if (gesendetMitPosition && !env.hatPositionGesendet()) env.merkePositionGesendet(true);
        if (vorlieben != null) {
            vorliebenGesendet = vorlieben.toString();
            if (!env.hatVorliebenGesendet()) env.merkeVorliebenGesendet(true);
        }
        status = "gesendet";
        return true;
    }

    /** {@code auto-zustand} mit {@code "vorlieben": null} (Planer §14: Widerruf). true bei Erfolg. */
    private boolean vorliebenWiderrufen(String[] token, String autoId, long now) {
        try {
            PlanerVerbindung.Antwort w = netz.post("auto-zustand", token,
                    new JSONObject().put("auto", autoId).put("vorlieben", JSONObject.NULL));
            if (w != null && w.code == 200) {
                env.merkeVorliebenGesendet(false);
                vorliebenGesendet = null;
                return true;
            }
            naechsterVersuchMs = now + BACKOFF_START_MS;
        } catch (Exception ignored) { at.greenchili.surfmate.logging.DaemonLogger.getInstance("AutoZustand").warn("AutoZustand.vorliebenWiderrufen: Ausnahme ignoriert (" + ignored.getClass().getSimpleName() + ")"); }
        return false;
    }

    /**
     * 0.1.43.41: Namen der Felder, die mitgingen – ohne Kennung, Zeit und Werte. „position“ steht nur als Name da,
     * die Koordinaten nie (GET /api/planer/verbindung → versand).
     */
    static JSONArray teile(JSONObject b) {
        java.util.List<String> l = new java.util.ArrayList<>();
        if (b != null) {
            for (java.util.Iterator<String> it = b.keys(); it.hasNext(); ) {
                String k = it.next();
                if (!"auto".equals(k) && !"zeit".equals(k) && !"fahrt_id".equals(k)) l.add(k);
            }
        }
        java.util.Collections.sort(l);
        return new JSONArray(l);
    }

    static String teileText(JSONArray t) {
        StringBuilder s = new StringBuilder();
        for (int i = 0; t != null && i < t.length(); i++) s.append(i == 0 ? "" : ",").append(t.optString(i));
        return s.toString();
    }

    static void log(String text) {
        try {
            at.greenchili.surfmate.logging.DaemonLogger.getInstance("Planer").info(text);
        } catch (Throwable ignored) {
            // Log ist Diagnose, nie Pflicht (Tests ohne Android)
        }
    }

    /** Für Status-API/Diagnose: Zustand, letzter Versand, letzter Versuch mit HTTP-Code und Feldnamen. */
    public synchronized JSONObject zustand() {
        JSONObject o = new JSONObject();
        try {
            o.put("status", status);
            if (letzterVersandMs > 0) o.put("letzterVersand", letzterVersandMs);
            if (letzterVersuchMs > 0) o.put("letzterVersuch", letzterVersuchMs);
            if (letzterCode >= 0) o.put("code", letzterCode);
            if (letzteTeile != null) o.put("teile", letzteTeile);
            if (netzFehler > 0) o.put("netzFehler", netzFehler);
        } catch (Exception ignored) { at.greenchili.surfmate.logging.DaemonLogger.getInstance("AutoZustand").warn("AutoZustand.zustand: Ausnahme ignoriert (" + ignored.getClass().getSimpleName() + ")"); }
        return o;
    }

    // ---------------------------------------------------------------- Laufzeit (Daemon)

    private static volatile AutoZustand instanz;

    public static AutoZustand laufzeit() {
        AutoZustand z = instanz;
        if (z != null) return z;
        synchronized (AutoZustand.class) {
            if (instanz != null) return instanz;
            AutoZustand neu = new AutoZustand(AutoZustand::post, new LaufzeitUmgebung());
            java.util.concurrent.ScheduledExecutorService ex =
                    java.util.concurrent.Executors.newSingleThreadScheduledExecutor(r -> {
                        Thread t = new Thread(r, "PlanerAutoZustand");
                        t.setDaemon(true);
                        return t;
                    });
            ex.scheduleWithFixedDelay(() -> {
                try { neu.takt(System.currentTimeMillis()); } catch (Throwable ignored) { at.greenchili.surfmate.logging.DaemonLogger.getInstance("AutoZustand").warn("AutoZustand.laufzeit: Ausnahme ignoriert (" + ignored.getClass().getSimpleName() + ")"); }
            }, 30, 60, java.util.concurrent.TimeUnit.SECONDS);
            instanz = neu;
            return neu;
        }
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
        public boolean einwilligung() {
            JSONObject p = planner();
            return p != null && p.optBoolean("zustandSenden", false);
        }
        public String autoId() {
            JSONObject p = planner();
            String id = p == null ? "" : p.optString("autoId", "");
            if (!id.isEmpty()) return id;
            try {
                return at.greenchili.surfmate.server.EinstellungenApiHandler.autoId();   // Bugfix 0.1.9: fehlende Kennung erzeugen
            } catch (Throwable t) {
                return null;
            }
        }
        public String[] geraeteToken() {
            String[] k = PlanerSchluessel.kopf();
            // Vertrag 9: melden darf nur ein verbundenes Gerät (kein Mitglieds-Schlüssel).
            return k != null && PlanerSchluessel.KOPF_GERAET.equals(k[0]) ? k : null;
        }
        public boolean positionEinwilligung() {
            JSONObject p = planner();
            return p != null && p.optBoolean("positionSenden", false);
        }
        public boolean hatGesendet() {
            JSONObject p = planner();
            return p != null && p.optBoolean("zustandGesendet", false);
        }
        public void merkeGesendet(boolean v) {
            try {
                java.util.Map<String, Object> m = new java.util.HashMap<>();
                m.put("zustandGesendet", v);
                at.greenchili.surfmate.config.UnifiedConfigManager.updateValues("planner", m);
            } catch (Throwable ignored) { at.greenchili.surfmate.logging.DaemonLogger.getInstance("AutoZustand").warn("AutoZustand.merkeGesendet: Ausnahme ignoriert (" + ignored.getClass().getSimpleName() + ")"); }
        }
        public boolean hatPositionGesendet() {
            JSONObject p = planner();
            return p != null && p.optBoolean("positionGesendet", false);
        }
        public void merkePositionGesendet(boolean v) {
            try {
                java.util.Map<String, Object> m = new java.util.HashMap<>();
                m.put("positionGesendet", v);
                at.greenchili.surfmate.config.UnifiedConfigManager.updateValues("planner", m);
            } catch (Throwable ignored) { at.greenchili.surfmate.logging.DaemonLogger.getInstance("AutoZustand").warn("AutoZustand.merkePositionGesendet: Ausnahme ignoriert (" + ignored.getClass().getSimpleName() + ")"); }
        }
        public String fahrzeug() {
            return FahrzeugWahl.wirksamJetzt();
        }
        public boolean autowerteEinwilligung() {
            return AutowerteWahl.aktiv(planner());
        }
        public Fahrzeug fahrzeugDaten() {
            try {
                JSONObject root = at.greenchili.surfmate.config.UnifiedConfigManager.loadConfig();
                String modell = at.greenchili.surfmate.config.VehicleModelSelection.gewaehlt(
                        root == null ? null : root.optJSONObject("vehicle"));
                double soh = Double.NaN;
                try {
                    at.greenchili.surfmate.monitor.SocHistoryDatabase db =
                            at.greenchili.surfmate.monitor.SocHistoryDatabase.getInstance();
                    at.greenchili.surfmate.abrp.SohEstimator e = db == null ? null : db.getSohEstimator();
                    if (e != null && e.getDisplaySoh() > 0) soh = e.getEstimatedCapacityKwh();
                } catch (Throwable ignored) { at.greenchili.surfmate.logging.DaemonLogger.getInstance("AutoZustand").warn("AutoZustand.fahrzeugDaten: Ausnahme ignoriert (" + ignored.getClass().getSimpleName() + ")"); }
                return Fahrzeug.aus(modell, fahrzeug(), soh, FahrzeugKatalog.standard());
            } catch (Throwable t) {
                return null;
            }
        }
        public JSONObject vorlieben() {
            JSONObject p = planner();
            if (p == null || !p.optBoolean("vorliebenSenden", false)) return null;
            try {
                return at.greenchili.surfmate.laden.LadenVorlieben.planerStueck(
                        at.greenchili.surfmate.config.UnifiedConfigManager.loadConfig());
            } catch (Throwable t) {
                return null;
            }
        }
        public boolean hatVorliebenGesendet() {
            JSONObject p = planner();
            return p != null && p.optBoolean("vorliebenGesendet", false);
        }
        public void merkeVorliebenGesendet(boolean v) {
            try {
                java.util.Map<String, Object> m = new java.util.HashMap<>();
                m.put("vorliebenGesendet", v);
                at.greenchili.surfmate.config.UnifiedConfigManager.updateValues("planner", m);
            } catch (Throwable ignored) { at.greenchili.surfmate.logging.DaemonLogger.getInstance("AutoZustand").warn("AutoZustand.merkeVorliebenGesendet: Ausnahme ignoriert (" + ignored.getClass().getSimpleName() + ")"); }
        }
        public Messung messung() {
            try {
                at.greenchili.surfmate.byd.BydVehicleData v =
                        at.greenchili.surfmate.byd.BydDataCollector.getInstance().getData();
                if (v == null) return null;
                double soc = v.socPercent > 0 && v.socPercent <= 100 ? v.socPercent : Double.NaN;
                double rw = v.elecRangeKm > 0 ? v.elecRangeKm : Double.NaN;
                boolean laedt = false;
                try { laedt = at.greenchili.surfmate.monitor.ChargingDetector.getInstance().isCharging(); }
                catch (Throwable ignored) { at.greenchili.surfmate.logging.DaemonLogger.getInstance("AutoZustand").warn("AutoZustand.messung: Ausnahme ignoriert (" + ignored.getClass().getSimpleName() + ")"); }
                double kw = v.chargingPowerKw > 0 ? v.chargingPowerKw : (v.chargePowerKw > 0 ? v.chargePowerKw : Double.NaN);
                Messung m = new Messung(soc, rw, laedt, kw, v.timestamp);
                try {
                    // 0.1.43.28: Frische am echten Fix messen, nicht an lastUpdate (= Empfangszeit, siehe fixZeitMs)
                    at.greenchili.surfmate.monitor.GpsMonitor.GpsFixSnapshot f =
                            at.greenchili.surfmate.monitor.GpsMonitor.getInstance().getFixSnapshot();
                    if (f != null && f.lastUpdate > 0 && f.hasLocation()) {
                        m.mitPosition(f.latitude, f.longitude, fixZeitMs(System.currentTimeMillis(),
                                android.os.SystemClock.elapsedRealtime(), f.fixElapsedMs, f.loadedFromCache));
                    }
                } catch (Throwable ignored) { at.greenchili.surfmate.logging.DaemonLogger.getInstance("AutoZustand").warn("AutoZustand.messung: Ausnahme ignoriert (" + ignored.getClass().getSimpleName() + ")"); }
                try {
                    if (at.greenchili.surfmate.monitor.AccMonitor.isAccStateAuthoritative()) {
                        m.mitAcc(at.greenchili.surfmate.monitor.AccMonitor.isAccOn());
                    }
                } catch (Throwable ignored) { at.greenchili.surfmate.logging.DaemonLogger.getInstance("AutoZustand").warn("AutoZustand.messung: Ausnahme ignoriert (" + ignored.getClass().getSimpleName() + ")"); }
                try {
                    // 0.1.43.40 Autowerte: dieselben Werte wie für ABRP (soh, ext_temp, batt_temp)
                    double soh = Double.NaN;
                    at.greenchili.surfmate.monitor.SocHistoryDatabase db =
                            at.greenchili.surfmate.monitor.SocHistoryDatabase.getInstance();
                    at.greenchili.surfmate.abrp.SohEstimator e = db == null ? null : db.getSohEstimator();
                    if (e != null) soh = e.getDisplaySoh();
                    double[] w = at.greenchili.surfmate.abrp.AbrpTelemetryService.planerWerte(v, soh);
                    m.mitAutowerten(w[0], w[1], w[2]);
                } catch (Throwable ignored) { at.greenchili.surfmate.logging.DaemonLogger.getInstance("AutoZustand").warn("AutoZustand.messung: Ausnahme ignoriert (" + ignored.getClass().getSimpleName() + ")"); }
                return m;
            } catch (Throwable t) {
                return null;
            }
        }
    }

    static PlanerVerbindung.Antwort post(String op, String[] token, JSONObject body) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(PlanerSchluessel.BASIS + op).openConnection();
            c.setRequestMethod("POST");
            c.setConnectTimeout(5_000);
            c.setReadTimeout(8_000);
            c.setRequestProperty(token[0], token[1]);
            c.setRequestProperty("Content-Type", "application/json");
            c.setRequestProperty("Accept", "application/json");
            c.setDoOutput(true);
            try (OutputStream o = c.getOutputStream()) {
                o.write(body.toString().getBytes(StandardCharsets.UTF_8));
            }
            int code = c.getResponseCode();
            InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
            JSONObject j = new JSONObject();
            if (in != null) {
                try (InputStream s = in) {
                    ByteArrayOutputStream b = new ByteArrayOutputStream();
                    byte[] buf = new byte[4096];
                    int n, total = 0;
                    while ((n = s.read(buf)) > 0 && total < 65_536) { b.write(buf, 0, n); total += n; }
                    String t = new String(b.toByteArray(), StandardCharsets.UTF_8).trim();
                    if (t.startsWith("{")) j = new JSONObject(t);
                }
            }
            return new PlanerVerbindung.Antwort(code, j);
        } catch (Exception e) {
            return null;   // DNS/Socket: Backoff im Takt
        } finally {
            if (c != null) c.disconnect();
        }
    }
}
