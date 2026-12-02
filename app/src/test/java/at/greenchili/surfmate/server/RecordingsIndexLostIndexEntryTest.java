package at.greenchili.surfmate.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import at.greenchili.surfmate.testutil.StorageManagerAttrappe;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.File;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Upstream #1404: a secondary index that lost a row's entry makes every DELETE spin in H2
 * (90112 wrapped in a lock timeout). The index rebuilds its secondary indexes once and
 * retries; a row that still cannot be deleted is skipped until restart. The healthy path
 * must stay a plain DELETE.
 */
public class RecordingsIndexLostIndexEntryTest {
    private Connection real;
    private final StorageManagerAttrappe storage = new StorageManagerAttrappe();

    /** {@code upsert} erreicht {@code StorageManager.getInstance()}; ohne Attrappe entstünde unter Windows {@code \storage} (siehe {@link StorageManagerAttrappe}). */
    @Before
    public void storageAttrappe() throws Exception {
        storage.einsetzen();
    }

    @After
    public void close() throws Exception {
        if (real != null) real.close();
        storage.zuruecksetzen();
    }

    @Test
    public void healthyDeleteRunsOnceWithoutRebuild() throws Exception {
        Fixture f = fixture("healthy", 0, 0);
        assertTrue(f.index.removeById(f.id));
        assertEquals(1, f.deletes.get());
        assertFalse(rebuildTried(f.index));
        assertEquals(0, count());
    }

    @Test
    public void lostSecondaryEntryRebuildsIndexesOnceAndDeletes() throws Exception {
        Fixture f = fixture("repair", 1, 90112);
        assertTrue(f.index.removeById(f.id));
        assertEquals(2, f.deletes.get());
        assertTrue(rebuildTried(f.index));
        assertEquals(0, count());
        assertEquals(new HashSet<>(java.util.Arrays.asList(upper(RecordingsIndexSchema.SECONDARY_INDEXES))),
                secondaryIndexes());
    }

    @Test
    public void stillDamagedRowIsSkippedUntilRestart() throws Exception {
        Fixture f = fixture("still", Integer.MAX_VALUE, 90112);
        assertFalse(f.index.removeById(f.id));
        assertEquals(2, f.deletes.get());
        assertFalse(f.index.removeById(f.id));
        assertEquals("no further DELETE for a skipped row", 2, f.deletes.get());
        assertEquals(1, count());
    }

    @Test
    public void damagedPrimaryIndexIsNotRebuilt() throws Exception {
        Fixture f = fixture("primary", Integer.MAX_VALUE, 90143);
        assertFalse(f.index.removeById(f.id));
        assertEquals(1, f.deletes.get());
        assertFalse(rebuildTried(f.index));
    }

    @Test
    public void lostIndexCodeIsFoundInTheCauseChainOnly() {
        SQLException wrapped = new SQLException("timeout", "HYT00", 50200,
                new SQLException("row not found", "90112", 90112));
        assertEquals(90112, RecordingsIndex.lostIndexEntryCode(wrapped));
        assertEquals(0, RecordingsIndex.lostIndexEntryCode(new SQLException("x", "HYT00", 50200)));
        assertEquals(0, RecordingsIndex.lostIndexEntryCode(new RuntimeException("other")));
        assertEquals(0, RecordingsIndex.lostIndexEntryCode(null));
    }

    // --- fixture ---

    private static final class Fixture {
        RecordingsIndex index;
        String id;
        AtomicInteger deletes = new AtomicInteger();
    }

    /** DELETE statements fail {@code failures} times with {@code code} inside a lock timeout. */
    private Fixture fixture(String name, int failures, int code) throws Exception {
        Class.forName("org.h2.Driver");
        real = DriverManager.getConnection("jdbc:h2:mem:lostidx_" + name + ";DB_CLOSE_DELAY=-1", "sa", "");
        RecordingsIndexSchema.ensure(real);
        Fixture f = new Fixture();
        Connection proxy = (Connection) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{Connection.class}, (p, m, args) -> {
                    Object result;
                    try {
                        result = m.invoke(real, args);
                    } catch (InvocationTargetException e) {
                        throw e.getCause();
                    }
                    if (m.getName().equals("prepareStatement") && args != null
                            && String.valueOf(args[0]).startsWith("DELETE FROM recordings")) {
                        PreparedStatement ps = (PreparedStatement) result;
                        return Proxy.newProxyInstance(getClass().getClassLoader(),
                                new Class<?>[]{PreparedStatement.class}, (q, n, a) -> {
                                    if (n.getName().equals("executeUpdate")) {
                                        int attempt = f.deletes.incrementAndGet();
                                        if (attempt <= failures) {
                                            throw new SQLException("lock timeout", "HYT00", 50200,
                                                    new SQLException("lost entry", String.valueOf(code), code));
                                        }
                                    }
                                    try {
                                        return n.invoke(ps, a);
                                    } catch (InvocationTargetException e) {
                                        throw e.getCause();
                                    }
                                });
                    }
                    return result;
                });
        Constructor<RecordingsIndex> constructor = RecordingsIndex.class.getDeclaredConstructor();
        constructor.setAccessible(true);
        f.index = constructor.newInstance();
        set(f.index, "connection", proxy);
        set(f.index, "initialized", true);
        set(f.index, "everInitialized", true);
        Path dir = Files.createTempDirectory("lostidx");
        File clip = dir.resolve("event_20261201_120000.mp4").toFile();
        Files.write(clip.toPath(), "video".getBytes(StandardCharsets.UTF_8));
        assertTrue(f.index.upsert(clip));
        f.id = RecordingIdentity.fromFile(clip).recordingId;
        return f;
    }

    private int count() throws Exception {
        try (ResultSet rs = real.createStatement().executeQuery("SELECT COUNT(*) FROM recordings")) {
            rs.next();
            return rs.getInt(1);
        }
    }

    private Set<String> secondaryIndexes() throws Exception {
        Set<String> names = new HashSet<>();
        try (ResultSet rs = real.createStatement().executeQuery(
                "SELECT INDEX_NAME FROM INFORMATION_SCHEMA.INDEXES WHERE TABLE_NAME='RECORDINGS'"
                        + " AND INDEX_NAME LIKE 'IDX_REC_%'")) {
            while (rs.next()) names.add(rs.getString(1));
        }
        return names;
    }

    private static String[] upper(String[] in) {
        String[] out = new String[in.length];
        for (int i = 0; i < in.length; i++) out[i] = in[i].toUpperCase(java.util.Locale.ROOT);
        return out;
    }

    private static boolean rebuildTried(RecordingsIndex index) throws Exception {
        Field field = RecordingsIndex.class.getDeclaredField("secondaryIndexRebuildTried");
        field.setAccessible(true);
        return field.getBoolean(index);
    }

    private static void set(Object target, String name, Object value) throws Exception {
        Field field = RecordingsIndex.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }
}
