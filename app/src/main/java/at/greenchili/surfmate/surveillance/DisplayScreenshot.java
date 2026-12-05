package at.greenchili.surfmate.surveillance;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.PixelFormat;
import android.graphics.Point;
import android.graphics.Rect;
import android.media.Image;
import android.media.ImageReader;
import android.os.IBinder;
import android.view.Surface;

import at.greenchili.surfmate.logging.DaemonLogger;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.ByteBuffer;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * One-shot PNG capture of a whole display, for the "Take Screenshot" actions.
 *
 * <h3>Why not {@code screencap}</h3>
 * The shipped screenshot action shelled {@code screencap -d <id>}. On API 29 that {@code -d}
 * argument is a <b>PhysicalDisplayId</b> (resolved via {@code getPhysicalDisplayToken}), not the
 * logical DisplayManager id: {@code -d 0} is not reliably the panel (the internal display is used
 * only when {@code -d} is OMITTED), and the driver cluster is a VIRTUAL display which has no
 * physical token at all — so neither head-unit nor cluster capture could work that way.
 *
 * <p>Instead we use the mechanism {@link ClusterMirrorController} already proves on this device
 * (its primary MODE_DIRECT path): ask SurfaceFlinger to composite a display's <b>layer stack</b>
 * into an {@link ImageReader} we own via a throwaway {@code SurfaceControl} virtual display, then
 * encode the first non-empty frame as a PNG. That addresses displays by layer stack, which works
 * for the head unit (stack 0) and for the cluster's virtual display alike.
 */
public final class DisplayScreenshot {

    private static final DaemonLogger logger = DaemonLogger.getInstance("DisplayScreenshot");

    /** Head-unit SurfaceFlinger compositing stack — the default display is always 0. */
    public static final int HEAD_UNIT_STACK = 0;

    private static final String CAPTURE_DISPLAY_NAME = "SurfMateShot";
    private static final long FRAME_TIMEOUT_MS = 2000;
    private static final long COMPOSITOR_REARM_INTERVAL_MS = 400;
    // The cluster is a VIRTUAL display that only recomposites when its content
    // changes, so a static instrument view can take noticeably longer than the
    // head unit's physical panel to queue a non-blank frame. ClusterMirrorController
    // gets away with 1500ms because it decides on the FIRST frame; this path keeps
    // waiting for a non-blank one, so it needs a longer ceiling.
    private static final long VIRTUAL_FRAME_TIMEOUT_MS = 5000;

    private DisplayScreenshot() {}

    /** Outcome of a capture: either a written file, or the reason nothing was written. */
    public static final class Result {
        public final boolean ok;
        public final String path;
        public final String error;
        private Result(boolean ok, String path, String error) {
            this.ok = ok; this.path = path; this.error = error;
        }
        static Result success(String path) { return new Result(true, path, null); }
        static Result failure(String error) { return new Result(false, null, error); }
    }

    /**
     * Capture {@code stack} at {@code w}x{@code h} and write a PNG to {@code outFile}.
     *
     * <p>Runs synchronously (bounded by {@link #FRAME_TIMEOUT_MS}); callers must not invoke it on
     * a thread that cannot block briefly. The throwaway display + reader are always torn down.
     */
    public static Result capture(int stack, int w, int h, File outFile) {
        return capture(stack, w, h, outFile, FRAME_TIMEOUT_MS);
    }

    /** As {@link #capture(int,int,int,File)} with an explicit frame-wait ceiling. */
    public static Result capture(
            int stack, int w, int h, File outFile, long frameTimeoutMs) {
        String[] fehler = { null };
        Bitmap bitmap = stackBitmap(stack, w, h, frameTimeoutMs, fehler);
        if (bitmap == null) return Result.failure(fehler[0] == null ? "capture failed" : fehler[0]);
        try {
            return writePng(bitmap, outFile);
        } finally {
            try { bitmap.recycle(); } catch (Throwable ignored) {}
        }
    }

    /**
     * Layer-Stack-Weg ohne Datei: erstes nicht-schwarzes Bild als Bitmap (der Aufrufer gibt es frei), sonst null und
     * der Grund in {@code fehler[0]}.
     */
    private static Bitmap stackBitmap(int stack, int w, int h, long frameTimeoutMs, String[] fehler) {
        if (w <= 0 || h <= 0) { fehler[0] = "invalid capture size " + w + "x" + h; return null; }
        if (stack < 0) { fehler[0] = "unresolved display layer stack"; return null; }

        ImageReader reader = null;
        Object token = null;
        // ImageReader's callback needs a Looper and the caller's thread (an HTTP worker) has
        // none — passing a null Handler would throw. Short-lived thread, quit in finally.
        android.os.HandlerThread cbThread = new android.os.HandlerThread("SurfMateShotCb");
        cbThread.start();
        final CountDownLatch latch = new CountDownLatch(1);
        final java.util.concurrent.atomic.AtomicReference<Bitmap> shot =
                new java.util.concurrent.atomic.AtomicReference<>();
        // Frames delivered vs frames rejected as blank. Without these, "no frame
        // from display" covered three very different causes — the compositor never
        // queued anything (permission / wrong stack / display asleep), it queued
        // only black frames, or a frame arrived but the bitmap conversion failed —
        // and they need opposite fixes.
        final java.util.concurrent.atomic.AtomicInteger delivered =
                new java.util.concurrent.atomic.AtomicInteger();
        final java.util.concurrent.atomic.AtomicInteger blank =
                new java.util.concurrent.atomic.AtomicInteger();
        try {
            reader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2);
            reader.setOnImageAvailableListener(r -> {
                Image img = null;
                try {
                    img = r.acquireLatestImage();
                    if (img == null || shot.get() != null) return;
                    delivered.incrementAndGet();
                    // Skip all-black frames rather than saving the first thing that arrives.
                    // A createDisplay/applyDisplay pair can "succeed" and still deliver black
                    // (the reason the cluster mirror probes for exactly this), and the first
                    // composite of a fresh virtual display can land before real content —
                    // either would otherwise be written out and reported as a good screenshot.
                    // Keep consuming until the timeout; a genuinely black screen simply fails.
                    if (isBlank(img)) {
                        blank.incrementAndGet();
                        return;
                    }
                    Bitmap bitmap = toBitmap(img);
                    if (bitmap != null) {
                        if (shot.compareAndSet(null, bitmap)) {
                            latch.countDown();
                        } else {
                            bitmap.recycle();
                        }
                    }
                } catch (Throwable ignored) {
                } finally {
                    if (img != null) try { img.close(); } catch (Throwable ignored) {}
                }
            }, new android.os.Handler(cbThread.getLooper()));

            token = createDisplay();
            if (token == null) { fehler[0] = "SurfaceControl.createDisplay unavailable"; return null; }
            if (!applyDisplay(token, reader.getSurface(), stack, w, h)) {
                { fehler[0] = "display capture transaction failed"; return null; }
            }
            long deadline = android.os.SystemClock.elapsedRealtime() + frameTimeoutMs;
            int rearms = 0;
            while (shot.get() == null) {
                long remaining = deadline - android.os.SystemClock.elapsedRealtime();
                if (remaining <= 0) break;
                if (latch.await(Math.min(COMPOSITOR_REARM_INTERVAL_MS, remaining),
                        TimeUnit.MILLISECONDS)) {
                    break;
                }
                // A static virtual display can deliver one early blank frame and then never
                // invalidate again. Re-applying the same display transaction asks SurfaceFlinger
                // to composite the live layer stack again without tearing down the reader/token.
                if (shot.get() == null
                        && deadline - android.os.SystemClock.elapsedRealtime() > 0
                        && applyDisplay(token, reader.getSurface(), stack, w, h)) {
                    rearms++;
                }
            }
            if (shot.get() == null) {
                // Name WHICH failure this was; they need opposite fixes.
                int deliveredCount = delivered.get();
                int blankCount = blank.get();
                if (deliveredCount == 0) {
                    { fehler[0] = "no frame from display (stack " + stack
                            + ") — compositor queued nothing in "
                            + frameTimeoutMs + "ms after " + rearms
                            + " re-arm(s); the display may be asleep,"
                            + " the layer stack wrong, or capture not permitted"; return null; }
                }
                if (blankCount >= deliveredCount) {
                    { fehler[0] = "display (stack " + stack + ") produced "
                            + deliveredCount + " frame(s), all blank after " + rearms
                            + " re-arm(s) — the screen is off or nothing is composited"
                            + " onto that stack"; return null; }
                }
                { fehler[0] = "display (stack " + stack + ") produced "
                        + deliveredCount + " frame(s) (" + blankCount
                        + " blank) but none could be converted to a bitmap"; return null; }
            }
            if (rearms > 0) {
                logger.info("captured stack " + stack + " after " + rearms
                        + " compositor re-arm(s)");
            }
            return shot.getAndSet(null);
        } catch (SecurityException se) {
            { fehler[0] = "capture denied: " + se.getMessage(); return null; }
        } catch (Throwable t) {
            { fehler[0] = "capture failed: " + t.getMessage(); return null; }
        } finally {
            if (token != null) { detachDisplay(token); destroyDisplay(token); }
            if (reader != null) try { reader.close(); } catch (Throwable ignored) {}
            Bitmap bitmap = shot.get();
            if (bitmap != null) try { bitmap.recycle(); } catch (Throwable ignored) {}
            try { cbThread.quitSafely(); } catch (Throwable ignored) {}
        }
    }

    /**
     * Capture the head unit at its real panel size.
     *
     * <p>Prefers the direct API-29 path: {@code SurfaceControl.screenshot(IBinder token, Surface,
     * …)} composites the PHYSICAL display straight into our ImageReader — no throwaway virtual
     * display, so there is no "fresh VD's first composite is black" window and no layer-stack
     * guesswork (the panel token comes from {@code getInternalDisplayToken()}). Falls back to the
     * layer-stack createDisplay path (stack 0) when the token or the screenshot method is absent.
     */
    public static Result captureHeadUnit(Context ctx, File outFile) {
        Point size = headUnitSize(ctx);
        Result direct = capturePhysicalToImageReader(size.x, size.y, outFile);
        if (direct != null && direct.ok) {
            logger.info("head-unit shot via direct SurfaceControl.screenshot (" + size.x + "x" + size.y + ")");
            return direct;
        }
        // Fall back to compositing layer stack 0 via a throwaway display. Log why the direct
        // path didn't win so a device run distinguishes "method/token absent on this build"
        // (direct == null) from "tried and failed" (a permission denial or a black frame).
        logger.info("head-unit direct path " + (direct == null ? "unavailable — using layer-stack fallback"
                : "failed (" + direct.error + ") — using layer-stack fallback"));
        Result stack = capture(HEAD_UNIT_STACK, size.x, size.y, outFile);
        if (stack.ok) return stack;
        // Report the more specific of the two failures.
        return direct != null ? direct : stack;
    }

    /**
     * Capture the driver cluster. Only possible while an OEM projection is open — the fission
     * display does not exist otherwise, so there is genuinely nothing to capture.
     */
    public static Result captureCluster(Context ctx, File outFile) {
        BsNativeLayer.FissionDisplay fd = BsNativeLayer.resolveFissionDisplay();
        if (fd == null || fd.layerStack == BsNativeLayer.STACK_UNRESOLVED || fd.layerStack == 0) {
            return Result.failure("cluster display not active (open a cluster projection first)");
        }
        Point size = BsNativeLayer.clusterDisplaySize(ctx, fd);
        // Longer ceiling than the head unit: a virtual display recomposites only on
        // change, so a static instrument view can be slow to queue a real frame.
        return capture(fd.layerStack, size.x, size.y, outFile,
                VIRTUAL_FRAME_TIMEOUT_MS);
    }

    /**
     * Direct physical-display capture via API-29 {@code SurfaceControl.screenshot(IBinder token,
     * Surface consumer, Rect sourceCrop, int width, int height, boolean useIdentityTransform,
     * int rotation)}, which queues the composited frame straight onto our ImageReader Surface.
     *
     * <p>Returns null when this path is UNAVAILABLE on the platform (no internal-display token or
     * the method is absent) so the caller falls back; a non-null Result reflects an actual
     * attempt (success, or a definite failure like an all-black or timed-out capture).
     */
    private static Result capturePhysicalToImageReader(int w, int h, File outFile) {
        String[] fehler = { null };
        Bitmap bitmap = physicalBitmap(w, h, fehler);
        if (bitmap == null) return fehler[0] == null ? null : Result.failure(fehler[0]);
        try {
            return writePng(bitmap, outFile);
        } finally {
            try { bitmap.recycle(); } catch (Throwable ignored) {}
        }
    }

    /**
     * Direkter Weg ohne Datei. null mit {@code fehler[0] == null}: auf dieser Plattform nicht vorhanden (Rückfall);
     * null mit Grund: versucht und fehlgeschlagen. Ein Bitmap gibt der Aufrufer frei.
     */
    private static Bitmap physicalBitmap(int w, int h, String[] fehler) {
        Object token = internalDisplayToken();
        if (token == null) return null;   // no physical token → let the caller fall back
        java.lang.reflect.Method shot = physicalScreenshotMethod();
        if (shot == null) return null;    // overload absent → fall back

        ImageReader reader = null;
        android.os.HandlerThread cbThread = new android.os.HandlerThread("SurfMateShotDirect");
        cbThread.start();
        final CountDownLatch latch = new CountDownLatch(1);
        final Bitmap[] out = { null };
        try {
            reader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2);
            reader.setOnImageAvailableListener(r -> {
                Image img = null;
                try {
                    img = r.acquireLatestImage();
                    if (img == null || out[0] != null || latch.getCount() == 0) return;
                    if (isBlank(img)) return;   // same black-frame guard as the layer-stack path
                    out[0] = toBitmap(img);
                    if (out[0] != null) latch.countDown();
                } catch (Throwable ignored) {
                } finally {
                    if (img != null) try { img.close(); } catch (Throwable ignored) {}
                }
            }, new android.os.Handler(cbThread.getLooper()));

            // screenshot(token, consumer, sourceCrop, width, height, useIdentityTransform, rotation)
            shot.invoke(null, token, reader.getSurface(), new Rect(0, 0, w, h), w, h, false, 0);
            if (!latch.await(FRAME_TIMEOUT_MS, TimeUnit.MILLISECONDS) || out[0] == null) {
                fehler[0] = "no frame from physical display screenshot";
                return null;
            }
            Bitmap fertig = out[0];
            out[0] = null;   // gehört jetzt dem Aufrufer, nicht im finally freigeben
            return fertig;
        } catch (java.lang.reflect.InvocationTargetException ite) {
            Throwable cause = ite.getCause();
            logger.warn("direct screenshot threw: " + (cause != null ? cause.getMessage() : ite.getMessage()));
            fehler[0] = "direct capture failed: " + (cause != null ? cause.getMessage() : "unknown");
            return null;
        } catch (Throwable t) {
            logger.warn("direct screenshot failed: " + t.getMessage());
            fehler[0] = "direct capture failed: " + t.getMessage();
            return null;
        } finally {
            if (reader != null) try { reader.close(); } catch (Throwable ignored) {}
            if (out[0] != null) try { out[0].recycle(); } catch (Throwable ignored) {}
            try { cbThread.quitSafely(); } catch (Throwable ignored) {}
        }
    }

    /** Fernansicht: ein Bild des ganzen Zentraldisplays als JPEG im Speicher. */
    public static final class Jpeg {
        public final byte[] daten;
        public final int breite, hoehe, quelleBreite, quelleHoehe;
        public final String fehler;

        Jpeg(byte[] daten, int breite, int hoehe, int quelleBreite, int quelleHoehe, String fehler) {
            this.daten = daten;
            this.breite = breite;
            this.hoehe = hoehe;
            this.quelleBreite = quelleBreite;
            this.quelleHoehe = quelleHoehe;
            this.fehler = fehler;
        }
    }

    /**
     * Fernansicht (05.12.): ganzes Zentraldisplay – jede App, nicht nur Panoptes – als JPEG, verkleinert auf
     * {@code maxBreite}. Nie in eine Datei: das Bild bleibt im Speicher des Daemons und geht nur verschlüsselt raus.
     * Gleicher Weg wie {@link #captureHeadUnit} (direkt, sonst Layer-Stack 0). Ein schwarzes Display (aus) liefert
     * kein Bild, sondern einen Fehler.
     */
    public static Jpeg headUnitJpeg(Context ctx, int maxBreite, int qualitaet) {
        Point size = headUnitSize(ctx);
        String[] fehler = { null };
        Bitmap voll = physicalBitmap(size.x, size.y, fehler);
        if (voll == null) {
            String direkt = fehler[0];
            fehler[0] = null;
            voll = stackBitmap(HEAD_UNIT_STACK, size.x, size.y, FRAME_TIMEOUT_MS, fehler);
            if (voll == null) {
                return new Jpeg(null, 0, 0, size.x, size.y, direkt != null ? direkt : fehler[0]);
            }
        }
        Bitmap klein = null;
        try {
            int bw = Math.max(1, Math.min(maxBreite, voll.getWidth()));
            int bh = Math.max(1, Math.round(voll.getHeight() * (bw / (float) voll.getWidth())));
            klein = bw == voll.getWidth() ? voll : Bitmap.createScaledBitmap(voll, bw, bh, true);
            java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream(64 * 1024);
            if (!klein.compress(Bitmap.CompressFormat.JPEG, Math.max(1, Math.min(100, qualitaet)), o)) {
                return new Jpeg(null, 0, 0, size.x, size.y, "JPEG encode failed");
            }
            return new Jpeg(o.toByteArray(), klein.getWidth(), klein.getHeight(), voll.getWidth(), voll.getHeight(), null);
        } catch (Throwable t) {
            return new Jpeg(null, 0, 0, size.x, size.y, "JPEG failed: " + t.getMessage());
        } finally {
            if (klein != null && klein != voll) try { klein.recycle(); } catch (Throwable ignored) {}
            try { voll.recycle(); } catch (Throwable ignored) {}
        }
    }

    /** Größe des Zentraldisplays in Pixeln (für Eingaben der Fernansicht). */
    public static Point headUnitGroesse(Context ctx) {
        return headUnitSize(ctx);
    }

    /** The internal (panel) display token, or null if unavailable on this platform. */
    private static Object internalDisplayToken() {
        try {
            Class<?> sc = Class.forName("android.view.SurfaceControl");
            Object token = sc.getMethod("getInternalDisplayToken").invoke(null);
            if (token instanceof IBinder) return token;
        } catch (Throwable t) {
            logger.debug("getInternalDisplayToken unavailable: " + t.getMessage());
        }
        return null;
    }

    /** The API-29 {@code screenshot(IBinder,Surface,Rect,int,int,boolean,int)} overload, or null. */
    private static java.lang.reflect.Method physicalScreenshotMethod() {
        try {
            return Class.forName("android.view.SurfaceControl").getMethod("screenshot",
                    IBinder.class, Surface.class, Rect.class, int.class, int.class, boolean.class, int.class);
        } catch (Throwable t) {
            logger.debug("SurfaceControl.screenshot(token,surface,...) absent: " + t.getMessage());
            return null;
        }
    }

    /** Real head-unit panel size, falling back to this platform's 1920x1080 panel. */
    private static Point headUnitSize(Context ctx) {
        try {
            android.hardware.display.DisplayManager dm = (ctx == null) ? null
                    : (android.hardware.display.DisplayManager) ctx.getSystemService(Context.DISPLAY_SERVICE);
            android.view.Display d = (dm == null) ? null
                    : dm.getDisplay(android.view.Display.DEFAULT_DISPLAY);
            if (d != null) {
                Point p = new Point();
                d.getRealSize(p);
                if (p.x > 0 && p.y > 0) return p;
            }
        } catch (Throwable t) {
            logger.debug("headUnitSize failed: " + t.getMessage());
        }
        return new Point(1920, 1080);
    }

    /**
     * True if the frame is (near) uniformly black — a coarse sample.
     *
     * <p>An RGBA_8888 plane is [R,G,B,A,...] and a black-but-OPAQUE frame has A=0xFF, so summing
     * raw bytes including alpha would read ~64 average and call a black frame non-black. Sample
     * only R/G/B, walking the plane's pixel/row strides.
     */
    private static boolean isBlank(Image img) {
        try {
            Image.Plane[] planes = img.getPlanes();
            if (planes == null || planes.length == 0) return true;
            Image.Plane plane = planes[0];
            ByteBuffer buf = plane.getBuffer();
            if (buf == null) return true;
            int pixelStride = Math.max(1, plane.getPixelStride());
            int rowStride = Math.max(pixelStride, plane.getRowStride());
            int w = img.getWidth(), h = img.getHeight();
            // ~32x32 sample points is plenty to tell "some content" from "all black".
            int stepX = Math.max(1, w / 32), stepY = Math.max(1, h / 32);
            long sum = 0;
            int counted = 0;
            for (int y = 0; y < h; y += stepY) {
                int row = y * rowStride;
                for (int x = 0; x < w; x += stepX) {
                    int i = row + x * pixelStride;
                    if (i + 2 >= buf.limit()) break;
                    sum += (buf.get(i) & 0xFF) + (buf.get(i + 1) & 0xFF) + (buf.get(i + 2) & 0xFF);
                    counted++;
                }
            }
            if (counted == 0) return true;
            // Mean RGB per sampled pixel; a lit panel clears this trivially.
            return (sum / (double) counted) <= 3.0;
        } catch (Throwable t) {
            logger.debug("isBlank failed: " + t.getMessage());
            return false;   // can't tell → don't discard a possibly-good frame
        }
    }

    /** Copy an RGBA_8888 image out of the reader, honouring its row stride. */
    private static Bitmap toBitmap(Image img) {
        try {
            Image.Plane[] planes = img.getPlanes();
            if (planes == null || planes.length == 0) return null;
            Image.Plane plane = planes[0];
            ByteBuffer buf = plane.getBuffer();
            if (buf == null) return null;
            int w = img.getWidth(), h = img.getHeight();
            // A hardware buffer's rows are padded to its stride, so the bitmap must be created
            // stride-wide and then cropped — otherwise every row shears progressively.
            int pixelStride = Math.max(1, plane.getPixelStride());
            int rowStride = Math.max(pixelStride * w, plane.getRowStride());
            int padded = rowStride / pixelStride;
            Bitmap full = Bitmap.createBitmap(padded, h, Bitmap.Config.ARGB_8888);
            buf.rewind();
            full.copyPixelsFromBuffer(buf);
            if (padded == w) return full;
            Bitmap cropped = Bitmap.createBitmap(full, 0, 0, w, h);
            if (cropped != full) full.recycle();
            return cropped;
        } catch (Throwable t) {
            logger.warn("toBitmap failed: " + t.getMessage());
            return null;
        }
    }

    private static Result writePng(Bitmap bmp, File outFile) {
        try {
            File dir = outFile.getParentFile();
            if (dir != null && !dir.exists() && !dir.mkdirs()) {
                return Result.failure("could not create " + dir.getAbsolutePath());
            }
            try (FileOutputStream fos = new FileOutputStream(outFile)) {
                if (!bmp.compress(Bitmap.CompressFormat.PNG, 100, fos)) {
                    return Result.failure("PNG encode failed");
                }
                fos.flush();
            }
            if (outFile.length() == 0) return Result.failure("wrote an empty file");
            // World-readable: the daemon (UID 2000) writes it, the app UI reads it.
            try { outFile.setReadable(true, false); } catch (Throwable ignored) {}
            return Result.success(outFile.getAbsolutePath());
        } catch (Throwable t) {
            return Result.failure("write failed: " + t.getMessage());
        }
    }

    // ── SurfaceControl virtual-display reflection (mirrors ClusterMirrorController) ──

    private static Object createDisplay() {
        try {
            Class<?> sc = Class.forName("android.view.SurfaceControl");
            return sc.getMethod("createDisplay", String.class, boolean.class)
                    .invoke(null, CAPTURE_DISPLAY_NAME, false);   // secure=false
        } catch (Throwable t) {
            logger.warn("createDisplay failed: " + t.getMessage());
            return null;
        }
    }

    private static void destroyDisplay(Object token) {
        try {
            Class.forName("android.view.SurfaceControl")
                    .getMethod("destroyDisplay", IBinder.class).invoke(null, token);
        } catch (Throwable t) {
            logger.debug("destroyDisplay failed: " + t.getMessage());
        }
    }

    /** Drop SurfaceFlinger's producer reference before the display dies (see the mirror's
     *  teardown note — a dangling producer can take the native side down). */
    private static void detachDisplay(Object token) {
        try {
            Class<?> txCls = Class.forName("android.view.SurfaceControl$Transaction");
            Object tx = txCls.getDeclaredConstructor().newInstance();
            try { txCls.getMethod("setDisplaySurface", IBinder.class, Surface.class)
                    .invoke(tx, token, (Surface) null); } catch (Throwable ignored) {}
            txCls.getMethod("apply").invoke(tx);
            try { txCls.getMethod("close").invoke(tx); } catch (Throwable ignored) {}
        } catch (Throwable t) {
            logger.debug("detachDisplay failed: " + t.getMessage());
        }
    }

    /** Point a throwaway virtual display at {@code stack} and render it 1:1 into {@code out}. */
    private static boolean applyDisplay(Object token, Surface out, int stack, int w, int h) {
        try {
            Class<?> txCls = Class.forName("android.view.SurfaceControl$Transaction");
            Object tx = txCls.getDeclaredConstructor().newInstance();
            txCls.getMethod("setDisplaySurface", IBinder.class, Surface.class).invoke(tx, token, out);
            txCls.getMethod("setDisplayLayerStack", IBinder.class, int.class).invoke(tx, token, stack);
            Rect full = new Rect(0, 0, w, h);
            try {
                txCls.getMethod("setDisplayProjection", IBinder.class, int.class, Rect.class, Rect.class)
                        .invoke(tx, token, 0, full, full);
            } catch (Throwable ignored) { /* best-effort */ }
            try {
                txCls.getMethod("setDisplaySize", IBinder.class, int.class, int.class)
                        .invoke(tx, token, w, h);
            } catch (Throwable ignored) { /* best-effort */ }
            txCls.getMethod("apply").invoke(tx);
            try { txCls.getMethod("close").invoke(tx); } catch (Throwable ignored) {}
            return true;
        } catch (Throwable t) {
            logger.warn("applyDisplay failed: " + t.getMessage());
            return false;
        }
    }
}
