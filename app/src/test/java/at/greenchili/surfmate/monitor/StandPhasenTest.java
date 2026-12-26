package at.greenchili.surfmate.monitor;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;

/** 0.1.43.57: was lief im Stand. Fehlende, veraltete und springende Werte werden nie zu einer Phase geraten. */
public class StandPhasenTest {

    private static final long T0 = 20_000L * 86_400_000L;
    private static final long S = 1000L, MIN = 60 * S, H = 60 * MIN;

    private static final class Zeile {
        long von, bis;
        String klasse;
        Double kwhVon, kwhBis;
    }

    private final List<Zeile> db = new ArrayList<>();
    private int schreibzugriffe;
    private final StandPhasen p = new StandPhasen((id, von, bis, klasse, a, b) -> {
        schreibzugriffe++;
        Zeile z = id > 0 ? db.get((int) id - 1) : new Zeile();
        if (id <= 0) db.add(z);
        z.von = von;
        z.bis = bis;
        z.klasse = klasse;
        z.kwhVon = a;
        z.kwhBis = b;
        return id > 0 ? id : db.size();
    });
    private long wand = T0, lauf = 5 * H, wach = 5 * H;

    /** Takte alle 15 s über die Dauer, Akku fällt gleichmäßig. */
    private void laufe(long dauer, String klasse, double kwhVon, double kwhBis) {
        long n = dauer / (15 * S);
        for (long i = 1; i <= n; i++) {
            wand += 15 * S;
            lauf += 15 * S;
            wach += 15 * S;
            p.takt(wand, lauf, wach, true, klasse, kwhVon + (kwhBis - kwhVon) * i / n);
        }
    }

    private void takt(Boolean accAus, String klasse, double kwh) {
        p.takt(wand, lauf, wach, accAus, klasse, kwh);
    }

    private void vergeht(long gesamt, long davonWach) {
        wand += gesamt;
        lauf += gesamt;
        wach += davonWach;
    }

    @Test
    public void groessterVerbraucherGewinnt() {
        assertEquals(StandPhasen.KLIMA, StandPhasen.klasse(true, true, true, true));
        assertEquals(StandPhasen.WAECHTER, StandPhasen.klasse(false, true, true, true));
        assertEquals(StandPhasen.KAMERA, StandPhasen.klasse(false, false, true, true));
        assertEquals(StandPhasen.WACH, StandPhasen.klasse(false, false, false, true));
        assertEquals(StandPhasen.RUHE, StandPhasen.klasse(false, false, false, false));
    }

    @Test
    public void abschnitteSchliessenLueckenlosAn() {
        takt(true, StandPhasen.WAECHTER, 30);
        laufe(2 * H, StandPhasen.WAECHTER, 30, 29);
        laufe(H, StandPhasen.WACH, 29, 28.9);
        vergeht(15 * S, 15 * S);
        takt(false, StandPhasen.RUHE, 28.9);
        assertEquals(2, db.size());
        assertEquals(T0, db.get(0).von);
        assertEquals(db.get(0).bis, db.get(1).von);
        assertEquals(wand, db.get(1).bis);
        assertEquals(30, db.get(0).kwhVon, 1e-9);
        assertEquals(db.get(0).kwhBis, db.get(1).kwhVon);
        assertEquals(28.9, db.get(1).kwhBis, 1e-9);
        assertTrue("schreibt höchstens alle 10 min und bei Wechsel: " + schreibzugriffe, schreibzugriffe <= 20);
    }

    @Test
    public void belegterTiefschlafIstRuhe() {
        takt(true, StandPhasen.WACH, 30);
        laufe(H, StandPhasen.WACH, 30, 29.9);
        long ende = wand;
        vergeht(5 * H, 20 * S);
        takt(true, StandPhasen.RUHE, 29.7);
        vergeht(15 * S, 15 * S);
        takt(false, StandPhasen.RUHE, 29.7);
        assertEquals(2, db.size());
        assertEquals(ende, db.get(0).bis);
        assertEquals(StandPhasen.RUHE, db.get(1).klasse);
        assertEquals(ende, db.get(1).von);
        assertEquals(wand, db.get(1).bis);
    }

    @Test
    public void lueckeOhneBelegBleibtLeer() {
        takt(true, StandPhasen.WAECHTER, 30);
        laufe(H, StandPhasen.WAECHTER, 30, 29.8);
        long ende = wand;
        vergeht(H, H);                                   // Gerät war wach, der Dienst aber stumm
        long wieder = wand;
        takt(true, StandPhasen.WAECHTER, 29.6);
        laufe(H, StandPhasen.WAECHTER, 29.6, 29.4);
        vergeht(15 * S, 15 * S);
        takt(false, StandPhasen.RUHE, 29.4);
        assertEquals(2, db.size());
        assertEquals(ende, db.get(0).bis);
        assertEquals(wieder, db.get(1).von);
    }

    @Test
    public void nachKlimaWirdSchlafNichtAlsRuheGeraten() {
        takt(true, StandPhasen.KLIMA, 30);
        laufe(H, StandPhasen.KLIMA, 30, 28);
        long ende = wand;
        vergeht(H, 10 * S);
        takt(true, StandPhasen.RUHE, 27);
        laufe(H, StandPhasen.RUHE, 27, 27);
        assertEquals(StandPhasen.KLIMA, db.get(0).klasse);
        assertEquals(ende, db.get(0).bis);
        assertEquals(ende + H, db.get(1).von);
    }

    @Test
    public void gestellteUhrUndRueckwaertssprung() {
        takt(true, StandPhasen.WACH, 30);
        laufe(H, StandPhasen.WACH, 30, 30);
        long ende = wand;
        wand += 3 * H;                                   // Uhr vorgestellt, Laufzeit nur 15 s weiter
        lauf += 15 * S;
        wach += 15 * S;
        takt(true, StandPhasen.WACH, 30);
        laufe(H, StandPhasen.WACH, 30, 30);
        wand -= 10 * H;                                  // und zurück
        laufe(H, StandPhasen.WACH, 30, 30);
        assertEquals(3, db.size());
        assertEquals(ende, db.get(0).bis);
        for (Zeile z : db) assertTrue(z.bis > z.von && z.bis - z.von <= H);
    }

    @Test
    public void unbekannteZuendungUndUnbekannterAkku() {
        takt(null, StandPhasen.RUHE, 30);
        assertTrue(db.isEmpty());
        takt(true, StandPhasen.WACH, Double.NaN);
        laufe(H, StandPhasen.WACH, 0, 0);
        assertEquals(1, db.size());
        assertNull(db.get(0).kwhVon);
        assertNull(db.get(0).kwhBis);
    }

    @Test
    public void flatternWirdNichtGespeichert() {
        takt(true, StandPhasen.WACH, 30);
        for (int i = 0; i < 20; i++) laufe(30 * S, i % 2 == 0 ? StandPhasen.KAMERA : StandPhasen.WACH, 30, 30);
        assertTrue(db.isEmpty());
    }

    @Test
    public void haengtNurAmVorhandenenTakt() throws Exception {
        String cam = new String(Files.readAllBytes(Paths.get(
                "src/main/java/at/greenchili/surfmate/daemon/CameraDaemon.java")), StandardCharsets.UTF_8);
        assertTrue(cam.contains("standPhase(phasen, z, p, accAus, jetzt, wachMs);"));
        String kern = new String(Files.readAllBytes(Paths.get(
                "src/main/java/at/greenchili/surfmate/monitor/StandPhasen.java")), StandardCharsets.UTF_8);
        for (String nie : new String[]{"new Thread", "WakeLock", "Timer", "Scheduled"}) {
            assertTrue(nie, !kern.contains(nie));
        }
    }
}
