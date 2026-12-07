package at.greenchili.surfmate.auth;

import static org.junit.Assert.assertArrayEquals;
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
    public void anfrageTagesgrenzeOhneSperre() {
        FernVollzugriff fv = new FernVollzugriff(new Mem());
        assertEquals("vollzugriff_aus", fv.anfrageErlaubt(5L));
        fv.schalterSetzen(true, 1L);
        for (int i = 0; i < FernVollzugriff.MAX_ANFRAGEN_TAG; i++) assertNull(fv.anfrageErlaubt(10L + i));
        assertEquals("ratenlimit", fv.anfrageErlaubt(20L));
        long tag = 24L * 3600 * 1000;
        assertNull("am nächsten Tag wieder", fv.anfrageErlaubt(tag + 20L));
    }

    /** 0.1.43.36 Einmal-Frage am Autobildschirm: Ja schaltet ein und fragt nie wieder, Später nach 7 Tagen. */
    @Test
    public void einmalFrage() {
        Mem m = new Mem();
        FernVollzugriff fv = new FernVollzugriff(m);
        assertTrue("ab Werk: fragen", fv.frageZeigen(1L));
        assertFalse(fv.schalter());
        assertTrue(fv.frageAntwort(false, 10L));
        assertFalse("später: Schalter bleibt aus", fv.schalter());
        assertFalse(fv.frageZeigen(11L));
        assertFalse(fv.frageZeigen(10L + FernVollzugriff.FRAGE_SPAETER_MS - 1));
        assertTrue("nach 7 Tagen wieder", fv.frageZeigen(10L + FernVollzugriff.FRAGE_SPAETER_MS));
        // übersteht den Neustart
        assertFalse(new FernVollzugriff(m).frageZeigen(12L));
        assertTrue(fv.frageAntwort(true, 20L + FernVollzugriff.FRAGE_SPAETER_MS));
        assertTrue("ja: eingeschaltet", fv.schalter());
        assertFalse(fv.frageZeigen(Long.MAX_VALUE / 2));
        fv.schalterSetzen(false, 30L + FernVollzugriff.FRAGE_SPAETER_MS);
        assertFalse("nach Ja und späterem Aus nicht wieder fragen", fv.frageZeigen(Long.MAX_VALUE / 2));
        assertFalse(new FernVollzugriff(m).frageZeigen(Long.MAX_VALUE / 2));
    }

    @Test
    public void schalterImSystemZaehltAlsAntwort() {
        FernVollzugriff fv = new FernVollzugriff(new Mem());
        fv.schalterSetzen(true, 1L);
        fv.schalterSetzen(false, 2L);
        assertFalse(fv.frageZeigen(3L));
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

    // ------------------------------------------------------------------ Telegram Ja/Nein mit Herkunft (0.1.43.36)

    private static final class Ausgabe implements TelegramAnmeldung.Ausgeber, TelegramAnmeldung.Melder {
        int normal, voll, abgelehnt;
        String[] herkunft;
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

        public void neuVoll(String ref, String[] h, String absender) {
            herkunft = h;
        }

        public void abgelehntVoll(String ref) {
            abgelehnt++;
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
    public void vollzugriffMitJaUndHerkunft() {
        Ausgabe a = new Ausgabe();
        TelegramAnmeldung t = new TelegramAnmeldung(a, a);
        TelegramAnmeldung.Neu n = t.anfrage("x", 1L, true, new String[]{"pc", "Windows", "Chrome"});
        assertTrue(n.voll);
        assertEquals("Herkunft geht an Telegram", "Windows", a.herkunft[1]);
        String r = ref(t, a);
        assertTrue(t.istVoll(r));
        assertEquals(TelegramAnmeldung.Status.WARTET, t.abholen(n.abholId, 2L).status);
        assertEquals(TelegramAnmeldung.Entscheid.OK, t.entscheiden(r, true, 3L));
        TelegramAnmeldung.Abholung ab = t.abholen(n.abholId, 4L);
        assertTrue(ab.voll);
        assertEquals("jwt-voll", ab.jwt);
        assertEquals(1, a.voll);
        assertEquals(0, a.normal);
        assertNull("nur einmal", t.abholen(n.abholId, 5L).jwt);
    }

    @Test
    public void neinLehntAbOhneSperre() {
        Ausgabe a = new Ausgabe();
        TelegramAnmeldung t = new TelegramAnmeldung(a, a);
        TelegramAnmeldung.Neu n = t.anfrage("x", 1L, true, null);
        assertEquals("ohne User-Agent: unbekannt", GeraeteArt.UNBEKANNT, a.herkunft[0]);
        String r = ref(t, a);
        assertEquals(TelegramAnmeldung.Entscheid.OK, t.entscheiden(r, false, 2L));
        assertEquals(1, a.abgelehnt);
        assertEquals(TelegramAnmeldung.Status.ABGELEHNT, t.abholen(n.abholId, 3L).status);
        assertEquals("kein zweiter Versuch", TelegramAnmeldung.Entscheid.SCHON_ENTSCHIEDEN, t.entscheiden(r, true, 4L));
        assertEquals(0, a.voll);
        // sofort neue Anfrage möglich (keine 15-Minuten-Sperre mehr)
        assertNull(t.anfrage("y", 5L, true, null).grund);
    }

    @Test
    public void anfrageVerfaelltNachZweiMinuten() {
        Ausgabe a = new Ausgabe();
        TelegramAnmeldung t = new TelegramAnmeldung(a, a);
        TelegramAnmeldung.Neu n = t.anfrage("x", 1L, true, null);
        assertEquals(2 * 60_000L, TelegramAnmeldung.GUELTIG_MS);
        String r = ref(t, a);
        assertEquals(TelegramAnmeldung.Entscheid.ABGELAUFEN, t.entscheiden(r, true, 1L + TelegramAnmeldung.GUELTIG_MS + 1));
        assertNull(t.abholen(n.abholId, 2L + TelegramAnmeldung.GUELTIG_MS).jwt);
    }

    @Test
    public void geraeteArtNurFesteWoerter() {
        assertArrayEquals(new String[]{"pc", "Windows", "Chrome"}, GeraeteArt.aus(
                "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Safari/537.36"));
        assertArrayEquals(new String[]{"handy", "Android", "Chrome"}, GeraeteArt.aus(
                "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Mobile Safari/537.36"));
        assertArrayEquals(new String[]{"handy", "iPhone", "Safari"}, GeraeteArt.aus(
                "Mozilla/5.0 (iPhone; CPU iPhone OS 18_0 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.0 Mobile/15E148 Safari/604.1"));
        assertArrayEquals(new String[]{"pc", "Mac", "Firefox"}, GeraeteArt.aus(
                "Mozilla/5.0 (Macintosh; Intel Mac OS X 14.5; rv:132.0) Gecko/20100101 Firefox/132.0"));
        assertArrayEquals(new String[]{"pc", "Windows", "Edge"}, GeraeteArt.aus(
                "Mozilla/5.0 (Windows NT 10.0) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Safari/537.36 Edg/131.0"));
        assertArrayEquals(new String[]{"unbekannt", "", ""}, GeraeteArt.aus("*boese* [x](y) 10.0.0.1"));
        assertArrayEquals(new String[]{"unbekannt", "", ""}, GeraeteArt.aus(null));
    }

    @Test
    public void normaleAnmeldungBleibtWieBisher() {
        Ausgabe a = new Ausgabe();
        TelegramAnmeldung t = new TelegramAnmeldung(a, a);
        TelegramAnmeldung.Neu n = t.anfrage("1.2.3.4", 1L);
        assertFalse(n.voll);
        String r = ref(t, a);
        assertFalse(t.istVoll(r));
        assertEquals(TelegramAnmeldung.Entscheid.OK, t.entscheiden(r, true, 2L));
        TelegramAnmeldung.Abholung ab = t.abholen(n.abholId, 3L);
        assertFalse(ab.voll);
        assertEquals("jwt-web", ab.jwt);
        assertEquals(0, a.voll);
    }
}
