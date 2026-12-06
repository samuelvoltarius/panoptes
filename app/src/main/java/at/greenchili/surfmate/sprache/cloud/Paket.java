package at.greenchili.surfmate.sprache.cloud;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/** Kleine reine Helfer: WAV-Kopf um PCM legen, multipart/form-data bauen, Hex lesen. */
final class Paket {

    private Paket() {}

    /** 44-Byte-WAV-Kopf (PCM 16 Bit mono) vor die Rohdaten. */
    static byte[] wav(byte[] pcm, int rate) {
        int daten = pcm.length;
        byte[] w = new byte[44 + daten];
        schreibe(w, 0, "RIFF");
        le32(w, 4, 36 + daten);
        schreibe(w, 8, "WAVE");
        schreibe(w, 12, "fmt ");
        le32(w, 16, 16);
        le16(w, 20, 1);          // PCM
        le16(w, 22, 1);          // mono
        le32(w, 24, rate);
        le32(w, 28, rate * 2);   // Bytes je Sekunde
        le16(w, 32, 2);          // Block
        le16(w, 34, 16);         // Bit
        schreibe(w, 36, "data");
        le32(w, 40, daten);
        System.arraycopy(pcm, 0, w, 44, daten);
        return w;
    }

    private static void schreibe(byte[] w, int at, String s) {
        byte[] b = s.getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(b, 0, w, at, b.length);
    }

    private static void le16(byte[] w, int at, int v) {
        w[at] = (byte) v;
        w[at + 1] = (byte) (v >> 8);
    }

    private static void le32(byte[] w, int at, int v) {
        le16(w, at, v);
        le16(w, at + 2, v >> 16);
    }

    /** multipart/form-data mit Textfeldern und einer Datei. */
    static final class Formular {
        final String grenze = "----panoptes" + UUID.randomUUID().toString().replace("-", "");
        private final Map<String, String> felder = new LinkedHashMap<>();
        private String dateiFeld, dateiName, dateiTyp;
        private byte[] datei;

        Formular feld(String name, String wert) {
            felder.put(name, wert);
            return this;
        }

        Formular datei(String feld, String name, String typ, byte[] daten) {
            dateiFeld = feld;
            dateiName = name;
            dateiTyp = typ;
            datei = daten;
            return this;
        }

        String typ() {
            return "multipart/form-data; boundary=" + grenze;
        }

        byte[] bytes() {
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            for (Map.Entry<String, String> e : felder.entrySet()) {
                text(b, "--" + grenze + "\r\nContent-Disposition: form-data; name=\"" + e.getKey() + "\"\r\n\r\n"
                        + e.getValue() + "\r\n");
            }
            if (datei != null) {
                text(b, "--" + grenze + "\r\nContent-Disposition: form-data; name=\"" + dateiFeld + "\"; filename=\""
                        + dateiName + "\"\r\nContent-Type: " + dateiTyp + "\r\n\r\n");
                b.write(datei, 0, datei.length);
                text(b, "\r\n");
            }
            text(b, "--" + grenze + "--\r\n");
            return b.toByteArray();
        }

        private static void text(ByteArrayOutputStream b, String s) {
            byte[] x = s.getBytes(StandardCharsets.UTF_8);
            b.write(x, 0, x.length);
        }
    }

    /** Hex-Zeichenkette zu Bytes; null bei ungültiger Eingabe. */
    static byte[] hex(String s) {
        if (s == null || (s.length() & 1) != 0) return null;
        byte[] b = new byte[s.length() / 2];
        for (int i = 0; i < b.length; i++) {
            int hi = Character.digit(s.charAt(2 * i), 16), lo = Character.digit(s.charAt(2 * i + 1), 16);
            if (hi < 0 || lo < 0) return null;
            b[i] = (byte) ((hi << 4) | lo);
        }
        return b;
    }
}
