package at.greenchili.surfmate.bruecke;

import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 0.1.25 Live-Bild über die Brücke (BRUECKE_MEDIEN §2.2): {@code {"id","v":2,"m":"LIVE","q"?}} auf einem Kanal mit Recht
 * „kamera“. Das Auto greift den eigenen H.264-Stream lokal ab (127.0.0.1:8987, nichts verlässt das Auto außer den
 * verschlüsselten Rahmen) und reicht jede Stream-Nachricht als v2-Stücke weiter.
 *
 * <ul>
 *   <li>Nur auf Anforderung, höchstens eine Sitzung je Auto (sonst 0x13 409 {@code live_belegt}).</li>
 *   <li>Qualität: ULTRA_LOW (Standard), LOW oder MEDIUM – mehr nur über den Direktweg.</li>
 *   <li>Lebenszeichen {@code {"t":"da","id"}} vom Handy; nach 120 s ohne → Stopp (0x13 408 {@code keine_interaktion}),
 *       spätestens nach 15 min (0x13 410 {@code zeit_um}). Abbruch {@code {"t":"ab","id"}} (0x13 499).
 *       {@code {"t":"keyframe","id"}} fordert ein neues Schlüsselbild an.</li>
 *   <li>Stücke: 0x10 Kopf {@code {"id","s":200,"h":{"content-type":"video/h264"},"live":true}}, je Stream-Nachricht
 *       0x11 (Teil) … 0x14 (letzter Teil dieser Nachricht), damit das Handy die Nachrichtengrenzen behält.</li>
 *   <li>Gegendruck: Ist der Sendepuffer voll, werden Rahmen verworfen (Live: lieber springen als nachhinken) und
 *       danach ein Schlüsselbild angefordert. Live-Daten zählen gegen die Tagesgrenze des Autos.</li>
 *   <li>0.1.43.30 (Handy-App komplett): {@code "kamera"} 0–4 (Rundumsicht, vorne, rechts, hinten, links) wählt die
 *       Kamera beim Start; {@code {"t":"kamera","id","k"}} wechselt sie während der Sitzung ohne neuen Stream. Danach
 *       stellt das Auto die vorherige Ansicht wieder her. Andere Werte (Rohbild, Dashcam, Totwinkel) nie über die Brücke.</li>
 *   <li>0.1.43.30: {@code "ton":true} mischt den Innenraum-Ton dazu ({@link BrueckeTon}): dann trägt jede Nachricht vorne
 *       ein Kennbyte (0x01 Bild, 0x02 Ton) und der Kopf {@code "gemischt":true}. Geht Ton nicht, läuft das Bild allein
 *       weiter und der Kopf sagt {@code "ton":false, "tonGrund"}.</li>
 * </ul>
 */
final class BrueckeLive {

    static final byte V2_LIVE_ENDE = 0x14;
    static final long OHNE_DA_MS = 120_000L, HOECHSTENS_MS = 15 * 60_000L;
    static final java.util.Set<String> STUFEN = new java.util.HashSet<>(java.util.Arrays.asList("ULTRA_LOW", "LOW", "MEDIUM"));
    /** 0.1.43.30: Kameras über die Brücke (Ansicht des Live-Streams): 0 Rundumsicht, 1 vorne, 2 rechts, 3 hinten, 4 links. */
    static final int KAMERA_MIN = 0, KAMERA_MAX = 4;
    /** Keine Wahl: die Ansicht bleibt, wie sie ist. */
    static final int KAMERA_UNVERAENDERT = -1;

    /** Kamera aus der Anfrage: 0–4, sonst {@link #KAMERA_UNVERAENDERT} (fehlt) bzw. -2 (ungültig). */
    static int kamera(JSONObject req) {
        if (req == null || !req.has("kamera")) return KAMERA_UNVERAENDERT;
        Object k = req.opt("kamera");
        if (!(k instanceof Integer)) return -2;
        int n = (Integer) k;
        return n >= KAMERA_MIN && n <= KAMERA_MAX ? n : -2;
    }

    /** Lokale Stream-Quelle (im Daemon: WebSocket auf 127.0.0.1:8987; im Test ersetzt). */
    interface Quelle {
        interface Empfaenger {
            void nachricht(byte[] daten);
            void zu();
        }

        interface Verbindung {
            void text(String s);
            void schliessen();
            /** 0.1.43.30: Kamera wechseln (0–4); Standard: geht nicht. */
            default boolean kamera(int k) { return false; }
        }

        Verbindung oeffnen(String stufe, Empfaenger e) throws Exception;

        /** 0.1.43.30: mit Kamera-Wahl ({@link #KAMERA_UNVERAENDERT} = keine); Standard: ohne Wahl. */
        default Verbindung oeffnen(String stufe, int kamera, Empfaenger e) throws Exception {
            return oeffnen(stufe, e);
        }
    }

    private static final AtomicBoolean BELEGT = new AtomicBoolean(false);

    /** Eine laufende Sitzung; die Steuerung (da/ab/keyframe) kommt aus dem Kanal-Thread. */
    static final class Sitzung {
        final long id;
        volatile long letztesDa;
        volatile boolean stopp;
        volatile Quelle.Verbindung verbindung;

        Sitzung(long id, long jetzt) {
            this.id = id;
            this.letztesDa = jetzt;
        }

        void da(long jetzt) { letztesDa = jetzt; }

        void keyframe() {
            Quelle.Verbindung v = verbindung;
            if (v != null) v.text("keyframe");
        }

        /** 0.1.43.30: Kamera während der Sitzung wechseln (0–4), danach ein Schlüsselbild. */
        boolean kamera(int k) {
            Quelle.Verbindung v = verbindung;
            if (v == null || k < KAMERA_MIN || k > KAMERA_MAX) return false;
            boolean ok = v.kamera(k);
            if (ok) v.text("keyframe");
            return ok;
        }
    }

    private BrueckeLive() {}

    static boolean istLive(JSONObject req) {
        return "LIVE".equalsIgnoreCase(req.optString("m", ""));
    }

    /**
     * Läuft bis Stopp (blockiert den Arbeits-Thread des Kanals). {@code s} wird vorher an den Kanal gegeben, damit
     * da/ab/keyframe ankommen.
     */
    static void laufen(Sitzung s, String stufe, Quelle quelle, BrueckeWeiterleitung.StueckAusgang aus,
                       BrueckeWeiterleitung.MedienKonto konto, java.util.function.LongSupplier uhr) {
        laufen(s, stufe, KAMERA_UNVERAENDERT, quelle, aus, konto, uhr);
    }

    /** Wie oben, mit Kamera-Wahl beim Start (0–4 oder {@link #KAMERA_UNVERAENDERT}). */
    static void laufen(Sitzung s, String stufe, int kamera, Quelle quelle, BrueckeWeiterleitung.StueckAusgang aus,
                       BrueckeWeiterleitung.MedienKonto konto, java.util.function.LongSupplier uhr) {
        laufen(s, stufe, kamera, false, quelle, aus, konto, uhr);
    }

    /** Wie oben; {@code tonGewuenscht} mischt den Innenraum-Ton dazu, wenn das Auto es erlaubt ({@link BrueckeTon}). */
    static void laufen(Sitzung s, String stufe, int kamera, boolean tonGewuenscht, Quelle quelle,
                       BrueckeWeiterleitung.StueckAusgang aus, BrueckeWeiterleitung.MedienKonto konto,
                       java.util.function.LongSupplier uhr) {
        long id = s.id;
        try {
            if (!STUFEN.contains(stufe)) {
                aus.senden(fehler(id, 400, "stufe"));
                return;
            }
            if (kamera != KAMERA_UNVERAENDERT && (kamera < KAMERA_MIN || kamera > KAMERA_MAX)) {
                aus.senden(fehler(id, 400, "kamera"));
                return;
            }
            if (!konto.verbrauchen(0)) {
                aus.senden(fehler(id, 429, "medien_tageslimit"));
                return;
            }
            if (!BELEGT.compareAndSet(false, true)) {
                aus.senden(fehler(id, 409, "live_belegt"));
                return;
            }
        } catch (Exception e) {
            return;
        }
        final Object warten = new Object();
        final Object sendeSperre = new Object();   // ganze Nachrichten: Bild- und Ton-Teile nie verschränkt
        final boolean[] quelleZu = {false};
        final boolean[] verworfen = {false};
        final String[] grund = {null};
        BrueckeTon.Abnehmer ton = null;
        BrueckeTon.Mikro mikro = BrueckeTon.mikro;
        try {
            long start = uhr.getAsLong();
            String tonGrund = null;
            if (tonGewuenscht) {
                tonGrund = mikro.bereit();
                if (tonGrund == null) {
                    ton = BrueckeTon.anmelden(pcm -> {
                        if (s.stopp) return;
                        try {
                            if (aus.warteschlange() > BrueckeWeiterleitung.GEGENDRUCK) return;   // Ton: lieber Lücke
                            if (!konto.verbrauchen(pcm.length + 1)) {
                                grund[0] = "medien_tageslimit";
                                s.stopp = true;
                                synchronized (warten) { warten.notifyAll(); }
                                return;
                            }
                            byte[] m = new byte[pcm.length + 1];
                            m[0] = BrueckeTon.ART_TON;
                            System.arraycopy(pcm, 0, m, 1, pcm.length);
                            synchronized (sendeSperre) {
                                if (!aus.senden(BrueckeWeiterleitung.stueck(V2_LIVE_ENDE, id, m, m.length))) {
                                    s.stopp = true;
                                    synchronized (warten) { warten.notifyAll(); }
                                }
                            }
                        } catch (Exception e) {
                            s.stopp = true;
                            synchronized (warten) { warten.notifyAll(); }
                        }
                    });
                    if (ton == null) tonGrund = BrueckeTon.GRUND_BELEGT;
                }
            }
            final boolean gemischt = ton != null;
            JSONObject kj = new JSONObject().put("id", id).put("s", 200)
                    .put("h", new JSONObject().put("content-type", "video/h264")).put("live", true).put("stufe", stufe)
                    .put("kamera", kamera == KAMERA_UNVERAENDERT ? JSONObject.NULL : (Object) kamera);
            if (tonGewuenscht) {
                kj.put("ton", gemischt).put("tonGrund", tonGrund == null ? JSONObject.NULL : tonGrund);
                if (gemischt) {
                    kj.put("gemischt", true).put("tonRate", BrueckeTon.RATE_AUS).put("tonFormat", "pcm_s16le");
                }
            }
            byte[] k = kj.toString().getBytes(StandardCharsets.UTF_8);
            if (!aus.senden(BrueckeWeiterleitung.stueck(BrueckeWeiterleitung.V2_KOPF, id, k, k.length))) return;
            if (gemischt) {
                mikro.starten(ton.token);
                try {
                    at.greenchili.surfmate.server.BefehlsLog.ereignis("bruecke.ton", "an", null, null);
                } catch (Throwable ignored) { }
            }
            s.verbindung = quelle.oeffnen(stufe, kamera, new Quelle.Empfaenger() {
                public void nachricht(byte[] roh) {
                    if (s.stopp || roh == null || roh.length == 0) return;
                    byte[] d = roh;
                    if (gemischt) {
                        d = new byte[roh.length + 1];
                        d[0] = BrueckeTon.ART_BILD;
                        System.arraycopy(roh, 0, d, 1, roh.length);
                    }
                    try {
                        if (aus.warteschlange() > BrueckeWeiterleitung.GEGENDRUCK) {
                            verworfen[0] = true;   // Live: lieber springen als nachhinken
                            return;
                        }
                        if (verworfen[0]) {
                            verworfen[0] = false;
                            s.keyframe();
                        }
                        if (!konto.verbrauchen(d.length)) {
                            grund[0] = "medien_tageslimit";
                            s.stopp = true;
                            synchronized (warten) { warten.notifyAll(); }
                            return;
                        }
                        synchronized (sendeSperre) {
                            for (int o = 0; o < d.length; o += BrueckeWeiterleitung.V2_MAX_DATEN) {
                                int n = Math.min(BrueckeWeiterleitung.V2_MAX_DATEN, d.length - o);
                                byte[] teil = java.util.Arrays.copyOfRange(d, o, o + n);
                                byte typ = o + n >= d.length ? V2_LIVE_ENDE : BrueckeWeiterleitung.V2_DATEN;
                                if (!aus.senden(BrueckeWeiterleitung.stueck(typ, id, teil, n))) {
                                    s.stopp = true;
                                    synchronized (warten) { warten.notifyAll(); }
                                    return;
                                }
                            }
                        }
                    } catch (Exception e) {
                        s.stopp = true;
                        synchronized (warten) { warten.notifyAll(); }
                    }
                }

                public void zu() {
                    quelleZu[0] = true;
                    synchronized (warten) { warten.notifyAll(); }
                }
            });
            s.keyframe();
            synchronized (warten) {
                while (!s.stopp && !quelleZu[0]) {
                    long jetzt = uhr.getAsLong();
                    if (jetzt - s.letztesDa >= OHNE_DA_MS) {
                        grund[0] = "keine_interaktion";
                        break;
                    }
                    if (jetzt - start >= HOECHSTENS_MS) {
                        grund[0] = "zeit_um";
                        break;
                    }
                    warten.wait(1000);
                }
            }
            s.stopp = true;
            if (grund[0] == null && quelleZu[0]) grund[0] = "quelle_zu";
            if (grund[0] == null) grund[0] = "abgebrochen";
            int status = "keine_interaktion".equals(grund[0]) ? 408 : "zeit_um".equals(grund[0]) ? 410
                    : "medien_tageslimit".equals(grund[0]) ? 429 : "quelle_zu".equals(grund[0]) ? 502 : 499;
            synchronized (sendeSperre) {
                aus.senden(fehler(id, status, grund[0]));
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            try {
                aus.senden(fehler(id, 502, "intern"));
            } catch (Exception ignored) { }
        } finally {
            s.stopp = true;
            if (ton != null) {
                BrueckeTon.abmelden(ton);
                try { mikro.stoppen(ton.token); } catch (Exception ignored) { }
            }
            Quelle.Verbindung v = s.verbindung;
            if (v != null) {
                try { v.schliessen(); } catch (Exception ignored) { }
            }
            BELEGT.set(false);
        }
    }

    static byte[] fehler(long id, int status, String grund) {
        byte[] j;
        try {
            j = new JSONObject().put("id", id).put("s", status).put("grund", grund).toString().getBytes(StandardCharsets.UTF_8);
        } catch (Exception e) {
            j = new byte[0];
        }
        return BrueckeWeiterleitung.stueck(BrueckeWeiterleitung.V2_FEHLER, id, j, j.length);
    }

    /** Nur für Tests: Belegung zurücksetzen. */
    static void freigeben() { BELEGT.set(false); }

    // ------------------------------------------------------------------ Daemon: lokaler Stream auf 127.0.0.1:8987

    static Quelle imDaemon() {
        return new Quelle() {
            public Verbindung oeffnen(String stufe, Empfaenger e) throws Exception {
                return oeffnen(stufe, KAMERA_UNVERAENDERT, e);
            }

            public Verbindung oeffnen(String stufe, int kamera, Empfaenger e) throws Exception {
                return imDaemonOeffnen(stufe, kamera, e);
            }
        };
    }

    private static Quelle.Verbindung imDaemonOeffnen(String stufe, int kamera, Quelle.Empfaenger e) throws Exception {
        // Qualität setzen und Stream anfordern – lokal, ohne Tunnel-Kennzeichen (das Auto selbst, nicht das Handy).
        // 0.1.26.1 (Befund Deploy): POST quality speichert dauerhaft und gilt auch fürs Display → nur für die Sitzung,
        // danach die vorherige Stufe zurück.
        String vorher = lokaleStufe();
        // 0.1.43.30: Kamera wählen (nur 0–4) und die vorherige Ansicht danach zurückstellen
        final int ansichtVorher = kamera == KAMERA_UNVERAENDERT ? KAMERA_UNVERAENDERT : lokaleAnsicht();
        final boolean[] gewechselt = {false};
        lokalPost("/api/stream/quality/" + stufe);
        lokalPost("/api/stream/enable");
        if (kamera != KAMERA_UNVERAENDERT) gewechselt[0] = lokalAnsicht(kamera);
        okhttp3.WebSocket w = BrueckeServerApi.HTTP.newWebSocket(
                new okhttp3.Request.Builder().url("ws://127.0.0.1:"
                        + at.greenchili.surfmate.streaming.WebSocketStreamServer.PORT_OEFFENTLICH + "/").build(),
                new okhttp3.WebSocketListener() {
                    @Override public void onMessage(okhttp3.WebSocket ws, okio.ByteString b) { e.nachricht(b.toByteArray()); }
                    @Override public void onClosed(okhttp3.WebSocket ws, int code, String r) { e.zu(); }
                    @Override public void onFailure(okhttp3.WebSocket ws, Throwable t, okhttp3.Response r) { e.zu(); }
                });
        return new Quelle.Verbindung() {
            public void text(String s) { w.send(s); }
            public boolean kamera(int k) {
                boolean ok = lokalAnsicht(k);
                if (ok) gewechselt[0] = true;
                return ok;
            }
            public void schliessen() {
                w.close(1000, null);
                if (gewechselt[0] && ansichtVorher >= KAMERA_MIN && ansichtVorher <= KAMERA_MAX) lokalAnsicht(ansichtVorher);
                if (zurueckStellen(vorher, stufe)) {
                    try {
                        lokalPost("/api/stream/quality/" + vorher);
                    } catch (Exception ignored) { }
                }
            }
        };
    }

    /** 0.1.43.30: Ansicht des lokalen Live-Streams setzen (nur 0–4); true = das Auto hat sie übernommen. */
    static boolean lokalAnsicht(int k) {
        if (k < KAMERA_MIN || k > KAMERA_MAX) return false;
        try {
            String a = lokalGet("/api/stream/view/" + k);
            return a != null && new JSONObject(a).optBoolean("success", false);
        } catch (Exception ex) {
            return false;
        }
    }

    /** Aktuelle Ansicht des lokalen Live-Streams, sonst {@link #KAMERA_UNVERAENDERT}. */
    static int lokaleAnsicht() {
        try {
            String a = lokalGet("/api/stream/view");
            return a == null ? KAMERA_UNVERAENDERT : new JSONObject(a).optInt("viewMode", KAMERA_UNVERAENDERT);
        } catch (Exception ex) {
            return KAMERA_UNVERAENDERT;
        }
    }

    private static String lokalGet(String pfad) throws Exception {
        java.net.HttpURLConnection c = (java.net.HttpURLConnection) new java.net.URL("http://127.0.0.1:"
                + at.greenchili.surfmate.daemon.CameraDaemon.HTTP_PORT + pfad).openConnection();
        try {
            c.setConnectTimeout(3000);
            c.setReadTimeout(10000);
            if (c.getResponseCode() != 200) return null;
            try (java.io.InputStream in = c.getInputStream()) {
                java.io.ByteArrayOutputStream b = new java.io.ByteArrayOutputStream();
                byte[] buf = new byte[4096];
                int n;
                while ((n = in.read(buf)) > 0 && b.size() < 65536) b.write(buf, 0, n);
                return b.toString("UTF-8");
            }
        } finally {
            c.disconnect();
        }
    }

    /** Vorherige Stufe zurückstellen? Nur wenn sie bekannt war und sich unterscheidet. */
    static boolean zurueckStellen(String vorher, String stufe) {
        return vorher != null && !vorher.isEmpty() && !vorher.equalsIgnoreCase(stufe);
    }

    /** Aktuelle Stream-Qualität ({@code GET /api/stream/quality} → current), null wenn unbekannt. */
    private static String lokaleStufe() {
        try {
            java.net.HttpURLConnection c = (java.net.HttpURLConnection) new java.net.URL("http://127.0.0.1:"
                    + at.greenchili.surfmate.daemon.CameraDaemon.HTTP_PORT + "/api/stream/quality").openConnection();
            try {
                c.setConnectTimeout(3000);
                c.setReadTimeout(5000);
                if (c.getResponseCode() != 200) return null;
                try (java.io.InputStream in = c.getInputStream()) {
                    java.io.ByteArrayOutputStream b = new java.io.ByteArrayOutputStream();
                    byte[] buf = new byte[4096];
                    int n;
                    while ((n = in.read(buf)) > 0 && b.size() < 65536) b.write(buf, 0, n);
                    String s = new org.json.JSONObject(b.toString("UTF-8")).optString("current", "")
                            .toUpperCase(java.util.Locale.ROOT);
                    return s.matches("[A-Z_]{1,32}") ? s : null;
                }
            } finally {
                c.disconnect();
            }
        } catch (Exception e) {
            return null;
        }
    }

    private static void lokalPost(String pfad) throws Exception {
        java.net.HttpURLConnection c = (java.net.HttpURLConnection) new java.net.URL("http://127.0.0.1:"
                + at.greenchili.surfmate.daemon.CameraDaemon.HTTP_PORT + pfad).openConnection();
        try {
            c.setConnectTimeout(3000);
            c.setReadTimeout(10000);
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setFixedLengthStreamingMode(0);
            c.getOutputStream().close();
            c.getResponseCode();
        } finally {
            c.disconnect();
        }
    }
}
