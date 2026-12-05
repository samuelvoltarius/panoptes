package at.greenchili.surfmate.remote;

/**
 * Fernansicht des ganzen Zentraldisplays (05.12., Patch 0.1.43.x), reine Regeln ohne Android: wer darf, über welchen
 * Weg, wann bedienen, wie lange, wie viel Bandbreite. Der Ablauf steht in {@code server/FernansichtApiHandler}.
 *
 * <ul>
 *   <li><b>Wer:</b> Besitzer-Handy mit Recht {@code fernansicht} oder voller Login (PIN/Passwort) über Tailscale (so
 *       der PC). PC-Kopplungen nie: sie tragen keine Rechte „nur am Display“ (PcZugangTest). Kopplungs-JWT (Cockpit, HA, Dienste) nie, das Display selbst nie (sinnlos).</li>
 *   <li><b>Weg:</b> nur verschlüsselt – Panoptes-Brücke (Noise) oder Tailscale (WireGuard). Klartext im WLAN/Hotspot
 *       nie ({@link #G_UNVERSCHLUESSELT}).</li>
 *   <li><b>Bedienen</b> nur im Stand (Gang P sicher, 0 km/h bekannt), siehe {@link #bedienbar}. Zusehen geht auch
 *       während der Fahrt, das Band am Display bleibt sichtbar.</li>
 * </ul>
 */
public final class FernansichtRegel {

    private FernansichtRegel() {}

    // ------------------------------------------------------------------ Wege

    public static final String WEG_DISPLAY = "display", WEG_BRUECKE = "bruecke", WEG_TAILSCALE = "tailscale",
            WEG_NETZ = "netz";

    /**
     * Über welchen Weg kam die Anfrage?
     *
     * @param bruecke       {@code Forwarded: for=panoptes-bruecke} (BrueckeWeiterleitung, Noise-verschlüsselt)
     * @param proxyQuelle   Quelladresse aus PROXY-Protokoll v1 ({@code tailscale serve --tcp}), sonst null
     * @param tunnelKopf    andere Tunnel-Merkmale (X-Forwarded-*, Cf-*, …)
     * @param loopbackDirekt echte Loopback-Verbindung vom Gerät selbst (nicht von tailscaled)
     * @param tailscaledRelay Loopback-Verbindung, die tailscaled weitergereicht hat (userspace networking)
     * @param peer          Adresse der Gegenstelle ohne Port, sonst null
     */
    public static String weg(boolean bruecke, String proxyQuelle, boolean tunnelKopf, boolean loopbackDirekt,
                             boolean tailscaledRelay, String peer) {
        if (bruecke) return WEG_BRUECKE;
        if (proxyQuelle != null) return tailnetAdresse(proxyQuelle) ? WEG_TAILSCALE : WEG_NETZ;
        if (tunnelKopf) return WEG_NETZ;   // fremder Tunnel: nicht belegt verschlüsselt bis zum Auto
        if (tailscaledRelay) return WEG_TAILSCALE;
        if (loopbackDirekt) return WEG_DISPLAY;
        return peer != null && tailnetAdresse(peer) ? WEG_TAILSCALE : WEG_NETZ;
    }

    /** Tailscale-Adressen: IPv4 100.64.0.0/10, IPv6 fd7a:115c:a1e0::/48. */
    public static boolean tailnetAdresse(String a) {
        if (a == null) return false;
        String s = a.trim();
        if (s.startsWith("/")) s = s.substring(1);
        if (s.toLowerCase(java.util.Locale.ROOT).startsWith("fd7a:115c:a1e0:")) return true;
        String[] t = s.split("\\.");
        if (t.length != 4) return false;
        try {
            int a0 = Integer.parseInt(t[0]), a1 = Integer.parseInt(t[1]);
            for (String x : t) {
                int v = Integer.parseInt(x);
                if (v < 0 || v > 255) return false;
            }
            return a0 == 100 && a1 >= 64 && a1 <= 127;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    // ------------------------------------------------------------------ Zugang

    public static final String G_KOPPLUNG = "nicht_fuer_kopplung", G_AM_DISPLAY = "am_display",
            G_UNVERSCHLUESSELT = "unverschluesselt", G_RECHT = "recht_fehlt";

    /**
     * Darf der Aufrufer die Fernansicht nutzen? {@code null} = ja, sonst Grund.
     *
     * @param extern   Kopplungs-JWT (scope kopplung: Cockpit, Home Assistant, Dienste)
     * @param weg      aus {@link #weg}
     * @param handyWeb Web-Sitzung hinter einer Kopplung (Handy-App oder PC über die Brücke)
     * @param art      Art der Kopplung hinter der Web-Sitzung ({@code handy}, {@code pc}, {@code web} …)
     * @param besitzer Kopplung trägt {@code besitzer}
     * @param recht    Kopplung trägt {@code fernansicht}
     */
    public static String zugang(boolean extern, String weg, boolean handyWeb, String art, boolean besitzer,
                                boolean recht) {
        if (extern) return G_KOPPLUNG;
        if (WEG_DISPLAY.equals(weg)) return G_AM_DISPLAY;
        if (!WEG_BRUECKE.equals(weg) && !WEG_TAILSCALE.equals(weg)) return G_UNVERSCHLUESSELT;
        if (!handyWeb) return null;   // voller Login (PIN/Passwort) = Besitzer
        if ("handy".equals(art)) return besitzer && recht ? null : G_RECHT;
        return G_RECHT;   // Telegram-Browser (Art web) und alles andere nie
    }

    // ------------------------------------------------------------------ Fahrt

    /**
     * Bedienen nur im sicheren Stand: Gang P belegt und 0 km/h bekannt (unbekannt zählt als Fahrt, fail-closed).
     *
     * <p>Begründung: Eine Eingabe aus der Ferne ändert, was der Fahrer gerade sieht – sie kann Navigation, Kamera oder
     * Warnungen verdecken, Dialoge öffnen oder über Fahrzeug-Apps (Einstellungen, Klima) etwas auslösen, ohne dass der
     * Fahrer es erwartet. Das lenkt ab und ist nicht abschätzbar; Zusehen dagegen ändert am Display nichts.
     */
    public static boolean bedienbar(boolean gangP, double kmh) {
        return gangP && !Double.isNaN(kmh) && kmh >= 0 && kmh < 1.0;
    }

    // ------------------------------------------------------------------ Zeiten

    /** So lange wartet eine Anfrage auf die Bestätigung am Autobildschirm. */
    public static final long BESTAETIGEN_MS = 60_000L;
    /** Kommt so lange keine Bild- oder Statusabfrage, endet die Sitzung (Handy weg, Tab zu). */
    public static final long LEERLAUF_MS = 60_000L;
    /** Längste Sitzung; danach neu anfragen (und am Auto neu bestätigen). */
    public static final long HOECHSTENS_MS = 30 * 60_000L;
    /** Das Band am Display verschwindet von selbst, wenn der Daemon es so lange nicht auffrischt (Daemon weg). */
    public static final long BAND_OHNE_AUFFRISCHEN_MS = 45_000L;
    /** So oft frischt der Daemon das Band auf. */
    public static final long BAND_AUFFRISCHEN_MS = 15_000L;

    public static final String ENDE_NUTZER = "beendet", ENDE_DISPLAY = "am_display_beendet",
            ENDE_LEERLAUF = "keine_interaktion", ENDE_ZEIT = "zeit_um", ENDE_ABGELEHNT = "abgelehnt",
            ENDE_ABGELAUFEN = "nicht_bestaetigt", ENDE_RECHT = "recht_entzogen", ENDE_HINWEIS = "hinweis_fehlt";

    /** Warum eine laufende/wartende Sitzung jetzt endet, sonst null. */
    public static String ablauf(boolean laeuft, long start, long letzter, long jetzt) {
        if (!laeuft) return jetzt - start > BESTAETIGEN_MS || jetzt < start ? ENDE_ABGELAUFEN : null;
        if (jetzt < letzter || jetzt - letzter > LEERLAUF_MS) return ENDE_LEERLAUF;
        if (jetzt - start > HOECHSTENS_MS) return ENDE_ZEIT;
        return null;
    }

    /** Ist das Band laut letzter Auffrischung noch zu zeigen? (App-Prozess, Schutz falls der Daemon stirbt) */
    public static boolean bandSichtbar(long letztesAuffrischen, long jetzt) {
        return letztesAuffrischen > 0 && jetzt >= letztesAuffrischen && jetzt - letztesAuffrischen <= BAND_OHNE_AUFFRISCHEN_MS;
    }

    // ------------------------------------------------------------------ Bild und Bandbreite

    public static final int BREITE_MIN = 320, BREITE_MAX = 1280, BREITE_STANDARD = 960;
    public static final int QUALITAET_MIN = 25, QUALITAET_MAX = 70, QUALITAET_STANDARD = 50;
    /** Höchstens 4 Bilder je Sekunde. */
    public static final long MIN_ABSTAND_MS = 250L;
    /** Höchstens 3 MB je Minute (~400 kbit/s) – reicht für flüssiges Bedienen, schont Datenvolumen der Brücke. */
    public static final long BYTES_JE_MINUTE = 3L * 1024 * 1024;

    public static int breite(int w) {
        if (w <= 0) return BREITE_STANDARD;
        return Math.max(BREITE_MIN, Math.min(BREITE_MAX, w));
    }

    public static int qualitaet(int q) {
        if (q <= 0) return QUALITAET_STANDARD;
        return Math.max(QUALITAET_MIN, Math.min(QUALITAET_MAX, q));
    }

    /**
     * Bandbreite je Sitzung: höchstens ein Bild je {@link #MIN_ABSTAND_MS} und {@link #BYTES_JE_MINUTE} im gleitenden
     * Minutenfenster (in 6 Stücken zu 10 s). Nicht threadsicher von selbst – der Aufrufer sperrt.
     */
    public static final class Bandbreite {
        private static final long STUECK_MS = 10_000L;
        private final long[] bytes = new long[6];
        private final long[] stueck = new long[6];
        private long letztesBild = Long.MIN_VALUE / 2;
        private long gesamt;

        /** 0 = jetzt darf ein Bild raus, sonst so viele Millisekunden warten. */
        public long warten(long jetzt) {
            long w = letztesBild + MIN_ABSTAND_MS - jetzt;
            if (jetzt < letztesBild) w = 0;   // Uhr zurückgesprungen: nicht hängen bleiben
            long imFenster = imFenster(jetzt);
            if (imFenster >= BYTES_JE_MINUTE) {
                // ältestes Stück im Fenster läuft als nächstes aus
                long frei = Long.MAX_VALUE;
                for (int i = 0; i < stueck.length; i++) {
                    if (bytes[i] > 0 && jetzt - stueck[i] < 60_000L) frei = Math.min(frei, stueck[i] + 60_000L - jetzt);
                }
                w = Math.max(w, frei == Long.MAX_VALUE ? STUECK_MS : frei);
            }
            return Math.max(0, w);
        }

        public void verbuche(long n, long jetzt) {
            letztesBild = jetzt;
            gesamt += Math.max(0, n);
            long nr = Math.floorDiv(jetzt, STUECK_MS);
            int i = (int) Math.floorMod(nr, (long) stueck.length);
            if (stueck[i] != nr * STUECK_MS) {
                stueck[i] = nr * STUECK_MS;
                bytes[i] = 0;
            }
            bytes[i] += Math.max(0, n);
        }

        public long imFenster(long jetzt) {
            long s = 0;
            for (int i = 0; i < stueck.length; i++) if (jetzt - stueck[i] < 60_000L && jetzt >= stueck[i]) s += bytes[i];
            return s;
        }

        public long gesamt() {
            return gesamt;
        }
    }

    // ------------------------------------------------------------------ Eingaben

    public static final String E_TIPPEN = "tippen", E_HALTEN = "halten", E_WISCHEN = "wischen", E_TASTE = "taste",
            E_TEXT = "text";
    public static final String T_ZURUECK = "zurueck", T_START = "start", T_UEBERSICHT = "uebersicht";
    public static final int TEXT_MAX = 200;
    public static final long HALTEN_MS = 700L, WISCHEN_MIN_MS = 80L, WISCHEN_MAX_MS = 2_000L;

    /**
     * Prüft eine Eingabe (Koordinaten 0..1 relativ zum Bild). {@code null} = gültig, sonst Grund {@code eingabe_ungueltig}.
     */
    public static String eingabeGueltig(String art, double x, double y, double x2, double y2, String taste,
                                        String text) {
        if (E_TIPPEN.equals(art) || E_HALTEN.equals(art)) return punkt(x, y) ? null : "eingabe_ungueltig";
        if (E_WISCHEN.equals(art)) return punkt(x, y) && punkt(x2, y2) ? null : "eingabe_ungueltig";
        if (E_TASTE.equals(art)) {
            return T_ZURUECK.equals(taste) || T_START.equals(taste) || T_UEBERSICHT.equals(taste) ? null : "eingabe_ungueltig";
        }
        if (E_TEXT.equals(art)) {
            if (text == null || text.isEmpty() || text.length() > TEXT_MAX) return "eingabe_ungueltig";
            for (int i = 0; i < text.length(); i++) if (Character.isISOControl(text.charAt(i))) return "eingabe_ungueltig";
            return null;
        }
        return "eingabe_ungueltig";
    }

    private static boolean punkt(double x, double y) {
        return !Double.isNaN(x) && !Double.isNaN(y) && x >= 0 && x <= 1 && y >= 0 && y <= 1;
    }

    /** 0..1 → Pixel auf einem Display der Breite/Höhe {@code n} (immer innerhalb). */
    public static int pixel(double v, int n) {
        int p = (int) Math.round(v * (n - 1));
        return Math.max(0, Math.min(n - 1, p));
    }

    public static long wischDauer(long ms) {
        if (ms <= 0) return 300L;
        return Math.max(WISCHEN_MIN_MS, Math.min(WISCHEN_MAX_MS, ms));
    }

    /**
     * Rückfall, wenn der Bedienungsdienst (a11y) nicht läuft: {@code input} als shell (darf Eingaben einspeisen), als
     * Argumentliste ohne Shell – nichts aus der Anfrage wird je als Befehl gelesen. Text geht so nicht (null).
     */
    public static String[] inputBefehl(String art, int x, int y, int x2, int y2, long dauerMs, String taste) {
        String sx = Integer.toString(Math.max(0, x)), sy = Integer.toString(Math.max(0, y));
        if (E_TIPPEN.equals(art)) return new String[]{"input", "tap", sx, sy};
        if (E_HALTEN.equals(art)) return new String[]{"input", "swipe", sx, sy, sx, sy, Long.toString(HALTEN_MS)};
        if (E_WISCHEN.equals(art)) {
            return new String[]{"input", "swipe", sx, sy, Integer.toString(Math.max(0, x2)), Integer.toString(Math.max(0, y2)),
                    Long.toString(wischDauer(dauerMs))};
        }
        if (E_TASTE.equals(art)) {
            String code = T_ZURUECK.equals(taste) ? "4" : T_START.equals(taste) ? "3" : T_UEBERSICHT.equals(taste) ? "187" : null;
            return code == null ? null : new String[]{"input", "keyevent", code};
        }
        return null;
    }

    /** Griff für die Rückfrage am Display: genau 16 Hex-Zeichen. */
    public static boolean griffGueltig(String ref) {
        return ref != null && ref.matches("^[0-9a-f]{16}$");
    }

    /** Sitzungs-Kennung zum Handy/PC: genau 32 Hex-Zeichen. */
    public static boolean kennungGueltig(String id) {
        return id != null && id.matches("^[0-9a-f]{32}$");
    }
}
