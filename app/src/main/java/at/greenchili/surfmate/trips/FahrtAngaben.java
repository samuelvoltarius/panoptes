package at.greenchili.surfmate.trips;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * 0.1.43.51 Fahrtenbuch mit Zweck: was der Nutzer selbst zu einer Fahrt einträgt (privat/dienstlich, Zweck und – nur
 * nach Einschalten – Start und Ziel in Worten). Reine Regeln ohne Datenbank.
 *
 * <ul>
 *   <li>Eine private Fahrt hat weder Zweck noch Orte: Beim Wechsel auf privat verschwinden beide.</li>
 *   <li>Orte sind getippter Text, nie Koordinaten. Ohne den Schalter werden sie weder angenommen noch geliefert.</li>
 *   <li>Jede Änderung ergibt eine Protokollzeile mit altem und neuem Wert.</li>
 * </ul>
 */
public final class FahrtAngaben {

    public static final String OFFEN = "", PRIVAT = "privat", DIENSTLICH = "dienstlich";
    static final int ZWECK_MAX = 200, ORT_MAX = 120;

    public final String art, zweck, von, nach;
    /** Zeitpunkt der ersten Eintragung bzw. letzten Änderung (ms); 0 = nie. */
    public final long eingetragen, geaendert;

    FahrtAngaben(String art, String zweck, String von, String nach, long eingetragen, long geaendert) {
        this.art = art;
        this.zweck = zweck;
        this.von = von;
        this.nach = nach;
        this.eingetragen = eingetragen;
        this.geaendert = geaendert;
    }

    static final FahrtAngaben LEER = new FahrtAngaben(OFFEN, "", "", "", 0, 0);

    public boolean dienstlich() {
        return DIENSTLICH.equals(art);
    }

    /** Eine Zeile im Änderungsprotokoll. */
    public static final class Aenderung {
        public final long startMs, zeit;
        public final String feld, alt, neu;

        Aenderung(long startMs, long zeit, String feld, String alt, String neu) {
            this.startMs = startMs;
            this.zeit = zeit;
            this.feld = feld;
            this.alt = alt;
            this.neu = neu;
        }
    }

    /** Eine Zeile Text: ohne Steuerzeichen, Leerraum zusammengezogen, gekürzt. */
    static String text(String s, int max) {
        if (s == null) return "";
        String t = s.replaceAll("[\\p{Cntrl}\\u2028\\u2029]+", " ").replaceAll("\\s+", " ").trim();
        if (t.length() <= max) return t;
        // kein halbes Emoji am Ende
        int ende = Character.isHighSurrogate(t.charAt(max - 1)) ? max - 1 : max;
        return t.substring(0, ende).trim();
    }

    static boolean artGueltig(String a) {
        return OFFEN.equals(a) || PRIVAT.equals(a) || DIENSTLICH.equals(a);
    }

    /**
     * Neuer Stand aus der Anfrage; nur genannte Felder ändern sich. {@code null} = ungültige Art.
     *
     * @param orteAn Schalter „Start und Ziel eintragen“; aus = Felder {@code von}/{@code nach} werden nicht angenommen
     */
    static FahrtAngaben anwenden(FahrtAngaben alt, JSONObject req, boolean orteAn, long jetzt) {
        String art = req.has("art") ? req.optString("art", "?") : alt.art;
        if (!artGueltig(art)) return null;
        boolean dienst = DIENSTLICH.equals(art);
        String zweck = !dienst ? "" : req.has("zweck") ? text(req.optString("zweck", ""), ZWECK_MAX) : alt.zweck;
        String von = !dienst ? "" : orteAn && req.has("von") ? text(req.optString("von", ""), ORT_MAX) : alt.von;
        String nach = !dienst ? "" : orteAn && req.has("nach") ? text(req.optString("nach", ""), ORT_MAX) : alt.nach;
        return new FahrtAngaben(art, zweck, von, nach, alt.eingetragen > 0 ? alt.eingetragen : jetzt, jetzt);
    }

    /**
     * Protokollzeilen von {@code alt} nach {@code neu}; leer = nichts geändert. Verschwinden die Orte, weil die Fahrt
     * nicht mehr dienstlich ist, steht der alte Ort nicht im Protokoll.
     */
    static List<Aenderung> unterschiede(long startMs, FahrtAngaben alt, FahrtAngaben neu, long jetzt) {
        List<Aenderung> l = new ArrayList<>();
        if (!alt.art.equals(neu.art)) l.add(new Aenderung(startMs, jetzt, "art", alt.art, neu.art));
        if (!alt.zweck.equals(neu.zweck)) l.add(new Aenderung(startMs, jetzt, "zweck", alt.zweck, neu.zweck));
        if (!alt.von.equals(neu.von)) l.add(new Aenderung(startMs, jetzt, "von", neu.dienstlich() ? alt.von : "", neu.von));
        if (!alt.nach.equals(neu.nach)) l.add(new Aenderung(startMs, jetzt, "nach", neu.dienstlich() ? alt.nach : "", neu.nach));
        return l;
    }

    /** Für die Oberfläche; Orte nur bei dienstlichen Fahrten und eingeschaltetem Schalter. */
    JSONObject json(boolean orteAn) throws JSONException {
        JSONObject o = new JSONObject().put("art", art).put("zweck", zweck).put("eingetragen", eingetragen).put("geaendert", geaendert);
        if (orteAn && dienstlich()) o.put("von", von).put("nach", nach);
        return o;
    }

    /** Kilometergeld in Cent-genauer Summe; ungültige Werte zählen 0. */
    static double kilometergeld(double km, double satz) {
        if (!(km > 0) || !(satz > 0) || Double.isInfinite(km) || Double.isInfinite(satz)) return 0;
        return java.math.BigDecimal.valueOf(km).multiply(java.math.BigDecimal.valueOf(satz))
                .setScale(2, java.math.RoundingMode.HALF_UP).doubleValue();
    }
}
