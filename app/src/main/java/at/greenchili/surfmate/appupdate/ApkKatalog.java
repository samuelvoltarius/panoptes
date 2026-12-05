package at.greenchili.surfmate.appupdate;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 0.1.43.30 „App-Store“ als kuratierte Liste: nur Namen und Links zu den <b>offiziellen</b> Quellen (F-Droid bzw.
 * Herstellerseite). Panoptes lädt, spiegelt und verteilt keine fremden APKs und zieht nichts aus Google Play.
 * Der Nutzer lädt die APK am Handy von der genannten Quelle und schickt sie über „Apps installieren“ ins Auto.
 *
 * <p>Auswahl: läuft ohne Google-Dienste (DiLink hat keine), sinnvoll im Auto, quelloffen. Links am 05.12.2026
 * geprüft (Antwort 200). Fingerabdrücke der Signaturen stehen hier bewusst nicht: wir tragen nur ein, was wir selbst
 * belegt haben – darum zeigt jede APK die Warnung „Herkunft unbekannt“.
 *
 * <p>{@code google}: {@code nein} = braucht keine Google-Dienste; {@code teilweise} = einzelne Funktionen fehlen.
 * {@code stand}: {@code true} = Video-App, läuft wie alle Video-Apps nur in P.
 */
public final class ApkKatalog {

    private ApkKatalog() {}

    public static final class Eintrag {
        public final String id, paket, name, fdroid, hersteller, google;
        public final boolean nurImStand;
        /** Belegte SHA-256-Fingerabdrücke (leer, solange keiner selbst geprüft ist). */
        public final Set<String> zertifikate;

        Eintrag(String id, String paket, String name, String fdroid, String hersteller, String google,
                boolean nurImStand) {
            this.id = id;
            this.paket = paket;
            this.name = name;
            this.fdroid = fdroid;
            this.hersteller = hersteller;
            this.google = google;
            this.nurImStand = nurImStand;
            this.zertifikate = Collections.emptySet();
        }
    }

    private static final String FD = "https://f-droid.org/packages/";

    public static final List<Eintrag> LISTE = Collections.unmodifiableList(Arrays.asList(
            new Eintrag("osmand", "net.osmand.plus", "OsmAnd~", FD + "net.osmand.plus/", "https://osmand.net/", "nein", false),
            new Eintrag("organicmaps", "app.organicmaps", "Organic Maps", FD + "app.organicmaps/", "https://organicmaps.app/",
                    "nein", false),
            new Eintrag("antennapod", "de.danoeh.antennapod", "AntennaPod", FD + "de.danoeh.antennapod/",
                    "https://antennapod.org/", "nein", false),
            new Eintrag("transistor", "org.y20k.transistor", "Transistor", FD + "org.y20k.transistor/", null, "nein", false),
            new Eintrag("vlc", "org.videolan.vlc", "VLC", FD + "org.videolan.vlc/",
                    "https://www.videolan.org/vlc/download-android.html", "nein", true),
            new Eintrag("fennec", "org.mozilla.fennec_fdroid", "Fennec (Firefox)", FD + "org.mozilla.fennec_fdroid/", null,
                    "nein", false),
            new Eintrag("homeassistant", "io.homeassistant.companion.android.minimal", "Home Assistant (minimal)",
                    FD + "io.homeassistant.companion.android.minimal/", null, "nein", false),
            new Eintrag("fdroid", "org.fdroid.fdroid", "F-Droid", null, "https://f-droid.org/", "nein", false)));

    /** Eintrag zu diesem Paket oder null. */
    public static Eintrag zuPaket(String paket) {
        if (paket == null) return null;
        for (Eintrag e : LISTE) if (e.paket.equals(paket)) return e;
        return null;
    }

    /** Belegte Fingerabdrücke für dieses Paket (leer, wenn keiner). */
    public static Set<String> zertifikate(String paket) {
        Eintrag e = zuPaket(paket);
        return e == null ? Collections.<String>emptySet() : new HashSet<>(e.zertifikate);
    }

    /** Für {@code GET /api/apk/katalog}: Texte macht die Oberfläche aus {@code apk.katalog_<id>}. */
    public static JSONArray alsJson() throws org.json.JSONException {
        JSONArray a = new JSONArray();
        for (Eintrag e : LISTE) {
            JSONObject o = new JSONObject().put("id", e.id).put("paket", e.paket).put("name", e.name)
                    .put("google", e.google).put("nurImStand", e.nurImStand);
            if (e.fdroid != null) o.put("fdroid", e.fdroid);
            if (e.hersteller != null) o.put("hersteller", e.hersteller);
            a.put(o);
        }
        return a;
    }
}
