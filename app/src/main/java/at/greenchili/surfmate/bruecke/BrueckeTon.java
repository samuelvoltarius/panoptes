package at.greenchili.surfmate.bruecke;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * 0.1.43.30 (Handy-App komplett, 05.12.): Ton aus dem Innenraum (Kabinen-Mikrofon) zum Live-Bild über die Brücke.
 *
 * <ul>
 *   <li>Nur zusammen mit LIVE ({@code "ton":true}), nur auf Anforderung, eine Sitzung je Auto.</li>
 *   <li>Nur wenn am Auto „Innenraum mithören“ ({@code remoteCommunication.listenerEnabled}, Standard AUS) an ist, kein
 *       Not-Aus gilt, das Auto an ist und niemand sonst mithört. Sonst läuft das Bild ohne Ton weiter und der Kopf sagt
 *       ehrlich, warum ({@code tonGrund}).</li>
 *   <li>Sparsam: das Mikrofon liefert 48 kHz, über die Brücke gehen 8 kHz mono, 16 Bit (etwa 1 MB pro Minute), in
 *       Stücken zu 100 ms. Ton zählt gegen dieselbe Tagesgrenze wie das Bild; bei vollem Sendepuffer wird Ton verworfen.</li>
 *   <li>Jeder Start steht im Befehls-Log.</li>
 * </ul>
 */
public final class BrueckeTon {

    /** Rate des Kabinen-Mikrofons (CabinAudioCaptureService) und über die Brücke. */
    static final int RATE_EIN = 48_000, RATE_AUS = 8_000, FAKTOR = RATE_EIN / RATE_AUS;
    /** 100 ms bei 8 kHz, 16 Bit. */
    static final int STUECK_BYTES = RATE_AUS / 10 * 2;
    /** Kennbyte vor jeder Nachricht, wenn Bild und Ton gemischt laufen. */
    static final byte ART_BILD = 0x01, ART_TON = 0x02;

    /** Gründe im Kopf ({@code tonGrund}). */
    static final String GRUND_AUS = "ton_aus", GRUND_BELEGT = "ton_belegt", GRUND_AUTO_AUS = "ton_auto_aus",
            GRUND_NOTAUS = "ton_notaus", GRUND_NICHT_BEREIT = "ton_nicht_bereit";

    /** Mikrofon im Auto (im Test ersetzt). */
    interface Mikro {
        /** null = bereit, sonst ein Grund aus {@link #GRUND_AUS} usw. */
        String bereit();
        void starten(String token);
        void stoppen(String token);
    }

    static volatile Mikro mikro = new Echt();

    private static final AtomicReference<Abnehmer> AKTIV = new AtomicReference<>();

    private BrueckeTon() {}

    /** Hört gerade ein Handy über die Brücke mit? (Die Kabinen-Seite am Auto lehnt dann ab.) */
    public static boolean aktiv() {
        return AKTIV.get() != null;
    }

    /** PCM 48 kHz mono s16le vom Mikrofon-Dienst (AacIngestServer), neben dem Web-Mithören. */
    public static void offerPcm(byte[] daten, int von, int laenge) {
        Abnehmer a = AKTIV.get();
        if (a != null) a.rein(daten, von, laenge);
    }

    /** Anmelden; null = schon belegt. */
    static Abnehmer anmelden(Consumer<byte[]> aus) {
        Abnehmer a = new Abnehmer(aus);
        return AKTIV.compareAndSet(null, a) ? a : null;
    }

    static void abmelden(Abnehmer a) {
        AKTIV.compareAndSet(a, null);
    }

    /** Nur für Tests. */
    static void freigeben() {
        AKTIV.set(null);
    }

    /** Nimmt 48-kHz-PCM, mittelt je 6 Werte (einfacher Tiefpass) und gibt 100-ms-Stücke zu 8 kHz aus. */
    static final class Abnehmer {
        final String token = UUID.randomUUID().toString();
        private final Consumer<byte[]> aus;
        private final byte[] puffer = new byte[STUECK_BYTES];
        private int fuellung;
        private int summe, anzahl;
        /** Ein ungerades Byte vom letzten Aufruf (Rahmen sollten gerade sein, sicher ist sicher). */
        private int halb = -1;

        Abnehmer(Consumer<byte[]> aus) {
            this.aus = aus;
        }

        synchronized void rein(byte[] d, int von, int laenge) {
            if (d == null || laenge <= 0 || von < 0 || von + laenge > d.length) return;
            int i = von, ende = von + laenge;
            while (i < ende) {
                int lo, hi;
                if (halb >= 0) {
                    lo = halb;
                    hi = d[i++];
                    halb = -1;
                } else if (i + 1 < ende) {
                    lo = d[i++] & 0xff;
                    hi = d[i++];
                } else {
                    halb = d[i++] & 0xff;
                    break;
                }
                summe += (short) ((hi << 8) | lo);
                if (++anzahl == FAKTOR) {
                    int w = summe / FAKTOR;
                    summe = 0;
                    anzahl = 0;
                    puffer[fuellung++] = (byte) w;
                    puffer[fuellung++] = (byte) (w >> 8);
                    if (fuellung == STUECK_BYTES) {
                        fuellung = 0;
                        aus.accept(puffer.clone());
                    }
                }
            }
        }
    }

    // ------------------------------------------------------------------ Daemon

    static final class Echt implements Mikro {
        public String bereit() {
            try {
                at.greenchili.surfmate.communication.RemoteCommunicationSettings.Snapshot s =
                        at.greenchili.surfmate.communication.RemoteCommunicationSettings.load();
                boolean autoAus = at.greenchili.surfmate.communication.VehicleCommunicationSafety.isCarKnownOff();
                at.greenchili.surfmate.communication.RemoteCommunicationAvailability.Result r =
                        at.greenchili.surfmate.communication.RemoteCommunicationAvailability.listener(autoAus, s,
                                at.greenchili.surfmate.server.CabinAudioWebSocket.isBusy());
                if (r.ready) return null;
                if (autoAus) return GRUND_AUTO_AUS;
                if (s.emergencyDisabled) return GRUND_NOTAUS;
                if (!s.listenerEnabled) return GRUND_AUS;
                if ("listener_busy".equals(r.code)) return GRUND_BELEGT;
                return GRUND_NICHT_BEREIT;
            } catch (Throwable t) {
                return GRUND_NICHT_BEREIT;
            }
        }

        public void starten(String token) {
            at.greenchili.surfmate.communication.CabinAudioController.start(token);
        }

        public void stoppen(String token) {
            at.greenchili.surfmate.communication.CabinAudioController.stop(token);
        }
    }
}
