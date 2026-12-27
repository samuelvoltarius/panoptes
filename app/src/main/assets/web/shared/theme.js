/**
 * BYD Champ — Web-shell theme bootstrap
 *
 * SOTA pattern:
 *   1. **Instant first paint** — read localStorage synchronously and stamp
 *      <html data-theme="…"> BEFORE any other CSS evaluates. Eliminates the
 *      dark-flash that plagues "load JS, fetch, then apply" approaches.
 *   2. **Server-of-truth sync** — async-fetch /api/settings/appearance to
 *      pick up changes made on another device (or the Android shell). If the
 *      server value differs from localStorage, re-stamp + cache. Idempotent.
 *   3. **System mode** — when the user picks "auto", follow
 *      prefers-color-scheme and listen for changes so the app flips with the
 *      OS in real time. The picker remembers the auto choice; we don't store
 *      a derived dark/light value.
 *   4. **API surface** — BYD.theme.{get(), set(value), apply()} so the
 *      settings UI / dropdown picker works the same on every page.
 *
 * Default: dark. The Android WebViewFragment ALSO stamps data-theme on every
 * page-load — when running in-app, that wins (set later) and overrides this
 * file's stamp. Outside the app (Chrome / tunnel / standalone PWA), this
 * bootstrap is the only theme source.
 */
(function () {
    'use strict';
    var STORAGE_KEY = 'surfmate_theme';
    // 0.1.43.62: '1', sobald auf diesem Gerät selbst gewählt wurde. Dann überschreibt der Wert vom Auto die Wahl nicht mehr
    // (vorher sprang die nächste Seite zurück, wenn das Speichern im Auto scheiterte).
    var EIGEN_KEY = 'pn.themaEigen';
    function selbstGewaehlt() { try { return localStorage.getItem(EIGEN_KEY) === '1'; } catch (e) { return false; } }
    var DEFAULT_THEME = 'dark';

    // core.js only sets dir after the language file arrives, so every Hebrew
    // navigation first paints the English layout (sidebar on the left, content
    // pushed right) and then jumps. On a phone the sidebar's transform
    // transition also slides that menu across the screen.
    (function stampDir() {
        var lang = '';
        try { lang = localStorage.getItem('surfmate_locale') || ''; } catch (e) {}
        if (!lang && navigator.language) lang = navigator.language;
        var base = String(lang).toLowerCase().split('-')[0];
        if (base === 'iw') base = 'he';
        document.documentElement.setAttribute('dir', (base === 'he' || base === 'ar') ? 'rtl' : 'ltr');
    })();

    // ─── Step 0: viewport-height stabilizer ─────────────────────────────────
    // Android System WebView (and iOS Safari) resolve vh / dvh / svh / lvh
    // ONCE and don't reliably recompute them when the device rotates. After a
    // landscape→portrait flip the layout root keeps the OLD (taller-landscape)
    // height, so the bottom of the page is pushed past the visible viewport —
    // i.e. "the page is cut off". This was previously papered over with a
    // standalone-PWA @media svh/lvh dance in styles.css; the real fix is to
    // publish the live height as a CSS custom property and keep it fresh.
    //
    // Layout roots consume `calc(var(--vh, 1vh) * 100)` (and the raw
    // `var(--app-height)` where a px value is wanted). Because this script is
    // a synchronous <head> include on every page, --vh is set BEFORE first
    // paint — no flash, no stale first frame.
    //
    // orientationchange does not reliably emit a `resize`, and the new
    // dimensions aren't ready the instant it fires, so we re-read on a couple
    // of deferred ticks and broadcast a synthetic `resize`. That synthetic
    // event transparently drives every existing resize-consumer —
    // performance.js (chart canvas), vehicle-control.js (WebGL renderer),
    // map.js (Leaflet invalidateSize), and this file's own theme-picker
    // anchor — so canvases / maps / 3D re-measure on rotation without each
    // page needing its own orientation handler.
    function setViewportUnit() {
        var h = window.innerHeight;
        var root = document.documentElement;
        // Runs in <head> before <body> parses; <html> always exists by spec,
        // but guard anyway to mirror the innerHeight check and stay null-safe.
        if (!h || !root) return;
        root.style.setProperty('--vh', (h * 0.01) + 'px');
        root.style.setProperty('--app-height', h + 'px');
    }
    setViewportUnit();

    var vhDebounce = null;
    function onViewportResize() {
        if (vhDebounce) clearTimeout(vhDebounce);
        vhDebounce = setTimeout(setViewportUnit, 80);
    }
    window.addEventListener('resize', onViewportResize);

    function dispatchSyntheticResize() {
        try {
            window.dispatchEvent(new Event('resize'));
        } catch (e) {
            // Defensive: very old engines without the Event constructor.
            var ev = document.createEvent('Event');
            ev.initEvent('resize', true, false);
            window.dispatchEvent(ev);
        }
    }
    window.addEventListener('orientationchange', function () {
        // Pass 0 reflows instantly (dims may still be stale); the deferred
        // passes correct it once the WebView settles the post-rotation size.
        [0, 250].forEach(function (delay) {
            setTimeout(function () {
                setViewportUnit();
                dispatchSyntheticResize();
            }, delay);
        });
    });

    // ─── Step 1: instant first paint ────────────────────────────────────────
    function readStoredTheme() {
        try {
            var v = localStorage.getItem(STORAGE_KEY);
            if (v === 'dark' || v === 'light' || v === 'auto') return v;
        } catch (e) {}
        return DEFAULT_THEME;
    }

    function resolveEffective(theme) {
        if (theme === 'auto') {
            var mq = window.matchMedia && window.matchMedia('(prefers-color-scheme: light)');
            return mq && mq.matches ? 'light' : 'dark';
        }
        return theme === 'light' ? 'light' : 'dark';
    }

    function stamp(effective) {
        document.documentElement.setAttribute('data-theme', effective);
    }

    // The bootstrap runs at <script> include time — for the first-paint
    // guarantee, this file MUST be loaded synchronously in <head> BEFORE
    // any stylesheet that depends on the variables. (CSS files cascade
    // from the top down: if data-theme isn't on <html> yet when CSS parses,
    // the page paints dark, then re-paints light a moment later — visible
    // flash.)
    //
    // Inside the Android WebView, the AndroidBridge interface is injected
    // by WebViewFragment.kt; the fragment ALSO stamps `data-theme` from the
    // app's appearance setting on every page-load. The web picker is
    // pointless there (it would be immediately overridden) so we suppress
    // the picker UI and the server sync, and just leave the fragment's
    // stamp as the only theme source. Detection is done via a feature
    // probe (typeof AndroidBridge) — a tunneled / external browser doesn't
    // see this interface.
    var IN_APP_WEBVIEW = (typeof window !== 'undefined' && typeof window.AndroidBridge !== 'undefined');

    if (IN_APP_WEBVIEW) {
        // Inside the Android WebView the app theme wins. Read it
        // synchronously via AndroidBridge.getAppTheme() so the very first
        // paint already uses the right palette (no dark→light flash on
        // light-mode devices). The fragment ALSO re-stamps in
        // onPageFinished as a belt-and-suspenders against any race where
        // CSS evaluates before this script runs.
        try {
            var appTheme = window.AndroidBridge.getAppTheme();
            stamp(appTheme === 'light' ? 'light' : 'dark');
        } catch (e) {
            // Bridge probe failed — fall back to dark default. The
            // fragment's onPageFinished injection will correct it shortly.
            stamp('dark');
        }
    } else {
        var stored = readStoredTheme();
        stamp(resolveEffective(stored));
    }

    // ─── Step 1b: Aussehen (0.1.43.6, 14.11.) ─────────────────────────
    // „panoptes“ (Standard, bisheriges Design) oder „launcher“ (L3-Design des Launchers). Quelle ist die Kern-Einstellung
    // anzeige.stil (gilt für Auto, PC und Handy; app-shell.js gleicht sie über /api/system/profile ab), localStorage nur
    // Spiegel für den ersten Aufbau. Umschalten = Attribut data-stil an <html> + das Stylesheet stil-launcher.css, das nur
    // unter html[data-stil="launcher"] wirkt. Keine zweite Seite, keine Funktion ändert sich.
    var STIL_KEY = 'pn.stil';
    var STIL_CSS = 'stil-launcher.css?v=3';
    function stilGueltig(v) { return v === 'launcher' ? 'launcher' : 'panoptes'; }
    function readStoredStil() {
        try { return stilGueltig(localStorage.getItem(STIL_KEY)); } catch (e) { return 'panoptes'; }
    }
    function stilCssLaden() {
        if (document.getElementById('pn-stil-launcher')) return;
        var basis = '../shared/';
        var eigen = document.currentScript || document.querySelector('script[src*="theme.js"]');
        if (eigen && eigen.src) basis = eigen.src.replace(/theme\.js(\?.*)?$/, '');
        var l = document.createElement('link');
        l.id = 'pn-stil-launcher'; l.rel = 'stylesheet'; l.href = basis + STIL_CSS;
        (document.head || document.documentElement).appendChild(l);
    }
    function stampStil(v) {
        var root = document.documentElement;
        if (stilGueltig(v) === 'launcher') { stilCssLaden(); root.setAttribute('data-stil', 'launcher'); }
        else root.removeAttribute('data-stil');
    }
    stampStil(readStoredStil());

    // ─── Step 2: server sync ────────────────────────────────────────────────
    // Defer the fetch until DOMContentLoaded so it doesn't block first paint.
    // Skipped inside the Android WebView (the app theme is the source of
    // truth there; syncing the web preference would let it flicker over
    // the app's value on the next data-theme stamp).
    function syncWithServer() {
        if (IN_APP_WEBVIEW) return;
        try {
            fetch('/api/settings/appearance', { credentials: 'same-origin' })
                .then(function (r) { return r.ok ? r.json() : null; })
                .then(function (j) {
                    if (!j || !j.theme || selbstGewaehlt()) return;
                    var serverTheme = j.theme;
                    var local = readStoredTheme();
                    if (serverTheme !== local) {
                        try { localStorage.setItem(STORAGE_KEY, serverTheme); } catch (e) {}
                        stamp(resolveEffective(serverTheme));
                    }
                })
                .catch(function () { /* offline / no server — keep local */ });
        } catch (e) { /* fetch unavailable */ }
    }
    if (document.readyState === 'loading') {
        document.addEventListener('DOMContentLoaded', syncWithServer);
    } else {
        syncWithServer();
    }

    // ─── Step 3: system-mode listener ──────────────────────────────────────
    if (window.matchMedia) {
        var sysMq = window.matchMedia('(prefers-color-scheme: light)');
        var sysListener = function () {
            if (readStoredTheme() === 'auto') {
                stamp(resolveEffective('auto'));
            }
        };
        // Older Safari uses addListener instead of addEventListener.
        if (sysMq.addEventListener) sysMq.addEventListener('change', sysListener);
        else if (sysMq.addListener) sysMq.addListener(sysListener);
    }

    // ─── Step 4: public API ─────────────────────────────────────────────────
    window.BYD = window.BYD || {};
    window.BYD.theme = {
        /** "dark" | "light" | "auto" — the preference the user picked. */
        get: function () { return readStoredTheme(); },

        /**
         * Set a new theme. Persists locally (instant) AND to the server
         * (best-effort). If the server write fails, the local copy still
         * applies — an offline mode toggle survives the next page-load.
         *
         * @param value  "dark" | "light" | "auto"
         */
        set: function (value) {
            if (value !== 'dark' && value !== 'light' && value !== 'auto') return;
            try { localStorage.setItem(STORAGE_KEY, value); localStorage.setItem(EIGEN_KEY, '1'); } catch (e) {}
            stamp(resolveEffective(value));
            try {
                fetch('/api/settings/appearance', {
                    method: 'POST',
                    headers: { 'Content-Type': 'application/json' },
                    body: JSON.stringify({ theme: value })
                }).catch(function () { /* offline — local copy is still applied */ });
            } catch (e) {}
        },

        /** Re-apply the stored theme (e.g. after dynamic DOM changes). */
        stilGet: function () { return readStoredStil(); },
        apply: function () { stamp(resolveEffective(readStoredTheme())); },

        /**
         * 0.1.38.7: Hell/Dunkel für das AUTO-DISPLAY aus dem Kern (anzeige.thema dark|light|auto). Der Wert wird an
         * die Native-App gemeldet (AndroidBridge.setKernThema): dort geht dark/light an der Quelle vor der Wahl aus den
         * Android-Einstellungen (getAppTheme/onPageFinished lesen ihn), nur auto lässt die App-Wahl gelten. Dadurch
         * stempeln Seite und App denselben Wert, es gibt kein Gegenstempeln und kein Flackern.
         */
        kernAnwenden: function (v) {
            if (v !== 'dark' && v !== 'light' && v !== 'auto') return;
            var ziel = v;
            if (IN_APP_WEBVIEW) {
                try { window.AndroidBridge.setKernThema(v); } catch (e) {}
                if (v === 'auto') {
                    try { ziel = window.AndroidBridge.getAppTheme() === 'light' ? 'light' : 'dark'; } catch (e) { return; }
                }
            } else if (v === 'auto') {
                return;
            }
            if (document.documentElement.getAttribute('data-theme') !== ziel) stamp(ziel);
        },

        /** Hell/Dunkel für das Auto-Display im Kern speichern (auch vom PC/Handy). Promise<boolean>, liest zurück. */
        kernSetzen: function (value) {
            if (value !== 'dark' && value !== 'light' && value !== 'auto') return Promise.resolve(false);
            var FELD = 'anzeige.thema';
            function lesen() {
                return fetch('/api/einstellungen', { cache: 'no-store', credentials: 'same-origin' })
                    .then(function (r) { return r.ok ? r.json() : null; })
                    .then(function (d) {
                        if (!d || !d.werte || !d.werte[FELD]) return null;
                        return { etag: d.etag, wert: d.werte[FELD].wert };
                    });
            }
            return lesen().then(function (r) {
                if (!r) return false;
                var w = {}; w[FELD] = value;
                return fetch('/api/einstellungen', {
                    method: 'PUT', credentials: 'same-origin', headers: { 'Content-Type': 'application/json' },
                    body: JSON.stringify({ etag: r.etag, werte: w })
                }).then(function () { return lesen(); }).then(function (n) {
                    if (!n || n.wert !== value) return false;
                    if (document.documentElement.getAttribute('data-android-app') !== null
                            || /PanoptesDisplay/.test(navigator.userAgent || '')) { BYD.theme.kernAnwenden(value); }
                    return true;
                });
            }).catch(function () { return false; });
        },

        /** Aktueller Kern-Wert für „Hell/Dunkel im Auto“ (dark|light|auto) oder null. */
        kernLesen: function () {
            // über die normale Einstellungs-Schnittstelle (geht auch vom PC/Handy aus, mit Login)
            return fetch('/api/einstellungen', { cache: 'no-store', credentials: 'same-origin' })
                .then(function (r) { return r.ok ? r.json() : null; })
                .then(function (d) { return d && d.werte && d.werte['anzeige.thema'] ? d.werte['anzeige.thema'].wert : null; })
                .catch(function () { return null; });
        }
    };

    /**
     * 0.1.43.6: Aussehen. anwenden(v) stempelt und merkt den Kern-Wert (von app-shell nach /api/system/profile);
     * setzen(v) speichert im Kern (Login/Recht wie jede Einstellung), liest zurück und wendet erst dann an.
     */
    window.BYD.stil = {
        get: function () { return readStoredStil(); },
        anwenden: function (v) {
            if (v !== 'panoptes' && v !== 'launcher') return;
            try { localStorage.setItem(STIL_KEY, v); } catch (e) {}
            stampStil(v);
        },
        lesen: function () {
            return fetch('/api/einstellungen', { cache: 'no-store', credentials: 'same-origin' })
                .then(function (r) { return r.ok ? r.json() : null; })
                .then(function (d) { return d && d.werte && d.werte['anzeige.stil'] ? stilGueltig(d.werte['anzeige.stil'].wert) : null; })
                .catch(function () { return null; });
        },
        setzen: function (v) {
            if (v !== 'panoptes' && v !== 'launcher') return Promise.resolve(false);
            var w = {}; w['anzeige.stil'] = v;
            return fetch('/api/einstellungen', {
                method: 'PUT', credentials: 'same-origin', headers: { 'Content-Type': 'application/json' },
                body: JSON.stringify({ werte: w })
            }).then(function () { return window.BYD.stil.lesen(); }).then(function (n) {
                if (n !== v) return false;
                window.BYD.stil.anwenden(v);
                return true;
            }).catch(function () { return false; });
        }
    };

    // ─── Step 5: floating theme picker — entfernt (verdeckte Schalter und Knöpfe). Hell/Dunkel stellt man unter
    // Apps & Display → Display (display.html, BYD.theme.set / kernSetzen).

    // ─── Step 6: dynamic favicon / brand-logo selection ────────────────
    // Two icon families:
    //   • Baked tile (app-icon-{light,dark}.webp) — bg + glyph, used for
    //     favicon / apple-touch-icon where the surface has to be self-contained.
    //   • Transparent glyph (app-icon-glyph-{light,dark}.webp) — alpha + glyph
    //     only, used for in-page .brand-logo so the container can paint its
    //     own background from design-system tokens (no luminance mismatch).
    function applyThemeIcons(effective) {
        try {
            var isDark = (effective === 'dark');
            var tile = isDark ? '/shared/app-icon-dark.webp'        : '/shared/app-icon-light.webp';
            var glyph = isDark ? '/shared/app-icon-glyph-dark.webp' : '/shared/app-icon-glyph-light.webp';
            var fav = document.querySelector('link[rel~="icon"]');
            var at = document.querySelector('link[rel~="apple-touch-icon"]');
            var imgs = document.querySelectorAll('.brand-logo img');
            if (fav) fav.href = tile;
            if (at) at.href = tile;
            for (var i = 0; i < imgs.length; i++) imgs[i].src = glyph;
        } catch (e) { console.warn('applyThemeIcons', e); }
    }

    // Expose so late-mounted markup (sidebar injected by app-shell.js after
    // DOMContentLoaded) can re-apply once its <img> elements exist.
    window.BYD.theme.applyIcons = function () {
        var v = document.documentElement.getAttribute('data-theme');
        applyThemeIcons(v === 'light' ? 'light' : 'dark');
    };

    // 0.1.10: frühere Leaflet-Kachelebene entfernt – alle Karten laufen über panoptes-map.js (MapLibre).

    // Initial apply (favicon only — brand-logo imgs may not exist yet) and
    // observe future data-theme changes.
    try {
        applyThemeIcons(resolveEffective(readStoredTheme()));
        // Re-apply on DOMContentLoaded so any markup injected synchronously
        // during parse (or by scripts running before us) picks up the right
        // icon. app-shell.js also calls BYD.theme.applyIcons() after mount.
        if (document.readyState === 'loading') {
            document.addEventListener('DOMContentLoaded', window.BYD.theme.applyIcons);
        } else {
            window.BYD.theme.applyIcons();
        }
        var mo = new MutationObserver(function (mutations) {
            mutations.forEach(function (m) {
                if (m.attributeName === 'data-theme') {
                    window.BYD.theme.applyIcons();
                }
            });
        });
        mo.observe(document.documentElement, { attributes: true });
    } catch (e) { /* noop */ }
})();
