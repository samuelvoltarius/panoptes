package at.greenchili.surfmate.sprache.cloud;

import org.json.JSONObject;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

/**
 * Eine kurze WebSocket-Sitzung mit einem Realtime-Anbieter: nach dem Öffnen die Nachrichten senden, Ereignisse sammeln,
 * bis {@code ende} zutrifft oder die Zeit abläuft. Im Test nachgebaut (kein Netz).
 */
public interface Echtzeit {

    List<JSONObject> sitzung(String url, Map<String, String> kopf, List<JSONObject> senden, Predicate<JSONObject> ende,
                             long maxMs) throws IOException;

    /** Echter Weg über OkHttp (nur wss://). Höchstens 4 MB Ereignisse, dann Abbruch. */
    final class Echt implements Echtzeit {
        static final int MAX_BYTES = 4 * 1024 * 1024;

        @Override
        public List<JSONObject> sitzung(String url, Map<String, String> kopf, List<JSONObject> senden,
                                        Predicate<JSONObject> ende, long maxMs) throws IOException {
            if (url == null || !url.startsWith("wss://")) throw new IOException("nur wss");
            final List<JSONObject> ereignisse = new ArrayList<>();
            final CountDownLatch fertig = new CountDownLatch(1);
            final int[] bytes = {0};
            final IOException[] fehler = {null};
            okhttp3.OkHttpClient c = new okhttp3.OkHttpClient.Builder()
                    .connectTimeout(5, TimeUnit.SECONDS).readTimeout(maxMs, TimeUnit.MILLISECONDS).build();
            okhttp3.Request.Builder r = new okhttp3.Request.Builder().url(url);
            for (Map.Entry<String, String> e : kopf.entrySet()) r.header(e.getKey(), e.getValue());
            okhttp3.WebSocket ws = c.newWebSocket(r.build(), new okhttp3.WebSocketListener() {
                @Override public void onOpen(okhttp3.WebSocket s, okhttp3.Response antwort) {
                    for (JSONObject n : senden) s.send(n.toString());
                }

                @Override public void onMessage(okhttp3.WebSocket s, String text) {
                    synchronized (ereignisse) {
                        bytes[0] += text.length();
                        if (bytes[0] > MAX_BYTES) { fehler[0] = new IOException("zu gross"); fertig.countDown(); return; }
                        try {
                            JSONObject e = new JSONObject(text);
                            ereignisse.add(e);
                            if (ende.test(e)) fertig.countDown();
                        } catch (Exception ignored) {
                            // kaputtes Ereignis: überspringen
                        }
                    }
                }

                @Override public void onFailure(okhttp3.WebSocket s, Throwable t, okhttp3.Response antwort) {
                    int status = antwort == null ? 0 : antwort.code();
                    fehler[0] = new IOException(status == 0 ? "netz" : "status " + status);
                    fertig.countDown();
                }

                @Override public void onClosed(okhttp3.WebSocket s, int code, String grund) { fertig.countDown(); }
            });
            try {
                if (!fertig.await(maxMs, TimeUnit.MILLISECONDS)) throw new IOException("zeit");
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("unterbrochen");
            } finally {
                ws.close(1000, null);
                c.dispatcher().executorService().shutdown();
            }
            if (fehler[0] != null) throw fehler[0];
            synchronized (ereignisse) {
                return new ArrayList<>(ereignisse);
            }
        }
    }
}
