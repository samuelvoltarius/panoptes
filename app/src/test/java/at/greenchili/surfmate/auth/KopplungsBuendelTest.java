package at.greenchili.surfmate.auth;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 0.1.43.28 „Alles verbinden“: Bündel aus getrennten Einmal-Codes, eine Bestätigung am Auto, kein Sammel-Token. */
public class KopplungsBuendelTest {

    static final long T0 = 5_000_000L;

    static Map<String, List<String>> wahl(String... arten) {
        Map<String, List<String>> m = new LinkedHashMap<>();
        for (String a : arten) m.put(a, null);
        return m;
    }

    static Kopplungen kopplungen() {
        final JSONArray[] platte = {new JSONArray()};
        return new Kopplungen(new Kopplungen.Speicher() {
            public JSONArray lade() { return platte[0]; }
            public boolean speichere(JSONArray g) { platte[0] = g; return true; }
        });
    }

    @Test
    public void amAutoSofortDreiVerschiedeneCodesJederEinmal() {
        KopplungsBuendel b = new KopplungsBuendel();
        KopplungsBuendel.Neu n = b.anlegen(wahl("handy", "cockpit", "homeassistant"), true, T0);
        assertNull(n.grund);
        assertTrue(n.ref.matches(KopplungsBuendel.REF_MUSTER));
        assertNull("am Auto keine Prüfzahl nötig", n.pruefzahl);
        assertEquals(3, n.codes.size());
        assertEquals(3, new java.util.HashSet<>(n.codes.values()).size());
        for (String art : n.codes.keySet()) {
            KopplungsBuendel.Teil t = b.einloesen(n.codes.get(art), T0 + 1000);
            assertNotNull(art, t);
            assertEquals(art, t.art);
            assertNull("jeder Code nur einmal", b.einloesen(n.codes.get(art), T0 + 2000));
        }
        // Codes kommen am Auto nur in der Antwort, nie noch einmal über den Stand
        assertFalse(b.stand(n.ref, T0 + 3000).has("codes"));
    }

    @Test
    public void codeMitBindestrichUndKleinbuchstabenGilt() {
        KopplungsBuendel b = new KopplungsBuendel();
        String c = b.anlegen(wahl("cockpit"), true, T0).codes.get("cockpit");
        assertNotNull(b.einloesen(" " + c.substring(0, 4).toLowerCase() + "-" + c.substring(4) + " ", T0));
    }

    @Test
    public void ausDerFerneWartetMitPruefzahlBisErlaubtDannCodesGenauEinmal() {
        KopplungsBuendel b = new KopplungsBuendel();
        List<String> gemeldet = new ArrayList<>();
        b.setBeobachter(new KopplungsBuendel.Beobachter() {
            public void wartet(String ref, String pruefzahl, Map<String, List<String>> teile) { gemeldet.add(pruefzahl + "|" + teile); }
            public void entschieden(String ref, boolean erlaubt) { gemeldet.add("e" + erlaubt); }
        });
        KopplungsBuendel.Neu n = b.anlegen(wahl("handy", "homeassistant"), false, T0);
        assertNull(n.codes);
        assertTrue(n.pruefzahl.matches("^[0-9]{4}$"));
        assertEquals("Rückfrage zeigt Geräte mit Rechten", n.pruefzahl + "|{handy=" + Kopplungen.HANDY_STANDARD + ", homeassistant=[]}", gemeldet.get(0));
        JSONObject w = b.wartendes(T0 + 10);
        assertEquals(n.ref, w.optString("ref"));
        assertEquals(0, w.optJSONObject("rechte").optJSONArray("homeassistant").length());
        assertEquals(n.pruefzahl, w.optString("pruefzahl"));
        assertFalse(w.has("codes"));
        JSONObject s = b.stand(n.ref, T0 + 20);
        assertEquals("wartet", s.optString("status"));
        assertFalse(s.has("codes"));
        // vor dem Erlauben gibt es nichts einzulösen
        assertEquals(KopplungsBuendel.Entscheid.OK, b.entscheiden(n.ref, true, T0 + 30));
        assertEquals(KopplungsBuendel.Entscheid.SCHON_ENTSCHIEDEN, b.entscheiden(n.ref, true, T0 + 31));
        JSONObject s1 = b.stand(n.ref, T0 + 40);
        assertEquals("bereit", s1.optString("status"));
        JSONObject codes = s1.optJSONObject("codes");
        assertNotNull(codes);
        assertFalse("Prüfzahl nach dem Erlauben weg", s1.has("pruefzahl"));
        assertFalse("Codes nur beim ersten Abruf", b.stand(n.ref, T0 + 50).has("codes"));
        assertNull(b.wartendes(T0 + 60));
        KopplungsBuendel.Teil t = b.einloesen(codes.optString("homeassistant"), T0 + 70);
        assertEquals("homeassistant", t.art);
        assertEquals("verbunden", b.stand(n.ref, T0 + 80).optJSONObject("geraete").optString("homeassistant"));
        assertEquals("offen", b.stand(n.ref, T0 + 80).optJSONObject("geraete").optString("handy"));
    }

    @Test
    public void abgelehntGibtNieCodes() {
        KopplungsBuendel b = new KopplungsBuendel();
        KopplungsBuendel.Neu n = b.anlegen(wahl("handy"), false, T0);
        assertEquals(KopplungsBuendel.Entscheid.OK, b.entscheiden(n.ref, false, T0 + 1));
        JSONObject s = b.stand(n.ref, T0 + 2);
        assertEquals("abgelehnt", s.optString("status"));
        assertFalse(s.has("codes"));
        assertEquals(KopplungsBuendel.Entscheid.UNBEKANNT, b.entscheiden("b-0000000000000000", true, T0 + 3));
    }

    @Test
    public void wartenUndCodesLaufenAb() {
        KopplungsBuendel b = new KopplungsBuendel();
        KopplungsBuendel.Neu n = b.anlegen(wahl("handy"), false, T0);
        assertEquals(KopplungsBuendel.Entscheid.ABGELAUFEN, b.entscheiden(n.ref, true, T0 + KopplungsBuendel.WARTEN_MS));
        KopplungsBuendel.Neu m = b.anlegen(wahl("cockpit"), true, T0);
        assertNull(b.einloesen(m.codes.get("cockpit"), T0 + KopplungsBuendel.CODE_MS));
        // vom PC erlaubt, aber nicht rechtzeitig abgeholt: Codes nie mehr sichtbar
        KopplungsBuendel.Neu p = b.anlegen(wahl("cockpit"), false, T0);
        b.entscheiden(p.ref, true, T0 + 1);
        assertFalse(b.stand(p.ref, T0 + 1 + KopplungsBuendel.ABHOLEN_MS).has("codes"));
    }

    @Test
    public void abbruchVerwirftAlleCodesAuchSchonGezeigte() {
        KopplungsBuendel b = new KopplungsBuendel();
        KopplungsBuendel.Neu n = b.anlegen(wahl("handy", "cockpit", "homeassistant"), true, T0);
        assertNotNull(b.einloesen(n.codes.get("handy"), T0 + 1));
        assertEquals(KopplungsBuendel.Entscheid.OK, b.abbrechen(n.ref, T0 + 2));
        assertNull(b.einloesen(n.codes.get("cockpit"), T0 + 3));
        assertNull(b.einloesen(n.codes.get("homeassistant"), T0 + 3));
        assertEquals("abgebrochen", b.stand(n.ref, T0 + 4).optString("status"));
        assertEquals(KopplungsBuendel.Entscheid.SCHON_ENTSCHIEDEN, b.abbrechen(n.ref, T0 + 5));
        // auch ein wartendes Bündel vom PC lässt sich abbrechen und danach nicht mehr erlauben
        KopplungsBuendel.Neu p = b.anlegen(wahl("cockpit"), false, T0);
        assertEquals(KopplungsBuendel.Entscheid.OK, b.abbrechen(p.ref, T0 + 1));
        assertEquals(KopplungsBuendel.Entscheid.SCHON_ENTSCHIEDEN, b.entscheiden(p.ref, true, T0 + 2));
        assertFalse(b.stand(p.ref, T0 + 3).has("codes"));
    }

    @Test
    public void nachFuenfFehlversuchenVerfallenAlleCodes() {
        KopplungsBuendel b = new KopplungsBuendel();
        KopplungsBuendel.Neu n = b.anlegen(wahl("handy", "cockpit"), true, T0);
        for (int i = 0; i < KopplungsBuendel.MAX_FEHLVERSUCHE - 1; i++) b.fehlversuch(T0 + i);
        assertNotNull("vier Fehlversuche: noch gültig", b.einloesen(n.codes.get("handy"), T0 + 10));
        b.fehlversuch(T0 + 11);
        assertNull(b.einloesen(n.codes.get("cockpit"), T0 + 12));
        assertEquals("gesperrt", b.stand(n.ref, T0 + 13).optString("status"));
        // ohne offenes Bündel zählt nichts (kein Zustand, keine Ausnahme)
        new KopplungsBuendel().fehlversuch(T0);
    }

    @Test
    public void falscheArtWirdNichtEingeloestUndCodeBleibtGueltig() {
        KopplungsBuendel b = new KopplungsBuendel();
        KopplungsBuendel.Neu n = b.anlegen(wahl("handy", "homeassistant"), true, T0);
        // HA gibt sich als homeassistant aus, fügt aber den Handy-Code ein: abgelehnt, Code bleibt für das Handy
        assertNull(b.einloesen(n.codes.get("handy"), "homeassistant", T0));
        assertEquals("handy", b.einloesen(n.codes.get("handy"), "handy", T0 + 1).art);
        // ohne Art (älteres Cockpit) zählt allein der Code
        assertEquals("homeassistant", b.einloesen(n.codes.get("homeassistant"), "", T0 + 2).art);
    }

    @Test
    public void artKommtAusDemCodeNieVomGeraet() {
        Kopplungen k = kopplungen();
        KopplungsBuendel b = new KopplungsBuendel();
        KopplungsBuendel.Neu n = b.anlegen(wahl("cockpit"), true, T0);
        // das einlösende Gerät kann nichts wählen: der Teil trägt Art und Rechte
        KopplungsBuendel.Teil t = b.einloesen(n.codes.get("cockpit"), T0);
        assertEquals("cockpit", t.art);
        String id = KopplungsBuendel.kopplungAnlegen(k, t, "gibt sich als Handy aus", T0);
        assertEquals("cockpit", k.art(id));
        assertFalse(k.rechte(id).contains(Kopplungen.RECHT_KLIMA));
        assertFalse(k.rechte(id).contains(Kopplungen.RECHT_BESITZER));
    }

    @Test
    public void planerCodeNurFuerCockpitGenauEinmalUndNieNachAbbruch() {
        KopplungsBuendel b = new KopplungsBuendel();
        KopplungsBuendel.Neu n = b.anlegen(wahl("handy", "cockpit"), true, true, T0);
        String[] pc = b.planerCodeHolen(T0 + 1);
        assertEquals(n.ref, pc[0]);
        assertEquals(n.codes.get("cockpit"), pc[1]);
        assertNull(b.planerCodeHolen(T0 + 2));
        // ohne Haken kein Postfach; vom PC erst nach dem Erlauben; Abbruch nimmt ihn weg
        KopplungsBuendel ohne = new KopplungsBuendel();
        ohne.anlegen(wahl("cockpit"), true, false, T0);
        assertNull(ohne.planerCodeHolen(T0));
        KopplungsBuendel pcWeg = new KopplungsBuendel();
        KopplungsBuendel.Neu w = pcWeg.anlegen(wahl("cockpit"), false, true, T0);
        assertNull(pcWeg.planerCodeHolen(T0));
        assertTrue(pcWeg.wartendes(T0).optBoolean("cockpitUeberPlaner"));
        pcWeg.entscheiden(w.ref, true, T0 + 1);
        pcWeg.abbrechen(w.ref, T0 + 2);
        assertNull(pcWeg.planerCodeHolen(T0 + 3));
    }

    @Test
    public void neuesBuendelVerwirftDasAlte() {
        KopplungsBuendel b = new KopplungsBuendel();
        String alt = b.anlegen(wahl("cockpit"), true, T0).codes.get("cockpit");
        KopplungsBuendel.Neu neu = b.anlegen(wahl("cockpit"), true, T0 + 1);
        assertNull(b.einloesen(alt, T0 + 2));
        assertNotEquals(alt, neu.codes.get("cockpit"));
        assertNotNull(b.einloesen(neu.codes.get("cockpit"), T0 + 2));
    }

    @Test
    public void unbekannteArtLeerUndVerboteneRechteWerdenAbgelehnt() {
        KopplungsBuendel b = new KopplungsBuendel();
        assertEquals("leer", b.anlegen(new LinkedHashMap<String, List<String>>(), true, T0).grund);
        assertEquals("art", b.anlegen(wahl("pc"), true, T0).grund);
        assertEquals("art", b.anlegen(wahl("web"), true, T0).grund);
        assertEquals("art", b.anlegen(wahl("dienst"), true, T0).grund);
        for (String verboten : Arrays.asList("besitzer", "aufsperren", "wallbox", "laden", "signal")) {
            Map<String, List<String>> w = new LinkedHashMap<>();
            w.put("handy", Collections.singletonList(verboten));
            assertEquals(verboten, "recht", b.anlegen(w, true, T0).grund);
        }
        Map<String, List<String>> ha = new LinkedHashMap<>();
        ha.put("homeassistant", Collections.singletonList("geraete_steuern"));
        assertEquals("recht", b.anlegen(ha, true, T0).grund);
        Map<String, List<String>> ck = new LinkedHashMap<>();
        ck.put("cockpit", Collections.singletonList("klima"));
        assertEquals("Cockpit trägt kein Klima", "recht", b.anlegen(ck, true, T0).grund);
    }

    @Test
    public void rechtePaketeSparsamUndNieUeberDisplayCode() {
        assertEquals(Kopplungen.HANDY_STANDARD, KopplungsBuendel.standardRechte("handy"));
        assertTrue(KopplungsBuendel.standardRechte("cockpit").isEmpty());
        assertTrue(KopplungsBuendel.standardRechte("homeassistant").isEmpty());
        for (String art : KopplungsBuendel.ARTEN) {
            List<String> e = KopplungsBuendel.erlaubteRechte(art);
            assertFalse(e.contains(Kopplungen.RECHT_BESITZER));
            for (String r : Kopplungen.NUR_DISPLAY_RECHTE) {
                boolean handyStandard = "handy".equals(art) && Kopplungen.HANDY_STANDARD.contains(r);
                assertEquals(art + "/" + r, handyStandard, e.contains(r));
            }
            assertTrue(Kopplungen.rechteDerArt(art).containsAll(e));
        }
    }

    @Test
    public void jedesGeraetEigeneKopplungUndEinzelnTrennbar() {
        Kopplungen k = kopplungen();
        KopplungsBuendel b = new KopplungsBuendel();
        Map<String, List<String>> w = new LinkedHashMap<>();
        w.put("handy", Arrays.asList("push", "web", "route"));   // Klima/Zusperren abgewählt
        w.put("cockpit", Collections.singletonList("tacho"));
        w.put("homeassistant", null);
        KopplungsBuendel.Neu n = b.anlegen(w, true, T0);
        String h = KopplungsBuendel.kopplungAnlegen(k, b.einloesen(n.codes.get("handy"), T0), "Handy", T0);
        String c = KopplungsBuendel.kopplungAnlegen(k, b.einloesen(n.codes.get("cockpit"), T0), "Cockpit", T0);
        String ha = KopplungsBuendel.kopplungAnlegen(k, b.einloesen(n.codes.get("homeassistant"), T0), "HA", T0);
        assertNotNull(h);
        assertNotNull(c);
        assertNotNull(ha);
        assertEquals(3, new java.util.HashSet<>(Arrays.asList(h, c, ha)).size());
        assertEquals("handy", k.art(h));
        assertEquals("cockpit", k.art(c));
        assertEquals("homeassistant", k.art(ha));
        List<String> rh = k.rechte(h);
        assertTrue("erstes Handy wird Besitzer wie beim Display-Code", rh.contains(Kopplungen.RECHT_BESITZER));
        assertFalse(rh.contains(Kopplungen.RECHT_KLIMA));
        assertFalse(rh.contains(Kopplungen.RECHT_ZUSPERREN));
        assertEquals(Collections.singletonList("tacho"), k.rechte(c));
        assertTrue(k.rechte(ha).isEmpty());
        // eines trennen lässt die anderen stehen
        k.widerrufen(c);
        assertNotEquals("cockpit", k.art(c));
        assertEquals("handy", k.art(h));
        assertEquals("homeassistant", k.art(ha));
    }

    @Test
    public void zweitesHandyWirdNieBesitzer() {
        Kopplungen k = kopplungen();
        KopplungsBuendel b = new KopplungsBuendel();
        String h1 = KopplungsBuendel.kopplungAnlegen(k, b.einloesen(b.anlegen(wahl("handy"), true, T0).codes.get("handy"), T0), "A", T0);
        String h2 = KopplungsBuendel.kopplungAnlegen(k, b.einloesen(b.anlegen(wahl("handy"), true, T0).codes.get("handy"), T0), "B", T0);
        assertTrue(k.rechte(h1).contains(Kopplungen.RECHT_BESITZER));
        assertFalse(k.rechte(h2).contains(Kopplungen.RECHT_BESITZER));
        assertTrue(k.rechte(h2).containsAll(Kopplungen.HANDY_STANDARD));
    }

    @Test
    public void protokollOhneCodesUndOhnePruefzahl() throws Exception {
        String q = new String(java.nio.file.Files.readAllBytes(java.nio.file.Paths.get(
                "src/main/java/at/greenchili/surfmate/auth/KopplungsBuendel.java")), "UTF-8");
        int i = q.indexOf("private static void protokoll(");
        String rumpf = q.substring(i, q.indexOf("\n    }", i));
        assertFalse(rumpf.contains("pruefzahl"));
        assertFalse(rumpf.contains("klartext"));
        assertFalse(rumpf.contains("hash"));
    }
}
