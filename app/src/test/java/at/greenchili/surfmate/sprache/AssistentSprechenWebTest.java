package at.greenchili.surfmate.sprache;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/** Reiter „Sprechen“ und Diktat in „Frag Panoptes“: Zustimmung vor dem Senden, reiner Text, kein Schlüssel, ES5. */
public class AssistentSprechenWebTest {

    private static String lies(String pfad) throws Exception {
        File f = new File("src/main/assets/web/" + pfad);
        if (!f.isFile()) f = new File("app/" + f.getPath());
        return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8).replace("\r\n", "\n");
    }

    @Test
    public void reinerTextKeinSchluesselUndEs5() throws Exception {
        String js = lies("shared/assistent-sprechen.js");
        for (String v : new String[]{"innerHTML", "insertAdjacentHTML", "document.write", "eval(", "localStorage", "sessionStorage",
                "apiKey", "MediaRecorder", "=> ", "\nlet ", "\nconst ", "async "}) assertFalse(v, js.contains(v));
    }

    @Test
    public void freigabeNurNachRueckfrage() throws Exception {
        String js = lies("shared/assistent-sprechen.js");
        // Genau zwei Stellen senden eine Freigabe, beide im „Ja“ einer Rückfrage
        assertEquals(3, js.split("freigabe: ", -1).length - 1);   // KI, MiniMax (Sprache) und MiniMax (KI)
        int ki = js.indexOf("rueckfrage(t('frei_frage'"), mm = js.indexOf("rueckfrage(t('minimax_frage'");
        assertTrue(ki > 0 && js.indexOf("{ an: true, freigabe: s.ziel }") > ki);
        assertTrue(mm > 0 && js.indexOf("stt: 'minimax', tts: 'minimax', freigabe: f") > mm);
        // Ohne Tipp geht das Mikrofon nicht auf
        assertEquals("nur in diktieren()", 2, js.split("aufnehmen\\(\\)", -1).length - 1);
    }

    @Test
    public void vorschlagImBrowserNurAlsTippUndEinmal() throws Exception {
        String js = lies("shared/assistent-sprechen.js");
        String k = js.substring(js.indexOf("function vorschlagKarte("), js.indexOf("function boot()"));
        assertTrue(k.contains("v.schutz !== 'tipp' || a.methode !== 'POST'"));
        assertTrue(k.contains("if (erledigt) return;"));
        assertTrue(k.contains("koerper.agent_marke = v.marke;") && k.contains("koerper.bestaetigt = true;"));
        assertFalse(k.contains("diktieren"));
    }

    @Test
    public void diktatNurMitFreigegebenerErkennung() throws Exception {
        String js = lies("shared/genai.js"), sp = lies("shared/assistent-sprechen.js");
        assertTrue(sp.contains("diktatBereit: function () { return amAuto && !!(cloud && cloud.befehle && cloud.sttBereit); }"));
        assertTrue("Live-Sprache geht vor", js.contains("&& !this.status.nativeRealtimeAudioAvailable"));
        String html = lies("local/assistant.html");
        assertTrue(html.contains("id: 'sprechen'") && html.contains("id=\"assistentSprechen\"") && html.contains("PanoptesSprechen.start();"));
    }
}
