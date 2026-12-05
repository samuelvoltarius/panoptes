package at.greenchili.surfmate.webcam;

import org.json.JSONObject;

/**
 * 0.1.43.30 USB-Webcam, Kern-Seite: hält genau EIN Bild (das neueste) und den Stand, den der App-Prozess meldet.
 *
 * <p>Warum im Kern? Der Kern (uid shell) darf kein USB öffnen; das tut der App-Prozess nach der Rückfrage zur
 * USB-Berechtigung. Er schickt Stand und – nur solange jemand zuschaut – Bilder an {@code POST /api/webcam/einspeisen}.
 * Web-Live und Brücke holen das Bild hier ab.
 *
 * <p>Sparsam: Bilder nur auf Nachfrage. Jeder Abruf von {@code /api/webcam/bild} hält die Nachfrage {@link #NACHFRAGE_MS}
 * offen; danach meldet die Antwort an den App-Prozess {@code gefragt:false}, er schließt die Kamera. Ohne Zuschauer
 * also keine Last. Ein Bild älter als {@link #BILD_FRISCH_MS} gilt nicht mehr als live. Speicher: höchstens ein Bild bis
 * {@link #MAX_BILD_BYTES}.
 */
public final class WebcamPuffer {

    public static final long NACHFRAGE_MS = 15_000L, BILD_FRISCH_MS = 3_000L, MELDUNG_FRISCH_MS = 30_000L;
    public static final int MAX_BILD_BYTES = 2 * 1024 * 1024;

    private static final WebcamPuffer EINER = new WebcamPuffer();

    public static WebcamPuffer get() { return EINER; }

    private byte[] bild;
    private long bildZeit, gefragtBis, meldungZeit;
    private int bilder;
    private JSONObject stand = new JSONObject();

    WebcamPuffer() {}

    /** Stand vom App-Prozess (ohne Bild). Nur bekannte Felder, Texte gekürzt. */
    public synchronized void melden(JSONObject s, long jetzt) {
        JSONObject n = new JSONObject();
        try {
            if (s != null) {
                n.put("zustand", kurz(s.optString("zustand", "unbekannt")));
                n.put("weg", kurz(s.optString("weg", "")));
                n.put("name", kurz(s.optString("name", "")));
                n.put("format", kurz(s.optString("format", "")));
                n.put("grund", kurz(s.optString("grund", "")));
                n.put("breite", Math.max(0, Math.min(8192, s.optInt("breite", 0))));
                n.put("hoehe", Math.max(0, Math.min(8192, s.optInt("hoehe", 0))));
                n.put("fps", Math.max(0, Math.min(120, s.optInt("fps", 0))));
                n.put("usbHost", s.optBoolean("usbHost", false));
                n.put("camera2Extern", s.optBoolean("camera2Extern", false));
            }
        } catch (Exception ignored) {
        }
        stand = n;
        meldungZeit = jetzt;
    }

    /** Bild vom App-Prozess; false, wenn leer, zu groß oder kein JPEG. */
    public synchronized boolean einspeisen(byte[] jpeg, long jetzt) {
        if (!istJpeg(jpeg) || jpeg.length > MAX_BILD_BYTES) return false;
        bild = jpeg;
        bildZeit = jetzt;
        bilder++;
        return true;
    }

    /** Neuestes frisches Bild oder null; jeder Abruf hält die Nachfrage offen. */
    public synchronized byte[] bild(long jetzt) {
        gefragtBis = jetzt + NACHFRAGE_MS;
        if (bild == null || jetzt - bildZeit > BILD_FRISCH_MS) return null;
        return bild;
    }

    public synchronized boolean gefragt(long jetzt) { return jetzt < gefragtBis; }

    /** Alles weg (Schalter aus): kein altes Bild bleibt im Speicher. */
    public synchronized void leeren() {
        bild = null;
        bildZeit = 0;
        gefragtBis = 0;
        stand = new JSONObject();
        meldungZeit = 0;
    }

    public synchronized JSONObject status(boolean aktiv, long jetzt) {
        JSONObject o = new JSONObject();
        try {
            o.put("ok", true);
            o.put("aktiv", aktiv);
            boolean meldet = meldungZeit > 0 && jetzt - meldungZeit <= MELDUNG_FRISCH_MS;
            o.put("appMeldet", meldet);
            String zustand = !aktiv ? "aus" : meldet ? stand.optString("zustand", "unbekannt") : "app_meldet_nicht";
            o.put("zustand", zustand);
            o.put("angeschlossen", aktiv && meldet && istAngeschlossen(zustand));
            if (meldet) {
                for (String k : new String[]{"weg", "name", "format", "grund", "breite", "hoehe", "fps", "usbHost",
                        "camera2Extern"}) {
                    if (stand.has(k)) o.put(k, stand.get(k));
                }
            }
            o.put("bildFrisch", aktiv && bild != null && jetzt - bildZeit <= BILD_FRISCH_MS);
            o.put("bildAlterMs", bild == null ? -1 : Math.max(0, jetzt - bildZeit));
            o.put("bilder", bilder);
            o.put("gefragt", gefragt(jetzt));
        } catch (Exception ignored) {
        }
        return o;
    }

    static boolean istAngeschlossen(String zustand) {
        return "bereit".equals(zustand) || "laeuft".equals(zustand) || "berechtigung_fehlt".equals(zustand)
                || "startet".equals(zustand) || "fehler".equals(zustand);
    }

    static boolean istJpeg(byte[] b) {
        return b != null && b.length >= 4 && (b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xD8;
    }

    private static String kurz(String s) {
        if (s == null) return "";
        s = s.replaceAll("[\\p{Cntrl}]", " ").trim();
        return s.length() > 64 ? s.substring(0, 64) : s;
    }
}
