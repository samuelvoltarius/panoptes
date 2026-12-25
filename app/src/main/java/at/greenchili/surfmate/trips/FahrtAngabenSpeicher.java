package at.greenchili.surfmate.trips;

import org.json.JSONArray;
import org.json.JSONObject;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * 0.1.43.51: Ablage der {@link FahrtAngaben} in der Fahrten-Datenbank, in ZWEI EIGENEN Tabellen. Die Tabelle
 * {@code trips} bleibt unberührt: Ältere Fassungen (0.1.43.50) sehen die neuen Tabellen nicht und arbeiten weiter,
 * und keine Umstellung kann eine Fahrt beschädigen. Schlüssel ist die Startzeit der Fahrt (nicht die Nummer): Sie
 * bleibt nach Wiederherstellung aus Sicherung oder Aufzeichnung gleich (±1 s, wie die Wiederherstellung selbst).
 */
public final class FahrtAngabenSpeicher {

    /** Gleiche Fahrt, wenn die Startzeit höchstens so weit abweicht (wie {@code TripDatabase.hasRowNearStartTime}). */
    static final long TOLERANZ_MS = 1000;

    private FahrtAngabenSpeicher() {}

    /** Legt fehlende Tabellen an. Beliebig oft aufrufbar; nach einem Abbruch ergänzt der nächste Start den Rest. */
    static void tabellen(Statement st) throws Exception {
        st.execute("CREATE TABLE IF NOT EXISTS trip_angaben ("
                + "start_ms BIGINT PRIMARY KEY,"
                + "art VARCHAR(16) DEFAULT '' NOT NULL,"
                + "zweck VARCHAR(255) DEFAULT '' NOT NULL,"
                + "von VARCHAR(255) DEFAULT '' NOT NULL,"
                + "nach VARCHAR(255) DEFAULT '' NOT NULL,"
                + "eingetragen BIGINT DEFAULT 0 NOT NULL,"
                + "geaendert BIGINT DEFAULT 0 NOT NULL)");
        st.execute("CREATE TABLE IF NOT EXISTS trip_angaben_protokoll ("
                + "id IDENTITY PRIMARY KEY,"
                + "start_ms BIGINT NOT NULL,"
                + "zeit BIGINT NOT NULL,"
                + "feld VARCHAR(16) NOT NULL,"
                + "alt VARCHAR(255) DEFAULT '' NOT NULL,"
                + "neu VARCHAR(255) DEFAULT '' NOT NULL)");
        st.execute("CREATE INDEX IF NOT EXISTS idx_angaben_protokoll_start ON trip_angaben_protokoll(start_ms)");
    }

    /** Angaben im Zeitraum (Startzeit → Angaben), mit {@link #TOLERANZ_MS} Rand. */
    public static TreeMap<Long, FahrtAngaben> lesen(TripDatabase db, long vonMs, long bisMs) throws Exception {
        return db.importLesen(c -> lesen(c, vonMs, bisMs));
    }

    private static TreeMap<Long, FahrtAngaben> lesen(Connection c, long vonMs, long bisMs) throws Exception {
        TreeMap<Long, FahrtAngaben> m = new TreeMap<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT start_ms, art, zweck, von, nach, eingetragen, geaendert"
                + " FROM trip_angaben WHERE start_ms >= ? AND start_ms <= ?")) {
            ps.setLong(1, vonMs - TOLERANZ_MS);
            ps.setLong(2, bisMs + TOLERANZ_MS);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    m.put(rs.getLong(1), new FahrtAngaben(rs.getString(2), rs.getString(3), rs.getString(4),
                            rs.getString(5), rs.getLong(6), rs.getLong(7)));
                }
            }
        }
        return m;
    }

    /** Schlüssel der Angaben zu einer Fahrt (genau oder nächster innerhalb der Toleranz), sonst null. */
    static Long schluessel(TreeMap<Long, ?> m, long startMs) {
        if (m.containsKey(startMs)) return startMs;
        Long a = m.floorKey(startMs), b = m.ceilingKey(startMs);
        long da = a == null ? Long.MAX_VALUE : startMs - a, db = b == null ? Long.MAX_VALUE : b - startMs;
        Long k = da <= db ? a : b;
        return Math.min(da, db) <= TOLERANZ_MS ? k : null;
    }

    static FahrtAngaben zu(TreeMap<Long, FahrtAngaben> m, long startMs) {
        Long k = schluessel(m, startMs);
        return k == null ? FahrtAngaben.LEER : m.get(k);
    }

    /** Neuer Stand samt Protokoll in EINER Transaktion; null = ungültige Art (nichts geschrieben). */
    static FahrtAngaben speichern(TripDatabase db, long startMs, JSONObject req, boolean orteAn, long jetzt) throws Exception {
        return db.importArbeit(c -> {
            TreeMap<Long, FahrtAngaben> m = lesen(c, startMs, startMs);
            Long vorhanden = schluessel(m, startMs);
            long key = vorhanden == null ? startMs : vorhanden;
            FahrtAngaben alt = vorhanden == null ? FahrtAngaben.LEER : m.get(vorhanden);
            FahrtAngaben neu = FahrtAngaben.anwenden(alt, req, orteAn, jetzt);
            if (neu == null) return null;
            List<FahrtAngaben.Aenderung> l = FahrtAngaben.unterschiede(key, alt, neu, jetzt);
            if (l.isEmpty()) return alt;
            schreibe(c, key, neu);
            if (!neu.dienstlich()) ortsTexteLeeren(c, key);
            for (FahrtAngaben.Aenderung a : l) protokolliere(c, a);
            return neu;
        });
    }

    private static void schreibe(Connection c, long key, FahrtAngaben a) throws Exception {
        try (PreparedStatement ps = c.prepareStatement("MERGE INTO trip_angaben"
                + " (start_ms, art, zweck, von, nach, eingetragen, geaendert) KEY (start_ms) VALUES (?, ?, ?, ?, ?, ?, ?)")) {
            ps.setLong(1, key);
            ps.setString(2, a.art);
            ps.setString(3, a.zweck);
            ps.setString(4, a.von);
            ps.setString(5, a.nach);
            ps.setLong(6, a.eingetragen);
            ps.setLong(7, a.geaendert);
            ps.executeUpdate();
        }
    }

    private static void protokolliere(Connection c, FahrtAngaben.Aenderung a) throws Exception {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO trip_angaben_protokoll (start_ms, zeit, feld, alt, neu) VALUES (?, ?, ?, ?, ?)")) {
            ps.setLong(1, a.startMs);
            ps.setLong(2, a.zeit);
            ps.setString(3, a.feld);
            ps.setString(4, a.alt);
            ps.setString(5, a.neu);
            ps.executeUpdate();
        }
    }

    /** Ortsnamen einer Fahrt auch aus alten Protokollzeilen nehmen; dass sich etwas geändert hat, bleibt sichtbar. */
    private static void ortsTexteLeeren(Connection c, long key) throws Exception {
        try (PreparedStatement ps = c.prepareStatement("UPDATE trip_angaben_protokoll SET alt = '', neu = ''"
                + " WHERE start_ms = ? AND feld IN ('von', 'nach')")) {
            ps.setLong(1, key);
            ps.executeUpdate();
        }
    }

    /** Änderungsprotokoll für Fahrten im Zeitraum, älteste zuerst. */
    static List<FahrtAngaben.Aenderung> protokoll(TripDatabase db, long vonMs, long bisMs) throws Exception {
        return db.importLesen(c -> {
            List<FahrtAngaben.Aenderung> l = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement("SELECT start_ms, zeit, feld, alt, neu FROM trip_angaben_protokoll"
                    + " WHERE start_ms >= ? AND start_ms <= ? ORDER BY zeit, id")) {
                ps.setLong(1, vonMs - TOLERANZ_MS);
                ps.setLong(2, bisMs + TOLERANZ_MS);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        l.add(new FahrtAngaben.Aenderung(rs.getLong(1), rs.getLong(2), rs.getString(3),
                                rs.getString(4), rs.getString(5)));
                    }
                }
            }
            return l;
        });
    }

    /** Zuletzt benutzte Zwecke als Vorschlag, neueste zuerst. */
    static List<String> letzteZwecke(TripDatabase db, int max) throws Exception {
        return db.importLesen(c -> {
            List<String> l = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement("SELECT zweck, MAX(geaendert) g FROM trip_angaben"
                    + " WHERE zweck <> '' GROUP BY zweck ORDER BY g DESC LIMIT ?")) {
                ps.setInt(1, max);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) l.add(rs.getString(1));
                }
            }
            return l;
        });
    }

    /**
     * Der Nutzer hat die Fahrt gelöscht: Zweck und Orte verschwinden, auch aus dem Protokoll. War sie dienstlich,
     * bleibt eine Zeile „gelöscht“ ohne Inhalt.
     */
    static void fahrtGeloescht(TripDatabase db, long startMs, long jetzt) throws Exception {
        db.importArbeit(c -> {
            TreeMap<Long, FahrtAngaben> m = lesen(c, startMs, startMs);
            Long key = schluessel(m, startMs);
            if (key == null) return null;
            boolean dienst = m.get(key).dienstlich();
            for (String sql : new String[]{"DELETE FROM trip_angaben WHERE start_ms = ?",
                    dienst ? "UPDATE trip_angaben_protokoll SET alt = '', neu = '' WHERE start_ms = ? AND feld <> 'art'"
                            : "DELETE FROM trip_angaben_protokoll WHERE start_ms = ?"}) {
                try (PreparedStatement ps = c.prepareStatement(sql)) {
                    ps.setLong(1, key);
                    ps.executeUpdate();
                }
            }
            if (dienst) protokolliere(c, new FahrtAngaben.Aenderung(key, jetzt, "geloescht", "", ""));
            return null;
        });
    }

    /** Alle eingetragenen Orte entfernen (Knopf in den Einstellungen). @return betroffene Fahrten */
    static int orteLoeschen(TripDatabase db) throws Exception {
        return db.importArbeit(c -> {
            try (Statement st = c.createStatement()) {
                int n = st.executeUpdate("UPDATE trip_angaben SET von = '', nach = '' WHERE von <> '' OR nach <> ''");
                st.executeUpdate("UPDATE trip_angaben_protokoll SET alt = '', neu = '' WHERE feld IN ('von', 'nach')");
                return n;
            }
        });
    }

    /** „Alle Fahrtdaten löschen“: auch die Angaben. */
    static void allesLoeschen(Statement st) throws Exception {
        st.executeUpdate("DELETE FROM trip_angaben");
        st.executeUpdate("DELETE FROM trip_angaben_protokoll");
    }

    // ------------------------------------------------------------------ Sicherung (nie mit Orten)

    /** Angaben für die Sicherung, Startzeit → {art, zweck, eingetragen, geaendert, protokoll}. Orte bleiben draußen. */
    static TreeMap<Long, JSONObject> sicherung(TripDatabase db) throws Exception {
        TreeMap<Long, FahrtAngaben> m = lesen(db, 0, Long.MAX_VALUE - TOLERANZ_MS);
        TreeMap<Long, JSONObject> aus = new TreeMap<>();
        for (Map.Entry<Long, FahrtAngaben> e : m.entrySet()) aus.put(e.getKey(), e.getValue().json(false).put("protokoll", new JSONArray()));
        for (FahrtAngaben.Aenderung a : protokoll(db, 0, Long.MAX_VALUE - TOLERANZ_MS)) {
            JSONObject o = aus.get(a.startMs);
            if (o == null || "von".equals(a.feld) || "nach".equals(a.feld)) continue;
            o.getJSONArray("protokoll").put(new JSONObject().put("zeit", a.zeit).put("feld", a.feld).put("alt", a.alt).put("neu", a.neu));
        }
        return aus;
    }

    /** Aus der Sicherung ergänzen, nur wo noch nichts eingetragen ist. @return ergänzte Fahrten */
    static int wiederherstellen(TripDatabase db, Map<Long, JSONObject> angaben) throws Exception {
        if (angaben.isEmpty()) return 0;
        return db.importArbeit(c -> {
            int n = 0;
            for (Map.Entry<Long, JSONObject> e : angaben.entrySet()) {
                long key = e.getKey();
                JSONObject o = e.getValue();
                if (schluessel(lesen(c, key, key), key) != null) continue;
                String art = o.optString("art", "");
                if (!FahrtAngaben.artGueltig(art) || art.isEmpty()) continue;
                String zweck = FahrtAngaben.DIENSTLICH.equals(art)
                        ? FahrtAngaben.text(o.optString("zweck", ""), FahrtAngaben.ZWECK_MAX) : "";
                schreibe(c, key, new FahrtAngaben(art, zweck, "", "", o.optLong("eingetragen"), o.optLong("geaendert")));
                JSONArray p = o.optJSONArray("protokoll");
                for (int i = 0; p != null && i < p.length(); i++) {
                    JSONObject z = p.optJSONObject(i);
                    String feld = z == null ? "" : z.optString("feld", "");
                    if (!"art".equals(feld) && !"zweck".equals(feld)) continue;
                    protokolliere(c, new FahrtAngaben.Aenderung(key, z.optLong("zeit"), feld,
                            FahrtAngaben.text(z.optString("alt", ""), FahrtAngaben.ZWECK_MAX),
                            FahrtAngaben.text(z.optString("neu", ""), FahrtAngaben.ZWECK_MAX)));
                }
                n++;
            }
            return n;
        });
    }
}
