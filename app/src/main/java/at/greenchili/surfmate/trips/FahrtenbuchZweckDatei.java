package at.greenchili.surfmate.trips;

import at.greenchili.surfmate.server.Messages;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * 0.1.43.51: Fahrtenbuch mit privat/dienstlich, Zweck und Kilometerstand als eigene Datei (CSV oder Druckansicht). Die
 * bisherige Datei ({@link FahrtenbuchDatei}, auch für Kopplungen) bleibt unverändert und ohne diese Angaben.
 *
 * <p>Private Fahrten stehen nur mit Kilometern da. Start und Ziel erscheinen nur bei dienstlichen Fahrten und nur mit
 * eingeschaltetem Schalter. Kilometer, die Panoptes nicht aufgezeichnet hat, stehen als eigene Zeile und zählen nie zum
 * Kilometergeld. Panoptes verspricht nicht, dass ein Finanzamt die Datei anerkennt.
 */
final class FahrtenbuchZweckDatei {

    private FahrtenbuchZweckDatei() {}

    static final String LUECKE = "luecke";

    static final class Zeile {
        long start, ende, eingetragen;
        double kmStart, kmEnde, km, geld;
        String art = "", zweck = "", von = "", nach = "";
        int aenderungen;
        KilometerLuecke luecke;
    }

    static final class Blatt {
        final List<Zeile> zeilen = new ArrayList<>();
        final List<FahrtAngaben.Aenderung> protokoll = new ArrayList<>();
        double kmDienst, kmPrivat, kmOffen, kmLuecke, geld, satz;
        int offen;
        String waehrung = "";
        boolean orte;
    }

    static double km1(double km) {
        return km > 0 ? Math.round(km * 10) / 10.0 : 0;
    }

    /** Zeilen und Summen, älteste zuerst. Fahrten ohne Ende bleiben draußen. */
    static Blatt blatt(List<TripRecord> fahrten, TreeMap<Long, FahrtAngaben> angaben, List<KilometerLuecke> luecken,
                       List<FahrtAngaben.Aenderung> protokoll, FahrtenbuchEinstellung e) {
        Blatt b = new Blatt();
        b.satz = e.satz;
        b.waehrung = e.waehrung;
        b.orte = e.orte;
        Map<Long, Integer> spaeter = new HashMap<>();   // Änderungen nach der ersten Eintragung
        for (FahrtAngaben.Aenderung a : protokoll) {
            boolean ort = "von".equals(a.feld) || "nach".equals(a.feld);
            if (ort && !e.orte) continue;
            b.protokoll.add(a);
            FahrtAngaben f = angaben.get(a.startMs);
            if (f != null && a.zeit > f.eingetragen) spaeter.merge(a.startMs, 1, Integer::sum);
        }
        for (TripRecord t : fahrten) {
            if (t.endTime <= 0) continue;
            Long key = FahrtAngabenSpeicher.schluessel(angaben, t.startTime);
            FahrtAngaben a = key == null ? FahrtAngaben.LEER : angaben.get(key);
            Zeile z = new Zeile();
            z.start = t.startTime;
            z.ende = t.endTime;
            z.kmStart = KilometerLuecke.gueltig(t.odometerStartKm) ? t.odometerStartKm : 0;
            z.kmEnde = KilometerLuecke.gueltig(t.odometerEndKm) ? t.odometerEndKm : 0;
            z.km = km1(t.distanceKm);
            z.art = a.art;
            z.zweck = a.zweck;
            z.eingetragen = a.eingetragen;
            z.aenderungen = key == null ? 0 : spaeter.getOrDefault(key, 0);
            if (a.dienstlich()) {
                if (e.orte) {
                    z.von = a.von;
                    z.nach = a.nach;
                }
                z.geld = FahrtAngaben.kilometergeld(z.km, e.satz);
                b.kmDienst += z.km;
                b.geld += z.geld;
            } else if (FahrtAngaben.PRIVAT.equals(a.art)) {
                b.kmPrivat += z.km;
            } else {
                b.kmOffen += z.km;
                b.offen++;
            }
            b.zeilen.add(z);
        }
        for (KilometerLuecke l : luecken) {
            Zeile z = new Zeile();
            z.start = l.vonMs;
            z.ende = l.bisMs;
            z.kmStart = l.kmVon;
            z.kmEnde = l.kmBis;
            z.km = km1(l.km());
            z.art = LUECKE;
            z.luecke = l;
            b.kmLuecke += z.km;
            b.zeilen.add(z);
        }
        b.zeilen.sort((x, y) -> Long.compare(x.start, y.start));
        b.geld = Math.round(b.geld * 100) / 100.0;
        return b;
    }

    // ------------------------------------------------------------------ Ausgabe

    private static String t(String k, String rueckfall, Object... a) {
        return Messages.text("fahrtenbuch_zweck." + k, rueckfall, a);
    }

    static String art(String a) {
        if (FahrtAngaben.DIENSTLICH.equals(a)) return t("dienstlich", "Business");
        if (FahrtAngaben.PRIVAT.equals(a)) return t("privat", "Private");
        if (LUECKE.equals(a)) return t("luecke", "Not recorded");
        return "";
    }

    static List<String> kopf(boolean orte) {
        List<String> k = new ArrayList<>();
        k.add(t("spalte.datum", "Date"));
        k.add(t("spalte.beginn", "Departure"));
        k.add(t("spalte.ende", "Arrival"));
        k.add(t("spalte.km_start", "Odometer start"));
        k.add(t("spalte.km_ende", "Odometer end"));
        k.add(t("spalte.km", "km"));
        k.add(t("spalte.art", "Type"));
        k.add(t("spalte.zweck", "Purpose"));
        if (orte) {
            k.add(t("spalte.von", "From"));
            k.add(t("spalte.nach", "To"));
        }
        k.add(t("spalte.geld", "Mileage allowance"));
        k.add(t("spalte.eingetragen", "Entered on"));
        k.add(t("spalte.geaendert", "Later changes"));
        return k;
    }

    static List<String> felder(Zeile z, boolean orte, ZoneId zone, char komma) {
        List<String> f = new ArrayList<>();
        f.add(z.start > 0 ? zeit(z.start, zone, "yyyy-MM-dd") : "");
        // eine Lücke hat keine Abfahrtszeit, nur einen Rahmen
        f.add(LUECKE.equals(z.art) || z.start <= 0 ? "" : zeit(z.start, zone, "HH:mm"));
        f.add(LUECKE.equals(z.art) ? "" : zeit(z.ende, zone, "HH:mm"));
        f.add(z.kmStart > 0 ? FahrtenbuchDatei.zahl(z.kmStart, 1, komma) : "");
        f.add(z.kmEnde > 0 ? FahrtenbuchDatei.zahl(z.kmEnde, 1, komma) : "");
        f.add(FahrtenbuchDatei.zahl(z.km, 1, komma));
        f.add(art(z.art));
        f.add(z.luecke == null ? z.zweck : t("zwischen", "between {0} and {1}",
                zeit(z.luecke.vonMs, zone, "yyyy-MM-dd HH:mm"), zeit(z.luecke.bisMs, zone, "yyyy-MM-dd HH:mm")));
        if (orte) {
            f.add(z.von);
            f.add(z.nach);
        }
        f.add(z.geld > 0 ? geld(z.geld, komma) : "");
        f.add(z.eingetragen > 0 ? zeit(z.eingetragen, zone, "yyyy-MM-dd") : "");
        f.add(z.aenderungen > 0 ? String.valueOf(z.aenderungen) : "");
        return f;
    }

    static String geld(double v, char komma) {
        String s = String.format(java.util.Locale.ROOT, "%.2f", v);
        return komma == '.' ? s : s.replace('.', komma);
    }

    private static String zeit(long ms, ZoneId zone, String muster) {
        return Instant.ofEpochMilli(ms).atZone(zone).format(DateTimeFormatter.ofPattern(muster));
    }

    /** CSV-Feld: immer sicher für Tabellenprogramme (Text, der wie eine Formel beginnt, bleibt Text). */
    static String csvFeld(String s, char trenn) {
        String v = s == null ? "" : s;
        if (!v.isEmpty() && "=+-@".indexOf(v.charAt(0)) >= 0) v = "'" + v;
        if (v.indexOf(trenn) < 0 && v.indexOf('"') < 0 && v.indexOf('\n') < 0 && v.indexOf('\r') < 0) return v;
        return "\"" + v.replace("\"", "\"\"") + "\"";
    }

    private static void csvZeile(StringBuilder sb, List<String> f, char trenn) {
        for (int i = 0; i < f.size(); i++) {
            if (i > 0) sb.append(trenn);
            sb.append(csvFeld(f.get(i), trenn));
        }
        sb.append("\r\n");
    }

    static byte[] csv(Blatt b, String sprache, ZoneId zone) {
        boolean en = FahrtenbuchDatei.englisch(sprache);
        char trenn = en ? ',' : ';', komma = en ? '.' : ',';
        StringBuilder sb = new StringBuilder("\uFEFF");
        csvZeile(sb, kopf(b.orte), trenn);
        for (Zeile z : b.zeilen) csvZeile(sb, felder(z, b.orte, zone, komma), trenn);
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    /** Name des Feldes und Werte einer Protokollzeile in Alltagssprache. */
    static List<String> protokollFelder(FahrtAngaben.Aenderung a, ZoneId zone) {
        List<String> f = new ArrayList<>();
        f.add(zeit(a.zeit, zone, "yyyy-MM-dd HH:mm"));
        f.add(zeit(a.startMs, zone, "yyyy-MM-dd HH:mm"));
        boolean art = "art".equals(a.feld);
        f.add(art ? t("spalte.art", "Type") : "zweck".equals(a.feld) ? t("spalte.zweck", "Purpose")
                : "von".equals(a.feld) ? t("spalte.von", "From") : "nach".equals(a.feld) ? t("spalte.nach", "To")
                : t("geloescht", "Trip deleted"));
        f.add(art ? art(a.alt) : a.alt);
        f.add(art ? art(a.neu) : a.neu);
        return f;
    }

    static List<String> protokollKopf() {
        List<String> k = new ArrayList<>();
        k.add(t("protokoll.wann", "Changed on"));
        k.add(t("protokoll.fahrt", "Trip"));
        k.add(t("protokoll.was", "Field"));
        k.add(t("protokoll.alt", "Before"));
        k.add(t("protokoll.neu", "After"));
        return k;
    }

    static byte[] protokollCsv(Blatt b, String sprache, ZoneId zone) {
        char trenn = FahrtenbuchDatei.englisch(sprache) ? ',' : ';';
        StringBuilder sb = new StringBuilder("\uFEFF");
        csvZeile(sb, protokollKopf(), trenn);
        for (FahrtAngaben.Aenderung a : b.protokoll) csvZeile(sb, protokollFelder(a, zone), trenn);
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static String esc(String s) {
        return s == null ? "" : s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }

    private static void tabelle(StringBuilder sb, List<String> kopf, List<List<String>> zeilen) {
        sb.append("<table><thead><tr>");
        for (String k : kopf) sb.append("<th>").append(esc(k)).append("</th>");
        sb.append("</tr></thead><tbody>");
        for (List<String> z : zeilen) {
            sb.append("<tr>");
            for (String f : z) sb.append("<td>").append(esc(f)).append("</td>");
            sb.append("</tr>");
        }
        sb.append("</tbody></table>");
    }

    static String druck(Blatt b, String zeitraum, String sprache, ZoneId zone) {
        char komma = FahrtenbuchDatei.englisch(sprache) ? '.' : ',';
        String titel = t("titel", "Logbook {0}", zeitraum);
        StringBuilder sb = new StringBuilder("<!doctype html><html lang=\"").append(esc(sprache))
                .append("\"><head><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width,initial-scale=1\"><title>")
                .append(esc(titel)).append("</title><style>@page{size:landscape}")
                .append("body{font:14px system-ui,sans-serif;margin:16px;color:#111;background:#fff}")
                .append("table{border-collapse:collapse;width:100%;margin-bottom:20px}")
                .append("th,td{border-bottom:1px solid #ccc;padding:4px 6px;text-align:left;vertical-align:top;overflow-wrap:anywhere}")
                .append("tr{break-inside:avoid}.hinweis{color:#555;margin:8px 0 16px}")
                .append("button{font-size:18px;padding:10px 18px;margin-bottom:12px}@media print{button{display:none}}")
                .append("</style></head><body><h1>").append(esc(titel)).append("</h1>")
                .append("<button type=\"button\" onclick=\"window.print()\">")
                .append(esc(Messages.text("fahrtenbuch_datei.drucken", "Print / PDF"))).append("</button>");
        if (b.zeilen.isEmpty()) {
            sb.append("<p>").append(esc(t("leer", "No trips in this period."))).append("</p>");
        } else {
            List<List<String>> z = new ArrayList<>();
            for (Zeile x : b.zeilen) z.add(felder(x, b.orte, zone, komma));
            tabelle(sb, kopf(b.orte), z);
        }
        List<List<String>> s = new ArrayList<>();
        s.add(summe(t("dienstlich", "Business"), b.kmDienst, komma));
        s.add(summe(t("privat", "Private"), b.kmPrivat, komma));
        s.add(summe(t("offen", "Not assigned yet"), b.kmOffen, komma));
        s.add(summe(t("luecke", "Not recorded"), b.kmLuecke, komma));
        List<String> g = new ArrayList<>();
        g.add(t("geld_summe", "Mileage allowance ({0} per km)", geld(b.satz, komma) + " " + b.waehrung));
        g.add(geld(b.geld, komma) + " " + b.waehrung);
        s.add(g);
        List<String> leer = new ArrayList<>();
        leer.add(t("summe", "Totals"));
        leer.add("");
        tabelle(sb, leer, s);
        if (!b.protokoll.isEmpty()) {
            sb.append("<h2>").append(esc(t("protokoll.titel", "Change log"))).append("</h2>");
            List<List<String>> z = new ArrayList<>();
            for (FahrtAngaben.Aenderung a : b.protokoll) z.add(protokollFelder(a, zone));
            tabelle(sb, protokollKopf(), z);
        }
        return sb.append("<p class=\"hinweis\">").append(esc(t("hinweis", "Made in your car. The file stays with you."
                + " Panoptes does not check whether a tax office accepts it."))).append("</p></body></html>").toString();
    }

    private static List<String> summe(String name, double km, char komma) {
        List<String> l = new ArrayList<>();
        l.add(name);
        l.add(FahrtenbuchDatei.zahl(km, 1, komma) + " km");
        return l;
    }
}
