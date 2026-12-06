package at.greenchili.surfmate.tacho;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * P2 (Lücken nach Vergleich, 06.12.2026): Seiten-Reiter des Tacho-Designs „Zwilling“ ({@link #DESIGN}).
 *
 * <p>Das Design hat links eine Tempo-Skala und rechts eine Leistungs-/Rekuperations-Skala, beide gleich geformt. Die
 * Mitte wechselt mit der Seite: {@code tacho} (Navi-Hinweis, Tempo, Auto, Fahrtwerte), {@code umgebung} (Live-Umgebung
 * mit Zonen nah/mittel/fern aus {@link at.greenchili.surfmate.surveillance.LiveUmgebung}), {@code steigung}
 * (Live-Steigung aus dem Sensorwert des Autos) und {@code navi} (Routenskizze groß). Oben zeigt eine Reiterleiste, welche
 * Seite gerade gilt.
 *
 * <p>Regeln:
 * <ul>
 *   <li>Das Fahrerdisplay hat keinen Touch. Umschalten geht nur am Autobildschirm bzw. mit Login (Web-Seite Display) oder
 *       über die Regel-Aktion „Tacho-Seite“ (z. B. auf einer Lenkradtaste). Nie vom Handy-Web, nie von einer Kopplung.</li>
 *   <li>Die Live-Umgebung braucht ihren eigenen Schalter ({@code launcher.liveUmgebung}, ab Werk aus). Abgefragt wird sie
 *       nur, wenn die Seite {@code umgebung} gewählt ist und die Ansicht wirklich sichtbar ist (Projektion aktiv oder
 *       Mittelbildschirm) – die Abfrage zählt als „sichtbar“ und hält die Erkennung am Laufen. Nur Anzeige, keine Warnung,
 *       kein Ton; kein frisches Ergebnis heißt „keine Erkennung“, nie „frei“.</li>
 *   <li>Steigung nur aus belegtem Wert (−40…40 %), sonst fehlt sie und die Seite sagt „kein Wert“.</li>
 *   <li>Eine Regel darf nur die Seite wechseln, nie die Live-Umgebung einschalten (die greift auf die Kameras zu).</li>
 * </ul>
 */
public final class TachoSeiten {

    /** Das Design mit Seiten (Renderer {@code web/shared/tacho-zwilling.js}). */
    public static final String DESIGN = "zwilling";
    /** Designs aus Paket P2, Reihenfolge wie die Anmeldung im Renderer (zwischen Galerie und Vorlagen). */
    public static final List<String> DESIGNS = Collections.unmodifiableList(Arrays.asList(DESIGN));

    public static final String TACHO = "tacho", UMGEBUNG = "umgebung", STEIGUNG = "steigung", NAVI = "navi";
    public static final List<String> SEITEN = Collections.unmodifiableList(Arrays.asList(TACHO, UMGEBUNG, STEIGUNG, NAVI));
    /** Besonderer Wert für „nächste Seite“ (Lenkradtaste). */
    public static final String WEITER = "weiter";
    static final String KEY = "ansichtSeite";
    /** Steigung außerhalb davon gilt als unplausibel. */
    static final int MAX_PROZENT = 40;

    private TachoSeiten() {}

    /** Gültige Seite oder {@link #TACHO}. */
    public static String seite(String wert) {
        String s = wert == null ? "" : wert.trim().toLowerCase(Locale.ROOT);
        return SEITEN.contains(s) ? s : TACHO;
    }

    public static String seite() {
        return seite(TachoNaviApp.sektion().optString(KEY, TACHO));
    }

    /** Seite nach {@code s} (rundum). */
    public static String naechste(String s) {
        int i = SEITEN.indexOf(seite(s));
        return SEITEN.get((i + 1) % SEITEN.size());
    }

    /** Ziel aus dem Wunsch: {@link #WEITER} = nächste nach {@code jetzt}, sonst nur eine gültige Seite, sonst null. */
    static String ziel(String wunsch, String jetzt) {
        String w = wunsch == null ? "" : wunsch.trim().toLowerCase(Locale.ROOT);
        if (WEITER.equals(w)) return naechste(jetzt);
        return SEITEN.contains(w) ? w : null;
    }

    /** Speichern. false bei unbekannter Seite oder Fehler. */
    public static boolean setze(String wunsch) {
        String z = ziel(wunsch, seite());
        if (z == null) return false;
        java.util.Map<String, Object> w = new java.util.HashMap<>();
        w.put(KEY, z);
        try {
            return at.greenchili.surfmate.config.UnifiedConfigManager.updateValues(TachoNaviApp.SEKTION, w);
        } catch (Throwable t) {
            return false;
        }
    }

    /** Zustand für die Web-Seite (GET {@code /api/tacho/seite}). */
    public static JSONObject json() throws Exception {
        JSONArray l = new JSONArray();
        for (String s : SEITEN) l.put(s);
        boolean umg = false;
        try {
            JSONObject lc = at.greenchili.surfmate.config.UnifiedConfigManager.loadConfig()
                    .optJSONObject(at.greenchili.surfmate.surveillance.LiveUmgebung.ABSCHNITT);
            umg = lc != null && lc.optBoolean(at.greenchili.surfmate.surveillance.LiveUmgebung.SCHALTER, false);
        } catch (Throwable ignored) { }
        return new JSONObject().put("ok", true).put("seite", seite()).put("seiten", l).put("design", DESIGN)
                .put("designAktiv", DESIGN.equals(TachoAnsicht.design())).put("umgebungAn", umg);
    }

    /** Sensorwert (Grad, vorzeichenbehaftet) → ganze Prozent, unplausibel oder unbekannt = null. */
    static Integer steigungProzent(double grad) {
        if (Double.isNaN(grad) || Double.isInfinite(grad) || Math.abs(grad) >= 45) return null;
        long p = Math.round(Math.tan(Math.toRadians(grad)) * 100.0);
        if (Math.abs(p) > MAX_PROZENT) return null;
        return (int) p;
    }

    /**
     * Nur die Skizzen-Felder der Live-Umgebung weiter an die Ansicht (Seite, Lage quer, Zone, Art aus festen Listen),
     * dazu Status und Schalter. Alles Fremde fällt weg.
     */
    static JSONObject umgebungFuerTacho(JSONObject a) throws Exception {
        JSONObject r = new JSONObject();
        if (a == null) return r.put("an", false).put("status", "aus").put("objekte", new JSONArray());
        String st = a.optString("status", "aus");
        if (!Arrays.asList("aus", "modell", "leistung", "warm", "keine_erkennung", "startet", "live", "verzoegert").contains(st))
            st = "keine_erkennung";
        r.put("an", a.optBoolean("an", false)).put("status", st);
        JSONArray o = new JSONArray(), roh = a.optJSONArray("objekte");
        boolean zeigen = "live".equals(st) || "verzoegert".equals(st);
        for (int i = 0; zeigen && roh != null && i < roh.length() && o.length() < 24; i++) {
            JSONObject x = roh.optJSONObject(i);
            if (x == null) continue;
            String seite = x.optString("seite"), zone = x.optString("zone"), typ = x.optString("typ");
            if (!Arrays.asList("front", "right", "rear", "left").contains(seite)) continue;
            if (!Arrays.asList("nah", "mittel", "fern").contains(zone)) continue;
            if (!Arrays.asList("auto", "lkw", "person", "rad").contains(typ)) continue;
            int q = Math.max(-1, Math.min(1, x.optInt("quer", 0)));
            o.put(new JSONObject().put("seite", seite).put("quer", q).put("zone", zone).put("typ", typ));
        }
        return r.put("objekte", o);
    }

    /**
     * Felder für die Ansicht: {@code seite} und {@code steigung} {prozent} nur beim Design „Zwilling“; {@code umgebung}
     * nur, wenn dazu die Seite {@code umgebung} gilt und die Ansicht sichtbar ist ({@code sichtbar}).
     *
     * @param abfrage liefert das Ergebnis der Live-Umgebung (zählt als „sichtbar“); im Test ersetzbar
     */
    static void daten(JSONObject r, String design, String seite, boolean sichtbar, double steigungGrad,
                      java.util.concurrent.Callable<JSONObject> abfrage) throws Exception {
        if (!DESIGN.equals(design)) return;
        String s = seite(seite);
        r.put("seite", s);
        Integer p = steigungProzent(steigungGrad);
        if (p != null) r.put("steigung", new JSONObject().put("prozent", p));
        if (UMGEBUNG.equals(s) && sichtbar && abfrage != null) {
            JSONObject a = null;
            try { a = abfrage.call(); } catch (Throwable ignored) { }
            r.put("umgebung", umgebungFuerTacho(a));
        }
    }

    /** Wie oben mit der echten Live-Umgebung. */
    static void daten(JSONObject r, boolean sichtbar, double steigungGrad) throws Exception {
        String s = seite();
        // Integration 0.1.43.34: Der Sammler liest den Neigungssensor nur auf Anforderung (P1 SteigungLive).
        // Ist die Seite „steigung“ sichtbar, fordert sie den Wert an – sonst bliebe sie ohne Regel auf „kein Wert“.
        if (sichtbar && DESIGN.equals(r.optString("design")) && STEIGUNG.equals(s)) {
            at.greenchili.surfmate.byd.SteigungLive.anfordern(System.currentTimeMillis());
        }
        daten(r, r.optString("design"), s, sichtbar, steigungGrad,
                at.greenchili.surfmate.surveillance.LiveUmgebung::abfrage);
    }
}
