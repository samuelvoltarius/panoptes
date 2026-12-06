package at.greenchili.surfmate.uebergabe;

import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * P3 (06.12.2026): Fahrzeug-Übergabe beim Verkauf – die reinen Regeln, ohne Löschen.
 *
 * <p>Ablauf mit doppelter Bestätigung:
 * <ol>
 *   <li>{@code vorbereiten}: nur direkt am Autobildschirm, nur im Stand. Liefert eine Kennung und einen sechsstelligen
 *       Code, gültig {@link #GUELTIG_MS}. Der Code steht nur am Bildschirm.</li>
 *   <li>{@code ausfuehren}: dieselbe Kennung, der abgetippte Code UND der Satz {@link #SATZ}. Genau einmal verwendbar;
 *       drei falsche Codes verwerfen die Kennung.</li>
 * </ol>
 * Teile, die immer dabei sind: Kopplungen (Handys, PC, Home Assistant, Schlüssel) und Konten/Zugangsdaten.
 * Wählbar (Standard alle an): Fahrten, Laden, Orte, Aufnahmen, Regeln, Sitz, Protokolle.
 */
public final class UebergabeRegel {

    public static final long GUELTIG_MS = 3 * 60_000L;
    public static final int MAX_FEHLVERSUCHE = 3;
    /** Muss genau so (Groß/klein egal, Umlaut oder oe) eingetippt werden. */
    public static final String SATZ = "ALLES LÖSCHEN";

    public static final String KOPPLUNGEN = "kopplungen";
    public static final String KONTEN = "konten";
    public static final String FAHRTEN = "fahrten";
    public static final String LADEN = "laden";
    public static final String ORTE = "orte";
    public static final String AUFNAHMEN = "aufnahmen";
    public static final String REGELN = "regeln";
    public static final String SITZ = "sitz";
    public static final String PROTOKOLLE = "protokolle";

    public static final List<String> PFLICHT = Collections.unmodifiableList(Arrays.asList(KOPPLUNGEN, KONTEN));
    public static final List<String> WAEHLBAR = Collections.unmodifiableList(Arrays.asList(
            FAHRTEN, LADEN, ORTE, AUFNAHMEN, REGELN, SITZ, PROTOKOLLE));

    public static final String OK = "ok";
    public static final String NICHT_AM_AUTO = "nur_am_autobildschirm";
    public static final String NICHT_IM_STAND = "nur_im_stand";
    public static final String KEINE_VORBEREITUNG = "nicht_vorbereitet";
    public static final String ABGELAUFEN = "abgelaufen";
    public static final String CODE_FALSCH = "code_falsch";
    public static final String SATZ_FALSCH = "satz_falsch";
    public static final String GESPERRT = "zu_viele_fehlversuche";
    public static final String TEILE_UNGUELTIG = "teile_ungueltig";

    private final SecureRandom zufall;
    private String kennung;
    private String code;
    private long bisMs;
    private int fehlversuche;
    private Set<String> teile;

    public UebergabeRegel() {
        this(new SecureRandom());
    }

    UebergabeRegel(SecureRandom zufall) {
        this.zufall = zufall;
    }

    /** Teile aus der Auswahl: Pflichtteile immer, dazu die gewählten. Null bei unbekanntem Teil. */
    public static Set<String> teile(List<String> gewaehlt) {
        Set<String> s = new LinkedHashSet<>(PFLICHT);
        if (gewaehlt == null) {
            s.addAll(WAEHLBAR);
            return s;
        }
        for (String g : gewaehlt) {
            String t = g == null ? "" : g.trim().toLowerCase(Locale.ROOT);
            if (PFLICHT.contains(t)) continue;
            if (!WAEHLBAR.contains(t)) return null;
            s.add(t);
        }
        return s;
    }

    /** Ob der Fahrzustand die Übergabe erlaubt: Gang P und 0 km/h (unbekannter Gang nur bei 0 km/h). */
    public static boolean imStand(String gang, double kmh) {
        if (Double.isNaN(kmh) || kmh > 0.5) return false;
        return gang == null || "P".equals(gang);
    }

    /** Ergebnis von {@link #vorbereiten}. */
    public static final class Vorbereitung {
        public final String grund, kennung, code;
        public final long bisMs;
        public final Set<String> teile;

        Vorbereitung(String grund, String kennung, String code, long bisMs, Set<String> teile) {
            this.grund = grund;
            this.kennung = kennung;
            this.code = code;
            this.bisMs = bisMs;
            this.teile = teile;
        }
    }

    public synchronized Vorbereitung vorbereiten(boolean amAuto, boolean imStand, List<String> gewaehlt, long jetztMs) {
        if (!amAuto) return new Vorbereitung(NICHT_AM_AUTO, null, null, 0, null);
        if (!imStand) return new Vorbereitung(NICHT_IM_STAND, null, null, 0, null);
        Set<String> t = teile(gewaehlt);
        if (t == null) return new Vorbereitung(TEILE_UNGUELTIG, null, null, 0, null);
        byte[] b = new byte[16];
        zufall.nextBytes(b);
        StringBuilder k = new StringBuilder();
        for (byte x : b) k.append(String.format(Locale.ROOT, "%02x", x));
        kennung = k.toString();
        code = String.format(Locale.ROOT, "%06d", zufall.nextInt(1_000_000));
        bisMs = jetztMs + GUELTIG_MS;
        fehlversuche = 0;
        teile = t;
        return new Vorbereitung(OK, kennung, code, bisMs, t);
    }

    /** Satz vergleichen: Groß/klein egal, „OE“ = „Ö“, Leerzeichen am Rand egal. */
    static boolean satzPasst(String eingabe) {
        if (eingabe == null) return false;
        String e = eingabe.trim().toUpperCase(Locale.ROOT).replace("OE", "Ö").replaceAll("\\s+", " ");
        return SATZ.equals(e);
    }

    /**
     * Zweite Bestätigung prüfen. Bei {@link #OK} ist die Kennung verbraucht und {@code teileOut[0]} enthält die Teile.
     */
    @SuppressWarnings("unchecked")
    public synchronized String pruefen(boolean amAuto, boolean imStand, String kennungEin, String codeEin, String satz,
                                       long jetztMs, Set<String>[] teileOut) {
        if (!amAuto) return NICHT_AM_AUTO;
        if (kennung == null || kennungEin == null || !kennung.equals(kennungEin)) return KEINE_VORBEREITUNG;
        if (jetztMs > bisMs) {
            verwerfen();
            return ABGELAUFEN;
        }
        if (!imStand) return NICHT_IM_STAND;
        if (codeEin == null || !code.equals(codeEin.trim())) {
            fehlversuche++;
            if (fehlversuche >= MAX_FEHLVERSUCHE) {
                verwerfen();
                return GESPERRT;
            }
            return CODE_FALSCH;
        }
        if (!satzPasst(satz)) return SATZ_FALSCH;
        if (teileOut != null && teileOut.length > 0) teileOut[0] = teile;
        verwerfen();
        return OK;
    }

    public synchronized void verwerfen() {
        kennung = null;
        code = null;
        bisMs = 0;
        fehlversuche = 0;
        teile = null;
    }
}
