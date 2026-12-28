package at.greenchili.surfmate.server;

import org.json.JSONObject;

import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketAddress;

/**
 * 0.1.43.55 Werkstattmodus: Welche Anfragen vom Autobildschirm sind ohne PIN zu? Die Prüfung läuft im Server vor jedem
 * Handler; die Oberfläche zeigt nur an, was hier entschieden wird.
 *
 * <p>Für {@code /api/} und die Medienwege gilt eine <b>Erlaubnisliste</b>: Was nicht in {@link #OFFEN} oder
 * {@link #LESEN} steht, ist zu, also auch jeder neue Weg, bis ihn jemand bewusst einordnet. Offen bleibt alles zum Fahren
 * und Bedienen des Autos (Klima, Fahrzeug, Live-Kameras, Totwinkel, Tacho), Updates, Fernansicht, Tier- und
 * Campingmodus. Seiten und Bausteine der Oberfläche sind frei, sie enthalten keine Angaben.
 *
 * <p>Fernzugang, Kopplungen, Telegram und die eigenen Dienste betrifft das nie: Es zählt nur, wer am Gerät selbst sitzt
 * ({@link #amBildschirm}).
 */
final class WerkstattGuard {

    private WerkstattGuard() {}

    /** Offen, lesend und schreibend (genauer Pfad oder darunter). */
    static final String[] OFFEN = {
            WerkstattApiHandler.PFAD,
            "/api/vehicle", "/api/camping", "/api/tiermodus", "/api/quick-controls", "/api/keymap", "/api/tyres",
            "/api/positions", "/api/audio", "/api/innenklang", "/api/assistenz/hinweis",
            "/api/stream", "/api/bs", "/api/camview", "/api/start", "/api/stop", "/api/view",
            "/api/tacho", "/api/fernansicht", "/api/appupdate", "/api/update",
            "/api/system/ivi-reboot", "/api/system/background-access",
            "/api/surveillance/prepare-restart", "/api/surveillance/abort-restart", "/api/surveillance/camera-preview",
            // Meldet die App selbst (Führung, Tempolimit); gibt keine Orte zurück
            "/api/navi/fahrt", "/api/navi/tempolimit", "/api/navi/ankunft/stand",
            "/api/automations/event", "/api/einrichtung", "/api/i18n/lang", "/api/weckwort-messung", "/api/demo",
            "/api/display/sperre", "/api/display/hintergrund/bild",
            "/api/launcher/v1/apps", "/api/launcher/v1/auto", "/api/launcher/v1/fenster", "/api/launcher/v1/klima", "/api/launcher/v1/sitz",
            "/api/launcher/v1/home", "/api/launcher/v1/taste", "/api/launcher/v1/musik", "/api/launcher/v1/tacho",
            "/api/launcher/v1/update", "/api/launcher/v1/vehicle"};

    /** Nur lesend offen: Anzeigen; Ändern ist eine Einstellung und braucht die PIN. */
    static final String[] LESEN = {
            "/api/display", "/api/einstellungen/anzeige", "/api/settings/appearance", "/api/models/selected",
            "/api/surveillance/status", "/api/surveillance/gesundheit", "/api/surveillance/config",
            "/api/recording/mode", "/api/oem-dashcam/config", "/api/automations/list", "/api/performance",
            "/api/about/vehicle-info", "/api/neuigkeiten", "/api/sitzung/rechte",
            "/api/system/capabilities", "/api/system/daemon", "/api/system/status", "/api/system/profile",
            "/api/system/webstand",
            "/api/launcher/v1/summary", "/api/launcher/v1/traffic", "/api/launcher/v1/appearance",
            "/api/launcher/v1/layout", "/api/launcher/v1/hintergrund"};

    /** Wege außerhalb von {@code /api/}, die private Angaben liefern. */
    static final String[] PRIVAT_SONST = {"/video", "/thumb", "/parking/asset", "/ws/"};

    /** Teile der Launcher-Übersicht, die Orte oder Fahrten zeigen. */
    static final String[] LAUNCHER_PRIVAT = {"trip", "env", "navi", "naviApp", "fuehrung"};

    static boolean privat(String method, String pathOnly) {
        if (pathOnly == null) return true;
        if (!pathOnly.startsWith("/api")) {
            for (String p : PRIVAT_SONST) if (pathOnly.startsWith(p)) return true;
            return false;
        }
        for (String p : OFFEN) if (passt(pathOnly, p)) return false;
        if (WebSitzungRechte.lesend(method)) for (String p : LESEN) if (passt(pathOnly, p)) return false;
        return true;
    }

    private static boolean passt(String pfad, String p) {
        return pfad.equals(p) || pfad.startsWith(p + "/");
    }

    /**
     * Kommt die Anfrage von einer App am Gerät selbst (Panoptes, Launcher, Browser)? Verbindungen über einen Tunnel,
     * Tailscale und die eigenen Dienste (uid 1000/2000) sind es nicht. Unklar = ja, dann ist eher zu viel zu.
     */
    static boolean amBildschirm(SocketAddress peer, InetAddress lokal, boolean tunnel, boolean kopplung) {
        if (tunnel || kopplung) return false;
        if (!(peer instanceof InetSocketAddress)) return true;
        InetSocketAddress a = (InetSocketAddress) peer;
        if (a.getAddress() == null) return true;
        if (!a.getAddress().isLoopbackAddress() && !a.getAddress().equals(lokal)) return false;
        int uid;
        try {
            uid = IpcAufrufer.quelle.uid(a.getPort(), at.greenchili.surfmate.daemon.CameraDaemon.HTTP_PORT);
        } catch (Throwable t) {
            uid = -1;
        }
        return uid != IpcAufrufer.SYSTEM_UID && uid != IpcAufrufer.SHELL_UID;
    }

    /** Anfrage am Bildschirm, solange die PIN fehlt: gilt für den laufenden Thread bis zur nächsten Anfrage. */
    private static final ThreadLocal<Boolean> VERSTECKT = new ThreadLocal<>();
    private static final ThreadLocal<Boolean> BILDSCHIRM = new ThreadLocal<>();

    /** Sollen private Teile in einer offenen Antwort fehlen? */
    static boolean versteckt() {
        return Boolean.TRUE.equals(VERSTECKT.get());
    }

    /** Laufende Anfrage vom Bildschirm? Ohne Angabe (interner Aufruf) ja: Dann gilt die strengere Regel. */
    static boolean bildschirm() {
        return !Boolean.FALSE.equals(BILDSCHIRM.get());
    }

    static void setzeFuerTest(Boolean bildschirm, Boolean versteckt) {
        BILDSCHIRM.set(bildschirm);
        VERSTECKT.set(versteckt);
    }

    /**
     * Einmal je Anfrage nach der Anmeldung. Kostet ohne Werkstattmodus nur einen Vergleich.
     *
     * @return true = Antwort 423 ist geschrieben, nicht weiterleiten
     */
    static boolean sperrt(String method, String pathOnly, SocketAddress peer, InetAddress lokal, boolean tunnel,
            boolean kopplung, OutputStream out) throws Exception {
        VERSTECKT.remove();
        BILDSCHIRM.remove();
        boolean an = Werkstatt.get().aktiv();
        if (!an && !passt(pathOnly, WerkstattApiHandler.PFAD)) return false;
        boolean schirm = amBildschirm(peer, lokal, tunnel, kopplung);
        BILDSCHIRM.set(schirm);
        if (!an || !schirm || Werkstatt.get().frei()) return false;
        VERSTECKT.set(true);
        if (!privat(method, pathOnly)) return false;
        HttpResponse.sendJson(out, 423, antwort().toString());
        return true;
    }

    static JSONObject antwort() throws Exception {
        return new JSONObject().put("ok", false).put("success", false).put("grund", "werkstatt")
                .put("error", "werkstatt").put("text", Messages.get("display.werkstatt_gesperrt"));
    }

    /** Launcher-Übersicht ohne Fahrt, Ziel und Ort, solange die PIN fehlt. */
    static void launcherKuerzen(JSONObject summary) throws Exception {
        if (!versteckt()) return;
        for (String k : LAUNCHER_PRIVAT) summary.put(k, JSONObject.NULL);
    }
}
