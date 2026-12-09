package at.greenchili.surfmate.testutil;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

/**
 * Q-5 (0.1.43.41): Reflection über eine Klasse samt ihrer Oberklassen. {@code BydDataCollector} hält seine
 * Instanzfelder seit der Aufteilung in {@code BydDataCollectorBasis} und seine Methoden in Teilklassen;
 * {@code getDeclaredField}/{@code getDeclaredMethod} auf dem Kern allein finden sie nicht mehr.
 * Gesucht wird von der Klasse selbst aufwärts, das erste Vorkommen gewinnt (wie bei der Namensauflösung).
 */
public final class KettenReflexion {

    private KettenReflexion() {}

    public static Field feld(Class<?> typ, String name) throws NoSuchFieldException {
        for (Class<?> c = typ; c != null; c = c.getSuperclass()) {
            try {
                return c.getDeclaredField(name);
            } catch (NoSuchFieldException weiter) {
                // eine Ebene höher suchen
            }
        }
        throw new NoSuchFieldException(typ.getName() + "." + name);
    }

    public static Method methode(Class<?> typ, String name, Class<?>... parameter) throws NoSuchMethodException {
        for (Class<?> c = typ; c != null; c = c.getSuperclass()) {
            try {
                Method m = c.getDeclaredMethod(name, parameter);
                if (!java.lang.reflect.Modifier.isAbstract(m.getModifiers())) return m;
            } catch (NoSuchMethodException weiter) {
                // eine Ebene höher suchen
            }
        }
        throw new NoSuchMethodException(typ.getName() + "." + name);
    }

    /** Alle deklarierten, nicht abstrakten Methoden der Klasse und ihrer Oberklassen bis ausschließlich Object. */
    public static Method[] methoden(Class<?> typ) {
        List<Method> alle = new ArrayList<>();
        for (Class<?> c = typ; c != null && c != Object.class; c = c.getSuperclass()) {
            for (Method m : c.getDeclaredMethods()) {
                if (!java.lang.reflect.Modifier.isAbstract(m.getModifiers())) alle.add(m);
            }
        }
        return alle.toArray(new Method[0]);
    }
}
