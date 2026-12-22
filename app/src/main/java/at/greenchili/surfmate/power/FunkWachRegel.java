package at.greenchili.surfmate.power;

/**
 * 0.1.43.48: WLAN und mobile Daten im Stand nur noch einschalten, wenn es nötig ist.
 *
 * <p>Bisher liefen {@code svc wifi enable} und {@code svc data enable} in jedem 10-s-Takt blind. Jeder Aufruf startet
 * eine eigene Java-VM; gemessen am 22.12.2026: 14,4 s CPU in 148 s, also rund 10 % eines Kerns dauerhaft. Jetzt wird
 * je Takt nur der Zustand gelesen (im eigenen Prozess, sonst {@code settings get}) und geschaltet, wenn
 * <ul>
 *   <li>der Funk aus ist oder der Zustand nicht lesbar ist (dann wie bisher in jedem Takt),</li>
 *   <li>eine neue Standsitzung beginnt, oder</li>
 *   <li>seit dem letzten gelungenen Einschalten {@link #BLIND_MS} vergangen sind. Meldet das Auto den Zustand falsch,
 *       fehlt die Verbindung so höchstens diese Zeit (plus einen Takt).</li>
 * </ul>
 * Rein und ohne Android, je Funkart eine Instanz; nur vom Keep-alive-Faden benutzt.
 */
public final class FunkWachRegel {

    /** Spätestens so oft wird auch bei gemeldetem „an“ eingeschaltet. */
    public static final long BLIND_MS = 5L * 60_000L;

    private long sitzung = Long.MIN_VALUE;
    private long letztesEinschaltenMs;
    private boolean eingeschaltet;
    private boolean warAus;

    /** WLAN laut {@code wifi_on}: 1 = an, 2 = an trotz Flugmodus. 0, 3 (Flugmodus) und alles Unlesbare gelten als aus. */
    public static boolean wlanAn(String ausgabe) {
        String v = ausgabe == null ? "" : ausgabe.trim();
        return "1".equals(v) || "2".equals(v);
    }

    /** Mobilfunk: {@code mobile_data} und {@code mobile_data_always_on}, je eine Zeile, müssen beide 1 sein. */
    public static boolean datenAn(String ausgabe) {
        if (ausgabe == null) return false;
        String[] z = ausgabe.trim().split("\\s+");
        return z.length == 2 && "1".equals(z[0]) && "1".equals(z[1]);
    }

    /** Muss jetzt eingeschaltet werden? {@code jetztMs} ist eine monotone Uhr (elapsedRealtime). */
    public synchronized boolean noetig(long sitzungJetzt, boolean an, long jetztMs) {
        if (sitzungJetzt != sitzung) {
            sitzung = sitzungJetzt;
            eingeschaltet = false;
            warAus = false;
        }
        return !an || !eingeschaltet || jetztMs - letztesEinschaltenMs >= BLIND_MS;
    }

    /** Nur nach einem gelungenen Einschalten aufrufen; nach einem Fehler bleibt der nächste Takt fällig. */
    public synchronized void eingeschaltet(long jetztMs) {
        eingeschaltet = true;
        letztesEinschaltenMs = jetztMs;
    }

    /** Wahr nur beim Wechsel nach „aus“, damit das Protokoll nicht in jedem Takt dieselbe Zeile bekommt. */
    public synchronized boolean ausNeu(boolean an) {
        boolean neu = !an && !warAus;
        warAus = !an;
        return neu;
    }
}
