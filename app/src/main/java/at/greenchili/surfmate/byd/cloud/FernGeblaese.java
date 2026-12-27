package at.greenchili.surfmate.byd.cloud;

import org.json.JSONException;
import org.json.JSONObject;

/**
 * Stärke, Richtung und Kühlung für den Klima-Fernstart ({@code OPENAIR}), 0.1.43.59. Rein und unveränderlich.
 *
 * <p>{@link #AUTO} ist der Standard: es kommt kein Feld dazu, der Befehl bleibt genau wie bisher. Nur auf eigene Wahl
 * gehen {@code airConditioningMode 2} (von Hand), {@code windLevel} 1–7, {@code windMode} 1–5 und auf Wunsch
 * {@code acSwitch} (1 nur Gebläse, 2 Kühlung an) mit. Feldnamen und Werte: Protokollwissen aus pyBYD (MIT-Lizenz,
 * Issue 123; dort an einem Dolphin Surf gemessen), kein übernommener Code. Ohne {@code windMode} bleibt das Gebläse
 * dort trotz {@code windLevel} auf Stufe 1, darum geht die Richtung immer mit.
 *
 * <p><b>Noch nicht am eigenen Auto geprüft.</b>
 */
public final class FernGeblaese {

    public static final int STUFE_MIN = 1, STUFE_MAX = 7;
    /** {@code windMode}: 1 Gesicht, 2 Gesicht und Füße, 3 Füße, 4 Scheibe und Füße, 5 Scheibe. */
    public static final int RICHTUNG_MIN = 1, RICHTUNG_MAX = 5, RICHTUNG_STANDARD = 2;

    /** Wie bisher: das Auto regelt das Gebläse selbst. */
    public static final FernGeblaese AUTO = new FernGeblaese(0, 0, null);

    public final int stufe;
    public final int richtung;
    /** null = nicht mitsenden (das Auto entscheidet), true = Kühlung an, false = nur Gebläse. */
    public final Boolean kuehlung;

    private FernGeblaese(int stufe, int richtung, Boolean kuehlung) {
        this.stufe = stufe;
        this.richtung = richtung;
        this.kuehlung = kuehlung;
    }

    /** Eigene Wahl; außerhalb der Grenzen: {@link IllegalArgumentException} (nie still gerundet). */
    public static FernGeblaese von(int stufe, int richtung, Boolean kuehlung) {
        if (stufe < STUFE_MIN || stufe > STUFE_MAX) throw new IllegalArgumentException("stufe 1..7");
        if (richtung < RICHTUNG_MIN || richtung > RICHTUNG_MAX) throw new IllegalArgumentException("richtung 1..5");
        return new FernGeblaese(stufe, richtung, kuehlung);
    }

    public static FernGeblaese stufe(int stufe) {
        return von(stufe, RICHTUNG_STANDARD, null);
    }

    public boolean istAuto() {
        return stufe == 0;
    }

    /**
     * Feld {@code fernGeblaese} einer Anfrage: fehlt/null → {@link #AUTO}, sonst {@code {stufe, richtung?, kuehlung?}}.
     * Jeder andere Inhalt (Text, Kommazahl, unbekanntes Feld, fehlende Stufe) wirft – ein Tippfehler darf nie einen
     * anderen Befehl an das Auto ergeben.
     */
    public static FernGeblaese ausAnfrage(JSONObject anfrage) {
        if (anfrage == null || !anfrage.has("fernGeblaese") || anfrage.isNull("fernGeblaese")) return AUTO;
        Object roh = anfrage.opt("fernGeblaese");
        if (!(roh instanceof JSONObject)) throw new IllegalArgumentException("fernGeblaese: object");
        JSONObject o = (JSONObject) roh;
        java.util.Iterator<String> it = o.keys();
        while (it.hasNext()) {
            String k = it.next();
            if (!"stufe".equals(k) && !"richtung".equals(k) && !"kuehlung".equals(k)) {
                throw new IllegalArgumentException("fernGeblaese: " + k);
            }
        }
        int richtung = o.has("richtung") ? ganz(o.opt("richtung")) : RICHTUNG_STANDARD;
        Boolean kuehlung = null;
        if (o.has("kuehlung") && !o.isNull("kuehlung")) {
            if (!(o.opt("kuehlung") instanceof Boolean)) throw new IllegalArgumentException("kuehlung: true/false");
            kuehlung = (Boolean) o.opt("kuehlung");
        }
        return von(ganz(o.opt("stufe")), richtung, kuehlung);
    }

    private static int ganz(Object w) {
        if (w instanceof Integer || w instanceof Long) {
            long l = ((Number) w).longValue();
            if (l >= 0 && l <= 100) return (int) l;
        }
        throw new IllegalArgumentException("fernGeblaese: whole number");
    }

    /** Ergänzt die Felder im {@code OPENAIR}-Befehl. Bei {@link #AUTO} wird nichts angefasst. */
    void eintragen(JSONObject params) throws JSONException {
        if (istAuto()) return;
        params.put("airConditioningMode", 2);
        params.put("windLevel", stufe);
        params.put("windMode", richtung);
        if (kuehlung != null) params.put("acSwitch", kuehlung ? 2 : 1);
    }

    @Override
    public String toString() {
        return istAuto() ? "auto" : "stufe " + stufe + ", richtung " + richtung
                + (kuehlung == null ? "" : kuehlung ? ", kuehlung an" : ", nur geblaese");
    }
}
