package at.greenchili.surfmate.tacho;

import org.json.JSONObject;

import java.util.Arrays;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;

/**
 * 0.1.43.30: Sprache und Wörter für das Tacho-Bild. Der Renderer ({@code web/shared/tacho-designs.js}) hat keine festen
 * Texte mehr; die Wörter stehen in den Sprachdateien {@code web/i18n/<sprache>.json}, Abschnitt {@link #ABSCHNITT}.
 * Die Tacho-Ansicht der App liest sie aus der APK und gibt sie mit der eingestellten App-Sprache an die Seite.
 * Rein (ohne Android), damit es testbar ist.
 */
public final class TachoSprache {

    private TachoSprache() {}

    public static final String ABSCHNITT = "tacho_bild";
    public static final List<String> SPRACHEN = Collections.unmodifiableList(Arrays.asList("de", "en", "fr", "it", "nl", "es", "pt", "tr", "pl", "hu"));
    /** Ersatz, wenn die Sprache nicht unterstützt ist oder ein Wort fehlt (wie BYD.i18n in der Web-Oberfläche). */
    public static final String ERSATZ = "en";

    /** Zwei Buchstaben aus einem Sprach-Tag ("de-AT" → "de"); unbekannt → {@link #ERSATZ}. */
    public static String normal(String tag) {
        if (tag == null) return ERSATZ;
        String l = tag.trim().toLowerCase(Locale.ROOT);
        if (l.length() > 2) l = l.substring(0, 2);
        return SPRACHEN.contains(l) ? l : ERSATZ;
    }

    /** Eingestellte App-Sprache (dieselbe Quelle wie die Panoptes-Oberfläche), sonst {@link #ERSATZ}. */
    public static String jetzt() {
        try {
            return normal(at.greenchili.surfmate.server.LocaleManager.get());
        } catch (Throwable t) {
            return ERSATZ;
        }
    }

    /**
     * Wörter aus dem Katalog der Sprache, Lücken aus dem Ersatz-Katalog. Nur Texte (Strings), nichts anderes.
     * Beide Kataloge dürfen null/kaputt sein; dann ein leeres Objekt (die Seite zeigt dann keine Beschriftung).
     */
    public static JSONObject worte(String katalog, String ersatzKatalog) {
        JSONObject aus = new JSONObject();
        kopiere(abschnitt(ersatzKatalog), aus);
        kopiere(abschnitt(katalog), aus);
        return aus;
    }

    private static JSONObject abschnitt(String katalog) {
        if (katalog == null || katalog.isEmpty()) return null;
        try {
            return new JSONObject(katalog).optJSONObject(ABSCHNITT);
        } catch (Exception e) {
            return null;
        }
    }

    private static void kopiere(JSONObject von, JSONObject nach) {
        if (von == null) return;
        Iterator<String> it = von.keys();
        while (it.hasNext()) {
            String k = it.next();
            Object v = von.opt(k);
            if (v instanceof String && !((String) v).isEmpty()) {
                try { nach.put(k, v); } catch (Exception ignored) { }
            }
        }
    }
}
