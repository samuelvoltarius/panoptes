package at.greenchili.surfmate.testutil;

import at.greenchili.surfmate.storage.StorageManager;

import java.lang.reflect.Field;

/**
 * 0.1.43.23: Setzt für einen Test einen {@link StorageManager} ohne Konstruktor als Singleton ein.
 *
 * <p>Der echte Konstruktor ruft {@code initDirectories()} und legt {@code /storage/emulated/0/Panoptes/...} an. Unter
 * Windows landet das im Wurzelverzeichnis des Testlaufwerks (etwa {@code F:\storage}); danach löst
 * {@code VolumeAliasTest} seine Pfade dorthin auf und wird rot. Tests, die über {@code RecordingsIndex.upsert} oder
 * sonst {@code StorageManager.getInstance()} erreichen, rufen deshalb im {@code @Before} {@link #einsetzen()} und im
 * {@code @After} {@link #zuruecksetzen()} auf. Die Attrappe hat keine Felder gesetzt; {@code upsert} fängt ihren Fehler
 * beim Einordnen des Volumes selbst ab. Der Gradle-Wächter {@code :app:storageWurzelWaechter} meldet jeden neuen Fall.
 */
public final class StorageManagerAttrappe {
    private Object vorher;

    public void einsetzen() throws Exception {
        Field feld = feld();
        vorher = feld.get(null);
        feld.set(null, ohneKonstruktor());
    }

    public void zuruecksetzen() throws Exception {
        feld().set(null, vorher);
        vorher = null;
    }

    private static Field feld() throws Exception {
        Field feld = StorageManager.class.getDeclaredField("instance");
        feld.setAccessible(true);
        return feld;
    }

    private static StorageManager ohneKonstruktor() throws Exception {
        Class<?> unsafeClass = Class.forName("sun.misc.Unsafe");
        Field unsafeField = unsafeClass.getDeclaredField("theUnsafe");
        unsafeField.setAccessible(true);
        Object unsafe = unsafeField.get(null);
        return (StorageManager) unsafeClass.getMethod("allocateInstance", Class.class)
                .invoke(unsafe, StorageManager.class);
    }
}
