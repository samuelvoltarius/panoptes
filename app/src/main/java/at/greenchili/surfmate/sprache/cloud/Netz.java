package at.greenchili.surfmate.sprache.cloud;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Map;

/** Ein POST an einen Anbieter. Im Test nachgebaut, damit kein Ton und kein Schlüssel ins Netz geht. */
public interface Netz {

    final class Antwort {
        public final int status;
        public final byte[] daten;

        public Antwort(int status, byte[] daten) {
            this.status = status;
            this.daten = daten == null ? new byte[0] : daten;
        }

        public String text() {
            return new String(daten, java.nio.charset.StandardCharsets.UTF_8);
        }
    }

    Antwort post(String url, Map<String, String> kopf, byte[] rumpf) throws IOException;

    /** GET (Modell-Listen). Ohne eigene Umsetzung: nicht unterstützt. */
    default Antwort get(String url, Map<String, String> kopf) throws IOException {
        throw new IOException("kein get");
    }

    /** Echter Weg über HttpURLConnection, nur HTTPS, feste Zeitgrenzen, Antwort höchstens 8 MB. */
    final class Echt implements Netz {
        static final int VERBINDEN_MS = 5_000;
        static final int LESEN_MS = 20_000;
        static final int MAX_ANTWORT = 8 * 1024 * 1024;

        @Override
        public Antwort post(String url, Map<String, String> kopf, byte[] rumpf) throws IOException {
            return rufe("POST", url, kopf, rumpf);
        }

        @Override
        public Antwort get(String url, Map<String, String> kopf) throws IOException {
            return rufe("GET", url, kopf, null);
        }

        private Antwort rufe(String methode, String url, Map<String, String> kopf, byte[] rumpf) throws IOException {
            if (url == null || !url.startsWith("https://")) throw new IOException("nur https");
            HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
            try {
                c.setConnectTimeout(VERBINDEN_MS);
                c.setReadTimeout(LESEN_MS);
                c.setInstanceFollowRedirects(false);
                c.setRequestMethod(methode);
                for (Map.Entry<String, String> e : kopf.entrySet()) c.setRequestProperty(e.getKey(), e.getValue());
                if (rumpf != null) {
                    c.setDoOutput(true);
                    c.setFixedLengthStreamingMode(rumpf.length);
                    try (OutputStream o = c.getOutputStream()) {
                        o.write(rumpf);
                    }
                }
                int status = c.getResponseCode();
                InputStream s = status < 400 ? c.getInputStream() : c.getErrorStream();
                if (s == null) return new Antwort(status, new byte[0]);
                try (InputStream in = s) {
                    ByteArrayOutputStream b = new ByteArrayOutputStream();
                    byte[] puffer = new byte[8192];
                    for (int n; (n = in.read(puffer)) > 0; ) {
                        if (b.size() + n > MAX_ANTWORT) throw new IOException("antwort zu gross");
                        b.write(puffer, 0, n);
                    }
                    return new Antwort(status, b.toByteArray());
                }
            } finally {
                c.disconnect();
            }
        }
    }
}
