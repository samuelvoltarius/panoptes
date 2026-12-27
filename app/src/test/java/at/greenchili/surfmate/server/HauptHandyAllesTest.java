package at.greenchili.surfmate.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

import at.greenchili.surfmate.auth.FernVollzugriff;
import at.greenchili.surfmate.auth.Kopplungen;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

/** 0.1.43.62 (27.12.2026): das Haupt-Handy stellt alles ein, immer signiert; alle anderen Geräte bekommen nichts dazu. */
public class HauptHandyAllesTest {

    private static final long JETZT = 1_800_000_000_000L, TAG = 24L * 3600 * 1000;
    private Kopplungen k;
    private String haupt, zweit, alt;
    private boolean schalter = true;
    private final List<String> geschrieben = new ArrayList<>();

    @Before
    public void auf() throws Exception {
        Kopplungen.besitzerMelder = null;
        Kopplungen.besitzerFrageMelder = null;
        k = new Kopplungen(new BesitzerHandyTest.Mem());
        haupt = k.anlegen("Haupt", "handy", JETZT - 60_000L, true);
        zweit = k.anlegen("Zweit", "handy", JETZT - 50_000L, true);
        alt = k.anlegen("Alt", "handy", JETZT - 20 * TAG, true);
        setzeSchalter();
        BesitzerApiHandler.kopplungen = k;
        BesitzerApiHandler.wirkung = new BesitzerApiHandler.Wirkung() {
            @Override public JSONObject einstellung(String key, Object wert, boolean ok, String kid) throws Exception {
                geschrieben.add(key + "=" + wert + (ok ? "!" : ""));
                return new JSONObject().put("ok", true);
            }
            @Override public void melde(String text) { }
        };
        BesitzerApiHandler.ratenlimitLeeren();
    }

    private void setzeSchalter() throws Exception {
        java.lang.reflect.Field f = Kopplungen.class.getDeclaredField("hauptSchalter");
        f.setAccessible(true);
        f.set(null, (java.util.function.BooleanSupplier) () -> schalter);
    }

    @After
    public void ab() throws Exception {
        java.lang.reflect.Field f = Kopplungen.class.getDeclaredField("hauptSchalter");
        f.setAccessible(true);
        f.set(null, (java.util.function.BooleanSupplier) () -> FernVollzugriff.get().schalter());
        BesitzerApiHandler.kopplungen = null;
        BesitzerApiHandler.wirkung = new BesitzerApiHandler.Wirkung() { };
        BesitzerApiHandler.ratenlimitLeeren();
    }

    private JSONObject roh(String pfad, String kid, JSONObject b) throws Exception {
        BesitzerApiHandler.ratenlimitLeeren();
        return BesitzerApiHandler.antwort("POST", pfad, b.toString(), kid, JETZT);
    }

    private JSONObject signiert(String pfad, String kid, JSONObject b) throws Exception {
        return roh(pfad, kid, BesitzerSignaturHilfe.signiert(k, kid, pfad, b, JETZT));
    }

    private static JSONObject einst(String key, String wertJson) throws Exception {
        return new JSONObject().put("bestaetigt", true).put("key", key).put("wertJson", wertJson);
    }

    private static JSONObject rechte(String... r) throws Exception {
        return new JSONObject().put("bestaetigt", true).put("rechte", new JSONArray(java.util.Arrays.asList(r)));
    }

    @Test
    public void einstellungNurHauptHandyUndNurSigniert() throws Exception {
        assertTrue(k.istBesitzer(haupt));
        JSONObject b = einst("fahrzeugAktionen.aufsperren", "true").put("bestaetigtFeld", true);
        assertNotEquals("", roh(BesitzerApiHandler.EINSTELLUNG, haupt, b).optString("grund"));   // ohne Signatur nie
        assertTrue(geschrieben.isEmpty());
        assertTrue(signiert(BesitzerApiHandler.EINSTELLUNG, haupt, b).optBoolean("ok"));
        assertEquals("[fahrzeugAktionen.aufsperren=true!]", geschrieben.toString());
        assertEquals("nur_besitzer", signiert(BesitzerApiHandler.EINSTELLUNG, zweit, b).optString("grund"));
        schalter = false;
        assertEquals("nur_haupt", signiert(BesitzerApiHandler.EINSTELLUNG, haupt, b).optString("grund"));
        assertEquals(1, geschrieben.size());
    }

    @Test
    public void wertUndFeldLassenSichUnterwegsNichtTauschen() throws Exception {
        JSONObject b = BesitzerSignaturHilfe.signiert(k, haupt, BesitzerApiHandler.EINSTELLUNG, einst("a.b", "false"), JETZT);
        assertFalse(roh(BesitzerApiHandler.EINSTELLUNG, haupt, new JSONObject(b.toString()).put("wertJson", "true")).optBoolean("ok"));
        assertFalse(roh(BesitzerApiHandler.EINSTELLUNG, haupt, new JSONObject(b.toString()).put("key", "a.c")).optBoolean("ok"));
        assertFalse(roh(BesitzerApiHandler.EINSTELLUNG, haupt, new JSONObject(b.toString()).put("bestaetigtFeld", true)).optBoolean("ok"));
        assertTrue(geschrieben.isEmpty());
        assertEquals("besitzer.einstellung:bestaetigtFeld=0;key=a.b;wert=b5bea41b6c623f7c09f1bf24dcae58ebab3c0cdd90ad966bc43a45b44867e12b",
                BesitzerSignatur.zweck(BesitzerApiHandler.EINSTELLUNG, einst("a.b", "true")));
        assertEquals("werte", signiert(BesitzerApiHandler.EINSTELLUNG, haupt, einst("a.b", "1,2")).optString("grund"));
    }

    @Test
    public void rechteVergibtDasHauptHandyAnderenUndSich() throws Exception {
        JSONObject b = rechte("push", "aufsperren").put("id", zweit);
        schalter = false;
        k.rechteSetzen(zweit, java.util.Collections.singletonList("push"));
        assertEquals("recht_nur_display", signiert(BesitzerApiHandler.GERAET_RECHTE, haupt, b).optString("grund"));
        schalter = true;
        assertTrue(signiert(BesitzerApiHandler.GERAET_RECHTE, haupt, b).optBoolean("ok"));
        assertTrue(k.hatRecht(zweit, "aufsperren"));
        assertEquals("recht", signiert(BesitzerApiHandler.GERAET_RECHTE, haupt, rechte("besitzer").put("id", zweit)).optString("grund"));

        // ältere App ohne „voll“: Aufsperren fällt nicht nebenbei weg und kommt nicht dazu
        assertEquals("recht_nur_display", signiert(BesitzerApiHandler.SELBST, haupt, rechte("aufsperren")).optString("grund"));
        assertTrue(signiert(BesitzerApiHandler.SELBST, haupt, rechte("aufsperren", "kamera").put("voll", true)).optBoolean("ok"));
        assertTrue(signiert(BesitzerApiHandler.SELBST, haupt, rechte("standbild")).optBoolean("ok"));
        assertTrue(k.hatRecht(haupt, "aufsperren") && k.hatRecht(haupt, "standbild") && k.istBesitzer(haupt));
        assertFalse(k.rechte(haupt).contains("kamera"));
        schalter = false;
        assertEquals("nur_haupt", signiert(BesitzerApiHandler.SELBST, haupt, rechte("fernansicht").put("voll", true)).optString("grund"));
    }

    @Test
    public void alteKopplungEntfernen() throws Exception {
        JSONObject b = new JSONObject().put("bestaetigt", true).put("id", alt);
        schalter = false;
        assertEquals("nur_neue", signiert(BesitzerApiHandler.ENTFERNEN, haupt, b).optString("grund"));
        schalter = true;
        assertTrue(signiert(BesitzerApiHandler.ENTFERNEN, haupt, b).optBoolean("ok"));
        assertFalse(k.istHandy(alt));
        assertEquals("nur_neue", signiert(BesitzerApiHandler.ENTFERNEN, haupt, new JSONObject().put("bestaetigt", true).put("id", haupt)).optString("grund"));
    }

    @Test
    public void faceIdFreigabeAusVollzugriffNurFuersHauptHandy() {
        assertTrue(EinstellungenApiHandler.passkeyErlaubt(true, false, false));
        assertTrue(EinstellungenApiHandler.passkeyErlaubt(false, true, true));
        assertFalse(EinstellungenApiHandler.passkeyErlaubt(false, true, false));
        assertFalse(EinstellungenApiHandler.passkeyErlaubt(false, false, true));
    }

    @Test
    public void quelleUndSchluesselBleibenAmAuto() throws Exception {
        for (String s : EinstellungenApiHandler.HAUPT_NIE) {
            assertEquals(s, "nurAmAuto", EinstellungenApiHandler.vomHauptHandy(s, "x", true, haupt).getJSONObject("fehler").optString(s));
        }
        assertEquals("unbekannt", EinstellungenApiHandler.vomHauptHandy("ladeplan.v", 1, true, haupt).optString("grund"));
    }

    @Test
    public void displayUndTachoNurHauptHandyUndNurImStand() {
        java.util.function.BooleanSupplier vorher = WebSitzungRechte.imStand;
        try {
            for (String p : WebHandyGuard.HAUPT_BEREICHE) {
                WebSitzungRechte.imStand = () -> true;
                assertTrue(p, WebHandyGuard.blocks("POST", p));
                assertTrue(p, WebHandyGuard.hauptErlaubt("POST", p, "{}", true));
                assertFalse(p, WebHandyGuard.hauptErlaubt("POST", p, "{}", false));
                WebSitzungRechte.imStand = () -> false;
                assertFalse(p, WebHandyGuard.hauptErlaubt("POST", p, "{}", true));
                assertTrue(p, WebHandyGuard.hauptErlaubt("GET", p, null, true));
            }
            WebSitzungRechte.imStand = () -> true;
            for (String p : new String[]{"/api/tacho/sicht", "/api/tacho/navi/fahrt", "/api/kopplungen", "/api/backup/export", "/api/notzugang"}) {
                assertFalse(p, WebHandyGuard.hauptErlaubt("POST", p, "{}", true));
                assertFalse(p, WebHandyGuard.hauptErlaubt("GET", p, null, true));
            }
        } finally {
            WebSitzungRechte.imStand = vorher;
        }
    }

    @Test
    public void kiSchalterNurAlsJaNein() throws Exception {
        AssistentSchalter.Speicher vorher = AssistentSchalter.speicher;
        JSONObject[] neu = new JSONObject[1];
        AssistentSchalter.speicher = new AssistentSchalter.Speicher() {
            @Override public JSONObject lade() { return new JSONObject(); }
            @Override public boolean speichere(JSONObject a) { neu[0] = a; return true; }
        };
        try {
            assertEquals("werte", EinstellungenApiHandler.vomHauptHandy("assistent.geraete", "ja", true, haupt).optString("grund"));
            assertEquals("unbekannt", EinstellungenApiHandler.vomHauptHandy("assistent.freigabe", true, true, haupt).optString("grund"));
            assertTrue(neu[0] == null);
        } finally {
            AssistentSchalter.speicher = vorher;
        }
    }
}
