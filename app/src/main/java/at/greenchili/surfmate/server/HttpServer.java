package at.greenchili.surfmate.server;

import android.content.res.AssetManager;
import android.util.Base64;

import at.greenchili.surfmate.auth.AuthManager;
import at.greenchili.surfmate.daemon.CameraDaemon;
import at.greenchili.surfmate.genai.GenAiConfig;
import at.greenchili.surfmate.monitor.AccMonitor;
import at.greenchili.surfmate.monitor.BatteryMonitor;
import at.greenchili.surfmate.surveillance.GpuPipelineConfig;
import at.greenchili.surfmate.surveillance.HardwareEventRecorderGpu;

import org.json.JSONObject;

import java.io.BufferedOutputStream;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import at.greenchili.surfmate.storage.DateiQr;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * HTTP Server - serves web UI and WebSocket H.264 streaming.
 * Listens on 0.0.0.0:8180 for tunnel access.
 * 
 * Single-port WebSocket: /ws endpoint upgrades to WebSocket for H.264 streaming
 * This allows Cloudflare tunnel to work (only one port needed).
 * 
 * API handlers are modularized into separate classes:
 * - RecordingsApiHandler: /api/recordings, /video/*
 * - SurveillanceApiHandler: /api/surveillance/*
 * - StreamingApiHandler: /api/stream/*
 * - GpsApiHandler: /api/gps/*
 * - QualitySettingsApiHandler: /api/settings/quality
 */
public class HttpServer {

    static { UebernahmeApiHandler.anmelden(); }   // Kern 5: Erkennung für den Einrichtungsschritt extra_overdrive

    private static final String WEB_ROOT = at.greenchili.surfmate.util.DaemonStorage.rebase("/data/user_de/0/com.android.shell/surfmate/web");

    static {
        // 0.1.43.17: der Login springt nur auf Seiten zurück, die es gibt (statische Dateien unter /local/, /shared/)
        AuthMiddleware.setStatischDa(rel -> new File(WEB_ROOT, rel).isFile());
    }
    /** 0.1.43.7: ausgeliefertes Web-Verzeichnis, für {@link WebStand}. */
    static String webRoot() { return WEB_ROOT; }
    private final int port;
    private ServerSocket serverSocket;
    private volatile boolean running = true;

    // Thread Pool to prevent server clogging (max 32 concurrent connections)
    private final ExecutorService threadPool = Executors.newFixedThreadPool(32);

    public HttpServer(int port) {
        this.port = port;
    }

    /**
     * Extracts web assets from APK to filesystem.
     * Call this during initialization with a valid AssetManager.
     */
    public static void extractWebAssets(AssetManager assetManager) {
        if (assetManager == null) {
            CameraDaemon.log("AssetManager is null, skipping web asset extraction");
            return;
        }
        
        try {
            File webRoot = new File(WEB_ROOT);
            
            // Always delete and recreate to ensure fresh files on app update
            if (webRoot.exists()) {
                deleteRecursive(webRoot);
                CameraDaemon.log("Deleted existing web assets for fresh extraction");
            }
            webRoot.mkdirs();
            
            // Extract web/local and web/shared directories
            extractAssetDir(assetManager, "web/local", new File(WEB_ROOT, "local"));
            extractAssetDir(assetManager, "web/shared", new File(WEB_ROOT, "shared"));
            // Extract i18n catalogs (one JSON per supported locale).
            // The web/i18n directory is created by the NLLB translation pipeline
            // — at minimum web/i18n/en.json must exist for the runtime to load.
            extractAssetDir(assetManager, "web/i18n", new File(WEB_ROOT, "i18n"));
            // Extract server-side i18n catalogs (Messages.java lookup source).
            // Kept distinct from web/i18n so the HTTP /i18n/ route doesn't accidentally
            // expose internal error keys, and the two catalogs can diverge if needed.
            extractAssetDir(assetManager, "server-i18n", new File(WEB_ROOT, "server-i18n"));
            // Kataloge, die vor dem Entpacken aus der alten Kopie geladen wurden, verwerfen.
            Messages.invalidate();

            // Extract overlay icons for telemetry overlay
            extractAssetDir(assetManager, "overlay", new File(at.greenchili.surfmate.util.DaemonStorage.rebase("/data/user_de/0/com.android.shell/surfmate/overlay")));
            
            // Extract BYD cloud crypto tables — re-extract whenever the cache
            // is missing or fails magic/size validation, so a stale or
            // truncated /data/user_de/0/com.android.shell/surfmate file from a prior build can't poison
            // every reader with "Bad magic: expected BGTB".
            try {
                File bydTablesFile = new File(at.greenchili.surfmate.byd.cloud.crypto.BangcleTablesFile.CACHE_PATH);
                if (!at.greenchili.surfmate.byd.cloud.crypto.BangcleTablesFile.isValid(bydTablesFile)) {
                    if (at.greenchili.surfmate.byd.cloud.crypto.BangcleTablesFile.extractFromAssets(assetManager, bydTablesFile)) {
                        CameraDaemon.log("Extracted BYD Bangcle tables to " + bydTablesFile.getAbsolutePath() + " (" + bydTablesFile.length() + " bytes)");
                    } else {
                        CameraDaemon.log("WARN: failed to extract BYD Bangcle tables; cache=" + at.greenchili.surfmate.byd.cloud.crypto.BangcleTablesFile.describeCache());
                    }
                }
            } catch (Exception e) {
                CameraDaemon.log("Could not extract BYD Bangcle tables: " + e.getMessage());
            }

            // Same for the China (CN) WBSK tables — only relevant when a CN
            // account is configured, but pre-extracting is harmless and primes
            // the cache so the first CN login doesn't pay the extract cost.
            try {
                File wbskTablesFile = new File(at.greenchili.surfmate.byd.cloud.crypto.WbskTablesFile.CACHE_PATH);
                if (!at.greenchili.surfmate.byd.cloud.crypto.WbskTablesFile.isValid(wbskTablesFile)) {
                    if (at.greenchili.surfmate.byd.cloud.crypto.WbskTablesFile.extractFromAssets(assetManager, wbskTablesFile)) {
                        CameraDaemon.log("Extracted BYD WBSK tables to " + wbskTablesFile.getAbsolutePath() + " (" + wbskTablesFile.length() + " bytes)");
                    } else {
                        CameraDaemon.log("WARN: failed to extract BYD WBSK tables; cache=" + at.greenchili.surfmate.byd.cloud.crypto.WbskTablesFile.describeCache());
                    }
                }
            } catch (Exception e) {
                CameraDaemon.log("Could not extract BYD WBSK tables: " + e.getMessage());
            }
            
            CameraDaemon.log("Web assets extracted to " + WEB_ROOT);
        } catch (Exception e) {
            CameraDaemon.log("Failed to extract web assets: " + e.getMessage());
        }
    }
    
    private static void deleteRecursive(File file) {
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) {
                for (File child : children) {
                    deleteRecursive(child);
                }
            }
        }
        file.delete();
    }
    
    private static void extractAssetDir(AssetManager assetManager, String assetPath, File destDir) throws Exception {
        if (!destDir.exists()) {
            destDir.mkdirs();
        }
        
        String[] files = assetManager.list(assetPath);
        if (files == null || files.length == 0) {
            CameraDaemon.log("No files found in assets/" + assetPath);
            return;
        }
        
        for (String fileName : files) {
            String assetFilePath = assetPath + "/" + fileName;
            File destFile = new File(destDir, fileName);
            
            String[] subFiles = assetManager.list(assetFilePath);
            if (subFiles != null && subFiles.length > 0) {
                extractAssetDir(assetManager, assetFilePath, destFile);
            } else {
                try (InputStream in = assetManager.open(assetFilePath);
                     FileOutputStream out = new FileOutputStream(destFile)) {
                    byte[] buffer = new byte[4096];
                    int read;
                    while ((read = in.read(buffer)) != -1) {
                        out.write(buffer, 0, read);
                    }
                }
                CameraDaemon.log("Extracted: " + assetFilePath + " -> " + destFile.getAbsolutePath());
            }
        }
    }

    public void start() {
        CameraDaemon.log("HTTP server starting on port " + port);
        
        // Initialize auth system
        AuthManager.initialize();
        CameraDaemon.log("Auth system initialized");
        // 03.11.2026: Ladesäulen-Erkennung nach Ladeende nur im Daemon (in Tests bleibt sie aus).
        at.greenchili.surfmate.charging.LadesaeuleDienst.aktivieren();
        
        while (running && CameraDaemon.isRunning()) {
            try {
                if (serverSocket != null && !serverSocket.isClosed()) {
                    try { serverSocket.close(); } catch (Exception e) {}
                }
                
                serverSocket = new ServerSocket(port, 10, InetAddress.getByName("0.0.0.0"));
                serverSocket.setReuseAddress(true);
                CameraDaemon.log("HTTP server listening on 0.0.0.0:" + port);

                while (running && CameraDaemon.isRunning() && !serverSocket.isClosed()) {
                    try {
                        Socket client = serverSocket.accept();
                        // (Removed per-accept "HTTP client:" log — it fired for
                        // EVERY request including the blind-spot overlay's 250ms
                        // /api/stream/turn poll, flooding the daemon log. The
                        // per-request line below already records real requests and
                        // now skips the high-frequency polling endpoints.)
                        threadPool.execute(() -> handleClient(client));
                    } catch (java.net.SocketException e) {
                        if (running) {
                            CameraDaemon.log("WARN: HTTP socket error: " + e.getMessage());
                        }
                        break;
                    }
                }
                
                if (running) {
                    CameraDaemon.log("HTTP server restarting...");
                    Thread.sleep(2000);
                }
                
            } catch (java.net.BindException e) {
                CameraDaemon.log("ERROR: HTTP port " + port + " in use, retrying...");
                try { Thread.sleep(5000); } catch (InterruptedException ie) {}
            } catch (Exception e) {
                CameraDaemon.log("ERROR: HTTP server error: " + e.getMessage());
                if (running) {
                    try { Thread.sleep(3000); } catch (InterruptedException ie) {}
                }
            }
        }
        
        CameraDaemon.log("HTTP server stopped");
    }

    public void stop() {
        running = false;
        RemoteCommunicationWebSocket.stopActive("Communication server stopped");
        CabinAudioWebSocket.stopActive("Communication server stopped");
        GenAiVoiceWebSocket.stopActive("GenAI server stopped");
        try {
            if (serverSocket != null) serverSocket.close();
        } catch (Exception e) {}
        threadPool.shutdownNow();
    }

    static String redactQueryToken(String requestLine) {
        if (requestLine == null || requestLine.indexOf("token=") < 0) {
            return requestLine;
        }
        return requestLine.replaceAll(
                "([?&]token=)[^& ]*", "$1<redacted>");
    }

    static int maxBodyBytesForRequestLine(String requestLine) {
        final int defaultMax = 16 * 1024 * 1024;
        if (requestLine == null) return defaultMax;

        final boolean isAudioUpload = requestLine.startsWith("POST /api/audio/library")
                && !requestLine.startsWith("POST /api/audio/library/");
        if (isAudioUpload) return 72 * 1024 * 1024;

        // 0.1.43.31 Tacho-Design vom Handy: höchstens 64 KB (TACHO_DESIGN_HANDY), der Handler prüft noch einmal.
        if (requestLine.startsWith("POST " + at.greenchili.surfmate.tacho.TachoHandyDesign.PFAD + " ")
                || requestLine.startsWith("POST " + at.greenchili.surfmate.tacho.TachoHandyDesign.PFAD + "?")) {
            return at.greenchili.surfmate.tacho.TachoHandyDesign.MAX_BYTES;
        }
        // A WireGuard config is at most 16 KB; leave room for the JSON wrapper.
        if (requestLine.startsWith("POST /api/wireguard/")) return 64 * 1024;

        final boolean isBackupImport =
                requestLine.startsWith("POST /api/backup/import ")
                || requestLine.startsWith("POST /api/backup/import?")
                || requestLine.startsWith("POST /api/backup/import/preview ");
        return isBackupImport ? (32 * 1024 * 1024) : defaultMax;
    }

    /**
     * Parse the source address from a PROXY protocol v1 line.
     *
     * Tailscale Serve's TCP forwarder prepends this line before the HTTP
     * request. The caller must additionally verify that the socket peer is
     * loopback before trusting it; a LAN client is not allowed to self-assert
     * proxy metadata.
     */
    static String proxyProtocolV1Source(String line) {
        // The v1 wire format is capped at 107 characters, excluding CRLF.
        if (line == null || line.length() > 107 || !line.startsWith("PROXY ")) {
            return null;
        }

        String[] parts = line.split(" ", -1);
        if (parts.length != 6) return null;

        boolean ipv4;
        if ("TCP4".equals(parts[1])) {
            ipv4 = true;
        } else if ("TCP6".equals(parts[1])) {
            ipv4 = false;
        } else {
            // Deliberately reject UNKNOWN: it cannot establish a trustworthy
            // remote identity and must never regain the loopback auth bypass.
            return null;
        }

        if (!isValidProxyAddress(parts[2], ipv4)
                || !isValidProxyAddress(parts[3], ipv4)
                || !isValidProxyPort(parts[4])
                || !isValidProxyPort(parts[5])) {
            return null;
        }
        return parts[2];
    }

    private static boolean isValidProxyAddress(String value, boolean ipv4) {
        if (value == null || value.isEmpty()) return false;
        if (ipv4) {
            if (!value.matches("[0-9.]+")) return false;
        } else if (!value.matches("[0-9A-Fa-f:.]+")) {
            return false;
        }
        try {
            byte[] raw = InetAddress.getByName(value).getAddress();
            return raw.length == (ipv4 ? 4 : 16);
        } catch (Exception ignored) {
            return false;
        }
    }

    private static boolean isValidProxyPort(String value) {
        try {
            int port = Integer.parseInt(value);
            return port > 0 && port <= 65535;
        } catch (Exception ignored) {
            return false;
        }
    }

    /**
     * Prefer the transport-authenticated PROXY source over an HTTP header that
     * the remote client can supply itself. Non-PROXY reverse proxies retain the
     * existing X-Forwarded-For behavior.
     */
    static String forwardedForValue(boolean hasProxyProtocol,
                                    String proxySourceAddress,
                                    String forwardedHeader) {
        return hasProxyProtocol ? proxySourceAddress : forwardedHeader;
    }

    private void handleClient(Socket client) {
        OutputStream out = null;
        BefehlsLog.Mitschnitt mitschnitt = null;
        // 0.1.43.23 (Upstream #1493): nur eine geroutete HTTP-Anfrage bekommt im Fehlerfall eine JSON-Antwort;
        // leere oder per WebSocket übernommene Verbindungen nicht.
        boolean routed = false;
        try {
            client.setSoTimeout(15000);
            // 0.1.43.23 (Upstream #688): Anfragezeile und Kopfzeilen als begrenzte Bytes lesen. Ein
            // BufferedReader liest in den Body vor und sein readLine() hat keine Längengrenze, beides vor
            // jeder Anmeldung. Derselbe gepufferte Strom liefert danach den Body, es geht nichts verloren.
            java.io.BufferedInputStream input = new java.io.BufferedInputStream(client.getInputStream(), 8192);
            HttpRequestHead head = new HttpRequestHead(input);
            // 0.1.34 Befehls-Log: Status und Anfang der Antwort mitschneiden (für „ok / abgelehnt + Grund“)
            out = mitschnitt = new BefehlsLog.Mitschnitt(new BufferedOutputStream(client.getOutputStream()));

            String requestLine = head.readRequestLine();
            if (requestLine == null) {
                client.close();
                return;
            }

            // Tailscale runs in userspace-networking mode, so a raw tailnet
            // connection otherwise arrives from 127.0.0.1 and is
            // indistinguishable from an in-device caller. The dashboard is
            // therefore published through `tailscale serve --tcp` with PROXY
            // protocol v1. Consume its trusted preamble before parsing HTTP
            // and mark the request as tunnel-originated so AuthMiddleware
            // disables only the loopback fallback; direct localhost callers
            // continue to work without a JWT.
            boolean hasProxyProtocol = false;
            String proxySourceAddress = null;
            if (requestLine.startsWith("PROXY")) {
                proxySourceAddress = proxyProtocolV1Source(requestLine);
                if (!client.getInetAddress().isLoopbackAddress()
                        || proxySourceAddress == null) {
                    HttpResponse.sendError(out, 400, "Invalid proxy protocol");
                    client.close();
                    return;
                }
                hasProxyProtocol = true;
                requestLine = head.readRequestLine();
                if (requestLine == null) {
                    client.close();
                    return;
                }
            }
            
            // Skip logging high-frequency polling endpoints to keep the daemon log
            // readable: the blind-spot overlay polls /api/stream/turn every 250ms
            // (safety turn-indicator read) and /api/bs/status during warm, and the
            // UI polls /status — at ~4-8 req/s these drown out everything else.
            // All other requests still log.
            if (!(requestLine.contains("/api/stream/turn")
                    || requestLine.contains("/api/bs/status")
                    || requestLine.startsWith("GET /status"))) {
                CameraDaemon.log("HTTP: " + redactQueryToken(requestLine));
            }

            // Parse headers
            String line;
            // 0.1.43.23 (Upstream #688): doppelte/widersprüchliche Content-Length bzw. Transfer-Encoding → 400
            HttpRequestHead.Framing framing = new HttpRequestHead.Framing();
            String websocketKey = null;
            String upgradeHeader = null;
            String websocketProtocolHeader = null;
            String rangeHeader = null;
            // Conditional GET — if the client (Chrome WebView's HTTP cache)
            // sends If-None-Match matching our ETag, we return 304 instead of
            // re-streaming the whole file. Used for cached event recordings.
            String ifNoneMatchHeader = null;
            String cookieHeader = null;
            String authHeader = null;
            // Reverse-proxy fingerprints — used by AuthMiddleware to disable
            // the loopback safety net when a tunnel relayed the request.
            // Tailscale Serve, zrok and ngrok inject X-Forwarded-*;
            // Cloudflared injects Cf-*.
            boolean hasTunnelHeaders = hasProxyProtocol;
            // 0.1.34 Befehls-Log: Anfrage kam über die Panoptes-Brücke (BrueckeWeiterleitung setzt das; nur fürs Log)
            boolean ueberBruecke = false;
            String forwardedFor = proxySourceAddress;
            String hostHeader = null;
            String originHeader = null;
            // Zrok's HTTP backend rewrites Host: to the backend URL (localhost:8180)
            // before forwarding, and stashes the original public hostname in
            // X-Forwarded-Host. Captured here so isPwaOrigin can match it.
            String forwardedHostHeader = null;
            String userAgentHeader = null;
            String acceptEncodingHeader = null;

            while (!(line = head.readHeaderLine()).isEmpty()) {
                framing.accept(line);
                String lower = line.toLowerCase(java.util.Locale.ROOT);
                if (lower.startsWith("sec-websocket-key:")) {
                    websocketKey = line.substring(18).trim();
                } else if (lower.startsWith("upgrade:")) {
                    upgradeHeader = line.substring(8).trim();
                } else if (lower.startsWith("sec-websocket-protocol:")) {
                    websocketProtocolHeader = line.substring(23).trim();
                } else if (lower.startsWith("range:")) {
                    rangeHeader = line.substring(6).trim();
                } else if (lower.startsWith("if-none-match:")) {
                    ifNoneMatchHeader = line.substring(14).trim();
                } else if (lower.startsWith("cookie:")) {
                    cookieHeader = line.substring(7).trim();
                } else if (lower.startsWith("authorization:")) {
                    authHeader = line.substring(14).trim();
                } else if (lower.startsWith("user-agent:")) {
                    // 0.1.43.36: nur für die grobe Herkunft einer Vollzugriff-Anfrage (GeraeteArt), nie gespeichert
                    userAgentHeader = line.substring(11).trim();
                } else if (lower.startsWith("accept-encoding:")) {
                    acceptEncodingHeader = line.substring(16).trim();
                } else if (lower.startsWith("accept-language:")) {
                    // First-touch locale hint. Only used if the user has never
                    // explicitly chosen via the picker (LocaleManager file empty).
                    String al = line.substring(16).trim();
                    if (!al.isEmpty()) {
                        try { LocaleManager.fromAcceptLanguage(al); } catch (Exception ignored) {}
                        // Note: we don't auto-persist Accept-Language; the picker
                        // is the only thing that writes the state file. JS-side
                        // navigator.language detection feeds the picker.
                    }
                } else if (lower.startsWith("host:")) {
                    hostHeader = line.substring(5).trim();
                } else if (lower.startsWith("origin:")) {
                    originHeader = line.substring(7).trim();
                } else if (lower.startsWith("x-forwarded-for:")) {
                    hasTunnelHeaders = true;
                    forwardedFor = forwardedForValue(
                            hasProxyProtocol,
                            proxySourceAddress,
                            line.substring(16).trim());
                } else if (lower.startsWith("x-forwarded-host:")) {
                    hasTunnelHeaders = true;
                    // Header value can be a comma list ("a.example, b.example")
                    // when chained through multiple proxies. The leftmost entry
                    // is the original client-facing host.
                    String v = line.substring(17).trim();
                    int comma = v.indexOf(',');
                    forwardedHostHeader = (comma > 0 ? v.substring(0, comma) : v).trim();
                } else if (lower.startsWith("forwarded:")) {
                    hasTunnelHeaders = true;
                    ueberBruecke = lower.contains("for=panoptes-bruecke");
                } else if (lower.startsWith("x-forwarded-proto:")
                        || lower.startsWith("x-real-ip:")
                        || lower.startsWith("cf-connecting-ip:")
                        || lower.startsWith("cf-ray:")
                        || lower.startsWith("cf-visitor:")
                        || lower.startsWith("tailscale-user-login:")
                        || lower.startsWith("tailscale-user-name:")
                        || lower.startsWith("tailscale-user-profile-pic:")
                        || lower.startsWith("tailscale-headers-info:")) {
                    hasTunnelHeaders = true;
                }
            }
            
            // 0.1.43.47: je Anfrage neu gesetzt (ein Arbeiter-Thread bedient nacheinander viele Anfragen)
            gzipFuerAnfrage.set(GzipAntwort.erlaubt(acceptEncodingHeader,
                    hasTunnelHeaders || !client.getInetAddress().isLoopbackAddress(), ueberBruecke));

            // Read POST body if present
            // SOTA: Loop read for large payloads (e.g., base64 image uploads)
            // BufferedReader.read() may return fewer chars than requested in a single call
            // Default hard cap 16 MB — the largest legitimate generic payload is a
            // base64-encoded 8 MB asset (~10.7 MB). Above this we 413 instead of
            // letting an attacker allocate arbitrary heap on the daemon process.
            //
            // EXCEPTIONS:
            // - Backup imports allow 32 MB for trip-history bundles.
            // - The audio-library upload accepts short video clips (48 MB max,
            // see AudioApiHandler.MAX_AUDIO_BYTES) as a base64 JSON body (~64 MB) — raise
            // the cap to 72 MB for JUST that one endpoint so a legitimate clip isn't
            // pre-rejected here, while every other endpoint keeps the tight 16 MB cap.
            // The body is still buffered then decoded (peak ~200 MB transient for a
            // 48 MB clip), which is safe on this head unit; a materially larger limit
            // would require a stream-to-disk upload rewrite rather than this bump.
            final int contentLength = framing.contentLength();
            final int maxBodyBytes = maxBodyBytesForRequestLine(requestLine);
            String body = null;
            if (contentLength > maxBodyBytes) {
                HttpResponse.sendError(out, 413, "Payload too large");
                client.close();
                return;
            }
            if (framing.isChunked()) {
                // Tunnels (z. B. cloudflared) schicken Bodys auch chunked; begrenzt auf maxBodyBytes.
                body = HttpRequestHead.readChunkedUtf8Body(input, maxBodyBytes);
            } else if (contentLength > 0) {
                // Content-Length is in BYTES per RFC 7230. 0.1.43.23 (#688): der Leser liefert genau
                // contentLength Bytes als UTF-8 und meldet dann EOF; Mehrbyte-Zeichen über Blockgrenzen
                // decodiert er selbst, ohne Bytes einer Folgenachricht zu lesen.
                int CHUNK = Math.min(contentLength, 4096);
                char[] bodyChars = new char[CHUNK];
                // 0.1.43.22 (Upstream OverDrive #412, MIT): nur den begrenzten Lese-Block reservieren.
                // Content-Length ist unbestätigt (vor Login); der Puffer wächst mit den echten Zeichen.
                StringBuilder sb = new StringBuilder(CHUNK);
                HttpRequestHead.BodyReader reader = HttpRequestHead.utf8BodyReader(input, contentLength);
                while (true) {
                    int read = reader.read(bodyChars, 0, CHUNK);
                    if (read == -1) break;  // EOF = Content-Length erreicht oder Verbindung zu
                    sb.append(bodyChars, 0, read);
                }
                // Weniger Bytes als angekündigt → 400 statt eines stillschweigend abgeschnittenen Bodys
                reader.requireComplete();
                body = sb.toString();
            }
            routed = true;

            String[] parts = requestLine.split(" ");
            if (parts.length < 2) {
                HttpResponse.sendError(out, 400, "Bad Request");
                client.close();
                return;
            }

            String method = parts[0];
            String path = parts[1];
            
            // Extend timeout for slow BYD cloud API calls (login + verify can take 10-15s)
            if (path.startsWith("/api/bydcloud") || path.startsWith("/api/vehicle/lock") ||
                path.startsWith("/api/vehicle/flash")) {
                client.setSoTimeout(60000);
            }
            
            // WebSocket upgrades (check auth first). /ws is the H.264 stream;
            // /ws/communicate is the inbound PCM push-to-talk stream. Query
            // tokens are supported because browser WebSocket clients cannot set
            // arbitrary Authorization headers.
            String wsPathOnly = path.contains("?") ? path.substring(0, path.indexOf("?")) : path;
            if ((wsPathOnly.equals("/ws")
                    || wsPathOnly.equals("/ws/communicate")
                    || wsPathOnly.equals("/ws/cabin-audio")
                    || wsPathOnly.equals(GenAiVoiceWebSocket.PATH)
                    || wsPathOnly.equals(GenAiChatWebSocket.PATH)
                    || wsPathOnly.equals(RemoteDevViewWebSocketStream.PATH))
                    && websocketKey != null
                    && "websocket".equalsIgnoreCase(upgradeHeader)) {
                routed = false;   // die Verbindung gehört ab hier dem WebSocket, keine JSON-Fehlerantwort
                if (GenAiRequestSecurity.isGenAiPath(wsPathOnly)
                        && !GenAiRequestSecurity.isAllowedOrigin(
                                originHeader, hostHeader, forwardedHostHeader)) {
                    HttpResponse.sendError(out, 403, "Forbidden origin");
                    client.close();
                    return;
                }
                // Promote ?token= query param into a synthetic Authorization header
                // so AuthMiddleware's existing Bearer-token path handles it.
                String wsAuthHeader = authHeader;
                if (wsAuthHeader == null && path.contains("?")) {
                    String query = path.substring(path.indexOf("?") + 1);
                    for (String param : query.split("&")) {
                        int eq = param.indexOf('=');
                        if (eq > 0 && "token".equals(param.substring(0, eq))) {
                            wsAuthHeader = "Bearer " + java.net.URLDecoder.decode(
                                param.substring(eq + 1), "UTF-8");
                            break;
                        }
                    }
                }
                boolean wsAuthenticated = wsPathOnly.equals(RemoteDevViewWebSocketStream.PATH)
                        || GenAiRequestSecurity.isGenAiPath(wsPathOnly)
                    ? AuthMiddleware.checkJwtOnly(
                        wsPathOnly, cookieHeader, wsAuthHeader, out)
                    : AuthMiddleware.checkAuth(wsPathOnly, cookieHeader, wsAuthHeader, out,
                        client.getRemoteSocketAddress(), hasTunnelHeaders);
                if (!wsAuthenticated) {
                    client.close();
                    return;
                }
                // Regel A/B: gekoppelte Geräte bekommen keine WebSockets (Kamera, Mikrofon, Fernsteuerung).
                if (AuthMiddleware.isExternRequest()) {
                    HttpResponse.sendError(out, 403, "Nicht für gekoppelte Geräte");
                    client.close();
                    return;
                }
                if (WerkstattGuard.sperrt("GET", wsPathOnly, client.getRemoteSocketAddress(), client.getLocalAddress(),
                        hasTunnelHeaders, false, out)) {
                    client.close();
                    return;
                }
                if (wsPathOnly.equals(RemoteDevViewWebSocketStream.PATH)) {
                    String devViewSession = RemoteDevViewWebSocketStream
                        .sessionFromProtocols(websocketProtocolHeader);
                    if (devViewSession == null
                            || !RemoteDevViewApiHandler.validateStreamSession(devViewSession)) {
                        HttpResponse.sendError(out, 403,
                            "Developer-view session is invalid or expired");
                        client.close();
                        return;
                    }
                    RemoteDevViewWebSocketStream.handle(client, websocketKey, devViewSession);
                } else if (wsPathOnly.equals("/ws/communicate")) {
                    RemoteCommunicationWebSocket.handle(client, websocketKey);
                } else if (wsPathOnly.equals("/ws/cabin-audio")) {
                    CabinAudioWebSocket.handle(client, websocketKey);
                } else if (wsPathOnly.equals(GenAiVoiceWebSocket.PATH)) {
                    GenAiVoiceWebSocket.handle(
                            client, websocketKey,
                            GenAiApiHandler.queryParam(path, "lang"));
                } else if (wsPathOnly.equals(GenAiChatWebSocket.PATH)) {
                    GenAiChatWebSocket.handle(client, websocketKey);
                } else {
                    handleWebSocketUpgrade(
                            client,
                            websocketKey,
                            "broadway".equalsIgnoreCase(
                                    GenAiApiHandler.queryParam(path, "decoder")));
                }
                return;
            }

            // Route auth endpoints (all public). The /auth/token endpoint is
            // rate-limited by client identity (real IP via X-Forwarded-For if
            // present, else socket) to slow brute-force attempts via tunnels.
            // 0.1.38.5 Demo-Profil: Koppeln der Handy-App nur simuliert (nichts gespeichert, keine echte Kopplung)
            if (DemoProfil.beantworteKopplung(method, path.contains("?") ? path.substring(0, path.indexOf('?')) : path, out)) {
                client.close();
                return;
            }
            // 0.1.43.4 Datei per QR: ohne Login, nur mit Einmal-Kennung und nur aus dem lokalen Netz. Lokal heißt: echte
            // Socket-Adresse privat/Link-Local, kein Loopback (Tailscale kommt über 127.0.0.1), keine Tunnel-Merkmale.
            if (path.startsWith(DateiQrApiHandler.OEFFENTLICH)) {
                boolean lan = !hasTunnelHeaders && DateiQr.lokalesNetz(client.getInetAddress());
                DateiQrApiHandler.handleHandy(method, path, body, out, lan);
                client.close();
                return;
            }
            if (path.startsWith("/auth/")) {
                String identity;
                if (forwardedFor != null && !forwardedFor.isEmpty()) {
                    int comma = forwardedFor.indexOf(',');
                    identity = (comma > 0 ? forwardedFor.substring(0, comma) : forwardedFor).trim();
                } else {
                    // Address only: the socket address includes the ephemeral
                    // source port, which gave every connection its own bucket.
                    identity = client.getInetAddress().getHostAddress();
                }
                AuthApiHandler.setzeUserAgent(userAgentHeader);
                try {
                    AuthApiHandler.handle(method, path, body, out, identity, authHeader);
                } finally {
                    AuthApiHandler.setzeUserAgent(null);
                }
                client.close();
                return;
            }
            
            // Serve login page (public) - strip query string for matching
            String pathOnly = path.contains("?") ? path.substring(0, path.indexOf("?")) : path;
            // 0.1.19 „Mit Home Assistant anmelden“: HA leitet von fremder Seite zurück, das Login-Cookie (SameSite=Strict)
            // fehlt dabei. Datenlose Seite ohne Login, die nur auf die angemeldete wallbox.html weiterleitet.
            if (pathOnly.equals(at.greenchili.surfmate.wallbox.HaAnmeldung.RUECKRUF) && method.equals("GET")) {
                HttpResponse.sendHtml(out, at.greenchili.surfmate.wallbox.HaAnmeldung.weiterleitungsSeite());
                client.close();
                return;
            }
            if (pathOnly.equals("/login") || pathOnly.equals("/login.html")) {
                if (!serveStaticFile(out, "local/login.html")) {
                    HttpResponse.sendError(out, 404, "login.html not found");
                }
                client.close();
                return;
            }
            
            boolean genAiRequest = GenAiRequestSecurity.isGenAiPath(pathOnly);
            if (genAiRequest && !GenAiRequestSecurity.isAllowedOrigin(
                    originHeader, hostHeader, forwardedHostHeader)) {
                HttpResponse.sendError(out, 403, "Forbidden origin");
                client.close();
                return;
            }

            // Handle CORS preflight (OPTIONS) requests for cross-origin webapp access.
            // Browsers send OPTIONS before POST/PUT/DELETE with Content-Type: application/json.
            // The in-app WebView is same-origin so it skips this, but the external webapp needs it.
            // Must be handled BEFORE auth check — preflight requests don't carry cookies/tokens.
            if (method.equals("OPTIONS")) {
                if (genAiRequest) {
                    HttpResponse.sendCorsPreflightResponse(out, originHeader);
                } else {
                    HttpResponse.sendCorsPreflightResponse(out);
                }
                client.close();
                return;
            }
            
            // 0.1.38.5 Demo-Profil: die simulierte Handy-Kopplung bekommt nur Muster oder 403, nie einen echten Handler
            if (DemoProfil.beantworteGeraet(method, path, pathOnly, authHeader, rangeHeader, out)) {
                client.close();
                return;
            }

            // Check authentication for all other paths
            boolean remoteDevRequest = pathOnly.equals("/remote-dev-view")
                    || pathOnly.equals("/remote-dev-view.html")
                    || pathOnly.startsWith("/api/dev-view/");
            // The config holds a private key, so loopback callers get no free pass here.
            boolean wireGuardRequest = pathOnly.equals("/wireguard")
                    || pathOnly.equals("/wireguard.html")
                    || pathOnly.equals("/api/wireguard")
                    || pathOnly.startsWith("/api/wireguard/");
            boolean authenticated = remoteDevRequest || genAiRequest || wireGuardRequest
                ? AuthMiddleware.checkJwtOnly(path, cookieHeader, authHeader, out)
                : AuthMiddleware.checkAuth(path, cookieHeader, authHeader, out,
                    client.getRemoteSocketAddress(), hasTunnelHeaders);
            if (!authenticated) {
                client.close();
                return;
            }
            // 0.1.34 Befehls-Log: wer (Kopplung + Name + Art), welcher Weg, welche Aktion – Zeile im finally
            BefehlsLog.beginne(method, path, body, AuthMiddleware.isExternRequest() ? AuthMiddleware.requestKopplungsId()
                    : AuthMiddleware.isFernVollRequest() ? AuthMiddleware.requestFernVollKopplungsId()
                    : AuthMiddleware.requestWebKopplungsId(), AuthMiddleware.isHandyWebRequest(),
                    AuthMiddleware.isFernVollRequest(), AuthMiddleware.isDirektAmAuto(), ueberBruecke, out,
                    System.currentTimeMillis());
            // Fernansicht (05.12.): über welchen Weg kam die Anfrage? Nur Brücke und Tailscale sind verschlüsselt.
            FernansichtApiHandler.setzeWeg(pathOnly.startsWith("/api/fernansicht")
                    ? at.greenchili.surfmate.remote.FernansichtRegel.weg(ueberBruecke,
                            hasProxyProtocol ? proxySourceAddress : null, hasTunnelHeaders,
                            AuthMiddleware.isLoopbackAmAuto(), AuthMiddleware.isTailscaledRelay(),
                            client.getInetAddress() == null ? null : client.getInetAddress().getHostAddress())
                    : null);
            // Regel A/B: gekoppelte Geräte (scope "kopplung") dürfen nur, was ExternGuard ausdrücklich
            // erlaubt (Erlaubnisliste: lesen + Einstellungen); alles andere 403.
            if (AuthMiddleware.isExternRequest() && ExternGuard.blocks(method, pathOnly,
                    at.greenchili.surfmate.auth.Kopplungen.get().art(AuthMiddleware.requestKopplungsId()))) {
                BefehlsLog.grund("nicht_fuer_kopplung");
                // 0.1.43.41: Planer-Einwilligung von außen mit Grund und Satz, damit das Handy es anzeigt
                if (at.greenchili.surfmate.planer.AutowerteWahl.nurAmAutoPfad(pathOnly)) HttpResponse.sendJson(out, 403,
                        at.greenchili.surfmate.planer.AutowerteWahl.nurAmAutoAntwort().toString());
                else HttpResponse.sendError(out, 403, "Nicht für gekoppelte Geräte");
                client.close();
                return;
            }
            // 0.1.30 Kern Sicherheit: Kamerabilder/Clips nur mit Recht „kamera“, Standbild mit „standbild“ (oder
            // „kamera“). Nie automatisch gesetzt; der Client zeigt den Satz aus „text“.
            if (AuthMiddleware.isExternRequest()) {
                String noetig = ExternGuard.noetigesRecht(pathOnly);
                final String kid = AuthMiddleware.requestKopplungsId();
                if (!ExternGuard.rechtReicht(noetig,
                        r -> WebSitzungRechte.hat(at.greenchili.surfmate.auth.Kopplungen.get(), kid, r))) {
                    BefehlsLog.grund("recht_fehlt");
                    HttpResponse.sendJson(out, 403, ExternGuard.rechtFehltAntwort(noetig).toString());
                    client.close();
                    return;
                }
            }
            // 0.1.43.55 Werkstattmodus: private Angaben am Autobildschirm nur mit PIN; aus der Ferne nie betroffen
            if (WerkstattGuard.sperrt(method, pathOnly, client.getRemoteSocketAddress(), client.getLocalAddress(),
                    hasTunnelHeaders, AuthMiddleware.isExternRequest(), out)) {
                BefehlsLog.grund("werkstatt");
                client.close();
                return;
            }
            // 07.12.2026 Fern-Vollzugriff: wie Zugangscode, außer Geräteschlüssel/Sicherung, Bestätigungsweg Telegram,
            // weitere Anmeldungen erlauben und Roh-Schreiben heikler Abschnitte (FernVollGuard)
            if (AuthMiddleware.isFernVollRequest() && FernVollGuard.blocks(method, pathOnly, body)) {
                BefehlsLog.grund("nicht_mit_vollzugriff");
                FernVollGuard.sendeGesperrt(out);
                client.close();
                return;
            }
            // 0.1.20 Web-Sitzung der Handy-App (Stufe B): Sicherheits-Einstellungen nur am Auto oder mit PIN
            // 0.1.26.1: Update-Pfade nur mit Recht „update“ der Kopplung dahinter (WebHandyGuard.updateErlaubt)
            if (AuthMiddleware.isHandyWebRequest() && (WebHandyGuard.blocks(method, pathOnly)
                    || WebHandyGuard.blocksEinstellungsAbschnitt(method, pathOnly, body))
                    && !WebHandyGuard.updateErlaubt(method, pathOnly, at.greenchili.surfmate.auth.Kopplungen.get()
                            .hatRecht(AuthMiddleware.requestWebKopplungsId(), at.greenchili.surfmate.auth.Kopplungen.RECHT_UPDATE))
                    && !WebHandyGuard.dateienErlaubt(pathOnly, at.greenchili.surfmate.auth.Kopplungen.get()
                            .hatRecht(AuthMiddleware.requestWebKopplungsId(), at.greenchili.surfmate.auth.Kopplungen.RECHT_DATEIEN))
                    && !WebHandyGuard.apkErlaubt(method, pathOnly, at.greenchili.surfmate.auth.Kopplungen.get()
                            .hatRecht(AuthMiddleware.requestWebKopplungsId(), at.greenchili.surfmate.auth.Kopplungen.RECHT_APPS_INSTALLIEREN))
                    && !WebHandyGuard.tachoErlaubt(pathOnly, at.greenchili.surfmate.auth.Kopplungen.get()
                            .hatRecht(AuthMiddleware.requestWebKopplungsId(), at.greenchili.surfmate.auth.Kopplungen.RECHT_TACHO))
                    && !WebHandyGuard.launcherErlaubt(method, pathOnly, at.greenchili.surfmate.auth.Kopplungen.get()
                            .hatRecht(AuthMiddleware.requestWebKopplungsId(), at.greenchili.surfmate.auth.Kopplungen.RECHT_LAUNCHER))
                    // 0.1.38.8 Paket B: Auto finden/Lichthupe/Warnblinker nur mit Recht „signal“ (Rest prüft FahrzeugAktionen)
                    && !WebHandyGuard.signalErlaubt(method, pathOnly, at.greenchili.surfmate.auth.Kopplungen.get()
                            .hatRecht(AuthMiddleware.requestWebKopplungsId(), at.greenchili.surfmate.auth.Kopplungen.RECHT_SIGNAL))
                    // 0.1.43.56 Haupt-Handy: Regeln, Gruppen, Tasten starten; Shell- und Hupe/Licht-Schalter
                    && !WebHandyGuard.hauptErlaubt(method, pathOnly, body, at.greenchili.surfmate.auth.Kopplungen.get()
                            .istHauptHandy(AuthMiddleware.requestWebKopplungsId()))
                    // 0.1.43.30 USB-Webcam: Stand und Bild lesen nur mit Recht „kamera“, Einspeisen nie
                    && !WebHandyGuard.webcamErlaubt(method, pathOnly, at.greenchili.surfmate.auth.Kopplungen.get()
                            .hatRecht(AuthMiddleware.requestWebKopplungsId(), at.greenchili.surfmate.auth.Kopplungen.RECHT_KAMERA))) {
                BefehlsLog.grund("web_gesperrt");
                WebHandyGuard.sendeGesperrt(out, pathOnly);
                client.close();
                return;
            }
            // 0.1.39 PC über die Brücke: schreibend nur die Erlaubnisliste (WebHandyGuard.PC_WEB_SCHREIBEN), nie Fahrzeug
            if (AuthMiddleware.isHandyWebRequest() && at.greenchili.surfmate.auth.Kopplungen.get().istPc(
                    AuthMiddleware.requestWebKopplungsId()) && WebHandyGuard.pcBlocks(method, pathOnly)) {
                BefehlsLog.grund("pc_nur_lesen");
                WebHandyGuard.sendeGesperrt(out, pathOnly);
                client.close();
                return;
            }
            // 0.1.38.10 Web-Sitzung = Rechte der Kopplung dahinter (WebSitzungRechte): Fahrzeug-Wege nur mit dem Recht, das
            // die Handy-App für denselben Knopf braucht; Fenster/Fahrzeug-Einstellungen/System nie; außen Sicht-/Hörbares
            // mit Rückfrage; Kofferraum nur mit Passkey. Login am Display oder im Browser bleibt voll (kein handyweb).
            if (AuthMiddleware.isHandyWebRequest()) {
                org.json.JSONObject abgelehnt = WebSitzungRechte.pruefe(method, pathOnly, body,
                        AuthMiddleware.requestWebKopplungsId(), at.greenchili.surfmate.auth.Kopplungen.get(),
                        System.currentTimeMillis());
                if (abgelehnt != null) {
                    BefehlsLog.grund(abgelehnt.optString("grund", "web_gesperrt"));
                    WebSitzungRechte.sende(out, abgelehnt);
                    client.close();
                    return;
                }
            }
            // 26.12.2026 agent/2: Ausführung eines KI-Vorschlags. Nur wenn der Körper „agent_marke“ trägt; danach gelten alle
            // Prüfungen des Endpunkts wie beim eigenen Knopf.
            if (body != null && body.contains(BesitzerKiApi.MARKE)) {
                org.json.JSONObject nein = BesitzerKiApi.pruefe(method, pathOnly, body, BesitzerKiApi.geraet(),
                        LocaleManager.get(), System.currentTimeMillis());
                if (nein != null) {
                    HttpResponse.sendJson(out, 409, nein.toString());
                    client.close();
                    return;
                }
            }
            SchreibProtokoll.melde(method, path, AuthMiddleware.isExternRequest(), client.getInetAddress() != null && client.getInetAddress().isLoopbackAddress(),
                    AuthMiddleware.isExternRequest() ? AuthMiddleware.requestKopplungsId() : AuthMiddleware.requestWebKopplungsId(),
                    BefehlsLog.aktion());
            ZugriffsLog.zaehle(AuthMiddleware.isHandyWebRequest() ? "web:" + AuthMiddleware.requestWebKopplungsId()
                    : AuthMiddleware.requestKopplungsId(), pathOnly, System.currentTimeMillis());
            // 0.1.43.45 Wachhalten nur bei Bedarf: eine Person aus der Ferne (Web-Sitzung, Fern-Vollzugriff, Tunnel)
            // hält das Gerät im Stand 10 min wach. Kopplungen (HA, Cockpit, Handy-App) und der Autobildschirm nicht.
            {
                boolean swKopplung = AuthMiddleware.isExternRequest(), swWeb = AuthMiddleware.isHandyWebRequest(),
                        swFernVoll = AuthMiddleware.isFernVollRequest();
                boolean swLoopback = client.getInetAddress() != null && client.getInetAddress().isLoopbackAddress();
                // /proc-Suche (tailscaled) nur, wenn sie das Ergebnis noch ändern kann
                boolean swRelay = swLoopback && !swKopplung && !swWeb && !swFernVoll
                        && AuthMiddleware.isTailscaledRelay();
                if (StandWachFern.zaehlt(swKopplung, swWeb, swFernVoll, swRelay, swLoopback)) {
                    at.greenchili.surfmate.power.StandWachBedarf.fernzugriff(System.currentTimeMillis());
                }
            }
            // 0.1.22 Gewohnheiten: Herkunft dieser Anfrage (Display, Handy, Cockpit, HA) für die Dauer des Handlers
            at.greenchili.surfmate.gewohnheiten.Herkunft.setze(at.greenchili.surfmate.gewohnheiten.Herkunft.ausAnfrage(
                    AuthMiddleware.isExternRequest(),
                    AuthMiddleware.isExternRequest() ? at.greenchili.surfmate.auth.Kopplungen.get().art(AuthMiddleware.requestKopplungsId()) : null,
                    AuthMiddleware.isHandyWebRequest(), pathOnly));

            // 0.1.38.2 Demo-Profil (nur Emulator/Screenshot-Build + debug.panoptes.demo=1): Musterdaten, alles
            // Schreibende und alle Fahrzeug-/Kamerawege 403. /api/demo antwortet immer (Band „Musterdaten“).
            if (DemoProfil.beantworte(method, path, pathOnly, rangeHeader, out)) {
                // Musterdaten, Stand oder Sperre
            }
            // 0.1.39 PC über die Brücke: Prüfsummen der Web-Dateien (öffentlich, für den UI-Spiegel)
            else if (WebManifest.handle(method, pathOnly, out)) {
                // Manifest
            }
            // Route to modular handlers first
            else if (routeToHandlers(method, path, body, rangeHeader, ifNoneMatchHeader, out)) {
                // Handled by a modular handler
            }
            // Static pages
            else if (pathOnly.equals("/") || pathOnly.equals("/index.html")) {
                if (!serveStaticFile(out, "local/index.html")) {
                    HttpResponse.sendError(out, 404, "index.html not found");
                }
            } else if (pathOnly.equals("/assistant.html") || pathOnly.equals("/assistant")) {
                if (!serveStaticFile(out, "local/assistant.html")) {
                    HttpResponse.sendError(out, 404, "assistant.html not found");
                }
            } else if (pathOnly.equals("/live-view.html") || pathOnly.equals("/live-view")) {
                if (!serveStaticFile(out, "local/live-view.html")) {
                    HttpResponse.sendError(out, 404, "live-view.html not found");
                }
            } else if (pathOnly.equals("/communicate.html") || pathOnly.equals("/communicate")) {
                if (!serveStaticFile(out, "local/communicate.html")) {
                    HttpResponse.sendError(out, 404, "communicate.html not found");
                }
            } else if (pathOnly.equals("/apple-touch-icon.png") || pathOnly.equals("/apple-touch-icon-precomposed.png")) {
                // 0.1.21 PWA: iOS fragt das Symbol ohne Anmeldung an der Wurzel ab (PNG, kein WebP)
                if (!serveStaticFile(out, "shared/apple-touch-icon.png")) HttpResponse.sendError(out, 404, "icon not found");
            } else if (path.startsWith("/manifest.json")) {
                if (!serveStaticFile(out, "local/manifest.json")) {
                    HttpResponse.sendError(out, 404, "manifest.json not found");
                }
            } else if (path.startsWith("/sw.js")) {
                if (!serveStaticFile(out, "local/sw.js")) {
                    HttpResponse.sendError(out, 404, "sw.js not found");
                }
            } else if (pathOnly.equals("/recording.html") || pathOnly.equals("/recording")) {
                if (!serveStaticFile(out, "local/recording.html")) {
                    HttpResponse.sendError(out, 404, "recording.html not found");
                }
            } else if (pathOnly.equals("/parking.html") || pathOnly.equals("/parking")) {
                if (!serveStaticFile(out, "local/parking.html")) {
                    HttpResponse.sendError(out, 404, "parking.html not found");
                }
            } else if (pathOnly.equals("/surveillance.html") || pathOnly.equals("/surveillance")) {
                if (!serveStaticFile(out, "local/surveillance.html")) {
                    HttpResponse.sendError(out, 404, "surveillance.html not found");
                }
            } else if (pathOnly.equals("/events.html") || pathOnly.equals("/events") || 
                       path.startsWith("/events.html?") || path.startsWith("/events?")) {
                if (!serveStaticFile(out, "local/events.html")) {
                    HttpResponse.sendError(out, 404, "events.html not found");
                }
            } else if (pathOnly.equals("/performance.html") || pathOnly.equals("/performance")) {
                if (!serveStaticFile(out, "local/performance.html")) {
                    HttpResponse.sendError(out, 404, "performance.html not found");
                }
            } else if (pathOnly.equals("/remote-dev-view.html") || pathOnly.equals("/remote-dev-view")) {
                if (!serveStaticFile(out, "local/remote-dev-view.html")) {
                    HttpResponse.sendError(out, 404, "remote-dev-view.html not found");
                }
            } else if (pathOnly.equals("/abrp.html") || pathOnly.equals("/abrp")) {
                if (!serveStaticFile(out, "local/abrp.html")) {
                    HttpResponse.sendError(out, 404, "abrp.html not found");
                }
            } else if (pathOnly.equals("/mqtt.html") || pathOnly.equals("/mqtt")) {
                if (!serveStaticFile(out, "local/mqtt.html")) {
                    HttpResponse.sendError(out, 404, "mqtt.html not found");
                }
            } else if (pathOnly.equals("/wireguard.html") || pathOnly.equals("/wireguard")) {
                if (!serveStaticFile(out, "local/wireguard.html")) {
                    HttpResponse.sendError(out, 404, "wireguard.html not found");
                }
            } else if (pathOnly.equals("/waechter.html") || pathOnly.equals("/waechter")) {
                if (!serveStaticFile(out, "local/waechter.html")) {
                    HttpResponse.sendError(out, 404, "waechter.html not found");
                }
            } else if (pathOnly.equals("/testfunktionen.html")) {
                // Versteckte Testfunktionen (Über → 7× Version). Die Seite selbst ist harmlos;
                // die API dahinter (/api/test/*) prüft Login und sperrt Kopplungs-Zugänge.
                if (!serveStaticFile(out, "local/testfunktionen.html")) {
                    HttpResponse.sendError(out, 404, "testfunktionen.html not found");
                }
            } else if (pathOnly.equals("/wallbox.html")) {
                // Wallbox-Testseite (Kern 6, 0.1.11); die API dahinter prüft Login, Freigabe und Fahrt-Sperre.
                if (!serveStaticFile(out, "local/wallbox.html")) HttpResponse.sendError(out, 404, "wallbox.html not found");
            } else if (pathOnly.equals("/ladeplan.html")) {
                // Ladeplan zu Hause (0.1.20); die API dahinter prüft Login, Freigabe und Fahrt-Sperre.
                if (!serveStaticFile(out, "local/ladeplan.html")) HttpResponse.sendError(out, 404, "ladeplan.html not found");
            } else if (pathOnly.equals("/orte.html")) {
                // Orte (0.1.11, ORTE_VERTRAG): Seite nur Anzeige/Formular; /api/orte prüft Login und sperrt die Kopplung.
                if (!serveStaticFile(out, "local/orte.html")) HttpResponse.sendError(out, 404, "orte.html not found");
            } else if (pathOnly.equals("/dateien.html")) {
                // Dateien Handy ↔ Auto: Seite nur Anzeige/Formular; /api/dateien prüft Login bzw. Recht „dateien“.
                if (!serveStaticFile(out, "local/dateien.html")) HttpResponse.sendError(out, 404, "dateien.html not found");
            } else if (pathOnly.equals("/display.html")) {
                // 0.1.38 Display (Tacho, Hintergrund, Display-Sperre, Launcher): Seite nur Anzeige;
                // /api/tacho, /api/display und /api/appupdate/launcher prüfen Login und Fahrt-Sperre selbst.
                if (!serveStaticFile(out, "local/display.html")) HttpResponse.sendError(out, 404, "display.html not found");
            } else if (pathOnly.equals("/camping.html")) {
                // 0.1.16 Camping (Kern 9): Seite nur Anzeige/Formular; /api/camping prüft Login und Fahrt-Sperre.
                // Fehlte im Merge (Emulator-Abnahme 23.10.: „Not Found“).
                if (!serveStaticFile(out, "local/camping.html")) HttpResponse.sendError(out, 404, "camping.html not found");
            } else if (pathOnly.equals("/tiermodus.html")) {
                // Tiermodus (03.11.2026): große Anzeige fürs Display; /api/tiermodus prüft Login und „direkt am Auto“.
                if (!serveStaticFile(out, "local/tiermodus.html")) HttpResponse.sendError(out, 404, "tiermodus.html not found");
            } else if (pathOnly.equals("/bericht.html") || pathOnly.equals("/bericht")) {
                // Monatsbericht (H7): Seite nur lesend, Daten aus /api/bericht/monat.
                if (!serveStaticFile(out, "local/bericht.html")) {
                    HttpResponse.sendError(out, 404, "bericht.html not found");
                }
            } else if (pathOnly.equals("/navi.html") || pathOnly.equals("/navi")) {
                if (!serveStaticFile(out, "local/navi.html")) {
                    HttpResponse.sendError(out, 404, "navi.html not found");
                }
            } else if (pathOnly.equals("/trips.html") || pathOnly.equals("/trips")) {
                if (!serveStaticFile(out, "local/trips.html")) {
                    HttpResponse.sendError(out, 404, "trips.html not found");
                }
            } else if (pathOnly.equals("/charging.html") || pathOnly.equals("/charging")) {
                if (!serveStaticFile(out, "local/charging.html")) {
                    HttpResponse.sendError(out, 404, "charging.html not found");
                }
            } else if (pathOnly.equals("/automations.html") || pathOnly.equals("/automations")) {
                if (!serveStaticFile(out, "local/automations.html")) {
                    HttpResponse.sendError(out, 404, "automations.html not found");
                }
            } else if (pathOnly.equals("/apps.html") || pathOnly.equals("/apps")) {
                if (!serveStaticFile(out, "local/apps.html")) {
                    HttpResponse.sendError(out, 404, "apps.html not found");
                }
            } else if (pathOnly.equals("/launcher.html") || pathOnly.equals("/launcher")) {
                // 0.1.38 „Launcher einrichten“ (Layout im Kern)
                if (!serveStaticFile(out, "local/launcher.html")) {
                    HttpResponse.sendError(out, 404, "launcher.html not found");
                }
            } else if (pathOnly.equals("/vehicle-control.html") || pathOnly.equals("/vehicle-control")) {
                if (!serveStaticFile(out, "local/vehicle-control.html")) {
                    HttpResponse.sendError(out, 404, "vehicle-control.html not found");
                }
            } else if (pathOnly.equals("/telegram.html") || pathOnly.equals("/telegram")) {
                if (!serveStaticFile(out, "local/telegram.html")) {
                    HttpResponse.sendError(out, 404, "telegram.html not found");
                }
            } else if (pathOnly.equals("/meldungen.html")) {
                // 0.1.28 P4 (Kern A): alle Meldungen auf einer Seite; Daten aus /api/notifications/themen.
                if (!serveStaticFile(out, "local/meldungen.html")) HttpResponse.sendError(out, 404, "meldungen.html not found");
            } else if (pathOnly.equals("/byd-cloud.html") || pathOnly.equals("/byd-cloud")) {
                if (!serveStaticFile(out, "local/byd-cloud.html")) {
                    HttpResponse.sendError(out, 404, "byd-cloud.html not found");
                }
            } else if (pathOnly.equals("/road-sense.html") || pathOnly.equals("/road-sense")) {
                if (!serveStaticFile(out, "local/road-sense.html")) {
                    HttpResponse.sendError(out, 404, "road-sense.html not found");
                }
            } else if (pathOnly.equals("/system.html") || pathOnly.equals("/system")) {
                if (!serveStaticFile(out, "local/system.html")) {
                    HttpResponse.sendError(out, 404, "system.html not found");
                }
            } else if (pathOnly.equals("/network.html") || pathOnly.equals("/network")) {
                if (!serveStaticFile(out, "local/network.html")) {
                    HttpResponse.sendError(out, 404, "network.html not found");
                }
            } else if (pathOnly.equals("/notifications.html") || pathOnly.equals("/notifications")) {
                if (!serveStaticFile(out, "local/notifications.html")) {
                    HttpResponse.sendError(out, 404, "notifications.html not found");
                }
            } else if (pathOnly.equals("/seat-positions.html") || pathOnly.equals("/seat-positions")) {
                if (!serveStaticFile(out, "local/seat-positions.html")) {
                    HttpResponse.sendError(out, 404, "seat-positions.html not found");
                }
            } else if (pathOnly.equals("/key-mapping.html") || pathOnly.equals("/key-mapping")) {
                if (!serveStaticFile(out, "local/key-mapping.html")) {
                    HttpResponse.sendError(out, 404, "key-mapping.html not found");
                }
            } else if (pathOnly.equals("/fehler-melden.html")) {
                if (!serveStaticFile(out, "local/fehler-melden.html")) {
                    HttpResponse.sendError(out, 404, "fehler-melden.html not found");
                }
            } else if (pathOnly.equals("/fernansicht.html")) {
                if (!serveStaticFile(out, "local/fernansicht.html")) {
                    HttpResponse.sendError(out, 404, "fernansicht.html not found");
                }
            } else if (pathOnly.equals("/support-paket.html")) {
                // 0.1.43.28 Support-Paket (Daten nur über /api/support/paket, dort die Rechte)
                if (!serveStaticFile(out, "local/support-paket.html")) {
                    HttpResponse.sendError(out, 404, "support-paket.html not found");
                }
            } else if (pathOnly.equals("/auto-funktionen.html")) {
                // 0.1.38.10 Hilfe „Was geht bei meinem Auto“ (nur Anzeige, Modell und Firmware kommen aus /api/rueckmeldung/fehler)
                if (!serveStaticFile(out, "local/auto-funktionen.html")) {
                    HttpResponse.sendError(out, 404, "auto-funktionen.html not found");
                }
            } else if (pathOnly.equals("/about.html") || pathOnly.equals("/about")) {
                if (!serveStaticFile(out, "local/about.html")) {
                    HttpResponse.sendError(out, 404, "about.html not found");
                }
            } else if (pathOnly.equals("/credits.json")) {
                if (!serveStaticFile(out, "local/credits.json")) {
                    HttpResponse.sendError(out, 404, "credits.json not found");
                }
            } else if (path.equals("/api/i18n/lang")) {
                // GET → current locale; POST {"lang":"zh-CN"} → persist + echo
                if (method.equals("GET")) {
                    JSONObject resp = new JSONObject();
                    resp.put("lang", LocaleManager.get());
                    JSONObject supported = new JSONObject();
                    for (String s : LocaleManager.SUPPORTED) supported.put(s, true);
                    resp.put("supported", supported);
                    HttpResponse.sendJson(out, resp.toString());
                } else if (method.equals("POST")) {
                    String want;
                    try {
                        want = new JSONObject(body).optString("lang", "");
                    } catch (Exception e) { want = ""; }
                    String resolved = LocaleManager.set(want);
                    HttpResponse.sendJson(out, "{\"lang\":\"" + resolved + "\"}");
                } else {
                    HttpResponse.sendError(out, 405, "Method Not Allowed");
                }
            } else if (path.startsWith("/i18n/")) {
                // Catalog JSON: /i18n/en.json, /i18n/zh-CN.json, …
                // 404s on unsupported tags so the runtime falls back to en.
                String tag = path.substring(6);
                int dot = tag.lastIndexOf('.');
                String base = dot > 0 ? tag.substring(0, dot) : tag;
                if (!LocaleManager.isSupported(base)) {
                    HttpResponse.sendError(out, 404, "Unknown locale");
                } else if (!serveStaticFile(out, "i18n/" + tag, ifNoneMatchHeader)) {
                    HttpResponse.sendError(out, 404, "Catalog missing: " + tag);
                }
            } else if (path.startsWith("/shared/") || path.startsWith("/local/")) {
                // Strip ?query and #fragment so cache-busting versions like
                // ?v=12 resolve to the same file on disk.
                String filePath = path.substring(1);
                int q = filePath.indexOf('?');
                if (q >= 0) filePath = filePath.substring(0, q);
                int h = filePath.indexOf('#');
                if (h >= 0) filePath = filePath.substring(0, h);
                if (!serveStaticFile(out, filePath, ifNoneMatchHeader)) {
                    HttpResponse.sendError(out, 404, "Not Found: " + path);
                }
            } else if (path.startsWith("/h264/")) {
                // Deprecated HTTP streaming
                JSONObject response = new JSONObject();
                response.put("error", "HTTP streaming deprecated. Use WebSocket on port 8987");
                response.put("wsUrl", "ws://" + client.getLocalAddress().getHostAddress() + ":8987");
                HttpResponse.sendJson(out, response.toString());
            } else if (path.startsWith("/view/")) {
                // Legacy view page - redirect
                HttpResponse.sendHtml(out, "<html><head><meta http-equiv='refresh' content='0;url=/'></head></html>");
            } else {
                HttpResponse.sendError(out, 404, "Not Found");
            }
        } catch (HttpRequestHead.HeadException e) {
            // 0.1.43.23 (#688): vor Anmeldung und Routing abgelehnt. Antwort nur mit unserem festen Text,
            // nie mit Kopfzeilen oder Pfad des Clients.
            CameraDaemon.log("HTTP: rejected request head " + e.status + " " + e.getMessage());
            if (out != null && mitschnitt != null && mitschnitt.status() == 0) {
                try { HttpResponse.sendError(out, e.status, e.getMessage()); }
                catch (Exception ignored) { /* Gegenstelle schon weg */ }
            }
        } catch (Exception e) {
            CameraDaemon.log("HTTP error: " + e.getMessage());
            // 0.1.43.23 (Upstream #1493): JSON-Fehler statt abgebrochener Verbindung, falls noch nichts
            // gesendet wurde. Fester Text, nie der Ausnahmetext.
            if (routed && mitschnitt != null && mitschnitt.status() == 0) {
                try { HttpResponse.sendJsonError(out, "Internal server error"); }
                catch (Exception ignored) { /* Gegenstelle schon weg */ }
            }
        } finally {
            BefehlsLog.abschliessen();
            at.greenchili.surfmate.gewohnheiten.Herkunft.setze(null);
            try { client.close(); } catch (Exception e) {}
        }
    }

    /**
     * Path prefixes an automation {@code ApiAction} is permitted to reach through the auth-free
     * {@link #automationApiRequest} bypass. Exact exceptions are handled in
     * {@link #isAutomationAllowed}. This is a hard security boundary: automationApiRequest skips
     * {@link AuthMiddleware} entirely, so this policy — NOT the curated catalog in Actions.java —
     * keeps an ApiAction away from sensitive surfaces like /api/debug/*, /api/backup/,
     * /api/update/, /api/telegram/, /api/oem-dashcam/, /api/logs and /api/keymap.
     */
    private static final String[] AUTOMATION_ALLOWED_PREFIXES = {
        "/api/vehicle/",       // vehicle controls: setting, window, climate, seat
        "/api/recording/mode", // recording mode
        "/api/apps/launch",    // open-app action: launch a user-selected app (NOT /api/apps/list)
        "/api/camview/",       // camera-view show/hide (native lane, shares blind-spot pipeline)
        // Saved seat/mirror position recall. EXACT path, not the /api/positions/ prefix: the
        // sibling endpoints create, overwrite and delete stored positions, which an ApiAction
        // has no business reaching. startsWith() on the query-stripped path matches
        // /api/positions/apply?id=.. and nothing else under /api/positions/.
        "/api/positions/apply",
        "/api/bs/",            // blind-spot: enable/disable/hide/view/geometry/target/tweak
                               // (same native camera lane as /api/camview/ above — the card's
                               // own on/off + view knobs, no new capability class)
    };
    private static final ThreadLocal<Integer> AUTOMATION_REQUEST_DEPTH =
            ThreadLocal.withInitial(() -> 0);

    static boolean isAutomationRequest() {
        return AUTOMATION_REQUEST_DEPTH.get() > 0;
    }

    /** Whether an automation-originated request path is inside the allowlist above. */
    private static boolean isAutomationAllowed(String path) {
        if (path == null) return false;
        int q = path.indexOf('?');
        String clean = q >= 0 ? path.substring(0, q) : path;
        // Destructive system action: exact route only. The handler independently requires
        // Park and a persisted reboot-loop guard before it starts the reboot command.
        if (clean.equals("/api/system/ivi-reboot")) return true;
        // 0.1.23 Gewohnheiten E5: genau diese drei Wege, nichts daneben (keine Freigaben, keine Einstellungen):
        // Wallbox nur über den eng begrenzten Automationsweg, Camping an/aus, Ladeplan-Aktionen (Einstellungen
        // lehnt LadeplanApiHandler für Automationen ab).
        if (clean.equals("/api/wallbox/automation") || clean.equals("/api/camping") || clean.equals("/api/ladeplan")) return true;
        // P2 (06.12.2026): Seite des Tacho-Designs „Zwilling“ wechseln (z. B. Lenkradtaste). Genau dieser Weg; der Handler
        // nimmt von einer Regel nur das Feld seite an, nie den Schalter der Live-Umgebung.
        if (clean.equals("/api/tacho/seite")) return true;
        if (clean.startsWith("/api/surveillance/")) {
            return clean.equals("/api/surveillance/enable")
                    || clean.equals("/api/surveillance/disable")
                    || clean.equals("/api/surveillance/config")
                    || clean.equals("/api/surveillance/${action}");
        }
        for (String prefix : AUTOMATION_ALLOWED_PREFIXES) {
            if (clean.startsWith(prefix)) return true;
        }
        return false;
    }

    /**
     * Used for automations to have an API action without going through authentication.
     * The request is served in-process (no socket, so this is unreachable from the network) and
     * is gated by {@link #isAutomationAllowed} so the auth bypass can only ever hit the
     * curated automation control surface, never the sensitive /api/debug|backup|update|... paths.
     *
     * @return The HTTP response as a String, or null if denied by the allowlist or on error
     */
    public String automationApiRequest(String method, String path, String body) {
        if (!isAutomationAllowed(path)) {
            CameraDaemon.log("AUTH: automation API request denied (not in allowlist): " + method + " " + path);
            return null;
        }
        OutputStream out = new ByteArrayOutputStream();
        int depth = AUTOMATION_REQUEST_DEPTH.get();
        AUTOMATION_REQUEST_DEPTH.set(depth + 1);
        // 0.1.22 Gewohnheiten: Automationen zählen nie – außer der Aufrufer hat schon eine Herkunft gesetzt
        String herkunftVorher = at.greenchili.surfmate.gewohnheiten.Herkunft.gesetzt();
        if (herkunftVorher == null) at.greenchili.surfmate.gewohnheiten.Herkunft.setze(at.greenchili.surfmate.gewohnheiten.Herkunft.AUTOMATION);
        try {
            if (!routeToHandlers(method, path, body, null, null, out)) return null;
        } catch (Exception e) {
            return null;
        } finally {
            at.greenchili.surfmate.gewohnheiten.Herkunft.setze(herkunftVorher);
            if (depth == 0) {
                AUTOMATION_REQUEST_DEPTH.remove();
            } else {
                AUTOMATION_REQUEST_DEPTH.set(depth);
            }
        }
        return out.toString();
    }

    /**
     * Routes requests to modular API handlers.
     * @return true if handled by a handler
     */
    private boolean routeToHandlers(String method, String path, String body, String rangeHeader,
                                     String ifNoneMatchHeader, OutputStream out) throws Exception {
        // Core camera APIs (kept inline for simplicity)
        if (path.startsWith("/snapshot/")) {
            int camId = Integer.parseInt(path.substring(10));
            sendSnapshot(out, camId);
            return true;
        } else if (path.equals("/status")) {
            sendStatus(out);
            return true;
        } else if (path.startsWith("/api/start/")) {
            int camId = Integer.parseInt(path.substring(11));
            CameraDaemon.startCamera(camId, true, false);
            HttpResponse.sendJson(out, "{\"status\":\"ok\",\"action\":\"start\",\"camera\":" + camId + "}");
            return true;
        } else if (path.startsWith("/api/view/")) {
            int camId = Integer.parseInt(path.substring(10));
            CameraDaemon.startCamera(camId, true, true);
            HttpResponse.sendJson(out, "{\"status\":\"ok\",\"action\":\"view\",\"camera\":" + camId + "}");
            return true;
        } else if (path.startsWith("/api/stop/")) {
            int camId = Integer.parseInt(path.substring(10));
            if (CameraDaemon.stopAllCamerasForExplicitUserStop()) {
                HttpResponse.sendJson(out,
                        "{\"status\":\"ok\",\"action\":\"stopall\","
                                + "\"requestedCamera\":" + camId + "}");
            } else {
                HttpResponse.sendJson(out, 503,
                        "{\"status\":\"error\",\"action\":\"stopall\","
                                + "\"requestedCamera\":" + camId + ","
                                + "\"message\":\"camera shutdown was not confirmed\"}");
            }
            return true;
        } else if (path.equals("/api/stopall")) {
            if (CameraDaemon.stopAllCamerasForExplicitUserStop()) {
                HttpResponse.sendJson(out, "{\"status\":\"ok\",\"action\":\"stopall\"}");
            } else {
                HttpResponse.sendJson(out, 503,
                        "{\"status\":\"error\",\"action\":\"stopall\","
                                + "\"message\":\"camera shutdown was not confirmed\"}");
            }
            return true;
        } else if (path.equals("/api/recording/mode")) {
            // Get/Set recording mode
            if (method.equals("GET")) {
                String currentMode = CameraDaemon.getRecordingMode();
                HttpResponse.sendJson(out, "{\"status\":\"ok\",\"mode\":\"" + currentMode + "\"}");
            } else if (method.equals("POST")) {
                JSONObject json = new JSONObject(body);
                String mode = json.optString("mode", "");
                if (!mode.isEmpty()) {
                    CameraDaemon.setRecordingMode(mode);
                    HttpResponse.sendJson(out, "{\"status\":\"ok\",\"mode\":\"" + mode + "\"}");
                } else {
                    HttpResponse.sendJson(out, "{\"status\":\"error\",\"message\":\"No mode specified\"}");
                }
            } else {
                HttpResponse.sendError(out, 405, "Method Not Allowed");
            }
            return true;
        }

        // Launcher aggregation API — stable public /api/launcher/v1/* face over
        // existing internal handlers (summary/traffic/apps/appearance/history/hintergrund; keine Fahrzeugbefehle).
        // Additive, read-mostly; dispatched here like the other modular handlers.
        // See LauncherApiHandler + docs/LAUNCHER_SPEC.md §2.
        if (path.startsWith("/api/launcher/")) {
            return LauncherApiHandler.handle(method, path, body, rangeHeader, out);
        }

        // 0.1.44 (P2) Sprachbefehle: nur die Panoptes-App direkt am Auto, Fahrzeugbefehle nur nach Rückfrage (SprachApiHandler).
        if (path.startsWith("/api/sprache/")) {
            return SprachApiHandler.handle(method, path, body, out);
        }

        // Authenticated, read-only metadata for the web About page. VIN deliberately never enters
        // this HTTP response; the native About screen is the only surface that can request it.
        if (path.equals("/api/about/vehicle-info")) {
            return AboutApiHandler.handle(method, path, body, out);
        }

        // Recordings API (with Range header support for video seeking) + thumbnails + event timelines
        if (path.startsWith("/api/recordings") || path.startsWith("/video/") ||
            path.startsWith("/thumb/") || path.startsWith("/api/events/")) {
            return RecordingsApiHandler.handleWithRange(method, path, body, rangeHeader, ifNoneMatchHeader, out);
        }
        
        // Surveillance API
        if (path.startsWith("/api/surveillance/safe-locations")) {
            return SafeLocationApiHandler.handle(method, path, body, out);
        }
        if (path.startsWith("/api/surveillance")) {
            return SurveillanceApiHandler.handle(method, path, body, out);
        }

        // Parking Intelligence: sessions / neighbours API + session stills
        // (/parking/asset/ is token-authenticated in AuthMiddleware like /thumb/).
        if (path.startsWith("/api/parking") || path.startsWith("/parking/asset/")) {
            return ParkingApiHandler.handle(method, path, body, out);
        }
        
        // BYD Cloud API
        if (path.startsWith("/api/bydcloud")) {
            return BydCloudApiHandler.handle(method, path, body, out);
        }
        
        // Streaming API
        if (path.startsWith("/api/stream")) {
            return StreamingApiHandler.handle(method, path, body, out);
        }

        // Blind-spot dedicated-pipeline API (separate from /api/stream so it
        // never shares the live-view stream's view/quality state).
        if (path.startsWith("/api/bs/") || path.startsWith("/api/camview/")) {
            return StreamingApiHandler.handleBlindSpot(method, path, body, out);
        }

        // GPS API
        if (path.startsWith("/api/gps")) {
            return GpsApiHandler.handle(method, path, body, out);
        }
        
        // Quality Settings API (includes storage settings)
        if (path.startsWith("/api/settings/")) {
            return QualitySettingsApiHandler.handle(method, path, body, out);
        }
        
        // ABRP API
        if (path.startsWith("/api/abrp/")) {
            return AbrpApiHandler.handle(method, path, body, out);
        }
        
        // MQTT API
        if (path.startsWith("/api/mqtt/")) {
            return MqttApiHandler.handle(method, path, body, out);
        }

        // WireGuard tunnel config (JWT only, see the auth check above)
        if (path.equals("/api/wireguard") || path.startsWith("/api/wireguard/")
                || path.startsWith("/api/wireguard?")) {
            return WireGuardApiHandler.handle(method, path, body, out);
        }

        // Automations API — plus the reusable Action Groups CRUD, which
        // AutomationApiHandler.handle() also implements but lives under the SEPARATE
        // /api/action-groups prefix (hyphen), so it must be routed here explicitly.
        // Without this line those requests fell through to 404 → "failed to save" in the
        // group editor.
        if (path.startsWith("/api/automations") || path.startsWith("/api/action-groups")) {
            return AutomationApiHandler.handle(method, path, body, out);
        }

        // GenAI BYOK API. Authentication is enforced by HttpServer before
        // modular handlers are reached; credentials are never returned.
        if (path.startsWith("/api/genai/")) {
            return GenAiApiHandler.handle(method, path, body, out);
        }

        // Community Automations API (browse / publish / import shared automations)
        if (path.startsWith("/api/community/")) {
            return at.greenchili.surfmate.community.CommunityApiHandler.handle(method, path, body, out);
        }

        // RoadSense API (delete-local / delete-cloud data actions)
        if (path.startsWith("/api/roadsense/")) {
            return RoadSenseApiHandler.handle(method, path, body, out);
        }

        // RoadSense Map routing (BYOK) config API
        if (path.startsWith("/api/navmap/")) {
            return NavMapApiHandler.handle(method, path, body, out);
        }

        // Telegram bot config API (token / pairing PIN / owner / preferences).
        // Reads + writes /data/user_de/0/com.android.shell/surfmate/telegram_config.properties directly
        // — same file the native TelegramSettingsFragment writes via ADB
        // shell. The HTTP daemon runs as UID shell so direct writes work.
        if (path.startsWith("/api/telegram/")) {
            return TelegramApiHandler.handle(method, path, body, out);
        }
        
        // 0.1.43.30 USB-Webcam (ab Werk aus): Stand, Bild, Einspeisen vom App-Prozess (WebcamApiHandler)
        if (path.startsWith(WebcamApiHandler.PFAD)) {
            return WebcamApiHandler.handle(method, path, body, out);
        }

        // 0.1.43.20 Meldungen des Autos: nur lesend über BYDAutoInstrumentDevice.getMalfunctionInfo (kein UDS)
        if (path.startsWith(at.greenchili.surfmate.byd.AutoMeldungen.PFAD)
                && at.greenchili.surfmate.byd.AutoMeldungen.handle(method, path, out)) return true;
        // 0.1.28 P9 Fahrtenbuch als Datei (CSV / Druckansicht), entsteht im Auto
        if (path.startsWith(at.greenchili.surfmate.trips.FahrtenbuchDatei.PFAD)
                && at.greenchili.surfmate.trips.FahrtenbuchDatei.handle(method, path, out,
                        at.greenchili.surfmate.trips.FahrtenbuchDatei.quelle(CameraDaemon.getTripAnalyticsManager()),
                        java.time.ZoneId.systemDefault())) return true;
        // 0.1.43.51 Wartung, Pickerl, Räder (nur Login)
        if (path.startsWith(at.greenchili.surfmate.pflege.PflegeApiHandler.PFAD)
                && at.greenchili.surfmate.pflege.PflegeApiHandler.handle(method, path, body, out)) return true;
        // 0.1.43.51 Fahrtenbuch mit Zweck (nur Login, Kopplungen sperrt ExternGuard)
        if (at.greenchili.surfmate.trips.FahrtenbuchApi.zustaendig(path)
                && at.greenchili.surfmate.trips.FahrtenbuchApi.handle(method, path, body, out)) return true;
        // Trip Analytics API
        if (path.startsWith("/api/trips")) {
            at.greenchili.surfmate.trips.TripAnalyticsManager tam = CameraDaemon.getTripAnalyticsManager();
            if (tam != null) {
                at.greenchili.surfmate.trips.TripApiHandler handler = new at.greenchili.surfmate.trips.TripApiHandler(tam);
                org.json.JSONObject result = handler.handleRequest(path, method, null, body);
                if (result != null) {
                    int status = result.optInt("_status", 200);
                    result.remove("_status");
                    if (status == 200) {
                        HttpResponse.sendJson(out, result.toString());
                    } else {
                        HttpResponse.sendError(out, status, result.toString());
                    }
                    return true;
                } else {
                    HttpResponse.sendJsonError(out, "Request failed or path not recognized");
                    return true;
                }
            } else {
                HttpResponse.sendJsonError(out, "Trip analytics not initialized");
                return true;
            }
        }

        // Charging Analytics API
        if (path.startsWith("/api/charging")) {
            at.greenchili.surfmate.charging.ChargingSessionManager csm = CameraDaemon.getChargingSessionManager();
            if (csm != null) {
                at.greenchili.surfmate.charging.ChargingApiHandler handler =
                    new at.greenchili.surfmate.charging.ChargingApiHandler(
                        csm,
                        CameraDaemon::getTripAnalyticsManager);
                org.json.JSONObject result = handler.handleRequest(path, method, null, body);
                if (result != null) {
                    int status = result.optInt("_status", 200);
                    result.remove("_status");
                    if (status == 200) {
                        HttpResponse.sendJson(out, result.toString());
                    } else {
                        HttpResponse.sendError(out, status, result.toString());
                    }
                    return true;
                } else {
                    HttpResponse.sendJsonError(out, "Charging handler returned null");
                    return true;
                }
            } else {
                HttpResponse.sendJsonError(out, "Charging analytics not initialized");
                return true;
            }
        }

        // Audio/video library raw stream — Range-aware so a streaming MediaPlayer
        // (Play Video's VideoView / the audio service) can seek to an MP4's moov atom.
        // Routed here (ahead of the generic /api/audio/ handler) because that handler's
        // signature has no rangeHeader; without 206 support, non-faststart MP4s never
        // prepare() and "Play Video" did nothing.
        if (path.startsWith("/api/audio/library/raw") && method.equals("GET")) {
            return AudioApiHandler.handleRawRanged(path, rangeHeader, out);
        }

        // Exterior-speaker production boundary. Authentication, ExternGuard and
        // WebHandyGuard have already run before routeToHandlers is entered.
        if (path.startsWith("/api/audio/engine-sound")
                || path.startsWith("/api/audio/avas-tone")) {
            return VehicleSoundApiHandler.handle(method, path, body, out);
        }

        // Audio library API. Diagnostic microphone/AVAS handlers are not routed.
        if (path.startsWith("/api/audio/")) {
            return AudioApiHandler.handle(method, path, body, out);
        }

        // Dedicated remote voice/message control surface.
        if (path.startsWith("/api/communicate/")) {
            return RemoteCommunicationApiHandler.handle(method, path, body, out);
        }

        // Vehicle Control API + the parked/cooldown-guarded IVI reboot action.
        if (path.startsWith("/api/vehicle")
                || path.startsWith("/api/system/ivi-reboot")
                || path.startsWith("/api/system/background-access")) {
            return VehicleControlApiHandler.handle(method, path, body, out);
        }

        // Tyre pressure thresholds (user-configurable per-axle warn/critical
        // limits). Its own prefix rather than under /api/vehicle/ because it is
        // pure configuration — no BYD SDK actuation — and is read by the
        // notification path as well as the Vehicle Control UI.
        if (path.startsWith("/api/tyres/")) {
            return TyreLimitsApiHandler.handle(method, path, body, out);
        }

        // Key-mapping actuation — physical-key bindings fired by the app-process
        // accessibility service POST here so BYD SDK writes run in the daemon UID.
        if (path.startsWith("/api/keymap")) {
            return KeymapApiHandler.handle(method, path, body, out);
        }

        // User-defined quick-control buttons. Stores the same action payload a key binding
        // does and fires it through KeymapApiHandler.runBoundAction, so a button inherits the
        // physical key's exact privileges (curated catalog, API allowlist, shell gate) rather
        // than adding a second actuation path.
        if (path.startsWith("/api/quick-controls")) {
            return QuickControlsApiHandler.handle(method, path, body, out);
        }

        // Installed-app enumeration + launch — shared by the key-mapping app picker
        // and the automation "open app" action (POST /api/apps/launch is allowlisted
        // for automation ApiActions in AUTOMATION_ALLOWED_PREFIXES).
        if (path.startsWith("/api/apps/")) {
            return AppsApiHandler.handle(method, path, body, out);
        }

        // Autoservice AIDL debug sweep — read-only reach probes for the BYD
        // autoservice surface. Lets the operator hand-pick an `area`/`cmd`
        // pair and observe what the bridge reads, since `service call` from
        // a shell can't write the interface token and always returns INVALID.
        // Regel A (0.1.9): schreibende Debug-Wege sind gesperrt – nichts darf darüber am Auto auslösen
        if (DebugSchreibsperre.gesperrt(path)) {
            HttpResponse.sendError(out, 404, "Not Found");
            return true;
        }
        if (path.startsWith("/api/debug/autoservice")) {
            return AutoServiceDebugApiHandler.handle(method, path, body, out);
        }

        // CarPropertyBridge debug — read/write DiCarServer's
        // ICarPropertyService via the local CarServiceProvider, no cloud
        // round-trip. Writes still gate on per-property permissions, so
        // sigperm-protected actuators (BYDAUTO_BODYWORK_SET et al) won't
        // succeed without a platform-signed APK; reads of non-sigperm
        // properties work fine.
        if (path.startsWith("/api/debug/car-property")) {
            return CarPropertyDebugApiHandler.handle(method, path, body, out);
        }

        // Hazard / turn-signal / fog actuation probe — tests whether the BYD
        // light HAL accepts a generic set() from our uid-2000 daemon.
        // Light-only, self-resetting, confirm=YES gated.
        // See LightDebugApiHandler / HazardLightProbe.
        if (path.startsWith("/api/debug/light/")) {
            return LightDebugApiHandler.handle(method, path, body, out);
        }

        // SurfMate-native seat/mirror POSITIONS store (feature: seat positions).
        // list / capture (fired by the long-press a11y hook) / apply / delete.
        // Runs in the daemon (only uid that can read/write BYD geometry).
        if (path.startsWith("/api/positions")) {
            return PositionsApiHandler.handle(method, path, body, out);
        }

        // Bodywork seat/keyfob feature-id READS — read-only probe of the
        // absolute seat geometry (System B) and the keyfob-identity ids via
        // BYDAutoBodyworkDevice.get(int[], Class) through a PermissiveContext,
        // the reach the CarProperty bridge lacks. No writes; the seat never
        // moves. See SeatDebugApiHandler / BodyworkSeatProbe.
        if (path.startsWith("/api/debug/seat/")) {
            return SeatDebugApiHandler.handle(method, path, body, out);
        }

        // Telenav OEM user-data AIDL — READ-ONLY spike: bind TnNaviService and read
        // the favourite buckets + recents to confirm the bind and learn the heart's
        // FavoriteType. No writes. See TelenavDebugApiHandler / TelenavClient.
        if (path.startsWith("/api/debug/telenav/") || path.startsWith("/api/telenav/")) {
            return TelenavDebugApiHandler.handle(method, path, body, out);
        }
        // Radar blind-spot ALERT register probe — read-only. The `blindSpot` automation
        // signal has never been confirmed on a car, and its whole read path logs at DEBUG
        // (stripped by R8 in release), so the values have to come back as JSON.
        // See AdasDebugApiHandler / AdasBlindSpotProbe.
        if (path.startsWith("/api/debug/adas/")) {
            return AdasDebugApiHandler.handle(method, path, body, out);
        }

        // THROWAWAY de-risk spike for the native SurfaceControl blind-spot path:
        // proves whether a non-fullscreen, GL-fed, positioned SurfaceControl layer
        // composites on this firmware. Renders a red 400x300 box at (100,100) for
        // ~6s and returns a capability report. Remove with BsSurfaceControlSpike.
        if (path.startsWith("/api/debug/bs-spike")) {
            org.json.JSONObject report =
                at.greenchili.surfmate.surveillance.BsSurfaceControlSpike.run();
            HttpResponse.sendJson(out, report.toString());
            return true;
        }

        // Performance API
        if (path.startsWith("/api/performance")) {
            return PerformanceApiHandler.handle(method, path, body, out);
        }

        // Fernansicht ganzes Display (05.12.): Besitzer-Handy/PC mit Recht „fernansicht“, nur über Brücke oder Tailscale,
        // jeder Start am Autobildschirm bestätigt, Bedienen nur im Stand
        if (path.startsWith("/api/fernansicht")
                && FernansichtApiHandler.handle(method, path, body, out)) {
            return true;
        }

        // Explicitly confirmed app-window capture/control. Its HTTP and
        // WebSocket entry points require a real JWT (no loopback fallback).
        if (path.startsWith("/api/dev-view/")) {
            return RemoteDevViewApiHandler.handle(method, path, body, out);
        }

        // System API: daemons/tunnels on-off and the Tailscale node (web replacement for
        // the head-unit-only Daemons screen). Unknown /api/system/* paths fall through.
        // 0.1.43.28 „Alles verbinden“: Bündel aus Einmal-Codes (vor dem allgemeinen /api/kopplung/-Zweig)
        if (path.startsWith(KopplungsBuendelApiHandler.BASIS)
                && KopplungsBuendelApiHandler.handle(method, path, body, out)) {
            return true;
        }
        // Einstellungs-Schema, Kopplung, Planer-Kennung (Vertrag EINSTELLUNGEN_SCHEMA.md)
        if ((path.startsWith("/api/einstellungen") || path.startsWith("/api/kopplung/")
                || path.startsWith("/api/kopplungen") || path.startsWith("/api/sitzung/")
                || path.startsWith("/api/aufnahmen/behalten") || path.startsWith("/api/aufnahmen/freigeben")
                || path.startsWith("/api/ereignisse/")   // 0.1.27 Ereignis-Clip: offene „Behalten?“-Fragen (nur lokal, ExternGuard)
                || path.startsWith("/api/planer/") || path.startsWith("/api/test/blitzer"))
                && EinstellungenApiHandler.handle(method, path, body, out)) {
            return true;
        }
        // 0.1.43.51 Behaltene Aufnahmen auf den eigenen Speicher kopieren (ab Werk aus; nur Display oder Login)
        if (path.equals(WebdavApiHandler.PFAD) && WebdavApiHandler.handle(method, body, out)) return true;
        if (path.startsWith("/api/werkstatt") && WerkstattApiHandler.handle(method, path, body, out)) return true;
        if (path.startsWith("/api/einrichtung") && EinrichtungApiHandler.handle(method, path, body, out)) return true;
        // 0.1.30 Kern Tacho: Fähigkeitstest (nur lesend) + Navi-App am Tacho (Schalter, Standard aus)
        if (path.startsWith("/api/tacho/") && TachoApiHandler.handle(method, path, body, out)) return true;
        // 0.1.30 Kern Sicherheit: ein Standbild je Wächter-Ereignis (Recht standbild/kamera prüft der Guard oben)
        if (path.startsWith(ExternGuard.STANDBILD_PFAD) && WaechterStandbild.handle(method, path, out)) return true;
        // P4 Wächter (VERTRAG_P4): Radar und „Moment markieren“ (nur Login; Kopplungen zu, Web-Sitzung mit Recht standbild)
        if ((path.startsWith(WaechterApiHandler.RADAR) || path.startsWith(WaechterApiHandler.MOMENT))
                && WaechterApiHandler.handle(method, path, body, out)) return true;
        // 0.1.11 ORTE_VERTRAG: eine Ortsliste (Kreis + Eigenschaften), verlässt das Auto nie
        if (path.startsWith("/api/orte") && OrteApiHandler.handle(method, path, body, out)) return true;
        // 0.1.38.14: Zugangscode fuer die Karte in system.html - nur Display-WebView der Panoptes-App (UID-Pruefung)
        if (path.startsWith(ZugangCodeApiHandler.PFAD) && ZugangCodeApiHandler.handle(method, path, out)) return true;
        // 0.1.43.8: Kopplungs-QR gleich nach „Ins Auto installieren“ - nur adb shell am Auto (UID 2000, nicht tailscaled)
        if (path.startsWith(InstallerKopplungApiHandler.PFAD) && InstallerKopplungApiHandler.handle(method, path, body, out)) return true;
        // 0.1.14 Notzugang (zweiter, eigener tailscaled für die Fernwartung, optional)
        if (path.startsWith("/api/notzugang") && NotzugangApiHandler.handle(method, path, body, out)) return true;
        // 0.1.20 Panoptes-Brücke: Opt-in-Schalter und Status (nur Login/lokal)
        if (path.startsWith("/api/bruecke") && BrueckeApiHandler.handle(method, path, body, out)) return true;
        // 0.1.18 Handy-Rechte (HANDY_API_VERTRAG): nur Handy-Kopplungen, Befehle über den VehicleCommandRouter
        // 0.1.28 P5 Clips am Handy (CLIP_VERTRAG_0128): Liste, Behalten, Protokoll; Ereignis-Clips nur über die Brücke
        if (path.startsWith(HandyClipsApiHandler.PFAD)
                && HandyClipsApiHandler.handle(method, path, body, out, AuthMiddleware.requestKopplungsId())) return true;
        if (path.startsWith("/api/handy/v1/")) {
            return HandyApiHandler.handle(method, path, body, out, AuthMiddleware.requestKopplungsId());
        }
        // 0.1.16: BLE-Zählen (nur lesen, nur Anzahl/Typen, schaltet Bluetooth/Standort nie ein)
        if (path.equals("/api/ble/handys")) return BleApiHandler.handys(method, body, out);   // 0.1.43.51
        if (path.startsWith("/api/ble/") && BleApiHandler.handle(method, path, out)) return true;
        // Weckwort-Messung Stufe 1: nur Zahlen lesen, nur direkt am Autobildschirm (Start/Stopp nur in der App)
        if (path.startsWith("/api/weckwort-messung") && WeckwortMessApiHandler.handle(method, path, out)) return true;
        if (path.startsWith("/api/system/")
                && SystemApiHandler.handle(method, path, body, out)) {
            return true;
        }

        // Navigation: Ortssuche, Route und Ladesäulen über den öffentlichen Ladeplaner.
        if (path.startsWith("/api/navi/")
                && NaviApiHandler.handle(method, path, body, out)) {
            return true;
        }
        // 0.1.37 Display-Werkzeuge: Hintergrundbild, Display-Sperre; nur Login, für Kopplungen und Handy-Web zu
        if ((path.equals("/api/display") || path.startsWith("/api/display/") || path.startsWith("/api/display?"))
                && DisplayApiHandler.handle(method, path, body, out)) return true;
        // Dateien Handy ↔ Auto: eigener Ordner, max. 200 MB, keine APKs; Rechte vorher (ExternGuard, WebHandyGuard)
        if ((path.equals("/api/dateien") || path.startsWith("/api/dateien/") || path.startsWith("/api/dateien?"))
                && DateienApiHandler.handle(method, path, body, out)) return true;
        // 0.1.43.30 Apps aufs Zentraldisplay (Opt-in): Installation nur nach Bestätigung am Autobildschirm + Android-Installer
        if ((path.equals("/api/apk") || path.startsWith("/api/apk/") || path.startsWith("/api/apk?"))
                && ApkApiHandler.handle(method, path, body, out)) return true;
        if (path.startsWith("/api/laden") && LadenApiHandler.handle(method, path, body, out)) return true;   // Kern 5
        if (path.startsWith("/api/uebernahme/") && UebernahmeApiHandler.handle(method, path, body, out)) return true;   // Kern 5

        // Network & Hotspot API (AP on/off, clients, session stats, data limit, proxy)
        if (path.startsWith("/api/hotspot")) {
            return HotspotApiHandler.handle(method, path, body, out);
        }
        
        // External Storage API (SD card and CDR cleanup)
        if (path.startsWith("/api/storage/external")) {
            return ExternalStorageApiHandler.handle(path, method, body, out);
        }

        // 3D Vehicle Models API (download/persist user-selectable GLB models)
        if (path.startsWith("/api/models/")) {
            return ModelsApiHandler.handle(method, path, body, out);
        }

        // HTTPS im eigenen Tailnet (0.1.9): nur Display/Login, nicht in der Kopplungs-Erlaubnisliste
        if (path.startsWith("/api/tailscale/https")
                && TailscaleHttpsApiHandler.handle(method, path, body, out)) {
            return true;
        }

        // Camping-Modus (0.1.16, CAMPING_PLAN.md): Panoptes-Funktion, in Stufe 2a ohne Heizwirkung
        if (path.startsWith("/api/camping")
                && CampingApiHandler.handle(method, path, body, out)) {
            return true;
        }

        // 0.1.37 Haftungshinweis Assistenzsysteme: Stand lesen und bestätigen (Login; Kopplungen über ExternGuard zu)
        if (path.startsWith("/api/assistenz/hinweis")
                && at.greenchili.surfmate.byd.routing.AssistenzHinweis.handle(method, path, body, out)) {
            return true;
        }

        // P3 (06.12.2026): SIM-Daten, Innenraum-Motorsound, Fahrzeug-Übergabe (nur am Autobildschirm). Kopplungen zu.
        if (P3ApiHandler.zustaendig(path) && P3ApiHandler.handle(method, path, body, out)) {
            return true;
        }

        // Tiermodus (03.11.2026): Display-Seite; Einschalten nur direkt am Auto, für Kopplungen und Automationen zu
        if (path.startsWith("/api/tiermodus")
                && TiermodusApiHandler.handle(method, path, body, out)) {
            return true;
        }

        // Home Assistant (HA_VERTRAG.md): zustand, ereignisse (SSE), regeln, aktion
        if (path.startsWith("/api/ha/v1/")
                && HaApiHandler.handle(method, path, body, out)) {
            return true;
        }
        // 0.1.39 HA-Geräte für die Panoptes-Oberfläche (nur Login; Kopplungen sperrt ExternGuard)
        if (path.startsWith("/api/ha/geraete") && HaApiHandler.handleAnzeige(method, path, body, out)) return true;
        // Wallbox über evcc oder Home Assistant (WALLBOX_VERTRAG v1, 0.1.11, Kern 6)
        if (path.startsWith("/api/wallbox/") && WallboxApiHandler.handle(method, path, body, out)) return true;
        // Ladeplan zu Hause (LADEPLAN_KONZEPT, 0.1.20)
        if (path.startsWith("/api/ladeplan") && LadeplanApiHandler.handle(method, path, body, out)) return true;
        if (path.startsWith("/api/gewohnheiten") && GewohnheitenApiHandler.handle(method, path, body, out)) return true;
        // 07.12.2026 Fern-Vollzugriff: Schalter, Sitzungen, Widerruf, Abmelden
        if (path.startsWith(FernVollzugriffApiHandler.PRAEFIX) && FernVollzugriffApiHandler.handle(method, path, body, out)) return true;
        // 0.1.21 Web-Anmeldung per Telegram: Entscheidung nur mit vollem Login (Telegram-Knopf über den Daemon)
        if (path.matches("/api/telegram-anmeldung/[0-9a-f]{16}/(erlauben|ablehnen)") && "POST".equals(method)) {
            if (AuthMiddleware.isExternRequest() || AuthMiddleware.isHandyWebRequest() || AuthMiddleware.isFernVollRequest()) {
                HttpResponse.sendJson(out, 403, "{\"ok\":false,\"grund\":\"nur_besitzer\"}");
                return true;
            }
            String rest = path.substring("/api/telegram-anmeldung/".length());
            String ref = rest.substring(0, 16);
            // 0.1.43.36 Vollzugriff einfach: Ja/Nein wie bei der normalen Anmeldung (Herkunft steht in der Nachricht)
            boolean erlauben = path.endsWith("/erlauben");
            boolean vollAnfrage = AuthApiHandler.telegramAnmeldung().istVoll(ref);
            at.greenchili.surfmate.auth.TelegramAnmeldung.Entscheid e =
                    AuthApiHandler.telegramAnmeldung().entscheiden(ref, erlauben, System.currentTimeMillis());
            if (vollAnfrage && erlauben && e == at.greenchili.surfmate.auth.TelegramAnmeldung.Entscheid.OK) {
                BefehlsLog.fernvoll("erlaubt", at.greenchili.surfmate.auth.FernVollzugriff.WEG_TELEGRAM, null);
            }
            int code = e == at.greenchili.surfmate.auth.TelegramAnmeldung.Entscheid.OK ? 200
                    : e == at.greenchili.surfmate.auth.TelegramAnmeldung.Entscheid.SCHON_ENTSCHIEDEN ? 409
                    : e == at.greenchili.surfmate.auth.TelegramAnmeldung.Entscheid.ABGELAUFEN ? 410 : 404;
            HttpResponse.sendJson(out, code, "{\"ok\":" + (code == 200) + "}");
            return true;
        }
        // BYD-Cloud vom EV-Cockpit übernehmen (CLOUD_UEBERGABE_VERTRAG, 0.1.21)
        if (path.startsWith("/api/cloud-uebergabe") && CloudUebergabeApiHandler.handle(method, path, body, out)) return true;
        if (path.startsWith("/api/kopplung/weiteres-geraet") && WeiteresGeraetApiHandler.handle(method, path, body, out)) return true;

        // 0.1.31 „Fehler melden“ und einmalige Frage zum Mitzählen
        if (path.startsWith("/api/rueckmeldung/")
                && RueckmeldungApiHandler.handle(method, path, body, out)) {
            return true;
        }
        // 0.1.43.28 Support-Paket: bewusst freigeben, kein Upload; Kopplungen nie, Web-Sitzung nur mit Recht „support“
        if (path.startsWith("/api/support/paket")
                && SupportPaketApiHandler.handle(method, path, body, out)) {
            return true;
        }
        // H10 „Was ist neu“ + Firmware-Hinweis, H7 Monatsbericht
        if (path.startsWith("/api/neuigkeiten")
                && NeuigkeitenApiHandler.handle(method, path, body, out)) {
            return true;
        }
        if (path.startsWith("/api/bericht/")
                && BerichtApiHandler.handle(method, path, body, out)) {
            return true;
        }

        // In-App-Updater aus der eingestellten Quelle (update.quelle; status, suchen, installieren)
        if (path.startsWith("/api/appupdate/")
                && AppUpdateApiHandler.handle(method, path, body, out)) {
            return true;
        }

        // App Update API (check, preview, install, progress)
        if (path.startsWith("/api/update/")) {
            // Alter Overdrive-Updater entfernt (Koordination 0.1.9). Updates nur noch über /api/appupdate/*
            // (Quelle einstellbar, Standard öffentliches GitHub-Repo; sha256 + Zertifikat).
            HttpResponse.sendJson(out, 410, "{\"ok\":false,\"grund\":\"entfernt\",\"ersatz\":\"/api/appupdate/status\"}");
            return true;
        }

        // Settings backup / restore (export + import). Auth-gated by
        // AuthMiddleware (non-public path); the handler additionally rejects
        // PUBLIC/tunnel mode because the bundle carries device key material.
        if (path.startsWith("/api/backup/")) {
            return ConfigBackupApiHandler.handle(method, path, body, out);
        }

        // Diagnostics log API (list daemons + upload a daemon log) — braveheart only
        // /api/logs/* (Log-Upload zu einem fremden Cloudflare Worker) entfernt (0.1.9, Regel 2)

        // Notification API — web push notifications
        if (path.startsWith("/api/notifications") || path.startsWith("/api/push")) {
            return NotificationApiHandler.handle(method, path, body, out);
        }

        // OEM Dashcam settings — currently the "Disable Native DVR" toggle
        // for com.byd.cdr (factory dashcam). Lives on its own prefix instead
        // of /api/settings/ because the handler shells out to `pm` rather
        // than only mutating UCM. See OemDashcamApiHandler.
        if (path.startsWith("/api/oem-dashcam/")) {
            return OemDashcamApiHandler.handle(method, path, body, out);
        }

        return false;
    }
    
    private void sendSnapshot(OutputStream out, int viewId) throws Exception {
        at.greenchili.surfmate.surveillance.GpuSurveillancePipeline gpuPipeline = CameraDaemon.getGpuPipeline();
        if (gpuPipeline == null || gpuPipeline.getCamera() == null) {
            HttpResponse.sendError(out, 404, "GPU pipeline not available for view " + viewId);
            return;
        }

        byte[] frame = gpuPipeline.getCamera().getLatestJpegFrame(viewId);
        if (frame == null) {
            HttpResponse.sendError(out, 404, "No frame available for view " + viewId);
            return;
        }

        String headers = "HTTP/1.1 200 OK\r\n" +
                        "Content-Type: image/jpeg\r\n" +
                        "Content-Length: " + frame.length + "\r\n" +
                        "Cache-Control: no-cache\r\n" +
                        "Connection: close\r\n\r\n";
        out.write(headers.getBytes());
        out.flush();
        
        int offset = 0;
        while (offset < frame.length) {
            int count = Math.min(frame.length - offset, 1024);
            out.write(frame, offset, count);
            out.flush();
            offset += count;
        }
    }

    private void sendStatus(OutputStream out) throws Exception {
        JSONObject status = new JSONObject();
        status.put("status", "ok");
        status.put("deviceId", CameraDaemon.getDeviceId());
        try {
            status.put(
                "screenshotPrivacyMode",
                at.greenchili.surfmate.config.UnifiedConfigManager.isScreenshotPrivacyModeEnabled()
            );
        } catch (Exception ignored) {
            // A status response must remain available even if unified config
            // is temporarily unreadable during a cross-process replacement.
            status.put("screenshotPrivacyMode", false);
        }
        status.put("genAiDashboardEnabled",
                GenAiConfig.isDashboardPresentationEnabled());

        // Vehicle-data readiness, surfaced explicitly so the web UI can render
        // a "waiting for vehicle…" state instead of silently leaving every
        // field blank when the BYD binders haven't bound yet (cold-boot race
        // — HTTP comes up well before BydDataCollector finishes ~15 binder
        // lookups). On first hit, give the collector a short window to come
        // online; this resolves the most common "tunnel loads, no data"
        // report without forcing the client to retry.
        boolean vehicleReady = waitForVehicleDataReady(1500);
        status.put("vehicleDataReady", vehicleReady);

        // App version — the installed GitHub release label, read from the
        // world-readable version file written by every install (shared across
        // app + daemon UIDs), falling back to the BuildConfig identity
        // (channel + versionName) when nothing's been installed via the updater
        // or the persisted label is stale/malformed. getDisplayVersionFromFile()
        // → getDisplayVersion(null) → persistedGithubVersion (file-first).
        status.put("appVersion", at.greenchili.surfmate.updater.AppUpdater.getDisplayVersionFromFile());
        status.put("recording", TcpCommandServer.getRecordingCameras());
        status.put("viewing", TcpCommandServer.getViewOnlyCameras());
        status.put("active", TcpCommandServer.getActiveCameras());
        status.put("streaming", TcpCommandServer.getStreamingCameras());
        status.put("available", TcpCommandServer.getAvailableCameras());
        status.put("battery", BatteryMonitor.getBatteryInfo());
        status.put("acc", AccMonitor.isAccOn());
        
        // Safe zone status (so UI can show suppressed state)
        at.greenchili.surfmate.surveillance.SafeLocationManager safeMgr =
            at.greenchili.surfmate.surveillance.SafeLocationManager.getInstance();
        status.put("safeZoneSuppressed", CameraDaemon.isSafeZoneSuppressed());
        status.put("inSafeZone", safeMgr.isInSafeZone());
        if (safeMgr.getCurrentZoneName() != null && !WerkstattGuard.versteckt()) {
            status.put("safeZoneName", safeMgr.getCurrentZoneName());
        }
        
        // Vehicle data (charging state and power).
        // Each subsection is wrapped individually — one BYD HAL throwing
        // RemoteException must not zero out unrelated fields. Any failure
        // here is logged so customers reporting "blank data" produce evidence
        // we can act on, instead of silent emptiness.
        at.greenchili.surfmate.charging.ChargingApiHandler.LivePublication
            chargingPublication = null;
        status.put("charging", buildIdleChargingStatus());
        try {
            at.greenchili.surfmate.monitor.VehicleDataMonitor vehicleMonitor =
                at.greenchili.surfmate.monitor.VehicleDataMonitor.getInstance();
            chargingPublication =
                at.greenchili.surfmate.charging.ChargingApiHandler
                    .readLivePublication(
                        at.greenchili.surfmate.monitor.SocHistoryDatabase.getInstance());
            status.put("charging", chargingPublication.toStatusJson());
            
            at.greenchili.surfmate.monitor.BatterySocData socData = vehicleMonitor.getBatterySoc();
            if (socData != null) {
                JSONObject soc = new JSONObject();
                soc.put("percent", socData.socPercent);
                soc.put("isLow", socData.isLow);
                soc.put("isCritical", socData.isCritical);
                soc.put("status", socData.getStatus());
                soc.put("source", "vehicle");
                status.put("soc", soc);
            } else {
                // Community vehicles whose exact BYD telemetry is not available may provide a
                // manual starting value. It is display/planning fallback only; it never enters
                // the monitor, charge history, safety rules or vehicle control.
                Double manualSoc = SystemApiHandler.manualSocFallback();
                if (manualSoc != null) {
                    JSONObject soc = new JSONObject();
                    soc.put("percent", manualSoc);
                    soc.put("isLow", manualSoc < 20);
                    soc.put("isCritical", manualSoc < 10);
                    soc.put("status", manualSoc < 10 ? "critical" : manualSoc < 20 ? "low" : "normal");
                    soc.put("source", "manual");
                    status.put("soc", soc);
                }
            }
            
            // 03.11.2026 „Günstigste in der Nähe“: Durchschnittsverbrauch des Autos (kWh/100 km) für Hin- und Rückweg.
            // Nur ein plausibler Wert, sonst fehlt das Feld (die Navi nimmt dann einen Rückfallwert).
            try {
                at.greenchili.surfmate.byd.BydVehicleData vd =
                        at.greenchili.surfmate.byd.BydDataCollector.getInstance().getData();
                double v = vd == null ? Double.NaN : vd.avgElecConPer100Km;
                if (Double.isFinite(v) && v >= 5 && v <= 60) status.put("verbrauchKwh100", Math.round(v * 10) / 10.0);
            } catch (Throwable ignored) {
            }

            at.greenchili.surfmate.monitor.DrivingRangeData rangeData = vehicleMonitor.getDrivingRange();
            if (rangeData != null) {
                JSONObject range = new JSONObject();
                range.put("elecRangeKm", rangeData.elecRangeKm);
                range.put("fuelRangeKm", rangeData.fuelRangeKm);
                range.put("totalRangeKm", rangeData.totalRangeKm);
                range.put("isLow", rangeData.isLow);
                range.put("isCritical", rangeData.isCritical);
                range.put("status", rangeData.getStatus());
                // Only emit fuelPercent for PHEVs — BEVs leave fuelPercent NaN
                // upstream (BydDataCollector gates on nominal capacity < 30 kWh),
                // so the web UI's `if (fuelPct > 0)` guard hides the fuel card.
                if (rangeData.hasFuelPercent()) {
                    range.put("fuelPercent", rangeData.fuelPercent);
                }
                // Drivetrain flag — lets clients render the PHEV EV/fuel
                // breakdown even when the petrol leg currently reads 0 km
                // (empty tank ≠ BEV, fuelRangeKm alone can't distinguish).
                range.put("isPhev", vehicleMonitor.isPhev());
                // No "personalized" block: clients fall back to the HAL range
                // fields above. GET /api/trips/range still serves the learned
                // per-leg estimates directly.
                status.put("range", range);
            }

            // Distance unit preference — "km" or "mi". Derived from user setting
            // (TripConfig.distanceUnit) which overrides auto-detection. The web UI
            // uses this to convert km values for display and pick the right label.
            try {
                at.greenchili.surfmate.byd.BydDataCollector collector =
                        at.greenchili.surfmate.byd.BydDataCollector.getInstance();
                status.put("distanceUnit", (collector != null && collector.isMilesMode()) ? "mi" : "km");
            } catch (Exception ignored) {
                status.put("distanceUnit", "km");
            }

            // Tyre pressure display unit — "kpa" | "psi" | "bar". Same delivery
            // pattern as distanceUnit above: BYD.units.pressureMode in core.js
            // picks it up on every poll so all pages render pressure alike.
            try {
                status.put("pressureUnit",
                        at.greenchili.surfmate.config.UnifiedConfigManager.getTyrePressureUnit());
            } catch (Exception ignored) {
                status.put("pressureUnit", "psi");
            }

            // Active UI locale — exposed so the WebView can sync its i18n
            // state with changes made elsewhere (Android settings drawer,
            // another logged-in client). Always one of LocaleManager.SUPPORTED.
            try {
                status.put("locale", LocaleManager.get());
            } catch (Exception ignored) {
                status.put("locale", "en");
            }
        } catch (Exception e) {
            // Vehicle data not available — surface the cause so a customer
            // report includes the proximate failure (binder gone, SDK class
            // missing, etc.) rather than just "page is blank".
            CameraDaemon.log("status: vehicle data block failed: " + e);
            status.put("vehicleDataError", e.getClass().getSimpleName() + ": " + e.getMessage());
        }
        try {
            JSONObject soh = new JSONObject();
            boolean hasSoh = false;
            
            at.greenchili.surfmate.monitor.SocHistoryDatabase socDb = at.greenchili.surfmate.monitor.SocHistoryDatabase.getInstance();
            at.greenchili.surfmate.abrp.SohEstimator sohEst = socDb != null ? socDb.getSohEstimator() : null;
            double canonicalSoh = sohEst != null ? sohEst.getDisplaySoh() : -1;
            if (canonicalSoh > 0) {
                soh.put("percent", Math.round(canonicalSoh * 10) / 10.0);
                soh.put("estimatedCapacityKwh", Math.round(sohEst.getEstimatedCapacityKwh() * 10) / 10.0);
                soh.put("nominalCapacityKwh", sohEst.getNominalCapacityKwh());
                hasSoh = true;
            }
            
            if (hasSoh) status.put("soh", soh);
        } catch (Exception e) {
            // SOH not available
        }
        
        // GPU surveillance status — only true when actually in sentry/surveillance mode,
        // not when pipeline is running for normal recording (CONTINUOUS, PROXIMITY_GUARD)
        at.greenchili.surfmate.surveillance.GpuSurveillancePipeline pipeline = CameraDaemon.getGpuPipeline();
        status.put("gpuSurveillance", pipeline != null && pipeline.isSurveillanceMode());
        
        // Recording mode details (for status overlay)
        try {
            JSONObject recordingStatus = new JSONObject();
            at.greenchili.surfmate.recording.RecordingModeManager rmm = CameraDaemon.getRecordingModeManager();
            if (rmm != null) {
                recordingStatus.put("configuredMode", rmm.getCurrentMode().name());
                recordingStatus.put("nurWaechter", rmm.isNurWaechter());
                recordingStatus.put("isRecording", pipeline != null && pipeline.isRecording());
                recordingStatus.put("pipelineRunning", pipeline != null && pipeline.isRunning());
                // 0.1.38.13: alter Wert (Zündung aus) nicht als Gang zeigen
                recordingStatus.put("gear", at.greenchili.surfmate.monitor.GearMonitor.gangVeraltet() ? "UNKNOWN"
                        : at.greenchili.surfmate.recording.RecordingModeManager.gearToString(rmm.getCurrentGear()));
                recordingStatus.put("accOn", rmm.isAccOn());
                // modeActive distinguishes "user picked CONTINUOUS, recording
                // IS happening" from "user picked CONTINUOUS but activation
                // failed silently and is waiting on the 30s resync retry."
                // Without this, the UI can't tell a stuck activation from a
                // normal cold-start delay.
                recordingStatus.put("modeActive", rmm.isModeActive());
                // wedged: modeActive is true (we think we're recording) but the
                // encoder is structurally stuck — nothing is being written. Lets
                // the status overlay / web card paint the RED fault state instead
                // of a false GREEN "recording" during a stuck activation. Always
                // false for PROXIMITY_GUARD and for a healthy/deferred recorder.
                recordingStatus.put("wedged", rmm.isRecordingWedged());
                // Diagnostic: number of consecutive GearMonitor.start() failures
                // from the resync ticker. 0 = healthy; positive = HAL flaky.
                int gmRetries = rmm.getGearMonitorRetryFailures();
                if (gmRetries > 0) {
                    recordingStatus.put("gearMonitorRetryFailures", gmRetries);
                }
            } else {
                recordingStatus.put("configuredMode", "UNKNOWN");
                recordingStatus.put("isRecording", false);
                recordingStatus.put("pipelineRunning", false);
                recordingStatus.put("modeActive", false);
            }
            // Camera-view state, so the status overlay can RECONCILE its floating ✕ rather
            // than relying solely on the daemon's edge broadcast — an `am broadcast` is
            // dropped if the overlay service isn't up (or lacked overlay permission) at
            // that instant, and nothing re-sends it, leaving a rendering view with no
            // on-screen way to close it. Emitted OUTSIDE the rmm branch: the camview lane
            // is owned by the pipeline, not by RecordingModeManager, so gating on rmm
            // would silently disable the self-heal whenever rmm is unavailable — exactly
            // the degraded case where it matters most. Two volatile field reads, no lock.
            if (pipeline != null) {
                recordingStatus.put("camViewActive", pipeline.isCamViewActive());
                recordingStatus.put("camViewTarget", pipeline.getCamViewTargetString());
                // Blind-spot card state, so the overlay can RECONCILE its floating ✕ from
                // the poll when a daemon edge broadcast is dropped — same self-heal the
                // camView fields above provide. "bsCardShowing" is the composite predicate
                // (BS program owns the lane AND the layer is shown), NOT bare visibility:
                // the layer is shared with camview, so gating on visibility alone would
                // reconcile the BS ✕ over a camera view. Target pairs with it so the
                // overlay can suppress the ✕ on the cluster (a display it can't overlay).
                // ✕-selection labels as ONE consistent snapshot (single laneProgram
                // read inside getCloseLabels). Two separate getter calls could
                // straddle an arbiter program change and emit false/false with the
                // blind-spot card still visible — labels that CLAIM coherence while
                // lying, which the overlay would then act on (wrong camera ✕).
                // laneTransitioning is the daemon's honest incoherence signal for the
                // ≤250ms transition window; the overlay skips adopting the ✕ flags
                // from a response carrying it, instead of trusting edge-broadcast
                // timing to win.
                at.greenchili.surfmate.surveillance.GpuSurveillancePipeline.CloseLabels closeLabels =
                        pipeline.getCloseLabels();
                recordingStatus.put("bsCardShowing", closeLabels.bsCardShowing);
                recordingStatus.put("bsCardTarget", pipeline.getBsTargetString());
                recordingStatus.put("laneTransitioning", closeLabels.laneTransitioning);
                // On-screen rect of whichever program owns the lane, so the overlay can
                // place its floating ✕ CLEAR of the card. The card's SurfaceControl layer
                // sits above every app window, so a ✕ that overlaps it is composited
                // underneath and invisible. Absent when no geometry is resolved yet — the
                // overlay then falls back to its fixed corner.
                //
                // HEAD-UNIT ONLY. A cluster rect is in the 1920×720 cluster panel's space,
                // and the overlay can't draw on that display (it suppresses the ✕ there), so
                // publishing one would only leave wrong-space coordinates cached for a later
                // head-unit show to position against. The cluster gate lives INSIDE
                // getLaneGeomRect, keyed to the rect's true owner: a pre-gate on
                // bsTarget here suppressed the rect during a cluster→head-unit camview
                // transition (bsTarget lags camViewTarget until the arbiter tick),
                // feeding the overlay a null that cleared the fresh show-edge rect.
                int[] laneRect = pipeline.getLaneGeomRect();
                if (laneRect != null) {
                    org.json.JSONObject lr = new org.json.JSONObject();
                    lr.put("x", laneRect[0]); lr.put("y", laneRect[1]);
                    lr.put("w", laneRect[2]); lr.put("h", laneRect[3]);
                    recordingStatus.put("laneRect", lr);
                }
            }
            status.put("recordingStatus", recordingStatus);
        } catch (Exception e) {
            // Recording status not available
        }

        // Instant-replay lifecycle (for the status overlay's clip segment).
        // Poll catch-up channel for the daemon's REPLAY_STATE broadcast:
        // {configured, state: idle|recording|saved|failed, stateAgeMs}.
        // Cheap by contract (see ManualClipService.statusJson) and absent on
        // failure so older clients see no shape change.
        try {
            status.put("replay",
                    at.greenchili.surfmate.recording.ManualClipService.getInstance().statusJson());
        } catch (Exception e) {
            // Replay status not available
        }

        // Trip analytics status (for status overlay)
        try {
            JSONObject tripStatus = new JSONObject();
            at.greenchili.surfmate.trips.TripAnalyticsManager tam = CameraDaemon.getTripAnalyticsManager();
            if (tam != null) {
                tripStatus.put("enabled", tam.isEnabled());
                tripStatus.put("tripActive", tam.isTripActive());
                at.greenchili.surfmate.trips.TripRecord activeTrip = tam.getActiveTrip();
                if (activeTrip != null) {
                    tripStatus.put("tripStartTime", activeTrip.startTime);
                    tripStatus.put("tripDurationSec", (System.currentTimeMillis() - activeTrip.startTime) / 1000);
                }
            } else {
                tripStatus.put("enabled", false);
                tripStatus.put("tripActive", false);
            }
            status.put("tripStatus", tripStatus);
        } catch (Exception e) {
            // Trip status not available
        }
        
        // GPS location
        at.greenchili.surfmate.monitor.GpsMonitor gps = at.greenchili.surfmate.monitor.GpsMonitor.getInstance();
        status.put("gps", gps.getLocationJson());
        
        // Network info (WiFi SSID + IP or Mobile Data)
        status.put("network", at.greenchili.surfmate.monitor.NetworkMonitor.getNetworkInfo());

        // Pre-record buffer health — exposes byte-ring stats so the UI can
        // detect a degraded session (post-OOM "no pre-record" mode, key
        // drops under sustained pin-stall, etc.) and warn the user. Without
        // this, all those degraded states are silent.
        try {
            at.greenchili.surfmate.surveillance.GpuSurveillancePipeline preRecPipeline = CameraDaemon.getGpuPipeline();
            if (preRecPipeline != null) {
                at.greenchili.surfmate.surveillance.HardwareEventRecorderGpu enc = preRecPipeline.getEncoder();
                if (enc != null) {
                    JSONObject preRec = new JSONObject();
                    boolean preRecOn = enc.isPreRecordEnabled();
                    preRec.put("preRecordEnabled", preRecOn);
                    at.greenchili.surfmate.surveillance.H264ByteRingBuffer ring = enc.getPreRecordBuffer();
                    if (ring != null) {
                        preRec.put("currentSeconds", Math.round(ring.getDurationSeconds() * 10) / 10.0);
                        preRec.put("currentMB", Math.round(ring.storedBytes() / (1024.0 * 1024.0) * 10) / 10.0);
                        preRec.put("maxSeconds", ring.getMaxDurationUs() / 1_000_000L);
                        preRec.put("packetCount", ring.size());
                        // Structured drop counters so the UI can warn on
                        // sustained key drops without parsing the free-form
                        // stats string. Negative-pressure indicators only —
                        // healthy steady-state has all three at zero.
                        preRec.put("totalAdds", ring.getTotalAdds());
                        preRec.put("totalEvictions", ring.getTotalEvictions());
                        preRec.put("totalKeyDrops", ring.getTotalKeyDrops());
                        preRec.put("totalPDrops", ring.getTotalPDrops());
                        preRec.put("stats", ring.getStats());
                    } else {
                        // Distinguish stream-only encoders (deliberately no
                        // pre-record) from byte-ring allocation failures.
                        boolean ooMd = enc.isPreRecordAllocFailed();
                        preRec.put("degraded", ooMd);
                        preRec.put("reason", ooMd
                            ? "byte-ring allocation failed at boot — pre-record disabled this session"
                            : "stream-only encoder (no pre-record by design)");
                    }
                    status.put("preRecord", preRec);
                }
            }
        } catch (Exception e) {
            // Pre-record stats are diagnostic; failure here mustn't block /status.
        }

        // Status assembly below the charging block can be substantial. Revalidate immediately before
        // serialization so a stop or taper-close during that work cannot leak the earlier positive.
        if (chargingPublication != null
                && chargingPublication.hasPositivePresentation()
                && !chargingPublication.isStillCurrent()) {
            chargingPublication =
                at.greenchili.surfmate.charging.ChargingApiHandler
                    .readLivePublication(
                        at.greenchili.surfmate.monitor.SocHistoryDatabase.getInstance());
            status.put("charging", chargingPublication.toStatusJson());
        }
        HttpResponse.sendJson(out, status.toString());
    }

    static boolean resolveChargingPlugged(
            boolean charging,
            at.greenchili.surfmate.monitor.ChargingStateData.ChargingStatus status,
            int gunState,
            boolean vtolCharging) {
        return at.greenchili.surfmate.charging.ChargingApiHandler.resolvePlugged(
                charging, status, gunState, vtolCharging);
    }

    static boolean resolveChargingActive(
            boolean fusedCharging, boolean taperCharging,
            at.greenchili.surfmate.monitor.ChargingStateData.ChargingStatus status,
            int gunState, boolean vtolCharging) {
        if (gunState == 1 || gunState == 5 || vtolCharging
                || status == at.greenchili.surfmate.monitor.ChargingStateData.ChargingStatus.DISCHARGING) {
            return false;
        }
        if (status == at.greenchili.surfmate.monitor.ChargingStateData.ChargingStatus.READY
                || status == at.greenchili.surfmate.monitor.ChargingStateData.ChargingStatus.FINISHED
                || status == at.greenchili.surfmate.monitor.ChargingStateData.ChargingStatus.TERMINATED
                || status == at.greenchili.surfmate.monitor.ChargingStateData.ChargingStatus.TIMEOUT
                || status == at.greenchili.surfmate.monitor.ChargingStateData.ChargingStatus.ERROR) {
            return status
                    == at.greenchili.surfmate.monitor.ChargingStateData.ChargingStatus.FINISHED
                    && taperCharging;
        }
        return fusedCharging;
    }

    static boolean resolveChargingFull(
            at.greenchili.surfmate.monitor.ChargingStateData.ChargingStatus status,
            boolean taperCharging, int gunState, boolean vtolCharging) {
        if (gunState == 1 || gunState == 5
                || vtolCharging || taperCharging
                || status == at.greenchili.surfmate.monitor.ChargingStateData.ChargingStatus.DISCHARGING) {
            return false;
        }
        return status
                == at.greenchili.surfmate.monitor.ChargingStateData.ChargingStatus.FINISHED;
    }

    static JSONObject buildIdleChargingStatus() {
        JSONObject charging = new JSONObject();
        try {
            charging.put("stateName", "Unavailable");
            charging.put("status", "UNKNOWN");
            charging.put("chargingPowerKW", 0);
            charging.put("isDischarging", false);
            charging.put("isError", false);
            charging.put("isEstimated", false);
            charging.put("powerSource", "none");
            charging.put("powerObservedAtMs", 0);
            charging.put("powerQuality",
                    at.greenchili.surfmate.monitor.ChargingStateData
                            .PowerQuality.UNKNOWN.name());
            charging.put("powerConfidence", 0);
            charging.put("charging", false);
            charging.put("plugged", false);
            charging.put("full", false);
            charging.put("fault", false);
            charging.put("powerKw", 0);
        } catch (Exception ignored) {}
        return charging;
    }

    /**
     * Block briefly until BydDataCollector reports initialized, so the very
     * first /status request after boot doesn't return a shell with every
     * vehicle field omitted. The collector typically finishes inside ~600 ms
     * but cold-boot binders can stretch beyond a second; we cap the wait so
     * a permanently-broken collector still returns a response.
     *
     * @return true if the collector is initialized when this returns,
     *         false if the wait timed out (caller still emits status, just
     *         with vehicle fields absent and vehicleDataReady=false).
     */
    private boolean waitForVehicleDataReady(long maxWaitMs) {
        try {
            at.greenchili.surfmate.byd.BydDataCollector collector =
                at.greenchili.surfmate.byd.BydDataCollector.getInstance();
            if (collector.isInitialized()) {
                return true;
            }
            long deadline = System.currentTimeMillis() + maxWaitMs;
            while (System.currentTimeMillis() < deadline) {
                Thread.sleep(50);
                if (collector.isInitialized()) {
                    return true;
                }
            }
            return false;
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            return false;
        } catch (Exception e) {
            return false;
        }
    }

    /** Darf die laufende Anfrage gepackte Dateien bekommen? (GzipAntwort) */
    private final ThreadLocal<Boolean> gzipFuerAnfrage = ThreadLocal.withInitial(() -> false);

    /**
     * Serves static files from WEB_ROOT with streaming for large files.
     */
    private boolean serveStaticFile(OutputStream out, String relativePath) {
        return serveStaticFile(out, relativePath, null);
    }

    private boolean serveStaticFile(OutputStream out, String relativePath, String ifNoneMatch) {
        if (relativePath.contains("..")) {
            return false;
        }

        // Catalogs are versioned with the APK. Prefer the bundled bytes over
        // /data/user_de/0/com.android.shell/surfmate so a stale extraction from the previous app version
        // can never hide a new or corrected translation.
        if (relativePath.startsWith("i18n/")
                && relativePath.endsWith(".json")
                && serveAssetFallback(out, relativePath, ifNoneMatch)) {
            return true;
        }

        File file = new File(WEB_ROOT, relativePath);
        if (!file.exists() || !file.isFile()) {
            // Fall back to the persistent models cache for GLBs that were downloaded
            // at runtime. The bundled default (seagull.glb) lives in WEB_ROOT; everything
            // else is fetched on demand into ModelsApiHandler.MODELS_DIR.
            if (relativePath.startsWith("shared/models/") && relativePath.endsWith(".glb")) {
                String fileName = relativePath.substring("shared/models/".length());
                File cached = ModelsApiHandler.cachedModelFile(fileName);
                if (cached != null) {
                    file = cached;
                } else {
                    return serveAssetFallback(out, relativePath, ifNoneMatch);
                }
            } else {
                return serveAssetFallback(out, relativePath, ifNoneMatch);
            }
        }
        
        try (FileInputStream fis = new FileInputStream(file)) {
            String contentType = getContentType(relativePath);
            
            // HTML pages must always revalidate so the user gets the latest UI logic.
            // The service worker and PWA manifest also need to bypass cache —
            // a stuck-cached SW means the user can't pick up notification fixes
            // without a manual unregister.
            //
            // Other static assets (JS/CSS/fonts/images) ship inside the APK, so they only
            // change on an app update — but they DO change then, and the old policy
            // ("public, max-age=86400", no validator) meant the browser could not find that
            // out for a day, which is what made a freshly-deployed /shared/app-shell.js
            // appear only intermittently.
            //
            // The ETag below only helps EXTERNAL clients. The in-app WebView proxies every
            // 127.0.0.1:8180 request through WebViewFragment.shouldInterceptRequest, which
            // strips If-None-Match (a 304 there returns to WebView as an empty 200 and breaks
            // <video>) — so in-app there is no 304 to soften a short max-age, and every expiry
            // re-downloads the full body. 1h is the compromise: it bounds that re-download to
            // hourly instead of the 5 minutes an aggressive revalidation window cost, while
            // cutting the stale-after-update window from a day to an hour. Use a ?v= bump when
            // an asset change has to land immediately in-app.
            String cacheControl;
            String fileName = new File(relativePath).getName();
            if (relativePath.endsWith(".html")
                    || fileName.equals("sw.js")
                    || fileName.equals("manifest.json")) {
                cacheControl = "no-store, no-cache, must-revalidate, max-age=0";
            } else {
                cacheControl = "public, max-age=3600, must-revalidate";
            }

            // Validator over (mtime, size). Both change when the APK reinstalls an asset,
            // and neither requires reading the file to compute.
            boolean gepackt = gzipFuerAnfrage.get() && GzipAntwort.lohnt(relativePath, file.length());
            String etag = GzipAntwort.etag("\"" + Long.toHexString(file.lastModified())
                    + "-" + Long.toHexString(file.length()) + "\"", gepackt);
            if (ifNoneMatch != null && etag.equals(ifNoneMatch.trim())) {
                out.write(("HTTP/1.1 304 Not Modified\r\n"
                        + "ETag: " + etag + "\r\n"
                        + "Cache-Control: " + cacheControl + "\r\n"
                        + "Connection: close\r\n\r\n").getBytes());
                out.flush();
                return true;
            }

            byte[] gz = gepackt ? GzipAntwort.packe(fis) : null;
            StringBuilder headers = new StringBuilder();
            headers.append("HTTP/1.1 200 OK\r\n")
                   .append("Content-Type: ").append(contentType).append("\r\n")
                   .append("Content-Length: ").append(gz != null ? gz.length : file.length()).append("\r\n")
                   .append(gz != null ? "Content-Encoding: gzip\r\n" : "")
                   .append("Vary: Accept-Encoding\r\n")
                   .append("ETag: ").append(etag).append("\r\n")
                   .append("Cache-Control: ").append(cacheControl).append("\r\n");
            if (relativePath.endsWith(".html")) {
                headers.append("Pragma: no-cache\r\n")
                       .append("Expires: 0\r\n");
            }
            headers.append("Connection: close\r\n\r\n");
            out.write(headers.toString().getBytes());
            
            if (gz != null) out.write(gz);
            // Stream in 16KB chunks (gepackt: fis ist schon gelesen)
            byte[] buffer = new byte[16384];
            int count;
            while ((count = fis.read(buffer)) != -1) {
                out.write(buffer, 0, count);
            }
            out.flush();
            
            CameraDaemon.log("Served static: " + relativePath + " (" + file.length() + " bytes)");
            return true;
            
        } catch (Exception e) {
            CameraDaemon.log("Static file error: " + relativePath + " - " + e.getMessage());
            return false;
        }
    }

    /**
     * Stable validator for APK assets. Hashing the contents avoids treating a
     * same-length translation edit as unchanged across app versions.
     */
    static String assetContentEtag(byte[] data) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(data);
            StringBuilder hex = new StringBuilder(digest.length * 2 + 2);
            hex.append('"');
            for (byte value : digest) {
                hex.append(String.format(java.util.Locale.ROOT, "%02x", value & 0xff));
            }
            return hex.append('"').toString();
        } catch (Exception impossible) {
            return "\"" + Integer.toHexString(java.util.Arrays.hashCode(data)) + "\"";
        }
    }

    /**
     * APK asset fallback for web catalogs. Phone installs may not be able to
     * create /data/user_de/0/com.android.shell/surfmate/web, and a running daemon may still have files
     * extracted by an older app version.
     */
    private boolean serveAssetFallback(OutputStream out, String relativePath, String ifNoneMatch) {
        if (relativePath == null
                || !relativePath.startsWith("i18n/")
                || !relativePath.endsWith(".json")) {
            return false;
        }
        String file = relativePath.substring("i18n/".length());
        String requested = file.substring(0, file.length() - ".json".length());
        if (!LocaleManager.isSupported(requested)) return false;

        // 0.1.20: APK-AssetManager (im Daemon gibt es keinen init()-Context)
        android.content.res.AssetManager assets = at.greenchili.surfmate.daemon.DaemonBootstrap.apkAssets();
        if (assets == null) return false;
        try (InputStream in = assets.open(
                "web/i18n/" + requested + ".json")) {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int count;
            while ((count = in.read(buffer)) != -1) {
                bytes.write(buffer, 0, count);
            }
            byte[] data = bytes.toByteArray();
            String cacheControl = "public, max-age=3600, must-revalidate";
            boolean gepackt = gzipFuerAnfrage.get() && GzipAntwort.lohnt(relativePath, data.length);
            String etag = GzipAntwort.etag(assetContentEtag(data), gepackt);
            if (ifNoneMatch != null && etag.equals(ifNoneMatch.trim())) {
                out.write(("HTTP/1.1 304 Not Modified\r\n"
                        + "ETag: " + etag + "\r\n"
                        + "Cache-Control: " + cacheControl + "\r\n"
                        + "Connection: close\r\n\r\n").getBytes("UTF-8"));
                out.flush();
                return true;
            }
            if (gepackt) data = GzipAntwort.packe(new java.io.ByteArrayInputStream(data));
            String headers = "HTTP/1.1 200 OK\r\n"
                    + "Content-Type: application/json; charset=utf-8\r\n"
                    + (gepackt ? "Content-Encoding: gzip\r\n" : "")
                    + "Vary: Accept-Encoding\r\n"
                    + "Content-Length: " + data.length + "\r\n"
                    + "ETag: " + etag + "\r\n"
                    + "Cache-Control: " + cacheControl + "\r\n"
                    + "Connection: close\r\n\r\n";
            out.write(headers.getBytes("UTF-8"));
            out.write(data);
            out.flush();
            return true;
        } catch (Exception e) {
            CameraDaemon.log("Asset catalog error: " + relativePath
                    + " - " + e.getMessage());
            return false;
        }
    }
    
    private String getContentType(String path) {
        if (path.endsWith(".html")) return "text/html; charset=utf-8";
        if (path.endsWith(".css")) return "text/css; charset=utf-8";
        if (path.endsWith(".js")) return "application/javascript; charset=utf-8";
        if (path.endsWith(".json")) return "application/json";
        if (path.endsWith(".wasm")) return "application/wasm";
        if (path.endsWith(".png")) return "image/png";
        if (path.endsWith(".jpg") || path.endsWith(".jpeg")) return "image/jpeg";
        if (path.endsWith(".webp")) return "image/webp";
        if (path.endsWith(".svg")) return "image/svg+xml";
        if (path.endsWith(".ico")) return "image/x-icon";
        if (path.endsWith(".glb")) return "model/gltf-binary";
        if (path.endsWith(".gltf")) return "model/gltf+json";
        return "application/octet-stream";
    }

    // ==================== WEBSOCKET STREAMING ====================
    
    private static final String WS_MAGIC = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11";
    
    /**
     * Handles WebSocket upgrade on /ws path for single-port streaming.
     */
    private void handleWebSocketUpgrade(
            Socket client, String websocketKey, boolean broadwayDecoder) {
        try {
            CameraDaemon.log("WebSocket upgrade requested");
            
            String acceptKey = computeWebSocketAccept(websocketKey);
            
            OutputStream out = client.getOutputStream();
            String response = "HTTP/1.1 101 Switching Protocols\r\n" +
                            "Upgrade: websocket\r\n" +
                            "Connection: Upgrade\r\n" +
                            "Sec-WebSocket-Accept: " + acceptKey + "\r\n\r\n";
            out.write(response.getBytes());
            out.flush();
            
            CameraDaemon.log("WebSocket handshake complete");
            streamH264ToWebSocket(client, broadwayDecoder);
            
        } catch (Exception e) {
            CameraDaemon.log("WebSocket upgrade error: " + e.getMessage());
        }
    }
    
    private String computeWebSocketAccept(String key) throws Exception {
        String concat = key + WS_MAGIC;
        MessageDigest sha1 = MessageDigest.getInstance("SHA-1");
        byte[] hash = sha1.digest(concat.getBytes("UTF-8"));
        return Base64.encodeToString(hash, Base64.NO_WRAP);
    }

    /**
     * SOTA: Streams H.264 frames over WebSocket with zero-restart attach.
     *
     * Instead of force-restarting the encoder on every client connect (which causes
     * a 700ms gap and corrupt first frames), we:
     * 1. Reuse the existing encoder if streaming is already enabled
     * 2. Request an IDR keyframe via MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME
     * 3. Send cached SPS/PPS immediately so the decoder can initialize
     * 4. Wait for the IDR to arrive before sending P-frames
     *
     * This gives instant stream start with no encoder restart, no frame corruption,
     * and no broken pipe from the client timing out during restart.
     */
    private void streamH264ToWebSocket(Socket client, boolean broadwayDecoder) {
        CameraDaemon.log("Starting H.264 WebSocket stream");
        final long cameraStartEpoch = CameraDaemon.captureCameraStartEpoch();
        
        final BlockingQueue<byte[]> frameQueue = new ArrayBlockingQueue<>(60);
        final boolean[] running = {true};
        
        try {
            client.setSoTimeout(0);
            client.setTcpNoDelay(true);
            client.setSendBufferSize(256 * 1024);
            final OutputStream out = new java.io.BufferedOutputStream(
                client.getOutputStream(), 128 * 1024);
            
            at.greenchili.surfmate.surveillance.GpuSurveillancePipeline pipeline = CameraDaemon.getGpuPipeline();
            if (pipeline == null) {
                CameraDaemon.log("WS: Pipeline not available");
                sendWebSocketClose(out, 1011, "Pipeline not available");
                return;
            }
            
            // Auto-start pipeline if needed
            if (!pipeline.isRunning()) {
                CameraDaemon.log("WS: Auto-starting pipeline");
                // The socket can disappear, or stream initialization can fail,
                // after the camera has started but before WebSocketStreamServer
                // owns the lifecycle. Arm the same generation-pinned,
                // exhaustive owner audit used by the HTTP Live View paths so
                // that partial startup cannot strand a legacy camera/GPU lane.
                StreamingApiHandler.armLiveViewOrphanWatchdog(pipeline);
                pipeline.start(false, cameraStartEpoch);
                Thread.sleep(500);
            }
            
            final boolean diLink5 =
                    at.greenchili.surfmate.camera.dilink5.DiLink5Platform.isEnabled();
            final boolean diLink5Broadway = diLink5 && broadwayDecoder;
            GpuPipelineConfig.StreamingQuality q =
                    StreamingApiHandler.effectiveStreamingQuality(broadwayDecoder);
            
            // SOTA: Reuse existing encoder if streaming is already enabled at same quality.
            // Only restart if not enabled or quality changed.
            boolean needsRestart = !pipeline.isStreamingEnabled();
            
            // Check if quality changed — need restart for new resolution
            if (!needsRestart && pipeline.isStreamingEnabled()) {
                HardwareEventRecorderGpu existingEncoder = pipeline.getStreamEncoder();
                if (existingEncoder != null) {
                    // Compare current encoder resolution with requested quality
                    at.greenchili.surfmate.streaming.GpuStreamScaler scaler = pipeline.getStreamScaler();
                    if (scaler != null) {
                        int currentWidth = scaler.getWidth();
                        int currentHeight = scaler.getHeight();
                        int expectedHeight = q.height;
                        if (diLink5) {
                            expectedHeight = at.greenchili.surfmate.camera.PassiveApaGeometry
                                    .heightForWidth(q.width);
                        }
                        boolean profileChanged =
                                currentWidth != q.width || currentHeight != expectedHeight;
                        if (diLink5Broadway) {
                            profileChanged = profileChanged
                                    || existingEncoder.getFps() != q.fps
                                    || existingEncoder.getBitrate() != q.bitrate;
                        }
                        if (profileChanged) {
                            CameraDaemon.log("WS: Quality changed ("
                                + currentWidth + "x" + currentHeight
                                + "@" + existingEncoder.getFps()
                                + " → " + q.width + "x" + expectedHeight
                                + "@" + q.fps + ") — restarting encoder");
                            needsRestart = true;
                            pipeline.disableStreaming();
                            Thread.sleep(200);
                        }
                    }
                }
            }
            
            if (needsRestart) {
                CameraDaemon.log("WS: Enabling streaming - " + q.displayName);
                pipeline.enableStreaming(q.width, q.height, q.fps, q.bitrate);
                Thread.sleep(500);
            } else {
                CameraDaemon.log("WS: Reusing existing stream encoder (no restart)");
            }

            // Read intent only after a fresh scaler is ready. A user can
            // select Front/All while this reconnect waits for initialization;
            // a pre-restart DVR snapshot must not override that newer choice.
            int savedViewMode = StreamingApiHandler.getLastDesiredViewMode();
            if (savedViewMode < 0) {
                int scalerView = pipeline.getStreamViewMode();
                savedViewMode = scalerView >= 0 ? scalerView : 0;
            }
            
            // Apply the saved view mode — EXCEPT view 6 (OEM Dashcam), which must wait
            // until the OEM re-route below actually succeeds. Setting uViewMode=6 while
            // uOemActive is still 0 makes the shader fall through its OEM early-return
            // into the AVM mosaic branch — the "DVR view shows the 4-pano mosaic" bug
            // described in the block below. For view 6 we leave the scaler on its
            // previous view until the bind lands, then set it in the routed branch.
            if (savedViewMode > 0 && savedViewMode != 6) {
                pipeline.setStreamViewMode(savedViewMode);
                CameraDaemon.log("WS: View mode " + savedViewMode);
            }

            // View 6 = OEM Dashcam. The HTTP /api/stream/view/6 path attaches
            // the OEM encoder as the WS stream source via
            // attachExternalStreamCallback. But after an idle-shutdown +
            // reconnect (mobile browser is most common: backgrounding the
            // tab kills the WS, idle timer disables streaming, scaler is
            // freshly built on this WS open), the new scaler has NO OEM binding.
            // HISTORICALLY the block above set uViewMode=6 unconditionally, so with
            // uOemActive==0 the shader fell through its OEM early-return into the
            // legacy 4-pano mosaic branch (uApaMode>1.5 catches it via the else-if
            // chain) — symptom: DVR view showed the 4-pano mosaic instead of the OEM
            // dashcam. The view-6 set is deferred until the OEM producer has
            // published its first transform, so the scaler only enters the OEM
            // branch with a valid frame; until then it keeps the prior view.
            // Re-route here so the WS source switches back to the OEM
            // encoder if the user's saved view is 6.
            if (savedViewMode == 6) {
                boolean rerouted = false;
                boolean viewActivated = false;
                if (StreamingApiHandler.getLastDesiredViewMode() == 6) {
                    rerouted = CameraDaemon.routeStreamToOemDashcam();
                    if (StreamingApiHandler.getLastDesiredViewMode() == 6) {
                        viewActivated = rerouted && pipeline.activateOemStreamViewWhenReady();
                    }
                }
                // A newer HTTP selection may have arrived while OEM was
                // binding. Undo the source bind before the first OEM frame
                // can promote this stale reconnect back to view 6.
                if (StreamingApiHandler.getLastDesiredViewMode() != 6) {
                    int latestViewMode = StreamingApiHandler.getLastDesiredViewMode();
                    pipeline.reattachOwnStreamCallback();
                    if (latestViewMode >= 0) {
                        pipeline.setStreamViewMode(latestViewMode);
                    }
                    rerouted = false;
                    viewActivated = false;
                }
                CameraDaemon.log("WS: View 6 OEM re-route "
                    + (rerouted ? (viewActivated ? "ok" : "waiting for first OEM frame")
                        : "skipped (OEM not ready)"));
                if (viewActivated) {
                    CameraDaemon.log("WS: View mode 6 (OEM Dashcam)");
                }
                // OEM not ready (cold-boot first-WS-open race) — kick the
                // lifecycle so it warms up; the next WS reconnect /
                // /api/stream/view/6 poll will catch the route.
                if (!rerouted) {
                    try {
                        at.greenchili.surfmate.server.OemDashcamApiHandler.scheduleLifecycleRecalc();
                    } catch (Throwable ignored) {}
                }
            }
            
            // Stream callback with congestion control
            final java.util.concurrent.atomic.AtomicBoolean headersReceived =
                new java.util.concurrent.atomic.AtomicBoolean(false);
            final java.util.concurrent.atomic.AtomicBoolean gotKeyframe =
                new java.util.concurrent.atomic.AtomicBoolean(false);
            HardwareEventRecorderGpu.StreamCallback callback = new HardwareEventRecorderGpu.StreamCallback() {
                @Override
                public void onSpsPps(ByteBuffer sps, ByteBuffer pps) {
                    int spsSize = sps.remaining();
                    int ppsSize = pps.remaining();
                    byte[] combined = new byte[spsSize + ppsSize];
                    sps.get(combined, 0, spsSize);
                    pps.get(combined, spsSize, ppsSize);
                    frameQueue.offer(combined);
                    gotKeyframe.set(false);
                    headersReceived.set(true);
                    CameraDaemon.log("WS: Queued SPS/PPS (" + combined.length + " bytes)");
                }
                
                @Override
                public void onH264Packet(ByteBuffer data, android.media.MediaCodec.BufferInfo info) {
                    // Do not open the packet gate on SPS/PPS alone. A
                    // late-joining client must receive headers followed by a
                    // real IDR; otherwise the first P-frame references a
                    // picture it never decoded.
                    if (!headersReceived.get() || !gotKeyframe.get()) {
                        boolean isKeyframe = (info.flags & android.media.MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0;
                        if (!headersReceived.get() || !isKeyframe) return;
                        gotKeyframe.set(true);
                    }
                    
                    if (frameQueue.remainingCapacity() > 0) {
                        byte[] frame = new byte[info.size];
                        data.position(info.offset);
                        data.get(frame);
                        frameQueue.offer(frame);
                    }
                    // If queue is full, drop frame (congestion control)
                }
            };

            at.greenchili.surfmate.surveillance.GpuSurveillancePipeline
                    .ExternalStreamClientSubscription subscription =
                pipeline.registerExternalStreamClient(callback);
            if (subscription == null) {
                CameraDaemon.log("WS: Stream encoder was retired during subscription");
                sendWebSocketClose(out, 1013, "Stream restarting");
                return;
            }
            HardwareEventRecorderGpu encoder = subscription.getEncoder();
            encoder.requestSyncFrame();
            CameraDaemon.log("WS: Stream callback registered; IDR keyframe requested");
            
            long lastFrameTime = System.currentTimeMillis();
            int frameCount = 0;
            
            try {
                while (running[0] && !client.isClosed()) {
                    byte[] frame = frameQueue.poll(5, TimeUnit.SECONDS);
                    
                    if (frame != null) {
                        try {
                            // Log first few frames for debugging
                            if (frameCount < 5) {
                                CameraDaemon.log("WS: Frame " + frameCount + " size=" + frame.length + " bytes");
                            }
                            sendWebSocketBinaryFrame(out, frame);
                            lastFrameTime = System.currentTimeMillis();
                            frameCount++;
                            
                            if (frameCount % 300 == 0) {
                                CameraDaemon.log("WS: Sent " + frameCount + " frames");
                            }
                        } catch (java.net.SocketException e) {
                            CameraDaemon.log("WS: Client disconnected (" + e.getMessage() + ")");
                            break;
                        } catch (java.io.IOException e) {
                            CameraDaemon.log("WS: Write error (" + e.getMessage() + ")");
                            break;
                        }
                    } else {
                        // No frame for 5 seconds — send ping to keep alive
                        try {
                            out.write(new byte[]{(byte)0x89, 0x00});
                            out.flush();
                        } catch (Exception e) {
                            CameraDaemon.log("WS: Ping failed, client gone");
                            break;
                        }
                        
                        if (System.currentTimeMillis() - lastFrameTime > 60000) {
                            CameraDaemon.log("WS: Idle timeout (60s) - closing");
                            break;
                        }
                    }
                }
            } finally {
                pipeline.unregisterExternalStreamClient(subscription);
            }
            CameraDaemon.log("WS: Stream ended (" + frameCount + " frames sent)");
            
        } catch (Exception e) {
            CameraDaemon.log("WS stream error: " + e.getMessage());
        } finally {
            try { client.close(); } catch (Exception e) {}
        }
    }

    /**
     * SOTA: Send binary data as WebSocket frame(s) with fragmentation for large frames.
     * Frames larger than MAX_WS_FRAME_SIZE are split into continuation frames
     * to prevent TCP buffer overflow on constrained networks (BYD WiFi AP).
     */
    private static final int MAX_WS_FRAME_SIZE = 32768;  // 32KB per WebSocket frame
    
    private void sendWebSocketBinaryFrame(OutputStream out, byte[] data) throws Exception {
        if (data.length <= MAX_WS_FRAME_SIZE) {
            // Small frame — send as single message
            sendWebSocketRawFrame(out, data, 0, data.length, 0x82, true);
        } else {
            // Large frame — fragment into continuation frames
            int offset = 0;
            boolean first = true;
            while (offset < data.length) {
                int chunkSize = Math.min(MAX_WS_FRAME_SIZE, data.length - offset);
                boolean last = (offset + chunkSize >= data.length);
                int opcode = first ? 0x02 : 0x00;  // binary for first, continuation for rest
                sendWebSocketRawFrame(out, data, offset, chunkSize, opcode, last);
                offset += chunkSize;
                first = false;
            }
        }
        out.flush();
    }
    
    private void sendWebSocketRawFrame(OutputStream out, byte[] data, int offset, int len, 
                                        int opcode, boolean fin) throws Exception {
        int firstByte = (fin ? 0x80 : 0x00) | opcode;
        out.write(firstByte);
        
        if (len <= 125) {
            out.write(len);
        } else if (len <= 65535) {
            out.write(126);
            out.write((len >> 8) & 0xFF);
            out.write(len & 0xFF);
        } else {
            out.write(127);
            for (int i = 7; i >= 0; i--) {
                out.write((int) ((len >> (8 * i)) & 0xFF));
            }
        }
        
        out.write(data, offset, len);
    }
    
    private void sendWebSocketClose(OutputStream out, int code, String reason) {
        try {
            byte[] reasonBytes = reason.getBytes("UTF-8");
            int len = 2 + reasonBytes.length;
            
            out.write(0x88);  // FIN + close opcode
            out.write(len);
            out.write((code >> 8) & 0xFF);
            out.write(code & 0xFF);
            out.write(reasonBytes);
            out.flush();
        } catch (Exception e) {
            // Ignore
        }
    }
    
    // ==================== STATIC ACCESSORS (for backward compatibility) ====================
    
    /**
     * Loads persisted settings. Delegates to QualitySettingsApiHandler.
     */
    public static void loadPersistedSettings() {
        QualitySettingsApiHandler.loadPersistedSettings();
    }
    
    // Getters delegate to handlers
    public static String getRecordingQuality() { return QualitySettingsApiHandler.getRecordingQuality(); }
    public static String getStreamingQuality() { return StreamingApiHandler.getStreamingQuality(); }
    public static String getRecordingBitrate() { return QualitySettingsApiHandler.getRecordingBitrate(); }
    public static String getRecordingCodec() { return QualitySettingsApiHandler.getRecordingCodec(); }
    
    // Setters delegate to handlers
    public static void setRecordingQuality(String quality) { QualitySettingsApiHandler.setRecordingQuality(quality); }
    public static void setStreamingQuality(String quality) { StreamingApiHandler.setStreamingQuality(quality); }
    public static void setRecordingBitrate(String bitrate) { QualitySettingsApiHandler.setRecordingBitrate(bitrate); }
    public static void setRecordingCodec(String codec) { QualitySettingsApiHandler.setRecordingCodec(codec); }
    
    // Static setters for IPC server
    public static void setRecordingBitrateStatic(String bitrate) { QualitySettingsApiHandler.setRecordingBitrateStatic(bitrate); }
    public static void setRecordingCodecStatic(String codec) { QualitySettingsApiHandler.setRecordingCodecStatic(codec); }
    public static void persistSettingsStatic() { QualitySettingsApiHandler.persistSettings(); }
}
