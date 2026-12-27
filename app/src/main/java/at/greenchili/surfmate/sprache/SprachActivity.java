package at.greenchili.surfmate.sprache;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONObject;

import java.util.concurrent.atomic.AtomicBoolean;

import at.greenchili.surfmate.R;

/**
 * 26.12.2026 Ein Weg für alles: fester Satz → sofort wie bisher (auch offline); sonst geht der Text an den Assistenten im
 * Kern ({@link SprachAgentKlient}, ab Werk aus). Antwort als Karte und, mit freigegebener Stimme, vorgelesen; Folgefragen
 * im selben Fenster. Jede Stufe fällt für sich aus: ohne Stimme nur Text, ohne Erkennung tippen (nur im Stand). Fenster
 * und Kofferraum brauchen einen echten Tipp auf „Ja“; dafür geht das Mikrofon gar nicht erst auf.
 *
 * <p>0.1.44 (P2) Sprachbefehl: hört einmal zu, zeigt groß, was verstanden wurde, fragt bei Fahrzeugbefehlen nach
 * („Klima einschalten? Ja/Nein“ – per Stimme oder großem Knopf; keine Antwort = Nein) und führt dann über den Kern aus
 * ({@code POST /api/sprache/v1/befehl}). Läuft im eigenen Prozess {@code :sprache}.
 *
 * <p>Solange diese Ansicht offen ist, ist sie selbst die Anzeige „Mikrofon an“. Das Mikrofon ist nur beim Zuhören offen
 * (höchstens {@link SprachRegeln#HOEREN_MS} bzw. {@link SprachRegeln#RUECKFRAGE_MS}). Mikrofon-Erlaubnis fragt Android
 * beim ersten Mal; ohne Erlaubnis hört nichts zu.
 */
public final class SprachActivity extends Activity {

    static final String AKTION_ENDE = "at.greenchili.surfmate.sprache.ENDE";
    private static final int RECHT_ANFRAGE = 41;
    private static final String KERN = "http://127.0.0.1:" + at.greenchili.surfmate.daemon.CameraDaemon.HTTP_PORT
            + "/api/sprache/v1/befehl";

    private final Handler haupt = new Handler(Looper.getMainLooper());
    private final AtomicBoolean abbruch = new AtomicBoolean(false);
    /** Ansicht zu: auch eine laufende Ansage endet (eigenes Merkmal, weil {@link #abbruch} schon ein Knopf setzt). */
    private final AtomicBoolean beendet = new AtomicBoolean(false);
    /** Cloud-Stimme freigegeben (Stand des Kerns zu Beginn des Durchgangs). */
    private volatile boolean cloudTts;
    private String sprache;
    private boolean weck;
    /** 0.1.43.3: angetippter Befehl aus dem Launcher (geprüft) oder null = zuhören. */
    private String vorgabe;
    /** Assistent im Kern bereit (freie Fragen) und Tippen erlaubt (Auto steht), je Durchgang neu gelesen. */
    private volatile boolean assistent, tippenErlaubt;
    private volatile String grundAssistent = "";
    /** Verlauf für Folgefragen (nur Kennung; der Text liegt im Kern im Speicher). */
    private volatile String verlauf = "";
    private final AtomicBoolean durchgang = new AtomicBoolean(false);
    private TextView titel, text;
    private LinearLayout knoepfe;
    private volatile String rueckfrageAntwort;   // "ja"/"nein" per Knopf

    private final BroadcastReceiver ende = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) { abbruch.set(true); beendet.set(true); schliessen(0); }
    };

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        sprache = SprachBefehle.sprache(getIntent().getStringExtra(SprachStart.EXTRA_SPRACHE));
        weck = getIntent().getBooleanExtra(SprachStart.EXTRA_WECK, false);
        vorgabe = SprachStart.vorgabe(getIntent().getStringExtra(SprachStart.EXTRA_BEFEHL));
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setFinishOnTouchOutside(false);
        bauen();
        registerReceiver(ende, new IntentFilter(AKTION_ENDE));
        if (vorgabe != null) {
            // 0.1.43.3: angetippter Satz – kein Zuhören nötig; Rückfrage per Knopf (per Stimme nur mit Recht und Modell).
            starten(() -> ablauf());
            return;
        }
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            // Nur der Nutzer erteilt das Recht (Android-Abfrage), nie still.
            requestPermissions(new String[] {android.Manifest.permission.RECORD_AUDIO}, RECHT_ANFRAGE);
        } else {
            los();
        }
    }

    /** Noch ein Tipp auf „Sprechen“, während die letzte Antwort steht: gleich wieder zuhören (bzw. den Satz ausführen). */
    @Override
    protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        setIntent(i);
        if (durchgang.get() && !SprachAusgabe.laeuft()) return;   // hört oder fragt gerade
        String v = SprachStart.vorgabe(i.getStringExtra(SprachStart.EXTRA_BEFEHL));
        nochmal(v == null ? () -> los() : () -> { vorgabe = v; starten(() -> ablauf()); });
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] rechte, int[] ergebnis) {
        if (code != RECHT_ANFRAGE) return;
        if (ergebnis.length > 0 && ergebnis[0] == PackageManager.PERMISSION_GRANTED) los();
        else zeigen(getString(R.string.sprache_titel), getString(R.string.sprache_kein_mikrofon), 5000);
    }

    private void los() {
        boolean recht = checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
        String nein = SprachRegeln.hoerenVerweigert(recht, sprache, SprachErkenner.modellDa(this, sprache));
        if (nein != null && !ohneModell(nein)) { zeigen(getString(R.string.sprache_titel), getString(SprachRegeln.textZuGrund(nein)), 6000); return; }
        SprachWeckDienst.pausieren();   // nie zwei Zuhörer am Mikrofon
        starten(() -> {
            schlafenKurz();
            if (nein == null) ablauf(); else ablaufOhneModell(nein);
        });
    }

    private static boolean ohneModell(String grund) { return "kein_modell".equals(grund) || "keine_erkennung".equals(grund); }

    /** Nie zwei Durchgänge zugleich; setzt Knopf-Antworten und eine geplante Schließung zurück. */
    private void starten(Runnable r) {
        if (beendet.get() || !durchgang.compareAndSet(false, true)) return;
        haupt.removeCallbacksAndMessages(null);
        abbruch.set(false);
        rueckfrageAntwort = null;
        new Thread(() -> { try { r.run(); } finally { durchgang.set(false); } }, "Sprachbefehl").start();
    }

    /** Stand der Cloud-Stufe und des Assistenten; liefert, ob die Cloud-Erkennung freigegeben ist. */
    private boolean standLesen() {
        boolean[] cloud = SprachCloudKlient.stand();
        cloudTts = cloud[1];
        JSONObject a = SprachAgentKlient.stand();
        assistent = SprachAgentKlient.bereit(a);
        grundAssistent = a == null ? "" : a.optString("grund", "");
        tippenErlaubt = a != null && a.optBoolean("tippen", false);
        return cloud[0];
    }

    /** Ohne Offline-Modell: mit freigegebener Cloud-Erkennung trotzdem zuhören, sonst tippen oder ehrlicher Hinweis. */
    private void ablaufOhneModell(String nein) {
        boolean cloud = standLesen();
        if (abbruch.get()) return;
        if (!cloud) {
            if (!assistent) { post(getString(R.string.sprache_titel), getString(SprachRegeln.textZuGrund(nein)), 8000); return; }
            haupt.post(() -> karte(getString(R.string.sprache_titel), getString(R.string.sprache_ohne_erkennung), true));
            return;
        }
        post(getString(R.string.sprache_hoere), hinweisHoeren(), -1);
        SprachMitschnitt mit = new SprachMitschnitt(assistent);
        String gehoert = null;
        try {
            if (SprachErkenner.aufnehmen(SprachRegeln.FRAGE_MS, abbruch, mit)) gehoert = cloudText(mit);
        } finally {
            mit.nullen();
        }
        if (abbruch.get()) return;
        weiter(gehoert == null ? "" : gehoert, gehoert == null ? null : SprachBefehle.befehlAusCloudText(sprache, gehoert));
    }

    private String hinweisHoeren() { return getString(assistent ? R.string.sprache_beispiel_frei : R.string.sprache_beispiel); }

    /** Mitschnitt an die freigegebene Cloud-Erkennung; danach ist er genullt. */
    private String cloudText(SprachMitschnitt mit) {
        byte[] pcm = mit.bytes();
        mit.nullen();
        String t = SprachCloudKlient.hoeren(pcm, sprache);
        java.util.Arrays.fill(pcm, (byte) 0);
        return t;
    }

    /** Ein Durchgang: zuhören (oder angetippter Satz), verstehen, ggf. nachfragen, ausführen. */
    private void ablauf() {
        // Cloud-Stufe (BYOK): nur, wenn der Nutzer im Kern einen Anbieter samt Datenstandort freigegeben hat.
        boolean cloud = standLesen();
        SprachMitschnitt mit = vorgabe == null && (cloud || assistent) ? new SprachMitschnitt(assistent) : null;
        if (vorgabe == null) post(getString(R.string.sprache_hoere), hinweisHoeren(), -1);
        String befehl;
        String gehoert = vorgabe != null ? ersterSatz(vorgabe)
                : SprachErkenner.hoeren(this, sprache, SprachBefehle.grammatik(sprache, false),
                        assistent ? SprachRegeln.FRAGE_MS : SprachRegeln.HOEREN_MS, abbruch, mit);
        try {
            if (abbruch.get()) return;
            befehl = vorgabe != null ? vorgabe : SprachBefehle.befehl(sprache, gehoert);
            if (befehl == null && mit != null && mit.laenge() > 0) {
                // Vosk kennt den Satz nicht: einmal die Cloud-Erkennung fragen. Als Befehl zählen auch dann nur die festen
                // Sätze; alles andere geht als Frage an den Assistenten, wenn er eingeschaltet ist.
                byte[] pcm = mit.bytes();
                mit.nullen();
                String text = cloud ? SprachCloudKlient.hoeren(pcm, sprache) : null;
                if ((text == null || text.isEmpty()) && assistent) text = SprachErkenner.freierText(this, sprache, pcm);
                java.util.Arrays.fill(pcm, (byte) 0);
                if (abbruch.get()) return;
                if (text != null && !text.isEmpty()) {
                    gehoert = text;
                    befehl = SprachBefehle.befehlAusCloudText(sprache, text);
                }
            }
        } finally {
            if (mit != null) mit.nullen();
        }
        weiter(gehoert, befehl);
    }

    /** Zweiter Teil eines Durchgangs mit dem fertig erkannten Befehl (feste Werte für Lambdas). */
    private void weiter(final String gehoert, final String befehl) {
        if (befehl == null && gehoert != null && !gehoert.trim().isEmpty() && assistent) { fragen(gehoert); return; }
        if (befehl == null && (assistent || SprachAgentKlient.einrichten(grundAssistent))) {
            boolean gehoertes = gehoert != null && !gehoert.trim().isEmpty();
            haupt.post(() -> karte(getString(R.string.sprache_nicht_verstanden), assistent ? hinweisHoeren()
                    : getString(R.string.sprache_beispiel) + (gehoertes ? "\n" + getString(R.string.sprache_frei_einrichten) : ""), !assistent));
            return;
        }
        if (befehl == null || SprachBefehle.JA.equals(befehl) || SprachBefehle.NEIN.equals(befehl)) {
            melden(getString(R.string.sprache_nicht_verstanden), getString(R.string.sprache_beispiel), 6000);
            return;
        }
        if (SprachBefehle.VERBOTEN.equals(befehl)) {
            // Regel A+: Hupe, Blinker, Licht, Alarm nie per Sprache.
            if (cloudTts) sagen(getString(R.string.sprache_verboten));
            post(gehoert, getString(R.string.sprache_verboten), 6000);
            return;
        }
        if (SprachBefehle.NAVI_HEIM.equals(befehl)) {
            startActivity(new Intent(this, SprachStart.class).setAction(SprachStart.AKTION_NAVI_HEIM).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            melden(gehoert, getString(R.string.sprache_navi_heim), 3000);
            return;
        }
        JSONObject a = kern(befehl, null);
        if (SprachBefehle.brauchtRueckfrage(befehl)) {
            String marke = a == null ? "" : a.optString("marke", "");
            if (a == null || !a.optBoolean("rueckfrage", false) || marke.isEmpty()) { melden(gehoert, fehlerText(a), 6000); return; }
            haupt.post(() -> rueckfrageZeigen(befehl));
            // Frage vorlesen, bevor das Mikrofon für Ja/Nein aufgeht (nacheinander: nie Ansage und Zuhören zugleich).
            if (cloudTts) sagen(frage(befehl));
            String antwort = antwortHolen();
            if (rueckfrageAntwort != null) antwort = rueckfrageAntwort;
            if (abbruch.get() && rueckfrageAntwort == null) return;
            if (!SprachBefehle.JA.equals(antwort)) { post(frage(befehl), getString(R.string.sprache_abgebrochen), 3000); return; }
            a = kern(befehl, marke);
        }
        melden(gehoert, ergebnisText(befehl, a), 5000);
    }

    // ---- Assistent: freie Frage, Vorschlag, Folgefrage

    private void fragen(String frage) {
        String f = frage.trim();
        if (f.length() > 300) f = f.substring(0, 300);
        post(f, getString(R.string.sprache_denke), -1);
        JSONObject a = SprachAgentKlient.fragen(f, verlauf, sprache);
        if (beendet.get()) return;
        if (a == null || !a.optBoolean("ok", false)) {
            String grund = a == null ? "" : a.optString("grund", "");
            String t = a == null ? "" : a.optString("text", "");
            zeigeAntwort(f, t.isEmpty() ? getString(R.string.sprache_fehler) : t, SprachAgentKlient.einrichten(grund));
            return;
        }
        verlauf = a.optString("verlauf_id", "");
        JSONObject v = a.optJSONObject("vorschlag");
        if (v != null) { vorschlag(f, v); return; }
        JSONObject n = a.optJSONObject("navi");
        if (n != null) {
            startActivity(new Intent(this, SprachZiel.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    .putExtra(SprachZiel.EXTRA_NAME, n.optString("name")).putExtra(SprachZiel.EXTRA_LAT, n.optDouble("lat"))
                    .putExtra(SprachZiel.EXTRA_LON, n.optDouble("lon"))
                    .putExtra(SprachZiel.EXTRA_STOPPS, String.valueOf(n.optJSONArray("stopps"))));
            melden(f, a.optString("antwort"), 3000);
            return;
        }
        zeigeAntwort(f, a.optString("antwort"), false);
    }

    /** Fahrzeugbefehl: Karte sagt, was passiert. Komfort: tippen oder „Ja“ sagen; Fenster/Kofferraum: nur tippen. */
    private void vorschlag(String f, JSONObject v) {
        String frage = v.optString("frage");
        boolean nurTippen = v.optBoolean("nurTippen", true);
        rueckfrageAntwort = null;
        haupt.post(() -> jaNein(frage, getString(nurTippen ? R.string.sprache_nur_tippen : R.string.sprache_ja_nein)));
        if (cloudTts) vorlesen(frage);   // ein Tipp beendet das Vorlesen sofort
        String antwort = rueckfrageAntwort;
        if (antwort == null) antwort = nurTippen ? tippAbwarten() : antwortHolen();
        // Ein Tipp zählt immer vor dem, was das Mikrofon verstanden hat.
        boolean getippt = rueckfrageAntwort != null;
        if (getippt) antwort = rueckfrageAntwort;
        if (beendet.get()) return;
        abbruch.set(false);
        if (!SprachBefehle.JA.equals(antwort)) { zeigeAntwort(frage, getString(R.string.sprache_abgebrochen), false); return; }
        post(frage, "…", -1);
        JSONObject e = SprachAgentKlient.ausfuehren(v, getippt, sprache);
        if (beendet.get()) return;
        String t = e == null ? "" : e.optString("text", "");
        zeigeAntwort(frage, t.isEmpty() ? getString(R.string.sprache_fehler) : t, false);
    }

    /** Nur Knöpfe, Mikrofon bleibt zu. Kein Tipp = Nein. */
    private String tippAbwarten() {
        long ende = System.currentTimeMillis() + SprachRegeln.TIPP_MS;
        while (rueckfrageAntwort == null && !beendet.get() && System.currentTimeMillis() < ende) schlafenKurz();
        return rueckfrageAntwort;
    }

    private void zeigeAntwort(String f, String antwort, boolean einrichten) {
        haupt.post(() -> karte(f, antwort, einrichten));
        if (cloudTts) vorlesen(antwort);
    }

    /** Satz für Satz vorlesen: der nächste wird geladen, während der vorige läuft. Fällt die Stimme aus, bleibt der Text. */
    private void vorlesen(String antwort) {
        java.util.concurrent.ExecutorService lader = java.util.concurrent.Executors.newSingleThreadExecutor();
        try {
            java.util.concurrent.Future<at.greenchili.surfmate.sprache.cloud.Ton> naechster = null;
            java.util.List<String> teile = SprachAgentKlient.saetze(antwort);
            for (int i = 0; i < teile.size() && !abbruch.get() && !beendet.get(); i++) {
                at.greenchili.surfmate.sprache.cloud.Ton t = naechster != null ? naechster.get()
                        : SprachCloudKlient.sprechen(teile.get(i), sprache);
                String danach = i + 1 < teile.size() ? teile.get(i + 1) : null;
                naechster = danach == null ? null : lader.submit(() -> {
                    Thread.sleep(500);   // Ratenbremse des Kerns
                    return SprachCloudKlient.sprechen(danach, sprache);
                });
                if (t == null) return;
                SprachAusgabe.spielen(this, t, abbruch);
            }
        } catch (Exception e) {
            // ohne Stimme bleibt die Antwort als Text stehen
        } finally {
            lader.shutdownNow();
        }
    }

    /** Karte mit „Noch etwas fragen“, „Tippen“ (nur im Stand), „Einrichten“ und „Schließen“. */
    private void karte(String t1, String t2, boolean einrichten) {
        if (isFinishing()) return;
        titel.setText(t1);
        text.setText(t2);
        knoepfe.removeAllViews();
        if (einrichten) knoepfe.addView(knopf(getString(R.string.sprache_einrichten), v -> einrichten()));
        if (assistent) {
            if (tippenErlaubt) knoepfe.addView(knopf(getString(R.string.sprache_tippen), v -> tippen()));
            knoepfe.addView(knopf(getString(R.string.sprache_noch_fragen), v -> nochmal(() -> los())));
        }
        knoepfe.addView(knopf(getString(R.string.sprache_schliessen), v -> { abbruch.set(true); beendet.set(true); schliessen(0); }));
        haupt.removeCallbacksAndMessages(null);
        schliessen(60_000);
    }

    /** Vorlesen beenden, dann den nächsten Durchgang beginnen (wartet höchstens 3 s auf den alten). */
    private void nochmal(Runnable r) {
        abbruch.set(true);
        haupt.removeCallbacksAndMessages(null);
        vorgabe = null;
        long bis = System.currentTimeMillis() + 3000;
        haupt.post(new Runnable() {
            @Override public void run() {
                if (isFinishing()) return;
                if (durchgang.get() && System.currentTimeMillis() < bis) { haupt.postDelayed(this, 100); return; }
                if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) r.run();
                else requestPermissions(new String[] {android.Manifest.permission.RECORD_AUDIO}, RECHT_ANFRAGE);
            }
        });
    }

    /** Frage tippen statt sprechen (nur im Stand angeboten). */
    private void tippen() {
        abbruch.set(true);
        haupt.removeCallbacksAndMessages(null);
        titel.setText(getString(R.string.sprache_frage_feld));
        text.setText("");
        knoepfe.removeAllViews();
        android.widget.EditText feld = new android.widget.EditText(this);
        feld.setSingleLine();
        feld.setTextColor(Color.WHITE);
        feld.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22);
        feld.setMinHeight(dp(72));
        feld.setFilters(new android.text.InputFilter[] {new android.text.InputFilter.LengthFilter(300)});
        feld.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEND);
        knoepfe.addView(feld, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Runnable ab = () -> {
            String f = feld.getText().toString().trim();
            if (!f.isEmpty()) starten(() -> fragen(f));
        };
        feld.setOnEditorActionListener((v, id, e) -> { ab.run(); return true; });
        knoepfe.addView(knopf(getString(R.string.sprache_senden), v -> ab.run()));
        feld.requestFocus();
        android.view.inputmethod.InputMethodManager imm = (android.view.inputmethod.InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        if (imm != null) feld.post(() -> imm.showSoftInput(feld, 0));
    }

    /** „Frag Panoptes“ → Sprechen in der Panoptes-App öffnen. */
    private void einrichten() {
        Intent i = getPackageManager().getLaunchIntentForPackage(getPackageName());
        if (i != null) startActivity(i.putExtra("navigate_to", "sprechen").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        abbruch.set(true);
        beendet.set(true);
        schliessen(0);
    }

    /** Anzeigen und (nur mit freigegebener Cloud-Stimme) vorlesen; danach schließt die Ansicht nach {@code ms}. */
    private void melden(String t1, String t2, int ms) {
        if (cloudTts && !beendet.get()) {
            post(t1, t2, -1);
            sagen(t2);
        }
        post(t1, t2, ms);
    }

    /** Text über die Cloud-Stimme des Kerns abspielen (blockiert; Mikrofon bleibt währenddessen zu). */
    private void sagen(String text) {
        if (text == null || text.isEmpty() || beendet.get()) return;
        at.greenchili.surfmate.sprache.cloud.Ton t = SprachCloudKlient.sprechen(text, sprache);
        if (t != null) SprachAusgabe.spielen(this, t, beendet);
    }

    /** Ja/Nein: per Stimme nur mit Mikrofon-Recht und Modell, sonst nur per Knopf. Keine Antwort = Nein. */
    private String antwortHolen() {
        boolean stimme = checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
                && SprachBefehle.erkennbar(sprache) && SprachErkenner.modellDa(this, sprache);
        if (stimme) {
            return SprachBefehle.befehl(sprache,
                    SprachErkenner.hoeren(this, sprache, SprachBefehle.grammatik(sprache, true), SprachRegeln.RUECKFRAGE_MS, abbruch));
        }
        long ende = System.currentTimeMillis() + SprachRegeln.RUECKFRAGE_MS;
        while (rueckfrageAntwort == null && System.currentTimeMillis() < ende) schlafenKurz();
        return rueckfrageAntwort;
    }

    private String ersterSatz(String befehl) {
        java.util.List<String> s = SprachBefehle.saetze(sprache, befehl);
        return s.isEmpty() ? befehl : s.get(0);
    }

    // ---- Kern
    private JSONObject kern(String befehl, String marke) {
        java.net.HttpURLConnection c = null;
        try {
            JSONObject in = new JSONObject().put("befehl", befehl);
            if (marke != null) in.put("marke", marke);
            c = (java.net.HttpURLConnection) new java.net.URL(KERN).openConnection();
            c.setConnectTimeout(3000);
            c.setReadTimeout(8000);
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/json");
            c.getOutputStream().write(in.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            java.io.InputStream s = c.getResponseCode() < 400 ? c.getInputStream() : c.getErrorStream();
            if (s == null) return null;
            java.io.ByteArrayOutputStream b = new java.io.ByteArrayOutputStream();
            byte[] puffer = new byte[2048];
            for (int n; (n = s.read(puffer)) > 0; ) b.write(puffer, 0, n);
            return new JSONObject(b.toString("UTF-8"));
        } catch (Throwable t) {
            return null;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private String frage(String befehl) {
        switch (befehl) {
            case SprachBefehle.KLIMA_AN: return getString(R.string.sprache_frage_klima_an);
            case SprachBefehle.KLIMA_AUS: return getString(R.string.sprache_frage_klima_aus);
            case SprachBefehle.WAERMER: return getString(R.string.sprache_frage_waermer);
            default: return getString(R.string.sprache_frage_kaelter);
        }
    }

    private String fehlerText(JSONObject a) {
        String g = a == null ? "" : a.optString("grund", "");
        if ("schalter_aus".equals(g)) return getString(R.string.sprache_schalter_aus);
        if ("grenze".equals(g)) return getString(R.string.sprache_grenze);
        if ("temperatur_unbekannt".equals(g) || "stufe_unbekannt".equals(g)) return getString(R.string.sprache_stufe_unbekannt);
        return getString(R.string.sprache_fehler);
    }

    private String ergebnisText(String befehl, JSONObject a) {
        if (a == null || !a.optBoolean("ok", false)) {
            if (a != null && "unbekannt".equals(a.optString("grund"))) {
                return getString(SprachBefehle.REICHWEITE.equals(befehl) ? R.string.sprache_reichweite_unbekannt : R.string.sprache_ort_unbekannt);
            }
            return fehlerText(a);
        }
        switch (befehl) {
            case SprachBefehle.REICHWEITE: return getString(R.string.sprache_reichweite, a.optInt("km"));
            case SprachBefehle.WO_BIN_ICH: return getString(R.string.sprache_ort, a.optString("ort"));
            case SprachBefehle.MUSIK_WEITER: return getString(R.string.sprache_musik_weiter);
            case SprachBefehle.MUSIK_ZURUECK: return getString(R.string.sprache_musik_zurueck);
            case SprachBefehle.MUSIK_PAUSE: return getString(R.string.sprache_musik_pause);
            default: return getString(R.string.sprache_erledigt);
        }
    }

    // ---- Ansicht (groß, für den Finger und den Blick im Auto)
    private void bauen() {
        LinearLayout w = new LinearLayout(this);
        w.setOrientation(LinearLayout.VERTICAL);
        w.setPadding(dp(28), dp(24), dp(28), dp(24));
        GradientDrawable g = new GradientDrawable();
        g.setColor(Color.rgb(14, 22, 32));
        g.setCornerRadius(dp(20));
        g.setStroke(dp(3), Color.rgb(181, 242, 61));
        w.setBackground(g);
        titel = tv(30, true);
        text = tv(22, false);
        w.addView(titel);
        w.addView(text);
        knoepfe = new LinearLayout(this);
        knoepfe.setOrientation(LinearLayout.HORIZONTAL);
        knoepfe.setGravity(Gravity.END);
        w.addView(knoepfe);
        standardKnoepfe();
        setContentView(w, new ViewGroup.LayoutParams(dp(720), ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    private void standardKnoepfe() {
        knoepfe.removeAllViews();
        if (SprachStart.schalterAn(SprachBefehle.SCHALTER_WECKWORT) && SprachBefehle.WECKWORT.containsKey(sprache)) {
            boolean an = SprachWeckDienst.laeuft();
            knoepfe.addView(knopf(getString(an ? R.string.sprache_weckwort_stopp : R.string.sprache_weckwort_start,
                    SprachBefehle.WECKWORT.get(sprache)), v -> {
                startActivity(new Intent(this, SprachStart.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        .setAction(an ? SprachStart.AKTION_WECK_AUS : SprachStart.AKTION_WECK_AN));
                abbruch.set(true);
                schliessen(0);
            }));
        }
        knoepfe.addView(knopf(getString(R.string.sprache_schliessen), v -> { abbruch.set(true); beendet.set(true); schliessen(0); }));
    }

    private void rueckfrageZeigen(String befehl) { jaNein(frage(befehl), getString(R.string.sprache_ja_nein)); }

    private void jaNein(String frage, String hinweis) {
        if (isFinishing()) return;
        titel.setText(frage);
        text.setText(hinweis);
        knoepfe.removeAllViews();
        knoepfe.addView(knopf(getString(R.string.sprache_nein), v -> { rueckfrageAntwort = SprachBefehle.NEIN; abbruch.set(true); }));
        knoepfe.addView(knopf(getString(R.string.sprache_ja), v -> { rueckfrageAntwort = SprachBefehle.JA; abbruch.set(true); }));
    }

    private Button knopf(String s, android.view.View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(s);
        b.setAllCaps(false);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22);
        b.setMinHeight(dp(72));
        b.setMinWidth(dp(160));
        b.setOnClickListener(l);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(dp(12), dp(16), 0, 0);
        b.setLayoutParams(lp);
        return b;
    }

    private TextView tv(int sp, boolean fett) {
        TextView t = new TextView(this);
        t.setTextColor(Color.WHITE);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        if (fett) t.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        t.setPadding(0, dp(6), 0, dp(6));
        return t;
    }

    /** Dem Weckwort Zeit geben, das Mikrofon freizugeben (höchstens ein 100-ms-Stück). */
    private static void schlafenKurz() {
        try { Thread.sleep(250); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
    }

    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    private void post(String t1, String t2, int schliessenMs) { haupt.post(() -> zeigen(t1, t2, schliessenMs)); }

    private void zeigen(String t1, String t2, int schliessenMs) {
        if (isFinishing()) return;
        titel.setText(t1 == null || t1.isEmpty() ? "…" : t1);
        text.setText(t2);
        if (schliessenMs >= 0) { standardKnoepfe(); schliessen(schliessenMs); }
    }

    private void schliessen(int ms) {
        haupt.removeCallbacksAndMessages(null);
        haupt.postDelayed(() -> { if (!isFinishing()) finish(); }, ms);
    }

    @Override
    protected void onDestroy() {
        abbruch.set(true);
        beendet.set(true);
        try { unregisterReceiver(ende); } catch (Throwable ignored) { }
        haupt.removeCallbacksAndMessages(null);
        SprachWeckDienst.weiter(this);   // Weckwort (falls an) hört wieder zu
        super.onDestroy();
    }
}
