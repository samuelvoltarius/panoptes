package at.greenchili.surfmate.webcam;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 0.1.43.30 USB-Webcam (UVC): liest die rohen USB-Deskriptoren einer Kamera (wie {@code UsbDeviceConnection
 * .getRawDescriptors()} sie liefert: Geräte-Deskriptor, danach die aktive Konfiguration) und zieht heraus, was Panoptes
 * zum Öffnen braucht. Eigenbau nach der öffentlichen USB-Video-Class-Spezifikation (UVC 1.0/1.1/1.5), ohne fremden Code.
 *
 * <p>Rein: keine Android-Klassen, im Unit-Test mit gebauten Deskriptoren prüfbar. Unbekannte oder kaputte Deskriptoren
 * beenden das Lesen ruhig (es bleibt, was bis dahin gelesen war); eine Länge 0 oder über das Ende hinaus bricht ab.
 *
 * <p>Gelesen werden nur Formate, die Panoptes ohne eigenen Dekoder weiterreichen kann: MJPEG (Bild ist schon JPEG) und
 * unkomprimiert YUY2 (wird im App-Prozess zu JPEG). H.264-/Frame-based-Formate bleiben unbeachtet.
 */
public final class UvcBeschreibung {

    public static final int KLASSE_VIDEO = 0x0E, UNTERKLASSE_VC = 0x01, UNTERKLASSE_VS = 0x02;
    static final int TYP_KONFIG = 0x02, TYP_INTERFACE = 0x04, TYP_ENDPUNKT = 0x05, TYP_CS_INTERFACE = 0x24,
            TYP_SS_BEGLEITER = 0x30;
    static final int VC_HEADER = 0x01;
    static final int VS_FORMAT_UNKOMPRIMIERT = 0x04, VS_FRAME_UNKOMPRIMIERT = 0x05, VS_FORMAT_MJPEG = 0x06,
            VS_FRAME_MJPEG = 0x07;

    public enum Format { MJPEG, YUY2 }

    /** Eine Bildgröße eines Formats, Intervalle in 100 ns (UVC-Einheit). */
    public static final class Bildgroesse {
        public final Format format;
        public final int formatIndex, frameIndex, breite, hoehe;
        public final long standardIntervall, maxBildBytes;
        /** Diskrete Intervalle; leer, wenn kontinuierlich (dann min/max/schritt). */
        public final long[] intervalle;
        public final long minIntervall, maxIntervall, schrittIntervall;

        Bildgroesse(Format format, int formatIndex, int frameIndex, int breite, int hoehe, long standardIntervall,
                    long maxBildBytes, long[] intervalle, long min, long max, long schritt) {
            this.format = format;
            this.formatIndex = formatIndex;
            this.frameIndex = frameIndex;
            this.breite = breite;
            this.hoehe = hoehe;
            this.standardIntervall = standardIntervall;
            this.maxBildBytes = maxBildBytes;
            this.intervalle = intervalle;
            this.minIntervall = min;
            this.maxIntervall = max;
            this.schrittIntervall = schritt;
        }

        public boolean kontinuierlich() { return intervalle.length == 0; }

        @Override public String toString() { return format + " " + breite + "x" + hoehe; }
    }

    /** Eine Alternativ-Einstellung des Streaming-Interfaces mit IN-Endpunkt. */
    public static final class Alternative {
        public final int alt, endpunkt;
        public final boolean isochron;
        /** Nutzbare Bytes je (Mikro-)Rahmen: HS isochron inkl. Zusatz-Transaktionen, SS über den Begleiter. */
        public final int paketBytes;
        /** Roh-wMaxPacketSize ohne Multiplikator (für den isochronen URB-Puffer je Paket). */
        public final int rohPaketBytes;

        Alternative(int alt, int endpunkt, boolean isochron, int paketBytes, int rohPaketBytes) {
            this.alt = alt;
            this.endpunkt = endpunkt;
            this.isochron = isochron;
            this.paketBytes = paketBytes;
            this.rohPaketBytes = rohPaketBytes;
        }
    }

    public int vcInterface = -1, vsInterface = -1, bcdUvc;
    final List<Bildgroesse> groessen = new ArrayList<>();
    final List<Alternative> alternativen = new ArrayList<>();

    public List<Bildgroesse> groessen() { return Collections.unmodifiableList(groessen); }

    public List<Alternative> alternativen() { return Collections.unmodifiableList(alternativen); }

    /** Brauchbar = Streaming-Interface mit mindestens einer lesbaren Größe und einem IN-Endpunkt. */
    public boolean brauchbar() { return vsInterface >= 0 && !groessen.isEmpty() && !alternativen.isEmpty(); }

    private UvcBeschreibung() {}

    /** Liest die rohen Deskriptoren; null, wenn kein Video-Interface darin steckt. */
    public static UvcBeschreibung lesen(byte[] roh) {
        if (roh == null || roh.length < 2) return null;
        UvcBeschreibung b = new UvcBeschreibung();
        int ifNummer = -1, ifAlt = -1, ifKlasse = -1, ifUnter = -1;
        Format aktFormat = null;
        int aktFormatIndex = -1;
        boolean ersterVs = true;
        Alternative letzte = null;   // für den SuperSpeed-Begleiter direkt danach
        int i = 0;
        while (i + 2 <= roh.length) {
            int len = u8(roh, i), typ = u8(roh, i + 1);
            if (len < 2 || i + len > roh.length) break;
            if (typ == TYP_INTERFACE && len >= 9) {
                ifNummer = u8(roh, i + 2);
                ifAlt = u8(roh, i + 3);
                ifKlasse = u8(roh, i + 5);
                ifUnter = u8(roh, i + 6);
                letzte = null;
                if (ifKlasse == KLASSE_VIDEO && ifUnter == UNTERKLASSE_VC && b.vcInterface < 0) b.vcInterface = ifNummer;
                if (ifKlasse == KLASSE_VIDEO && ifUnter == UNTERKLASSE_VS && ersterVs) {
                    b.vsInterface = ifNummer;
                    ersterVs = false;
                }
            } else if (typ == TYP_CS_INTERFACE && len >= 3 && ifKlasse == KLASSE_VIDEO) {
                int unter = u8(roh, i + 2);
                if (ifUnter == UNTERKLASSE_VC && unter == VC_HEADER && len >= 5 && b.bcdUvc == 0) {
                    b.bcdUvc = u16(roh, i + 3);
                } else if (ifUnter == UNTERKLASSE_VS && ifNummer == b.vsInterface) {
                    if (unter == VS_FORMAT_MJPEG && len >= 4) {
                        aktFormat = Format.MJPEG;
                        aktFormatIndex = u8(roh, i + 3);
                    } else if (unter == VS_FORMAT_UNKOMPRIMIERT && len >= 21) {
                        aktFormat = istYuy2(roh, i + 5) ? Format.YUY2 : null;
                        aktFormatIndex = u8(roh, i + 3);
                    } else if (unter == 0x0A || unter == 0x0C || unter == 0x10 || unter == 0x12) {
                        // anderes Format (MPEG2-TS, DV, frame-based z. B. H.264, stream-based): Frames überspringen
                        aktFormat = null;
                    } else if ((unter == VS_FRAME_MJPEG && aktFormat == Format.MJPEG)
                            || (unter == VS_FRAME_UNKOMPRIMIERT && aktFormat == Format.YUY2)) {
                        Bildgroesse g = frame(roh, i, len, aktFormat, aktFormatIndex);
                        if (g != null) b.groessen.add(g);
                    }
                }
            } else if (typ == TYP_ENDPUNKT && len >= 7 && ifKlasse == KLASSE_VIDEO && ifUnter == UNTERKLASSE_VS
                    && ifNummer == b.vsInterface) {
                int adr = u8(roh, i + 2), attr = u8(roh, i + 3) & 0x03, w = u16(roh, i + 4);
                if ((adr & 0x80) != 0 && (attr == 1 || attr == 2)) {
                    boolean iso = attr == 1;
                    int roh11 = w & 0x7FF;
                    int bytes = iso ? roh11 * (1 + ((w >> 11) & 0x3)) : roh11;
                    letzte = new Alternative(ifAlt, adr, iso, bytes, roh11);
                    b.alternativen.add(letzte);
                }
            } else if (typ == TYP_SS_BEGLEITER && len >= 6 && letzte != null && letzte.isochron) {
                int proIntervall = u16(roh, i + 4);
                if (proIntervall > 0) {
                    Alternative ss = new Alternative(letzte.alt, letzte.endpunkt, true, proIntervall, letzte.rohPaketBytes);
                    b.alternativen.set(b.alternativen.size() - 1, ss);
                }
                letzte = null;
            }
            i += len;
        }
        return b.vsInterface >= 0 ? b : null;
    }

    private static Bildgroesse frame(byte[] r, int i, int len, Format f, int formatIndex) {
        if (len < 26) return null;
        int frameIndex = u8(r, i + 3);
        int breite = u16(r, i + 5), hoehe = u16(r, i + 7);
        long maxBytes = u32(r, i + 17);
        long standard = u32(r, i + 21);
        int typ = u8(r, i + 25);
        if (breite <= 0 || hoehe <= 0) return null;
        if (typ == 0) {
            if (len < 26 + 12) return null;
            long min = u32(r, i + 26), max = u32(r, i + 30), schritt = u32(r, i + 34);
            return new Bildgroesse(f, formatIndex, frameIndex, breite, hoehe, standard, maxBytes, new long[0], min, max,
                    schritt);
        }
        int n = Math.min(typ, (len - 26) / 4);
        if (n <= 0) return null;
        long[] iv = new long[n];
        for (int k = 0; k < n; k++) iv[k] = u32(r, i + 26 + 4 * k);
        return new Bildgroesse(f, formatIndex, frameIndex, breite, hoehe, standard, maxBytes, iv, 0, 0, 0);
    }

    private static boolean istYuy2(byte[] r, int o) {
        return r[o] == 'Y' && r[o + 1] == 'U' && r[o + 2] == 'Y' && r[o + 3] == '2';
    }

    static int u8(byte[] r, int o) { return r[o] & 0xFF; }

    static int u16(byte[] r, int o) { return (r[o] & 0xFF) | ((r[o + 1] & 0xFF) << 8); }

    static long u32(byte[] r, int o) {
        return (r[o] & 0xFFL) | ((r[o + 1] & 0xFFL) << 8) | ((r[o + 2] & 0xFFL) << 16) | ((r[o + 3] & 0xFFL) << 24);
    }

    /**
     * Ist das ein Video-Gerät? Geräteklasse 0x0E, oder irgendein Interface der Klasse 0x0E (zusammengesetzte Geräte mit
     * Interface-Association, Geräteklasse 0xEF). Für die Erkennung beim Anstecken, ohne das Gerät zu öffnen.
     */
    public static boolean istVideoGeraet(int geraeteKlasse, int[] interfaceKlassen) {
        if (geraeteKlasse == KLASSE_VIDEO) return true;
        if (interfaceKlassen == null) return false;
        for (int k : interfaceKlassen) if (k == KLASSE_VIDEO) return true;
        return false;
    }
}
