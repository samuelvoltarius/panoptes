package at.greenchili.surfmate.surveillance;

import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import org.junit.Test;

public class GpuDownscalerDirectInitContractTest {

    @Test
    public void directFboInitFailureReleasesPartialResources() throws IOException {
        String source = read("app/src/main/java/at/greenchili/surfmate/surveillance/GpuDownscaler.java");
        int method = source.indexOf("private void initDirectFbo()");
        assertTrue(method > 0);
        int catchPos = source.indexOf("Failed to init direct FBO", method);
        assertTrue(catchPos > method);
        String tail = source.substring(catchPos, catchPos + 120);
        assertTrue(tail.contains("releaseDirectResources()"));
    }

    private static String read(String relativePath) throws IOException {
        Path current = Paths.get(System.getProperty("user.dir")).toAbsolutePath();
        for (int depth = 0; depth < 6; depth++) {
            Path candidate = current.resolve(relativePath);
            if (Files.isRegularFile(candidate)) {
                return at.greenchili.surfmate.testutil.Quelltext.lies(candidate);
            }
            Path fromModule = current.resolve(relativePath.replaceFirst("^app/", ""));
            if (Files.isRegularFile(fromModule)) {
                return at.greenchili.surfmate.testutil.Quelltext.lies(fromModule);
            }
            current = at.greenchili.surfmate.testutil.RepoWurzel.hoch(current);
            if (current == null) break;
        }
        throw new IOException("Could not locate " + relativePath);
    }
}