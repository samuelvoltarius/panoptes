package at.greenchili.surfmate.automation.action;

import at.greenchili.surfmate.automation.AutomationAction;
import at.greenchili.surfmate.automation.HttpExternEinstellungen;
import at.greenchili.surfmate.automation.HttpExternRegel;
import at.greenchili.surfmate.automation.TextInterpolator;
import at.greenchili.surfmate.automation.type.EnumType;
import at.greenchili.surfmate.automation.type.StringType;
import at.greenchili.surfmate.automation.type.Type;
import at.greenchili.surfmate.automation.value.Label;
import at.greenchili.surfmate.server.Messages;

import org.json.JSONObject;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

/**
 * P3 (06.12.2026): Regel-Aktion „HTTP an fremde Adresse“ (Webhook). Ab Werk aus; nur https, nur Rechner aus der
 * Zielliste, nie ins eigene Netz, keine Umleitungen, 5 s Zeitlimit, höchstens 30 Aufrufe je Minute. Die Regeln stehen
 * in {@link HttpExternRegel}; Schalter, Zielliste und geheime Kopfzeile in {@link HttpExternEinstellungen}.
 *
 * <p>Bewusst KEINE {@link ApiAction}: die geht nur an den eigenen Server über die Erlaubnisliste. Für die KI ist diese
 * Aktion wie jede neue gesperrt (KI-Erlaubnisliste). Im Log stehen nur Methode, Rechnername und Ergebnis.
 */
public class HttpExternAction extends BaseAction {
    private static final String TYPE = "httpExtern";
    private static final HttpExternRegel.Takt TAKT = new HttpExternRegel.Takt();

    private final Label label;
    private final String description;
    private final List<Type> variables = List.of(
            new StringType(new Label("url", "luecken.http_url"), HttpExternRegel.MAX_URL, "luecken.http_warnung"),
            new EnumType(new Label("method", "luecken.http_methode"),
                    new Label("POST", "luecken.http_post"),
                    new Label("GET", "luecken.http_get"),
                    new Label("PUT", "luecken.http_put")),
            new StringType(new Label("body", "luecken.http_koerper"), HttpExternRegel.MAX_KOERPER));

    public HttpExternAction(Label label, String description) {
        this.label = label;
        this.description = description;
    }

    public String getType() { return TYPE; }
    public Label getLabel() { return label; }
    public String getDescription() { return Messages.get(description); }
    public List<Type> getVariables() { return variables; }

    public void trigger(AutomationAction automationAction) {
        triggerWithResult(automationAction);
    }

    @Override
    public boolean triggerWithResult(AutomationAction automationAction) {
        Map<String, Object> vars = automationAction.getVariables();
        String methode = HttpExternRegel.methode(str(vars.get("method")));
        JSONObject cfg = HttpExternEinstellungen.abschnitt();
        String url = TextInterpolator.interpolate(str(vars.get("url")));
        HttpExternRegel.Pruefung p = HttpExternRegel.pruefe(url, HttpExternEinstellungen.aktiv(cfg),
                HttpExternEinstellungen.ziele(cfg));
        if (!p.ok()) {
            logger.warn(HttpExternRegel.logZeile(methode, p.host, p.grund));
            return false;
        }
        if (methode == null) {
            logger.warn(HttpExternRegel.logZeile("?", p.host, HttpExternRegel.UNGUELTIG));
            return false;
        }
        String koerper = "GET".equals(methode) ? null : TextInterpolator.interpolate(str(vars.get("body")));
        if (koerper != null && koerper.length() > HttpExternRegel.MAX_KOERPER) {
            logger.warn(HttpExternRegel.logZeile(methode, p.host, HttpExternRegel.ZU_GROSS));
            return false;
        }
        if (!TAKT.darf(System.currentTimeMillis())) {
            logger.warn(HttpExternRegel.logZeile(methode, p.host, HttpExternRegel.TAKT));
            return false;
        }
        try {
            if (!HttpExternRegel.alleErlaubt(InetAddress.getAllByName(p.host))) {
                logger.warn(HttpExternRegel.logZeile(methode, p.host, HttpExternRegel.EIGENES_NETZ));
                return false;
            }
        } catch (Exception e) {
            logger.warn(HttpExternRegel.logZeile(methode, p.host, "nicht_aufloesbar"));
            return false;
        }
        javax.net.ssl.HttpsURLConnection c = null;
        try {
            c = (javax.net.ssl.HttpsURLConnection) p.uri.toURL().openConnection();
            c.setInstanceFollowRedirects(false);
            c.setConnectTimeout(HttpExternRegel.ZEITLIMIT_MS);
            c.setReadTimeout(HttpExternRegel.ZEITLIMIT_MS);
            c.setUseCaches(false);
            c.setRequestMethod(methode);
            c.setRequestProperty("User-Agent", "Panoptes-Regel");
            String[] kopf = HttpExternEinstellungen.kopf(cfg, p.host);
            if (kopf != null) c.setRequestProperty(kopf[0], kopf[1]);
            if (koerper != null) {
                byte[] b = koerper.getBytes(StandardCharsets.UTF_8);
                c.setDoOutput(true);
                c.setFixedLengthStreamingMode(b.length);
                c.setRequestProperty("Content-Type", HttpExternRegel.inhaltstyp(koerper));
                try (OutputStream o = c.getOutputStream()) { o.write(b); }
            }
            int status = c.getResponseCode();
            // Antwort höchstens 1 KB lesen und verwerfen (Verbindung sauber beenden), nie loggen.
            try (InputStream in = status >= 400 ? c.getErrorStream() : c.getInputStream()) {
                if (in != null) {
                    byte[] puffer = new byte[1024];
                    in.read(puffer);
                }
            } catch (Exception ignored) { }
            boolean ok = status >= 200 && status < 300;
            if (ok) logger.info(HttpExternRegel.logZeile(methode, p.host, String.valueOf(status)));
            else logger.warn(HttpExternRegel.logZeile(methode, p.host, String.valueOf(status)));
            return ok;
        } catch (Exception e) {
            // Nur die Art des Fehlers, nie die Meldung (könnte die Adresse enthalten).
            logger.warn(HttpExternRegel.logZeile(methode, p.host, e.getClass().getSimpleName()));
            return false;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private static String str(Object o) { return o == null ? null : o.toString().trim(); }
}
