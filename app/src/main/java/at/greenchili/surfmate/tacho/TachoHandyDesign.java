package at.greenchili.surfmate.tacho;

import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 0.1.43.31 Tacho-Design übers Handy ans Auto (Schnittstelle TACHO_DESIGN_HANDY, 05.12.).
 *
 * <ul>
 *   <li>{@code POST /api/handy/v1/tacho/design} {@code {design, name, aktivieren}}: nur Kopplungen der Art {@code handy}
 *       mit Recht {@code tacho_design} (ab Werk aus, nur am Display vergeben), höchstens {@link #MAX_BYTES} Rumpf,
 *       {@link #JE_MINUTE} je Minute und Kopplung, nur im Stand (Fahrsperre wie {@code PUT /api/tacho/eigen}).</li>
 *   <li>Prüfung: genau die des Galerie-Imports ({@link TachoTeilen#pruefeGeteilt}), die die Datei-Prüfung
 *       ({@link TachoEigen#pruefenText}) einschließt. Keine eigene, lockerere Prüfung.</li>
 *   <li>Gespeichert wird im einen Platz „eigenes Design“ ({@link TachoEigen#speichern}); {@code aktivieren:true} setzt es
 *       als aktuelles Design. War „eigen“ schon aktiv, ist das neue Design damit sofort sichtbar ({@code aktiv:true}).</li>
 *   <li>Jedes Mal ein Eintrag im Befehls-Log und eine Meldung am Mittelschirm „Neues Tacho-Design … von …“ mit
 *       [Rückgängig]: stellt das vorige eigene Design und die vorige Auswahl wieder her ({@link #rueckgaengig}, Pfad
 *       {@link #RUECKFRAGE_PRAEFIX}, nur Login bzw. Autobildschirm).</li>
 *   <li>{@code GET /api/handy/v1/tacho/design/status}: {@code {recht, im_stand, aktiv_name}}.</li>
 * </ul>
 * Am Auto wird nichts ausgelöst, was außen sichtbar oder hörbar ist; es ändert nur die Anzeige im Fahrerdisplay.
 */
public final class TachoHandyDesign {

    public static final String PFAD = "/api/handy/v1/tacho/design";
    public static final String STATUS = PFAD + "/status";
    /** Knöpfe der Meldung am Mittelschirm: {@code POST <praefix><ref>/ablehnen} = Rückgängig, {@code /erlauben} = Behalten. */
    public static final String RUECKFRAGE_PRAEFIX = "/api/tacho/eigen/handy/r-";
    /** Größter Rumpf in Bytes (UTF-8). */
    public static final int MAX_BYTES = 64 * 1024;
    /** Höchstens so viele Sendungen je Minute und Kopplung (auch abgelehnte zählen). */
    public static final int JE_MINUTE = 10;
    /** So lange bleibt „Rückgängig“ einlösbar. */
    static final long RUECKGAENGIG_MS = 15 * 60_000L;
    static final int MAX_GRIFFE = 8;
    static final int MELDUNG_SEK = 60;
    static final int MAX_NAME = 40;

    private static final Pattern GRIFF = Pattern.compile("^[0-9a-f]{16}$");
    private static final SecureRandom ZUFALL = new SecureRandom();

    /** Was diese Klasse vom Auto braucht (im Test ersetzt). */
    public interface Umgebung {
        /** Fahrsperre: null = steht (Gang P bzw. Tempo 0), sonst Grund. */
        String fahrsperre();
        String aktivesDesign();
        boolean setzeDesign(String name);
        /** Gespeicherter Text des eigenen Designs ("" = keines). */
        String eigenRoh();
        boolean setzeEigenRoh(String text);
        String geraetName(String kid);
        /** Meldung am Mittelschirm mit [Rückgängig] [Behalten]; {@code pfad} = {@link #RUECKFRAGE_PRAEFIX} + ref. */
        void melden(String ref, String pfad, String titel, String text);
        /** Befehls-Log: Kennwörter, Kopplungs-id und Gerätename, nie Inhalte. */
        void log(String was, String ergebnis, String kid, String name);
        long jetzt();
    }

    /** Antwort: HTTP-Status und JSON. */
    public static final class Antwort {
        public final int status;
        public final JSONObject json;

        Antwort(int status, JSONObject json) {
            this.status = status;
            this.json = json;
        }
    }

    private final Umgebung env;
    private final Map<String, Deque<Long>> sendungen = new HashMap<>();
    /** ref → {vorherDesign, vorherEigenRoh, bis} */
    private final LinkedHashMap<String, Object[]> griffe = new LinkedHashMap<>();
    /** Name des zuletzt vom Handy gesendeten Designs und dessen Kennung ({@link TachoEigen#stand}). Nur im Speicher. */
    private volatile String letzterName, letzterStand;

    public TachoHandyDesign(Umgebung env) {
        this.env = env;
    }

    private static volatile TachoHandyDesign instanz;

    public static TachoHandyDesign get() {
        TachoHandyDesign t = instanz;
        if (t == null) {
            synchronized (TachoHandyDesign.class) {
                if (instanz == null) instanz = new TachoHandyDesign(new Echt());
                t = instanz;
            }
        }
        return t;
    }

    /** Für Tests: eigene Umgebung einsetzen (null = wieder echt). */
    public static void setzeFuerTest(TachoHandyDesign t) {
        instanz = t;
    }

    // ------------------------------------------------------------------ Status

    public JSONObject status(boolean recht) {
        try {
            return new JSONObject().put("ok", true).put("recht", recht).put("im_stand", env.fahrsperre() == null)
                    .put("aktiv_name", aktivName());
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    String aktivName() {
        String d = env.aktivesDesign();
        if (!TachoEigen.NAME.equals(d)) return d == null ? "" : d;
        String n = letzterName, s = letzterStand;
        if (n != null && s != null && s.equals(standVon(env.eigenRoh()))) return n;
        return TachoEigen.NAME;
    }

    // ------------------------------------------------------------------ Senden

    /** {@code POST PFAD}: {@code recht} prüft der Aufrufer (Art handy + Recht tacho_design). */
    public Antwort senden(String body, String kid, boolean recht) {
        try {
            if (!recht) {
                env.log("tacho.design.handy", "kein_recht", kid, null);
                return fehler(403, "kein_recht", null);
            }
            int bytes = body == null ? 0 : body.getBytes(StandardCharsets.UTF_8).length;
            if (bytes > MAX_BYTES) {
                env.log("tacho.design.handy", "zu_gross", kid, null);
                return fehler(413, "zu_gross", null);
            }
            if (!erlauben(kid, env.jetzt())) {
                env.log("tacho.design.handy", "ratenlimit", kid, null);
                return fehler(429, "ratenlimit", null);
            }
            String sperre = env.fahrsperre();
            if (sperre != null) {
                env.log("tacho.design.handy", "nur_im_stand", kid, null);
                return fehler(409, "nur_im_stand", null);
            }
            JSONObject req;
            try {
                req = new JSONObject(body == null || body.trim().isEmpty() ? "{}" : body);
            } catch (Exception e) {
                return ungueltig(kid, "kein_design");
            }
            Object d = req.opt("design");
            String text = d instanceof JSONObject ? d.toString() : d instanceof String ? (String) d : null;
            if (text == null) return ungueltig(kid, "kein_design");
            // dieselbe Prüfung wie Galerie- und Datei-Import (pruefeGeteilt ruft TachoEigen.pruefenText)
            TachoTeilen.Antwort a = TachoTeilen.pruefeGeteilt(text, "handy");
            if (!a.ok()) return ungueltig(kid, a.grund);

            String name = name(req.optString("name", ""));
            boolean aktivieren = req.optBoolean("aktivieren", false);
            String vorherDesign = env.aktivesDesign();
            String vorherRoh = env.eigenRoh();
            String neuRoh = a.eigen.toString();
            if (!env.setzeEigenRoh(neuRoh)) {
                env.log("tacho.design.handy", "nicht_gespeichert", kid, null);
                return fehler(500, "nicht_gespeichert", null);
            }
            if (aktivieren && !TachoEigen.NAME.equals(vorherDesign) && !env.setzeDesign(TachoEigen.NAME)) {
                env.setzeEigenRoh(vorherRoh == null ? "" : vorherRoh);
                env.log("tacho.design.handy", "nicht_gespeichert", kid, null);
                return fehler(500, "nicht_gespeichert", null);
            }
            letzterName = name;
            letzterStand = standVon(neuRoh);
            boolean aktiv = TachoEigen.NAME.equals(env.aktivesDesign());
            String ref = griff(vorherDesign, vorherRoh, env.jetzt());
            String geraet = geraet(env.geraetName(kid));
            env.log("tacho.design.handy", aktiv ? "aktiv" : "gespeichert", kid, geraet);
            env.melden(ref, RUECKFRAGE_PRAEFIX + ref, titel(name, geraet), aktiv ? text("aktiv") : text("gespeichert"));
            JSONObject r = new JSONObject().put("ok", true).put("id", TachoEigen.NAME).put("aktiv", aktiv)
                    .put("warnungen", new org.json.JSONArray(a.warnungen));
            return new Antwort(200, r);
        } catch (Exception e) {
            return new Antwort(500, new JSONObject());
        }
    }

    private Antwort ungueltig(String kid, String detail) throws Exception {
        env.log("tacho.design.handy", "ungueltig", kid, null);
        return fehler(422, "ungueltig", detail == null ? "kein_design" : detail);
    }

    private static Antwort fehler(int status, String grund, String detail) throws Exception {
        JSONObject j = new JSONObject().put("ok", false).put("grund", grund);
        if (detail != null) j.put("detail", detail);
        return new Antwort(status, j);
    }

    synchronized boolean erlauben(String kid, long jetzt) {
        Deque<Long> d = sendungen.computeIfAbsent(kid == null ? "" : kid, k -> new ArrayDeque<>());
        while (!d.isEmpty() && d.peekFirst() <= jetzt - 60_000L) d.pollFirst();
        if (d.size() >= JE_MINUTE) return false;
        d.addLast(jetzt);
        return true;
    }

    // ------------------------------------------------------------------ Rückgängig (Knopf am Mittelschirm)

    private synchronized String griff(String vorherDesign, String vorherRoh, long jetzt) {
        byte[] b = new byte[8];
        ZUFALL.nextBytes(b);
        StringBuilder sb = new StringBuilder();
        for (byte x : b) sb.append(String.format("%02x", x & 0xff));
        String ref = sb.toString();
        griffe.put(ref, new Object[]{vorherDesign, vorherRoh == null ? "" : vorherRoh, jetzt + RUECKGAENGIG_MS});
        while (griffe.size() > MAX_GRIFFE) griffe.remove(griffe.keySet().iterator().next());
        return ref;
    }

    /**
     * {@code POST RUECKFRAGE_PRAEFIX<ref>/ablehnen} (Rückgängig) bzw. {@code /erlauben} (Behalten). Nur Login bzw.
     * Autobildschirm (TachoApiHandler weist Kopplungen ab, WebHandyGuard sperrt {@code /api/tacho/eigen} für Handy-Web).
     * Rückgängig geht immer, auch in Fahrt: es stellt nur den vorigen, schon geprüften Zustand her.
     */
    public Antwort rueckfrage(String pfad) {
        try {
            String rest = pfad == null || !pfad.startsWith(RUECKFRAGE_PRAEFIX) ? "" : pfad.substring(RUECKFRAGE_PRAEFIX.length());
            int slash = rest.indexOf('/');
            String ref = slash < 0 ? rest : rest.substring(0, slash);
            String was = slash < 0 ? "" : rest.substring(slash + 1);
            if (!GRIFF.matcher(ref).matches() || !("erlauben".equals(was) || "ablehnen".equals(was))) {
                return fehler(400, "ungueltig", null);
            }
            if ("erlauben".equals(was)) {
                synchronized (this) { griffe.remove(ref); }
                return new Antwort(200, new JSONObject().put("ok", true).put("status", "behalten"));
            }
            return rueckgaengig(ref);
        } catch (Exception e) {
            return new Antwort(500, new JSONObject());
        }
    }

    Antwort rueckgaengig(String ref) throws Exception {
        Object[] g;
        synchronized (this) {
            g = griffe.remove(ref);
        }
        if (g == null || (Long) g[2] <= env.jetzt()) return fehler(410, "vorbei", null);
        String vorherDesign = (String) g[0];
        String vorherRoh = (String) g[1];
        boolean ok = env.setzeEigenRoh(vorherRoh);
        if (ok && vorherDesign != null && !vorherDesign.isEmpty() && !vorherDesign.equals(env.aktivesDesign())) {
            ok = env.setzeDesign(vorherDesign);
        }
        env.log("tacho.design.rueckgaengig", ok ? "ok" : "nicht_gespeichert", null, null);
        return new Antwort(ok ? 200 : 500, new JSONObject().put("ok", ok).put("status", ok ? "rueckgaengig" : "nicht_gespeichert")
                .put("aktiv", env.aktivesDesign()));
    }

    // ------------------------------------------------------------------ Texte

    /** Name für Meldung und Status: kurz, ohne Steuerzeichen und Auszeichnung. */
    static String name(String roh) {
        String n = roh == null ? "" : roh.replaceAll("[\\p{Cntrl}\\u2028\\u2029<>\\\\`*_\\[\\]{}]", " ")
                .replaceAll("\\s+", " ").trim();
        if (n.isEmpty()) n = text("ohne_name");
        return n.length() > MAX_NAME ? n.substring(0, MAX_NAME) + "…" : n;
    }

    static String geraet(String roh) {
        String n = roh == null ? "" : roh.replaceAll("[\\p{Cntrl}\\u2028\\u2029<>\\\\`*_\\[\\]{}]", " ").trim();
        if (n.isEmpty()) n = "?";
        return n.length() > 24 ? n.substring(0, 24) + "…" : n;
    }

    static String titel(String name, String geraet) {
        return at.greenchili.surfmate.server.Messages.text("tacho_handy.meldung_titel",
                "New dashboard design “{0}” from {1}", name, geraet);
    }

    static String text(String was) {
        switch (was) {
            case "aktiv":
                return at.greenchili.surfmate.server.Messages.text("tacho_handy.meldung_aktiv",
                        "It is now shown in the driver display. Undo brings back the previous design.");
            case "gespeichert":
                return at.greenchili.surfmate.server.Messages.text("tacho_handy.meldung_gespeichert",
                        "Saved as your own design. Undo brings back the previous one.");
            default:
                return at.greenchili.surfmate.server.Messages.text("tacho_handy.ohne_name", "Design");
        }
    }

    static String standVon(String roh) {
        return roh == null || roh.isEmpty() ? "" : Integer.toHexString(roh.hashCode());
    }

    // ------------------------------------------------------------------ Echt

    static final class Echt implements Umgebung {
        @Override public String fahrsperre() {
            try {
                return at.greenchili.surfmate.byd.routing.DrivingSafetyGuard.getMovementBlockReason();
            } catch (Throwable t) {
                return "state_unknown";
            }
        }
        @Override public String aktivesDesign() { return TachoAnsicht.design(); }
        @Override public boolean setzeDesign(String name) { return TachoAnsicht.setzeDesign(name); }
        @Override public String eigenRoh() {
            try {
                return TachoNaviApp.sektion().optString(TachoEigen.KEY, "");
            } catch (Throwable t) {
                return "";
            }
        }
        @Override public boolean setzeEigenRoh(String text) {
            Map<String, Object> w = new HashMap<>();
            w.put(TachoEigen.KEY, text == null ? "" : text);
            try {
                return at.greenchili.surfmate.config.UnifiedConfigManager.updateValues(TachoNaviApp.SEKTION, w);
            } catch (Throwable t) {
                return false;
            }
        }
        @Override public String geraetName(String kid) {
            try {
                return at.greenchili.surfmate.auth.Kopplungen.get().anzeigeName(kid);
            } catch (Throwable t) {
                return "?";
            }
        }
        @Override public void melden(String ref, String pfad, String titel, String text) {
            try {
                at.greenchili.surfmate.byd.MessageOverlayController.showRueckfrage(ref, pfad, titel, text,
                        at.greenchili.surfmate.server.Messages.text("tacho_handy.behalten", "Keep"),
                        at.greenchili.surfmate.server.Messages.text("tacho_handy.rueckgaengig", "Undo"), MELDUNG_SEK);
            } catch (Throwable ignored) {
            }
        }
        @Override public void log(String was, String ergebnis, String kid, String name) {
            // Wer gesendet hat, steht schon in der Zeile der Anfrage (wer/name); „ziel“ bleibt für Kopplungs-Ereignisse frei.
            at.greenchili.surfmate.server.BefehlsLog.ereignis(was, ergebnis, null, null);
        }
        @Override public long jetzt() { return System.currentTimeMillis(); }
    }
}
