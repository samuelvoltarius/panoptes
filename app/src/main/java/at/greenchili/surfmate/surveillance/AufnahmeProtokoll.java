package at.greenchili.surfmate.surveillance;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.zip.CRC32;

/**
 * Begleitprotokoll einer laufenden Aufnahme (0.1.43.51): je geschriebenem Bild/Ton nur Art, Größe und Zeit
 * (rund 17 Byte), dazu einmal die Codec-Köpfe. Der Android-Muxer schreibt sein Inhaltsverzeichnis erst ganz am
 * Ende; bricht die Aufnahme vorher ab, baut {@link Mp4Rettung} es aus diesem Protokoll nach.
 *
 * <p>Die Aufnahme darf davon nichts merken: {@link #bild}/{@link #ton} schreiben nur in den Arbeitsspeicher,
 * ein eigener Faden trägt einmal je Sekunde nach. Er schreibt auf den internen Speicher (nicht auf die Karte),
 * darum bremst eine träge Karte ihn nicht und er sie nicht. Jeder Fehler verwirft das Protokoll, nie die Aufnahme.
 *
 * <p>Die Idee (Protokoll neben dem Video, Ton über Prüfsumme wiederfinden) stammt aus OverDrive
 * (SegmentJournal/SegmentRecovery, #1826 und #1997, MIT, siehe THIRD_PARTY_NOTICES.md).
 */
final class AufnahmeProtokoll {

    static final String ENDUNG = ".prot";
    static final int MAGIC = 0x50415031;   // "PAP1"
    static final int ART_BILD = 0, ART_TON = 1;
    private static final int KEYFRAME = 1;
    private static final int MAX_PUFFER = 1024 * 1024;
    private static final int MAX_SAMPLE = 8 * 1024 * 1024;
    private static final long TAKT_MS = 1_000L;

    /** Alles Feste einer Aufnahme. Kein Ort und kein Kennzeichen, nur Technik. */
    static final class Kopf {
        String tmpPfad;
        int pid;
        long pidStart;       // Startzeit des Prozesses in Kernel-Takten, 0 = unbekannt
        String bootId = "";
        String mime;
        int breite, hoehe;
        byte[] csd0, csd1;
        int abtastrate, kanaele, bitrate;
        byte[] tonCsd;       // null = keine Tonspur

        boolean hatTon() { return tonCsd != null; }
    }

    static final class Eintrag {
        final int art;
        final boolean key;
        final int groesse;
        final long ptsUs;
        final int crc;

        Eintrag(int art, boolean key, int groesse, long ptsUs, int crc) {
            this.art = art; this.key = key; this.groesse = groesse; this.ptsUs = ptsUs; this.crc = crc;
        }
    }

    static final class Inhalt {
        Kopf kopf;
        final List<Eintrag> bilder = new ArrayList<>();
        final List<Eintrag> toene = new ArrayList<>();
    }

    /** Offene Protokolle dieses Prozesses, Schlüssel = Pfad der Protokolldatei. */
    private static final Map<String, AufnahmeProtokoll> OFFEN = new ConcurrentHashMap<>();
    private static final AtomicLong NUMMER = new AtomicLong();
    private static final Object FADEN_SPERRE = new Object();
    private static Thread faden;

    private final File datei;
    private final Kopf kopf;
    private final CRC32 crc = new CRC32();
    private ByteArrayOutputStream puffer = new ByteArrayOutputStream(8 * 1024);   // Sperre: this
    private DataOutputStream ziel = new DataOutputStream(puffer);
    private boolean zu;                                                           // Sperre: this
    /** Nur ein Faden schreibt oder löscht zugleich; nie zusammen mit {@code this} beim Dateizugriff. */
    private final Object dateiSperre = new Object();
    private FileOutputStream aus;
    private boolean geloescht;

    private AufnahmeProtokoll(File datei, Kopf kopf) {
        this.datei = datei;
        this.kopf = kopf;
    }

    /** Beginnt ein Protokoll ohne Dateizugriff im aufrufenden Faden. null, wenn die Angaben nicht reichen. */
    static AufnahmeProtokoll beginnen(File ordner, Kopf k) {
        try {
            if (ordner == null || k == null || k.tmpPfad == null || k.mime == null || k.csd0 == null) return null;
            File f = new File(ordner, System.currentTimeMillis() + "_" + k.pid + "_" + NUMMER.incrementAndGet() + ENDUNG);
            AufnahmeProtokoll p = new AufnahmeProtokoll(f, k);
            kopfSchreiben(p.ziel, k);
            OFFEN.put(f.getPath(), p);
            fadenSichern();
            return p;
        } catch (Throwable t) {
            return null;
        }
    }

    static boolean istOffen(File protokoll) { return OFFEN.containsKey(protokoll.getPath()); }

    /** Schreibt dieser Prozess gerade in diese Zwischendatei (oder schließt er sie noch ab)? */
    static boolean schreibtGerade(String tmpPfad) {
        for (AufnahmeProtokoll p : OFFEN.values()) if (p.kopf.tmpPfad.equals(tmpPfad)) return true;
        return false;
    }

    void bild(int flags, int groesse, long ptsUs) {
        if ((flags & 2) != 0) return;   // Codec-Kopf, kommt nicht in den Datenteil
        eintragen(ART_BILD, flags, groesse, ptsUs, 0);
    }

    void ton(int flags, ByteBuffer daten, int ab, int groesse, long ptsUs) {
        if (!kopf.hatTon()) return;
        int summe;
        try {
            ByteBuffer d = daten.duplicate();
            d.limit(ab + groesse);
            d.position(ab);
            synchronized (crc) {
                crc.reset();
                crc.update(d);
                summe = (int) crc.getValue();
            }
        } catch (Throwable t) {
            return;   // dieser Ton fehlt später, das Bild nicht
        }
        eintragen(ART_TON, flags, groesse, ptsUs, summe);
    }

    private synchronized void eintragen(int art, int flags, int groesse, long ptsUs, int summe) {
        if (zu) return;
        try {
            if (puffer.size() > MAX_PUFFER) { zu = true; return; }   // Schreibfaden hängt: bis hierher gilt es
            ziel.writeByte((art << 1) | ((flags & KEYFRAME) != 0 ? 1 : 0));
            ziel.writeInt(groesse);
            ziel.writeLong(ptsUs);
            if (art == ART_TON) ziel.writeInt(summe);
        } catch (Throwable t) {
            zu = true;
        }
    }

    /** Puffer in die Datei bringen (nur Hintergrund oder Abschluss, nie der Aufnahmefaden). */
    void nachtragen() {
        synchronized (dateiSperre) {
            if (geloescht) return;
            byte[] b;
            synchronized (this) {
                if (puffer.size() == 0) return;
                b = puffer.toByteArray();
                puffer.reset();
            }
            try {
                if (aus == null) {
                    File o = datei.getParentFile();
                    if (o != null && !o.isDirectory()) o.mkdirs();
                    aus = new FileOutputStream(datei, true);
                }
                aus.write(b);
            } catch (Throwable t) {
                // Ein Loch im Protokoll wäre schlimmer als ein kurzes: ab hier nichts mehr aufnehmen.
                synchronized (this) { zu = true; puffer.reset(); }
            }
        }
    }

    /** Aufnahme ist NICHT heil: Protokoll fertig schreiben und zur Rettung freigeben. */
    void freigeben() {
        nachtragen();
        synchronized (this) { zu = true; }
        synchronized (dateiSperre) { schliessen(); }
        OFFEN.remove(datei.getPath());
    }

    /** Aufnahme ist heil fertig (oder leer): Protokoll wird nicht mehr gebraucht. */
    void loeschen() {
        synchronized (this) { zu = true; puffer.reset(); }
        synchronized (dateiSperre) {
            geloescht = true;
            schliessen();
            try { datei.delete(); } catch (Throwable ignored) { }
        }
        OFFEN.remove(datei.getPath());
    }

    File datei() { return datei; }

    private void schliessen() {
        if (aus == null) return;
        try { aus.close(); } catch (Throwable ignored) { }
        aus = null;
    }

    private static void fadenSichern() {
        synchronized (FADEN_SPERRE) {
            if (faden != null) return;
            Thread t = new Thread(() -> {
                while (true) {
                    try { Thread.sleep(TAKT_MS); } catch (InterruptedException ignored) { }
                    for (AufnahmeProtokoll p : OFFEN.values()) p.nachtragen();
                    synchronized (FADEN_SPERRE) {
                        if (OFFEN.isEmpty()) { faden = null; return; }   // keine Aufnahme: kein Takt
                    }
                }
            }, "AufnahmeProtokoll");
            t.setDaemon(true);
            t.start();
            faden = t;
        }
    }

    // ---------------------------------------------------------------- Format

    static void kopfSchreiben(DataOutputStream o, Kopf k) throws IOException {
        o.writeInt(MAGIC);
        o.writeUTF(k.tmpPfad);
        o.writeInt(k.pid);
        o.writeLong(k.pidStart);
        o.writeUTF(k.bootId);
        o.writeUTF(k.mime);
        o.writeInt(k.breite);
        o.writeInt(k.hoehe);
        feld(o, k.csd0);
        feld(o, k.csd1);
        feld(o, k.tonCsd);
        o.writeInt(k.abtastrate);
        o.writeInt(k.kanaele);
        o.writeInt(k.bitrate);
    }

    private static void feld(DataOutputStream o, byte[] b) throws IOException {
        o.writeInt(b == null ? -1 : b.length);
        if (b != null) o.write(b);
    }

    private static byte[] feld(DataInputStream in) throws IOException {
        int n = in.readInt();
        if (n < 0) return null;
        if (n > 64 * 1024) throw new IOException("Kopf unlesbar");
        byte[] b = new byte[n];
        in.readFully(b);
        return b;
    }

    static Kopf kopfLesen(DataInputStream in) throws IOException {
        if (in.readInt() != MAGIC) throw new IOException("kein Aufnahmeprotokoll");
        Kopf k = new Kopf();
        k.tmpPfad = in.readUTF();
        k.pid = in.readInt();
        k.pidStart = in.readLong();
        k.bootId = in.readUTF();
        k.mime = in.readUTF();
        k.breite = in.readInt();
        k.hoehe = in.readInt();
        k.csd0 = feld(in);
        k.csd1 = feld(in);
        k.tonCsd = feld(in);
        k.abtastrate = in.readInt();
        k.kanaele = in.readInt();
        k.bitrate = in.readInt();
        if (k.csd0 == null) throw new IOException("Codec-Kopf fehlt");
        return k;
    }

    /** Liest bis zum letzten vollständigen Eintrag; ein vom Abbruch zerschnittener Rest zählt nicht. */
    static Inhalt lesen(DataInputStream in) throws IOException {
        Inhalt i = new Inhalt();
        i.kopf = kopfLesen(in);
        try {
            while (true) {
                int m = in.readUnsignedByte();
                int art = m >> 1;
                int groesse = in.readInt();
                long pts = in.readLong();
                int summe = art == ART_TON ? in.readInt() : 0;
                if (art > ART_TON || groesse <= 0 || groesse > MAX_SAMPLE || pts < 0) break;
                (art == ART_TON ? i.toene : i.bilder).add(new Eintrag(art, (m & 1) != 0, groesse, pts, summe));
            }
        } catch (EOFException ende) {
            // normal nach einem Abbruch
        }
        return i;
    }
}
