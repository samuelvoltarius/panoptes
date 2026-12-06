package at.greenchili.surfmate.sprache.cloud;

/**
 * Spracherkennung bei einem Cloud-Anbieter mit eigenem Schlüssel (BYOK). Läuft nur im Kern, der den Schlüssel hält.
 * Der Ton verlässt das Auto nur, wenn der Nutzer diesen Anbieter samt Datenstandort freigegeben hat
 * ({@link SprachCloudConfig#sttBereit()}).
 */
public interface SttAnbieter {

    /**
     * @param pcm16k 16-Bit PCM mono, 16 kHz
     * @param sprache zweistelliger Code (de, en, fr, it, nl)
     * @return erkannter Text (kann leer sein)
     */
    String erkennen(byte[] pcm16k, String sprache) throws SprachCloudFehler;
}
