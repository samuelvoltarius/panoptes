package at.greenchili.surfmate.planer;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.json.JSONObject;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

/** 0.1.43.44: Nur das Annehmen am Auto merkt die Route für „geplant gegen tatsächlich“ – Anzeigen und Ablehnen nicht. */
public class PlanerRoutePlanMerkenTest {

    final List<JSONObject> gemerkt = new ArrayList<>();
    final List<Long> zeiten = new ArrayList<>();
    String angenommen = "";

    PlanerRoute route(String planJson) {
        return new PlanerRoute(new PlanerRoute.Umgebung() {
            public Object[] http(String m, String op, String[] t, String body) {
                try {
                    if (op.startsWith("meine-route") || op.startsWith("auto-abholen")) {
                        return new Object[]{200, new JSONObject().put("plan", new JSONObject(planJson))};
                    }
                    return new Object[]{200, new JSONObject().put("ok", true)};
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            }
            public String[] token() { return new String[]{"X-Geraete-Token", "x"}; }
            public String autoId() { return "a-0123456789abcdef"; }
            public String angenommen() { return angenommen; }
            public String abgelehnt() { return ""; }
            public void merke(String k, String id) { if ("routeAngenommen".equals(k)) angenommen = id; }
            public boolean unterwegsAn() { return true; }
            public void routeNeuLaden() { }
            @Override public void planMerken(JSONObject plan, long now) { gemerkt.add(plan); zeiten.add(now); }
        });
    }

    static final String NEU = "{\"titel\":\"A → B\",\"erstellt\":\"2026-12-10T08:00:00Z\",\"plan_id\":\"p_0123456789abcdef0123456789abcdef\","
            + "\"stopps\":[{\"name\":\"Ladepark\",\"lat\":48.1,\"lon\":14.6,\"kwh\":18.4,\"preis\":9.8,\"saeule_id\":\"AT*ABC*E1\"}]}";

    @Test
    public void annehmenMerktPlanMitPlanIdUndStopps() throws Exception {
        PlanerRoute p = route(NEU);
        p.status(1_000);
        p.ablehnen("2026-12-10T08:00:00Z", 2_000);
        assertTrue("Anzeigen und Ablehnen merken nichts", gemerkt.isEmpty());
        assertTrue(p.annehmen("2026-12-10T08:00:00Z", 5_000).getBoolean("ok"));
        assertEquals(1, gemerkt.size());
        assertEquals(5_000L, (long) zeiten.get(0));
        assertEquals("p_0123456789abcdef0123456789abcdef", gemerkt.get(0).getString("plan_id"));
        assertEquals("AT*ABC*E1", gemerkt.get(0).getJSONArray("stopps").getJSONObject(0).getString("saeule_id"));
    }

    @Test
    public void andererStandMerktNichts() throws Exception {
        PlanerRoute p = route(NEU);
        assertFalse(p.annehmen("2026-01-01T00:00:00Z", 5_000).getBoolean("ok"));
        assertTrue(gemerkt.isEmpty());
    }

    @Test
    public void alteAntwortOhneNeueFelderWirdTrotzdemAngenommen() throws Exception {
        PlanerRoute p = route(PlanerRouteTest.PLAN);
        assertTrue(p.annehmen("2026-10-21T08:00:00Z", 5_000).getBoolean("ok"));
        assertEquals(1, gemerkt.size());
        assertFalse(gemerkt.get(0).has("plan_id"));
        assertNull(gemerkt.get(0).getJSONArray("stopps").getJSONObject(0).opt("saeule_id"));
    }
}
