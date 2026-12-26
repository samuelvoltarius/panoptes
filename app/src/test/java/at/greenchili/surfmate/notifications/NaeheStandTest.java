package at.greenchili.surfmate.notifications;

import static org.junit.Assert.assertEquals;

import at.greenchili.surfmate.notifications.MeldeAbstand.Naehe;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

/** 0.1.43.57 Nähe nur aus Vorhandenem: im Stand keine Abfrage, unklare Antworten sind „unbekannt“. */
public class NaeheStandTest {

    static final String BT = "0123456789abcdef";
    long jetzt = 5_000_000L;
    boolean an = true;
    int fragen = 0;
    JSONObject antwort;

    final NaeheStand n = new NaeheStand(new NaeheStand.Umgebung() {
        public long jetzt() { return jetzt; }
        public boolean zuendungAn() { return an; }
        public JSONObject bluetooth() { fragen++; return antwort; }
    });

    static JSONObject geraet(String h, boolean da) throws Exception {
        return new JSONObject().put("ok", true).put("geraete", new JSONArray().put(new JSONObject().put("h", h).put("da", da)));
    }

    @Test
    public void verbundenGetrenntUnbekannt() throws Exception {
        antwort = geraet(BT, true);
        assertEquals(Naehe.NAH, n.naehe("a", BT));
        jetzt += NaeheStand.GILT_MS;
        antwort = geraet(BT, false);
        assertEquals(Naehe.FERN, n.naehe("a", BT));
        jetzt += NaeheStand.GILT_MS;
        antwort = null;
        assertEquals(Naehe.UNBEKANNT, n.naehe("a", BT));
        assertEquals(3, fragen);
    }

    @Test
    public void ohneZuendungOderZuordnungWirdNichtGefragt() throws Exception {
        antwort = geraet(BT, true);
        an = false;
        assertEquals(Naehe.UNBEKANNT, n.naehe("a", BT));
        an = true;
        assertEquals(Naehe.UNBEKANNT, n.naehe("a", ""));
        assertEquals(Naehe.UNBEKANNT, n.naehe("a", null));
        assertEquals(0, fragen);
    }

    @Test
    public void antwortGiltKurzUndUeberlebtKeinenUhrsprung() throws Exception {
        antwort = geraet(BT, true);
        n.naehe("a", BT);
        jetzt += NaeheStand.GILT_MS - 1;
        n.naehe("a", BT);
        assertEquals(1, fragen);
        jetzt -= 1_000_000L;
        antwort = geraet(BT, false);
        assertEquals(Naehe.FERN, n.naehe("a", BT));
        assertEquals(2, fragen);
    }

    @Test
    public void annaeherungZaehltNurFuerDiesesHandyUndNurKurz() {
        an = false;
        n.gesehen("a");
        n.gesehen(null);
        assertEquals(Naehe.NAH, n.naehe("a", ""));
        assertEquals(Naehe.UNBEKANNT, n.naehe("b", ""));
        assertEquals(Naehe.UNBEKANNT, n.naehe(null, ""));
        jetzt += NaeheStand.ANNAEHERUNG_MS;
        assertEquals(Naehe.UNBEKANNT, n.naehe("a", ""));
        assertEquals(0, fragen);
    }

    @Test
    public void ausnahmeHeisstUnbekannt() {
        NaeheStand kaputt = new NaeheStand(new NaeheStand.Umgebung() {
            public long jetzt() { return 1L; }
            public boolean zuendungAn() { return true; }
            public JSONObject bluetooth() { throw new IllegalStateException("weg"); }
        });
        assertEquals(Naehe.UNBEKANNT, kaputt.naehe("a", BT));
        new NaeheStand(new NaeheStand.Umgebung() {
            public long jetzt() { throw new IllegalStateException("Uhr weg"); }
            public boolean zuendungAn() { return true; }
            public JSONObject bluetooth() { return null; }
        }).gesehen("a");   // darf das Aufsperren beim Annähern nicht stören
    }
}
