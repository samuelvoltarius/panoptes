package at.greenchili.surfmate.server;

import at.greenchili.surfmate.auth.Kopplungen;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * 0.1.38.8 Besitzer-Handy (ENTWURF_BESITZER_01388, Koordination 04.11.): was das Handy mit Recht {@code besitzer}
 * zusätzlich darf, damit niemand zum Auto laufen muss. Nur Kopplungen der Art {@code handy} (ExternGuard), jeder
 * Schreibweg verlangt {@code bestaetigt:true} (die App fragt vorher per Biometrie). Jede Aktion: Befehls-Log + Meldung.
 * <ul>
 *   <li>{@code GET /api/handy/v1/kopplung/liste} – gekoppelte Geräte (wie Gekoppelte Geräte am Display, ohne Schlüssel)</li>
 *   <li>{@code POST /api/handy/v1/kopplung/code {art, rechte[], bestaetigt}} – Kopplungs-Code (10 min) mit fester Art
 *       und festen Rechten, nie {@code besitzer}</li>
 *   <li>{@code GET /api/handy/v1/kopplung/anfragen}, {@code POST …/anfragen/entscheiden {ref, erlauben, bestaetigt}}</li>
 *   <li>{@code POST /api/handy/v1/kopplung/entfernen {id, bestaetigt}} – nur fremde Kopplungen jünger als 24 h</li>
 *   <li>{@code POST /api/handy/v1/besitzer/weitergeben {id, bestaetigt}}, {@code …/abgeben {bestaetigt}}</li>
 *   <li>{@code POST /api/handy/v1/besitzer/rechte {rechte[], bestaetigt}} – eigene Rechte aus BESITZER_SELBST (Kamera,
 *       Standbild, Unfall-Clips, Protokoll, Dateien, Tacho, Launcher) für sich selbst, nie automatisch</li>
 *   <li>{@code POST /api/handy/v1/besitzer/geraet-rechte {id, rechte[], bestaetigt}} – 0.1.43.28 (03.12.): Rechte
 *       eines anderen Geräts (volle Liste), nur Rechte seiner Art, nie {@code besitzer}, nie neue Nur-Display-Rechte,
 *       nie sich selbst, nie einen anderen Besitzer; Signatur Pflicht ({@link BesitzerSignatur})</li>
 *   <li>{@code POST /api/handy/v1/dienst {name: camera|acc|sentry, bestaetigt}} – nur Starten</li>
 *   <li>{@code POST /api/handy/v1/waechter {an, bestaetigt}} – wie Telegram {@code /waechter an|aus}</li>
 *   <li>{@code POST /api/handy/v1/besitzer/einstellung {key, wertJson, bestaetigt, bestaetigtFeld?}} – 0.1.43.62: eine
 *       Einstellung aus dem Katalog oder ein Schalter des Assistenten, nur Haupt-Handy, Signatur Pflicht</li>
 * </ul>
 * 0.1.43.62: Das Haupt-Handy ({@code Kopplungen.istHauptHandy}) vergibt auch Nur-Display-Rechte und entfernt auch alte
 * Kopplungen. Für andere Besitzer gilt: Nie hier: fremde Kopplungen (älter als 24 h) löschen, neue Geräte ohne Code koppeln, Zugang (Tailscale, Notzugang,
 * WireGuard, Brücke), Passwörter, Updates-Quelle, Dienste stoppen. Fahrzeug-Aktionen bleiben bei ihren eigenen Rechten.
 */
public final class BesitzerApiHandler {

    private BesitzerApiHandler() {}

    public static final String LISTE = "/api/handy/v1/kopplung/liste", CODE = "/api/handy/v1/kopplung/code",
            ANFRAGEN = "/api/handy/v1/kopplung/anfragen", ENTSCHEIDEN = "/api/handy/v1/kopplung/anfragen/entscheiden",
            ENTFERNEN = "/api/handy/v1/kopplung/entfernen", WEITERGEBEN = "/api/handy/v1/besitzer/weitergeben",
            ABGEBEN = "/api/handy/v1/besitzer/abgeben", DIENST = "/api/handy/v1/dienst",
            SELBST = "/api/handy/v1/besitzer/rechte",
            WAECHTER = "/api/handy/v1/waechter",
            // 0.1.43.28 (03.12.): Rechte eines ANDEREN Geräts setzen (nur Rechte, Signatur Pflicht)
            GERAET_RECHTE = "/api/handy/v1/besitzer/geraet-rechte",
            // 0.1.43.62 (27.12.): eine Einstellung, auch „nur am Auto“-Felder; nur Haupt-Handy, Signatur Pflicht
            EINSTELLUNG = "/api/handy/v1/besitzer/einstellung";

    public static final java.util.Set<String> LESEN = java.util.Collections.unmodifiableSet(
            new java.util.HashSet<>(java.util.Arrays.asList(LISTE, ANFRAGEN)));
    public static final java.util.Set<String> SCHREIBEN = java.util.Collections.unmodifiableSet(
            new java.util.HashSet<>(java.util.Arrays.asList(CODE, ENTSCHEIDEN, ENTFERNEN, WEITERGEBEN, ABGEBEN, DIENST,
                    WAECHTER, SELBST, GERAET_RECHTE, EINSTELLUNG)));

    /** Arten, die das Besitzer-Handy koppeln darf (web nie: das ist die Telegram-Anmeldung). */
    static final List<String> CODE_ARTEN = java.util.Collections.unmodifiableList(java.util.Arrays.asList(
            Kopplungen.ART_HANDY, Kopplungen.ART_PC, "cockpit", "homeassistant", Kopplungen.ART_DIENST));

    /** Höchstens so viele Schreib-Aktionen je Minute (Code, Entscheiden, Entfernen, Weitergeben …). */
    static final int MAX_JE_MINUTE = 10;
    private static final java.util.ArrayDeque<Long> LETZTE = new java.util.ArrayDeque<>();

    /** Wirkung nach außen (im Test ersetzbar). */
    interface Wirkung {
        default String code(long now, String art, List<String> rechte) {
            return code(now, art, rechte, 0L);
        }
        default String code(long now, String art, List<String> rechte, long dauerMs) {
            return at.greenchili.surfmate.auth.PairingCodes.createGebunden(now, art, rechte, dauerMs);
        }
        /** 0.1.39: „Am PC anmelden“ am Auto eingeschaltet? */
        default boolean pcErlaubt() {
            return at.greenchili.surfmate.auth.PcZugang.erlaubt();
        }
        default JSONObject brueckeEinmal(long bis) {
            JSONObject o = new JSONObject();
            try {
                at.greenchili.surfmate.bruecke.Bruecke b = at.greenchili.surfmate.bruecke.Bruecke.get();
                if (b.ein()) {
                    String e = b.einmalAnlegen(bis);
                    if (e != null) o.put("brueckeEinmal", e);
                }
            } catch (Throwable ignored) { }
            return o;
        }
        default JSONArray anfragen(long now) {
            return at.greenchili.surfmate.auth.KopplungsAnfragen.get().offeneListe(now);
        }
        default boolean entscheiden(String ref, boolean erlauben, long now) {
            at.greenchili.surfmate.auth.KopplungsAnfragen.VOM_HANDY.set(Boolean.TRUE);
            try {
                return at.greenchili.surfmate.auth.KopplungsAnfragen.get().entscheiden(ref, erlauben, now)
                        == at.greenchili.surfmate.auth.KopplungsAnfragen.Entscheid.OK;
            } finally {
                at.greenchili.surfmate.auth.KopplungsAnfragen.VOM_HANDY.remove();
            }
        }
        default boolean dienst(String name) {
            return SystemApiHandler.kernDienstFreigeben(name);
        }
        default boolean waechter(boolean an) throws Exception {
            java.io.ByteArrayOutputStream b = new java.io.ByteArrayOutputStream();
            SurveillanceApiHandler.waechterSetzen(an, b);
            JSONObject r = HaApiHandler.antwortAus(b);
            return r != null && r.optBoolean("success", false);
        }
        default JSONObject einstellung(String key, Object wert, boolean feldBestaetigt, String kid) throws Exception {
            return EinstellungenApiHandler.vomHauptHandy(key, wert, feldBestaetigt, kid);
        }
        default void melde(String text) {
            BesitzerMeldung.melde(text);
        }
    }

    static volatile Wirkung wirkung = new Wirkung() { };
    static volatile Kopplungen kopplungen;

    private static Kopplungen k() {
        Kopplungen x = kopplungen;
        return x != null ? x : Kopplungen.get();
    }

    /** true, wenn der Pfad hierher gehört (dann ist die Antwort geschrieben). */
    public static boolean handle(String method, String p, String body, String kid, OutputStream out) throws Exception {
        if (!LESEN.contains(p) && !SCHREIBEN.contains(p)) return false;
        JSONObject r = antwort(method, p, body, kid, System.currentTimeMillis());
        HttpResponse.sendJson(out, r.optInt("_status", 200), entferneStatus(r).toString());
        return true;
    }

    /** Ohne HTTP (Tests). Antwort mit optional {@code _status}. */
    static JSONObject antwort(String method, String p, String body, String kid, long now) throws Exception {
        Kopplungen k = k();
        if (kid == null || !k.istHandy(kid)) return fehler(403, "nur_handy");
        if (!k.istBesitzer(kid)) return fehler(403, "nur_besitzer");
        if (LESEN.contains(p)) {
            if (!"GET".equals(method)) return fehler(405, "nur_get");
            if (LISTE.equals(p)) return new JSONObject().put("ok", true).put("ich", kid)
                    .put("haupt", k.istHauptHandy(kid))
                    .put("assistent", k.istHauptHandy(kid) ? new JSONObject().put("geraete", AssistentSchalter.geraete())
                            .put("fensterKofferraum", AssistentSchalter.fensterKofferraum()) : null).put("geraete", k.alle(now));
            return new JSONObject().put("ok", true).put("anfragen", wirkung.anfragen(now));
        }
        if (!"POST".equals(method)) return fehler(405, "nur_post");
        JSONObject req;
        try {
            req = new JSONObject(body == null || body.isEmpty() ? "{}" : body);
        } catch (Exception e) {
            return fehler(400, "json");
        }
        if (!req.optBoolean("bestaetigt", false)) return fehler(400, "bestaetigung");
        String ich = k.anzeigeName(kid);
        // 0.1.39 Besitzer-Signatur (heikle Pfade): vor dem Ratenlimit, damit Fehlversuche das des Besitzers nicht verbrauchen
        String sg = BesitzerSignatur.pruefe(k, kid, p, req, now);
        if (sg != null) {
            BefehlsLog.ereignis("besitzer.signatur", sg, kid, ich);
            if (!"zu_oft".equals(sg)) wirkung.melde(Messages.text("besitzer.signatur_abgelehnt",
                    "Besitzer-Aktion vom Handy {0} abgelehnt ({1}).", ich, sg));
            return fehler("zu_oft".equals(sg) ? 429 : 403, sg);
        }
        if (zuOft(now)) return fehler(429, "zu_oft");
        switch (p) {
            case CODE: {
                String art = req.optString("art", "");
                if (!CODE_ARTEN.contains(art)) return fehler(400, "art");
                // 0.1.39 PC über die Brücke: nur wenn „Am PC anmelden“ am Auto an ist (Display/Login, nie über Kopplung)
                boolean pc = Kopplungen.ART_PC.equals(art);
                if (pc && !wirkung.pcErlaubt()) return fehler(409, "pc_aus");
                if (pc && k.pcIds().size() >= at.greenchili.surfmate.auth.PcZugang.MAX_PC) return fehler(409, "pc_voll");
                String dauer = req.optString("dauer", at.greenchili.surfmate.auth.PcZugang.DAUER_30_TAGE);
                if (pc && !at.greenchili.surfmate.auth.PcZugang.DAUER_HEUTE.equals(dauer)
                        && !at.greenchili.surfmate.auth.PcZugang.DAUER_30_TAGE.equals(dauer)) return fehler(400, "dauer");
                List<String> rechte = new ArrayList<>();
                JSONArray a = req.optJSONArray("rechte");
                List<String> erlaubt = Kopplungen.rechteDerArt(art);   // 0.1.39: eine Quelle (Kopplungen)
                for (int i = 0; a != null && i < a.length(); i++) {
                    String x = a.optString(i);
                    // 0.1.38.8 Nachzug: Fahrzeug-Aktionen und geraete_steuern vergibt nur das Display
                    if (Kopplungen.NUR_DISPLAY_RECHTE.contains(x)) return fehler(400, "recht_nur_display");
                    if (Kopplungen.RECHT_BESITZER.equals(x) || !erlaubt.contains(x)) return fehler(400, "recht");
                    if (!rechte.contains(x)) rechte.add(x);
                }
                long dauerMs = pc && at.greenchili.surfmate.auth.PcZugang.DAUER_HEUTE.equals(dauer)
                        ? at.greenchili.surfmate.auth.PcZugang.NUR_HEUTE_MS : 0L;
                String code = dauerMs > 0 ? wirkung.code(now, art, rechte, dauerMs) : wirkung.code(now, art, rechte);
                long bis = now + at.greenchili.surfmate.auth.PairingCodes.TTL_MS;
                JSONObject o = wirkung.brueckeEinmal(bis).put("ok", true).put("code", code).put("gueltigBis", bis)
                        .put("art", art).put("rechte", new JSONArray(rechte));
                if (pc) o.put("dauer", dauer);
                BefehlsLog.ereignis("besitzer.kopplungscode." + art, "angelegt", kid, ich);
                wirkung.melde(Messages.text("besitzer.code_angelegt",
                        "Kopplungs-Code ({0}) erstellt vom Besitzer-Handy {1}, 10 min gültig.", art, ich));
                return o;
            }
            case ENTSCHEIDEN: {
                String ref = req.optString("ref", "");
                boolean erlauben = req.optBoolean("erlauben", false);
                boolean ok = wirkung.entscheiden(ref, erlauben, now);
                BefehlsLog.ereignis("besitzer.anfrage." + (erlauben ? "erlaubt" : "abgelehnt"), ok ? "ok" : "fehler", kid, ich);
                if (ok && erlauben) wirkung.melde(Messages.text("besitzer.anfrage_erlaubt",
                        "Neues Gerät erlaubt vom Besitzer-Handy {0}.", ich));
                return ok ? new JSONObject().put("ok", true) : fehler(409, "unbekannt");
            }
            case ENTFERNEN: {
                String ziel = req.optString("id", "");
                String name = k.anzeigeName(ziel);
                // 0.1.39: PCs darf der Besitzer jederzeit abmelden (Koordination 04.11.), sonst nur junge Kopplungen
                int e = k.istPc(ziel) ? k.pcEntfernen(kid, ziel) : k.jungEntfernen(kid, ziel, now);
                if (e != Kopplungen.BESITZER_OK) {
                    return fehler(e == Kopplungen.BESITZER_UNBEKANNT ? 404 : 403,
                            e == Kopplungen.BESITZER_UNBEKANNT ? "unbekannt" : "nur_neue");
                }
                wirkung.melde(Messages.text("besitzer.entfernt", "Gerät {0} entfernt vom Besitzer-Handy {1}.", name, ich));
                return new JSONObject().put("ok", true);
            }
            case WEITERGEBEN: {
                String ziel = req.optString("id", "");
                int e = k.besitzerWeitergeben(kid, ziel);
                if (e != Kopplungen.BESITZER_OK) return fehler(e == Kopplungen.BESITZER_UNBEKANNT ? 404 : 500,
                        e == Kopplungen.BESITZER_UNBEKANNT ? "unbekannt" : "speichern");
                wirkung.melde(Messages.text("besitzer.weitergegeben", "{0} ist jetzt auch Besitzer-Handy (von {1}).",
                        k.anzeigeName(ziel), ich));
                return new JSONObject().put("ok", true);
            }
            case ABGEBEN: {
                int e = k.besitzerAbgeben(kid);
                if (e == Kopplungen.BESITZER_LETZTER) return fehler(409, "letzter_besitzer");
                if (e != Kopplungen.BESITZER_OK) return fehler(500, "speichern");
                wirkung.melde(Messages.text("besitzer.abgegeben", "{0} ist nicht mehr Besitzer-Handy.", ich));
                return new JSONObject().put("ok", true);
            }
            case DIENST: {
                String name = req.optString("name", "");
                if (SystemApiHandler.kernDienst(name) == null) return fehler(400, "dienst");
                boolean ok = wirkung.dienst(name);
                BefehlsLog.ereignis("besitzer.dienst." + name, ok ? "gestartet" : "fehler", kid, ich);
                wirkung.melde(Messages.text("besitzer.dienst", "Dienst {0} freigegeben vom Besitzer-Handy {1}.", name, ich));
                return ok ? new JSONObject().put("ok", true).put("hinweis", "startet_in_30s") : fehler(500, "fehlgeschlagen");
            }
            case SELBST: {
                List<String> an = new ArrayList<>();
                JSONArray a = req.optJSONArray("rechte");
                for (int i = 0; a != null && i < a.length(); i++) an.add(a.optString(i));
                boolean voll = req.optBoolean("voll", false);
                if (voll && !k.istHauptHandy(kid)) return fehler(403, "nur_haupt");
                if (!voll) for (String x : an) if (Kopplungen.NUR_DISPLAY_RECHTE.contains(x)) return fehler(400, "recht_nur_display");
                int e = k.besitzerSelbstRechte(kid, an, voll);
                if (e == Kopplungen.BESITZER_UNBEKANNT) return fehler(400, "recht");
                if (e != Kopplungen.BESITZER_OK) return fehler(500, "speichern");
                wirkung.melde(Messages.text("besitzer.rechte_selbst", "Besitzer-Handy {0} hat seine Rechte geändert: {1}.",
                        ich, an.isEmpty() ? "-" : String.join(", ", an)));
                return new JSONObject().put("ok", true).put("rechte", new JSONArray(k.rechte(kid)));
            }
            case GERAET_RECHTE: {
                String ziel = req.optString("id", "");
                List<String> rechte = new ArrayList<>();
                JSONArray a = req.optJSONArray("rechte");
                if (a == null) return fehler(400, "rechte");
                for (int i = 0; i < a.length(); i++) rechte.add(a.optString(i));
                int e = k.besitzerGeraetRechte(kid, ziel, rechte);
                switch (e) {
                    case Kopplungen.GERAET_OK: break;
                    case Kopplungen.GERAET_UNBEKANNT: return fehler(404, "unbekannt");
                    case Kopplungen.GERAET_SELBST: return fehler(403, "selbst");
                    case Kopplungen.GERAET_BESITZER_ZIEL: return fehler(403, "besitzer_ziel");
                    case Kopplungen.GERAET_ART: return fehler(409, "art");
                    case Kopplungen.GERAET_RECHT: return fehler(400, "recht");
                    case Kopplungen.GERAET_NUR_DISPLAY: return fehler(400, "recht_nur_display");
                    case Kopplungen.GERAET_NICHT_BESITZER: return fehler(403, "nur_besitzer");
                    default: return fehler(500, "speichern");
                }
                List<String> jetzt = k.rechte(ziel);
                wirkung.melde(Messages.text("besitzer.rechte_geraet", "Rechte von {0} geändert vom Besitzer-Handy {1}: {2}.",
                        k.anzeigeName(ziel), ich, jetzt.isEmpty() ? "-" : String.join(", ", jetzt)));
                return new JSONObject().put("ok", true).put("id", ziel).put("rechte", new JSONArray(jetzt));
            }
            case EINSTELLUNG: {
                if (!k.istHauptHandy(kid)) return fehler(403, "nur_haupt");
                String key = req.optString("key", "");
                Object wert;
                try {
                    JSONArray w = new JSONArray("[" + req.getString("wertJson") + "]");
                    if (w.length() != 1) return fehler(400, "werte");
                    wert = w.get(0);
                } catch (Exception e) {
                    return fehler(400, "werte");
                }
                JSONObject r = wirkung.einstellung(key, wert, req.optBoolean("bestaetigtFeld", false), kid);
                BefehlsLog.ereignis("besitzer.einstellung", r.optBoolean("ok") ? "ok" : r.optString("grund", "fehler"), kid, ich);
                return r;
            }
            case WAECHTER: {
                if (!req.has("an")) return fehler(400, "an");
                boolean an = req.optBoolean("an", false);
                boolean ok = wirkung.waechter(an);
                BefehlsLog.ereignis("besitzer.waechter." + (an ? "an" : "aus"), ok ? "ok" : "fehler", kid, ich);
                if (ok) wirkung.melde(Messages.text(an ? "besitzer.waechter_an" : "besitzer.waechter_aus",
                        an ? "Wächter eingeschaltet vom Handy {0}." : "Wächter ausgeschaltet vom Handy {0}.", ich));
                return ok ? new JSONObject().put("ok", true) : fehler(500, "nicht_gespeichert");
            }
            default:
                return fehler(404, "unbekannt");
        }
    }

    private static synchronized boolean zuOft(long now) {
        while (!LETZTE.isEmpty() && now - LETZTE.peekFirst() >= 60_000L) LETZTE.pollFirst();
        if (LETZTE.size() >= MAX_JE_MINUTE) return true;
        LETZTE.addLast(now);
        return false;
    }

    /** Nur Tests. */
    static synchronized void ratenlimitLeeren() {
        BesitzerSignatur.fehlLeeren();
        LETZTE.clear();
    }

    private static JSONObject fehler(int status, String grund) {
        JSONObject o = new JSONObject();
        try {
            o.put("ok", false).put("grund", grund).put("_status", status);
        } catch (Exception ignored) { }
        return o;
    }

    private static JSONObject entferneStatus(JSONObject o) {
        o.remove("_status");
        return o;
    }
}
