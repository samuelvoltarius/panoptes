package at.greenchili.surfmate.sprache;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;

import at.greenchili.surfmate.navmap.nav.SearchResult;

/**
 * Ziel aus dem Assistenten auf der Karte zeigen (Vorschau; geführt wird erst nach dem Tipp auf „Start“). Im App-Prozess,
 * ohne eigene Ansicht und nicht exportiert: nur {@link SprachActivity} startet sie.
 */
public final class SprachZiel extends Activity {

    static final String EXTRA_NAME = "name", EXTRA_LAT = "lat", EXTRA_LON = "lon";

    static boolean gueltig(double lat, double lon) {
        return lat >= -90 && lat <= 90 && lon >= -180 && lon <= 180 && !(lat == 0 && lon == 0);
    }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        try {
            Intent i = getIntent();
            double lat = i.getDoubleExtra(EXTRA_LAT, Double.NaN), lon = i.getDoubleExtra(EXTRA_LON, Double.NaN);
            if (gueltig(lat, lon)) {
                String name = i.getStringExtra(EXTRA_NAME);
                java.util.List<SearchResult> stopps = new java.util.ArrayList<>();
                stopps.add(new SearchResult(name == null ? "" : name, lat, lon));
                SprachStart.karteZeigen(this, stopps);
            }
        } catch (Throwable t) {
            // nie die App stören
        }
        finish();
        overridePendingTransition(0, 0);
    }
}
