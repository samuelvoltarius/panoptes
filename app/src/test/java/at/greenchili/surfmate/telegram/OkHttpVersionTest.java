package at.greenchili.surfmate.telegram;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import at.greenchili.surfmate.testutil.Quelltext;
import at.greenchili.surfmate.testutil.RepoWurzel;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import org.junit.Test;

/** 0.1.43.23 (upstream #1515): OkHttp 4.12.1 mit der aktualisierten Zertifikats-Sperrliste. */
public class OkHttpVersionTest {

    @Test
    public void laufzeitIst4121() {
        assertEquals("4.12.1", okhttp3.OkHttp.VERSION);
    }

    @Test
    public void buildSkriptPinntGenau4121() throws Exception {
        Path p = Paths.get(System.getProperty("user.dir")).toAbsolutePath().normalize();
        String gradle = null;
        while (p != null && gradle == null) {
            for (String rel : new String[] {"app/build.gradle.kts", "build.gradle.kts"}) {
                Path c = p.resolve(rel);
                if (Files.isRegularFile(c) && Quelltext.lies(c).contains("com.squareup.okhttp3:okhttp:")) {
                    gradle = Quelltext.lies(c);
                    break;
                }
            }
            p = RepoWurzel.hoch(p);
        }
        assertTrue("app/build.gradle.kts nicht gefunden", gradle != null);
        assertTrue(gradle.contains("implementation(\"com.squareup.okhttp3:okhttp:4.12.1\")"));
        assertFalse(gradle.contains("com.squareup.okhttp3:okhttp:4.12.0\""));
    }
}
