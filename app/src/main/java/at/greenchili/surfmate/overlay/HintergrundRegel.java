package at.greenchili.surfmate.overlay;

import java.util.Locale;

/**
 * Hintergrundbild am Zentraldisplay (0.1.37, DashArc-Abgleich Punkt 22), reine Regeln.
 *
 * <p>Weg: das Bild landet über die Weboberfläche (mit Login) beim Daemon, wird hier geprüft und dann im App-Prozess
 * mit dem Android-{@code WallpaperManager} als System-Hintergrund gesetzt (Recht {@code SET_WALLPAPER}). „Zurück auf
 * Standard“ ist {@code WallpaperManager.clear()}. Ob der BYD-Launcher das System-Hintergrundbild zeigt, ist in der
 * Firmware nur als Hinweis belegt (Launcher3 mit Kategorie {@code WALLPAPER_HOME}, BYD-eigener
 * {@code BydWallpaperService} als Live-Hintergrund), am Auto aber noch nicht gesehen.
 *
 * <p>Video-Hintergrund (mp4, 0.1.43.30): nicht über den BYD-{@code BydVideoWallpaperService} (Aufruf nicht belegt),
 * sondern über einen eigenen Live-Hintergrund von Panoptes ({@link VideoHintergrundRegel}, {@link #VIDEO_BELEGT}).
 * Android verlangt die Bestätigung am Display; ob der BYD-Launcher ihn zeigt, ist am Auto noch nicht gesehen
 * ({@link #VIDEO_AM_AUTO_GESEHEN}).
 */
public final class HintergrundRegel {

    public static final long MAX_BYTES = 20L * 1024 * 1024;
    /** Video-Hintergrund: Weg über den eigenen Live-Hintergrund (Bestätigung am Display), siehe Klassenkommentar. */
    public static final boolean VIDEO_BELEGT = true;
    /** Ehrlich: am Auto (BYD-Launcher) noch nicht gesehen. */
    public static final boolean VIDEO_AM_AUTO_GESEHEN = false;
    /** Fester Dateiname im App-Ordner (eine Datei, wird ersetzt). */
    public static final String DATEI = "hintergrund.bild";

    private HintergrundRegel() {}

    /** Endung des Namens: jpg, png, webp, mp4 (0.1.43.30) oder null. */
    public static String endung(String name) {
        if (name == null) return null;
        String n = name.trim().toLowerCase(Locale.ROOT);
        if (n.endsWith(".jpg") || n.endsWith(".jpeg")) return "jpg";
        if (n.endsWith(".png")) return "png";
        if (n.endsWith(".webp")) return "webp";
        if (n.endsWith(".mp4")) return "mp4";
        return null;
    }

    public static boolean istVideo(String name) {
        return "mp4".equals(endung(name));
    }

    /** Art nach den ersten Bytes: jpg, png, webp, mp4 oder null. */
    public static String art(byte[] k) {
        if (k == null) return null;
        if (k.length >= 3 && (k[0] & 0xff) == 0xFF && (k[1] & 0xff) == 0xD8 && (k[2] & 0xff) == 0xFF) return "jpg";
        if (k.length >= 8 && (k[0] & 0xff) == 0x89 && k[1] == 'P' && k[2] == 'N' && k[3] == 'G'
                && k[4] == 0x0D && k[5] == 0x0A && k[6] == 0x1A && k[7] == 0x0A) {
            return "png";
        }
        if (k.length >= 12 && k[0] == 'R' && k[1] == 'I' && k[2] == 'F' && k[3] == 'F'
                && k[8] == 'W' && k[9] == 'E' && k[10] == 'B' && k[11] == 'P') {
            return "webp";
        }
        if (VideoHintergrundRegel.istMp4(k)) return "mp4";
        return null;
    }

    /** Vor dem Hochladen. Gründe: art (Endung), zu_gross, leer. */
    public static String grundVorher(String name, long groesse) {
        if (endung(name) == null) return "art";
        if (groesse <= 0) return "leer";
        if (groesse > (istVideo(name) ? VideoHintergrundRegel.MAX_BYTES : MAX_BYTES)) return "zu_gross";
        return null;
    }

    /** Nach dem Hochladen: Inhalt muss zur Endung passen. Gründe: art, zu_gross, leer. */
    public static String grundNachher(String name, long groesse, byte[] kopf) {
        String g = grundVorher(name, groesse);
        if (g != null) return g;
        String a = art(kopf);
        return a != null && a.equals(endung(name)) ? null : "art";
    }
}
