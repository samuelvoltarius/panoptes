package at.greenchili.surfmate.server;

import at.greenchili.surfmate.auth.AuthManager;
import at.greenchili.surfmate.daemon.CameraDaemon;

import java.io.OutputStream;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/**
 * Authentication middleware for HttpServer.
 *
 * Two-tier authentication:
 *
 *   Tier 1 — JWT (cookie or Authorization: Bearer): primary, all callers should use this.
 *
 *   Tier 2 — loopback safety net: requests originating from 127.0.0.1 are
 *            trusted ONLY when the request carries no tunnel-fingerprint
 *            headers (X-Forwarded-*, Cf-*, X-Real-Ip, Forwarded). This
 *            keeps developer-tools and ADB shell access working while
 *            blocking traffic relayed via cloudflared / zrok / ngrok which
 *            all forward to localhost but inject these proxy headers.
 *            Loopback connections dialed by tailscaled (userspace networking
 *            relays raw tailnet ports to 127.0.0.1 with no headers) are
 *            excluded as well, see {@link LoopbackPeer}.
 *
 * Public paths (no auth required at all):
 * - /auth/token       - Login endpoint (must be reachable)
 * - /auth/logout      - Logout endpoint (idempotent)
 * - /login.html       - Login page UI
 * - /login            - Login alias
 * - /shared/*         - Static assets (CSS, JS, fonts, models)
 * - /favicon.ico      - Browser favicon
 *
 * Notably NOT public anymore:
 * - /status           - leaks ACC/charging/recording state, requires auth
 * - /auth/status      - leaks deviceId, requires auth
 */
public class AuthMiddleware {

    // Paths that don't require authentication
    private static final Set<String> PUBLIC_PATHS = new HashSet<>(Arrays.asList(
        "/auth/status",  // Login page needs deviceId hint before user has JWT
        "/auth/token",
        "/auth/kopplung",   // Kopplungs-Code einlösen (eigener Code-Typ, rate-limitiert)
        "/auth/wallbox-eingabe",   // 0.1.20 go-e-Token per Handy (Einmal-Kennung 128 Bit, 10 min, ratenbegrenzt)
        "/auth/logout",
        "/login.html",
        "/login",
        "/favicon.ico",
        // PWA install assets — the browser fetches these as part of service-
        // worker registration and manifest discovery, with no Bearer header
        // (browser-internal fetch, not auth.js-wrapped).
        "/manifest.json",
        "/apple-touch-icon.png", "/apple-touch-icon-precomposed.png",   // 0.1.21 PWA: iOS holt das Symbol ohne Login
        "/sw.js"
    ));

    // Path prefixes that don't require authentication
    private static final String[] PUBLIC_PREFIXES = {
        "/shared/", // Static assets (CSS, JS, fonts, models)
        "/auth/kopplung/anfrage", // Kopplung per Anfrage: anlegen + abholen (Ablauf/Ratenlimit in KopplungsAnfragen)
        "/auth/telegram/",        // 0.1.21 Anmeldung per Telegram-Erlauben: anfrage + abholen (Ratenlimit in TelegramAnmeldung)
        "/i18n/"    // Language files
    };

    // Cookie name for JWT
    private static final String JWT_COOKIE_NAME = "byd_session";

    /** {@code scope}-Claim des JWT der laufenden Anfrage (null = normale Anmeldung oder keine). */
    private static final ThreadLocal<String> REQUEST_SCOPE = new ThreadLocal<>();
    /** Kopplungs-id ({@code kid}) der laufenden Anfrage, nur bei Kopplungs-JWT. */
    private static final ThreadLocal<String> REQUEST_KID = new ThreadLocal<>();
    /** Vollzugriff-Sitzung ({@code sid}) der laufenden Anfrage, nur bei scope fernvoll. */
    private static final ThreadLocal<String> REQUEST_SID = new ThreadLocal<>();
    /** Gegenstelle der laufenden Anfrage; null, wenn sie Tunnel-Merkmale trägt. */
    private static final ThreadLocal<java.net.SocketAddress> REQUEST_PEER = new ThreadLocal<>();

    /** Kopplungs-id der laufenden Anfrage oder null. */
    public static String requestKopplungsId() {
        return isExternRequest() ? REQUEST_KID.get() : null;
    }

    /** 0.1.26.1: Kopplungs-id hinter der Web-Sitzung der Handy-App (scope handyweb) oder null. */
    public static String requestWebKopplungsId() {
        return isHandyWebRequest() ? REQUEST_KID.get() : null;
    }

    /** 0.1.20: true, wenn die laufende Anfrage aus der Web-Sitzung der Handy-App kommt (scope handyweb, Stufe B). */
    public static boolean isHandyWebRequest() {
        return at.greenchili.surfmate.auth.WebSitzung.SCOPE.equals(REQUEST_SCOPE.get());
    }

    /** 0.1.43.56: Web-Sitzung des Haupt-Handys ({@code Kopplungen.istHauptHandy}). */
    public static boolean isHauptHandyWeb() {
        String kid = requestWebKopplungsId();
        return kid != null && at.greenchili.surfmate.auth.Kopplungen.get().istHauptHandy(kid);
    }

    /**
     * Fern-Vollzugriff (07.12.2026): true, wenn die laufende Anfrage aus einer bestätigten Vollzugriff-Sitzung kommt
     * (scope {@code fernvoll}). Sie gilt wie der Login mit Zugangscode, aber nie als „direkt am Auto“.
     */
    public static boolean isFernVollRequest() {
        return at.greenchili.surfmate.auth.FernVollzugriff.SCOPE.equals(REQUEST_SCOPE.get());
    }

    /** Kopplung hinter der Vollzugriff-Sitzung oder null. */
    public static String requestFernVollKopplungsId() {
        return isFernVollRequest() ? REQUEST_KID.get() : null;
    }

    /** Sitzungs-id der Vollzugriff-Sitzung oder null. */
    public static String requestFernVollSid() {
        return isFernVollRequest() ? REQUEST_SID.get() : null;
    }

    /**
     * Voller Login ohne jede Bindung: Autobildschirm oder Login mit Zugangscode (JWT ohne scope oder Loopback). Nicht
     * Kopplung, nicht Web-Sitzung, nicht Vollzugriff. Nur so darf man den Fern-Vollzugriff einschalten.
     */
    public static boolean isVollerLoginOhneBindung() {
        return REQUEST_SCOPE.get() == null;
    }

    /** true, wenn die laufende Anfrage mit einem Kopplungs-JWT kam (EV-Cockpit u. a.). */
    public static boolean isExternRequest() {
        return at.greenchili.surfmate.auth.PairingCodes.SCOPE.equals(REQUEST_SCOPE.get());
    }

    /**
     * 0.1.33: true nur für den Autobildschirm selbst: voller Zugriff (kein Kopplungs-JWT, keine Web-Sitzung), echte
     * Loopback-Verbindung, nicht über tailscaled oder einen Tunnel. Ein Login aus der Ferne reicht hier nicht.
     */
    public static boolean isDirektAmAuto() {
        // Fernansicht (05.12.): solange jemand das Display aus der Ferne bedienen kann, ist ein Tipp am Display kein
        // Beweis mehr, dass jemand im Auto sitzt – sonst ließen sich Rechte „nur am Display“ aus der Ferne vergeben.
        return isLoopbackAmAuto() && !FernansichtApiHandler.fernbedienungLaeuft();
    }

    /**
     * Fernansicht: rohe Prüfung „Loopback vom Gerät selbst, kein Tunnel, nicht tailscaled, kein Kopplungs-JWT, keine
     * Web-Sitzung“ – auch während einer Fernansicht. Nur für deren eigene Knöpfe am Display (Beenden, Rückfrage).
     */
    public static boolean isLoopbackAmAuto() {
        java.net.SocketAddress peer = REQUEST_PEER.get();
        return peer != null && !isExternRequest() && !isHandyWebRequest() && !isFernVollRequest()
                && istLoopback(peer) && !relayedByTailscaled(peer) && eigenerAufrufer(peer);
    }

    /** Fernansicht: Loopback-Verbindung, die tailscaled weitergereicht hat (Tailscale, userspace networking). */
    static boolean isTailscaledRelay() {
        java.net.SocketAddress peer = REQUEST_PEER.get();
        return peer != null && istLoopback(peer) && relayedByTailscaled(peer);
    }

    /**
     * 0.1.37 Launcher: Quellport der laufenden Anfrage, nur für {@link #isDirektAmAuto()} (sonst -1). Daraus liest
     * {@link LauncherAufrufer}, welche App am anderen Ende sitzt.
     */
    static int direktQuellport() {
        java.net.SocketAddress peer = REQUEST_PEER.get();
        if (!isDirektAmAuto() || !(peer instanceof java.net.InetSocketAddress)) return -1;
        return ((java.net.InetSocketAddress) peer).getPort();
    }

    private static boolean istLoopback(java.net.SocketAddress a) {
        String s = a.toString();
        return s.contains("127.0.0.1") || s.contains("/0:0:0:0:0:0:0:1");
    }

    /** Für Tests: Gegenstelle der laufenden Anfrage. */
    static void setRequestPeerForTest(java.net.SocketAddress peer) {
        REQUEST_PEER.set(peer);
    }

    /** Für Tests und Handler-Prüfungen. */
    static void setRequestScopeForTest(String scope) {
        REQUEST_SCOPE.set(scope);
    }

    /** Für Tests: Vollzugriff-Sitzung der laufenden Anfrage. */
    static void setRequestSidForTest(String sid) {
        REQUEST_SID.set(sid);
    }

    /** Für Tests: Kopplungs-id der laufenden Anfrage. */
    static void setRequestKopplungForTest(String kid) {
        REQUEST_KID.set(kid);
    }

    /**
     * Check if request is authenticated.
     */
    public static boolean checkAuth(String path, String cookieHeader, String authHeader, OutputStream out) throws Exception {
        return checkAuth(path, cookieHeader, authHeader, out, null, false);
    }

    /**
     * Check if request is authenticated (with client address only).
     * Backwards-compat overload — assumes no tunnel headers (caller didn't pass them).
     */
    public static boolean checkAuth(String path, String cookieHeader, String authHeader,
                                     OutputStream out, java.net.SocketAddress clientAddress) throws Exception {
        return checkAuth(path, cookieHeader, authHeader, out, clientAddress, false);
    }

    /**
     * Full check with tunnel-header awareness.
     *
     * @param path Request path
     * @param cookieHeader Cookie header value
     * @param authHeader Authorization header value
     * @param out Output stream (for sending 401/redirect)
     * @param clientAddress Client socket address (for loopback Tier-2)
     * @param hasTunnelHeaders true if request carries reverse-proxy fingerprints
     *                        (X-Forwarded-*, Cf-*, X-Real-Ip, Forwarded). When
     *                        true, the loopback safety net is disabled.
     * @return true if authenticated or public path, false if should block
     */
    public static boolean checkAuth(String path, String cookieHeader, String authHeader,
                                     OutputStream out, java.net.SocketAddress clientAddress,
                                     boolean hasTunnelHeaders) throws Exception {
        // Jede Anfrage beginnt ohne Scope (Threads werden wiederverwendet).
        REQUEST_SCOPE.remove();
        REQUEST_KID.remove();
        REQUEST_SID.remove();
        if (hasTunnelHeaders || clientAddress == null) REQUEST_PEER.remove();
        else REQUEST_PEER.set(clientAddress);
        // Tier 0 — public paths (login UI, static assets, login submission)
        if (isPublicPath(path)) {
            return true;
        }

        // Tier 0.5 — signed thumb token. Browsers and Web Push service
        // workers fetch /thumb/<file>?t=<jws> as a plain HTTPS GET (no
        // Authorization header is available because the fetch happens
        // inside the OS notification banner, FCM image fetch, or iOS
        // notification service). Accept the request iff the token's
        // {@code sub} claim matches the requested filename and it is not
        // expired.
        if (path.startsWith("/thumb/")) {
            String[] split = splitPathAndQuery(path);
            String pathOnly = split[0];
            String token = queryParam(split[1], "t");
            if (token != null) {
                String filename = pathOnly.substring("/thumb/".length());
                String decoded = urlDecode(filename);
                if (AuthManager.validateThumbToken(decoded, token)
                        || AuthManager.validateThumbToken(filename, token)) {
                    return true;
                }
            }
        }
        // Same mechanism for Parking Intelligence stills used as push banner
        // images: /parking/asset/<sessionId>/<file>?t=<jws>, token subject
        // "<sessionId>/<file>". A JWT-carrying page load falls through to Tier 1.
        if (path.startsWith("/parking/asset/")) {
            String[] split = splitPathAndQuery(path);
            String token = queryParam(split[1], "t");
            if (token != null) {
                String subject = split[0].substring("/parking/asset/".length());
                String decoded = urlDecode(subject);
                if (AuthManager.validateThumbToken(decoded, token)
                        || AuthManager.validateThumbToken(subject, token)) {
                    return true;
                }
            }
        }

        // Tier 1 — JWT validation. This is the primary path: WebView (cookie),
        // frontend pages (Authorization header via auth.js), native callers
        // (cookie via DaemonHttpClient).
        String jwt = jwtFromHeaders(cookieHeader, authHeader);
        if (jwt != null && !jwt.isEmpty()) {
            AuthManager.JwtValidation validation = AuthManager.validateJwt(jwt);
            if (validation.valid) {
                REQUEST_SCOPE.set(validation.scope);
                REQUEST_KID.set(validation.kid);
                REQUEST_SID.set(validation.sid);
                return true;
            }
            // JWT was provided but invalid — log and fall through to Tier 2
            // (a stale cached JWT shouldn't lock out a legitimate same-device caller).
            log("JWT invalid for " + path + ": " + validation.error);
        }

        // Tier 2 — loopback safety net. Trust 127.0.0.1 / ::1 ONLY when no
        // tunnel-fingerprint headers are present. Reverse proxies (cloudflared,
        // zrok, ngrok) all forward to localhost but inject these headers — so
        // their absence is a strong signal we're talking to a same-device
        // caller. Defense in depth alongside Tier 1.
        //
        // tailscaled in userspace-networking mode relays a raw tailnet
        // connection to 127.0.0.1 without any header, so a loopback source
        // alone is not proof of a local caller: reject loopback connections
        // whose client socket belongs to tailscaled (see LoopbackPeer).
        if (!hasTunnelHeaders && clientAddress != null) {
            if (istLoopback(clientAddress) && !relayedByTailscaled(clientAddress)
                    && eigenerAufrufer(clientAddress)) {
                return true;
            }
        }

        return handleUnauthorized(path, out,
            jwt == null || jwt.isEmpty() ? "No session token" : "Invalid session token");
    }

    /**
     * Require a valid JWT with no public-path or loopback fallback.
     * Use this for sensitive surfaces where same-device shell access must not
     * silently become browser control.
     */
    public static boolean checkJwtOnly(String path, String cookieHeader, String authHeader,
                                       OutputStream out) throws Exception {
        REQUEST_SCOPE.remove();
        REQUEST_KID.remove();
        REQUEST_SID.remove();
        REQUEST_PEER.remove();
        String jwt = jwtFromHeaders(cookieHeader, authHeader);
        if (jwt != null && !jwt.isEmpty()) {
            AuthManager.JwtValidation validation = AuthManager.validateJwt(jwt);
            if (validation.valid) {
                REQUEST_SCOPE.set(validation.scope);
                REQUEST_KID.set(validation.kid);
                REQUEST_SID.set(validation.sid);
                return true;
            }
            log("JWT invalid for " + path + ": " + validation.error);
        }
        return handleUnauthorized(path, out,
            jwt == null || jwt.isEmpty() ? "No session token" : "Invalid session token");
    }

    /** Decides whether a loopback client socket was dialed by tailscaled. */
    interface RelayProbe {
        boolean isRelayedByTailscaled(int clientPort, int serverPort);
    }

    // Replaced in unit tests, which have no /proc.
    static volatile RelayProbe relayProbe = LoopbackPeer::isRelayedByTailscaled;

    /**
     * Rundgang 08.12. C-3: Loopback allein ist kein Beweis für „am Auto, eigene App“ – jede andere App im Auto erreicht
     * 127.0.0.1:8180 ebenso. Ohne Login gilt eine Loopback-Verbindung nur noch für eigene Aufrufer: Panoptes-App,
     * Panoptes-Launcher (gleiche Signatur), uid 1000 (Wächter-Daemons) und uid 2000 (Kamera-/Telegram-Daemon, adb
     * shell; tailscaled schließt {@link #relayedByTailscaled} aus). Fremde Apps brauchen einen Login wie jedes Gerät
     * im Netz. Fail-closed, Notschalter wie bei der IPC ({@link IpcAufrufer#NOTSCHALTER}). Siehe {@link LokalerAufrufer}.
     */
    interface AufruferProbe {
        boolean istEigenerAufrufer(int clientPort, int serverPort);
    }

    // In Unit-Tests ersetzt (dort gibt es kein /proc).
    static volatile AufruferProbe aufruferProbe = LokalerAufrufer::vertraut;

    private static boolean eigenerAufrufer(java.net.SocketAddress clientAddress) {
        if (!(clientAddress instanceof java.net.InetSocketAddress)) return false;
        int clientPort = ((java.net.InetSocketAddress) clientAddress).getPort();
        return aufruferProbe.istEigenerAufrufer(clientPort, CameraDaemon.HTTP_PORT);
    }

    private static boolean relayedByTailscaled(java.net.SocketAddress clientAddress) {
        if (!(clientAddress instanceof java.net.InetSocketAddress)) {
            return true;
        }
        int clientPort = ((java.net.InetSocketAddress) clientAddress).getPort();
        if (relayProbe.isRelayedByTailscaled(clientPort, CameraDaemon.HTTP_PORT)) {
            log("Loopback request relayed by tailscaled (client port " + clientPort
                    + "); JWT required");
            return true;
        }
        return false;
    }

    static String jwtFromHeaders(String cookieHeader, String authHeader) {
        if (authHeader != null && authHeader.startsWith("Bearer ")) {
            return authHeader.substring(7);
        }
        return extractJwtFromCookie(cookieHeader);
    }
    
    /**
     * Check if path is public (no auth required).
     */
    public static boolean isPublicPath(String path) {
        // Exact match
        if (PUBLIC_PATHS.contains(path)) {
            return true;
        }
        
        // Strip query string for matching
        String pathOnly = path.contains("?") ? path.substring(0, path.indexOf("?")) : path;
        if (PUBLIC_PATHS.contains(pathOnly)) {
            return true;
        }
        
        // Prefix match
        for (String prefix : PUBLIC_PREFIXES) {
            if (path.startsWith(prefix)) {
                return true;
            }
        }
        
        return false;
    }
    
    /**
     * Extract JWT from cookie header.
     */
    private static String extractJwtFromCookie(String cookieHeader) {
        if (cookieHeader == null) {
            return null;
        }
        
        // Parse cookies: "name1=value1; name2=value2"
        String[] cookies = cookieHeader.split(";");
        for (String cookie : cookies) {
            String[] parts = cookie.trim().split("=", 2);
            if (parts.length == 2 && parts[0].trim().equals(JWT_COOKIE_NAME)) {
                return parts[1].trim();
            }
        }
        
        return null;
    }
    
    /**
     * Handle unauthorized request.
     * For API requests, returns 401 JSON.
     * For page requests, redirects to login.
     */
    private static boolean handleUnauthorized(String path, OutputStream out, String reason) throws Exception {
        log("Unauthorized: " + path + " - " + reason);
        
        // API requests get 401 JSON
        if (path.startsWith("/api/") || path.startsWith("/ws") || 
            path.startsWith("/snapshot/") || path.startsWith("/video/") ||
            path.startsWith("/thumb/") || path.startsWith("/h264/") || path.equals("/status")) {
            
            String json = "{\"error\":\"Unauthorized\",\"reason\":\"" + reason + "\",\"login\":\"/login.html\"}";
            HttpResponse.sendUnauthorized(out, json);
            return false;
        }
        
        // Page requests get redirected to login (0.1.43.17: back only to a page that exists)
        HttpResponse.sendRedirect(out, loginUrl(path, statischDa));
        return false;
    }

    // ------------------------------------------------------------------ 0.1.43.17 Login-Rücksprung

    /**
     * Seiten, auf die der Login zurückspringen darf: dieselben Pfade wie im Seiten-Teil von {@code HttpServer}
     * (Quellvertrag {@code LoginZielTest} hält beide gleich). Ein unbekannter Pfad (z. B. {@code /l}) springt nach dem
     * Login auf die Startseite statt auf „Not Found“.
     */
    static final Set<String> SEITEN = new HashSet<>(Arrays.asList(
            "/", "/index.html",
            "/assistant", "/assistant.html", "/live-view", "/live-view.html", "/communicate", "/communicate.html",
            "/recording", "/recording.html", "/parking", "/parking.html", "/surveillance", "/surveillance.html",
            "/events", "/events.html", "/performance", "/performance.html", "/remote-dev-view", "/remote-dev-view.html",
            "/abrp", "/abrp.html", "/mqtt", "/mqtt.html", "/wireguard", "/wireguard.html", "/waechter", "/waechter.html",
            "/testfunktionen.html", "/wallbox.html", "/ladeplan.html", "/orte.html", "/dateien.html", "/display.html",
            "/camping.html", "/tiermodus.html", "/bericht", "/bericht.html", "/navi", "/navi.html", "/trips", "/trips.html",
            "/charging", "/charging.html", "/automations", "/automations.html", "/apps", "/apps.html",
            "/launcher", "/launcher.html", "/vehicle-control", "/vehicle-control.html", "/telegram", "/telegram.html",
            "/meldungen.html", "/byd-cloud", "/byd-cloud.html", "/road-sense", "/road-sense.html", "/system", "/system.html",
            "/network", "/network.html", "/notifications", "/notifications.html", "/seat-positions", "/seat-positions.html",
            "/key-mapping", "/key-mapping.html", "/fehler-melden.html", "/support-paket.html", "/fernansicht.html", "/auto-funktionen.html", "/about",
            "/about.html"));

    /** Gibt es diese statische Datei (relativ zum Web-Ordner, z. B. {@code local/x.html})? Setzt {@code HttpServer}. */
    private static volatile java.util.function.Predicate<String> statischDa;

    public static void setStatischDa(java.util.function.Predicate<String> p) {
        statischDa = p;
    }

    /** Ist {@code path} (mit oder ohne Query) eine Seite, auf die der Login zurückspringen darf? Rein, testbar. */
    static boolean loginZielBekannt(String path, java.util.function.Predicate<String> dateiDa) {
        if (path == null) return false;
        String p = path;
        int q = p.indexOf('?');
        if (q >= 0) p = p.substring(0, q);
        int h = p.indexOf('#');
        if (h >= 0) p = p.substring(0, h);
        if (!p.startsWith("/") || p.startsWith("//") || p.contains("\\") || p.contains("..")) return false;
        for (int i = 0; i < p.length(); i++) if (p.charAt(i) < 0x20 || p.charAt(i) == 0x7f) return false;
        if (SEITEN.contains(p)) return true;
        if ((p.startsWith("/local/") || p.startsWith("/shared/")) && p.endsWith(".html") && dateiDa != null) {
            try {
                return dateiDa.test(p.substring(1));
            } catch (Exception e) {
                return false;
            }
        }
        return false;
    }

    /** Ziel der Weiterleitung zum Login: mit {@code redirect} nur zu einer bekannten Seite außer der Startseite. */
    static String loginUrl(String path, java.util.function.Predicate<String> dateiDa) {
        if (!loginZielBekannt(path, dateiDa)) return "/login.html";
        String p = path.indexOf('?') >= 0 ? path.substring(0, path.indexOf('?')) : path;
        if ("/".equals(p) || "/index.html".equals(p)) return "/login.html";
        return "/login.html?redirect=" + urlEncode(path);
    }
    
    /**
     * Simple URL encoding for redirect parameter.
     */
    private static String urlEncode(String s) {
        try {
            return java.net.URLEncoder.encode(s, "UTF-8");
        } catch (Exception e) {
            return s;
        }
    }

    private static String urlDecode(String s) {
        try {
            return java.net.URLDecoder.decode(s, "UTF-8");
        } catch (Exception e) {
            return s;
        }
    }

    private static String[] splitPathAndQuery(String path) {
        int q = path.indexOf('?');
        if (q < 0) return new String[] { path, "" };
        return new String[] { path.substring(0, q), path.substring(q + 1) };
    }

    private static String queryParam(String query, String name) {
        if (query == null || query.isEmpty()) return null;
        for (String pair : query.split("&")) {
            int eq = pair.indexOf('=');
            if (eq < 0) continue;
            if (name.equals(pair.substring(0, eq))) {
                return urlDecode(pair.substring(eq + 1));
            }
        }
        return null;
    }
    
    private static void log(String message) {
        CameraDaemon.log("AUTH: " + message);
    }
}
