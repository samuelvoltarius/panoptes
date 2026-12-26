package at.greenchili.surfmate.notifications.sinks;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import at.greenchili.surfmate.notifications.CategoryRegistry;
import at.greenchili.surfmate.notifications.MeldeAbstand;
import at.greenchili.surfmate.notifications.MeldeAbstandTest;
import at.greenchili.surfmate.notifications.NotificationEvent;
import at.greenchili.surfmate.notifications.NotificationEvent.Severity;
import at.greenchili.surfmate.notifications.push.PushSubscription;
import at.greenchili.surfmate.notifications.push.SubscriptionStore;
import at.greenchili.surfmate.testutil.Quelltext;

import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.file.Paths;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/** 0.1.43.57 Weg durch den echten Versand: Sicherheitsmeldungen warten nie auf die Nähe und kommen nie leise. */
public class PushSinkMeldeabstandTest {

    @Rule public TemporaryFolder ordner = new TemporaryFolder();

    final LinkedBlockingQueue<String> gesendet = new LinkedBlockingQueue<>();
    volatile MeldeAbstand.Naehe naehe = MeldeAbstand.Naehe.NAH;
    volatile MeldeAbstand.Wahl wahl = new MeldeAbstand.Wahl(true, 60, "0123456789abcdef");
    volatile CountDownLatch bremse = new CountDownLatch(0);
    volatile int gefragt;
    PushSink sink;

    @Before
    public void auf() throws Exception {
        SubscriptionStore subs = new SubscriptionStore(ordner.newFile("subs.json"));
        subs.put(new PushSubscription("handy", "https://push.example/1", new byte[65], new byte[16], "Handy", 1L));
        java.lang.reflect.Constructor<?> c = CategoryRegistry.class.getDeclaredConstructors()[0];
        c.setAccessible(true);
        Object[] leer = new Object[c.getParameterCount()];
        for (int i = 0; i < leer.length; i++) {
            Class<?> p = c.getParameterTypes()[i];
            leer[i] = p == java.util.List.class ? new java.util.ArrayList<>() : p == java.util.Map.class ? new java.util.LinkedHashMap<>() : p == int.class ? (Object) 1 : null;
        }
        sink = new PushSink(subs, (CategoryRegistry) c.newInstance(leer), null, null);
        sink.versand = (sub, e, leise) -> gesendet.add(e.category + (leise ? " leise" : ""));
        sink.abstand = new PushSink.Abstand() {
            public String kopplung(String abo) { return "handy".equals(abo) && wahl.nahStill ? "k1" : null; }
            public MeldeAbstand.Wahl wahl(String k) { return wahl; }
            public MeldeAbstand.Naehe naehe(String k, String bt) {
                gefragt++;
                try { bremse.await(20, TimeUnit.SECONDS); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
                return naehe;
            }
            public long jetzt() { return 1_000_000L; }
        };
    }

    static NotificationEvent e(String k, Severity s) {
        return new NotificationEvent(k, s, "T", "B", null, null, null);
    }

    String naechste() throws Exception {
        return gesendet.poll(10, TimeUnit.SECONDS);
    }

    @Test
    public void jedeSicherheitsmeldungKommtSofortMitTonAuchWennDieNaeheHaengt() throws Exception {
        bremse = new CountDownLatch(1);
        sink.onNotification(e("system.updates", Severity.WARN));   // hängt an der Nähe-Frage
        for (String k : MeldeAbstandTest.SICHERHEIT) {
            for (Severity s : Severity.values()) {
                sink.onNotification(e(k, s));
                assertEquals(k, naechste());
            }
        }
        bremse.countDown();
        assertEquals("system.updates leise", naechste());
        assertEquals("nur für den Hinweis gefragt", 1, gefragt);
    }

    @Test
    public void hinweiseLeiseUndMitAbstand() throws Exception {
        sink.onNotification(e("system.updates", Severity.WARN));
        assertEquals("system.updates leise", naechste());
        sink.onNotification(e("pflege.faellig", Severity.WARN));   // innerhalb des Abstands
        sink.onNotification(e("vehicle.charging.full", Severity.WARN));   // nie zurückgehalten
        assertEquals("vehicle.charging.full leise", naechste());
        sink.onNotification(e("pflege.faellig", Severity.CRITICAL));
        assertEquals("pflege.faellig", naechste());
        assertNull(gesendet.poll());
    }

    @Test
    public void unbekanntFernFehlerUndWerkWieBisher() throws Exception {
        for (MeldeAbstand.Naehe n : new MeldeAbstand.Naehe[]{MeldeAbstand.Naehe.UNBEKANNT, MeldeAbstand.Naehe.FERN, null}) {
            naehe = n;
            sink.onNotification(e("system.updates", Severity.WARN));
            assertEquals("system.updates", naechste());
        }
        naehe = MeldeAbstand.Naehe.NAH;
        wahl = MeldeAbstand.Wahl.WERK;
        int vorher = gefragt;
        sink.onNotification(e("system.updates", Severity.WARN));
        assertEquals("system.updates", naechste());
        assertEquals("ab Werk keine Frage nach der Nähe", vorher, gefragt);
        sink.abstand = null;
        sink.onNotification(e("system.updates", Severity.WARN));
        assertEquals("system.updates", naechste());
    }

    @Test
    public void testmeldungUmgehtDieWahl() throws Exception {
        sink.onNotification(e("system.updates", Severity.WARN).bypassPreferences().targetSubscription("handy"));
        assertEquals("system.updates", naechste());
        assertEquals(0, gefragt);
    }

    @Test
    public void naeheFragtNieDenStandortUndNichtImStand() throws Exception {
        String q = Quelltext.lies(Paths.get("src/main/java/at/greenchili/surfmate/notifications/NaeheStand.java"));
        assertNotNull(q);
        assertFalse(q.contains("GpsMonitor") || q.contains("LocationManager") || q.contains("startScan"));
        assertTrue(q.indexOf("!u.zuendungAn()") > 0 && q.indexOf("!u.zuendungAn()") < q.indexOf("antwort = u.bluetooth()"));
    }
}
