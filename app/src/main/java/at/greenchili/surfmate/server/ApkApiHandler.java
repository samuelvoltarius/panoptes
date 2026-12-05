package at.greenchili.surfmate.server;

import at.greenchili.surfmate.appupdate.ApkKatalog;
import at.greenchili.surfmate.appupdate.ApkZertifikat;
import at.greenchili.surfmate.appupdate.FremdApk;
import at.greenchili.surfmate.appupdate.FremdApkRegel;
import at.greenchili.surfmate.appupdate.LauncherPaket;
import at.greenchili.surfmate.storage.Dateiablage;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 0.1.43.30 Apps aufs Zentraldisplay installieren (05.12.: „Bauen als Opt-in“). Eine APK kommt vom Handy oder
 * aus der Weboberfläche, wird geprüft ({@link FremdApkRegel}) und wartet dann auf den Autobildschirm. Installiert
 * wird nur, wenn dort jemand auf „Installieren“ tippt UND danach im Android-Installer bestätigt
 * ({@code FremdApkInstaller}, PackageInstaller-Sitzung im App-Prozess). Nie still, nie {@code pm install}, kein
 * ADB über WLAN, kein BYD-Entwicklerpasswort.
 *
 * <ul>
 *   <li>{@code GET /api/apk} — {@code {ok, an, amDisplay, maxBytes, teilBytes, auftraege:[…], letzte:[…]}}</li>
 *   <li>{@code GET /api/apk/katalog} — kuratierte Liste mit Links zu offiziellen Quellen ({@link ApkKatalog})</li>
 *   <li>{@code POST /api/apk/schalter} {@code {an}} — nur der Autobildschirm (Panoptes-App), Standard aus</li>
 *   <li>{@code POST /api/apk/start|teil|fertig|abbrechen} — Hochladen in Teilen wie {@link DateienApiHandler};
 *       {@code fertig} prüft und legt einen Auftrag an (höchstens {@link #MAX_AUFTRAEGE}, {@link #LEBEN_MS})</li>
 *   <li>{@code POST /api/apk/verwerfen} {@code {id}} — Auftrag löschen</li>
 *   <li>{@code POST /api/apk/installieren} {@code {id}} — nur Autobildschirm, nur im Stand, Schalter an</li>
 *   <li>{@code POST /api/apk/abholen} {@code {marke}} und {@code /api/apk/ergebnis} — nur die Panoptes-App</li>
 * </ul>
 *
 * Rechte: Login; Kopplungen nur Art {@code handy} mit Recht {@code apps_installieren} und nur Hochladen/Lesen/Verwerfen
 * ({@link ExternGuard}), Web-Sitzung ebenso nur mit dem Recht ({@link WebHandyGuard#apkErlaubt}). Jede Aktion steht im
 * {@link BefehlsLog} ({@code apk.*}), Empfang und Ergebnis kommen als Meldung {@value #KATEGORIE}.
 */
public final class ApkApiHandler {

    public static final String PFAD = "/api/apk";
    static final String KATEGORIE = "apps.apk";
    static final int MAX_AUFTRAEGE = 3;
    static final long LEBEN_MS = 30L * 60 * 1000;
    static final int MAX_LETZTE = 10;
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final java.util.regex.Pattern ID = java.util.regex.Pattern.compile("[0-9a-f]{16}");

    // ------------------------------------------------------------------ austauschbar für Tests

    /** Steht die Anfrage am Autobildschirm in der Panoptes-App? (Loopback + App-UID, wie {@code /api/zugang/code}). */
    interface AmDisplay {
        boolean pruefe();
    }

    static volatile AmDisplay amDisplay = () -> {
        try {
            if (!AuthMiddleware.isDirektAmAuto()) return false;
            int port = AuthMiddleware.direktQuellport();
            int uid = port > 0 ? LoopbackPeer.clientUid(port, at.greenchili.surfmate.daemon.CameraDaemon.HTTP_PORT) : -1;
            int app = IpcAufrufer.quelle.appUid(false);
            return app >= 10_000 && uid == app;
        } catch (Throwable t) {
            return false;
        }
    };

    interface Stand {
        String bewegungsGrund();
    }

    static volatile Stand stand = () -> {
        try {
            return at.greenchili.surfmate.byd.routing.DrivingSafetyGuard.getMovementBlockReason();
        } catch (Throwable t) {
            return "state_unknown";
        }
    };

    static volatile DisplayApiHandler.AppBruecke bruecke = befehl -> {
        RemoteDevViewBridgeClient.Response r = new RemoteDevViewBridgeClient().send(befehl);
        return r == null ? null : r.metadata;
    };

    static volatile LauncherPaket.Geraet geraet = LauncherPaket.SHELL;
    static volatile java.util.function.IntSupplier sdk = () -> android.os.Build.VERSION.SDK_INT;
    static volatile File basis = null;

    interface Melder {
        void melden(String titel, String text, boolean warnung);
    }

    static volatile Melder melder = (titel, text, warnung) -> {
        try {
            at.greenchili.surfmate.notifications.NotificationBus.get().publish(
                    new at.greenchili.surfmate.notifications.NotificationEvent(KATEGORIE,
                            warnung ? at.greenchili.surfmate.notifications.NotificationEvent.Severity.WARN
                                    : at.greenchili.surfmate.notifications.NotificationEvent.Severity.INFO,
                            titel, text, "apps-apk", "/local/apps.html#apk", null));
        } catch (Throwable ignored) {
        }
    };

    // ------------------------------------------------------------------ Zustand (nur im Speicher)

    static final class Auftrag {
        final String id, paket, versionName, zertifikat, von;
        final long versionCode, groesse, zeit;
        final File datei;
        final FremdApkRegel.Urteil urteil;
        final long installiertVersion;
        String zustand = "wartet";   // wartet | laeuft
        String ergebnisMarke;

        Auftrag(String id, FremdApk.Manifest m, String zertifikat, long groesse, long zeit, File datei,
                FremdApkRegel.Urteil urteil, long installiertVersion, String von) {
            this.id = id;
            this.paket = m.paket;
            this.versionName = m.versionName;
            this.versionCode = m.versionCode;
            this.zertifikat = zertifikat;
            this.groesse = groesse;
            this.zeit = zeit;
            this.datei = datei;
            this.urteil = urteil;
            this.installiertVersion = installiertVersion;
            this.von = von;
        }

        JSONObject json() throws Exception {
            JSONObject o = new JSONObject().put("id", id).put("paket", paket).put("versionCode", versionCode)
                    .put("versionName", versionName == null ? JSONObject.NULL : versionName)
                    .put("zertifikat", zertifikat).put("groesse", groesse).put("zeit", zeit).put("von", von)
                    .put("zustand", zustand).put("update", urteil.update)
                    .put("warnungen", new JSONArray(urteil.warnungen))
                    .put("rechte", new JSONArray(urteil.sensibleRechte));
            if (urteil.update) o.put("installiertVersion", installiertVersion);
            ApkKatalog.Eintrag k = ApkKatalog.zuPaket(paket);
            if (k != null) o.put("katalog", k.id);
            return o;
        }
    }

    private static final Map<String, Auftrag> AUFTRAEGE = new LinkedHashMap<>();
    private static final Deque<JSONObject> LETZTE = new ArrayDeque<>();
    static final Rueckfrage ABHOLEN = new Rueckfrage();
    private static Dateiablage upload;
    private static boolean aufgeraeumt;

    private ApkApiHandler() {}

    static synchronized File basis() {
        File b = basis != null ? basis : new File(at.greenchili.surfmate.util.DaemonStorage.path("apk_installieren"));
        if (!aufgeraeumt) {
            // Aufträge leben nur im Speicher: nach einem Neustart liegen gebliebene Dateien weg
            loeschenRekursiv(new File(b, "auftraege"));
            aufgeraeumt = true;
        }
        return b;
    }

    static synchronized Dateiablage upload() {
        if (upload == null) upload = new Dateiablage(new File(basis(), "upload"));
        return upload;
    }

    /** Für Tests: alles zurück. */
    static synchronized void zuruecksetzen(File neueBasis) {
        for (Auftrag a : AUFTRAEGE.values()) a.datei.delete();
        AUFTRAEGE.clear();
        LETZTE.clear();
        basis = neueBasis;
        upload = null;
        aufgeraeumt = false;
    }

    // ------------------------------------------------------------------ Schalter (Standard aus)

    static synchronized boolean an() {
        try {
            File f = new File(basis(), "schalter.json");
            if (!f.isFile() || Files.isSymbolicLink(f.toPath())) return false;
            String s = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
            return new JSONObject(s).optBoolean("an", false);
        } catch (Throwable t) {
            return false;
        }
    }

    static synchronized boolean setzeAn(boolean an) {
        try {
            File b = basis();
            Files.createDirectories(b.toPath());
            Path ziel = b.toPath().resolve("schalter.json");
            Path tmp = b.toPath().resolve("schalter.json.neu");
            Files.deleteIfExists(tmp);
            Files.write(tmp, new JSONObject().put("an", an).toString().getBytes(StandardCharsets.UTF_8),
                    StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
            Files.move(tmp, ziel, StandardCopyOption.REPLACE_EXISTING);
            if (!an) {
                for (Auftrag a : AUFTRAEGE.values()) a.datei.delete();
                AUFTRAEGE.clear();
            }
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    // ------------------------------------------------------------------ Anfragen

    public static boolean handle(String method, String path, String body, OutputStream out) throws Exception {
        String p = path.contains("?") ? path.substring(0, path.indexOf('?')) : path;
        if (!p.equals(PFAD) && !p.startsWith(PFAD + "/")) return false;
        long now = System.currentTimeMillis();
        aufraeumen(now);
        if (p.equals(PFAD)) {
            if (!"GET".equals(method)) return fehler(out, 405, "methode");
            HttpResponse.sendJson(out, stand(now).toString());
            return true;
        }
        if (p.equals(PFAD + "/katalog")) {
            if (!"GET".equals(method)) return fehler(out, 405, "methode");
            HttpResponse.sendJson(out, new JSONObject().put("ok", true).put("apps", ApkKatalog.alsJson()).toString());
            return true;
        }
        if (!"POST".equals(method)) return fehler(out, 405, "methode");
        JSONObject req;
        try {
            req = new JSONObject(body == null || body.isEmpty() ? "{}" : body);
        } catch (Exception e) {
            return fehler(out, 400, "json");
        }
        switch (p.substring(PFAD.length())) {
            case "/schalter": {
                if (!amDisplay.pruefe()) return fehler(out, 403, "nur_display");
                boolean an = req.optBoolean("an", false);
                boolean ok = setzeAn(an);
                BefehlsLog.ereignis("apk.schalter", ok ? (an ? "an" : "aus") : "fehler", null, null);
                if (!ok) return fehler(out, 500, "speichern");
                HttpResponse.sendJson(out, new JSONObject().put("ok", true).put("an", an).toString());
                return true;
            }
            case "/start": {
                if (!an()) return fehler(out, 409, "aus");
                long groesse = req.optLong("groesse", -1);
                if (groesse <= 0) return fehler(out, 400, "leer");
                if (groesse > FremdApkRegel.MAX_BYTES) return fehler(out, 413, "zu_gross");
                synchronized (ApkApiHandler.class) {
                    if (AUFTRAEGE.size() >= MAX_AUFTRAEGE) return fehler(out, 409, "zu_viele");
                }
                Dateiablage a = upload();
                Dateiablage.Antwort r = a.start("paket-" + zufall() + ".bin", groesse, frei(a), now);
                if (!r.ok()) return fehler(out, 400, r.grund);
                BefehlsLog.ereignis("apk.hochladen", "gestartet", null, null);
                HttpResponse.sendJson(out, new JSONObject().put("ok", true).put("id", r.wert)
                        .put("teilBytes", Dateiablage.TEIL_BYTES).toString());
                return true;
            }
            case "/teil": {
                if (!an()) return fehler(out, 409, "aus");
                byte[] daten;
                try {
                    daten = java.util.Base64.getDecoder().decode(req.optString("daten", ""));
                } catch (IllegalArgumentException e) {
                    return fehler(out, 400, "daten");
                }
                Dateiablage.Antwort r = upload().teil(req.optString("id", ""), req.optInt("nr", -1), daten, now);
                if (!r.ok()) return fehler(out, 400, r.grund);
                HttpResponse.sendJson(out, new JSONObject().put("ok", true).toString());
                return true;
            }
            case "/abbrechen": {
                HttpResponse.sendJson(out, new JSONObject().put("ok", upload().abbrechen(req.optString("id", "")))
                        .toString());
                return true;
            }
            case "/fertig":
                return fertig(out, req.optString("id", ""), now);
            case "/verwerfen": {
                Auftrag a = entfernen(req.optString("id", ""));
                BefehlsLog.ereignis("apk.verwerfen", a == null ? "unbekannt" : "ok", null, null);
                if (a == null) return fehler(out, 404, "unbekannt");
                HttpResponse.sendJson(out, new JSONObject().put("ok", true).toString());
                return true;
            }
            case "/installieren":
                return installieren(out, req.optString("id", ""), now);
            case "/abholen":
                return abholen(out, req.optString("marke", ""), req.optString("id", ""), now);
            case "/ergebnis":
                return ergebnis(out, req, now);
            default:
                return fehler(out, 404, "unbekannt");
        }
    }

    static synchronized JSONObject stand(long now) throws Exception {
        JSONArray l = new JSONArray();
        for (Auftrag a : AUFTRAEGE.values()) l.put(a.json());
        JSONArray z = new JSONArray();
        for (JSONObject o : LETZTE) z.put(o);
        return new JSONObject().put("ok", true).put("an", an()).put("amDisplay", amDisplay.pruefe())
                .put("maxBytes", FremdApkRegel.MAX_BYTES).put("teilBytes", Dateiablage.TEIL_BYTES)
                .put("auftraege", l).put("letzte", z).put("imStand", stand.bewegungsGrund() == null);
    }

    /** Hochgeladene Datei prüfen und als Auftrag ablegen. */
    static boolean fertig(OutputStream out, String uploadId, long now) throws Exception {
        if (!an()) return fehler(out, 409, "aus");
        Dateiablage up = upload();
        Dateiablage.Antwort r = up.fertig(uploadId, now);
        if (!r.ok()) return fehler(out, 400, r.grund);
        String id = zufall();
        File ordner = new File(basis(), "auftraege");
        File datei = new File(ordner, id + ".apk");
        try {
            Path o = ordner.toPath();
            if (Files.isSymbolicLink(o)) throw new IllegalStateException("ziel");
            Files.createDirectories(o);
            Files.move(new File(up.ordner(), r.wert).toPath(), datei.toPath(), StandardCopyOption.REPLACE_EXISTING);
        } catch (Exception e) {
            up.loeschen(r.wert);
            BefehlsLog.ereignis("apk.empfangen", "ziel", null, null);
            return fehler(out, 500, "ziel");
        }
        FremdApk.Manifest m = null;
        String lesefehler = null;
        try {
            m = FremdApk.lies(datei);
        } catch (FremdApk.Fehler f) {
            lesefehler = f.grund;
        }
        FremdApkRegel.Urteil u;
        long instVersion = 0;
        String zert = null;
        if (m == null) {
            u = null;
        } else {
            zert = ApkZertifikat.sha256(datei);
            FremdApk.Stand s = FremdApk.gueltigerName(m.paket) && !FremdApkRegel.geschuetzt(m.paket)
                    ? FremdApk.stand(geraet, m.paket) : null;
            instVersion = s == null ? 0 : s.versionCode;
            String zertInst = s != null && s.apkPfad != null ? ApkZertifikat.sha256(new File(s.apkPfad)) : null;
            u = FremdApkRegel.pruefe(datei.length(), m, zert, s, zertInst, sdk.getAsInt(),
                    ApkKatalog.zertifikate(m.paket));
        }
        String grund = m == null ? lesefehler : u.grund;
        if (grund != null) {
            datei.delete();
            String zielName = m != null && FremdApk.gueltigerName(m.paket) ? m.paket : null;
            BefehlsLog.ereignis("apk.empfangen", grund, AppsApiHandler.ziel(zielName), zielName);
            JSONObject a = new JSONObject().put("ok", false).put("grund", grund);
            if (zielName != null) a.put("paket", zielName);
            HttpResponse.sendJson(out, 422, a.toString());
            return true;
        }
        Auftrag a = new Auftrag(id, m, zert, datei.length(), now, datei, u, instVersion, herkunft());
        synchronized (ApkApiHandler.class) {
            if (AUFTRAEGE.size() >= MAX_AUFTRAEGE) {
                datei.delete();
                return fehler(out, 409, "zu_viele");
            }
            AUFTRAEGE.put(id, a);
        }
        BefehlsLog.ereignis("apk.empfangen", "ok", AppsApiHandler.ziel(m.paket), m.paket);
        melder.melden(Messages.text("apk.meldung_neu_titel", "App waiting for confirmation"),
                Messages.text("apk.meldung_neu_text",
                        "{0} {1} was sent to the car. It is only installed if you confirm it at the car screen.",
                        m.paket, m.versionName == null ? "" : m.versionName), false);
        HttpResponse.sendJson(out, new JSONObject().put("ok", true).put("auftrag", a.json()).toString());
        return true;
    }

    static boolean installieren(OutputStream out, String id, long now) throws Exception {
        if (!amDisplay.pruefe()) return fehler(out, 403, "nur_display");
        if (!an()) return fehler(out, 409, "aus");
        if (stand.bewegungsGrund() != null) return fehler(out, 409, "nicht_in_p");
        Auftrag a;
        synchronized (ApkApiHandler.class) {
            a = AUFTRAEGE.get(id);
            if (a == null) return fehler(out, 404, "unbekannt");
            if (!"wartet".equals(a.zustand)) return fehler(out, 409, "laeuft");
            a.zustand = "laeuft";
        }
        // frisch nachlesen: seit dem Empfang kann am Gerät etwas installiert worden sein
        String g = nachpruefen(a);
        if (g != null) {
            synchronized (ApkApiHandler.class) {
                a.zustand = "wartet";
            }
            BefehlsLog.ereignis("apk.installieren", g, AppsApiHandler.ziel(a.paket), a.paket);
            return fehler(out, 409, g);
        }
        String marke = ABHOLEN.frage("abholen", a.id, now);
        String ergebnisMarke = zufall() + zufall();
        synchronized (ApkApiHandler.class) {
            a.ergebnisMarke = ergebnisMarke;
        }
        JSONObject antwort = bruecke.senden(new JSONObject().put("command", "apk").put("auftrag", a.id)
                .put("marke", marke).put("ergebnis", ergebnisMarke).put("paket", a.paket)
                .put("versionCode", a.versionCode).put("zertifikat", a.zertifikat).put("groesse", a.groesse));
        boolean ok = antwort != null && antwort.optBoolean("success", false);
        BefehlsLog.ereignis("apk.installieren", ok ? "gestartet" : "app", AppsApiHandler.ziel(a.paket), a.paket);
        if (!ok) {
            synchronized (ApkApiHandler.class) {
                a.zustand = "wartet";
                a.ergebnisMarke = null;
            }
            return fehler(out, 503, antwort == null ? "app" : antwort.optString("grund", "app"));
        }
        HttpResponse.sendJson(out, new JSONObject().put("ok", true).put("zustand", "laeuft").toString());
        return true;
    }

    /** Prüft den Auftrag noch einmal gegen den Stand am Gerät; null = ok. */
    static String nachpruefen(Auftrag a) {
        try {
            if (!a.datei.isFile() || Files.isSymbolicLink(a.datei.toPath())) return "datei";
            FremdApk.Manifest m = FremdApk.lies(a.datei);
            String zert = ApkZertifikat.sha256(a.datei);
            if (!a.paket.equals(m.paket) || a.versionCode != m.versionCode || zert == null || !zert.equals(a.zertifikat)) {
                return "datei";
            }
            FremdApk.Stand s = FremdApk.stand(geraet, m.paket);
            String zertInst = s.apkPfad != null ? ApkZertifikat.sha256(new File(s.apkPfad)) : null;
            return FremdApkRegel.pruefe(a.datei.length(), m, zert, s, zertInst, sdk.getAsInt(),
                    ApkKatalog.zertifikate(m.paket)).grund;
        } catch (FremdApk.Fehler f) {
            return f.grund;
        } catch (Throwable t) {
            return "datei";
        }
    }

    static boolean abholen(OutputStream out, String marke, String id, long now) throws Exception {
        if (!amDisplay.pruefe()) return fehler(out, 403, "nur_display");
        Auftrag a;
        synchronized (ApkApiHandler.class) {
            a = AUFTRAEGE.get(id);
        }
        if (a == null || !"laeuft".equals(a.zustand) || !ABHOLEN.bestaetigt(marke, "abholen", id, now)
                || Files.isSymbolicLink(a.datei.toPath()) || !a.datei.isFile()) {
            return fehler(out, 403, "marke");
        }
        long groesse = a.datei.length();
        try (InputStream in = Files.newInputStream(a.datei.toPath(), StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
            out.write(("HTTP/1.1 200 OK\r\nContent-Type: application/octet-stream\r\nContent-Length: " + groesse
                    + "\r\nX-Content-Type-Options: nosniff\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n")
                    .getBytes(StandardCharsets.US_ASCII));
            byte[] b = new byte[64 * 1024];
            int r;
            while ((r = in.read(b)) > 0) out.write(b, 0, r);
            out.flush();
        }
        return true;
    }

    /** Ergebnis der App ({@code installiert}, {@code abgebrochen}, {@code fehler}); „installiert“ wird zurückgelesen. */
    static boolean ergebnis(OutputStream out, JSONObject req, long now) throws Exception {
        if (!amDisplay.pruefe()) return fehler(out, 403, "nur_display");
        String id = req.optString("id", "");
        String marke = req.optString("marke", "");
        Auftrag a;
        synchronized (ApkApiHandler.class) {
            a = AUFTRAEGE.get(id);
            if (a == null || a.ergebnisMarke == null || !MessageDigest.isEqual(
                    a.ergebnisMarke.getBytes(StandardCharsets.US_ASCII), marke.getBytes(StandardCharsets.US_ASCII))) {
                return fehler(out, 403, "marke");
            }
        }
        String status = req.optString("status", "fehler");
        if (!"installiert".equals(status) && !"abgebrochen".equals(status)) status = "fehler";
        if ("installiert".equals(status)) {
            // zurücklesen statt glauben: steht die neue Version jetzt am Gerät?
            FremdApk.Stand s = FremdApk.stand(geraet, a.paket);
            if (!s.bekannt || !s.installiert || s.versionCode != a.versionCode) status = "unbelegt";
        }
        entfernen(id);
        JSONObject l = new JSONObject().put("paket", a.paket).put("versionName", a.versionName == null ? "" : a.versionName)
                .put("ergebnis", status).put("zeit", now);
        synchronized (ApkApiHandler.class) {
            LETZTE.addFirst(l);
            while (LETZTE.size() > MAX_LETZTE) LETZTE.removeLast();
        }
        BefehlsLog.ereignis("apk.ergebnis", status, AppsApiHandler.ziel(a.paket), a.paket);
        boolean gut = "installiert".equals(status);
        String v = a.versionName == null ? "" : a.versionName;
        melder.melden(gut ? Messages.text("apk.meldung_ok_titel", "App installed")
                        : Messages.text("apk.meldung_nicht_titel", "App not installed"),
                gut ? Messages.text("apk.meldung_ok_text", "{0} {1} is installed.", a.paket, v)
                        : Messages.text("apk.meldung_nicht_text", "{0} {1} was not installed ({2}).", a.paket, v, status),
                !gut && !"abgebrochen".equals(status));
        HttpResponse.sendJson(out, new JSONObject().put("ok", true).put("ergebnis", status).toString());
        return true;
    }

    // ------------------------------------------------------------------ Hilfen

    static synchronized Auftrag entfernen(String id) {
        if (id == null || !ID.matcher(id).matches()) return null;
        Auftrag a = AUFTRAEGE.remove(id);
        if (a != null) a.datei.delete();
        return a;
    }

    static synchronized void aufraeumen(long now) {
        for (Iterator<Auftrag> it = AUFTRAEGE.values().iterator(); it.hasNext(); ) {
            Auftrag a = it.next();
            if (now - a.zeit > LEBEN_MS || now < a.zeit) {
                a.datei.delete();
                it.remove();
                BefehlsLog.ereignis("apk.abgelaufen", "ok", AppsApiHandler.ziel(a.paket), a.paket);
            }
        }
        if (upload != null) upload.aufraeumen(now);
    }

    static synchronized int anzahl() {
        return AUFTRAEGE.size();
    }

    static synchronized List<String> ids() {
        return new ArrayList<>(AUFTRAEGE.keySet());
    }

    private static String herkunft() {
        if (AuthMiddleware.isExternRequest()) return "handy";
        if (AuthMiddleware.isHandyWebRequest()) return "web";
        if (AuthMiddleware.isDirektAmAuto()) return "display";
        return "login";
    }

    private static String zufall() {
        byte[] b = new byte[8];
        RANDOM.nextBytes(b);
        StringBuilder sb = new StringBuilder();
        for (byte x : b) sb.append(String.format(Locale.ROOT, "%02x", x));
        return sb.toString();
    }

    private static long frei(Dateiablage a) {
        long f = a.ordner().getUsableSpace();
        File eltern = a.ordner().getParentFile();
        if (f <= 0 && eltern != null) f = eltern.getUsableSpace();
        return f;
    }

    private static void loeschenRekursiv(File f) {
        try {
            if (f == null || !f.exists() || Files.isSymbolicLink(f.toPath())) {
                if (f != null && Files.isSymbolicLink(f.toPath())) f.delete();
                return;
            }
            File[] k = f.listFiles();
            if (k != null) for (File x : k) if (x.isFile() || Files.isSymbolicLink(x.toPath())) x.delete();
        } catch (Throwable ignored) {
        }
    }

    private static boolean fehler(OutputStream out, int status, String grund) throws Exception {
        HttpResponse.sendJson(out, status, new JSONObject().put("ok", false).put("grund", grund).toString());
        return true;
    }
}
