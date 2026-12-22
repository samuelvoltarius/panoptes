package at.greenchili.surfmate.ui.recording;

import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import org.junit.Test;

/** Media-URLs der Aufnahmen bleiben an den indizierten Speicher gebunden (die native Liste ist seit 0.1.43.49 weg). */
public class RecordingModernizationContractTest {

    @Test
    public void daemonMediaUrlsStayQualifiedToTheIndexedVolume() throws IOException {
        String index = read(
                "app/src/main/java/at/greenchili/surfmate/server/RecordingsIndex.java");
        String handler = read(
                "app/src/main/java/at/greenchili/surfmate/server/RecordingsApiHandler.java");

        assertTrue(index.contains(
                "rec.put(\"videoUrl\", \"/video/id/\" + recordingId);"));
        assertTrue(index.contains(
                "rec.put(\"thumbnailUrl\", \"/thumb/id/\" + recordingId);"));
        assertTrue(index.contains(
                "rec.put(\"eventUrl\", \"/api/events/id/\" + recordingId);"));
        assertTrue(index.contains("String mediaQuery = mediaPathQuery(absPath);"));
        assertTrue(index.contains(
                "rec.put(\"legacyVideoUrl\", \"/video/\" + name + mediaQuery);"));
        assertTrue(index.contains(
                "rec.put(\"legacyThumbnailUrl\", \"/thumb/\" + name + mediaQuery);"));
        assertTrue(handler.contains(
                "serveThumbnail(out, filename, mediaRequestedPath(path));"));
        assertTrue(handler.contains(
                "deleteRecording(out, filename, mediaRequestedPath(path));"));
        assertTrue(handler.contains(
                "serveEventTimeline(out, filename, mediaRequestedPath(path));"));
        assertTrue(handler.contains("isAllowedRecordingPath(requested)"));
    }

    private static String read(String relativePath) throws IOException {
        Path current = Paths.get(System.getProperty("user.dir")).toAbsolutePath().normalize();
        while (current != null) {
            Path candidate = current.resolve(relativePath);
            if (Files.isRegularFile(candidate)) {
                return new String(Files.readAllBytes(candidate), StandardCharsets.UTF_8);
            }
            Path fromModule = current.resolve(relativePath.replaceFirst("^app/", ""));
            if (Files.isRegularFile(fromModule)) {
                return new String(Files.readAllBytes(fromModule), StandardCharsets.UTF_8);
            }
            current = at.greenchili.surfmate.testutil.RepoWurzel.hoch(current);
        }
        throw new AssertionError("Could not locate repository file: " + relativePath);
    }
}
