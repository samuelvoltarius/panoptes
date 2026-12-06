package at.greenchili.surfmate.sprache.cloud;

/**
 * Sprachausgabe bei einem Cloud-Anbieter mit eigenem Schlüssel (BYOK). Das Auto hat keine Android-TTS-Engine, darum
 * erzeugt der Anbieter den Ton, und die App spielt ihn selbst ab ({@code SprachAusgabe}).
 */
public interface TtsAnbieter {

    /** @return Ton als 16-Bit PCM mono */
    Ton sprechen(String text, String sprache) throws SprachCloudFehler;
}
