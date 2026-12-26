package at.greenchili.surfmate.server;

import at.greenchili.surfmate.recording.VerbundAuftrag;
import at.greenchili.surfmate.storage.StorageManager;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * Clips verbinden (0.1.43.55), aufgerufen aus {@link RecordingsApiHandler} und damit mit denselben Rechten wie das
 * Löschen mehrerer Aufnahmen: nicht für Kopplungen von außen ({@link ExternGuard}).
 * <ul>
 *   <li>GET /api/recordings/verbinden – Stand {zustand, prozent, grund, datei}</li>
 *   <li>POST /api/recordings/verbinden {ids:[…]} – starten; nur Aufnahme-Nummern, keine Namen oder Pfade</li>
 *   <li>POST /api/recordings/verbinden/abbrechen</li>
 * </ul>
 */
final class ClipsVerbindenApi {

    static final String PFAD = "/api/recordings/verbinden";
    /** Größer kann eine gültige Liste nicht sein; mehr wird gar nicht erst nachgeschlagen. */
    private static final int MAX_IDS = 100;

    private ClipsVerbindenApi() { }

    static boolean istPfad(String pfad) { return pfad.equals(PFAD) || pfad.equals(PFAD + "/abbrechen"); }

    static void handle(String method, String pfad, String body, OutputStream out) throws Exception {
        boolean start = pfad.equals(PFAD);
        if (start && "GET".equals(method)) {
            HttpResponse.sendJson(out, stand(VerbundAuftrag.stand()).toString());
            return;
        }
        if (!"POST".equals(method)) {
            HttpResponse.sendError(out, 405, "Method Not Allowed");
            return;
        }
        if (!start) {
            VerbundAuftrag.abbrechen();
            HttpResponse.sendJson(out, stand(VerbundAuftrag.stand()).toString());
            return;
        }
        List<String> ids = ids(body);
        if (ids == null) {
            HttpResponse.sendJson(out, 400, nein("anfrage").toString());
            return;
        }
        List<File> clips = new ArrayList<>();
        String grund = null;
        for (String id : ids) {
            RecordingsIndex.RecordingRef ref = RecordingsIndex.getInstance().resolveById(id);
            File f = ref == null ? null : ref.file();
            if (f == null || !RecordingsApiHandler.indexPathAllowed(f)) { grund = "weg"; break; }
            clips.add(f);
        }
        if (grund == null) grund = VerbundAuftrag.starten(clips, new Auto());
        if (grund != null) HttpResponse.sendJson(out, 409, nein(grund).toString());
        else HttpResponse.sendJson(out, stand(VerbundAuftrag.stand()).toString());
    }

    /** Aufnahme-Nummern (32 Hex-Zeichen) aus der Anfrage; null bei allem anderen. */
    static List<String> ids(String body) {
        try {
            JSONArray a = new JSONObject(body == null ? "" : body).getJSONArray("ids");
            if (a.length() > MAX_IDS) return null;
            List<String> l = new ArrayList<>();
            for (int i = 0; i < a.length(); i++) {
                Object o = a.get(i);
                if (!(o instanceof String) || !((String) o).matches("[0-9a-f]{32}")) return null;
                l.add((String) o);
            }
            return l;
        } catch (org.json.JSONException e) {
            return null;
        }
    }

    static JSONObject stand(VerbundAuftrag.Stand s) throws org.json.JSONException {
        JSONObject o = new JSONObject().put("ok", true).put("zustand", s.zustand).put("prozent", s.prozent);
        if (s.grund != null) o.put("grund", s.grund);
        if (s.datei != null) o.put("datei", s.datei);
        return o;
    }

    private static JSONObject nein(String grund) throws org.json.JSONException {
        return new JSONObject().put("ok", false).put("grund", grund);
    }

    private static final class Auto implements VerbundAuftrag.Umgebung {
        private final StorageManager sm = StorageManager.getInstance();
        private final File ziel = sm.getRecordingsDir();

        @Override public boolean steht() {
            LauncherFensterBefehl.Auto a = LauncherFensterBefehl.auto;
            return LauncherFensterBefehl.imStand(a.gang(), a.zuendungAn(), a.tempo());
        }
        @Override public File ziel() { return ziel; }
        @Override public List<File> ordner() { return sm.getAllRecordingsDirs(); }
        @Override public long verbunden() {
            long summe = 0;
            for (File o : ordner()) {
                for (File f : sm.listMp4FilesWithStatus(o).files) {
                    if (VerbundAuftrag.istVerbunden(f.getName())) summe += f.length();
                }
            }
            return summe;
        }
        @Override public long frei() { return ziel.getUsableSpace(); }
        @Override public long reserviert() { return sm.fuerAufnahmenVorgesehen(ziel.getTotalSpace()); }
        @Override public long notreserve() { return StorageManager.notreserve(ziel.getTotalSpace()); }
        @Override public long gesamt() { return ziel.getTotalSpace(); }
        @Override public void fertig(File f) {
            sm.onFileSaved(f);
            RecordingsIndex.getInstance().upsert(f);
        }
        @Override public void schlafe(long ms) throws InterruptedException { Thread.sleep(ms); }
    }
}
