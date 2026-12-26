package at.greenchili.surfmate.recording;

import at.greenchili.surfmate.logging.DaemonLogger;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Hintergrundauftrag „Clips verbinden“ (0.1.43.55): höchstens einer, nur auf Knopfdruck, Hintergrund-Priorität und
 * gebremst ({@link #BYTES_JE_S}), damit eine laufende Aufnahme auf derselben Karte Vorrang behält.
 *
 * <p>Nur im Stand: Beim Fahren ist die Aufnahme laut {@code monitor.Belastung} der größte Verbraucher; Lesen und
 * Schreiben auf derselben Karte käme obendrauf. Fährt das Auto los, wartet der Auftrag und macht im Stand weiter. Kein
 * Wachhalter: schläft das Auto ein, geht es danach weiter; nach einem Neustart des Dienstes ist der Auftrag weg und
 * das Aufräumen löscht den Rest ({@link #schreibt}).
 *
 * <p>Die Quellen werden nur lesend geöffnet. Reicht der Platz nicht, gibt es eine Absage; gelöscht wird dafür nie etwas.
 */
public final class VerbundAuftrag {

    public static final String PRAEFIX = "verbunden_";
    /** Index-/Listen-Typ. */
    public static final String TYP = "verbunden";
    static final long BYTES_JE_S = 10L * 1024 * 1024;
    /** Alle verbundenen Videos zusammen: höchstens so viel, auf kleinen Karten ein Fünftel. */
    static final long SUMME_MAX = 8L * 1024 * 1024 * 1024;
    private static final long WARTE_MAX_MS = 6 * 3600_000L;
    private static final long PLATZ_ALLE = 32L * 1024 * 1024;

    /** Was der Auftrag vom Auto braucht; für Tests ersetzbar. */
    public interface Umgebung {
        boolean steht();
        /** Ordner für neue Aufnahmen. */
        File ziel();
        /** Alle Ordner, in denen verbundene Videos liegen können. */
        List<File> ordner();
        /** Bytes aller schon verbundenen Videos. */
        long verbunden();
        /** Frei auf dem Datenträger des Ziels. */
        long frei();
        /** Davon für Aufnahmen und Wächter bis zu ihrer Speichergrenze vorgesehen, samt Notreserve. */
        long reserviert();
        /** Unter diesen freien Rest darf es nie gehen. */
        long notreserve();
        long gesamt();
        /** Fertige Datei anmelden (Rechte, Liste). */
        void fertig(File f);
        void schlafe(long ms) throws InterruptedException;
    }

    /** Stand für die Anzeige. */
    public static final class Stand {
        /** aus, laeuft, wartet, fertig, abgebrochen, fehler */
        public final String zustand;
        public final int prozent;
        /** Kennwort bei „fehler“, sonst null. */
        public final String grund;
        /** Clip, an dem es liegt, oder das fertige Video. */
        public final String datei;

        Stand(String zustand, int prozent, String grund, String datei) {
            this.zustand = zustand;
            this.prozent = prozent;
            this.grund = grund;
            this.datei = datei;
        }

        public boolean laeuft() { return zustand.equals("laeuft") || zustand.equals("wartet"); }
    }

    private static final class Nein extends IOException {
        final String datei;
        Nein(String grund, String datei) { super(grund); this.datei = datei; }
    }

    private static final class Abbruch extends IOException { }

    private static final DaemonLogger LOG = DaemonLogger.getInstance("ClipsVerbinden");
    private static final Pattern STEMPEL = Pattern.compile("_(\\d{8}_\\d{6})(?:_(\\d+))?\\.mp4$");

    private static volatile Stand stand = new Stand("aus", 0, null, null);
    private static volatile boolean abbrechen;
    private static volatile File tmpJetzt;

    private VerbundAuftrag() { }

    public static Stand stand() { return stand; }

    /** Bricht ab, wenn einer läuft; die angefangene Datei räumt der Auftrag selbst weg. */
    public static void abbrechen() { if (stand.laeuft()) abbrechen = true; }

    /** Wird diese angefangene Datei gerade geschrieben (auch während einer Pause)? */
    public static boolean schreibt(File f) {
        File t = tmpJetzt;
        return t != null && t.getName().equals(f.getName());
    }

    public static boolean istVerbunden(String name) { return name != null && name.startsWith(PRAEFIX); }

    // ---------------------------------------------------------------- Vorprüfung

    /** Zeitstempel aus dem Dateinamen als Sortierschlüssel; ohne Stempel null. */
    static String stempel(String name) {
        Matcher m = STEMPEL.matcher(name);
        if (!m.find()) return null;
        String n = m.group(2);
        if (n != null && n.length() > 6) return null;
        return m.group(1) + "_" + String.format(java.util.Locale.US, "%06d", n == null ? 0 : Integer.parseInt(n));
    }

    /** Schnelle Prüfung ohne Dateiinhalt. @return Kennwort oder null */
    public static String vorpruefen(List<File> clips) {
        if (clips.size() < 2) return VerbundPlan.ZU_WENIGE;
        if (clips.size() > VerbundPlan.MAX_CLIPS) return VerbundPlan.ZU_VIELE;
        HashSet<String> pfade = new HashSet<>();
        long summe = 0;
        for (File f : clips) {
            if (!pfade.add(f.getPath())) return "doppelt";
            // Ereignis-Clips bleiben geschützt für sich: eigene Frist, nie nach außen.
            if (EreignisClip.istEreignisPfad(f.getPath())) return "ereignis";
            if (!f.getName().endsWith(".mp4") || stempel(f.getName()) == null || !f.isFile() || !f.canRead()) return "unlesbar";
            summe += f.length();
        }
        return summe > VerbundPlan.MAX_BYTES ? VerbundPlan.ZU_GROSS : null;
    }

    /** @return Kennwort der Absage oder null, wenn der Auftrag läuft */
    public static synchronized String starten(List<File> clips, Umgebung u) {
        if (stand.laeuft()) return "laeuft_schon";
        String nein = vorpruefen(clips);
        if (nein != null) return nein;
        if (!u.steht()) return "faehrt";
        List<File> folge = new ArrayList<>(clips);
        folge.sort((a, b) -> {
            int c = stempel(a.getName()).compareTo(stempel(b.getName()));
            return c != 0 ? c : a.getPath().compareTo(b.getPath());
        });
        abbrechen = false;
        stand = new Stand("laeuft", 0, null, null);
        Thread t = new Thread(() -> {
            try {
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
            } catch (Throwable ignored) { }
            ausfuehren(folge, u);
        }, "ClipsVerbinden");
        t.setDaemon(true);
        t.setPriority(Thread.MIN_PRIORITY);
        try {
            t.start();
        } catch (Throwable e) {
            stand = new Stand("fehler", 0, "schreiben", null);
        }
        return null;
    }

    // ---------------------------------------------------------------- Ausführung

    static void ausfuehren(List<File> clips, Umgebung u) {
        List<RandomAccessFile> offen = new ArrayList<>();
        File tmp = null;
        Stand ende;
        try {
            List<VerbundQuelle> q = new ArrayList<>();
            long[] zeit = new long[clips.size()];
            long summe = 0;
            for (int i = 0; i < clips.size(); i++) {
                File f = clips.get(i);
                if (abbrechen) throw new Abbruch();
                zeit[i] = f.lastModified();
                try {
                    RandomAccessFile r = new RandomAccessFile(f, "r");
                    offen.add(r);
                    q.add(VerbundQuelle.lesen(r));
                } catch (IOException e) {
                    LOG.info("Nicht lesbar: " + f.getName() + " (" + e.getMessage() + ")");
                    throw new Nein("unlesbar", f.getName());
                }
                summe += q.get(i).laenge;
            }
            VerbundPlan p = VerbundPlan.planen(q);
            if (p.grund != null) throw new Nein(p.grund, p.grundClip < 0 ? null : clips.get(p.grundClip).getName());
            platz(summe, u);

            File ziel = name(clips.get(0).getName(), u.ziel(), u.ordner());
            tmp = new File(ziel.getPath() + ".tmp");
            tmpJetzt = tmp;
            schreibe(offen, q, p, tmp, summe, u);
            VerbundDatei.pruefen(tmp, p);
            for (int i = 0; i < clips.size(); i++) {
                File f = clips.get(i);
                // Verschwundene Datei (Aufräumen) ist gelesen und in Ordnung; eine veränderte nicht.
                if (offen.get(i).length() != q.get(i).laenge || (f.exists() && f.lastModified() != zeit[i])) {
                    throw new Nein("veraendert", f.getName());
                }
            }
            if (abbrechen) throw new Abbruch();
            if (ziel.exists() || !tmp.renameTo(ziel)) throw new IOException("Umbenennen ging nicht");
            tmp = null;
            u.fertig(ziel);
            LOG.info("Verbunden: " + clips.size() + " Clips, " + (p.dauerMs() / 1000) + " s, " + (ziel.length() >> 20) + " MB");
            ende = new Stand("fertig", 100, null, ziel.getName());
        } catch (Abbruch | InterruptedException e) {
            ende = new Stand("abgebrochen", 0, null, null);
        } catch (Nein e) {
            LOG.info("Nicht verbunden: " + e.getMessage());
            ende = new Stand("fehler", 0, e.getMessage(), e.datei);
        } catch (Throwable e) {
            LOG.warn("Verbinden fehlgeschlagen: " + e);
            ende = new Stand("fehler", 0, "schreiben", null);
        }
        for (RandomAccessFile r : offen) try { r.close(); } catch (IOException ignored) { }
        if (tmp != null && tmp.exists() && !tmp.delete()) LOG.warn("Rest blieb liegen: " + tmp.getName());
        tmpJetzt = null;
        stand = ende;
    }

    private static void platz(long bytes, Umgebung u) throws IOException {
        long frei = u.frei(), noetig = bytes + bytes / 50 + 1024 * 1024;
        if (frei - noetig < u.notreserve()) throw new Nein("platz", null);
        if (u.verbunden() + noetig > Math.min(SUMME_MAX, u.gesamt() / 5)) throw new Nein("summe", null);
        if (frei - noetig < u.reserviert()) throw new Nein("reserviert", null);
    }

    private static void schreibe(List<RandomAccessFile> r, List<VerbundQuelle> q, VerbundPlan p, File tmp, long summe,
                                 Umgebung u) throws IOException, InterruptedException {
        final long boden = u.notreserve();
        final long[] m = {System.nanoTime(), 0, 0};      // Beginn des Takts, Bytes davor, letzte Platzprüfung
        try {
            VerbundDatei.schreiben(r, q, p, tmp, bytes -> {
                if (abbrechen) throw new Abbruch();
                int prozent = (int) Math.min(99, bytes * 100 / Math.max(1, summe));
                if (bytes - m[2] >= PLATZ_ALLE) {
                    m[2] = bytes;
                    if (u.frei() < boden) throw new Nein("platz", null);
                }
                stand = new Stand("laeuft", prozent, null, null);
                try {
                    if (bytes - m[1] >= BYTES_JE_S / 4) {
                        warteAufStand(u, prozent);
                        long soll = (bytes - m[1]) * 1000 / BYTES_JE_S;
                        long ist = (System.nanoTime() - m[0]) / 1_000_000L;
                        if (ist < soll) u.schlafe(soll - ist);
                        m[0] = System.nanoTime();
                        m[1] = bytes;
                    }
                } catch (InterruptedException e) {
                    throw new Abbruch();
                }
            });
        } finally {
            if (abbrechen) LOG.info("Verbinden abgebrochen");
        }
    }

    private static void warteAufStand(Umgebung u, int prozent) throws IOException, InterruptedException {
        long gewartet = 0;
        while (!u.steht()) {
            stand = new Stand("wartet", prozent, null, null);
            if (abbrechen || gewartet > WARTE_MAX_MS) throw new Abbruch();
            u.schlafe(3000);
            gewartet += 3000;
        }
    }

    /** {@code verbunden_<Zeit des ersten Clips>[_n].mp4}, frei in allen Aufnahme-Ordnern. */
    static File name(String erster, File ziel, List<File> ordner) throws IOException {
        String zeit = stempel(erster).substring(0, 15);
        List<File> alle = new ArrayList<>(ordner);
        if (!alle.contains(ziel)) alle.add(ziel);
        for (int n = 1; n < 100; n++) {
            String name = PRAEFIX + zeit + (n == 1 ? "" : "_" + n) + ".mp4";
            boolean da = false;
            for (File o : alle) da |= new File(o, name).exists() || new File(o, name + ".tmp").exists();
            if (!da) return new File(ziel, name);
        }
        throw new IOException("Kein freier Name");
    }

    /** Nur für Tests. */
    static void zuruecksetzen() {
        stand = new Stand("aus", 0, null, null);
        abbrechen = false;
        tmpJetzt = null;
    }

    static List<String> kennworte() {
        return Arrays.asList(VerbundPlan.ZU_WENIGE, VerbundPlan.ZU_VIELE, VerbundPlan.ZU_LANG, VerbundPlan.ZU_GROSS,
                VerbundPlan.CODEC, VerbundPlan.AUFLOESUNG, VerbundPlan.BILDKOPF, VerbundPlan.TON, VerbundPlan.TON_GEMISCHT,
                VerbundPlan.SCHLUESSELBILD, "doppelt", "ereignis", "unlesbar", "faehrt", "laeuft_schon", "platz", "summe",
                "reserviert", "veraendert", "schreiben", "weg");
    }
}
