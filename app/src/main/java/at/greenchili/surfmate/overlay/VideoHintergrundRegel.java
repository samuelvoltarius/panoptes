package at.greenchili.surfmate.overlay;

/**
 * Animierter Hintergrund des Zentraldisplays (0.1.43.30, DashArc-Abgleich Punkt 22), reine Regeln.
 *
 * <p>Zwei Wege:
 * <ul>
 *   <li><b>Panoptes Launcher</b> (seit 0.1.37): spielt {@code launcher-hintergrund.mp4} aus „Dateien“ selbst ab, nur mit
 *       Schalter {@code anzeige.launcherVideo} und in P. Am Auto gesehen.</li>
 *   <li><b>BYD-Startbildschirm</b> (neu): Panoptes bringt einen eigenen Live-Hintergrund mit
 *       ({@link VideoHintergrundDienst}). Android verlangt, dass man ihn am Display selbst bestätigt (System-Auswahl
 *       {@code CHANGE_LIVE_WALLPAPER}, am Surf vorhanden: {@code com.android.wallpaper.livepicker}). Ob der BYD-Launcher
 *       einen fremden Live-Hintergrund zeigt, ist am Auto <b>nicht gesehen</b>; Indiz: BYD selbst zeichnet seinen
 *       Hintergrund als Live-Hintergrund ({@code com.byd.wallpaperhome}, {@code BydWallpaperService}).</li>
 * </ul>
 *
 * <p>Grenzen für den Live-Hintergrund: kurze Schleife ({@link #MAX_DAUER_MS}), höchstens {@link #MAX_BYTES} und
 * {@link #MAX_KANTE} Pixel an der langen Kante (Decoder und Speicher), ohne Ton. Abgespielt wird nur im Stand und mit
 * genug Akku ({@link #abspielen}); sonst steht das Bild still. Beim Losfahren hält es sofort an.
 */
public final class VideoHintergrundRegel {

    public static final long MAX_BYTES = 50L * 1024 * 1024;
    public static final long MAX_DAUER_MS = 30_000L;
    public static final int MAX_KANTE = 1920;
    /** Unter diesem Ladestand (Fahrakku) steht das Video still. */
    public static final double MIN_SOC = 20.0;
    /** Fester Dateiname im App-Ordner (eine Datei, wird ersetzt). */
    public static final String DATEI = "hintergrund.video";
    /** So oft fragt der Live-Hintergrund beim Daemon nach, ob er laufen darf. */
    public static final long FRAGE_MS = 3_000L;

    private VideoHintergrundRegel() {}

    /** MP4/MOV-Container nach den ersten Bytes ({@code ftyp} ab Byte 4). */
    public static boolean istMp4(byte[] k) {
        return k != null && k.length >= 12 && k[4] == 'f' && k[5] == 't' && k[6] == 'y' && k[7] == 'p';
    }

    /**
     * Darf das Video gerade laufen? Nur sicher geparkt (kein Bewegungs- oder Unklar-Grund) und mit genug Akku
     * (unbekannter Ladestand = laufen lassen, das Auto ist ohnehin im Stand).
     *
     * @param bewegungsGrund {@code DrivingSafetyGuard.getMovementBlockReason()}: null = sicher geparkt
     */
    public static boolean abspielen(String bewegungsGrund, double socProzent) {
        if (bewegungsGrund != null) return false;
        return Double.isNaN(socProzent) || socProzent < 0 || socProzent >= MIN_SOC;
    }

    /** Warum still? null (läuft), fahrt, akku. */
    public static String stillGrund(String bewegungsGrund, double socProzent) {
        if (bewegungsGrund != null) return "fahrt";
        return abspielen(null, socProzent) ? null : "akku";
    }

    /** Nach dem Lesen der Metadaten (App). Gründe: art, zu_lang, zu_gross. */
    public static String grundVideo(long dauerMs, int breite, int hoehe, long bytes) {
        if (breite <= 0 || hoehe <= 0 || dauerMs <= 0) return "art";
        if (bytes > MAX_BYTES) return "zu_gross";
        if (dauerMs > MAX_DAUER_MS) return "zu_lang";
        if (Math.max(breite, hoehe) > MAX_KANTE) return "zu_gross";
        return null;
    }
}
