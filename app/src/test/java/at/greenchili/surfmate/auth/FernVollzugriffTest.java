package at.greenchili.surfmate.auth;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.json.JSONObject;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

/**
 * Fern-Vollzugriff (07.12.2026, KONZEPT_BESITZER_VOLLZUGRIFF): Schalter ab Werk aus, Sitzung bis Widerruf, Widerruf
 * sofort, nur Telegram-Kopplung oder Besitzer-Handy mit bestätigtem Schlüssel, Zahlenabgleich mit Sperre.
 */
public class FernVollzugriffTest {

    static final class Mem implements FernVollzugriff.Speicher {
        JSONObject stand;

        public JSONObject lade() {
            try {
                return stand == null ? null : new JSONObject(stand.toString());
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }

        public boolean speichere(JSONObject s) {
            try {
                stand = new JSONObject(s.toString());
            } catch (Exception e) {
                return false;
            }
            return true;
        }
    }

    private static AuthManager.JwtValidation gueltig(String scope) {
        AuthManager.JwtValidation v = AuthManager.JwtValidation.success("geraet");
        v.scope = scope;
        return v;
    }

    private static AuthManager.JwtValidation pruefe(Kopplungen k, FernVollzugriff fv, String kid, String sid, long t)
            throws Exception {
        JSONObject p = new JSONObject();
        if (kid != null) p.put("kid", kid);
        if (sid != null) p.put("sid", sid);
        return AuthManager.kopplungPruefen(gueltig(FernVollzugriff.SCOPE), p, k, fv, t);
    }

    @Test
    public void schalterAbWerkAusUndOhneSchalterKeineSitzung() {
        FernVollzugriff fv = new FernVollzugriff(new Mem());
        assertFalse(fv.schalter());
        assertNull(fv.anlegen("k1", FernVollzugriff.WEG_TELEGRAM, 1L));
        assertEquals("vollzugriff_aus", fv.anfrageErlaubt(1L));
    }

    @Test
    public void sitzungBisWiderrufUndSchalterAusBeendetAlle() throws Exception {
        Mem m = new Mem();
        FernVollzugriff fv = new FernVollzugriff(m);
        fv.schalterSetzen(true, 1L);
        String a = fv.anlegen("k1", FernVollzugriff.WEG_TELEGRAM, 1L);
        String b = fv.anlegen("k2", FernVollzugriff.WEG_HANDY, 1L);
        assertNotNull(a);
        assertTrue(fv.pruefe(a, "k1", 2L));
        assertFalse("andere Kopplung", fv.pruefe(a, "k2", 2L));
        // nach einem Neustart (neue Instanz, gleicher Speicher) gilt sie weiter – ein Update beendet sie nicht
        FernVollzugriff neu = new FernVollzugriff(m);
        assertTrue(neu.pruefe(b, "k2", 3L));
        assertTrue(neu.widerrufen(b, 4L));
        assertFalse("Widerruf sofort", neu.pruefe(b, "k2", 4L));
        // ohne festes Ende: auch nach 20 Tagen, solange benutzt
        long tag = 24L * 3600 * 1000;
        assertTrue(neu.pruefe(a, "k1", 20 * tag));
        assertTrue(neu.pruefe(a, "k1", 40 * tag));
        // Notbremse: 30 Tage unbenutzt
        assertFalse(neu.pruefe(a, "k1", 71 * tag));
        String c = neu.anlegen("k3", FernVollzugriff.WEG_TELEGRAM, 80 * tag);
        assertTrue(neu.pruefe(c, "k3", 80 * tag));
        neu.schalterSetzen(false, 81 * tag);
        assertFalse("Schalter aus beendet alles", neu.pruefe(c, "k3", 81 * tag));
        neu.schalterSetzen(true, 82 * tag);
        assertFalse("wieder an belebt nichts", neu.pruefe(c, "k3", 82 * tag));
        assertEquals(0, neu.liste(82 * tag).size());
    }

    @Test
    public void hoechstensDreiUndGleicheKopplungErsetzt() {
        FernVollzugriff fv = new FernVollzugriff(new Mem());
        fv.schalterSetzen(true, 1L);
        String a1 = fv.anlegen("k1", FernVollzugriff.WEG_TELEGRAM, 1L);
        String a2 = fv.anlegen("k1", FernVollzugriff.WEG_TELEGRAM, 2L);
        assertFalse("alte Sitzung derselben Kopplung ersetzt", fv.pruefe(a1, "k1", 3L));
        assertTrue(fv.pruefe(a2, "k1", 3L));
        assertNotNull(fv.anlegen("k2", FernVollzugriff.WEG_HANDY, 3L));
        assertNotNull(fv.anlegen("k3", FernVollzugriff.WEG_HANDY, 3L));
        assertNull("vierte", fv.anlegen("k4", FernVollzugriff.WEG_HANDY, 3L));
        assertNull("unbekannter Weg", fv.anlegen("k5", "cockpit", 3L));
    }

    @Test
    public void anfrageTagesgrenzeUndSperreNachFalscherZahl() {
        FernVollzugriff fv = new FernVollzugriff(new Mem());
        fv.schalterSetzen(true, 1L);
        for (int i = 0; i < FernVollzugriff.MAX_ANFRAGEN_TAG; i++) assertNull(fv.anfrageErlaubt(10L + i));
        assertEquals("ratenlimit", fv.anfrageErlaubt(20L));
        long tag = 24L * 3600 * 1000;
        assertNull(fv.anfrageErlaubt(tag + 20L));
        fv.falscheZahl(tag + 30L);
        assertEquals("gesperrt", fv.anfrageErlaubt(tag + 31L));
        assertEquals("gesperrt", fv.anfrageErlaubt(tag + 30L + FernVollzugriff.SPERRE_MS - 1));
        assertNull(fv.anfrageErlaubt(tag + 30L + FernVollzugriff.SPERRE_MS));
    }

    @Test
    public void jwtNurMitSitzungUndPassenderKopplung() throws Exception {
        Kopplungen k = new Kopplungen(new KopplungenTest.Mem());
        String web = k.anlegen("Telegram", Kopplungen.ART_WEB, 1L);
        String cockpit = k.anlegen("Cockpit", "cockpit", 1L);
        String fremd = k.anlegen("Fremdes Handy", Kopplungen.ART_HANDY, 1L, false);
        FernVollzugriff fv = new FernVollzugriff(new Mem());
        fv.schalterSetzen(true, 1L);
        String s = fv.anlegen(web, FernVollzugriff.WEG_TELEGRAM, 2L);

        AuthManager.JwtValidation v = pruefe(k, fv, web, s, 3L);
        assertTrue(v.valid);
        assertEquals(web, v.kid);
        assertEquals(s, v.sid);

        assertFalse("ohne sid", pruefe(k, fv, web, null, 3L).valid);
        assertFalse("ohne kid", pruefe(k, fv, null, s, 3L).valid);
        assertFalse("sid einer anderen Kopplung", pruefe(k, fv, cockpit, s, 3L).valid);
        // Cockpit und fremde Handys nie, selbst wenn es eine Sitzung gäbe
        String sc = fv.anlegen(cockpit, FernVollzugriff.WEG_TELEGRAM, 3L);
        assertFalse("Cockpit nie", pruefe(k, fv, cockpit, sc, 4L).valid);
        String sf = fv.anlegen(fremd, FernVollzugriff.WEG_HANDY, 3L);
        assertFalse("Nicht-Besitzer-Handy nie", pruefe(k, fv, fremd, sf, 4L).valid);
        assertFalse(AuthManager.vollzugriffArtOk(k, cockpit));
        assertFalse(AuthManager.vollzugriffArtOk(k, fremd));

        fv.widerrufen(s, 5L);
        assertFalse("Widerruf", pruefe(k, fv, web, s, 5L).valid);
        String s2 = fv.anlegen(web, FernVollzugriff.WEG_TELEGRAM, 6L);
        assertTrue(pruefe(k, fv, web, s2, 6L).valid);
        k.widerrufen(web);
        assertFalse("Kopplung widerrufen beendet den Vollzugriff", pruefe(k, fv, web, s2, 7L).valid);
    }

    @Test
    public void besitzerHandyNurMitBestaetigtemSchluessel() throws Exception {
        Kopplungen k = new Kopplungen(new KopplungenTest.Mem());
        String handy = k.anlegen("Mein Handy", Kopplungen.ART_HANDY, 1L, true);
        assertTrue(k.istBesitzer(handy));
        assertFalse("ohne Schlüssel", AuthManager.vollzugriffArtOk(k, handy));
        // Schlüssel erst nach dem Koppel-Fenster gemeldet: nicht bestätigt
        k.schluesselMelden(handy, "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAE", "android", "Pixel", 1L + 60L * 60 * 1000);
        assertFalse("unbestätigter Schlüssel", AuthManager.vollzugriffArtOk(k, handy));
        String fp = Kopplungen.fingerabdruck(k.schluessel(handy));
        assertTrue(k.schluesselBesitzerBestaetigen(handy, fp));
        assertTrue(AuthManager.vollzugriffArtOk(k, handy));
        FernVollzugriff fv = new FernVollzugriff(new Mem());
        fv.schalterSetzen(true, 1L);
        String s = fv.anlegen(handy, FernVollzugriff.WEG_HANDY, 2L);
        assertTrue(pruefe(k, fv, handy, s, 3L).valid);
        // Besitzer an ein zweites Handy weitergegeben und selbst abgegeben → Vollzugriff weg
        String zweites = k.anlegen("Zweites Handy", Kopplungen.ART_HANDY, 5L, false);
        assertEquals(Kopplungen.BESITZER_OK, k.besitzerWeitergeben(handy, zweites));
        assertEquals(Kopplungen.BESITZER_OK, k.besitzerAbgeben(handy));
        assertFalse(k.istBesitzer(handy));
        assertFalse(pruefe(k, fv, handy, s, 4L).valid);
    }

    @Test
    public void webSitzungUndKopplungBleibenUnveraendert() throws Exception {
        Kopplungen k = new Kopplungen(new KopplungenTest.Mem());
        String web = k.anlegen("Telegram", Kopplungen.ART_WEB, 1L);
        FernVollzugriff fv = new FernVollzugriff(new Mem());
        fv.schalterSetzen(true, 1L);
        String s = fv.anlegen(web, FernVollzugriff.WEG_TELEGRAM, 2L);
        // eine Web-Sitzung mit sid wird dadurch nicht zum Vollzugriff
        AuthManager.JwtValidation v = AuthManager.kopplungPruefen(gueltig(WebSitzung.SCOPE),
                new JSONObject().put("kid", web).put("sid", s), k, fv, 3L);
        assertTrue(v.valid);
        assertEquals(WebSitzung.SCOPE, v.scope);
        assertNull(v.sid);
    }

    // ------------------------------------------------------------------ Telegram-Zahlenabgleich

    private static final class Ausgabe implements TelegramAnmeldung.Ausgeber, TelegramAnmeldung.Melder {
        int normal, voll, falsch;
        String[] zahlen;
        final List<String> log = new ArrayList<>();

        public String[] ausstellen(long now) {
            normal++;
            return new String[]{"kWeb", "jwt-web"};
        }

        public String[] ausstellenVoll(long now) {
            voll++;
            return new String[]{"kVoll", "jwt-voll"};
        }

        public void neu(String ref, String pruefzahl, String absender) {}

        public void neuVoll(String ref, String[] z, String absender) {
            zahlen = z;
        }

        public void falscheZahl(String ref) {
            falsch++;
        }

        public void protokoll(String zeile) {
            log.add(zeile);
        }
    }

    private static String ref(TelegramAnmeldung t, Ausgabe a) {
        // ref steht im Protokoll „telegram-anmeldung <ref> anfrage…“
        String z = a.log.get(a.log.size() - 1);
        return z.split(" ")[1];
    }

    @Test
    public void vollzugriffNurMitRichtigerZahl() {
        Ausgabe a = new Ausgabe();
        TelegramAnmeldung t = new TelegramAnmeldung(a, a);
        TelegramAnmeldung.Neu n = t.anfrage("1.2.3.4", 1L, true);
        assertTrue(n.voll);
        assertTrue(n.pruefzahl.matches("[1-9][0-9]"));
        assertEquals(3, a.zahlen.length);
        int treffer = 0;
        for (String z : a.zahlen) if (z.equals(n.pruefzahl)) treffer++;
        assertEquals("genau eine richtige Zahl", 1, treffer);
        String r = ref(t, a);

        assertEquals("bloßes Erlauben reicht nicht", TelegramAnmeldung.Entscheid.ZAHL_NOETIG, t.entscheiden(r, true, 2L));
        assertEquals(TelegramAnmeldung.Status.WARTET, t.abholen(n.abholId, 2L).status);
        assertEquals(TelegramAnmeldung.Entscheid.OK, t.entscheidenZahl(r, n.pruefzahl, 3L));
        TelegramAnmeldung.Abholung ab = t.abholen(n.abholId, 4L);
        assertTrue(ab.voll);
        assertEquals("jwt-voll", ab.jwt);
        assertEquals(1, a.voll);
        assertEquals(0, a.normal);
        assertNull("nur einmal", t.abholen(n.abholId, 5L).jwt);
    }

    @Test
    public void falscheZahlLehntAbUndMeldet() {
        Ausgabe a = new Ausgabe();
        TelegramAnmeldung t = new TelegramAnmeldung(a, a);
        TelegramAnmeldung.Neu n = t.anfrage("1.2.3.4", 1L, true);
        String r = ref(t, a);
        String falsch = null;
        for (String z : a.zahlen) if (!z.equals(n.pruefzahl)) falsch = z;
        assertEquals(TelegramAnmeldung.Entscheid.FALSCHE_ZAHL, t.entscheidenZahl(r, falsch, 2L));
        assertEquals(1, a.falsch);
        assertEquals(TelegramAnmeldung.Status.ABGELEHNT, t.abholen(n.abholId, 3L).status);
        assertEquals("kein zweiter Versuch", TelegramAnmeldung.Entscheid.SCHON_ENTSCHIEDEN,
                t.entscheidenZahl(r, n.pruefzahl, 4L));
        assertEquals(0, a.voll);
    }

    @Test
    public void normaleAnmeldungBleibtWieBisher() {
        Ausgabe a = new Ausgabe();
        TelegramAnmeldung t = new TelegramAnmeldung(a, a);
        TelegramAnmeldung.Neu n = t.anfrage("1.2.3.4", 1L);
        assertFalse(n.voll);
        String r = ref(t, a);
        assertEquals("Zahl gilt nur für Vollzugriff", TelegramAnmeldung.Entscheid.UNBEKANNT, t.entscheidenZahl(r, "42", 2L));
        assertEquals(TelegramAnmeldung.Entscheid.OK, t.entscheiden(r, true, 2L));
        TelegramAnmeldung.Abholung ab = t.abholen(n.abholId, 3L);
        assertFalse(ab.voll);
        assertEquals("jwt-web", ab.jwt);
        assertEquals(0, a.voll);
    }
}
