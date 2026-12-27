package at.greenchili.surfmate.util;

/** 0.1.43.59: eine Android-Systemeigenschaft lesen (wie {@code getprop}), nie schreiben. */
public final class SystemWert {

    private SystemWert() {}

    /** Wert ohne Leerraum außen oder null (fehlt, leer, nicht lesbar). */
    public static String lies(String name) {
        try {
            Object v = Class.forName("android.os.SystemProperties").getMethod("get", String.class).invoke(null, name);
            String s = v == null ? "" : v.toString().trim();
            return s.isEmpty() ? null : s;
        } catch (Throwable t) {
            return null;
        }
    }
}
