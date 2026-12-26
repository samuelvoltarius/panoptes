package at.greenchili.surfmate.recording;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import at.greenchili.surfmate.einstellungen.Feld;
import at.greenchili.surfmate.einstellungen.Katalog;
import at.greenchili.surfmate.recording.NurWaechter.Ereignis;
import at.greenchili.surfmate.recording.NurWaechter.Schritt;
import at.greenchili.surfmate.recording.NurWaechter.Ziel;
import at.greenchili.surfmate.recording.RecordingModeManager.Mode;
import at.greenchili.surfmate.testutil.Quelltext;

import org.json.JSONObject;
import org.junit.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** 0.1.43.51 „Nur Wächter“: Regeln, Übergänge (Zündung, Neustart, Absturz, Update) und dass der Wächter nichts davon merkt. */
public class NurWaechterTest {

    private static final String MAIN = "src/main/java/at/greenchili/surfmate/";

    // ---------------------------------------------------------------- Nachbildung des Ablaufs

    /**
     * Zustandsmodell von RecordingModeManager + Kamera-Daemon mit genau den Entscheidungen aus {@link NurWaechter}.
     * {@code pipeline}: "aus", "ring", "aufnahme" oder "waechter". Beim Abstellen immer: Pipeline zu, dann Wächter.
     */
    private static final class Auto {
        final JSONObject config;
        Mode modus;
        boolean ring;
        boolean angewendet;
        boolean acc;
        boolean faehrt;
        String pipeline = "aus";
        final List<String> waechterWeg = new ArrayList<>();
        /** Eingriffe in die Kamera, während der Wächter sie hat. */
        int stoerungen;

        Auto(JSONObject config, boolean acc) {
            this.config = config;
            this.acc = acc;
            laden();
        }

        void laden() {
            angewendet = NurWaechter.an(config, NurWaechter.STANDARD);
            felder(NurWaechter.modus(config.optJSONObject("recording")));
            if (acc) fahrtKamera(); else waechterStart();
        }

        void felder(Mode gespeichert) {
            Ziel z = NurWaechter.ziel(gespeichert, EreignisClip.aktiv(config, null), angewendet);
            modus = z.modus;
            ring = z.ring;
        }

        void fahrtKamera() {
            boolean an = modus == Mode.CONTINUOUS || modus == Mode.PROXIMITY_GUARD || (modus == Mode.DRIVE_MODE && faehrt);
            pipeline = !an ? "aus" : ring ? "ring" : "aufnahme";
        }

        void waechterStart() {
            waechterWeg.add("pipeline zu");
            pipeline = "aus";
            waechterWeg.add("waechter scharf");
            pipeline = "waechter";
        }

        /** Dienst stirbt (Absturz, Update) und startet neu; es gilt nur, was in der Config steht. */
        void neustart() {
            pipeline = "aus";
            laden();
        }

        void zuendung(boolean an) {
            if (an == acc) return;
            acc = an;
            faehrt = false;
            if (an) fahrtKamera(); else waechterStart();
        }

        void losfahren() {
            faehrt = acc;
            if (acc) fahrtKamera();
        }

        void schalter(boolean an) throws Exception {
            recording().put(NurWaechter.SCHALTER, an);
        }

        /** Nutzer wählt am Display einen Modus (RecordingModeManager.setMode). */
        void waehle(Mode m) throws Exception {
            recording().put("mode", m.name());
            felder(m);
            if (acc) fahrtKamera();
        }

        JSONObject recording() throws Exception {
            if (!config.has("recording")) config.put("recording", new JSONObject());
            return config.getJSONObject("recording");
        }

        /** 5-Sekunden-Takt. */
        void takt() {
            boolean soll = NurWaechter.an(config, angewendet);
            Schritt s = NurWaechter.schritt(angewendet, soll, acc, "waechter".equals(pipeline));
            if (s == Schritt.NICHTS || s == Schritt.SPAETER) return;
            angewendet = soll;
            felder(NurWaechter.modus(config.optJSONObject("recording")));
            if (s == Schritt.UMSCHALTEN) {
                if ("waechter".equals(pipeline)) stoerungen++;
                fahrtKamera();
            }
        }
    }

    private static JSONObject config(Mode modus, boolean clip, Boolean nurWaechter) throws Exception {
        JSONObject r = new JSONObject().put("mode", modus.name()).put("ereignisClip", clip)
                .put("quality", "HIGH").put("segmentMinutes", 3);
        if (nurWaechter != null) r.put("nurWaechter", nurWaechter);
        return new JSONObject().put("recording", r).put("surveillance", new JSONObject().put("surveillanceEnabled", true));
    }

    private static final List<String> WEG = Arrays.asList("pipeline zu", "waechter scharf");

    @Test
    public void beimFahrenKeineKameraInJedemModus() throws Exception {
        for (Mode m : Mode.values()) {
            for (boolean clip : new boolean[] {true, false}) {
                Auto a = new Auto(config(m, clip, true), true);
                a.losfahren();
                assertEquals(m + " clip=" + clip, "aus", a.pipeline);
                assertEquals(Mode.NONE, a.modus);
                assertFalse(a.ring);
            }
        }
    }

    @Test
    public void ohneSchalterAllesWieBisher() throws Exception {
        assertEquals(new Ziel(Mode.DRIVE_MODE, true), NurWaechter.ziel(Mode.NONE, true, false));
        assertEquals(new Ziel(Mode.NONE, false), NurWaechter.ziel(Mode.NONE, false, false));
        for (Mode m : new Mode[] {Mode.CONTINUOUS, Mode.DRIVE_MODE, Mode.PROXIMITY_GUARD}) {
            assertEquals(new Ziel(m, false), NurWaechter.ziel(m, true, false));
            assertEquals(new Ziel(m, false), NurWaechter.ziel(m, false, false));
        }
        assertFalse(NurWaechter.STANDARD);
        assertFalse(NurWaechter.an(config(Mode.NONE, true, null), true));      // nicht gesetzt = aus
    }

    @Test
    public void abschaltenStelltGenauWiederHer() throws Exception {
        for (Mode m : Mode.values()) {
            for (boolean clip : new boolean[] {true, false}) {
                JSONObject c = config(m, clip, null);
                String vorher = c.toString();
                Auto nie = new Auto(new JSONObject(vorher), true);
                nie.losfahren();

                Auto a = new Auto(c, true);
                a.losfahren();
                a.schalter(true);
                a.takt();
                assertEquals("aus", a.pipeline);
                a.schalter(false);
                a.takt();
                assertEquals(nie.modus, a.modus);
                assertEquals(nie.ring, a.ring);
                assertEquals(nie.pipeline, a.pipeline);
                a.recording().remove("nurWaechter");
                assertEquals("keine andere Einstellung verändert", new JSONObject(vorher).toString(), c.toString());
            }
        }
    }

    @Test
    public void inzwischenGeaenderteWahlGiltNachDemAbschalten() throws Exception {
        Auto a = new Auto(config(Mode.DRIVE_MODE, true, true), true);
        a.losfahren();
        a.waehle(Mode.CONTINUOUS);
        assertEquals("Wahl gespeichert, aber noch keine Aufnahme", "aus", a.pipeline);
        a.neustart();
        assertEquals("aus", a.pipeline);
        a.schalter(false);
        a.takt();
        assertEquals(Mode.CONTINUOUS, a.modus);
        assertEquals("aufnahme", a.pipeline);
    }

    @Test
    public void waechterGeparktUmschaltenStoertNicht() throws Exception {
        Auto a = new Auto(config(Mode.CONTINUOUS, true, false), true);
        a.losfahren();
        a.zuendung(false);
        assertEquals(WEG, a.waechterWeg);
        for (int i = 0; i < 6; i++) {
            a.schalter(i % 2 == 0);
            a.takt();
            assertEquals("waechter", a.pipeline);
        }
        assertEquals(0, a.stoerungen);
        assertEquals("nicht neu gestartet", WEG, a.waechterWeg);
    }

    @Test
    public void neustartMittenInDerFahrt() throws Exception {
        Auto a = new Auto(config(Mode.CONTINUOUS, true, true), true);
        a.losfahren();
        a.neustart();
        assertEquals("aus", a.pipeline);
        a.zuendung(false);
        assertEquals("waechter", a.pipeline);
        assertEquals(WEG, a.waechterWeg);
    }

    @Test
    public void neustartGeparktMachtWiederScharf() throws Exception {
        Auto a = new Auto(config(Mode.CONTINUOUS, true, true), false);
        a.neustart();
        assertEquals("waechter", a.pipeline);
        assertEquals(Mode.NONE, a.modus);
    }

    /** Zufallsfolge aus allen Ereignissen: der Wächter-Weg ist mit und ohne Schalter Schritt für Schritt gleich. */
    @Test
    public void waechterWegIstMitUndOhneSchalterGleich() throws Exception {
        for (int saat = 0; saat < 300; saat++) {
            Random r = new Random(saat);
            Mode m = Mode.values()[r.nextInt(Mode.values().length)];
            boolean clip = r.nextBoolean();
            Auto ohne = new Auto(config(m, clip, null), true);
            Auto mit = new Auto(config(m, clip, null), true);
            for (int i = 0; i < 60; i++) {
                switch (r.nextInt(7)) {
                    case 0: ohne.zuendung(true); mit.zuendung(true); break;
                    case 1: ohne.zuendung(false); mit.zuendung(false); break;
                    case 2: ohne.neustart(); mit.neustart(); break;
                    case 3: ohne.losfahren(); mit.losfahren(); break;
                    case 4: mit.schalter(r.nextBoolean()); break;
                    case 5: Mode w = Mode.values()[r.nextInt(4)]; ohne.waehle(w); mit.waehle(w); break;
                    default: ohne.takt(); mit.takt(); break;
                }
                String f = "saat " + saat + " schritt " + i;
                assertEquals(f, ohne.waechterWeg, mit.waechterWeg);
                assertEquals(f, "waechter".equals(ohne.pipeline), "waechter".equals(mit.pipeline));
                assertEquals(f, 0, mit.stoerungen);
                if (!mit.acc) assertEquals(f, "waechter", mit.pipeline);
                if (mit.acc && mit.angewendet) assertEquals(f, "aus", mit.pipeline);
            }
            // am Ende abschalten: exakt der Zustand ohne den Schalter
            mit.schalter(false);
            mit.takt();
            assertEquals(ohne.modus, mit.modus);
            assertEquals(ohne.ring, mit.ring);
            assertEquals(ohne.pipeline, mit.pipeline);
        }
    }

    // ---------------------------------------------------------------- Einzelregeln

    @Test
    public void schritte() {
        for (boolean acc : new boolean[] {true, false}) {
            for (boolean w : new boolean[] {true, false}) {
                assertEquals(Schritt.NICHTS, NurWaechter.schritt(true, true, acc, w));
                assertEquals(Schritt.NICHTS, NurWaechter.schritt(false, false, acc, w));
            }
        }
        for (boolean soll : new boolean[] {true, false}) {
            assertEquals(Schritt.NUR_MERKEN, NurWaechter.schritt(!soll, soll, false, true));
            assertEquals(Schritt.NUR_MERKEN, NurWaechter.schritt(!soll, soll, false, false));
            assertEquals(Schritt.SPAETER, NurWaechter.schritt(!soll, soll, true, true));
            assertEquals(Schritt.UMSCHALTEN, NurWaechter.schritt(!soll, soll, true, false));
        }
    }

    @Test
    public void kaputteConfigLaesstAllesWieEsWar() throws Exception {
        assertTrue(NurWaechter.an((JSONObject) null, true));
        assertFalse(NurWaechter.an((JSONObject) null, false));
        assertTrue(NurWaechter.an(new JSONObject(), true));
        assertFalse("kein Wahrheitswert = aus",
                NurWaechter.an(new JSONObject().put("recording", new JSONObject().put("nurWaechter", "ja")), true));
        assertEquals(Mode.NONE, NurWaechter.modus(null));
        assertEquals(Mode.NONE, NurWaechter.modus(new JSONObject().put("mode", "QUATSCH")));
        assertEquals(Mode.DRIVE_MODE, NurWaechter.modus(new JSONObject().put("mode", "drive_mode")));
    }

    @Test
    public void ereignisOhneRingNurAlsNachricht() {
        assertEquals(Ereignis.CLIP, NurWaechter.ereignis(true, false, true));
        assertEquals(Ereignis.CLIP, NurWaechter.ereignis(true, false, false));
        assertEquals(Ereignis.NUR_MELDUNG, NurWaechter.ereignis(true, true, true));
        assertEquals(Ereignis.AUS, NurWaechter.ereignis(true, true, false));
        for (boolean n : new boolean[] {true, false}) {
            for (boolean t : new boolean[] {true, false}) assertEquals(Ereignis.AUS, NurWaechter.ereignis(false, n, t));
        }
    }

    @Test
    public void autoDashcam() {
        for (String rec : new String[] {"off", "smart", "continuous"}) {
            for (String surv : new String[] {"off", "smart", "continuous"}) {
                assertEquals(rec, NurWaechter.oemFahrt(rec, surv, false));
                String erwartet = "off".equals(rec) || "off".equals(surv) ? "off" : "smart";
                assertEquals(rec + "/" + surv, erwartet, NurWaechter.oemFahrt(rec, surv, true));
            }
        }
    }

    // ---------------------------------------------------------------- Einbau

    /** Der Weg des Wächters darf den Schalter nicht kennen, sonst könnte er dort etwas ändern. */
    @Test
    public void waechterCodeKenntDenSchalterNicht() throws IOException {
        List<String> erlaubt = Arrays.asList("NurWaechter.java", "RecordingModeManager.java", "EreignisMonitor.java",
                "OemDashcamApiHandler.java", "Katalog.java", "EinstellungenApiHandler.java", "HttpServer.java",
                "UnfallTelegram.java", "UnfallVersand.java", "Belastung.java", "PerformanceApiHandler.java");
        List<String> andere = new ArrayList<>();
        try (Stream<Path> s = Files.walk(Quelltext.aufloesen(Paths.get(MAIN)))) {
            for (Path p : s.filter(Files::isRegularFile).collect(Collectors.toList())) {
                String n = p.getFileName().toString();
                if (!erlaubt.contains(n) && Quelltext.lies(p).toLowerCase(java.util.Locale.ROOT).contains("nurwaechter")) {
                    andere.add(n);
                }
            }
        }
        assertEquals(new ArrayList<String>(), andere);
    }

    @Test
    public void einbauImRecordingModeManager() throws IOException {
        String q = Quelltext.lies(Paths.get(MAIN + "recording/RecordingModeManager.java"));
        // Beim Start zuerst der Schalter, dann der Modus
        assertTrue(q.contains("nurWaechterAn = NurWaechter.an(NurWaechter.STANDARD);\n        loadPersistedMode();"));
        String um = q.substring(q.indexOf("private void nurWaechterUmsetzen("), q.indexOf("public boolean isNurWaechter()"));
        assertTrue("schreibt keine Einstellung", um.contains("setModeIntern(z.modus, z.ring, null)"));
        assertFalse(um.contains("persistMode"));
        String merken = um.substring(um.indexOf("NUR_MERKEN) {"), um.indexOf("return;", um.indexOf("NUR_MERKEN) {")));
        assertFalse("geparkt nie an die Kamera", merken.contains("pipeline."));
        // Abstellen: Pipeline wird unabhängig vom Modus geschlossen
        assertTrue(q.contains("runActivateGuarded(Mode.NONE, \"acc-off\", () -> !accIsOn);"));
        String ereignis = q.substring(q.indexOf("public void ereignisSchalterGeaendert()"));
        assertTrue(ereignis.indexOf("if (nurWaechterAn) return;") < ereignis.indexOf("wunsch = getCurrentMode()"));
    }

    @Test
    public void autoDashcamNurBeimFahren() throws IOException {
        String q = Quelltext.lies(Paths.get(MAIN + "server/OemDashcamApiHandler.java"));
        int i = q.indexOf("NurWaechter.oemFahrt(");
        assertTrue(q.substring(i - 200, i).contains("if (accOn) {"));
    }

    @Test
    public void schalterUndTexte() throws Exception {
        Feld f = Katalog.finde(Katalog.felder(new Katalog.Kontext()), "recording.nurWaechter");
        assertNotNull(f);
        assertEquals(Boolean.FALSE, f.standard);
        assertTrue("Kopplungen ohne Besitzer nur lesen", f.nurLesendExtern);
        String[][] warnung = {{"de", "keinen Unfall-Clip"}, {"en", "no crash clip"}, {"fr", "pas non plus de clip d’accident"},
                {"it", "nemmeno una clip d’incidente"}, {"nl", "geen ongevalsclip"},
                {"es", "tampoco hay grabación de accidente"}, {"pt", "também não há gravação de acidente"},
                {"tr", "kaza kaydı da olmaz"}, {"pl", "nie ma też nagrania z wypadku"}, {"hu", "baleseti felvétel sem készül"}};
        for (String[] w : warnung) {
            JSONObject k = new JSONObject(Quelltext.lies(Paths.get("src/main/assets/server-i18n/" + w[0] + ".json")));
            JSONObject s = k.getJSONObject("settings").getJSONObject("recording").getJSONObject("nurWaechter");
            assertTrue(w[0], s.getString("help").contains(w[1]));
            JSONObject u = k.getJSONObject("telegram").getJSONObject("unfall");
            String ohne = u.getString("vorab_ohne_video");
            for (int i = 0; i < 4; i++) assertTrue(w[0], ohne.contains("{" + i + "}"));
            assertTrue(w[0], ohne.contains(s.getString("title")));
        }
        String web = Quelltext.lies(Paths.get("src/main/assets/web/local/waechter.html"));
        assertTrue(web.contains("nur: ['recording.nurWaechter']"));
        assertTrue(web.contains("ohne: ['recording.nurWaechter']"));
    }
}
