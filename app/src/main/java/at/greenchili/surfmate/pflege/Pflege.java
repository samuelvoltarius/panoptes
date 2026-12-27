package at.greenchili.surfmate.pflege;

import at.greenchili.surfmate.config.UnifiedConfigManager;
import at.greenchili.surfmate.logging.DaemonLogger;
import at.greenchili.surfmate.server.Messages;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;

/**
 * 0.1.43.51 Wartung und Räder: Speicher (Konfig-Abschnitt {@code pflege}) und Erinnerung. Geprüft wird nur beim Ausschalten
 * des Autos ({@link #beiAccAus()}), kein Zeitgeber, kein Wachhalten. Fällig wird je Termin einmal „bald“ und einmal „fällig“
 * gemeldet (Kategorie {@link #KATEGORIE}, INFO, nur Handy-Benachrichtigung). 0.1.43.59: ebenso der {@link ServiceRest} vom
 * Auto, wenn {@code serviceErinnern} eingeschaltet ist (ab Werk aus).
 */
public final class Pflege {

    private static final DaemonLogger logger = DaemonLogger.getInstance("Pflege");
    public static final String ABSCHNITT = "pflege", KATEGORIE = "pflege.faellig";
    private static final Object SPERRE = new Object();

    /** Umgebung für Tests. */
    interface Umgebung {
        JSONObject laden();

        boolean speichern(JSONObject abschnitt);

        /** Kilometerstand oder {@code <= 0}. */
        double km();

        LocalDate heute();

        void melden(String titel, String text);

        /** Service-Rest vom Auto oder null. */
        default ServiceRest service() { return null; }
    }

    private static final Umgebung ECHT = new Umgebung() {
        @Override public JSONObject laden() {
            return UnifiedConfigManager.loadConfig().optJSONObject(ABSCHNITT);
        }

        @Override public boolean speichern(JSONObject a) {
            return UnifiedConfigManager.updateSection(ABSCHNITT, a);
        }

        @Override public double km() {
            return kmJetzt();
        }

        @Override public LocalDate heute() {
            return LocalDate.now();
        }

        @Override public ServiceRest service() {
            return ServiceRestLeser.echt().jetzt(System.currentTimeMillis());
        }

        @Override public void melden(String titel, String text) {
            at.greenchili.surfmate.notifications.NotificationBus.get().publish(
                    new at.greenchili.surfmate.notifications.NotificationEvent(KATEGORIE,
                            at.greenchili.surfmate.notifications.NotificationEvent.Severity.INFO, titel, text,
                            "pflege", "/local/trips.html#pflege", null));
        }
    };

    private final Umgebung u;

    Pflege(Umgebung u) {
        this.u = u;
    }

    public static Pflege echt() {
        return new Pflege(ECHT);
    }

    /** Kilometerstand vom Auto, sonst Ende der letzten aufgezeichneten Fahrt; {@code <= 0} = unbekannt. */
    public static double kmJetzt() {
        try {
            double km = at.greenchili.surfmate.trips.OdometerReader.getInstance().readOdometerKm();
            if (PflegeRegel.kmGueltig(km)) return km;
            at.greenchili.surfmate.trips.TripAnalyticsManager m =
                    at.greenchili.surfmate.daemon.CameraDaemon.getTripAnalyticsManager();
            if (m == null || m.getDatabase() == null) return 0;
            for (at.greenchili.surfmate.trips.TripRecord t : m.getDatabase().getTripsBetween(0, Long.MAX_VALUE, 20, 0)) {
                if (PflegeRegel.kmGueltig(t.odometerEndKm)) return t.odometerEndKm;
            }
        } catch (Throwable t) {
            logger.warn("Kilometerstand: " + t.getClass().getSimpleName());
        }
        return 0;
    }

    /** Vorhandenes Ereignis „Auto aus“; eigener kurzer Thread, damit das Ausschalten auf nichts wartet. */
    public static void beiAccAus() {
        try {
            JSONObject a = ECHT.laden();
            JSONArray e = a == null ? null : a.optJSONArray("eintraege");
            if ((e == null || e.length() == 0) && !serviceErinnern(a)) return;
            Thread t = new Thread(() -> {
                try {
                    echt().erinnern();
                } catch (Throwable f) {
                    logger.warn("Erinnerung: " + f.getClass().getSimpleName());
                }
            }, "pflege-erinnerung");
            t.setDaemon(true);
            t.start();
        } catch (Throwable f) {
            logger.warn("Erinnerung: " + f.getClass().getSimpleName());
        }
    }

    private static boolean serviceErinnern(JSONObject a) {
        return a != null && a.optBoolean("serviceErinnern", false);
    }

    private static JSONArray liste(JSONObject a, String name) {
        JSONArray l = a == null ? null : a.optJSONArray(name);
        return l == null ? new JSONArray() : l;
    }

    /** Fällige Einträge einmal je Stufe melden. @return Zahl der gemeldeten Einträge */
    int erinnern() throws JSONException {
        synchronized (SPERRE) {
            JSONObject a = u.laden(), sichern = new JSONObject();
            JSONArray alt = liste(a, "eintraege"), neu = new JSONArray();
            double km = u.km();
            LocalDate heute = u.heute();
            StringBuilder text = new StringBuilder();
            int n = 0;
            for (int i = 0; i < alt.length(); i++) {
                JSONObject e = alt.optJSONObject(i);
                if (e == null) continue;
                e = new JSONObject(e.toString());
                String stufe = PflegeRegel.stufe(e, heute, km);
                if (PflegeRegel.erinnern(e, stufe)) {
                    e.put("gemeldet", PflegeRegel.marke(e, stufe));
                    text.append(n++ == 0 ? "" : ", ").append(PflegeRegel.FAELLIG.equals(stufe)
                            ? Messages.text("notifications.pflege_faellig", "{0}: due", e.optString("name"))
                            : Messages.text("notifications.pflege_bald", "{0}: due soon", e.optString("name")));
                }
                neu.put(e);
            }
            if (n > 0) sichern.put("eintraege", neu);
            ServiceRest s = serviceErinnern(a) ? u.service() : null;
            String vorher = a == null ? "" : a.optString("serviceGemeldet", "");
            if (s != null && !s.stufe().equals(vorher.isEmpty() ? PflegeRegel.OK : vorher)) {
                String stufe = s.stufe();
                sichern.put("serviceGemeldet", PflegeRegel.OK.equals(stufe) ? "" : stufe);   // nach dem Service wieder scharf
                if (!PflegeRegel.OK.equals(stufe)) {
                    String name = Messages.text("notifications.pflege_service", "Service");
                    text.append(n++ == 0 ? "" : ", ").append(PflegeRegel.FAELLIG.equals(stufe)
                            ? Messages.text("notifications.pflege_faellig", "{0}: due", name)
                            : Messages.text("notifications.pflege_bald", "{0}: due soon", name));
                }
            }
            if (sichern.length() == 0) return 0;
            // erst merken, dann melden: lieber eine Erinnerung zu wenig als bei jedem Abstellen dieselbe
            if (!u.speichern(sichern) || n == 0) return 0;
            u.melden(Messages.text("notifications.pflege_titel", "Car care"), text.toString());
            return n;
        }
    }

    // ------------------------------------------------------------------ Oberfläche

    JSONObject stand() throws JSONException {
        JSONObject a = u.laden();
        double km = u.km();
        LocalDate heute = u.heute();
        JSONArray e = new JSONArray(), r = new JSONArray();
        for (int i = 0; i < liste(a, "eintraege").length(); i++) {
            JSONObject o = liste(a, "eintraege").optJSONObject(i);
            if (o == null) continue;
            o = new JSONObject(o.toString());
            o.remove("gemeldet");
            LocalDate d = PflegeRegel.datum(o.optString("datum", ""));
            double ziel = o.optDouble("km", 0);
            o.put("stufe", PflegeRegel.stufe(o, heute, km));
            o.put("restTage", d == null ? JSONObject.NULL : ChronoUnit.DAYS.between(heute, d));
            o.put("restKm", PflegeRegel.kmGueltig(ziel) && PflegeRegel.kmGueltig(km) ? Math.round(ziel - km) : JSONObject.NULL);
            e.put(o);
        }
        for (int i = 0; i < liste(a, "raeder").length(); i++) {
            JSONObject o = liste(a, "raeder").optJSONObject(i);
            if (o == null) continue;
            r.put(new JSONObject().put("id", o.optString("id")).put("name", o.optString("name"))
                    .put("km", Math.round(PflegeRegel.radKm(o, km))).put("montiert", PflegeRegel.montiert(o))
                    .put("seitDatum", o.optString("seitDatum", "")));
        }
        ServiceRest s = u.service();
        return new JSONObject().put("ok", true).put("service", s == null ? JSONObject.NULL : s.alsJson())
                .put("serviceErinnern", serviceErinnern(a)).put("km", PflegeRegel.kmGueltig(km) ? Math.round(km) : JSONObject.NULL)
                .put("eintraege", e).put("raeder", r);
    }

    /** Ändert den Stand; Rückgabe: null = gut, sonst Grund. */
    String aendern(String was, JSONObject req) throws JSONException {
        synchronized (SPERRE) {
            JSONObject a = u.laden();
            if ("service".equals(was)) {
                if (!(req.opt("an") instanceof Boolean)) return "eingabe";
                return u.speichern(new JSONObject().put("serviceErinnern", req.getBoolean("an")).put("serviceGemeldet", ""))
                        ? null : "speichern";
            }
            boolean raeder = was.startsWith("rad");
            String name = raeder ? "raeder" : "eintraege", id = req.optString("id", "");
            JSONArray l = new JSONArray(liste(a, name).toString());
            int i = PflegeRegel.index(l, id);
            // von Hand eingetragener Kilometerstand gilt vor dem gelesenen
            double km = req.has("kmStand") ? req.optDouble("kmStand", Double.NaN) : u.km();
            if (req.has("kmStand") && !PflegeRegel.kmGueltig(km)) return "eingabe";
            JSONObject neu;
            switch (was) {
                case "eintrag":
                case "rad":
                    if (!id.isEmpty() && i < 0) return "unbekannt";
                    if (i < 0 && l.length() >= (raeder ? PflegeRegel.RAEDER_MAX : PflegeRegel.EINTRAEGE_MAX)) return "voll";
                    String kennung = i < 0 ? Long.toHexString(new java.security.SecureRandom().nextLong()) : id;
                    neu = raeder ? PflegeRegel.rad(l.optJSONObject(i), req, kennung, km)
                            : PflegeRegel.eintrag(l.optJSONObject(i), req, kennung);
                    if (neu == null) return "eingabe";
                    if (i < 0) l.put(neu);
                    else l.put(i, neu);
                    break;
                case "erledigt":
                    if (i < 0) return "unbekannt";
                    l.put(i, PflegeRegel.erledigt(l.getJSONObject(i), u.heute(), km));
                    break;
                case "loeschen":
                case "rad-loeschen":
                    if (i < 0) return "unbekannt";
                    l.remove(i);
                    break;
                case "rad-montieren":
                    if (!PflegeRegel.kmGueltig(km)) return "km_fehlt";
                    l = PflegeRegel.montieren(l, id, km, u.heute());
                    if (l == null) return "unbekannt";
                    break;
                default:
                    return "unbekannt";
            }
            return u.speichern(new JSONObject().put(name, l)) ? null : "speichern";
        }
    }
}
