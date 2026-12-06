package at.greenchili.surfmate.sprache.cloud;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.json.JSONObject;
import org.junit.Test;

/** Modell-Listen: Zweck nach ID, Abschaltdaten laut OpenAI-Doku, MiniMax-Stimmen, Fehlercode. */
public class ModellListeTest {

    @Test
    public void zweckNachId() {
        assertEquals(ModellListe.STT, ModellListe.openaiZweck("gpt-transcribe"));
        assertEquals(ModellListe.STT, ModellListe.openaiZweck("whisper-1"));
        assertEquals(ModellListe.TTS, ModellListe.openaiZweck("gpt-4o-mini-tts"));
        assertEquals(ModellListe.TTS, ModellListe.openaiZweck("gpt-realtime-2.1-mini"));
        assertEquals(ModellListe.CHAT, ModellListe.openaiZweck("gpt-4.1-mini"));
        assertEquals(ModellListe.CHAT, ModellListe.openaiZweck("o4-mini"));
        assertNull(ModellListe.openaiZweck("text-embedding-3-small"));
        assertNull(ModellListe.openaiZweck("gpt-image-1"));
        assertNull(ModellListe.openaiZweck("gpt-4o-audio-preview"));
    }

    @Test
    public void abschaltungAuchFuerDatumsVarianten() {
        assertEquals("2027-01-06", ModellListe.abschaltung("gpt-4o-mini-tts-2025-12-15", null));
        assertEquals("2027-02-26", ModellListe.abschaltung("gpt-4o-mini-transcribe", null));
        assertEquals("2027-03-01", ModellListe.abschaltung("x", "2027-03-01"));
        assertNull(ModellListe.abschaltung("gpt-transcribe", null));
    }

    @Test
    public void minimaxStimmenUndFehler() throws Exception {
        assertNull(ModellListe.minimaxStimmen(new JSONObject("{\"base_resp\":{\"status_code\":1004}}")));
        assertEquals(0, ModellListe.minimaxStimmen(new JSONObject("{\"base_resp\":{\"status_code\":0}}")).length());
        assertTrue(ModellListe.MINIMAX_TTS.contains("speech-2.8-hd"));
        assertEquals("asr-1.0", ModellListe.MINIMAX_STT.get(0));
    }
}
