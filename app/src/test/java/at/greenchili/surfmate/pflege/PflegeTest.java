package at.greenchili.surfmate.pflege;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/** 0.1.43.51: Erinnerung nach Datum oder Kilometern, einmal je Stufe; Kilometer je Radsatz. */
public class PflegeTest {

    private JSONObject konfig;
    private double km = 10_000;
    private LocalDate heute = LocalDate.of(2027, 1, 10);
    private boolean schreibbar = true;
    private ServiceRest service;
    private final List<String> meldungen = new ArrayList<>();

    private final Pflege p = new Pflege(new Pflege.Umgebung() {
        @Override public JSONObject laden() { return konfig; }
        @Override public boolean speichern(JSONObject a) {
            if (!schreibbar) return false;
            try {
                if (konfig == null) konfig = new JSONObject();
                for (java.util.Iterator<String> i = a.keys(); i.hasNext(); ) {
                    String k = i.next();
                    konfig.put(k, a.get(k));
                }
            } catch (org.json.JSONException e) {
                throw new AssertionError(e);
            }
            return true;
        }
        @Override public double km() { return km; }
        @Override public LocalDate heute() { return heute; }
        @Override public ServiceRest service() { return service; }
        @Override public void melden(String titel, String text) { meldungen.add(text); }
    });

    private int status;

    private JSONObject ruf(String was, String body) throws Exception {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        assertTrue(PflegeApiHandler.handle(was.isEmpty() ? "GET" : "POST", "/api/pflege" + (was.isEmpty() ? "" : "/" + was), body, o, p));
        String s = o.toString("UTF-8");
        status = Integer.parseInt(s.substring(9, 12));
        return new JSONObject(s.substring(s.indexOf("\r\n\r\n") + 4));
    }

    private JSONObject eintrag(String body) throws Exception {
        JSONArray a = ruf("eintrag", body).getJSONArray("eintraege");
        return a.getJSONObject(a.length() - 1);
    }

    @Test
    public void abWerkLeerUndStumm() throws Exception {
        assertEquals(0, ruf("", null).getJSONArray("eintraege").length());
        assertEquals(0, p.erinnern());
        assertTrue(meldungen.isEmpty());
    }

    @Test
    public void serviceLautAuto_anzeigeUndErinnerungAbWerkAus() throws Exception {
        assertTrue(ruf("", null).isNull("service"));
        service = ServiceRest.aus(20, 28373, 5);
        JSONObject j = ruf("", null);
        assertEquals("bald", j.getJSONObject("service").getString("stufe"));
        assertFalse(j.getBoolean("serviceErinnern"));
        assertEquals(0, p.erinnern());
        assertTrue("ab Werk aus", meldungen.isEmpty());

        ruf("service", "{\"an\":\"ja\"}");
        assertEquals(400, status);
        assertTrue(ruf("service", "{\"an\":true}").getBoolean("serviceErinnern"));
        schreibbar = false;
        assertEquals("nicht gemerkt, nicht gemeldet", 0, p.erinnern());
        schreibbar = true;
        assertEquals(1, p.erinnern());
        assertEquals("einmal je Stufe", 0, p.erinnern());
        service = null;   // gerade nicht bekannt: nichts erfinden, nichts vergessen
        assertEquals(0, p.erinnern());
        service = ServiceRest.aus(0, 28000, 5);
        assertEquals(1, p.erinnern());
        service = ServiceRest.aus(365, 30000, 5);   // nach dem Service
        assertEquals(0, p.erinnern());
        service = ServiceRest.aus(30, 30000, 5);
        assertEquals(1, p.erinnern());
        assertEquals(3, meldungen.size());
        assertFalse(ruf("service", "{\"an\":false}").getBoolean("serviceErinnern"));
        service = ServiceRest.aus(0, 100, 5);
        assertEquals(0, p.erinnern());
    }

    @Test
    public void stufenNachDatumUndKilometern() throws Exception {
        assertEquals("offen", eintrag("{\"name\":\"Service\"}").getString("stufe"));
        assertEquals("ok", eintrag("{\"name\":\"Pickerl\",\"datum\":\"2027-06-30\"}").getString("stufe"));
        assertEquals("bald", eintrag("{\"name\":\"Pickerl\",\"datum\":\"2027-02-09\"}").getString("stufe"));
        assertEquals("faellig", eintrag("{\"name\":\"Pickerl\",\"datum\":\"2027-01-10\"}").getString("stufe"));
        assertEquals("ok", eintrag("{\"name\":\"Service\",\"km\":11001}").getString("stufe"));
        assertEquals("bald", eintrag("{\"name\":\"Service\",\"km\":11000}").getString("stufe"));
        // was zuerst kommt
        assertEquals("faellig", eintrag("{\"name\":\"Service\",\"km\":10000,\"datum\":\"2028-01-01\"}").getString("stufe"));
    }

    @Test
    public void unbekannterKilometerstandErfindetNichts() throws Exception {
        km = -1;
        JSONObject e = eintrag("{\"name\":\"Service\",\"km\":500}");
        assertEquals("ok", e.getString("stufe"));
        assertTrue(e.isNull("restKm"));
        assertTrue(ruf("", null).isNull("km"));
        assertEquals(0, p.erinnern());
    }

    @Test
    public void erinnertJeStufeEinmal() throws Exception {
        String id = eintrag("{\"name\":\"Pickerl\",\"datum\":\"2027-02-01\",\"monate\":12}").getString("id");
        assertEquals(1, p.erinnern());
        assertEquals(0, p.erinnern());
        heute = LocalDate.of(2027, 2, 1);
        assertEquals(1, p.erinnern());
        assertEquals(0, p.erinnern());
        assertEquals(2, meldungen.size());
        assertTrue(meldungen.get(0), meldungen.get(0).contains("Pickerl"));
        JSONObject e = ruf("erledigt", "{\"id\":\"" + id + "\"}").getJSONArray("eintraege").getJSONObject(0);
        assertEquals("2028-02-01", e.getString("datum"));
        assertEquals("2027-02-01", e.getString("zuletztDatum"));
        assertEquals(0, p.erinnern());
        heute = LocalDate.of(2028, 1, 15);
        assertEquals(1, p.erinnern());
    }

    @Test
    public void ohneSpeichernKeineDauermeldung() throws Exception {
        eintrag("{\"name\":\"Pickerl\",\"datum\":\"2027-01-01\"}");
        schreibbar = false;
        assertEquals(0, p.erinnern());
        assertTrue(meldungen.isEmpty());
        ruf("eintrag", "{\"name\":\"x\"}");
        assertEquals(500, status);
    }

    @Test
    public void erledigtMitKilometerAbstand() throws Exception {
        String id = eintrag("{\"name\":\"Service\",\"km\":10500,\"kmIntervall\":20000}").getString("id");
        km = 10_450;
        assertEquals(30_450, ruf("erledigt", "{\"id\":\"" + id + "\"}").getJSONArray("eintraege").getJSONObject(0).getLong("km"));
        km = 0;   // nicht lesbar: vom alten Ziel weiter
        assertEquals(50_450, ruf("erledigt", "{\"id\":\"" + id + "\"}").getJSONArray("eintraege").getJSONObject(0).getLong("km"));
    }

    @Test
    public void kilometerJeRadsatz() throws Exception {
        String s = ruf("rad", "{\"name\":\"Sommer\"}").getJSONArray("raeder").getJSONObject(0).getString("id");
        String w = ruf("rad", "{\"name\":\"Winter\",\"km\":4000}").getJSONArray("raeder").getJSONObject(1).getString("id");
        ruf("rad-montieren", "{\"id\":\"" + s + "\"}");
        km = 13_000;
        ruf("rad-montieren", "{\"id\":\"" + s + "\"}");   // zweimal: nichts verloren
        km = 15_000;
        JSONArray r = ruf("rad-montieren", "{\"id\":\"" + w + "\"}").getJSONArray("raeder");
        assertEquals(5000, r.getJSONObject(0).getLong("km"));
        assertFalse(r.getJSONObject(0).getBoolean("montiert"));
        km = 16_000;
        r = ruf("", null).getJSONArray("raeder");
        assertEquals(5000, r.getJSONObject(0).getLong("km"));
        assertEquals(5000, r.getJSONObject(1).getLong("km"));
        assertTrue(r.getJSONObject(1).getBoolean("montiert"));
        // Laufleistung berichtigen, während montiert
        r = ruf("rad", "{\"id\":\"" + w + "\",\"km\":6000}").getJSONArray("raeder");
        assertEquals(6000, r.getJSONObject(1).getLong("km"));
        km = 16_100;
        assertEquals(6100, ruf("", null).getJSONArray("raeder").getJSONObject(1).getLong("km"));
    }

    @Test
    public void montierenBrauchtKilometerstand() throws Exception {
        String s = ruf("rad", "{\"name\":\"Sommer\"}").getJSONArray("raeder").getJSONObject(0).getString("id");
        km = -1;
        ruf("rad-montieren", "{\"id\":\"" + s + "\"}");
        assertEquals(409, status);
        ruf("rad-montieren", "{\"id\":\"" + s + "\",\"kmStand\":20000}");
        assertEquals(200, status);
        // kleinerer Stand (falsch gelesen) zieht nichts ab
        km = 100;
        assertEquals(0, ruf("", null).getJSONArray("raeder").getJSONObject(0).getLong("km"));
    }

    @Test
    public void ungueltigeEingaben() throws Exception {
        for (String b : new String[]{"{}", "{\"name\":\" \"}", "{\"name\":\"x\",\"datum\":\"2027-02-30\"}", "{\"name\":\"x\",\"km\":-5}",
                "{\"name\":\"x\",\"monate\":999}", "{\"name\":\"x\",\"km\":\"abc\"}", "kaputt"}) {
            ruf("eintrag", b);
            assertEquals(b, 400, status);
        }
        ruf("eintrag", "{\"id\":\"gibtsnicht\",\"name\":\"x\"}");
        assertEquals(404, status);
        ruf("loeschen", "{\"id\":\"\"}");
        assertEquals(404, status);
        ruf("quatsch", "{}");
        assertEquals(404, status);
        for (int i = 0; i < PflegeRegel.EINTRAEGE_MAX; i++) eintrag("{\"name\":\"n" + i + "\"}");
        ruf("eintrag", "{\"name\":\"zu viel\"}");
        assertEquals(409, status);
    }

    @Test
    public void loeschen() throws Exception {
        String id = eintrag("{\"name\":\"Service\"}").getString("id");
        assertEquals(0, ruf("loeschen", "{\"id\":\"" + id + "\"}").getJSONArray("eintraege").length());
        assertNull(PflegeRegel.montieren(new JSONArray(), "x", 100, heute));
    }
}
