package at.greenchili.surfmate.rueckmeldung;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.BeforeClass;
import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Random;
import java.util.TimeZone;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Support-Paket (0.1.43.28): Bereinigung mit erfundenen Geheimnissen (positiv und negativ), Zeitfenster, Teile,
 * Größengrenze. Alle Werte hier sind erfunden; Orte nur Graz.
 */
public class SupportPaketTest {

    private static final TimeZone TZ = TimeZone.getTimeZone("Europe/Vienna");

    @BeforeClass
    public static void vorhandeneBereinigung() {
        // genau wie im Daemon (SupportPaketApiHandler): LogUploader und GenAiContext vorgeschaltet
        SupportPaket.setzeVorhandeneBereinigung(z -> at.greenchili.surfmate.genai.GenAiContext.schwaerzeZeile(
                at.greenchili.surfmate.logging.LogUploader.schwaerzen(z)));
    }

    // ------------------------------------------------------------------ Bereinigung: positiv

    /** Erfundene Geheimnisse; jedes darf nach der Bereinigung nicht mehr vorkommen. */
    private static final String[][] GEHEIM = {
            {"Telegram-Token", "sende an bot1234567890:AAHfakeFAKEfake0123456789abcdefXYZ/sendMessage", "AAHfakeFAKEfake0123456789abcdefXYZ"},
            {"Bearer", "Authorization: Bearer fakeTOKENabc123def456", "fakeTOKENabc123def456"},
            // erfundenes JWT, zur Laufzeit zusammengesetzt (Gitleaks soll im Quelltext kein JWT finden)
            {"JWT", "kopplung jwt " + String.join(".", "eyJhbGciOiJIUzI1NiJ9", "eyJzdWIiOiJmYWtlIn0", "c2lnbmF0dXJlZmFrZQ") + " ok",
                    "eyJhbGciOiJIUzI1NiJ9"},
            {"Tailscale-Schlüssel", "authkey tskey-auth-kFAKE1234CNTRL-abcdefFAKE gesetzt", "kFAKE1234CNTRL"},
            {"Passwort", "hotspot password=GeheimFake99 gesetzt", "GeheimFake99"},
            {"PIN", "pin: 4711fake eingegeben", "4711fake"},
            {"Chat-ID", "Besitzer chat_id=987654321 gespeichert", "987654321"},
            {"E-Mail", "Konto max.muster@example.org angemeldet", "max.muster@example.org"},
            {"IPv4 Tailnet", "verbunden mit 100.64.12.34:8180", "100.64.12.34"},
            {"IPv4 LAN", "Wallbox 192.168.1.77 antwortet", "192.168.1.77"},
            {"IPv4 neben Version", "Panoptes 0.1.43.28 an 10.0.0.12", "10.0.0.12"},
            {"IPv6", "peer fd7a:115c:a1e0::1234 erreichbar", "fd7a:115c:a1e0::1234"},
            {"IPv6 lang", "addr 2001:db8:85a3:0:0:8a2e:370:7334 up", "2001:db8:85a3:0:0:8a2e:370:7334"},
            {"MAC", "BLE 3c:71:bf:12:ab:cd gesehen", "3c:71:bf:12:ab:cd"},
            {"Telefon international", "SMS an +43 664 1234567 gesendet", "1234567"},
            {"Telefon 0043", "Anruf 0043 316 987654", "987654"},
            {"Telefon national", "Rückruf 0664/7654321 bitte", "7654321"},
            {"Tailnet-Name", "MagicDNS auto-fake.tail1a2b3.ts.net gefunden", "tail1a2b3"},
            {"Tailnet-Hostname", "hostname=fake-spark-01 online", "fake-spark-01"},
            {"FIN", "Fahrzeug LC0CE4CB5R0012345 geladen", "LC0CE4CB5R0012345"},
            {"Koordinaten-Paar", "Position 47.070714, 15.439504 gespeichert", "47.070714"},
            {"Koordinaten JSON", "{\"latitude\":47.0707,\"longitude\":15.4395}", "47.0707"},
            {"Koordinate lat=", "lat=47.07071 lon=15.43950", "15.43950"},
            {"URL mit Token", "GET https://fake.example/api?token=abc123fake", "abc123fake"},
            {"Privater Schlüssel", "-----BEGIN RSA PRIVATE KEY----- MIIfake", "BEGIN RSA PRIVATE KEY"},
            {"Opaker Wert", "geraet 9f8e7d6c5b4a39281706f5e4d3c2b1a0ffeeddcc99887766 registriert", "9f8e7d6c5b4a39281706f5e4d3c2b1a0ffeeddcc99887766"},
    };

    @Test
    public void geheimnisseVerschwinden() {
        for (String[] g : GEHEIM) {
            String aus = SupportPaket.bereinigen(g[1]);
            assertFalse(g[0] + ": " + aus, aus.contains(g[2]));
            assertTrue(g[0] + " hat einen Stempel: " + aus, SupportPaket.STEMPEL.matcher(aus).find());
        }
    }

    @Test
    public void beschreibungWirdAuchBereinigt() {
        String b = SupportPaket.beschreibung("Kamera schwarz.\nRuf mich an: +43 664 1234567 oder max.muster@example.org");
        assertFalse(b, b.contains("1234567"));
        assertFalse(b, b.contains("example.org"));
        assertTrue(b, b.startsWith("Kamera schwarz."));
        assertNull(SupportPaket.beschreibung("   "));
        StringBuilder lang = new StringBuilder();
        for (int i = 0; i < 500; i++) lang.append("ab ");
        String b2 = SupportPaket.beschreibung(lang.toString());
        assertTrue(b2.length() + "", b2.length() <= SupportPaket.TEXT_MAX && b2.length() >= SupportPaket.TEXT_MAX - 2);
    }

    // ------------------------------------------------------------------ Bereinigung: negativ

    /** Harmlose Zeilen bleiben genau so stehen (Zeitstempel, PIDs, Messwerte, Begriffe). */
    @Test
    public void harmlosesBleibt() {
        String[] ok = {
                "2026-12-03 14:22:01.123 [INFO] CameraDaemon: Waechter scharf, fps=15",
                "2026-12-03 14:22:05 START_STUFE web ok dauer=1840ms",
                "2026-12-03 14:22:01.123  1234  1250 I Panoptes: Seite geladen",
                "12-03 14:22:01.123  1234  1250 W ActivityManager: Slow operation",
                "Akku 12,4 V, SoC 81 %, Reichweite 312 km",
                "Gang P, Tempo 0 km/h, Zuendung aus",
                "HTTP 200 /api/support/paket in 12 ms",
                "Panoptes 0.1.43.28 gestartet, Launcher 0.1.8.2",
        };
        for (String z : ok) assertEquals(z, z, SupportPaket.bereinigen(z));
    }

    @Test
    public void langeZeilenWerdenGekuerzt() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 300; i++) sb.append("wort ");
        String aus = SupportPaket.bereinigen(sb.toString());
        assertTrue(aus.length() <= SupportPaket.ZEILE_MAX + 2);
        assertEquals("", SupportPaket.bereinigen(null));
    }

    // ------------------------------------------------------------------ Zeitfenster

    private static long ms(String s) throws Exception {
        java.text.SimpleDateFormat f = new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.ROOT);
        f.setTimeZone(TZ);
        return f.parse(s).getTime();
    }

    @Test
    public void nurZeilenImFenster() throws Exception {
        String roh = "2026-12-03 13:59:00.000 [INFO] zu frueh\n"
                + "2026-12-03 14:05:00.000 [WARN] knapp drin\n"
                + "2026-12-03 14:14:00.000 [ERROR] Absturz java.lang.IllegalStateException\n"
                + "    at at.greenchili.surfmate.Foo.bar(Foo.java:12)\n"
                + "2026-12-03 14:19:59.000 [INFO] noch drin\n"
                + "2026-12-03 14:21:00.000 [INFO] zu spaet\n"
                + "    at x.Y.z(Y.java:1)\n";
        List<String> z = SupportPaket.fenster(roh, ms("2026-12-03 14:15:00"), SupportPaket.VOR_MS, SupportPaket.NACH_MS, 100, TZ);
        assertEquals(z.toString(), 4, z.size());
        assertTrue(z.get(0).contains("knapp drin"));
        assertTrue("Stacktrace folgt der Zeile davor", z.get(2).contains("Foo.bar"));
        assertTrue(z.get(3).contains("noch drin"));
    }

    /** Im Emulator gefunden: DaemonLogger schreibt „Tag: [Zeit] …“; ohne Erkennung rutschten spätere Zeilen mit. */
    @Test
    public void daemonLoggerFormat() throws Exception {
        String roh = "CameraDaemon: [2026-12-03 14:10:00.000] drin\n"
                + "CameraDaemon: [2026-12-03 14:30:00.000] HTTP: GET /zu-spaet\n"
                + "SentryDaemon: [2026-12-03 14:31:00.000] auch zu spaet\n";
        List<String> z = SupportPaket.fenster(roh, ms("2026-12-03 14:15:00"), SupportPaket.VOR_MS, SupportPaket.NACH_MS, 100, TZ);
        assertEquals(z.toString(), 1, z.size());
        assertTrue(z.get(0).endsWith("drin"));
        assertTrue(SupportPaket.zeitstempel("CameraDaemon: [2026-12-03 14:10:00.000] x", TZ, 2026) > 0);
        assertEquals("Datum mitten im Text ist kein Zeitstempel", -1,
                SupportPaket.zeitstempel("    at x.Y(Y.java:1) seit 2026-12-03 14:10:00", TZ, 2026));
    }

    @Test
    public void logcatFormateUndHoechstzahl() throws Exception {
        String roh = "12-03 14:14:00.000  1234  1250 E AndroidRuntime: FATAL EXCEPTION: main\n"
                + "2026-12-03 14:14:01.000  1234  1250 I Panoptes: ok\n"
                + "2026-12-02 14:14:01.000  1234  1250 I Panoptes: gestern\n";
        List<String> z = SupportPaket.fenster(roh, ms("2026-12-03 14:15:00"), SupportPaket.VOR_MS, SupportPaket.NACH_MS, 100, TZ);
        assertEquals(z.toString(), 2, z.size());
        StringBuilder viel = new StringBuilder();
        for (int i = 0; i < 50; i++) viel.append("2026-12-03 14:14:").append(i < 10 ? "0" : "").append(i).append(" zeile ").append(i).append('\n');
        List<String> k = SupportPaket.fenster(viel.toString(), ms("2026-12-03 14:15:00"), SupportPaket.VOR_MS, SupportPaket.NACH_MS, 5, TZ);
        assertEquals(5, k.size());
        assertTrue("die neuesten bleiben", k.get(4).endsWith("zeile 49"));
    }

    @Test
    public void zeitpunktPlausibel() {
        long jetzt = 1_800_000_000_000L;
        assertTrue(SupportPaket.zeitOk(jetzt - 60_000L, jetzt));
        assertFalse("Zukunft", SupportPaket.zeitOk(jetzt + 3_600_000L, jetzt));
        assertFalse("älter als 7 Tage", SupportPaket.zeitOk(jetzt - 8L * 24 * 3600_000L, jetzt));
        assertFalse(SupportPaket.zeitOk(0, jetzt));
    }

    @Test
    public void logcatNachPidGeteilt() {
        String roh = "2026-12-03 14:14:00.000  4242  4250 I SurfMateApp: App-Zeile\n"
                + "2026-12-03 14:14:00.000  1000  1010 E AndroidRuntime: FATAL EXCEPTION: main\n"
                + "2026-12-03 14:14:00.000  1000  1010 I Fremd: nichts fuer uns\n";
        String[] t = SupportPaket.logcatTeilen(roh, new HashSet<>(Collections.singletonList(4242)));
        assertTrue(t[0].contains("App-Zeile"));
        assertFalse(t[0].contains("AndroidRuntime"));
        assertTrue(t[1].contains("AndroidRuntime"));
        assertFalse("fremde Apps bleiben draußen", t[1].contains("Fremd"));
    }

    // ------------------------------------------------------------------ Software, Teile, ZIP

    @Test
    public void softwareOhneFin() throws Exception {
        JSONObject s = SupportPaket.software("0.1.43.28", "1.4.0", 3, "LC0CE4CB5R0012345", "Dolphin Surf", "10", "BYD;DROP");
        assertEquals("0.1.43.28", s.getString("panoptes"));
        assertFalse(s.toString(), s.toString().contains("LC0CE4CB5R0012345"));
        assertFalse(s.has("vin"));
        assertEquals("BYDDROP", s.getString("geraet"));
        assertEquals(JSONObject.NULL, SupportPaket.software(null, null, null, null, null, null, null).get("launcher"));
    }

    private static SupportPaket.Entwurf entwurf(int zeilen, Random r) {
        LinkedHashMap<String, List<String>> p = new LinkedHashMap<>();
        List<String> l = new ArrayList<>();
        for (int i = 0; i < zeilen; i++) {
            StringBuilder sb = new StringBuilder("2026-12-03 14:14:00 [WARN] ");
            for (int j = 0; j < 24; j++) sb.append((char) ('a' + r.nextInt(26)));
            l.add(sb.toString());
        }
        if (zeilen > 0) p.put("camera", l);
        return new SupportPaket.Entwurf("id-1", 0L, 1_800_000_000_000L, "Kamera schwarz.",
                SupportPaket.software("0.1.43.28", "1.4.0", 3, "fw", "Dolphin Surf", "10", "Surf"), p);
    }

    private static LinkedHashMap<String, byte[]> entpacke(byte[] zip) throws Exception {
        LinkedHashMap<String, byte[]> m = new LinkedHashMap<>();
        try (ZipInputStream z = new ZipInputStream(new ByteArrayInputStream(zip))) {
            ZipEntry e;
            while ((e = z.getNextEntry()) != null) {
                java.io.ByteArrayOutputStream b = new java.io.ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = z.read(buf)) > 0) b.write(buf, 0, n);
                m.put(e.getName(), b.toByteArray());
            }
        }
        return m;
    }

    @Test
    public void sensibleTeileNichtVorausgewaehlt() throws Exception {
        SupportPaket.Entwurf e = entwurf(3, new Random(1));
        JSONArray t = e.vorschau(TZ).getJSONArray("teile");
        assertEquals(4, t.length());
        for (int i = 0; i < t.length(); i++) {
            JSONObject x = t.getJSONObject(i);
            boolean sensibel = x.getString("teil").equals("protokoll") || x.getString("teil").equals("bildschirm");
            assertEquals(x.toString(), sensibel, x.getBoolean("sensibel"));
            assertEquals(x.toString(), !sensibel, x.getBoolean("vorausgewaehlt"));
        }
        assertFalse("ohne Bild kein Bildinhalt", t.getJSONObject(3).getBoolean("da"));
    }

    @Test
    public void nurGewaehlteTeileImZip() throws Exception {
        SupportPaket.Entwurf e = entwurf(3, new Random(2));
        e.bild = new byte[]{(byte) 0x89, 'P', 'N', 'G', 1, 2, 3, 4, 5};
        List<String> teile = SupportPaket.auswahl(new JSONArray(Arrays.asList("software", "unbekannt", "beschreibung")), e);
        assertEquals(Arrays.asList("software", "beschreibung"), teile);
        SupportPaket.Paket p = SupportPaket.zip(e, teile, 1_800_000_100_000L, TZ);
        LinkedHashMap<String, byte[]> m = entpacke(p.zip);
        assertEquals(new HashSet<>(Arrays.asList("uebersicht.txt", "uebersicht.html", "software.json", "beschreibung.txt")), m.keySet());
        String ue = new String(m.get("uebersicht.txt"), StandardCharsets.UTF_8);
        assertTrue(ue, ue.contains("Nicht enthalten"));
        assertTrue(ue, ue.contains("nicht automatisch hochgeladen"));
        assertTrue(new String(m.get("uebersicht.html"), StandardCharsets.UTF_8).startsWith("<!DOCTYPE html>"));
        List<String> alle = SupportPaket.auswahl(new JSONArray(SupportPaket.TEILE), e);
        assertEquals(SupportPaket.TEILE, alle);
        assertTrue(entpacke(SupportPaket.zip(e, alle, 1L, TZ).zip).containsKey("bildschirm.png"));
        assertNull("nichts gewählt", SupportPaket.zip(e, new ArrayList<>(), 1L, TZ));
    }

    @Test
    public void groessenGrenze() throws Exception {
        Random r = new Random(3);
        SupportPaket.Entwurf e = entwurf(12_000, r);   // weit mehr als PROTOKOLL_MAX
        byte[] bild = new byte[SupportPaket.BILD_MAX - 1000];
        r.nextBytes(bild);                              // nicht komprimierbar
        bild[0] = (byte) 0x89; bild[1] = 'P'; bild[2] = 'N'; bild[3] = 'G';
        e.bild = bild;
        SupportPaket.Paket p = SupportPaket.zip(e, SupportPaket.TEILE, 1L, TZ);
        assertNotNull(p);
        assertTrue("ZIP " + p.zip.length, p.zip.length <= SupportPaket.ZIP_MAX);
        byte[] prot = entpacke(p.zip).get("protokoll.txt");
        assertTrue("Protokoll gekürzt: " + prot.length, prot.length <= SupportPaket.PROTOKOLL_MAX);
        assertTrue(new String(prot, StandardCharsets.UTF_8).startsWith("[... gekürzt]"));
        assertTrue(SupportPaket.istPng(bild));
        assertFalse(SupportPaket.istPng("kein bild".getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    public void dateiname() {
        String n = SupportPaket.name(1_800_000_000_000L, TZ);
        assertTrue(n, SupportPaket.NAME.matcher(n).matches());
        assertFalse(SupportPaket.NAME.matcher("../" + n).matches());
        assertFalse(SupportPaket.NAME.matcher("panoptes-support-1.zip").matches());
    }
}
