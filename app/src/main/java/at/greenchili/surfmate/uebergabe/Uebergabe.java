package at.greenchili.surfmate.uebergabe;

import at.greenchili.surfmate.logging.DaemonLogger;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * P3 (06.12.2026): Fahrzeug-Übergabe beim Verkauf – das Löschen selbst (Kern-Prozess). Wird nur nach
 * {@link UebergabeRegel#pruefen} mit {@code OK} gerufen.
 *
 * <p>Jeder Teil läuft für sich; ein Fehler bricht die anderen nicht ab. Das Ergebnis sagt je Teil ehrlich, was
 * gelöscht wurde ({@code erledigt}), was scheiterte ({@code fehler}) und was Panoptes nicht selbst löschen kann
 * ({@code offen}, z. B. BYD-Konto im Auto, Tailscale-Gerät in der Verwaltung). Benutzt nur vorhandene Löschwege;
 * Datenbanken über {@code PerformanceApiHandler.resetKategorien}. Ins Log kommen nur Teilnamen und Zahlen.
 */
public final class Uebergabe {

    private static final DaemonLogger LOG = DaemonLogger.getInstance("Uebergabe");

    private Uebergabe() {}

    /** Reihenfolge: zuerst Zugänge sperren, dann Daten. */
    public static JSONObject ausfuehren(Set<String> teile, long jetztMs) {
        JSONObject r = new JSONObject();
        for (String t : new String[] {UebergabeRegel.KOPPLUNGEN, UebergabeRegel.KONTEN, UebergabeRegel.REGELN,
                UebergabeRegel.FAHRTEN, UebergabeRegel.LADEN, UebergabeRegel.ORTE, UebergabeRegel.AUFNAHMEN,
                UebergabeRegel.SITZ, UebergabeRegel.PROTOKOLLE}) {
            if (!teile.contains(t)) continue;
            Teil e = new Teil();
            try {
                switch (t) {
                    case UebergabeRegel.KOPPLUNGEN: kopplungen(e, jetztMs); break;
                    case UebergabeRegel.KONTEN: konten(e); break;
                    case UebergabeRegel.REGELN: regeln(e); break;
                    case UebergabeRegel.FAHRTEN: kategorien(e, "trips", "mediaTrips"); break;
                    case UebergabeRegel.LADEN: laden(e); break;
                    case UebergabeRegel.ORTE: orte(e, jetztMs); break;
                    case UebergabeRegel.AUFNAHMEN: aufnahmen(e); break;
                    case UebergabeRegel.SITZ: sitz(e); break;
                    case UebergabeRegel.PROTOKOLLE: protokolle(e); break;
                    default: break;
                }
            } catch (Throwable x) {
                e.fehler.add("abbruch:" + x.getClass().getSimpleName());
            }
            try {
                r.put(t, e.json());
            } catch (Exception ignored) { }
            LOG.info("Uebergabe " + t + ": erledigt=" + e.erledigt.size() + " fehler=" + e.fehler.size()
                    + " offen=" + e.offen.size());
        }
        return r;
    }

    static final class Teil {
        final List<String> erledigt = new ArrayList<>();
        final List<String> fehler = new ArrayList<>();
        final List<String> offen = new ArrayList<>();

        void ergebnis(String name, boolean ok) {
            (ok ? erledigt : fehler).add(name);
        }

        JSONObject json() throws Exception {
            return new JSONObject().put("ok", fehler.isEmpty())
                    .put("erledigt", new JSONArray(erledigt))
                    .put("fehler", new JSONArray(fehler))
                    .put("offen", new JSONArray(offen));
        }
    }

    // ── Kopplungen: Handys, PC, Cockpit, Home Assistant, Schlüssel, Passkeys, Push, Brücke ──
    private static void kopplungen(Teil e, long jetzt) {
        at.greenchili.surfmate.auth.Kopplungen k = at.greenchili.surfmate.auth.Kopplungen.get();
        JSONArray alle = k.alle(jetzt);
        int n = 0, f = 0;
        for (int i = 0; i < alle.length(); i++) {
            JSONObject g = alle.optJSONObject(i);
            String id = g == null ? null : g.optString("id", null);
            if (id == null || id.isEmpty()) continue;
            if (k.widerrufen(id) == at.greenchili.surfmate.auth.Kopplungen.WIDERRUFEN) n++;
            else f++;
        }
        e.ergebnis("kopplungen_widerrufen:" + n, f == 0);
        if (f > 0) e.fehler.add("kopplungen_nicht_gespeichert:" + f);
        // Alle Anmeldungen (Web, PC) ungültig: neues Geräte-Geheimnis.
        e.ergebnis("anmeldungen_ungueltig", at.greenchili.surfmate.auth.AuthManager.regenerateToken() != null);
        try {
            at.greenchili.surfmate.auth.AuthManager.invalidateCache();
        } catch (Throwable ignored) { }
    }

    // ── Konten und Zugangsdaten ──
    private static void konten(Teil e) throws Exception {
        e.ergebnis("telegram", at.greenchili.surfmate.telegram.config.UnifiedTelegramConfig.clearAll());
        kategorien(e, "bydCloud", "abrpToken");
        e.ergebnis("pin", at.greenchili.surfmate.auth.PinManager.disable());
        // Abschnitte mit Schlüsseln oder Konten des Besitzers: ganz leeren.
        for (String a : new String[] {"genAi", "spracheCloud", "httpExtern", "webdav", "ha", "community", "fahrtenbuch"}) {
            e.ergebnis("abschnitt:" + a, at.greenchili.surfmate.config.UnifiedConfigManager.replaceSection(a, new JSONObject()));
        }
        // Einzelne Schlüssel in sonst nötigen Abschnitten.
        e.ergebnis("planer_token", at.greenchili.surfmate.config.UnifiedConfigManager.updateValues(
                "planner", java.util.Collections.singletonMap("memberToken", (Object) "")));
        e.ergebnis("karten_schluessel", at.greenchili.surfmate.config.UnifiedConfigManager.updateValues(
                "navMap", java.util.Collections.singletonMap("routingApiKey", (Object) "")));
        // MQTT-Verbindungen (Broker-Zugangsdaten).
        try {
            at.greenchili.surfmate.mqtt.MqttConnectionManager m =
                    at.greenchili.surfmate.daemon.CameraDaemon.getMqttConnectionManager();
            if (m != null && m.getStore() != null) {
                int n = 0;
                for (at.greenchili.surfmate.mqtt.MqttConnectionConfig c : new ArrayList<>(m.getStore().getAll())) {
                    if (m.deleteConnection(c.id)) n++;
                }
                e.erledigt.add("mqtt:" + n);
            }
        } catch (Throwable x) {
            e.fehler.add("mqtt");
        }
        e.ergebnis("wireguard", at.greenchili.surfmate.wireguard.WireGuardStore.delete());
        loesche(e, "wallbox.json");
        loesche(e, at.greenchili.surfmate.wallbox.WallboxEinrichtung.DATEI);   // 0.1.43.41 V-9c Schalter „teilen“
        loesche(e, "ha_geraete.json");
        // Was Panoptes nicht selbst löschen kann:
        e.offen.add("byd_konto_im_auto");           // BYD-App/Konto im Infotainment: BYD-Einstellungen
        e.offen.add("tailscale_geraet_entfernen");  // in der Tailscale-Verwaltung des alten Besitzers
        e.offen.add("hotspot_passwort_aendern");    // Hotspot des Autos: neues Passwort setzen
    }

    // ── Regeln und Aktionsgruppen ──
    private static void regeln(Teil e) {
        int n = 0, f = 0;
        for (String id : new ArrayList<>(at.greenchili.surfmate.automation.Automations.alleLesend().keySet())) {
            if (at.greenchili.surfmate.automation.Automations.deleteAutomation(id)) n++;
            else f++;
        }
        e.ergebnis("regeln:" + n, f == 0);
        JSONArray gruppen = at.greenchili.surfmate.automation.ActionGroups.listJson();
        int g = 0;
        for (int i = 0; i < gruppen.length(); i++) {
            JSONObject o = gruppen.optJSONObject(i);
            if (o != null && at.greenchili.surfmate.automation.ActionGroups.delete(o.optString("id"))) g++;
        }
        e.erledigt.add("aktionsgruppen:" + g);
        // Sicherungskopien mit den alten Regeln
        loesche(e, ".automations/config.json.bak");
        loesche(e, ".automations/action_groups.json.bak");
    }

    // ── Laden ──
    private static void laden(Teil e) throws Exception {
        kategorien(e, "socHistory", "soh");
        for (String d : new String[] {"ladekurve.json", "ladeplan.json", "ladeplan_zustand.json", "abfahrt_klima.json",
                "abfahrt_akku.json",
                "surfmate_charging_lifecycle.json"}) loesche(e, d);
        e.offen.add("tarife_mit_ort");  // Tarif-Zonen in den Lade-Einstellungen bleiben, bitte dort prüfen
    }

    // ── Orte ──
    private static void orte(Teil e, long jetzt) {
        int n = 0, f = 0;
        try {
            JSONArray l = at.greenchili.surfmate.orte.OrteDaemon.listeOhneAbgleich();
            for (int i = 0; i < l.length(); i++) {
                JSONObject o = l.optJSONObject(i);
                if (o == null) continue;
                try {
                    at.greenchili.surfmate.orte.OrteDaemon.dienst().loeschen(o.optString("id"), jetzt);
                    n++;
                } catch (Throwable x) {
                    f++;
                }
            }
        } catch (Throwable x) {
            f++;
        }
        e.ergebnis("orte:" + n, f == 0);
        try {
            at.greenchili.surfmate.surveillance.SafeLocationManager s =
                    at.greenchili.surfmate.surveillance.SafeLocationManager.getInstance();
            int z = 0;
            for (at.greenchili.surfmate.surveillance.SafeLocation l : new ArrayList<>(s.getZones())) {
                if (s.removeZone(l.getId())) z++;
            }
            e.erledigt.add("ruhezonen:" + z);
        } catch (Throwable x) {
            e.fehler.add("ruhezonen");
        }
        loesche(e, "geocache.json");
        loesche(e, "gps_cache.json");
        e.offen.add("karte_suchverlauf_app");   // gespeicherte Ziele/Suchen der Karte liegen im App-Speicher
    }

    // ── Aufnahmen und Ereignis-Clips ──
    private static void aufnahmen(Teil e) throws Exception {
        kategorien(e, "mediaRecordings", "mediaSurveillance", "mediaProximity");
        int n = 0;
        try {
            for (File d : at.greenchili.surfmate.storage.StorageManager.getInstance().getAllEreignisDirs()) {
                n += ordnerLeeren(d);
            }
            e.erledigt.add("ereignis_clips:" + n);
        } catch (Throwable x) {
            e.fehler.add("ereignis_clips");
        }
    }

    // ── Sitzpositionen ──
    private static void sitz(Teil e) {
        at.greenchili.surfmate.byd.PositionStore s = at.greenchili.surfmate.byd.PositionStore.getInstance();
        JSONArray l = s.list();
        int n = 0, f = 0;
        List<String> ids = new ArrayList<>();
        for (int i = 0; i < l.length(); i++) {
            JSONObject p = l.optJSONObject(i);
            if (p != null) ids.add(p.optString("id"));
        }
        for (String id : ids) {
            if (s.remove(id)) n++;
            else f++;
        }
        e.ergebnis("sitzpositionen:" + n, f == 0);
    }

    // ── Protokolle, Verläufe, Dateiablage ──
    private static void protokolle(Teil e) throws Exception {
        kategorien(e, "dataUsage");
        try {
            int n = at.greenchili.surfmate.notifications.NotificationStore.getInstance().clear(0L, Long.MAX_VALUE);
            e.erledigt.add("meldungen:" + n);
        } catch (Throwable x) {
            e.fehler.add("meldungen");
        }
        for (String o : new String[] {"befehlslog", "gewohnheiten", "dateien", "support"}) {
            try {
                e.erledigt.add(o + ":" + ordnerLeeren(new File(at.greenchili.surfmate.util.DaemonStorage.path(o))));
            } catch (Throwable x) {
                e.fehler.add(o);
            }
        }
    }

    /** Kategorien über den einen vorhandenen Löschweg. */
    private static void kategorien(Teil e, String... kat) throws Exception {
        JSONObject res = at.greenchili.surfmate.server.PerformanceApiHandler.resetKategorien(new JSONArray(kat));
        for (String k : kat) {
            JSONObject o = res.optJSONObject(k);
            e.ergebnis(k, o != null && o.optBoolean("success", false));
        }
    }

    /** Datei im Panoptes-Ordner löschen (fehlt sie, ist das auch gut). */
    private static void loesche(Teil e, String rel) {
        try {
            File f = new File(at.greenchili.surfmate.util.DaemonStorage.path(rel));
            e.ergebnis("datei:" + rel, !f.exists() || f.delete());
        } catch (Throwable x) {
            e.fehler.add("datei:" + rel);
        }
    }

    /** Dateien eines Ordners löschen (eine Ebene tief, keine Links verfolgt). Anzahl der gelöschten Dateien. */
    static int ordnerLeeren(File d) {
        if (d == null || !d.isDirectory()) return 0;
        int n = 0;
        File[] l = d.listFiles();
        if (l == null) return 0;
        for (File f : l) {
            try {
                if (java.nio.file.Files.isSymbolicLink(f.toPath())) continue;
                if (f.isDirectory()) {
                    n += ordnerLeeren(f);
                    if (f.delete()) continue;
                } else if (f.delete()) {
                    n++;
                }
            } catch (Throwable ignored) { }
        }
        return n;
    }
}
