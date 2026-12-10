package at.greenchili.surfmate.charging;

import org.json.JSONObject;

/** Testzugang zu {@link PlanIst#route(JSONObject, long)} aus anderen Paketen (Vertragstests). */
public final class PlanIstZugang {
    private PlanIstZugang() {}

    public static JSONObject route(JSONObject plan, long jetzt) {
        return PlanIst.route(plan, jetzt);
    }
}
