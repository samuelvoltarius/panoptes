package at.greenchili.surfmate.navmap;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Shader;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import okhttp3.HttpUrl;
import okhttp3.Interceptor;
import okhttp3.MediaType;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * Luftbild für die native Karte (0.1.43.53): Orthofoto von basemap.at (CC BY 4.0), nur Österreich, nur zusätzlich zur
 * Community-Karte, ab Werk aus. Gegenstück zu {@code web/shared/luftbild.js}, gleiche Rechnung.
 *
 * <p>Jenseits der Grenze liefert basemap.at weiße Flächen. Deshalb hängt {@link #filter()} im Netz-Client der Karte:
 * Kacheln ganz außerhalb werden nicht angefragt (durchsichtige Kachel), Kacheln an der Grenze zugeschnitten.
 */
public final class Luftbild {

    private Luftbild() {}

    public static final String HOST = "mapsneu.wien.gv.at";
    static final String PFAD = "/basemap/bmaporthofoto30cm/normal/google3857/";
    public static final String KACHELN = "https://" + HOST + PFAD + "{z}/{y}/{x}.jpeg";
    public static final int MIN_ZOOM = 9;
    /** Zoom 20 gibt es nur in einzelnen Städten. */
    public static final int MAX_ZOOM = 19;
    static final String GRENZE_DATEI = "web/shared/oesterreich-grenze.json";

    public enum Lage { INNEN, AUSSEN, RAND }

    private static volatile Context app;
    private static volatile double[][] grenze;
    private static volatile byte[] leer;

    /** Vor dem ersten Laden aufrufen; liest selbst noch nichts. */
    public static void vorbereiten(Context c) { app = c.getApplicationContext(); }

    // ---------------------------------------------------------------- Rechnen (ohne Android)
    /** {@code {"ringe":[[lng,lat,…],…]}} → Ringe in Anteilen der Weltkarte (0..1). */
    static double[][] ringe(String json) throws org.json.JSONException {
        JSONArray a = new JSONObject(json).getJSONArray("ringe");
        double[][] aus = new double[a.length()][];
        for (int k = 0; k < aus.length; k++) {
            JSONArray r = a.getJSONArray(k);
            double[] p = new double[r.length()];
            for (int i = 0; i + 1 < p.length; i += 2) {
                double s = Math.sin(Math.toRadians(r.getDouble(i + 1)));
                p[i] = (r.getDouble(i) + 180) / 360;
                p[i + 1] = 0.5 - Math.log((1 + s) / (1 - s)) / (4 * Math.PI);
            }
            aus[k] = p;
        }
        return aus;
    }

    /** Lage der Kachel; im Zweifel RAND. */
    static Lage lage(double[][] ringe, int z, int x, int y) {
        double n = Math.pow(2, z), x0 = x / n, x1 = (x + 1) / n, y0 = y / n, y1 = (y + 1) / n;
        double cx = (x0 + x1) / 2, cy = (y0 + y1) / 2;
        boolean drin = false;
        for (double[] r : ringe) {
            double ax = r[r.length - 2], ay = r[r.length - 1];
            for (int i = 0; i < r.length; i += 2) {
                double bx = r[i], by = r[i + 1];
                if (Math.min(ax, bx) <= x1 && Math.max(ax, bx) >= x0 && Math.min(ay, by) <= y1 && Math.max(ay, by) >= y0) return Lage.RAND;
                if ((ay > cy) != (by > cy) && cx < (bx - ax) * (cy - ay) / (by - ay) + ax) drin = !drin;
                ax = bx; ay = by;
            }
        }
        return drin ? Lage.INNEN : Lage.AUSSEN;
    }

    /** Österreich als Vielecke in Bildpunkten der Kachel (0..256, mit 8 Punkten Rand abgeschnitten). */
    static List<double[]> vielecke(double[][] ringe, int z, int x, int y) {
        double n = Math.pow(2, z);
        List<double[]> aus = new ArrayList<>();
        for (double[] r : ringe) {
            double[] p = new double[r.length];
            for (int i = 0; i < r.length; i += 2) { p[i] = (r[i] * n - x) * 256; p[i + 1] = (r[i + 1] * n - y) * 256; }
            p = seite(seite(seite(seite(p, 0, -8, true), 0, 264, false), 1, -8, true), 1, 264, false);
            if (p.length >= 6) aus.add(p);
        }
        return aus;
    }

    private static double[] seite(double[] p, int achse, double wert, boolean unten) {
        int n = p.length, m = 0;
        if (n == 0) return p;
        double[] aus = new double[2 * n];
        double ax = p[n - 2], ay = p[n - 1];
        for (int i = 0; i < n; i += 2) {
            double bx = p[i], by = p[i + 1], a = achse == 1 ? ay : ax, b = achse == 1 ? by : bx;
            boolean aIn = unten ? a >= wert : a <= wert, bIn = unten ? b >= wert : b <= wert;
            if (aIn != bIn) { double t = (wert - a) / (b - a); aus[m++] = ax + (bx - ax) * t; aus[m++] = ay + (by - ay) * t; }
            if (bIn) { aus[m++] = bx; aus[m++] = by; }
            ax = bx; ay = by;
        }
        return java.util.Arrays.copyOf(aus, m);
    }

    /** {z, x, y} aus der Adresse einer Luftbildkachel, sonst null (jede andere Anfrage bleibt unberührt). */
    static int[] kachel(HttpUrl u) {
        if (!HOST.equals(u.host()) || !u.encodedPath().startsWith(PFAD)) return null;
        String[] t = u.encodedPath().substring(PFAD.length()).replace(".jpeg", "").split("/");
        try { return t.length == 3 ? new int[] {Integer.parseInt(t[0]), Integer.parseInt(t[2]), Integer.parseInt(t[1])} : null; }
        catch (NumberFormatException e) { return null; }
    }

    // ---------------------------------------------------------------- Netz
    public static Interceptor filter() {
        return chain -> {
            Request q = chain.request();
            int[] k = kachel(q.url());
            if (k == null) return chain.proceed(q);
            double[][] g = grenze();
            Lage l = lage(g, k[0], k[1], k[2]);
            if (l == Lage.AUSSEN) return bild(q, leer());
            Response r = chain.proceed(q);
            if (r.code() == 404) { r.close(); return bild(q, leer()); }
            if (l == Lage.INNEN || r.code() != 200 || r.body() == null) return r;
            byte[] roh = r.body().bytes();
            return r.newBuilder().removeHeader("Content-Length").removeHeader("Content-Type").removeHeader("ETag")
                    .body(ResponseBody.create(zuschneiden(roh, vielecke(g, k[0], k[1], k[2])), MediaType.get("image/png"))).build();
        };
    }

    private static Response bild(Request q, byte[] png) {
        return new Response.Builder().request(q).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .header("Cache-Control", "max-age=1209600").body(ResponseBody.create(png, MediaType.get("image/png"))).build();
    }

    private static double[][] grenze() throws IOException {
        double[][] g = grenze;
        if (g != null) return g;
        synchronized (Luftbild.class) {
            if (grenze == null) {
                if (app == null) throw new IOException("Luftbild: nicht vorbereitet");
                try (InputStream in = app.getAssets().open(GRENZE_DATEI)) {
                    ByteArrayOutputStream o = new ByteArrayOutputStream();
                    byte[] b = new byte[16384];
                    for (int n; (n = in.read(b)) > 0; ) o.write(b, 0, n);
                    grenze = ringe(new String(o.toByteArray(), StandardCharsets.UTF_8));
                } catch (org.json.JSONException e) { throw new IOException(e); }
            }
            return grenze;
        }
    }

    private static byte[] leer() {
        byte[] l = leer;
        if (l == null) leer = l = png(Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888));
        return l;
    }

    private static byte[] zuschneiden(byte[] roh, List<double[]> flaechen) throws IOException {
        Bitmap quelle = BitmapFactory.decodeByteArray(roh, 0, roh.length);
        if (quelle == null) throw new IOException("Luftbild: Kachel nicht lesbar");
        Bitmap ziel = Bitmap.createBitmap(quelle.getWidth(), quelle.getHeight(), Bitmap.Config.ARGB_8888);
        float f = quelle.getWidth() / 256f;
        Path p = new Path();
        p.setFillType(Path.FillType.EVEN_ODD);
        for (double[] v : flaechen) {
            p.moveTo((float) v[0] * f, (float) v[1] * f);
            for (int i = 2; i < v.length; i += 2) p.lineTo((float) v[i] * f, (float) v[i + 1] * f);
            p.close();
        }
        Paint farbe = new Paint(Paint.ANTI_ALIAS_FLAG);
        farbe.setShader(new BitmapShader(quelle, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP));
        new Canvas(ziel).drawPath(p, farbe);
        quelle.recycle();
        return png(ziel);
    }

    private static byte[] png(Bitmap b) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        b.compress(Bitmap.CompressFormat.PNG, 100, o);
        b.recycle();
        return o.toByteArray();
    }
}
