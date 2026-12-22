package at.greenchili.surfmate.server;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Locale;
import java.util.zip.GZIPOutputStream;

/**
 * 0.1.43.47: Seiten, Skripte und Sprachkataloge gepackt ausliefern, aber nur an Geräte von außen (Tailscale, Tunnel).
 * Im Auto selbst (Loopback ohne Weiterleitung) bleibt alles ungepackt: Die Weiterleitung in WebViewFragment merkt sich
 * Dateien nur mit bekannter Content-Length. Die Panoptes-Brücke packt selbst.
 */
final class GzipAntwort {
    static final long MAX_ROH = 4L * 1024 * 1024;
    private static final int MIN_ROH = 1024;

    private GzipAntwort() {}

    static boolean erlaubt(String acceptEncoding, boolean vonAussen, boolean ueberBruecke) {
        return vonAussen && !ueberBruecke && verstehtGzip(acceptEncoding);
    }

    static boolean verstehtGzip(String acceptEncoding) {
        if (acceptEncoding == null) return false;
        for (String teil : acceptEncoding.toLowerCase(Locale.ROOT).split(",")) {
            String[] p = teil.trim().split(";");
            if (!p[0].trim().equals("gzip")) continue;
            for (int i = 1; i < p.length; i++) {
                if (p[i].trim().matches("q=0(\\.0*)?")) return false;
            }
            return true;
        }
        return false;
    }

    static boolean lohnt(String pfad, long laenge) {
        if (laenge < MIN_ROH || laenge > MAX_ROH) return false;
        return pfad.endsWith(".html") || pfad.endsWith(".js") || pfad.endsWith(".css")
                || pfad.endsWith(".json") || pfad.endsWith(".svg");
    }

    static byte[] packe(InputStream in) throws IOException {
        ByteArrayOutputStream aus = new ByteArrayOutputStream(64 * 1024);
        try (GZIPOutputStream gz = new GZIPOutputStream(aus, 8192)) {
            byte[] b = new byte[16384];
            int n;
            while ((n = in.read(b)) != -1) gz.write(b, 0, n);
        }
        return aus.toByteArray();
    }

    /** Eigene Kennung je Fassung, damit ein Zwischenspeicher gepackt und ungepackt nie verwechselt. */
    static String etag(String etag, boolean gepackt) {
        return gepackt && etag.endsWith("\"") ? etag.substring(0, etag.length() - 1) + "-gz\"" : etag;
    }
}
