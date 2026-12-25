package at.greenchili.surfmate.surveillance;

import at.greenchili.surfmate.logging.DaemonLogger;
import at.greenchili.surfmate.util.DaemonStorage;

import java.io.BufferedInputStream;
import java.io.BufferedReader;
import java.io.DataInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileReader;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.channels.FileLock;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Rettet abgebrochene Aufnahmen und begrenzt nicht rettbare Reste (0.1.43.51).
 *
 * <p>Gesucht wird nicht auf der Karte, sondern in den {@link AufnahmeProtokoll}en auf dem internen Speicher:
 * Jedes nennt seine Zwischendatei. Damit spielt es keine Rolle, dass sich SD/USB unter UID 2000 oft nicht
 * auflisten lassen. Eine Datei wird nur angefasst, wenn ihr Schreiber sicher nicht mehr lebt (eigener Prozess:
 * Protokoll freigegeben; fremder Prozess: Prozessnummer und Startzeit).
 */
public final class AufnahmeRettung {

    private static final DaemonLogger LOG = DaemonLogger.getInstance("AufnahmeRettung");

    static final String ORDNER = "aufnahme_protokolle";
    /** So lange muss eine Zwischendatei schon ruhen, auch wenn ihr Schreiber tot ist. */
    static final long RUHE_MS = 15_000L;
    /** Ist unklar, ob der Schreiber lebt, gilt die alte, lange Frist. */
    static final long UNKLAR_MS = 10 * 60_000L;
    static final int MAX_VERSUCHE = 3;
    private static final long PROTOKOLL_MAX_MS = 60L * 24 * 3600_000;

    /** Reste zählen zur Speichergrenze: höchstens 5 % davon und nie mehr als 512 MB. */
    static final long RESTE_MAX_BYTES = 512L * 1024 * 1024;

    private static volatile boolean aktiv;
    private static final AtomicBoolean LAEUFT = new AtomicBoolean();

    enum Schreiber { TOT, LEBT, UNKLAR }

    private AufnahmeRettung() { }

    static File ordner() { return new File(DaemonStorage.path(ORDNER)); }

    /** Darf dieser Prozess über Video-Reste entscheiden? Nur wer die Protokolle sieht (die App selbst nicht). */
    public static boolean zustaendig() {
        try { return new File(DaemonStorage.base()).canWrite(); } catch (Throwable t) { return false; }
    }

    // ---------------------------------------------------------------- Anstoßen

    /** Nur im Kamera-Dienst: dort liegt der Aufnahmen-Index. Läuft nebenher und hält den Start nicht auf. */
    public static void einschalten() {
        aktiv = true;
        anstossen("Start", 45_000L);
    }

    /** Ein Durchgang im Hintergrund; schon laufend oder nichts zu tun: kostet nichts. */
    public static void anstossen(String grund, long warteMs) {
        if (!aktiv) return;
        File[] p = protokolle(ordner());
        boolean arbeit = false;
        for (File f : p) if (!AufnahmeProtokoll.istOffen(f)) { arbeit = true; break; }
        if (!arbeit || !LAEUFT.compareAndSet(false, true)) return;
        Thread t = new Thread(() -> {
            try {
                try {
                    android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
                } catch (Throwable ignored) { }
                Thread.sleep(warteMs);
                durchgang(ordner(), System.currentTimeMillis(), AufnahmeRettung::anmelden);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (Throwable e) {
                LOG.warn("Durchgang (" + grund + ") fehlgeschlagen: " + e.getMessage());
            } finally {
                LAEUFT.set(false);
            }
        }, "AufnahmeRettung");
        t.setDaemon(true);
        t.setPriority(Thread.MIN_PRIORITY);
        t.start();
    }

    interface Anmelden { void fertig(File video); }

    private static void anmelden(File video) {
        try {
            at.greenchili.surfmate.storage.StorageManager.getInstance().onFileSaved(video);
        } catch (Throwable t) {
            LOG.warn("onFileSaved: " + t.getMessage());
        }
        try {
            at.greenchili.surfmate.server.RecordingsIndex.getInstance().upsert(video);
        } catch (Throwable t) {
            LOG.warn("Index: " + t.getMessage());
        }
    }

    // ---------------------------------------------------------------- Durchgang

    /** @return Anzahl geretteter Aufnahmen */
    static int durchgang(File ordner, long jetzt, Anmelden an) {
        File[] liste = protokolle(ordner);
        if (liste.length == 0) return 0;
        int gerettet = 0;
        // Zwei Dienste zugleich (Update, Neustart): nur einer rettet.
        try (RandomAccessFile sperre = new RandomAccessFile(new File(ordner, "sperre"), "rw");
             FileLock schloss = sperre.getChannel().tryLock()) {
            if (schloss == null) return 0;
            for (File p : liste) {
                if (AufnahmeProtokoll.istOffen(p)) continue;
                try {
                    File video = bearbeiten(p, jetzt);
                    if (video != null) {
                        gerettet++;
                        an.fertig(video);
                    }
                } catch (Throwable t) {
                    LOG.warn("Rettung vertagt (" + p.getName() + "): " + t.getMessage());
                }
            }
        } catch (IOException | java.nio.channels.OverlappingFileLockException e) {
            LOG.warn("Rettung: keine Sperre: " + e.getMessage());
        }
        return gerettet;
    }

    private static File bearbeiten(File protokoll, long jetzt) throws IOException {
        long protokollAlter = jetzt - protokoll.lastModified();
        AufnahmeProtokoll.Inhalt i;
        try {
            i = lesen(protokoll);
        } catch (IOException unlesbar) {
            // Der Abbruch kam vor dem ersten Eintrag: damit lässt sich nichts retten.
            if (protokollAlter > 24 * 3600_000L) protokoll.delete();
            return null;
        }
        String tmpPfad = i.kopf.tmpPfad;
        if (!tmpPfad.endsWith(".mp4.tmp")) { protokoll.delete(); return null; }
        File tmp = new File(tmpPfad);
        File ziel = new File(tmpPfad.substring(0, tmpPfad.length() - 4));
        File defekt = new File(ziel.getPath() + ".broken");
        File quelle = tmp.isFile() ? tmp : defekt.isFile() ? defekt : null;
        if (quelle == null) {
            // Karte gerade nicht da: aufheben. Karte da, Datei weg: erledigt (fertig geworden oder gelöscht).
            File o = tmp.getParentFile();
            boolean karteDa = o != null && o.isDirectory();
            if (protokollAlter > (karteDa ? 24 * 3600_000L : PROTOKOLL_MAX_MS)) protokoll.delete();
            return null;
        }
        Schreiber s = schreiber(i.kopf);
        if (s == Schreiber.LEBT) return null;
        long frist = s == Schreiber.TOT ? RUHE_MS : UNKLAR_MS;
        if (!ruht(quelle, jetzt, frist)) return null;

        long mtime = quelle.lastModified(), groesse = quelle.length();
        boolean heil = Mp4Rettung.istVollstaendig(quelle);
        String wie = "war schon fertig, nur umbenannt";
        if (!heil) {
            int versuch = versuch(protokoll.getName()) + 1;
            if (versuch > MAX_VERSUCHE) { aufgeben(quelle, defekt, protokoll, "nach " + MAX_VERSUCHE + " Versuchen"); return null; }
            // Vor dem Versuch zählen: Reißt er den Dienst mit, beginnt es nicht endlos von vorn.
            File gezaehlt = new File(protokoll.getParentFile(), mitVersuch(protokoll.getName(), versuch));
            if (protokoll.renameTo(gezaehlt)) protokoll = gezaehlt;
            try {
                Mp4Rettung.Ergebnis e = Mp4Rettung.reparieren(quelle, i);
                wie = e.bilder + " von " + e.bilderImProtokoll + " Bildern, " + e.toene + " Ton-Stücke, "
                        + (e.dauerMs / 1000) + " s";
            } catch (Mp4Rettung.NichtRettbar n) {
                aufgeben(quelle, defekt, protokoll, n.getMessage());
                return null;
            }
        }
        File frei = freierName(ziel);
        if (frei == null || !quelle.renameTo(frei)) throw new IOException("Umbenennen ging nicht");
        try { frei.setLastModified(mtime); } catch (Throwable ignored) { }   // Alter zählt beim Aufräumen
        protokoll.delete();
        LOG.info("Abgebrochene Aufnahme gerettet: " + frei.getName() + " (" + wie + ", " + (groesse / 1024) + " KB)");
        return frei;
    }

    /** Nicht löschen, nur weglegen; wie viel davon bleibt, regelt {@link #zuLoeschen}. */
    private static void aufgeben(File quelle, File defekt, File protokoll, String grund) {
        LOG.warn("Aufnahme nicht rettbar, wird aufgehoben: " + quelle.getName() + " (" + grund + ")");
        if (quelle.equals(defekt) || (!defekt.exists() && quelle.renameTo(defekt))) protokoll.delete();
    }

    static File freierName(File ziel) {
        if (!ziel.exists()) return ziel;
        String stamm = ziel.getPath().substring(0, ziel.getPath().length() - ".mp4".length());
        for (int n = 2; n < 20; n++) {
            File f = new File(stamm + "_" + n + ".mp4");
            if (!f.exists()) return f;
        }
        return null;
    }

    /** Unverändert seit {@code frist}. Unlesbare Zeit oder Zeit in der Zukunft gilt als „noch in Arbeit“. */
    static boolean ruht(File f, long jetzt, long frist) {
        long m = f.lastModified();
        return m > 0 && jetzt - m >= frist;
    }

    static int versuch(String name) {
        int i = name.lastIndexOf(".v");
        if (i < 0) return 0;
        try { return Integer.parseInt(name.substring(i + 2, name.length() - AufnahmeProtokoll.ENDUNG.length())); }
        catch (RuntimeException e) { return 0; }
    }

    static String mitVersuch(String name, int n) {
        String stamm = name.substring(0, name.length() - AufnahmeProtokoll.ENDUNG.length());
        int i = stamm.lastIndexOf(".v");
        return (i < 0 ? stamm : stamm.substring(0, i)) + ".v" + n + AufnahmeProtokoll.ENDUNG;
    }

    // ---------------------------------------------------------------- Reste begrenzen

    /** Ein liegen gebliebenes {@code .mp4.tmp}/{@code .broken} auf dem Datenträger. */
    static final class Rest {
        final File datei;
        final long groesse, zeit;

        Rest(File datei, long groesse, long zeit) { this.datei = datei; this.groesse = groesse; this.zeit = zeit; }
    }

    public static boolean istVideoRest(String name) {
        return name.endsWith(".mp4.tmp") || name.endsWith(".mp4.broken");
    }

    /** Pfade, die noch jemand schreibt oder die noch gerettet werden: finger weg. */
    public static Set<String> geschuetzt() { return geschuetzt(ordner()); }

    static Set<String> geschuetzt(File ordner) {
        Set<String> s = new HashSet<>();
        for (File p : protokolle(ordner)) {
            try (DataInputStream in = new DataInputStream(new BufferedInputStream(new FileInputStream(p)))) {
                String tmp = AufnahmeProtokoll.kopfLesen(in).tmpPfad;
                s.add(tmp);
                if (tmp.endsWith(".tmp")) s.add(tmp.substring(0, tmp.length() - 4) + ".broken");
            } catch (IOException ignored) { }
        }
        return s;
    }

    public static boolean schreibtGerade(File tmp) { return AufnahmeProtokoll.schreibtGerade(tmp.getPath()); }

    /** Obergrenze für die Reste einer Aufnahmeart. */
    public static long resteGrenze(long speicherGrenze, boolean platzKnapp) {
        if (platzKnapp) return 0;
        if (speicherGrenze <= 0) return RESTE_MAX_BYTES / 4;
        return Math.min(RESTE_MAX_BYTES, speicherGrenze / 20);
    }

    /**
     * Welche Video-Reste gehen dürfen: die ältesten, bis der Rest unter {@code grenze} passt. Nie Geschütztes,
     * nie Junges, nie etwas ohne lesbare Zeit. Leere Dateien enthalten nichts und gehen immer.
     */
    static List<File> zuLoeschen(List<Rest> reste, Set<String> geschuetzt, long jetzt, long grenze) {
        List<Rest> l = new ArrayList<>();
        List<File> weg = new ArrayList<>();
        for (Rest r : reste) {
            if (geschuetzt.contains(r.datei.getPath())) continue;
            if (r.zeit <= 0 || jetzt - r.zeit < UNKLAR_MS) continue;
            if (r.groesse < 1024) weg.add(r.datei); else l.add(r);
        }
        l.sort((a, b) -> Long.compare(b.zeit, a.zeit));   // neueste zuerst behalten
        long summe = 0;
        boolean voll = false;
        for (Rest r : l) {
            if (!voll && summe + r.groesse <= grenze) summe += r.groesse;
            else { voll = true; weg.add(r.datei); }
        }
        return weg;
    }

    /**
     * Entscheidet über die Video-Reste einer Aufnahmeart. Was sich dabei als heiles Video herausstellt (nur das
     * Umbenennen war gescheitert), bekommt seinen richtigen Namen statt gelöscht zu werden.
     */
    public static List<File> pruefen(List<File> dateien, long speicherGrenze, boolean platzKnapp) {
        long jetzt = System.currentTimeMillis();
        Set<String> schutz = geschuetzt();
        List<Rest> reste = new ArrayList<>();
        for (File f : dateien) {
            long zeit = f.lastModified();
            if (!schutz.contains(f.getPath()) && !schreibtGerade(f) && ruht(f, jetzt, UNKLAR_MS) && heilesUmbenennen(f)) continue;
            reste.add(new Rest(f, f.length(), schreibtGerade(f) ? 0 : zeit));
        }
        return zuLoeschen(reste, schutz, jetzt, resteGrenze(speicherGrenze, platzKnapp));
    }

    private static boolean heilesUmbenennen(File f) {
        try {
            if (!Mp4Rettung.istVollstaendig(f)) return false;
            String p = f.getPath();
            File frei = freierName(new File(p.substring(0, p.lastIndexOf('.'))));
            long m = f.lastModified();
            if (frei == null || !f.renameTo(frei)) return false;
            try { frei.setLastModified(m); } catch (Throwable ignored) { }
            LOG.info("Fertige Aufnahme ohne Namen wiedergefunden: " + frei.getName());
            // Der Aufrufer hält die Aufräumsperre; das Anmelden nimmt sie womöglich auch, darum nebenher.
            Thread t = new Thread(() -> anmelden(frei), "AufnahmeRettung-anmelden");
            t.setDaemon(true);
            t.start();
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    // ---------------------------------------------------------------- Helfer

    private static File[] protokolle(File ordner) {
        File[] f = ordner.listFiles((d, n) -> n.endsWith(AufnahmeProtokoll.ENDUNG));
        if (f == null) return new File[0];
        Arrays.sort(f);
        return f;
    }

    private static AufnahmeProtokoll.Inhalt lesen(File p) throws IOException {
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(new FileInputStream(p), 64 * 1024))) {
            return AufnahmeProtokoll.lesen(in);
        }
    }

    private static volatile long eigenerStart;
    private static volatile String eigenerBoot;

    /** Merkmale des eigenen Prozesses ins Protokoll, damit ein anderer erkennt, ob er noch lebt. */
    static void prozessEintragen(AufnahmeProtokoll.Kopf k) {
        k.pid = Math.max(0, eigenePid());
        if (eigenerStart == 0) eigenerStart = startzeit(k.pid);
        if (eigenerBoot == null) eigenerBoot = bootId();
        k.pidStart = eigenerStart;
        k.bootId = eigenerBoot;
    }

    static Schreiber schreiber(AufnahmeProtokoll.Kopf k) {
        String boot = bootId();
        long start = k.pid > 0 ? startzeit(k.pid) : 0;
        return schreiber(k, boot, start, k.pid > 0 && !new File("/proc/" + k.pid).exists(), eigenePid());
    }

    /**
     * Rein: Protokolle offener Aufnahmen des eigenen Prozesses sind vorher schon ausgeschlossen, darum gilt der
     * eigene Prozess hier als „fertig damit“.
     */
    static Schreiber schreiber(AufnahmeProtokoll.Kopf k, String bootJetzt, long startJetzt, boolean pidWeg, int eigene) {
        if (!k.bootId.isEmpty() && !bootJetzt.isEmpty() && !k.bootId.equals(bootJetzt)) return Schreiber.TOT;
        if (k.pid <= 0 || k.pidStart <= 0) return Schreiber.UNKLAR;
        if (pidWeg) return Schreiber.TOT;
        if (startJetzt <= 0) return Schreiber.UNKLAR;
        if (startJetzt != k.pidStart) return Schreiber.TOT;       // Nummer neu vergeben
        return k.pid == eigene ? Schreiber.TOT : Schreiber.LEBT;
    }

    private static int eigenePid() {
        try { return android.os.Process.myPid(); } catch (Throwable t) { return -1; }
    }

    private static String bootId() {
        try (BufferedReader r = new BufferedReader(new FileReader("/proc/sys/kernel/random/boot_id"))) {
            String s = r.readLine();
            return s == null ? "" : s.trim();
        } catch (Throwable t) {
            return "";
        }
    }

    /** Feld 22 aus /proc/pid/stat; der Prozessname davor darf Leerzeichen und Klammern enthalten. */
    static long startzeitAus(String stat) {
        try {
            String[] t = stat.substring(stat.lastIndexOf(')') + 2).split(" ");
            return Long.parseLong(t[19]);
        } catch (RuntimeException e) {
            return 0;
        }
    }

    private static long startzeit(int pid) {
        try (BufferedReader r = new BufferedReader(new FileReader("/proc/" + pid + "/stat"))) {
            return startzeitAus(r.readLine());
        } catch (Throwable t) {
            return 0;
        }
    }
}
