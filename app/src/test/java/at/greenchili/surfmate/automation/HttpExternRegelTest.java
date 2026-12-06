package at.greenchili.surfmate.automation;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.json.JSONArray;
import org.junit.Test;

import java.net.InetAddress;
import java.util.Arrays;
import java.util.List;

/** P3: Regel-Aktion „HTTP an fremde Adresse“ – ab Werk aus, nur https, nur Zielliste, nie ins eigene Netz. */
public class HttpExternRegelTest {

    private static final List<String> ZIELE = Arrays.asList("hooks.beispiel.org");

    @Test
    public void abWerkAusUndNurHttps() {
        assertEquals(HttpExternRegel.AUS, HttpExternRegel.pruefe("https://hooks.beispiel.org/x", false, ZIELE).grund);
        assertEquals(HttpExternRegel.NUR_HTTPS, HttpExternRegel.pruefe("http://hooks.beispiel.org/x", true, ZIELE).grund);
        assertEquals(HttpExternRegel.NUR_HTTPS, HttpExternRegel.pruefe("ftp://hooks.beispiel.org/x", true, ZIELE).grund);
        assertEquals(HttpExternRegel.KEINE_URL, HttpExternRegel.pruefe("  ", true, ZIELE).grund);
        assertTrue(HttpExternRegel.pruefe("https://hooks.beispiel.org/a?b=1", true, ZIELE).ok());
        assertTrue(HttpExternRegel.pruefe("HTTPS://Hooks.Beispiel.org./a", true, ZIELE).ok());
    }

    @Test
    public void nurExakteZiele() {
        assertEquals(HttpExternRegel.NICHT_IN_LISTE,
                HttpExternRegel.pruefe("https://boese.beispiel.org/x", true, ZIELE).grund);
        assertEquals(HttpExternRegel.NICHT_IN_LISTE,
                HttpExternRegel.pruefe("https://hooks.beispiel.org.boese.net/x", true, ZIELE).grund);
        assertEquals(HttpExternRegel.NICHT_IN_LISTE,
                HttpExternRegel.pruefe("https://x.hooks.beispiel.org/x", true, ZIELE).grund);
    }

    @Test
    public void keineBenutzerdatenKeineIp() {
        assertEquals(HttpExternRegel.BENUTZERDATEN,
                HttpExternRegel.pruefe("https://a:b@hooks.beispiel.org/", true, ZIELE).grund);
        assertEquals(HttpExternRegel.IP_ZIEL, HttpExternRegel.pruefe("https://1.2.3.4/", true, ZIELE).grund);
        assertEquals(HttpExternRegel.IP_ZIEL, HttpExternRegel.pruefe("https://[::1]/", true, ZIELE).grund);
    }

    @Test
    public void ziellisteNimmtNurNamen() {
        List<String> z = HttpExternRegel.zielliste(new JSONArray(Arrays.asList(
                "Hooks.Beispiel.org", "hooks.beispiel.org", "localhost", "192.168.1.5", "auto.local", "x.ts.net",
                "nas.lan", "", "ok.example.com")));
        assertEquals(Arrays.asList("hooks.beispiel.org", "ok.example.com"), z);
        assertNull(HttpExternRegel.host("ein name.org"));
    }

    @Test
    public void eigenesNetzVerboten() throws Exception {
        for (String a : new String[] {"127.0.0.1", "10.1.2.3", "192.168.43.1", "172.16.0.9", "169.254.1.1",
                "100.72.0.1", "0.0.0.0", "::1", "fd12::1", "fe80::1", "::ffff:192.168.1.1", "224.0.0.1"}) {
            assertFalse(a, HttpExternRegel.adresseErlaubt(InetAddress.getByName(a)));
        }
        assertTrue(HttpExternRegel.adresseErlaubt(InetAddress.getByName("93.184.216.34")));
        assertTrue(HttpExternRegel.adresseErlaubt(InetAddress.getByName("2606:2800:220:1::1")));
        assertFalse(HttpExternRegel.alleErlaubt(new InetAddress[] {
                InetAddress.getByName("93.184.216.34"), InetAddress.getByName("10.0.0.1")}));
        assertFalse(HttpExternRegel.alleErlaubt(new InetAddress[0]));
    }

    @Test
    public void logZeileOhnePfadUndKoerper() {
        String z = HttpExternRegel.logZeile("POST", "hooks.beispiel.org", "200");
        assertEquals("httpExtern POST hooks.beispiel.org -> 200", z);
        assertFalse(z.contains("/"));
    }

    @Test
    public void taktBegrenzt() {
        HttpExternRegel.Takt t = new HttpExternRegel.Takt();
        long jetzt = 1_000_000L;
        for (int i = 0; i < HttpExternRegel.MAX_JE_MINUTE; i++) assertTrue(t.darf(jetzt + i));
        assertFalse(t.darf(jetzt + 100));
        assertTrue(t.darf(jetzt + 60_001L));
    }

    @Test
    public void methodeUndTyp() {
        assertEquals("POST", HttpExternRegel.methode(null));
        assertEquals("GET", HttpExternRegel.methode("get"));
        assertNull(HttpExternRegel.methode("DELETE"));
        assertTrue(HttpExternRegel.inhaltstyp(" {\"a\":1}").startsWith("application/json"));
        assertTrue(HttpExternRegel.inhaltstyp("hallo").startsWith("text/plain"));
    }

    @Test
    public void aktionIstFuerKiGesperrtUndAbWerkAus() throws Exception {
        // Neue Aktionen sind für die KI automatisch gesperrt (KiSperre ist eine Erlaubnisliste).
        assertFalse(at.greenchili.surfmate.genai.KiSperre.erlaubterTyp("httpExtern"));
        assertFalse(at.greenchili.surfmate.genai.KiSperre.erlaubterTyp("mqttPublish"));
        assertFalse(HttpExternEinstellungen.aktiv(new org.json.JSONObject()));
    }
}
