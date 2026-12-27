package at.greenchili.surfmate.byd.cloud;

import at.greenchili.surfmate.logging.DaemonLogger;

import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/**
 * 0.1.43.25: der seltene Cloud-Abruf – höchstens einmal am Tag die Wochenkurve (Energy-Endpunkt) und das Fahrzeugbild
 * (einmal, bei neuer Adresse wieder). Läuft nur im Thread des Realtime-Pollers bzw. unter dessen Sperre, nie parallel
 * zu einer anderen Cloud-Abfrage desselben Kontos (Zwei-Poller-Regel, Fehler 6024).
 *
 * <p>Ein Versuch zählt auch, wenn er scheitert: Ein Fehler löst keinen neuen Abruf vor Ablauf des Tages aus. Scheitert
 * etwas, bleibt der bisherige Stand (alte Kurve, altes Bild) unverändert.
 *
 * <p>Ablage im Datenordner des Autos ({@code byd_cloud_tag.json}, {@code byd_fahrzeugbild.bin}); Tests geben einen
 * eigenen Ordner.
 *
 * <p>0.1.43.30: zusätzlich das zweite BYD-Bild {@code picSetUrl} (bzw. {@code cfPic.picSetUrl}), gleiche Prüfung wie das
 * Hauptbild ({@link FahrzeugBild#urlErlaubt}, {@link FahrzeugBild#MAX_BYTES}, Bildart am Dateikopf), eigene Datei
 * {@code byd_fahrzeugbild_satz.bin}, nur lokal, eigener Pfad {@link #SATZ_API_PFAD}. Noch nicht in der Oberfläche:
 * erst nach Sichtung am Auto, was BYD dort liefert.
 */
public final class CloudTagesAbruf {

    private static final DaemonLogger logger = DaemonLogger.getInstance("CloudTagesAbruf");

    public static final long TAG_MS = 24L * 60L * 60L * 1000L;
    /** Älter als 8 Tage wird die Wochenkurve nicht mehr gezeigt. */
    public static final long KURVE_MAX_ALTER_MS = 8L * TAG_MS;
    static final String STAND_DATEI = "byd_cloud_tag.json";
    static final String BILD_DATEI = "byd_fahrzeugbild.bin";
    /** 0.1.43.30: zweites Bild aus {@code picSetUrl}. */
    static final String SATZ_DATEI = "byd_fahrzeugbild_satz.bin";
    /** 0.1.43.30: nur lesen, aus dem Speicher; nicht extern, nicht in der Oberfläche. */
    public static final String SATZ_API_PFAD = "/api/vehicle/fahrzeugbild-satz";

    /** Was der Abruf aus dem Netz braucht (im Auto: {@link BydCloudClient}, in Tests: Attrappe). */
    public interface Netz {
        /** Entschlüsselte Energy-Antwort; {@code modellName} darf null sein (dann füllt BYD den Modellschnitt mit 0). */
        JSONObject energie(String modellName) throws IOException;
        /**
         * Modellname und Bildadresse aus der Fahrzeugliste: {@code [modell, bildUrl]} oder (0.1.43.30)
         * {@code [modell, bildUrl, satzUrl]}, Einträge dürfen null sein.
         */
        String[] fahrzeugMeta() throws IOException;
        byte[] bild(String url) throws IOException;
        /** 0.1.43.59: entschlüsselte Antwort von {@code getOtaVersion} (nur lesen); null = nicht unterstützt. */
        default JSONObject update() throws IOException { return null; }
    }

    // ------------------------------------------------------------------ Fahrzeug-Metadaten (aus der Fahrzeugliste)

    private static volatile String metaModell;
    private static volatile String metaBildUrl;
    private static volatile String metaSatzUrl;

    /** Aus jeder ohnehin geholten Fahrzeugliste bzw. Latest Config (kein eigener Abruf). Leere Werte zählen nicht. */
    public static void merkeMeta(String modell, String bildUrl) {
        if (modell != null && !modell.trim().isEmpty()) metaModell = modell.trim();
        if (bildUrl != null && FahrzeugBild.urlErlaubt(bildUrl.trim())) metaBildUrl = bildUrl.trim();
    }

    /** 0.1.43.30: wie {@link #merkeMeta(String, String)}, dazu die Adresse aus {@code picSetUrl} (nur erlaubte). */
    public static void merkeMeta(String modell, String bildUrl, String satzUrl) {
        merkeMeta(modell, bildUrl);
        if (satzUrl != null && FahrzeugBild.urlErlaubt(satzUrl.trim())) metaSatzUrl = satzUrl.trim();
    }

    /** 0.1.43.30: Meta-Feld aus {@link #metaAus} (Länge 2 oder 3) merken. */
    public static void merkeMeta(String[] meta, boolean mitModell) {
        if (meta == null || meta.length < 2) return;
        merkeMeta(mitModell ? meta[0] : null, meta[1], meta.length >= 3 ? meta[2] : null);
    }

    /**
     * Modellname wie pyBYD: {@code outModelType}, sonst {@code modelName}; Bild aus {@code picMainUrl} bzw. {@code cfPic};
     * 0.1.43.30 dazu {@code picSetUrl} bzw. {@code cfPic.picSetUrl} als drittes Feld.
     */
    public static String[] metaAus(JSONObject fahrzeug) {
        if (fahrzeug == null) return new String[] {null, null, null};
        String modell = fahrzeug.optString("outModelType", "").trim();
        if (modell.isEmpty()) modell = fahrzeug.optString("modelName", "").trim();
        String bild = fahrzeug.optString("picMainUrl", "").trim();
        if (bild.isEmpty()) {
            JSONObject cf = fahrzeug.optJSONObject("cfPic");
            if (cf != null) bild = cf.optString("picMainUrl", "").trim();
        }
        String satz = fahrzeug.optString("picSetUrl", "").trim();
        if (satz.isEmpty()) {
            JSONObject cf = fahrzeug.optJSONObject("cfPic");
            if (cf != null) satz = cf.optString("picSetUrl", "").trim();
        }
        return new String[] {modell.isEmpty() ? null : modell, bild.isEmpty() ? null : bild, satz.isEmpty() ? null : satz};
    }

    static void vergissMeta() {
        metaModell = null;
        metaBildUrl = null;
        metaSatzUrl = null;
    }

    // ------------------------------------------------------------------ Instanz

    private static volatile CloudTagesAbruf standard;

    /** Instanz im Datenordner des Autos. Legt beim Erzeugen nichts an. */
    public static CloudTagesAbruf standard() {
        CloudTagesAbruf s = standard;
        if (s == null) {
            synchronized (CloudTagesAbruf.class) {
                if (standard == null) {
                    standard = new CloudTagesAbruf(
                            new File(at.greenchili.surfmate.util.DaemonStorage.base()));
                }
                s = standard;
            }
        }
        return s;
    }

    private final File ordner;
    private JSONObject stand;
    /** Änderungszeit der Datei beim letzten Lesen/Schreiben; ändert sie sich (anderer Prozess), wird neu gelesen. */
    private long standDateiZeit = -1L;

    public CloudTagesAbruf(File ordner) {
        this.ordner = ordner;
    }

    private synchronized JSONObject stand() {
        File f = new File(ordner, STAND_DATEI);
        long zeit = f.isFile() ? f.lastModified() : 0L;
        if (stand != null && (zeit == 0L || zeit == standDateiZeit)) return stand;
        JSONObject s = null;
        standDateiZeit = zeit;
        if (f.isFile() && f.length() < 64 * 1024) {
            try {
                s = new JSONObject(new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8));
            } catch (Exception e) {
                s = null;
            }
        }
        stand = s == null ? new JSONObject() : s;
        return stand;
    }

    private synchronized void speichern() {
        try {
            if (!ordner.isDirectory()) return;   // nie Ordner anlegen (Tests, falscher Pfad)
            File tmp = new File(ordner, STAND_DATEI + ".tmp");
            try (FileOutputStream o = new FileOutputStream(tmp)) {
                o.write(stand().toString().getBytes(StandardCharsets.UTF_8));
            }
            File ziel = new File(ordner, STAND_DATEI);
            if (!tmp.renameTo(ziel)) {
                Files.move(tmp.toPath(), ziel.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
            standDateiZeit = ziel.lastModified();
        } catch (Exception e) {
            logger.warn("Tagesstand nicht gespeichert: " + e.getMessage());
        }
    }

    /** Ist heute noch ein Abruf offen (Kurve oder Bild)? Ohne Netz, billig. */
    public synchronized boolean faellig(long jetzt) {
        return kurveFaellig(jetzt) || bildFaellig(jetzt) || satzFaellig(jetzt) || updateFaellig(jetzt);
    }

    /** 0.1.43.59: BYD-Update-Stand fällig? Höchstens einmal am Tag, ein Fehler zählt als Versuch. */
    synchronized boolean updateFaellig(long jetzt) {
        long v = stand().optLong("updateVersuch", 0L);
        return v <= 0L || v > jetzt || jetzt - v >= TAG_MS;
    }

    private void updateHolen(Netz netz, long jetzt) throws Exception {
        stand().put("updateVersuch", jetzt);
        speichern();
        try {
            JSONObject h = BydUpdateHinweis.auswerten(netz.update(), jetzt);
            if (h == null) {
                logger.info("BYD-Update: Antwort ohne Version, alter Stand bleibt");
                return;
            }
            stand().put("update", h);
            logger.info("BYD-Update: " + (h.optBoolean("da") ? "neue Version da" : "keine neue Version")
                    + ", Status " + h.optString("status"));
            speichern();
        } catch (Exception e) {
            logger.warn("BYD-Update-Stand nicht geholt, alter Stand bleibt: " + e.getMessage());
        }
    }

    /** 0.1.43.59: letzter BYD-Update-Stand aus dem Speicher (höchstens 14 Tage alt) oder null. Kein Netz. */
    public synchronized JSONObject update(long jetzt) {
        return BydUpdateHinweis.gueltig(stand().optJSONObject("update"), jetzt);
    }

    /** Version, die jetzt gemeldet werden soll, sonst null. Merkt sie sich vorher: lieber keine als doppelte Meldungen. */
    synchronized String updateMeldenJetzt(boolean schalter, long jetzt) {
        String v = BydUpdateHinweis.zuMelden(schalter, stand().optJSONObject("update"),
                stand().optString("updateGemeldet", ""), jetzt);
        if (v == null) return null;
        try {
            stand().put("updateGemeldet", v);
        } catch (Exception e) {
            return null;
        }
        speichern();
        return v;
    }

    synchronized boolean kurveFaellig(long jetzt) {
        long v = stand().optLong("energieVersuch", 0L);
        return v <= 0L || v > jetzt || jetzt - v >= TAG_MS;
    }

    synchronized boolean bildFaellig(long jetzt) {
        String url = metaBildUrl;
        if (url == null) url = stand().optString("bildUrlNeu", null);
        if (url == null || !FahrzeugBild.urlErlaubt(url)) return false;
        boolean da = bildDatei().isFile() && url.equals(stand().optString("bildUrl", ""));
        if (da) return false;
        long v = stand().optLong("bildVersuch", 0L);
        return v <= 0L || v > jetzt || jetzt - v >= TAG_MS;
    }

    /** 0.1.43.30: zweites Bild ({@code picSetUrl}) fällig? Gleiche Regeln wie {@link #bildFaellig}. */
    synchronized boolean satzFaellig(long jetzt) {
        String url = metaSatzUrl;
        if (url == null) url = stand().optString("satzUrlNeu", null);
        if (url == null || !FahrzeugBild.urlErlaubt(url)) return false;
        boolean da = satzDatei().isFile() && url.equals(stand().optString("satzUrl", ""));
        if (da) return false;
        long v = stand().optLong("satzVersuch", 0L);
        return v <= 0L || v > jetzt || jetzt - v >= TAG_MS;
    }

    /**
     * Führt den fälligen Teil aus (synchron, im Thread des Aufrufers). Fehler bleiben hier: der alte Stand gilt weiter.
     */
    public synchronized void abrufen(Netz netz, long jetzt) {
        if (netz == null) return;
        boolean kurve = kurveFaellig(jetzt);
        boolean update = updateFaellig(jetzt);
        if (!kurve && !update && !bildFaellig(jetzt) && !satzFaellig(jetzt)) return;
        try {
            if (update) updateHolen(netz, jetzt);
            if (kurve) {
                stand().put("energieVersuch", jetzt);
                speichern();
                if (metaModell == null || metaBildUrl == null) metaHolen(netz);
                try {
                    JSONObject w = EnergieWoche.auswerten(netz.energie(metaModell), jetzt);
                    if (w != null) {
                        stand().put("energie", w);
                        logger.info("Wochenkurve aktualisiert: " + w.optInt("tageMitFahrt") + " Tage mit Fahrt"
                                + (w.isNull("modell") ? ", ohne Modellschnitt" : ""));
                    } else {
                        logger.info("Wochenkurve: Antwort ohne brauchbare Werte, alter Stand bleibt");
                    }
                } catch (Exception e) {
                    logger.warn("Wochenkurve nicht geholt, alter Stand bleibt: " + e.getMessage());
                }
                speichern();
            }
            if (bildFaellig(jetzt)) {
                String url = metaBildUrl != null ? metaBildUrl : stand().optString("bildUrlNeu", null);
                stand().put("bildVersuch", jetzt);
                stand().put("bildUrlNeu", url);
                speichern();
                try {
                    byte[] daten = netz.bild(url);
                    String art = FahrzeugBild.bildArt(daten);
                    if (art == null || daten.length > FahrzeugBild.MAX_BYTES) throw new IOException("kein Bild");
                    bildSchreiben(daten);
                    stand().put("bildUrl", url);
                    stand().put("bildArt", art);
                    logger.info("Fahrzeugbild gespeichert (" + daten.length + " Bytes, " + art + ")");
                } catch (Exception e) {
                    logger.warn("Fahrzeugbild nicht geladen, alter Stand bleibt: " + e.getMessage());
                }
                speichern();
            }
            if (satzFaellig(jetzt)) {
                // 0.1.43.30: picSetUrl – gleiche Prüfung wie das Hauptbild; Adresse nie ins Log (könnte Kennungen tragen)
                String url = metaSatzUrl != null ? metaSatzUrl : stand().optString("satzUrlNeu", null);
                stand().put("satzVersuch", jetzt);
                stand().put("satzUrlNeu", url);
                speichern();
                try {
                    byte[] daten = netz.bild(url);
                    String art = FahrzeugBild.bildArt(daten);
                    if (art == null || daten.length > FahrzeugBild.MAX_BYTES) throw new IOException("kein Bild");
                    dateiSchreiben(SATZ_DATEI, satzDatei(), daten);
                    stand().put("satzUrl", url);
                    stand().put("satzArt", art);
                    logger.info("Zweites Fahrzeugbild (picSetUrl) gespeichert (" + daten.length + " Bytes, " + art + ")");
                } catch (Exception e) {
                    logger.warn("Zweites Fahrzeugbild (picSetUrl) nicht geladen, alter Stand bleibt: " + e.getMessage());
                }
                speichern();
            }
        } catch (Exception e) {
            logger.warn("Tagesabruf: " + e.getMessage());
        }
    }

    private void metaHolen(Netz netz) {
        try {
            String[] m = netz.fahrzeugMeta();
            if (m != null && m.length >= 2) merkeMeta(m, true);
        } catch (Exception e) {
            logger.info("Fahrzeugliste für Modellname nicht geholt: " + e.getMessage());
        }
    }

    private void bildSchreiben(byte[] daten) throws IOException {
        dateiSchreiben(BILD_DATEI, bildDatei(), daten);
    }

    private void dateiSchreiben(String name, File ziel, byte[] daten) throws IOException {
        if (!ordner.isDirectory()) throw new IOException("kein Datenordner");
        File tmp = new File(ordner, name + ".tmp");
        try (FileOutputStream o = new FileOutputStream(tmp)) {
            o.write(daten);
        }
        Files.move(tmp.toPath(), ziel.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
    }

    File bildDatei() {
        return new File(ordner, BILD_DATEI);
    }

    File satzDatei() {
        return new File(ordner, SATZ_DATEI);
    }

    /** 0.1.43.30: zweites Bild ({@code picSetUrl}) gespeichert und geprüft? */
    public synchronized boolean satzDa() {
        return satzDatei().isFile() && stand().optString("satzArt", null) != null;
    }

    /** 0.1.43.30: zweites Bild und Art ({@code [bytes, art]}) oder null. Nur aus dem Speicher. */
    public synchronized Object[] satz() {
        if (!satzDa()) return null;
        try {
            File f = satzDatei();
            if (f.length() > FahrzeugBild.MAX_BYTES) return null;
            byte[] d = Files.readAllBytes(f.toPath());
            String art = FahrzeugBild.bildArt(d);
            return art == null ? null : new Object[] {d, art};
        } catch (Exception e) {
            return null;
        }
    }

    /** Wochenkurve aus dem Speicher (höchstens 8 Tage alt) oder null. */
    public synchronized JSONObject kurve(long jetzt) {
        JSONObject w = stand().optJSONObject("energie");
        if (w == null) return null;
        long s = w.optLong("stand", 0L);
        if (s <= 0L || s > jetzt || jetzt - s > KURVE_MAX_ALTER_MS) return null;
        return w;
    }

    /** Ist ein geprüftes Bild gespeichert? */
    public synchronized boolean bildDa() {
        return bildDatei().isFile() && stand().optString("bildArt", null) != null;
    }

    /** Bild und Art ({@code [bytes, art]}) oder null. */
    public synchronized Object[] bild() {
        if (!bildDa()) return null;
        try {
            File f = bildDatei();
            if (f.length() > FahrzeugBild.MAX_BYTES) return null;
            byte[] d = Files.readAllBytes(f.toPath());
            String art = FahrzeugBild.bildArt(d);
            return art == null ? null : new Object[] {d, art};
        } catch (Exception e) {
            return null;
        }
    }
}
