package at.greenchili.surfmate.surveillance;

/**
 * 0.1.43.55 Abschleppalarm, reine Regel: Wird das geparkte Auto (Zündung aus) ohne Fahrer angehoben oder wegbewegt?
 * Alle Zeiten monoton (ms seit Gerätestart, läuft im Schlaf weiter). Kein eigener Sensor, kein eigener Takt.
 *
 * <p><b>Neigung.</b> Bleibt die Richtung der Schwerkraft um {@link #NEIGUNG_GRAD} verändert, steht das Auto anders als
 * beim Abstellen. Wind, Türschlag und Einladen ändern sie nicht dauerhaft; ein Schiff schaukelt hin und zurück.
 * <b>Transport.</b> Kurz angehoben und danach minutenlang in Bewegung (Plateau wieder waagrecht, Lkw fährt).
 * <b>Ort.</b> Nur frische, genaue, verschiedene Standorte, die über eine Minute übereinstimmend weit weg liegen. Meldet
 * der Sensor seit dem Abstellen durchgehend Ruhe, war es ein GPS-Sprung.
 *
 * <p>Höchstens eine Meldung je Halt und eine Folgemeldung. Schwellen sind geschätzt, nicht am Auto gemessen.
 */
final class Abschleppen {

    enum Meldung { KEINE, ANGEHOBEN, BEWEGT, WEITER }

    /** So lange nach „Zündung aus“ zählt nichts: Aussteigen, Ausladen, Federung. */
    static final long RUHE_NACH_AUS_MS = 3 * 60_000L;
    static final long BEZUG_MS = 30_000L;
    static final int BEZUG_ANZAHL = 20;
    static final double BEZUG_STREUUNG_GRAD = 0.7;
    static final double NEIGUNG_GRAD = 4.0;
    /** Darüber ist es kein geneigtes Auto, sondern ein verdrehter oder defekter Sensor. */
    static final double NEIGUNG_MAX_GRAD = 45.0;
    static final double HALTEN_STREUUNG_GRAD = 2.5;
    static final long HALTEN_MS = 60_000L;
    static final int HALTEN_ANZAHL = 20;
    static final long KURZ_ANGEHOBEN_MS = 15_000L;
    static final long TRANSPORT_FRIST_MS = 20 * 60_000L;
    static final int TRANSPORT_FENSTER = 120;
    static final int TRANSPORT_BEWEGT = 90;
    /** Streuung der Beschleunigung in einem 1-s-Bündel (m/s²). */
    static final double RUHIG_MS2 = 0.15;
    static final double BEWEGT_MS2 = 0.25;
    static final double G_MIN = 8.8, G_MAX = 10.8;
    /** Längere Lücke (Schlaf, Sensor-Neustart): Haltezeit beginnt neu, der Bezug bleibt. */
    static final long LUECKE_MS = 10_000L;

    static final long FIX_ALTER_MS = 10_000L;
    static final double FIX_GENAU_M = 20.0;
    static final double ANKER_M = 30.0;
    static final long ANKER_MS = 30_000L;
    static final int ANKER_ANZAHL = 3;
    static final double WEG_M = 150.0;
    static final long WEG_MS = 60_000L;
    static final int WEG_ANZAHL = 5;
    static final double TEMPO_MAX_MS = 40.0;
    static final long SPRUNG_SPERRE_MS = 10 * 60_000L;

    static final long FOLGE_MS = 15 * 60_000L;

    private long ausMs = -1;
    private int gemeldet;
    private long gemeldetMs;
    private boolean ortGemeldet;

    // Neigung
    private double[] bezug;
    private final double[] bezugSumme = new double[3];
    private int bezugAnzahl;
    private long bezugStart;
    private final double[] haltSumme = new double[3];
    private int haltAnzahl;
    private long haltStart;
    private long letztesBuendel = -1;
    private long kurzAngehobenMs = -1;
    // Bewegung: letzte TRANSPORT_FENSTER Bündel
    private final boolean[] bewegt = new boolean[TRANSPORT_FENSTER];
    private int bewegtPos, bewegtSumme;
    // Durchgehend beobachtet und ruhig seit dem Anker?
    private boolean seitAnkerRuhig;

    // Ort
    private long letzterFix = -1;
    private double ankerB, ankerL, ankerGenau;
    private int ankerAnzahl;
    private long ankerStart;
    private boolean anker;
    private double vorB, vorL;
    private long vorMs = -1;
    private int wegAnzahl;
    private long wegStart;
    private long ortSperreBis;

    /**
     * Neuer Halt, auch nach Pause oder Werkstattmodus: Wie das Auto jetzt steht, ist richtig. Zündung an:
     * {@code aus=false}, dann meldet nichts bis zum nächsten Abstellen.
     */
    void halt(boolean aus, long jetzt) {
        ausMs = aus ? jetzt : -1;
        gemeldet = 0;
        gemeldetMs = 0;
        ortGemeldet = false;
        bezug = null;
        bezugAnzahl = 0;
        haltAnzahl = 0;
        letztesBuendel = -1;
        kurzAngehobenMs = -1;
        bewegungLeeren();
        letzterFix = -1;
        ankerAnzahl = 0;
        anker = false;
        vorMs = -1;
        wegAnzahl = 0;
        ortSperreBis = 0;
        seitAnkerRuhig = false;
    }

    private void bewegungLeeren() {
        java.util.Arrays.fill(bewegt, false);
        bewegtPos = 0;
        bewegtSumme = 0;
    }

    private boolean zuFrueh(long jetzt) {
        return ausMs < 0 || jetzt - ausMs < RUHE_NACH_AUS_MS;
    }

    // ---------------- Beschleunigungssensor ----------------

    /**
     * Ein Bündel (etwa 1 s) des Sensors: Mittelwert und Streuung in m/s².
     * Vor dem ersten {@link #halt} zählt nichts.
     */
    Meldung buendel(long jetzt, double x, double y, double z, double streuung) {
        if (ausMs < 0) return Meldung.KEINE;
        double g = Math.sqrt(x * x + y * y + z * z);
        if (!(g >= G_MIN && g <= G_MAX) || !(streuung >= 0)) return Meldung.KEINE;   // auch NaN
        if (letztesBuendel >= 0 && jetzt < letztesBuendel) return Meldung.KEINE;
        boolean luecke = letztesBuendel < 0 || jetzt - letztesBuendel > LUECKE_MS;
        letztesBuendel = jetzt;
        if (luecke) {
            haltAnzahl = 0;
            if (bezug == null) bezugAnzahl = 0;
            bewegungLeeren();
            seitAnkerRuhig = false;
        }
        if (zuFrueh(jetzt)) return Meldung.KEINE;
        boolean b = streuung >= BEWEGT_MS2;
        if (b) seitAnkerRuhig = false;
        if (bewegt[bewegtPos]) bewegtSumme--;
        bewegt[bewegtPos] = b;
        if (b) bewegtSumme++;
        bewegtPos = (bewegtPos + 1) % TRANSPORT_FENSTER;

        double[] r = {x / g, y / g, z / g};
        if (bezug == null) {
            bezugSuchen(jetzt, r, streuung);
            return Meldung.KEINE;
        }
        double w = winkel(bezug, r);
        if (w < NEIGUNG_GRAD || w > NEIGUNG_MAX_GRAD) {
            haltAnzahl = 0;
            // Temperatur und Federung verschieben den Wert über Stunden: Bezug sehr langsam nachführen.
            if (w < NEIGUNG_GRAD / 3 && streuung < RUHIG_MS2) {
                for (int i = 0; i < 3; i++) bezug[i] += (r[i] - bezug[i]) / 3600.0;
            }
        } else {
            if (haltAnzahl > 0 && winkel(haltSumme, r) > HALTEN_STREUUNG_GRAD) haltAnzahl = 0;
            if (haltAnzahl == 0) {
                java.util.Arrays.fill(haltSumme, 0);
                haltStart = jetzt;
            }
            for (int i = 0; i < 3; i++) haltSumme[i] += r[i];
            haltAnzahl++;
            seitAnkerRuhig = false;
            long dauer = jetzt - haltStart;
            if (dauer >= KURZ_ANGEHOBEN_MS && haltAnzahl >= 5) kurzAngehobenMs = jetzt;
            if (dauer >= HALTEN_MS && haltAnzahl >= HALTEN_ANZAHL && gemeldet == 0) {
                return melden(jetzt, Meldung.ANGEHOBEN);
            }
        }
        boolean transport = bewegtSumme >= TRANSPORT_BEWEGT && kurzAngehobenMs >= 0;
        if (transport && gemeldet == 0 && jetzt - kurzAngehobenMs <= TRANSPORT_FRIST_MS) {
            return melden(jetzt, Meldung.BEWEGT);
        }
        if (transport && folgeErlaubt(jetzt)) return melden(jetzt, Meldung.WEITER);
        return Meldung.KEINE;
    }

    private void bezugSuchen(long jetzt, double[] r, double streuung) {
        if (streuung >= RUHIG_MS2
                || (bezugAnzahl > 0 && winkel(bezugSumme, r) > BEZUG_STREUUNG_GRAD)) {
            bezugAnzahl = 0;
            return;
        }
        if (bezugAnzahl == 0) {
            java.util.Arrays.fill(bezugSumme, 0);
            bezugStart = jetzt;
        }
        for (int i = 0; i < 3; i++) bezugSumme[i] += r[i];
        bezugAnzahl++;
        if (bezugAnzahl >= BEZUG_ANZAHL && jetzt - bezugStart >= BEZUG_MS) {
            double n = Math.sqrt(punkt(bezugSumme, bezugSumme));
            bezug = new double[] {bezugSumme[0] / n, bezugSumme[1] / n, bezugSumme[2] / n};
        }
    }

    private static double punkt(double[] a, double[] b) {
        return a[0] * b[0] + a[1] * b[1] + a[2] * b[2];
    }

    /** Winkel zwischen zwei Richtungen in Grad. */
    static double winkel(double[] a, double[] b) {
        double c = punkt(a, b) / Math.sqrt(punkt(a, a) * punkt(b, b));
        return Math.toDegrees(Math.acos(Math.max(-1, Math.min(1, c))));
    }

    // ---------------- Standort ----------------

    /**
     * Ein Standort. {@code fixMs} = Messzeit (monoton, 0 = unbekannt, dann wertlos); dieselbe Messung kommt mehrfach
     * und zählt einmal. {@code genau} in m, 0 = nicht angegeben.
     */
    Meldung standort(long jetzt, long fixMs, double breite, double laenge, double genau) {
        if (ausMs < 0 || fixMs <= ausMs || fixMs <= letzterFix) return Meldung.KEINE;
        if (jetzt - fixMs > FIX_ALTER_MS || fixMs - jetzt > 1_000L) return Meldung.KEINE;
        if (!(genau > 0 && genau <= FIX_GENAU_M)) return Meldung.KEINE;
        letzterFix = fixMs;
        if (!anker) {
            ankerSuchen(fixMs, breite, laenge, genau);
            return Meldung.KEINE;
        }
        double weg = abstand(ankerB, ankerL, breite, laenge);
        double vorWeg = abstand(vorB, vorL, breite, laenge);
        boolean sprung = vorWeg > genau + ankerGenau + TEMPO_MAX_MS * (fixMs - vorMs) / 1000.0;
        vorB = breite;
        vorL = laenge;
        vorMs = fixMs;
        if (sprung) {
            ortSperreBis = jetzt + SPRUNG_SPERRE_MS;
            wegAnzahl = 0;
            return Meldung.KEINE;
        }
        if (jetzt < ortSperreBis) return Meldung.KEINE;
        if (weg <= Math.max(WEG_M, 5 * (genau + ankerGenau))) {
            wegAnzahl = 0;
            return Meldung.KEINE;
        }
        if (wegAnzahl++ == 0) wegStart = fixMs;
        if (wegAnzahl < WEG_ANZAHL || fixMs - wegStart < WEG_MS || zuFrueh(jetzt)) return Meldung.KEINE;
        boolean sensorDa = letztesBuendel >= 0 && jetzt - letztesBuendel <= LUECKE_MS;
        if (sensorDa && seitAnkerRuhig) return Meldung.KEINE;
        if (gemeldet == 0) {
            ortGemeldet = true;
            return melden(jetzt, Meldung.BEWEGT);
        }
        if (!ortGemeldet && folgeErlaubt(jetzt)) {
            ortGemeldet = true;
            return melden(jetzt, Meldung.WEITER);
        }
        return Meldung.KEINE;
    }

    private void ankerSuchen(long fixMs, double breite, double laenge, double genau) {
        if (ankerAnzahl > 0 && abstand(ankerB, ankerL, breite, laenge) > ANKER_M) ankerAnzahl = 0;
        if (ankerAnzahl++ == 0) {
            ankerB = breite;
            ankerL = laenge;
            ankerGenau = genau;
            ankerStart = fixMs;
        }
        ankerGenau = Math.max(ankerGenau, genau);
        if (ankerAnzahl >= ANKER_ANZAHL && fixMs - ankerStart >= ANKER_MS) {
            anker = true;
            vorB = breite;
            vorL = laenge;
            vorMs = fixMs;
            seitAnkerRuhig = letztesBuendel >= 0 && fixMs - letztesBuendel <= LUECKE_MS;
        }
    }

    /** Abstand in m, für kurze Wege genau genug. */
    static double abstand(double b1, double l1, double b2, double l2) {
        double k = 111_195.0;
        double dl = Math.abs(l2 - l1);
        if (dl > 180) dl = 360 - dl;
        return Math.hypot((b2 - b1) * k, dl * k * Math.cos(Math.toRadians((b1 + b2) / 2)));
    }

    // ---------------- Grenze ----------------

    private boolean folgeErlaubt(long jetzt) {
        return gemeldet == 1 && jetzt - gemeldetMs >= FOLGE_MS;
    }

    private Meldung melden(long jetzt, Meldung m) {
        gemeldet++;
        gemeldetMs = jetzt;
        return m;
    }
}
