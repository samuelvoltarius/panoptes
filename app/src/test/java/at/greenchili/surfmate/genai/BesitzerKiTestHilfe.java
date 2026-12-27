package at.greenchili.surfmate.genai;

import org.json.JSONObject;

/** Test-Hilfe: gespeicherte Regeln und Gruppen für {@link BesitzerKi} nachbauen. */
public final class BesitzerKiTestHilfe {

    private BesitzerKiTestHilfe() {}

    public static void regeln(JSONObject alle, JSONObject gruppen) {
        BesitzerKi.quelle = new KiSperre.Quelle() {
            @Override public JSONObject automationen() { return alle; }
            @Override public JSONObject gruppen() { return gruppen; }
        };
    }

    public static void zurueck() { BesitzerKi.quelle = KiSperre.SPEICHER; }
}
