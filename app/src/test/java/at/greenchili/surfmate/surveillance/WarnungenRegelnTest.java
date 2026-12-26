package at.greenchili.surfmate.surveillance;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;

/** 0.1.43.51 Warnungen: Stoß, aufgesperrt, offen gelassen, Fahrt ohne Handy – reine Regeln samt alten und fehlenden Werten. */
public class WarnungenRegelnTest {

    private static final long MIN = 60_000L;

    // ---------------- Stoß ----------------

    @Test
    public void stossDrosselMeldetErstenUndZaehltAusgelassene() {
        StossMeldung.Drossel d = new StossMeldung.Drossel();
        assertEquals("erster Stoß kommt immer", 0, d.pruefe(0));
        assertEquals(-1, d.pruefe(10_000));
        assertEquals(-1, d.pruefe(StossMeldung.ABSTAND_MS - 1));
        assertEquals("nächste Meldung nennt die ausgelassenen", 2, d.pruefe(StossMeldung.ABSTAND_MS));
        assertEquals(0, d.pruefe(2 * StossMeldung.ABSTAND_MS));
    }

    @Test
    public void stossDrosselDeckeltJeFenster() {
        StossMeldung.Drossel d = new StossMeldung.Drossel();
        int n = 0;
        for (long t = 0; t < StossMeldung.FENSTER_MS; t += StossMeldung.ABSTAND_MS) if (d.pruefe(t) >= 0) n++;
        assertEquals(StossMeldung.MAX_IM_FENSTER, n);
        assertTrue("danach geht es wieder", d.pruefe(StossMeldung.FENSTER_MS) > 0);
    }

    @Test
    public void eigeneTuerIstKeinParkstoss() {
        assertFalse("keine Tür bekannt", StossMeldung.vonTuer(100_000, 0, false));
        assertTrue("Tür offen", StossMeldung.vonTuer(100_000, 0, true));
        assertTrue("kurz vorher zu", StossMeldung.vonTuer(100_000, 100_000 - StossMeldung.TUER_VORHER_MS, false));
        assertTrue("Türmeldung kommt später", StossMeldung.vonTuer(100_000, 102_000, false));
        assertFalse(StossMeldung.vonTuer(100_000, 80_000, false));
        assertFalse(StossMeldung.vonTuer(100_000, 106_000, false));
    }

    @Test
    public void parkstossStehtNebenDemClip() throws Exception {
        TuerMerker.leeren();
        java.io.File ordner = java.nio.file.Files.createTempDirectory("stoss").toFile();
        java.io.File clip = new java.io.File(ordner, "event_20260101_120000.mp4");
        assertFalse("Clip fehlt", StossMeldung.vermerke(clip, 100_000, false, 3.2));
        assertTrue(clip.createNewFile());
        assertFalse("kein Stoß", StossMeldung.vermerke(clip, 0, false, 3.2));
        assertFalse("eigene Tür", StossMeldung.vermerke(clip, 100_000, true, 3.2));
        assertEquals(null, at.greenchili.surfmate.recording.AusloeserInfo.lies(clip));
        assertTrue(StossMeldung.vermerke(clip, 100_000, false, 3.2));
        JSONObject o = at.greenchili.surfmate.recording.AusloeserInfo.lies(clip);
        assertEquals("stoss", o.getString("art"));
        assertEquals(100_000, o.getLong("zeit"));
        assertEquals(3.2, o.getJSONObject("werte").getDouble("spitzeMs2"), 0.001);
        assertTrue(clip.delete());
        assertEquals("ohne Clip aufgeräumt", 1, at.greenchili.surfmate.recording.AusloeserInfo.waisenEntfernen(ordner));
        assertTrue(ordner.delete());
    }

    @Test
    public void tuerMerkerVergisstHaengendesOffen() {
        TuerMerker.leeren();
        TuerMerker.merke(1, true, 1_000);
        assertTrue(TuerMerker.offen(2_000));
        assertFalse("ohne „zu“ nicht ewig offen", TuerMerker.offen(1_000 + TuerMerker.OFFEN_GILT_MS));
        TuerMerker.merke(1, false, 5_000);
        assertFalse(TuerMerker.offen(5_000));
        assertEquals(5_000, TuerMerker.letztesZu());
        TuerMerker.leeren();
    }

    // ---------------- aufgesperrt ----------------

    @Test
    public void aufgesperrtNachEigenemZusperren() {
        Aufgesperrt a = new Aufgesperrt();
        assertFalse(a.wert(false, true, 0));
        assertFalse(a.wert(true, true, 10_000));
        assertTrue(a.wert(false, true, 20_000));
        assertFalse("nicht doppelt", a.wert(false, true, 21_000));
    }

    @Test
    public void nochVonDerFahrtZugesperrtZaehltNicht() {
        Aufgesperrt a = new Aufgesperrt();
        assertFalse(a.wert(true, true, 0));
        assertFalse("Aussteigen", a.wert(false, true, 30_000));
        assertFalse(a.wert(true, true, 60_000));
        assertTrue("danach zählt es", a.wert(false, true, 200_000));
    }

    @Test
    public void langeZuZaehltAuchOhneGesehenenWechsel() {
        Aufgesperrt a = new Aufgesperrt();
        a.wert(true, true, 0);
        assertTrue(a.wert(false, true, Aufgesperrt.STEHT_ZU_MS));
    }

    @Test
    public void alteCloudWerteLoesenNichtsAus() {
        Aufgesperrt a = new Aufgesperrt();
        a.wert(false, true, 0);
        a.wert(true, true, 5_000);
        assertFalse("Cloud liefert den alten Stand nach", a.wert(false, false, 10_000));
        assertTrue("das Auto selbst zählt weiter", a.wert(false, true, 20_000));
        Aufgesperrt b = new Aufgesperrt();
        b.wert(true, false, 0);
        assertFalse("Zu aus der Cloud, auf vom Auto: andere Quelle", b.wert(false, true, 10 * MIN));
    }

    @Test
    public void neuerHaltVergisst() {
        Aufgesperrt a = new Aufgesperrt();
        a.wert(false, true, 0);
        a.wert(true, true, 1_000);
        a.neuerHalt();
        assertFalse(a.wert(false, true, 10 * MIN));
    }

    // ---------------- offen gelassen ----------------

    @Test
    public void offenNennt_nurSicherOffenes() {
        assertEquals(Arrays.asList(OffenGelassen.SCHLOSS, OffenGelassen.TUER, OffenGelassen.KOFFERRAUM, OffenGelassen.FENSTER),
                OffenGelassen.offen(false, new int[] {0, 1, 0, 0, 0, 1}, new int[] {0, 0, 1, 0}));
        assertTrue("unbekannt ist nicht offen", OffenGelassen.offen(null, new int[] {-1, -1, -1, -1, -1, -1},
                new int[] {-1, -1, -1, -1}).isEmpty());
        assertTrue(OffenGelassen.offen(null, null, null).isEmpty());
        assertTrue(OffenGelassen.offen(true, new int[6], new int[4]).isEmpty());
    }

    @Test
    public void nurWasZweimalOffenWar() {
        assertEquals(Collections.singletonList(OffenGelassen.TUER), OffenGelassen.beide(
                Arrays.asList(OffenGelassen.SCHLOSS, OffenGelassen.TUER), Collections.singletonList(OffenGelassen.TUER)));
        assertTrue(OffenGelassen.beide(Collections.singletonList(OffenGelassen.SCHLOSS),
                Collections.<String>emptyList()).isEmpty());
    }

    @Test
    public void vertagtNurBeiBesetztemFahrersitzUndNichtEwig() {
        assertTrue(OffenGelassen.vertagen(1, 0));
        assertFalse(OffenGelassen.vertagen(0, 0));
        assertFalse("unbekannt vertagt nicht", OffenGelassen.vertagen(-1, 0));
        assertFalse(OffenGelassen.vertagen(1, OffenGelassen.MAX_VERTAGT));
    }

    // ---------------- Fahrt ohne Handy ----------------

    @Test
    public void fremdfahrtErstNachEinerMinuteUndNurBeimFahren() {
        Fremdfahrt f = new Fremdfahrt(0);
        assertEquals(Fremdfahrt.Schritt.WARTEN, f.takt(59_000, true));
        assertEquals("Vorklimatisieren in P zählt nicht", Fremdfahrt.Schritt.WARTEN, f.takt(10 * MIN, false));
        assertEquals(Fremdfahrt.Schritt.FRAGEN, f.takt(10 * MIN, true));
        assertFalse(f.antwort(Fremdfahrt.Handy.NICHT_DA));
        assertEquals("an der Ampel in P weiterfragen", Fremdfahrt.Schritt.FRAGEN, f.takt(11 * MIN, false));
        assertTrue(f.antwort(Fremdfahrt.Handy.NICHT_DA));
        assertFalse("einmal je Fahrt", f.antwort(Fremdfahrt.Handy.NICHT_DA));
        assertEquals(Fremdfahrt.Schritt.ENDE, f.takt(12 * MIN, true));
    }

    @Test
    public void fremdfahrtHandyDaOderUnklarBleibtStill() {
        Fremdfahrt f = new Fremdfahrt(0);
        assertFalse(f.antwort(Fremdfahrt.Handy.NICHT_DA));
        assertFalse(f.antwort(Fremdfahrt.Handy.DA));
        assertTrue(f.fertig());
        Fremdfahrt u = new Fremdfahrt(0);
        assertFalse(u.antwort(Fremdfahrt.Handy.NICHT_DA));
        assertFalse("unklar setzt zurück", u.antwort(Fremdfahrt.Handy.UNKLAR));
        assertFalse(u.antwort(Fremdfahrt.Handy.NICHT_DA));
        for (int i = 0; i < Fremdfahrt.MAX_UNKLAR; i++) assertFalse(u.antwort(Fremdfahrt.Handy.UNKLAR));
        assertTrue("gibt auf", u.fertig());
    }

    // ---------------- Schalter ----------------

    @Test
    public void werkseinstellungen() throws Exception {
        JSONObject leer = new JSONObject();
        assertTrue(WarnungenKonfig.an(leer, WarnungenKonfig.STOSS));
        assertTrue(WarnungenKonfig.an(leer, WarnungenKonfig.OFFEN_GELASSEN));
        assertFalse(WarnungenKonfig.an(leer, WarnungenKonfig.AUFGESPERRT));
        assertFalse(WarnungenKonfig.an(leer, WarnungenKonfig.FREMDFAHRT));
        JSONObject r = new JSONObject().put("warnungen", new JSONObject().put("stoss", false).put("fremdfahrt", true));
        assertFalse(WarnungenKonfig.an(r, WarnungenKonfig.STOSS));
        assertTrue(WarnungenKonfig.an(r, WarnungenKonfig.FREMDFAHRT));
    }

    @Test
    public void ruheNachDasBinIch() throws Exception {
        long h = 3_600_000L, jetzt = 1_000 * h;
        JSONObject r = new JSONObject().put("warnungen", new JSONObject().put("fremdfahrtRuheBis", jetzt + h));
        assertTrue(WarnungenKonfig.ruhe(r, jetzt, 12 * h));
        assertFalse("abgelaufen", WarnungenKonfig.ruhe(r, jetzt + h, 12 * h));
        assertFalse("falsche Uhr macht nicht ewig still", WarnungenKonfig.ruhe(r, jetzt - 100 * h, 12 * h));
        assertFalse(WarnungenKonfig.ruhe(new JSONObject(), jetzt, 12 * h));
    }

    @Test
    public void handysNurMitGueltigemKurzwert() throws Exception {
        JSONObject r = new JSONObject().put("warnungen", new JSONObject().put("fremdfahrtHandys", new JSONArray()
                .put(new JSONObject().put("h", "0123456789abcdef").put("name", "Meins"))
                .put(new JSONObject().put("h", "kaputt; rm").put("name", "x")).put("quatsch")));
        assertEquals(Collections.singletonMap("0123456789abcdef", "Meins"), WarnungenKonfig.handys(r));
    }
}
