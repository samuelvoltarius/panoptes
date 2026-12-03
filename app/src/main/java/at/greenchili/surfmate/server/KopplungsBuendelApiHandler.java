package at.greenchili.surfmate.server;

import at.greenchili.surfmate.auth.KopplungsBuendel;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.OutputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 0.1.43.28 „Alles verbinden“ ({@link KopplungsBuendel}): ein Knopf für Handy, EV-Cockpit und Home Assistant.
 *
 * <ul>
 *   <li>{@code GET  /api/kopplung/buendel/arten} – Arten, erlaubte und empfohlene Rechte (für die Karte).</li>
 *   <li>{@code POST /api/kopplung/buendel} {@code {geraete:{handy:[…]|null, cockpit:[…], homeassistant:[…]}}} – am Auto
 *       sofort mit Codes; aus der Ferne (Login) wartend mit Prüfzahl.</li>
 *   <li>{@code GET  /api/kopplung/buendel/b-<hex>} – Stand; die Codes genau einmal nach dem Erlauben.</li>
 *   <li>{@code GET  /api/kopplung/buendel/wartend} – wartendes Bündel für die Karte am Auto (ohne Codes).</li>
 *   <li>{@code POST /api/kopplung/buendel/b-<hex>/erlauben|ablehnen} – <b>nur direkt am Auto</b>.</li>
 *   <li>{@code POST /api/kopplung/buendel/b-<hex>/abbrechen} – verwirft alle Codes (Display oder Login).</li>
 * </ul>
 * Alles nur Display oder voller Login: Der Pfad liegt unter {@code /api/kopplung/}, ExternGuard (Erlaubnisliste) und
 * WebHandyGuard sperren ihn für Kopplungen und Handy-Web; hier noch einmal doppelt. Antworten {@code no-store}.
 */
public final class KopplungsBuendelApiHandler {

    private KopplungsBuendelApiHandler() {}

    public static final String BASIS = "/api/kopplung/buendel";

    /** Wirkung nach außen (im Test ersetzbar). */
    interface Umgebung {
        default boolean direktAmAuto() { return AuthMiddleware.isDirektAmAuto(); }
        default boolean fremd() { return AuthMiddleware.isExternRequest() || AuthMiddleware.isHandyWebRequest(); }
        default long jetzt() { return System.currentTimeMillis(); }
        /** Panoptes mit Planer-Konto verbunden (Geräte-Schlüssel Typ auto)? */
        default boolean planerVerbunden() {
            try { return at.greenchili.surfmate.planer.KopplungsAngebot.verbunden(); } catch (Throwable t) { return false; }
        }
        /** Cockpit-Code ins Planer-Postfach legen, im Hintergrund; Ergebnis an das Bündel melden. */
        default void planerZustellen(KopplungsBuendel kb, String ref, String code, String adresse) {
            Thread t = new Thread(() -> {
                String st;
                try {
                    st = at.greenchili.surfmate.planer.KopplungsAngebot.ablegen(code, adresse, KopplungsBuendel.CODE_MS);
                } catch (Throwable e) {
                    st = "netz";
                }
                kb.planerZugestellt(ref, st);
            }, "buendel-planer");
            t.setDaemon(true);
            t.start();
        }
        /** Wie viele Kopplungen je Art schon bestehen (für „schon verbunden“, nur Zahlen, keine Namen). */
        default Map<String, Integer> vorhanden() {
            Map<String, Integer> m = new LinkedHashMap<>();
            try {
                JSONArray l = at.greenchili.surfmate.auth.Kopplungen.get().alle(jetzt());
                for (int i = 0; i < l.length(); i++) {
                    String a = l.optJSONObject(i) == null ? "" : l.optJSONObject(i).optString("art", "");
                    if (KopplungsBuendel.ARTEN.contains(a)) m.put(a, m.containsKey(a) ? m.get(a) + 1 : 1);
                }
            } catch (Throwable ignored) { }
            return m;
        }
        default KopplungsBuendel buendel() { return KopplungsBuendel.get(); }
        /** Brücke für das Handy: {brueckeEin, brueckeEinmal?, brueckeEinmalGrund} wie {@code /api/kopplung/code}. */
        default JSONObject bruecke(long bis) {
            JSONObject o = new JSONObject();
            boolean ein = false;
            String grund = "aus";
            try {
                at.greenchili.surfmate.bruecke.Bruecke b = at.greenchili.surfmate.bruecke.Bruecke.get();
                ein = b.ein();
                if (ein) {
                    String e = b.einmalAnlegen(bis);
                    if (e != null) o.put("brueckeEinmal", e);
                    grund = e != null ? null : "kein_internet";
                }
            } catch (Throwable t) {
                grund = ein ? "kein_internet" : "aus";
            }
            try {
                o.put("brueckeEin", ein).put("brueckeEinmalGrund", grund == null ? JSONObject.NULL : grund);
            } catch (Exception ignored) { }
            return o;
        }
    }

    static volatile Umgebung umgebung = new Umgebung() { };

    public static boolean handle(String method, String path, String body, OutputStream out) throws Exception {
        String p = path.contains("?") ? path.substring(0, path.indexOf('?')) : path;
        if (!p.equals(BASIS) && !p.startsWith(BASIS + "/")) return false;
        Umgebung u = umgebung;
        if (u.fremd()) return send(out, 403, fehler("nicht_fuer_kopplung"));
        long now = u.jetzt();
        KopplungsBuendel kb = u.buendel();

        if (p.equals(BASIS + "/arten") && "GET".equals(method)) {
            return send(out, 200, arten(u.direktAmAuto(), u.vorhanden()).put("planerKonto", u.planerVerbunden()));
        }

        if (p.equals(BASIS) && "POST".equals(method)) {
            Map<String, List<String>> wahl = new LinkedHashMap<>();
            boolean ueberPlaner = false;
            String adresse = null;
            try {
                JSONObject rumpf = new JSONObject(body == null || body.isEmpty() ? "{}" : body);
                ueberPlaner = rumpf.optBoolean("cockpitUeberPlaner", false);
                // nur Ziel-Adresse für das Cockpit (Tailnet-Name bzw. WLAN); gibt kein Recht, das gibt nur der Code
                String adr = rumpf.optString("adresse", "").trim();
                if (adr.matches("^https?://[A-Za-z0-9.\\-\\[\\]:]{1,120}$")) adresse = adr;
                JSONObject g = rumpf.optJSONObject("geraete");
                if (g != null) {
                    for (java.util.Iterator<String> it = g.keys(); it.hasNext(); ) {
                        String art = it.next();
                        Object v = g.opt(art);
                        if (v instanceof JSONArray) {
                            List<String> r = new ArrayList<>();
                            JSONArray a = (JSONArray) v;
                            for (int i = 0; i < a.length(); i++) r.add(a.optString(i));
                            wahl.put(art, r);
                        } else if (v == null || v == JSONObject.NULL || Boolean.TRUE.equals(v)) {
                            wahl.put(art, null);   // empfohlenes Paket
                        }
                    }
                }
            } catch (Exception e) {
                return send(out, 400, fehler("rumpf"));
            }
            boolean direkt = u.direktAmAuto();
            if (ueberPlaner && !u.planerVerbunden()) return send(out, 409, fehler("kein_planer_konto"));
            KopplungsBuendel.Neu n = kb.anlegen(wahl, direkt, ueberPlaner, now);
            if (n.grund != null) return send(out, 400, fehler(n.grund));
            synchronized (ADRESSEN) { ADRESSEN.put(n.ref, adresse); }
            zustellen(u, kb, now);
            JSONObject r = new JSONObject().put("ok", true).put("ref", n.ref).put("gueltigBis", n.gueltigBis);
            if (n.codes != null) {
                r.put("status", "bereit").put("codes", new JSONObject(n.codes));
                if (n.codes.containsKey("handy")) mische(r, u.bruecke(n.gueltigBis));
            } else {
                r.put("status", "wartet").put("pruefzahl", n.pruefzahl);
            }
            return send(out, 200, r);
        }

        if (p.equals(BASIS + "/wartend") && "GET".equals(method)) {
            JSONObject w = kb.wartendes(now);
            return send(out, 200, new JSONObject().put("buendel", w == null ? JSONObject.NULL : w));
        }

        String rest = p.length() > BASIS.length() + 1 ? p.substring(BASIS.length() + 1) : "";
        if (rest.matches(KopplungsBuendel.REF_MUSTER) && "GET".equals(method)) {
            JSONObject s = kb.stand(rest, now);
            JSONObject c = s.optJSONObject("codes");
            if (c != null && c.has("handy")) mische(s, u.bruecke(s.optLong("gueltigBis", now + KopplungsBuendel.CODE_MS)));
            return send(out, 200, s);
        }
        if (rest.matches(KopplungsBuendel.REF_MUSTER + "/abbrechen") && "POST".equals(method)) {
            KopplungsBuendel.Entscheid e = kb.abbrechen(rest.substring(0, rest.indexOf('/')), now);
            int st = e == KopplungsBuendel.Entscheid.OK ? 200 : e == KopplungsBuendel.Entscheid.UNBEKANNT ? 404 : 409;
            return send(out, st, new JSONObject().put("ok", st == 200).put("ergebnis", e.name().toLowerCase(java.util.Locale.ROOT)));
        }
        if (rest.matches(KopplungsBuendel.REF_MUSTER + "/(erlauben|ablehnen)") && "POST".equals(method)) {
            // Die eine Bestätigung gilt nur am Auto selbst: Login aus der Ferne, Brücke, Tailscale reichen nicht
            if (!u.direktAmAuto()) return send(out, 403, fehler("nur_am_auto"));
            String ref = rest.substring(0, rest.indexOf('/'));
            KopplungsBuendel.Entscheid e = kb.entscheiden(ref, rest.endsWith("/erlauben"), now);
            if (e == KopplungsBuendel.Entscheid.OK) zustellen(u, kb, now);
            int st = e == KopplungsBuendel.Entscheid.OK ? 200 : e == KopplungsBuendel.Entscheid.UNBEKANNT ? 404 : 409;
            return send(out, st, new JSONObject().put("ok", st == 200).put("ergebnis", e.name().toLowerCase(java.util.Locale.ROOT)));
        }
        return send(out, 404, fehler("unbekannt"));
    }

    /** Adresse je Bündel für das Planer-Angebot (nur das jüngste zählt; klein gehalten). */
    private static final Map<String, String> ADRESSEN = new LinkedHashMap<String, String>() {
        @Override protected boolean removeEldestEntry(Map.Entry<String, String> e) { return size() > 4; }
    };

    /** Ist das Bündel bereit und soll der Cockpit-Code über das Planer-Konto gehen: genau einmal zustellen. */
    private static void zustellen(Umgebung u, KopplungsBuendel kb, long now) {
        String[] pc = kb.planerCodeHolen(now);
        if (pc == null) return;
        String adr;
        synchronized (ADRESSEN) { adr = ADRESSEN.get(pc[0]); }
        u.planerZustellen(kb, pc[0], pc[1], adr);
    }

    static JSONObject arten(boolean direktAmAuto, Map<String, Integer> vorhanden) throws Exception {
        JSONArray l = new JSONArray();
        for (String art : KopplungsBuendel.ARTEN) {
            Integer n = vorhanden == null ? null : vorhanden.get(art);
            l.put(new JSONObject().put("art", art).put("vorhanden", n == null ? 0 : n)
                    .put("erlaubt", new JSONArray(KopplungsBuendel.erlaubteRechte(art)))
                    .put("standard", new JSONArray(KopplungsBuendel.standardRechte(art))));
        }
        return new JSONObject().put("arten", l).put("amAuto", direktAmAuto)
                .put("gueltigMin", KopplungsBuendel.CODE_MS / 60_000L);
    }

    private static void mische(JSONObject ziel, JSONObject quelle) throws Exception {
        for (java.util.Iterator<String> it = quelle.keys(); it.hasNext(); ) {
            String k = it.next();
            ziel.put(k, quelle.get(k));
        }
    }

    private static JSONObject fehler(String grund) throws Exception {
        return new JSONObject().put("ok", false).put("error", grund);
    }

    private static boolean send(OutputStream out, int status, JSONObject json) throws Exception {
        HttpResponse.sendJsonNoCors(out, status, json.toString());
        return true;
    }
}
