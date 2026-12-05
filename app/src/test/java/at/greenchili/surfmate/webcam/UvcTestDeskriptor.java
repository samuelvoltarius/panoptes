package at.greenchili.surfmate.webcam;

import java.io.ByteArrayOutputStream;

/** Baut synthetische UVC-Deskriptoren (Aufbau nach der öffentlichen UVC-Spezifikation) für die Tests. */
final class UvcTestDeskriptor {

    private final ByteArrayOutputStream o = new ByteArrayOutputStream();

    UvcTestDeskriptor b(int... bytes) {
        for (int x : bytes) o.write(x & 0xFF);
        return this;
    }

    UvcTestDeskriptor geraet() {
        return b(18, 0x01, 0x00, 0x02, 0xEF, 0x02, 0x01, 64, 0x6D, 0x04, 0x25, 0x08, 0x10, 0x00, 1, 2, 3, 1);
    }

    UvcTestDeskriptor konfig() { return b(9, 0x02, 0, 0, 2, 1, 0, 0x80, 250); }

    UvcTestDeskriptor iad() { return b(8, 0x0B, 0, 2, 0x0E, 0x03, 0x00, 2); }

    UvcTestDeskriptor iface(int nr, int alt, int endpunkte, int unterklasse) {
        return b(9, 0x04, nr, alt, endpunkte, 0x0E, unterklasse, 0, 0);
    }

    UvcTestDeskriptor vcHeader(int bcd) { return b(13, 0x24, 0x01, bcd & 0xFF, bcd >> 8, 0x4D, 0, 0, 0, 0, 0, 1, 1); }

    UvcTestDeskriptor vsInputHeader() { return b(14, 0x24, 0x01, 2, 0, 0, 0x81, 0, 1, 0, 0, 0, 1, 0); }

    UvcTestDeskriptor mjpegFormat(int index, int frames) { return b(11, 0x24, 0x06, index, frames, 0, 1, 0, 0, 0, 0); }

    UvcTestDeskriptor yuy2Format(int index, int frames) {
        return b(27, 0x24, 0x04, index, frames, 'Y', 'U', 'Y', '2', 0x00, 0x00, 0x10, 0x00, 0x80, 0x00, 0x00, 0xAA,
                0x00, 0x38, 0x9B, 0x71, 16, 1, 0, 0, 0, 0);
    }

    UvcTestDeskriptor h264Format(int index) {
        return b(28, 0x24, 0x10, index, 1, 'H', '2', '6', '4', 0x00, 0x00, 0x10, 0x00, 0x80, 0x00, 0x00, 0xAA, 0x00,
                0x38, 0x9B, 0x71, 16, 1, 0, 0, 0, 0, 1);
    }

    /** Frame mit diskreten Intervallen (100 ns). typ 0x07 MJPEG, 0x05 unkomprimiert, 0x11 frame-based. */
    UvcTestDeskriptor frame(int typ, int index, int w, int h, long maxBytes, long... intervalle) {
        int len = 26 + 4 * intervalle.length;
        b(len, 0x24, typ, index, 0);
        b(w & 0xFF, w >> 8, h & 0xFF, h >> 8);
        u32(1000).u32(100000000).u32(maxBytes).u32(intervalle[0]);
        b(intervalle.length);
        for (long iv : intervalle) u32(iv);
        return this;
    }

    UvcTestDeskriptor frameKontinuierlich(int typ, int index, int w, int h, long min, long max, long schritt) {
        b(38, 0x24, typ, index, 0);
        b(w & 0xFF, w >> 8, h & 0xFF, h >> 8);
        u32(1000).u32(100000000).u32((long) w * h * 2).u32(min);
        b(0);
        return u32(min).u32(max).u32(schritt);
    }

    UvcTestDeskriptor endpunkt(int adr, int attr, int wMax) { return b(7, 0x05, adr, attr, wMax & 0xFF, wMax >> 8, 1); }

    UvcTestDeskriptor ssBegleiter(int proIntervall) { return b(6, 0x30, 0, 0, proIntervall & 0xFF, proIntervall >> 8); }

    UvcTestDeskriptor u32(long v) { return b((int) v, (int) (v >> 8), (int) (v >> 16), (int) (v >> 24)); }

    byte[] bytes() { return o.toByteArray(); }

    /** Typische Webcam: UVC 1.1, MJPEG 640×480 + 1280×720, YUY2 640×480, H.264, zwei isochrone Alternativen. */
    static byte[] typisch() {
        return new UvcTestDeskriptor().geraet().konfig().iad()
                .iface(0, 0, 1, 1).vcHeader(0x0110).endpunkt(0x83, 0x03, 16)
                .iface(1, 0, 0, 2).vsInputHeader()
                .mjpegFormat(1, 2)
                .frame(0x07, 1, 640, 480, 614400, 333333, 666666, 1000000)
                .frame(0x07, 2, 1280, 720, 1843200, 333333, 666666)
                .yuy2Format(2, 1)
                .frame(0x05, 1, 640, 480, 614400, 333333, 2000000)
                .h264Format(3)
                .frame(0x11, 1, 1920, 1080, 0, 333333)
                .iface(1, 1, 1, 2).endpunkt(0x81, 0x05, 0x0200)
                .iface(1, 2, 1, 2).endpunkt(0x81, 0x05, 0x1400)
                .bytes();
    }
}
