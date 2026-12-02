package at.greenchili.surfmate.ai;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import at.greenchili.surfmate.testutil.Quelltext;

import org.junit.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * Upstream #1473: TFLite 2.14 -> LiteRT 1.4.2. LiteRT keeps the package org.tensorflow.lite,
 * so YoloDetector and the parking-sign OCR (TfliteTextOcrBackend) build unchanged. Both must
 * still find every class they import, and the old coordinates must be gone (two runtimes
 * would bring two libtensorflowlite_jni.so).
 */
public class LiteRtUmstiegTest {

    @Test
    public void classesOfYoloAndOcrResolve() throws Exception {
        for (String c : new String[] {
                "org.tensorflow.lite.Interpreter",
                "org.tensorflow.lite.Interpreter$Options",
                "org.tensorflow.lite.DataType",
                "org.tensorflow.lite.support.common.FileUtil",
                "org.tensorflow.lite.support.common.ops.NormalizeOp",
                "org.tensorflow.lite.support.image.ImageProcessor",
                "org.tensorflow.lite.support.image.TensorImage",
                "org.tensorflow.lite.support.image.ops.ResizeOp",
                "org.tensorflow.lite.support.tensorbuffer.TensorBuffer"}) {
            assertNotNull(c, Class.forName(c, false, getClass().getClassLoader()));
        }
    }

    @Test
    public void onlyLiteRtCoordinatesInTheBuild() throws Exception {
        String gradle = Quelltext.lies(find("app/build.gradle.kts"));
        assertTrue(gradle.contains("implementation(\"com.google.ai.edge.litert:litert:1.4.2\")"));
        assertTrue(gradle.contains("implementation(\"com.google.ai.edge.litert:litert-support:1.4.2\")"));
        assertFalse(gradle.contains("org.tensorflow:tensorflow-lite"));
    }

    @Test
    public void ocrStillLoadsTheSameNativeLibrary() throws Exception {
        // LiteRT 1.4.2 ships the JNI library under the old name (checked in the built APK).
        String ocr = Quelltext.lies(find(
                "app/src/main/java/at/greenchili/surfmate/parking/signage/TfliteTextOcrBackend.java"));
        assertTrue(ocr.contains("System.loadLibrary(\"tensorflowlite_jni\")"));
        assertTrue(ocr.contains("import org.tensorflow.lite.Interpreter;"));
    }

    private static Path find(String relative) {
        Path p = Paths.get(relative);
        if (Files.exists(p)) return p;
        return Paths.get(relative.replaceFirst("^app/", ""));
    }
}
