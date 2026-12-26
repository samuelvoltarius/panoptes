package at.greenchili.surfmate.recording;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import at.greenchili.surfmate.einstellungen.Feld;
import at.greenchili.surfmate.einstellungen.Katalog;
import at.greenchili.surfmate.testutil.Quelltext;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;

/**
 * 0.1.43.28 (03.12.2026): Clips wegen starkem Bremsen oder Aufprall gehen sofort an Telegram – „wenn ich
 * nicht mehr an die Einheit komme oder sie kaputt ist, nützt der Clip sonst nichts“.
 *
 * <p>Befund vorher: {@code ereignis_*} war an drei Stellen hart gesperrt (Auto-Upload {@code shouldAutoUpload},
 * Dienst {@code sendVideo}, {@code sendDocument}); es ging höchstens ein Text ohne Ort (Schalter Standard aus).
 */
public class UnfallTelegramTest {

    private static final String SRC = "src/main/java/at/greenchili/surfmate/";
    /** Graz Hauptplatz (öffentlicher Ort, nie Salzburg in Tests). */
    private static final double GRAZ_LAT = 47.07071, GRAZ_LNG = 15.43950;
    private static final long MB = 1_000_000L;
    private static final long S = 1_000_000L;

    private static String quelle(String rel) throws Exception {
        return Quelltext.lies(Paths.get(SRC + rel)).replace("\r\n", "\n");
    }

    private static String asset(String rel) throws Exception {
        return Quelltext.lies(Paths.get("src/main/assets/" + rel));
    }

    private static long zeit(int h, int m, int s) {
        Calendar c = Calendar.getInstance();
        c.set(2026, Calendar.DECEMBER, 3, h, m, s);
        return c.getTimeInMillis();
    }

    // ---------------------------------------------------------------- Schalter

    @Test
    public void schalterStandardAn() throws Exception {
        assertTrue(UnfallTelegram.STANDARD);
        assertTrue(UnfallTelegram.an(null));
        assertTrue(UnfallTelegram.an(new JSONObject()));
        assertTrue(UnfallTelegram.an(new JSONObject().put("recording", new JSONObject())));
        assertTrue("kein Boolean = Standard",
                UnfallTelegram.an(new JSONObject().put("recording", new JSONObject().put("unfallTelegram", "aus"))));
        assertFalse(UnfallTelegram.an(new JSONObject().put("recording", new JSONObject().put("unfallTelegram", false))));
        assertTrue(UnfallTelegram.an(new JSONObject().put("recording", new JSONObject().put("unfallTelegram", true))));
        // unabhängig vom alten Text-Schalter (Standard aus)
        assertTrue(UnfallTelegram.an(new JSONObject().put("recording",
                new JSONObject().put(EreignisClip.TELEGRAM, false))));
    }

    @Test
    public void einstellungImKatalogStandardAnNurBesitzer() {
        Feld f = Katalog.finde(Katalog.felder(new Katalog.Kontext()), "recording.unfallTelegram");
        assertTrue("Feld fehlt", f != null);
        assertEquals(Feld.Typ.BOOL, f.typ);
        assertEquals(Boolean.TRUE, f.standard);
        assertEquals("waechter", f.gruppe);
        assertEquals("fahrt", f.abschnitt);
        assertTrue("Kopplung ohne Besitzer darf nicht abschalten", f.nurLesendExtern);
        assertFalse("nicht unter „erweitert“ versteckt", f.erweitert);
        Feld clip = Katalog.finde(Katalog.felder(new Katalog.Kontext()), "recording.ereignisClip");
        Feld text = Katalog.finde(Katalog.felder(new Katalog.Kontext()), "recording.ereignisTelegram");
        assertTrue("zwischen Ereignis-Clip und altem Text-Schalter",
                clip.reihenfolge < f.reihenfolge && f.reihenfolge < text.reihenfolge);
    }

    @Test
    public void texteInFuenfSprachen() throws Exception {
        for (String l : new String[] {"de", "en", "fr", "it", "nl", "es", "pt", "tr", "pl", "hu"}) {
            JSONObject k = new JSONObject(asset("server-i18n/" + l + ".json"));
            JSONObject s = k.getJSONObject("settings").getJSONObject("recording").getJSONObject("unfallTelegram");
            assertFalse(l, s.getString("title").isEmpty());
            assertFalse(l, s.getString("help").isEmpty());
            JSONObject u = k.getJSONObject("telegram").getJSONObject("unfall");
            String v = u.getString("vorab");
            for (String p : new String[] {"{0}", "{1}", "{2}", "{3}"}) assertTrue(l + " " + p, v.contains(p));
            assertTrue(l, u.getString("teil_kern").contains("{3}"));
            for (String a : new String[] {"bremsen", "stoss", "schleudern", "ueberschlag"}) {
                assertFalse(l + a, u.getJSONObject("art").getString(a).isEmpty());
            }
        }
        // Sprache des Hauses: Deutsch, ohne verbotene Wörter
        String de = asset("server-i18n/de.json");
        assertFalse(de.contains("Erprobung"));
        assertFalse(de.contains("Testversion"));
    }

    // ---------------------------------------------------------------- Texte

    @Test
    public void vorabMitOrtZeitTempoUndVideoFolgt() {
        long t = zeit(14, 32, 5);
        String s = UnfallTelegram.vorabText("STOSS", t, GRAZ_LAT, GRAZ_LNG, 48.4);
        assertTrue(s, s.contains("03.12.2026 14:32:05"));
        assertTrue(s, s.contains("https://maps.google.com/?q=47.07071,15.43950"));
        assertTrue(s, s.contains("48 km/h"));
        assertTrue(s, s.toLowerCase().contains("video"));
        assertFalse(s, s.contains("{"));
        // Telegram-Markdown: keine Zeichen, die das Parsen brechen
        assertFalse(s, s.contains("_") || s.contains("*") || s.contains("`") || s.contains("["));
    }

    @Test
    public void vorabOhneGpsSagtUnbekannt() {
        String s = UnfallTelegram.vorabText("BREMSEN", zeit(7, 5, 0), Double.NaN, Double.NaN, Double.NaN);
        assertFalse(s, s.contains("maps.google"));
        assertTrue(s, s.contains("unknown") || s.contains("unbekannt"));
        assertTrue(s, s.contains("– km/h"));
    }

    @Test
    public void artJeGrund() {
        assertEquals("bremsen", UnfallTelegram.artSchluessel("BREMSEN"));
        assertEquals("stoss", UnfallTelegram.artSchluessel("STOSS"));
        assertEquals("schleudern", UnfallTelegram.artSchluessel("SCHLEUDERN"));
        assertEquals("ueberschlag", UnfallTelegram.artSchluessel("UEBERSCHLAG"));
        assertEquals("bremsen", UnfallTelegram.artSchluessel(null));
        for (EreignisErkenner.Grund g : EreignisErkenner.Grund.values()) {
            assertFalse(g.name(), UnfallTelegram.artText(g.name()).isEmpty());
        }
    }

    @Test
    public void bildunterschriftNenntTeilUndKern() {
        List<UnfallTelegram.Stueck> p = UnfallTelegram.plane(40 * S, 20 * S, 75 * MB, UnfallTelegram.ZIEL_BYTES);
        String erste = UnfallTelegram.videoText("BREMSEN", zeit(9, 0, 0), p.get(0), p.size());
        assertTrue(erste, erste.contains("1/" + p.size()));
        assertTrue(erste, erste.contains("trigger") || erste.contains("Auslöser"));
        String ganz = UnfallTelegram.videoText("BREMSEN", zeit(9, 0, 0),
                UnfallTelegram.plane(40 * S, 20 * S, 30 * MB, UnfallTelegram.ZIEL_BYTES).get(0), 1);
        assertFalse(ganz, ganz.contains("1/"));
    }

    // ---------------------------------------------------------------- Teile

    @Test
    public void kleinerClipGanzInEinemStueck() {
        List<UnfallTelegram.Stueck> p = UnfallTelegram.plane(40 * S, 20 * S, 30 * MB, UnfallTelegram.ZIEL_BYTES);
        assertEquals(1, p.size());
        assertTrue(p.get(0).ganz);
        assertTrue(p.get(0).kern);
        // Dauer oder Größe unbekannt: ganz (der Dienst meldet dann „zu groß“ statt zu schweigen)
        assertTrue(UnfallTelegram.plane(0, 0, 75 * MB, UnfallTelegram.ZIEL_BYTES).get(0).ganz);
        assertTrue(UnfallTelegram.plane(40 * S, 20 * S, 0, UnfallTelegram.ZIEL_BYTES).get(0).ganz);
    }

    /** Typischer 40-s-Ereignis-Clip ~75 MB (Kommentar EreignisClip.MIN_GRENZE_BYTES) liegt über 50 MB. */
    @Test
    public void grosserClipKernZuerstLueckenlosUnterGrenze() {
        long dauer = 40 * S, groesse = 75 * MB, ausl = 20 * S;
        List<UnfallTelegram.Stueck> p = UnfallTelegram.plane(dauer, ausl, groesse, UnfallTelegram.ZIEL_BYTES);
        assertTrue(p.toString(), p.size() >= 2);
        assertTrue(p.size() <= UnfallTelegram.MAX_TEILE);
        UnfallTelegram.Stueck k = p.get(0);
        assertTrue(k.kern);
        assertFalse(k.ganz);
        assertTrue("Auslöser im Kernstück " + k, k.startUs <= ausl && ausl < k.endeUs);
        pruefeAbdeckungUndGroesse(p, dauer, groesse);
    }

    @Test
    public void ausloeserAmRandWirdEingerueckt() {
        long dauer = 40 * S, groesse = 90 * MB;
        for (long ausl : new long[] {0, 1 * S, 39 * S, 40 * S, 55 * S}) {
            List<UnfallTelegram.Stueck> p = UnfallTelegram.plane(dauer, ausl, groesse, UnfallTelegram.ZIEL_BYTES);
            UnfallTelegram.Stueck k = p.get(0);
            long a = Math.min(ausl, dauer);
            assertTrue(ausl + " " + p, k.startUs <= a && a <= k.endeUs);
            assertTrue(k.startUs >= 0 && k.endeUs <= dauer);
            pruefeAbdeckungUndGroesse(p, dauer, groesse);
        }
    }

    @Test
    public void sehrGrosserLangerClipHoechstensMaxTeile() {
        List<UnfallTelegram.Stueck> p = UnfallTelegram.plane(60 * S, 30 * S, 400 * MB, UnfallTelegram.ZIEL_BYTES);
        assertTrue(p.toString(), p.size() <= UnfallTelegram.MAX_TEILE);
        assertTrue(p.get(0).kern);
        for (UnfallTelegram.Stueck s : p) assertTrue(s.toString(), s.dauerUs() >= UnfallTelegram.MIN_TEIL_US);
    }

    /** Lückenlos, ohne Überschneidung, jedes Teil (inkl. ~2 s Schlüsselbild-Vorlauf) sicher unter 50 MB. */
    private static void pruefeAbdeckungUndGroesse(List<UnfallTelegram.Stueck> p, long dauer, long groesse) {
        List<long[]> l = new ArrayList<>();
        for (UnfallTelegram.Stueck s : p) l.add(new long[] {s.startUs, s.endeUs});
        l.sort((x, y) -> Long.compare(x[0], y[0]));
        assertEquals(p.toString(), 0, l.get(0)[0]);
        for (int i = 1; i < l.size(); i++) assertEquals(p.toString(), l.get(i - 1)[1], l.get(i)[0]);
        if (p.size() < UnfallTelegram.MAX_TEILE) assertEquals(p.toString(), dauer, l.get(l.size() - 1)[1]);
        double bytesProUs = (double) groesse / dauer;
        for (UnfallTelegram.Stueck s : p) {
            double geschaetzt = (s.dauerUs() + 2 * S) * bytesProUs;
            assertTrue(s + " ~" + (long) (geschaetzt / MB) + " MB",
                    geschaetzt < UnfallTelegram.TELEGRAM_GRENZE_BYTES);
            assertTrue(s.toString(), s.dauerUs() > 0);
        }
    }

    @Test
    public void ausloeserVomEndeHer() {
        assertEquals(20 * S, UnfallTelegram.ausloeserImClipUs(40 * S, 20));
        assertEquals(0, UnfallTelegram.ausloeserImClipUs(10 * S, 20));   // Nachlauf abgekürzt
        assertEquals(40 * S, UnfallTelegram.ausloeserImClipUs(40 * S, 0));
        assertEquals(0, UnfallTelegram.ausloeserImClipUs(0, 20));
    }

    // ---------------------------------------------------------------- Befehle, Schutz, Nachholen

    @Test
    public void befehleTragenEreigniszeitUndTeileInReihenfolge() throws Exception {
        long t = zeit(10, 0, 0);
        JSONObject txt = UnfallTelegram.textBefehl("x", t);
        assertEquals(UnfallTelegram.CMD_TEXT, txt.getString("cmd"));
        assertEquals(t, txt.getLong("ereignisMs"));
        List<String[]> teile = new ArrayList<>();
        teile.add(new String[] {"/mnt/usb/recordings/ereignisse/.telegram/ereignis_1_teil1.mp4", "k", "1"});
        teile.add(new String[] {"/mnt/usb/recordings/ereignisse/ereignis_1.mp4", "g", "0"});
        JSONObject v = UnfallTelegram.videoBefehl(teile, t);
        assertEquals(UnfallTelegram.CMD_VIDEO, v.getString("cmd"));
        JSONArray a = v.getJSONArray("teile");
        assertEquals(2, a.length());
        assertTrue(a.getJSONObject(0).getBoolean("temp"));
        assertFalse(a.getJSONObject(1).getBoolean("temp"));
        assertEquals("k", a.getJSONObject(0).getString("caption"));
        assertFalse("nie eine Chat-Id im Befehl (Ziel ist immer der Besitzer)", v.has("chatId") || txt.has("chatId"));
        assertTrue(UnfallTelegram.istUnfallBefehl(v));
        assertTrue(UnfallTelegram.istUnfallBefehl(txt));
        assertFalse(UnfallTelegram.istUnfallBefehl(new JSONObject().put("cmd", "sendVideo")));
        assertFalse(UnfallTelegram.istUnfallBefehl(null));
    }

    @Test
    public void nurDateienImEreignisOrdner() {
        assertTrue(UnfallTelegram.erlaubterPfad("/mnt/usb/recordings/ereignisse/ereignis_20261203_143205.mp4"));
        assertTrue(UnfallTelegram.erlaubterPfad("/mnt/usb/recordings/ereignisse/.telegram/ereignis_x_teil2.mp4"));
        assertFalse(UnfallTelegram.erlaubterPfad("/mnt/usb/recordings/cam_20261203.mp4"));
        assertFalse(UnfallTelegram.erlaubterPfad("/data/user_de/0/com.android.shell/surfmate/config.json"));
        assertFalse(UnfallTelegram.erlaubterPfad("/mnt/usb/recordings/ereignisse/../../config.mp4"));
        assertFalse(UnfallTelegram.erlaubterPfad("/mnt/usb/recordings/ereignisse/ereignis_1.ausloeser.json"));
        assertFalse(UnfallTelegram.erlaubterPfad(""));
        assertFalse(UnfallTelegram.erlaubterPfad(null));
    }

    @Test
    public void nachholenSiebenTageAbEreignis() throws Exception {
        long jetzt = zeit(12, 0, 0);
        JSONObject c = UnfallTelegram.textBefehl("x", jetzt - 6L * 86_400_000L);
        assertTrue(UnfallTelegram.nochNachholen(c, jetzt));
        c.put("ereignisMs", jetzt - 8L * 86_400_000L);
        assertFalse(UnfallTelegram.nochNachholen(c, jetzt));
        c.put("ereignisMs", jetzt + 3_600_000L);   // Uhr zurückgestellt
        assertTrue(UnfallTelegram.nochNachholen(c, jetzt));
        c.put("versuch", UnfallTelegram.MAX_VERSUCHE);
        assertFalse(UnfallTelegram.nochNachholen(c, jetzt));
    }

    @Test
    public void spoolHaeltUnfallLaengerAlsWaechterFotos() throws Exception {
        long jetzt = zeit(12, 0, 0);
        JSONObject u = UnfallTelegram.textBefehl("x", jetzt - 2L * 3_600_000L);
        long gepuffert = jetzt - 2L * 3_600_000L;
        assertEquals(UnfallTelegram.NACHHOLEN_MS, at.greenchili.surfmate.telegram.TelegramSpoolTor.maxAlterMs(u));
        assertFalse("Unfall nach 2 h noch nachholen", at.greenchili.surfmate.telegram.TelegramSpoolTor.zuAlt(u, gepuffert, jetzt));
        JSONObject w = new JSONObject().put("cmd", "notifyMotion");
        assertTrue("Wächter-Foto nach 2 h verworfen", at.greenchili.surfmate.telegram.TelegramSpoolTor.zuAlt(w, gepuffert, jetzt));
        // Unfall zählt ab dem Ereignis, nicht ab dem (erneuten) Puffern
        JSONObject alt = UnfallTelegram.textBefehl("x", jetzt - 8L * 86_400_000L);
        assertTrue(at.greenchili.surfmate.telegram.TelegramSpoolTor.zuAlt(alt, jetzt - 60_000L, jetzt));
    }

    // ---------------------------------------------------------------- Verdrahtung (Quelltext)

    @Test
    public void monitorMeldetSofortUndSendetVideoNachDemSichern() throws Exception {
        String m = quelle("recording/EreignisMonitor.java");
        int a = m.indexOf("private void ausloesen(");
        int b = m.indexOf("static int[][] fenster(");
        String aus = m.substring(a, b);
        int vorab = aus.indexOf("UnfallVersand.vorab(");
        int sichern = aus.indexOf("sichern(g, ereignisMs, ausloeser);");
        assertTrue("Vorab-Meldung im Auslöser", vorab > 0);
        assertTrue("Vorab-Meldung vor dem Sichern (kommt auch an, wenn die Einheit danach ausfällt)",
                vorab < sichern);
        String g = m.substring(m.indexOf("private void gesichert("), m.indexOf("private static void meldungAmDisplay"));
        assertTrue(g.contains("if (UnfallTelegram.an())"));
        assertTrue(g.contains("UnfallVersand.video(g.name(), datei, ereignisMs, nachherS);"));
        // alter Text nur, wenn der Unfall-Weg aus ist (kein doppelter Text)
        assertTrue(g.indexOf("EreignisMeldung.telegramText") > g.indexOf("} else {"));
    }

    @Test
    public void notifierCriticalLaneMitSpool() throws Exception {
        String n = quelle("telegram/TelegramNotifier.java");
        for (String f : new String[] {"public static void sendUnfallText(", "public static void sendUnfallVideo("}) {
            int a = n.indexOf(f);
            assertTrue(f, a > 0);
            String body = n.substring(a, n.indexOf("\n    }\n", a));
            assertTrue(f, body.contains("criticalExecutor.execute("));
            assertTrue(f, body.contains("/*spoolOnDaemonDown=*/true"));
            assertTrue(f, body.contains("UnfallTelegram.an()"));
            assertFalse("kein fire-and-forget (würde ohne Dienst verworfen)", body.contains("sendIpcFireAndForget"));
        }
    }

    @Test
    public void dienstSendetNurAnBesitzerOhneRuhezeitUndPuffertSelbst() throws Exception {
        String d = quelle("daemon/TelegramBotDaemon.java");
        assertTrue(d.contains("case at.greenchili.surfmate.recording.UnfallTelegram.CMD_TEXT:"));
        assertTrue(d.contains("case at.greenchili.surfmate.recording.UnfallTelegram.CMD_VIDEO:"));
        // 0.1.43.28 Integration: in isMediaIpcCommand steht danach noch das Support-Paket, daher ohne festes Semikolon
        int medien = d.indexOf("private static boolean isMediaIpcCommand(");
        String medienRumpf = d.substring(medien, d.indexOf("\n    }", medien));
        assertTrue("Video auf der Medien-Spur",
                medienRumpf.contains("|| at.greenchili.surfmate.recording.UnfallTelegram.CMD_VIDEO.equals(action)"));
        String text = d.substring(d.indexOf("private static void unfallText("), d.indexOf("private static void unfallVideo("));
        String video = d.substring(d.indexOf("private static void unfallVideo("), d.indexOf("static boolean unfallNachholen("));
        for (String body : new String[] {text, video}) {
            assertTrue(body.contains("unfallTelegramAn()"));
            assertTrue(body.contains("ownerChatId"));
            assertFalse("Ziel nie aus dem Befehl", body.contains("optLong(\"chatId\""));
            assertFalse("Ruhezeit gilt nicht", body.contains("passesQuiet("));
            assertTrue("ohne Netz puffern", body.contains("unfallNachholen("));
        }
        assertTrue(video.contains("UnfallTelegram.erlaubterPfad(pfad)"));
        assertTrue(video.contains("ladeVideoHoch(ownerChatId"));
        // Der allgemeine Video-Weg bleibt für Ereignis-Clips gesperrt.
        String sv = d.substring(d.indexOf("public static boolean sendVideo("), d.indexOf("static boolean unfallTelegramAn()"));
        assertTrue(sv.contains("EreignisClip.istEreignisPfad(videoPath)"));
        assertTrue(sv.indexOf("return false;") < sv.indexOf("return ladeVideoHoch("));
        // Netzfehler beim Hochladen markieren (sonst würde nie gepuffert)
        String hoch = d.substring(d.indexOf("private static boolean ladeVideoHoch("));
        hoch = hoch.substring(0, hoch.indexOf("\n    }\n"));
        assertTrue(hoch.contains("if (isDefinitivelyUndelivered(e)) {"));
        assertTrue(hoch.contains("markSendUndelivered();"));
    }

    @Test
    public void autoUploadUndAndereWegeBleibenGesperrt() throws Exception {
        assertFalse(at.greenchili.surfmate.surveillance.HardwareEventRecorderGpuTor.autoUpload(
                "/x/ereignisse/ereignis_20261203_143205.mp4"));
        String d = quelle("daemon/TelegramBotDaemon.java");
        String doc = d.substring(d.indexOf("public static boolean sendDocument("));
        doc = doc.substring(0, 400);
        assertTrue(doc.contains("EreignisClip.istEreignisPfad(filePath)"));
    }
}
