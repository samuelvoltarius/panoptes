package at.greenchili.surfmate.sprache.cloud;

/** Rohton: 16-Bit PCM, mono, little-endian, mit Abtastrate. Rein, ohne Android. */
public final class Ton {

    public final byte[] pcm;
    public final int rate;

    public Ton(byte[] pcm, int rate) {
        this.pcm = pcm == null ? new byte[0] : pcm;
        this.rate = rate;
    }

    /** Dauer in Millisekunden. */
    public long dauerMs() {
        return rate <= 0 ? 0 : (pcm.length / 2) * 1000L / rate;
    }
}
