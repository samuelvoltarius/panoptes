package at.greenchili.surfmate.byd.cloud;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.util.Locale;

/**
 * 0.1.43.25: offizielles Fahrzeugbild aus der BYD-Cloud ({@code cfPic.picMainUrl} in Fahrzeugliste bzw. Latest Config).
 * Wird einmal geladen und nur im Datenordner des Autos zwischengespeichert, nie in Assets oder Releases; nur für die
 * private Anzeige (Handy-App, Startkarte) über {@link #API_PFAD}.
 *
 * <p>Sicherheit: nur {@code https}, nur Hosts unter {@code byd.auto}, keine Weiterleitung, höchstens
 * {@link #MAX_BYTES}, nur PNG/JPEG/WebP (geprüft am Dateikopf, nicht am Content-Type).
 */
public final class FahrzeugBild {

    private FahrzeugBild() {}

    public static final String API_PFAD = "/api/vehicle/fahrzeugbild";
    public static final int MAX_BYTES = 3 * 1024 * 1024;
    static final int ZEIT_MS = 10_000;

    /** Erlaubte Bild-Adresse: https, Host {@code byd.auto} oder darunter, ohne Benutzerteil, höchstens 512 Zeichen. */
    public static boolean urlErlaubt(String url) {
        if (url == null || url.isEmpty() || url.length() > 512) return false;
        try {
            URI u = new URI(url);
            if (!"https".equalsIgnoreCase(u.getScheme())) return false;
            if (u.getRawUserInfo() != null) return false;
            String host = u.getHost();
            if (host == null) return false;
            host = host.toLowerCase(Locale.ROOT);
            if (!(host.equals("byd.auto") || host.endsWith(".byd.auto"))) return false;
            int port = u.getPort();
            return port == -1 || port == 443;
        } catch (Exception e) {
            return false;
        }
    }

    /** Bildart aus den ersten Bytes: image/png, image/jpeg, image/webp oder null. */
    public static String bildArt(byte[] b) {
        if (b == null || b.length < 12) return null;
        if ((b[0] & 0xff) == 0x89 && b[1] == 'P' && b[2] == 'N' && b[3] == 'G') return "image/png";
        if ((b[0] & 0xff) == 0xFF && (b[1] & 0xff) == 0xD8 && (b[2] & 0xff) == 0xFF) return "image/jpeg";
        if (b[0] == 'R' && b[1] == 'I' && b[2] == 'F' && b[3] == 'F'
                && b[8] == 'W' && b[9] == 'E' && b[10] == 'B' && b[11] == 'P') return "image/webp";
        return null;
    }

    /** Lädt das Bild (ohne Weiterleitung). Wirft bei Fehler, falscher Adresse, Übergröße oder fremdem Inhalt. */
    public static byte[] laden(String url) throws IOException {
        if (!urlErlaubt(url)) throw new IOException("Bildadresse nicht erlaubt");
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        try {
            c.setInstanceFollowRedirects(false);
            c.setConnectTimeout(ZEIT_MS);
            c.setReadTimeout(ZEIT_MS);
            c.setRequestProperty("User-Agent", "Panoptes");
            int code = c.getResponseCode();
            if (code != 200) throw new IOException("Bild: HTTP " + code);
            long laenge = c.getContentLengthLong();
            if (laenge > MAX_BYTES) throw new IOException("Bild zu groß");
            try (InputStream in = c.getInputStream()) {
                byte[] daten = lesenBegrenzt(in, MAX_BYTES);
                if (bildArt(daten) == null) throw new IOException("Kein Bild");
                return daten;
            }
        } finally {
            c.disconnect();
        }
    }

    static byte[] lesenBegrenzt(InputStream in, int max) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] puffer = new byte[16 * 1024];
        int n;
        while ((n = in.read(puffer)) > 0) {
            if (out.size() + n > max) throw new IOException("Bild zu groß");
            out.write(puffer, 0, n);
        }
        return out.toByteArray();
    }
}
