package at.greenchili.surfmate.planer;

import org.json.JSONObject;

/**
 * 0.1.43.40 Autowerte (AUTOWERTE_VERTRAG §5.5, Planer API_FUER_SURFMATE §22.2): Planen aus dem Auto mit
 * {@code "soc_start": "auto"} und {@code auto} – der Planer nimmt dann Ladestand, SoH, Temperaturen und den gelernten
 * Verbrauch des Autos und antwortet mit dem Block {@code autowerte}.
 *
 * <p>Die Oberfläche ({@code navi.html}) schickt {@code soc_start: "auto"} und den Ladestand, den sie gerade sieht, im
 * internen Feld {@link #FELD_JETZT}. Das Auto entscheidet hier:
 * <ul>
 *   <li>Einwilligung ({@link AutowerteWahl#aktiv}) und Planer-Schlüssel da → {@code "auto"} bleibt, {@code auto} = eigene
 *       Kennung.</li>
 *   <li>sonst (oder für den Versuch ohne Schlüssel nach 401) → die Zahl wie bisher ({@link #FELD_JETZT}, sonst 80 %).</li>
 * </ul>
 * Eine Zahl in {@code soc_start} bleibt immer unverändert. {@link #FELD_JETZT} geht nie hinaus. Rein.
 */
public final class AutowertePlan {

    /** Nur zwischen navi.html und dem Auto: Ladestand, den die Oberfläche gerade anzeigt. */
    public static final String FELD_JETZT = "_soc_jetzt";
    static final double VORGABE = 80;

    private AutowertePlan() {}

    /**
     * @param mitAutowerten Einwilligung da und ein Planer-Schlüssel geht mit
     * @param autoId        eigene Auto-Kennung (Vertrag 9) oder null
     */
    public static String einsetzen(String body, boolean mitAutowerten, String autoId) {
        try {
            JSONObject b = new JSONObject(body);
            Object soc = b.opt("soc_start");
            boolean auto = "auto".equals(soc);
            Object jetzt = b.remove(FELD_JETZT);
            if (!auto) return b.toString();
            if (mitAutowerten && autoId != null && autoId.matches("^[A-Za-z0-9_-]{1,32}$")) {
                if (!b.has("auto")) b.put("auto", autoId);
                return b.toString();
            }
            double z = jetzt instanceof Number ? ((Number) jetzt).doubleValue() : Double.NaN;
            b.put("soc_start", !Double.isNaN(z) && z > 0 && z <= 100 ? Math.round(z) : Math.round(VORGABE));
            return b.toString();
        } catch (Exception e) {
            return body;
        }
    }
}
