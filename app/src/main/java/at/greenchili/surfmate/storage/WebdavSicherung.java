package at.greenchili.surfmate.storage;

import at.greenchili.surfmate.automation.HttpExternRegel;
import at.greenchili.surfmate.byd.cloud.crypto.CredentialCipher;
import at.greenchili.surfmate.config.UnifiedConfigManager;
import at.greenchili.surfmate.logging.DaemonLogger;
import at.greenchili.surfmate.monitor.AccMonitor;
import at.greenchili.surfmate.util.DaemonStorage;

import okhttp3.Credentials;
import okhttp3.Dns;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okio.BufferedSink;

import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;

/**
 * Lädt behaltene Aufnahmen auf den eigenen WebDAV-Speicher. Regeln in {@link WebdavRegel}.
 *
 * <p>Hängt am 10-Minuten-Takt der {@link Aufbewahrung}, läuft nur bei eingeschaltetem Auto und hält es nie wach.
 * Beim Abstellen bricht die Übertragung ab. Im Protokoll stehen nie Adresse, Benutzer oder Passwort.
 */
public final class WebdavSicherung {

    private static final DaemonLogger LOG = DaemonLogger.getInstance("WebDAV");
    /** Gedrosselt, damit Fernzugriff und Karte daneben Luft haben. */
    private static final long BYTES_JE_SEKUNDE = 512 * 1024;
    private static final AtomicBoolean LAEUFT = new AtomicBoolean(false);
    private static final Object STAND = new Object();

    private WebdavSicherung() {}

    public static JSONObject abschnitt() {
        try {
            JSONObject a = UnifiedConfigManager.loadConfig().optJSONObject(WebdavRegel.ABSCHNITT);
            return a != null ? a : new JSONObject();
        } catch (Throwable t) {
            return new JSONObject();
        }
    }

    // ---------------------------------------------------------------- Takt

    static void takt() {
        if (!WebdavRegel.aktiv(abschnitt()) || !AccMonitor.isAccOn() || !LAEUFT.compareAndSet(false, true)) return;
        try {
            Thread t = new Thread(() -> {
                try {
                    lauf();
                } catch (Throwable e) {
                    LOG.warn("Lauf: " + e.getClass().getSimpleName());
                } finally {
                    LAEUFT.set(false);
                }
            }, "WebdavSicherung");
            t.setDaemon(true);
            t.setPriority(Thread.MIN_PRIORITY);
            t.start();
        } catch (Throwable t) {
            LAEUFT.set(false);
        }
    }

    private static volatile long schalterAb;
    private static volatile boolean schalter;

    /** Auto an und eingeschaltet? Läuft je Datenblock, darum den Schalter nur alle zwei Sekunden lesen. */
    private static boolean darf() {
        if (!AccMonitor.isAccOn()) return false;
        long t = System.nanoTime();
        if (!schalter || t - schalterAb > 2_000_000_000L) {
            schalter = WebdavRegel.aktiv(abschnitt());
            schalterAb = t;
        }
        return schalter;
    }

    private static void lauf() throws Exception {
        while (darf()) {
            JSONObject a = abschnitt();
            Map<String, Long> behalten = Aufbewahrung.leseBehalten(UnifiedConfigManager.loadConfig());
            List<WebdavRegel.Clip> clips = clips(behalten);
            WebdavRegel.Clip c;
            synchronized (STAND) {
                JSONObject s = lesen();
                WebdavRegel.monatStellen(s, monat());
                WebdavRegel.ausduennen(s, behalten.keySet());
                c = WebdavRegel.naechster(clips, a, s, System.currentTimeMillis());
                if (c == null) { schreiben(s); return; }
                // Vorab zählen: Stirbt der Dienst mitten drin, ist der Verbrauch trotzdem vermerkt.
                s.put("bytes", s.optLong("bytes") + c.groesse);
                if (!schreiben(s)) return;   // ohne Buchführung keine Übertragung
            }
            long[] gesendet = {0};
            String e;
            try {
                File f = datei(c.stamm);
                e = f == null || f.length() != c.groesse ? WebdavRegel.ABGEBROCHEN : hochladen(a, f, c, gesendet);
            } catch (IOException x) {
                e = darf() ? WebdavRegel.VERBINDUNG : WebdavRegel.ABGEBROCHEN;
            }
            synchronized (STAND) {
                JSONObject s = lesen();
                s.put("bytes", Math.max(0, s.optLong("bytes") - c.groesse + gesendet[0]));
                WebdavRegel.eintragen(s, c, e, System.currentTimeMillis());
                schreiben(s);
            }
            LOG.info("Kopie: " + e + " (" + (gesendet[0] / WebdavRegel.MB) + " MB)");
            if (!WebdavRegel.OK.equals(e)) return;
        }
    }

    // ---------------------------------------------------------------- Netz

    private static OkHttpClient client(String host, long gesamtS) {
        return new OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS).writeTimeout(30, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS)
                .callTimeout(gesamtS, TimeUnit.SECONDS)
                .proxySelector(at.greenchili.surfmate.mqtt.ProxyHelper.chainProxySelector())
                .followRedirects(false).followSslRedirects(false)
                .retryOnConnectionFailure(false)   // sonst ginge dieselbe Datei doppelt übers Mobilnetz
                .dns(h -> h.equalsIgnoreCase(host) ? aufloesen(h) : Dns.SYSTEM.lookup(h))
                .build();
    }

    private static List<InetAddress> aufloesen(String host) throws UnknownHostException {
        InetAddress[] a = InetAddress.getAllByName(host);
        if (!HttpExternRegel.alleErlaubt(a)) throw new UnknownHostException(HttpExternRegel.EIGENES_NETZ);
        return Arrays.asList(a);
    }

    private static String anmeldung(JSONObject a) throws IOException {
        String p = CredentialCipher.decrypt(a.optString("passwort"));
        if (p == null || p.isEmpty()) throw new IOException("Passwort nicht lesbar");
        return Credentials.basic(a.optString("benutzer"), p, StandardCharsets.UTF_8);
    }

    private static Request.Builder anfrage(String anmeldung, String url) {
        return new Request.Builder().url(url).header("User-Agent", "Panoptes").header("Authorization", anmeldung);
    }

    private static String hochladen(JSONObject a, File f, WebdavRegel.Clip c, long[] gesendet) throws IOException {
        String basis = WebdavRegel.adresse(a.optString("adresse"), new String[1]);
        String host = basis == null ? null : WebdavRegel.host(basis);
        if (host == null) return WebdavRegel.ORDNER;
        aufloesen(host);   // auch dann prüfen, wenn ein Proxy den Namen auflöst
        return uebertragen(client(host, 45 * 60), basis, anmeldung(a), f, c, gesendet, WebdavSicherung::darf);
    }

    /** Erst unter vorläufigem Namen, dann umbenennen: Drüben liegt nie eine halbe Aufnahme unter dem richtigen Namen. */
    static String uebertragen(OkHttpClient http, String basis, String anmeldung, File f, WebdavRegel.Clip c,
                              long[] gesendet, BooleanSupplier darf) throws IOException {
        String ziel = basis + c.stamm + ".mp4", teil = ziel + ".teil";
        String e = senden(http, anfrage(anmeldung, teil).put(inhalt(f, c.groesse, gesendet, darf)).build());
        if (!WebdavRegel.OK.equals(e)) return e;
        e = senden(http, anfrage(anmeldung, teil).method("MOVE", null)
                .header("Destination", ziel).header("Overwrite", "T").build());
        if (!WebdavRegel.OK.equals(e)) {
            try { senden(http, anfrage(anmeldung, teil).delete().build()); } catch (IOException ignored) { }
        }
        return e;
    }

    private static String senden(OkHttpClient http, Request r) throws IOException {
        try (Response antwort = http.newCall(r).execute()) { return WebdavRegel.ergebnis(antwort.code()); }
    }

    private static RequestBody inhalt(File f, long groesse, long[] gesendet, BooleanSupplier darf) {
        return new RequestBody() {
            @Override public MediaType contentType() { return MediaType.get("video/mp4"); }
            @Override public long contentLength() { return groesse; }
            @Override public boolean isOneShot() { return true; }
            @Override public void writeTo(BufferedSink out) throws IOException {
                byte[] b = new byte[32 * 1024];
                long start = System.nanoTime();
                try (RandomAccessFile r = new RandomAccessFile(f, "r")) {
                    for (long rest = groesse; rest > 0; ) {
                        if (!darf.getAsBoolean()) throw new IOException("abgebrochen");
                        int n = r.read(b, 0, (int) Math.min(b.length, rest));
                        if (n <= 0) throw new IOException("Datei kürzer als erwartet");
                        gesendet[0] += n;
                        out.write(b, 0, n);
                        out.flush();
                        rest -= n;
                        long soll = gesendet[0] * 1000 / BYTES_JE_SEKUNDE - (System.nanoTime() - start) / 1_000_000;
                        if (soll > 0) Thread.sleep(soll);
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IOException("unterbrochen");
                }
            }
        };
    }

    /** Für den Knopf „Verbindung prüfen“: ein kleiner Aufruf, überträgt keine Aufnahme. */
    public static String testen() {
        JSONObject a = abschnitt();
        if (!WebdavRegel.vollstaendig(a)) return "unvollstaendig";
        try {
            String basis = WebdavRegel.adresse(a.optString("adresse"), new String[1]);
            String host = basis == null ? null : WebdavRegel.host(basis);
            if (host == null) return WebdavRegel.ORDNER;
            aufloesen(host);
            String e = senden(client(host, 25), anfrage(anmeldung(a), basis).method("PROPFIND", RequestBody.create(new byte[0], null))
                    .header("Depth", "0").build());
            if (WebdavRegel.OK.equals(e)) pauseAufheben();
            return e;
        } catch (UnknownHostException x) {
            return HttpExternRegel.EIGENES_NETZ.equals(x.getMessage()) ? HttpExternRegel.EIGENES_NETZ : WebdavRegel.VERBINDUNG;
        } catch (Throwable x) {
            return WebdavRegel.VERBINDUNG;
        }
    }

    // ---------------------------------------------------------------- Aufnahmen und Stand

    private static List<WebdavRegel.Clip> clips(Map<String, Long> behalten) {
        List<WebdavRegel.Clip> l = new ArrayList<>();
        for (Map.Entry<String, Long> e : behalten.entrySet()) {
            File f = datei(e.getKey());
            if (f != null) l.add(new WebdavRegel.Clip(e.getKey(), f.length(), e.getValue()));
        }
        return l;
    }

    /** Gezielt nach Namen, ohne Ordnerliste (die ist auf Karten unter unserer Kennung nicht verlässlich). */
    private static File datei(String stamm) {
        StorageManager sm = StorageManager.getInstance();
        List<File> ordner = new ArrayList<>(sm.getAllSurveillanceDirs());
        ordner.addAll(sm.getAllRecordingsDirs());
        ordner.addAll(sm.getAllProximityDirs());
        ordner.addAll(sm.getAllEreignisDirs());
        for (File o : ordner) {
            File f = new File(o, stamm + ".mp4");
            if (f.isFile() && f.canRead() && f.length() > 0) return f;
        }
        return null;
    }

    private static String monat() { return new SimpleDateFormat("yyyy-MM", Locale.ROOT).format(new Date()); }

    private static File standDatei() { return new File(DaemonStorage.path("webdav.json")); }

    private static JSONObject lesen() {
        try {
            File f = standDatei();
            if (f.isFile()) return new JSONObject(new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8));
        } catch (Throwable ignored) { }
        return new JSONObject();
    }

    private static boolean schreiben(JSONObject s) {
        try {
            File f = standDatei(), t = new File(f.getPath() + ".tmp");
            Files.write(t.toPath(), s.toString().getBytes(StandardCharsets.UTF_8));
            return t.renameTo(f);
        } catch (Throwable e) {
            LOG.warn("Stand nicht gespeichert");
            return false;
        }
    }

    /** Nach neuen Einstellungen gleich wieder versuchen, auch Aufnahmen mit drei Fehlversuchen. */
    public static void pauseAufheben() {
        synchronized (STAND) {
            try { schreiben(lesen().put("pauseBis", 0L).put("grund", "").put("versuche", new JSONObject())); }
            catch (Exception ignored) { }
        }
    }

    /** Neuen Abschnitt speichern; {@code null} und {@code grund[0]} bei Fehler. */
    public static JSONObject aendern(JSONObject req, String[] grund) throws Exception {
        JSONObject neu = WebdavRegel.aendern(abschnitt(), req, klar -> {
            String e = CredentialCipher.encrypt(klar);
            return CredentialCipher.isEncrypted(e) ? e : null;
        }, grund);
        if (neu == null) return null;
        if (!UnifiedConfigManager.replaceSection(WebdavRegel.ABSCHNITT, neu)) { grund[0] = "speichern"; return null; }
        pauseAufheben();
        return neu;
    }

    /** Für die Oberfläche: nie das Passwort, nur ob eines gesetzt ist. */
    public static JSONObject fuerOberflaeche(JSONObject a) throws Exception {
        JSONObject s;
        synchronized (STAND) { s = lesen(); }
        WebdavRegel.monatStellen(s, monat());
        int offen = 0, zuGross = 0, aufgegeben = 0;
        JSONObject fertig = WebdavRegel.teil(s, "fertig"), versuche = WebdavRegel.teil(s, "versuche");
        for (WebdavRegel.Clip c : clips(Aufbewahrung.leseBehalten(UnifiedConfigManager.loadConfig()))) {
            if (fertig.has(c.stamm)) continue;
            if (WebdavRegel.zuGross(c, a)) zuGross++;
            else if (versuche.optInt(c.stamm) >= WebdavRegel.MAX_VERSUCHE) aufgegeben++;
            else offen++;
        }
        return new JSONObject().put("aktiv", WebdavRegel.aktiv(a)).put("adresse", a.optString("adresse"))
                .put("benutzer", a.optString("benutzer")).put("passwortGesetzt", !a.optString("passwort").isEmpty())
                .put("monatMb", WebdavRegel.monatMb(a)).put("dateiMb", WebdavRegel.dateiMb(a))
                .put("verbrauchtMb", (s.optLong("bytes") + WebdavRegel.MB - 1) / WebdavRegel.MB)
                .put("kopiert", fertig.length()).put("offen", offen).put("zuGross", zuGross).put("aufgegeben", aufgegeben)
                .put("grund", s.optString("grund"));
    }
}
