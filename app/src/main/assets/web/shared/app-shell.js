/**
 * Panoptes — Web-Shell (Leiste mit 7 Bereichen, Kopfzeile, Bereichs-Reiter).
 *
 * Each in-app web page used to copy-paste the same ~250-line <aside class="sidebar">
 * block. This script mounts it once at runtime so every page shares one source
 * of truth. The DOM produced here is identical (element IDs included) to what
 * the legacy markup produced — existing JS bindings (core.js, vehicle-control.js,
 * etc.) keep working without changes.
 *
 * Usage in HTML:
 *   <body>
 *     <div class="app-layout">
 *       <div id="app-shell-mount"></div>
 *       <main class="main-content">…page-specific content…</main>
 *     </div>
 *     <script src="../shared/app-shell.js"></script>
 *
 * If a page omits #app-shell-mount the shell appends itself to <body>.
 *
 * ES5-only (Chrome 58 / Android 7.1 head-unit floor). No const/let, no arrow
 * functions, no template strings, no async/await.
 *
 * Active link is detected from window.location.pathname's basename.
 */
(function () {
    'use strict';

    // Every normal Panoptes page is a possible entry point from a bookmark,
    // notification or shared link. Keep PWA discovery in the common shell so
    // Android does not lose installability merely because the user landed on
    // System, Apps or another page that historically omitted the manifest.
    // Diagnostic sandboxes do not load app-shell.js and therefore stay out.
    (function () {
        if (!document.querySelector('link[rel="manifest"]')) {
            var manifest = document.createElement('link');
            manifest.rel = 'manifest';
            manifest.href = '/manifest.json';
            document.head.appendChild(manifest);
        }
        if (!document.querySelector('link[rel~="apple-touch-icon"]')) {
            var apple = document.createElement('link');
            apple.rel = 'apple-touch-icon';
            apple.href = '../shared/apple-touch-icon.png';
            document.head.appendChild(apple);
        }
        if (!document.querySelector('meta[name="theme-color"]')) {
            var theme = document.createElement('meta');
            theme.name = 'theme-color';
            theme.content = '#0A2238';
            document.head.appendChild(theme);
        }
        if (!document.getElementById('pnPwaBootstrap')) {
            var bootstrap = document.createElement('script');
            bootstrap.id = 'pnPwaBootstrap';
            bootstrap.src = '../shared/pwa-init.js?v=index2';
            document.head.appendChild(bootstrap);
        }
    })();

    // 0.1.20 Weboberfläche in der Handy-App (HANDY_WEB_SITZUNG_VERTRAG): ?einbettung=handy blendet die eigene
    // Leiste und Kopfzeile aus (dieselbe Regel wie die Android-Hülle: data-android-embed). Für die Sitzung gemerkt,
    // weil Links innerhalb der Oberfläche den Parameter nicht tragen.
    (function () {
        var handy = false;
        try {
            handy = /(?:^|[?&])einbettung=handy(?:&|$)/.test(window.location.search);
            if (handy) window.sessionStorage.setItem('pn_einbettung', 'handy');
            else handy = window.sessionStorage.getItem('pn_einbettung') === 'handy';
            // /auth/web setzt das Cookie (Seiten wie /trips.html findet der Server nur ohne Query)
            if (!handy && /(?:^|;\s*)pn_einbettung=handy(?:;|$)/.test(document.cookie)) handy = true;
        } catch (e) { /* sessionStorage gesperrt: nur der Parameter zählt */ }
        if (handy) {
            document.documentElement.setAttribute('data-android-embed', '1');
            document.documentElement.setAttribute('data-einbettung', 'handy');
        }
    })();

    // 0.1.39 PC über die Brücke (/auth/web setzt pn_einbettung=pc): volle Leiste, aber Fahrzeug nur ansehen. Der Kern
    // lehnt jede Fahrzeug-Aktion des PCs ab (WebHandyGuard.PC_WEB_SCHREIBEN); hier fallen die Knöpfe dafür weg, damit
    // niemand etwas antippt, das nicht geht.
    (function () {
        var pc = false;
        try { pc = /(?:^|;\s*)pn_einbettung=pc(?:;|$)/.test(document.cookie); } catch (e) { /* ohne Cookie: normal */ }
        if (!pc) return;
        var de = document.documentElement;
        de.setAttribute('data-einbettung', 'pc');
        de.setAttribute('data-nur-lesen', '1');
        var st = document.createElement('style');
        st.textContent = '[data-nur-lesen] [data-home-widget="quick"],[data-nur-lesen] .pn-nur-auto{display:none!important}';
        (document.head || de).appendChild(st);
        // Knöpfe, die Fahrzeug-Befehle senden (Home.command, Klima, eigene Knöpfe), auch auf anderen Seiten
        var MUSTER = /Home\.(command|climate)\(|\/api\/vehicle\/(?!state|status)|quick-controls\/fire|sendCommand\(|vehicleCommand\(/;
        function ausblenden(wurzel) {
            var b = (wurzel || document).querySelectorAll ? (wurzel || document).querySelectorAll('[onclick]') : [];
            for (var i = 0; i < b.length; i++) {
                if (MUSTER.test(b[i].getAttribute('onclick') || '')) b[i].style.display = 'none';
            }
        }
        function los() {
            ausblenden(document);
            if (window.MutationObserver) {
                new MutationObserver(function (m) {
                    for (var i = 0; i < m.length; i++) {
                        for (var j = 0; j < m[i].addedNodes.length; j++) {
                            if (m[i].addedNodes[j].nodeType === 1) ausblenden(m[i].addedNodes[j].parentNode || m[i].addedNodes[j]);
                        }
                    }
                }).observe(document.documentElement, { childList: true, subtree: true });
            }
        }
        if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', los);
        else los();
    })();

    // 0.1.38.10 Web-Sitzung der Handy-App = Rechte der Kopplung dahinter (Kern: WebSitzungRechte). Eine Quelle zum
    // Ausblenden: GET /api/sitzung/rechte liefert die gesperrten Fahrzeug-Pfade. Der Kern prüft trotzdem jede Anfrage;
    // fragt er zurück (409 aktion_bestaetigen, außen Sicht-/Hörbares), fragt die Seite und schickt mit bestaetigt:true.
    (function () {
        var de = document.documentElement;
        if (de.getAttribute('data-einbettung') !== 'handy' || !window.fetch) return;
        function tx(k, f) {
            try { if (window.BYD && BYD.i18n && BYD.i18n.t) { var x = BYD.i18n.t(k); if (x && x !== k) return x; } } catch (e) { /* Rückfall */ }
            return f;
        }
        var band = null;
        function hinweis(text) {
            if (!text || !document.body) return;
            if (!band) {
                band = document.createElement('div');
                band.setAttribute('role', 'status');
                band.style.cssText = 'position:fixed;left:12px;right:12px;bottom:12px;z-index:9999;padding:12px 14px;border-radius:10px;'
                    + 'background:#2b2f36;color:#fff;font:15px/1.35 sans-serif;box-shadow:0 4px 16px rgba(0,0,0,.35)';
                band.addEventListener('click', function () { band.style.display = 'none'; });
                document.body.appendChild(band);
            }
            band.textContent = text;
            band.style.display = 'block';
            clearTimeout(band._t);
            band._t = setTimeout(function () { band.style.display = 'none'; }, 7000);
        }
        var echt = window.fetch;
        window.fetch = function (url, opt) {
            return echt.apply(this, arguments).then(function (r) {
                if (!r || (r.status !== 409 && r.status !== 403)) return r;
                return r.clone().json().then(function (d) {
                    if (r.status === 409 && d && d.grund === 'aktion_bestaetigen' && opt && (opt.body == null || typeof opt.body === 'string')) {
                        if (!d.frage || !window.confirm(d.frage)) return r;
                        var b;
                        try { b = JSON.parse(opt.body || '{}'); } catch (e) { return r; }
                        b.bestaetigt = true;
                        var o2 = {};
                        for (var k in opt) if (Object.prototype.hasOwnProperty.call(opt, k)) o2[k] = opt[k];
                        o2.body = JSON.stringify(b);
                        return echt.call(window, url, o2);
                    }
                    if (r.status === 409 && d && d.text && d.grund === 'nicht_im_stand') hinweis(d.text);
                    if (r.status === 403 && d && d.text && (d.grund === 'recht_fehlt' || d.grund === 'nie_web' || d.grund === 'passkey_noetig')) hinweis(d.text);
                    return r;
                }, function () { return r; });
            });
        };
        // Reiter der Fahrzeug-Seite: weg, wenn alle ihre Befehle gesperrt sind (lesen allein lohnt den Reiter nicht)
        var REITER = {
            panelSecurity: ['lock', 'flash', 'find-car', 'warnblinker'], panelTrunk: ['trunk'],
            panelClimate: ['climate', 'climate-schedule', 'battery-heat'], panelSeats: ['seat'], panelWindows: ['window'],
            panelLights: ['lights'], panelAdas: ['adas', 'setting'],
            panelCharging: ['start-charging', 'charging-schedule', 'charge-cap', 'ac-charge-current-limit'],
            panelSound: ['media', 'play-audio', 'speak', 'message', '/api/audio/engine-sound', '/api/audio/avas-tone'],
            panelSystem: ['system', '/api/system/ivi-reboot']
        };
        var zu = null, gemeldet = false;
        function pfad(p) { return p.charAt(0) === '/' ? p : '/api/vehicle/' + p; }
        function markieren(wurzel) {
            if (!zu) return;
            var n = 0, w = wurzel || document;
            var b = w.querySelectorAll ? w.querySelectorAll('[onclick]') : [];
            for (var i = 0; i < b.length; i++) {
                var oc = b[i].getAttribute('onclick') || '';
                for (var j = 0; j < zu.length; j++) {
                    if (oc.indexOf("'" + zu[j] + "'") >= 0 || oc.indexOf('"' + zu[j] + '"') >= 0) { b[i].setAttribute('data-recht-fehlt', '1'); n++; break; }
                }
            }
            // Knöpfe ohne onclick-Befehl nennen ihren Pfad selbst (0.1.43.56)
            var bp = w.querySelectorAll ? w.querySelectorAll('[data-braucht-pfad]') : [];
            for (var q = 0; q < bp.length; q++) {
                if (zu.indexOf(bp[q].getAttribute('data-braucht-pfad')) >= 0 && !bp[q].hasAttribute('data-recht-fehlt')) { bp[q].setAttribute('data-recht-fehlt', '1'); n++; }
            }
            Object.keys(REITER).forEach(function (id) {
                var alle = REITER[id].every(function (p) { return zu.indexOf(pfad(p)) >= 0; });
                if (!alle) return;
                var tab = document.querySelector('[data-panel="' + id + '"]'), panel = document.getElementById(id);
                if (tab && !tab.hasAttribute('data-recht-fehlt')) { tab.setAttribute('data-recht-fehlt', '1'); n++; }
                if (panel) panel.setAttribute('data-recht-fehlt', '1');
            });
            if (n && !gemeldet) {
                gemeldet = true;
                var schon = false;
                try { schon = window.sessionStorage.getItem('pn_recht_hinweis') === '1'; window.sessionStorage.setItem('pn_recht_hinweis', '1'); } catch (e) { /* ohne Speicher: zeigen */ }
                if (!schon) hinweis(tx('system.websitzung_ausgeblendet', 'Manche Knöpfe sind ausgeblendet, weil diesem Handy das Recht dafür fehlt. Rechte vergibst du am Auto unter Gekoppelte Geräte.'));
            }
        }
        var st = document.createElement('style');
        st.textContent = '[data-recht-fehlt]{display:none!important}';
        (document.head || de).appendChild(st);
        echt.call(window, '/api/sitzung/rechte', { credentials: 'same-origin' }).then(function (r) { return r.json(); }).then(function (d) {
            if (!d || !d.web || !d.gesperrt) return;
            zu = d.gesperrt;
            function los() {
                markieren(document);
                if (window.MutationObserver) {
                    new MutationObserver(function (m) {
                        for (var i = 0; i < m.length; i++) {
                            for (var j = 0; j < m[i].addedNodes.length; j++) {
                                if (m[i].addedNodes[j].nodeType === 1) markieren(m[i].addedNodes[j].parentNode || m[i].addedNodes[j]);
                            }
                        }
                    }).observe(de, { childList: true, subtree: true });
                }
            }
            if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', los);
            else los();
        }).catch(function () { /* ohne Antwort: der Kern sperrt trotzdem */ });
    })();

    // Web-Feinschliff 07.12.2026 (Befund B1): Gesperrtes in der eingeschränkten Web-Sitzung (403 „nur_auto_oder_pin“)
    // nicht still verstecken, sondern überall derselbe Hinweis „Nur mit vollem Login“ mit Knopf zur Anmeldung per
    // Zugangscode. Nur Anzeige: die Rechte prüft der Kern (WebHandyGuard) wie bisher.
    (function () {
        function tx(k, f) {
            try { if (window.BYD && BYD.i18n && BYD.i18n.t) { var x = BYD.i18n.t(k); if (x && x !== k) return x; } } catch (e) { /* Rückfall */ }
            return f;
        }
        function esc(s) {
            return String(s == null ? '' : s).replace(/[&<>"]/g, function (c) {
                return c === '&' ? '&amp;' : c === '<' ? '&lt;' : c === '>' ? '&gt;' : '&quot;';
            });
        }
        var stilDa = false;
        function stil() {
            if (stilDa) return;
            stilDa = true;
            var st = document.createElement('style');
            st.textContent = '.pn-gesperrt{display:flex;flex-direction:column;align-items:center;text-align:center;gap:6px;'
                + 'padding:22px 18px;margin:8px 0;border:1px dashed var(--outline-variant,rgba(127,127,127,.4));border-radius:14px;'
                + 'background:var(--surface-container-low,rgba(127,127,127,.06));color:var(--on-surface,inherit)}'
                + '.pn-gesperrt svg{width:32px;height:32px;opacity:.75;margin-bottom:4px}'
                + '.pn-gesperrt .pn-gesperrt-titel{font-size:16px;font-weight:600;margin:0}'
                + '.pn-gesperrt .pn-gesperrt-text{font-size:14px;line-height:1.45;margin:0 0 8px;max-width:46ch;'
                + 'color:var(--on-surface-variant,inherit)}'
                + '.pn-gesperrt .btn{text-decoration:none}'
                + '.pn-gesperrt.pn-klein{flex-direction:row;text-align:left;padding:10px 12px;gap:10px}'
                + '.pn-gesperrt.pn-klein svg{width:20px;height:20px;margin:0;flex:none}'
                + '.pn-gesperrt.pn-klein .pn-gesperrt-text{margin:0;flex:1}';
            (document.head || document.documentElement).appendChild(st);
        }
        function loginUrl() {
            var ziel = '/';
            try { ziel = location.pathname + location.search + location.hash; } catch (e) { /* Start */ }
            return '/login.html?redirect=' + encodeURIComponent(ziel);
        }
        var SCHLOSS = '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" '
            + 'stroke-linejoin="round" aria-hidden="true"><rect x="4" y="11" width="16" height="10" rx="2"/>'
            + '<path d="M8 11V7a4 4 0 0 1 8 0v4"/></svg>';
        // 0.1.43.36 (Fern-Vollzugriff einfach): ein Satz und der Knopf „Vollzugriff holen“ – keine Fachwörter.
        // Der Knopf ist ein Link zur Anmeldung; ist fernvoll.js da, öffnet er stattdessen „Vollzugriff holen“.
        function html(opt) {
            opt = opt || {};
            if (opt.json && opt.json.grund === 'nicht_mit_vollzugriff') {
                return SCHLOSS + '<p class="pn-gesperrt-text">' + esc(tx('gesperrt.nur_am_auto', 'Das geht nur direkt am Autobildschirm.')) + '</p>';
            }
            var text = opt.text || tx('gesperrt.text', 'Dafür brauchst du vollen Zugriff.');
            var knopf = '<a class="btn btn-primary pn-gesperrt-holen" href="' + esc(loginUrl()) + '">' + esc(tx('gesperrt.knopf', 'Vollzugriff holen')) + '</a>';
            return SCHLOSS + '<p class="pn-gesperrt-text">' + esc(text) + '</p>' + knopf;
        }
        document.addEventListener('click', function (ev) {
            var t = ev.target;
            while (t && t !== document && !(t.className && String(t.className).indexOf('pn-gesperrt-holen') >= 0)) t = t.parentNode;
            if (!t || t === document || !window.PanoptesFernvoll) return;
            ev.preventDefault();
            PanoptesFernvoll.holen();
        });
        /**
         * Hinweis in {@code ziel} zeigen. opt.ersetzen: Inhalt von ziel ersetzen (sonst oben einfügen),
         * opt.klein: einzeilig, opt.text: eigener Satz, opt.json: 403-Antwort (für „Vollzugriff anfragen“). Mehrfacher Aufruf zeichnet denselben Hinweis neu.
         */
        function zeige(ziel, opt) {
            if (!ziel) return null;
            opt = opt || {};
            stil();
            var el = ziel.querySelector ? ziel.querySelector(':scope > .pn-gesperrt') : null;
            if (opt.ersetzen) { ziel.innerHTML = ''; el = null; }
            if (!el) {
                el = document.createElement('div');
                el.setAttribute('role', 'note');
                if (ziel.firstChild) ziel.insertBefore(el, ziel.firstChild); else ziel.appendChild(el);
            }
            el.className = 'pn-gesperrt' + (opt.klein ? ' pn-klein' : '');
            el.innerHTML = html(opt);
            return el;
        }
        function weg(ziel) {
            if (!ziel || !ziel.querySelectorAll) return;
            var a = ziel.querySelectorAll('.pn-gesperrt');
            for (var i = 0; i < a.length; i++) if (a[i].parentNode === ziel) ziel.removeChild(a[i]);
        }
        /**
         * Ganze Karte/Fläche sperren (an=true): übrige Kinder von {@code ziel} ausblenden, Hinweis zeigen; an=false holt
         * alles zurück. Die Elemente bleiben im DOM, damit die Seite sie später wieder füllen kann.
         */
        function sperre(ziel, an, opt) {
            if (!ziel) return;
            var k = ziel.children || [];
            if (an) {
                zeige(ziel, opt);
                for (var i = 0; i < k.length; i++) {
                    if (k[i].className && String(k[i].className).indexOf('pn-gesperrt') >= 0) continue;
                    if (!k[i].hasAttribute('data-pn-gesperrt-weg')) {
                        k[i].setAttribute('data-pn-gesperrt-weg', k[i].style.display || '-');
                        k[i].style.display = 'none';
                    }
                }
            } else {
                weg(ziel);
                for (var j = 0; j < k.length; j++) {
                    var alt = k[j].getAttribute('data-pn-gesperrt-weg');
                    if (alt == null) continue;
                    k[j].style.display = alt === '-' ? '' : alt;
                    k[j].removeAttribute('data-pn-gesperrt-weg');
                }
            }
        }
        var sitzungP = null;
        window.PanoptesGesperrt = {
            sperre: sperre,
            /** 403 = in dieser Sitzung gesperrt (nur_auto_oder_pin, Recht fehlt). */
            ist: function (r) { return !!r && r.status === 403; },
            loginUrl: loginUrl,
            html: html,
            zeige: zeige,
            weg: weg,
            /** Promise → true, wenn dies die eingeschränkte Web-Sitzung ist (GET /api/sitzung/rechte, einmal je Seite). */
            eingeschraenkt: function () {
                if (!sitzungP) {
                    sitzungP = window.fetch ? fetch('/api/sitzung/rechte', { cache: 'no-store', credentials: 'same-origin' })
                        .then(function (r) { return r.ok ? r.json() : null; })
                        .then(function (d) { return !!(d && d.web); }, function () { return false; })
                        : Promise.resolve(false);
                }
                return sitzungP;
            }
        };
    })();

    // Web-Feinschliff 07.12.2026 (Befund B2): Bricht bei langsamer Verbindung ein Skript oder eine Abfrage ab, bleibt die
    // Seite nicht still leer. Abfragen (GET) werden zweimal wiederholt; ein fehlendes Skript lädt die Seite nach einem
    // kurzen Hinweis neu (höchstens zweimal in 2 Minuten, dann nur noch der Knopf).
    (function () {
        if (!window.fetch || window.PanoptesLangsam) return;
        function tx(k, f, v) {
            var s = f;
            try { if (window.BYD && BYD.i18n && BYD.i18n.t) { var x = BYD.i18n.t(k, v); if (x && x !== k) return x; } } catch (e) { /* Rückfall */ }
            if (v) for (var n in v) s = s.split('{' + n + '}').join(v[n]);
            return s;
        }
        var band = null, timer = null, gesehen = 0;
        function versuche() {
            try {
                var a = JSON.parse(sessionStorage.getItem('pn.langsam') || '[]'), jetzt = Date.now(), r = [];
                for (var i = 0; i < a.length; i++) if (jetzt - a[i] < 120000) r.push(a[i]);
                return r;
            } catch (e) { return [0, 0, 0]; }
        }
        function merke() {
            try { var a = versuche(); a.push(Date.now()); sessionStorage.setItem('pn.langsam', JSON.stringify(a)); } catch (e) { /* ohne Speicher */ }
        }
        function neuLaden() { merke(); try { location.reload(); } catch (e) { /* nichts */ } }
        function zeige(skript) {
            if (!document.body) {
                document.addEventListener('DOMContentLoaded', function () { zeige(skript); });
                return;
            }
            if (!skript && Date.now() - gesehen < 60000 && band && band.style.display !== 'none') return;
            gesehen = Date.now();
            if (!band) {
                band = document.createElement('div');
                band.id = 'pnLangsam';
                band.setAttribute('role', 'alert');
                band.style.cssText = 'position:fixed;left:50%;top:12px;transform:translateX(-50%);z-index:10000;max-width:calc(100% - 24px);'
                    + 'display:flex;align-items:center;gap:12px;padding:10px 12px 10px 16px;border-radius:12px;'
                    + 'background:#3a2f12;color:#fff;border:1px solid #d9a521;font:15px/1.35 sans-serif;box-shadow:0 6px 20px rgba(0,0,0,.35)';
                band.innerHTML = '<span id="pnLangsamText"></span>'
                    + '<button type="button" id="pnLangsamKnopf" style="flex:none;border:0;border-radius:8px;padding:8px 14px;'
                    + 'background:#d9a521;color:#1a1400;font:600 14px sans-serif;cursor:pointer"></button>'
                    + '<button type="button" id="pnLangsamZu" aria-label="x" style="flex:none;border:0;background:none;color:#fff;'
                    + 'font:20px sans-serif;cursor:pointer;padding:0 4px">×</button>';
                document.body.appendChild(band);
                document.getElementById('pnLangsamKnopf').onclick = neuLaden;
                document.getElementById('pnLangsamZu').onclick = function () { clearInterval(timer); band.style.display = 'none'; };
            }
            document.getElementById('pnLangsamKnopf').textContent = tx('langsam.knopf', 'Neu laden');
            var text = document.getElementById('pnLangsamText');
            clearInterval(timer);
            band.style.display = 'flex';
            if (skript && versuche().length < 2) {
                var n = 5;
                var setze = function () {
                    text.textContent = tx('langsam.text', 'Verbindung langsam – neu laden') + ' · '
                        + tx('langsam.auto', 'neuer Versuch in {n} s', { n: n });
                };
                setze();
                timer = setInterval(function () { n--; if (n <= 0) { clearInterval(timer); neuLaden(); } else setze(); }, 1000);
            } else {
                text.textContent = tx('langsam.text', 'Verbindung langsam – neu laden');
            }
        }
        function gut() { if (band && band.style.display !== 'none' && !timer) band.style.display = 'none'; }
        // Skript der eigenen Seite lädt nicht (Abbruch, Zeitüberschreitung)
        window.addEventListener('error', function (e) {
            var t = e && e.target;
            if (!t || t === window || t.tagName !== 'SCRIPT' || !t.src) return;
            try { if (new URL(t.src, location.href).origin !== location.origin) return; } catch (x) { return; }
            zeige(true);
        }, true);
        var echt = window.fetch;
        function lesend(url, opt) {
            if (typeof url !== 'string') return false;
            var m = opt && opt.method ? String(opt.method).toUpperCase() : 'GET';
            return (m === 'GET' || m === 'HEAD') && !(opt && opt.signal);
        }
        window.fetch = function (url, opt) {
            var self = this, args = arguments;
            if (!lesend(url, opt)) return echt.apply(self, args);
            var nr = 0;
            function versuch() {
                return echt.apply(self, args).then(function (r) { if (nr) gut(); return r; }, function (err) {
                    if (nr >= 2) { zeige(false); throw err; }
                    nr++;
                    return new Promise(function (ok) { setTimeout(ok, nr === 1 ? 1500 : 4000); }).then(versuch);
                });
            }
            return versuch();
        };
        window.PanoptesLangsam = { zeige: zeige };
    })();

    // The Android app supplies its own navigation rail and injects
    // AndroidBridge before the page starts loading. Its post-load CSS hides
    // this web sidebar, so rendering the sidebar's 3D vehicle there wastes a
    // full GLB parse and can race the visible aux canvas. Standalone/tunnel
    // pages have no bridge and keep the normal sidebar renderer.
    var embeddedInNativeApp =
        typeof window.AndroidBridge !== 'undefined';

    // Anzeige-Modus fürs Auto-Display (Koordination 21.10., 0.1.7.1): die native Hülle zeigt diese
    // Oberfläche vollflächig. Erkennung: html[data-android-app], „PanoptesDisplay“ im User-Agent, ?anzeige=auto (Test);
    // für die Sitzung gemerkt. Große Touch-Ziele, Fahr-Modus, Zurück, Ladebalken, Offline-Hinweis: anzeige.js/.css.
    // Alte WebViews (Chromium 74 am Surf): Flexbox-gap nachbilden; das Skript prüft selbst, ob es nötig ist.
    (function () {
        var k = document.createElement('script');
        k.src = '../shared/kompat.js?v=1';
        document.head.appendChild(k);
        // 07.12.2026 Fern-Vollzugriff: Band „Vollzugriff aktiv · Abmelden“ und Knopf „Vollzugriff anfragen“ (nicht am Login)
        if (!/login\.html$/.test(location.pathname)) {
            var fv = document.createElement('script');
            fv.src = '../shared/fernvoll.js?v=3';
            document.head.appendChild(fv);
            // 0.1.43.55 Werkstattmodus: Band und PIN-Feld auf jeder Seite, solange er läuft
            var ws = document.createElement('script');
            ws.src = '../shared/werkstatt.js?v=1';
            document.head.appendChild(ws);
        }
    })();

    var anzeigeAuto = false;
    try {
        if (/[?&]anzeige=auto(&|$)/.test(location.search)) sessionStorage.setItem('pn.anzeige', 'auto');
        if (/[?&]anzeige=aus(&|$)/.test(location.search)) sessionStorage.removeItem('pn.anzeige');
        anzeigeAuto = sessionStorage.getItem('pn.anzeige') === 'auto';
    } catch (e) {}
    // AndroidBridge allein reicht nicht: die gibt es auch in den alten eingebetteten Seiten der nativen Leiste.
    if (!anzeigeAuto && (/PanoptesDisplay/.test(navigator.userAgent || '')
            || document.documentElement.hasAttribute('data-android-app'))) anzeigeAuto = true;
    function anzeigeCss() {
        if (document.getElementById('pnAnzeigeCss')) return;
        var ac = document.createElement('link');
        ac.id = 'pnAnzeigeCss';
        ac.rel = 'stylesheet';
        ac.href = '../shared/anzeige.css?v=7';
        document.head.appendChild(ac);
    }
    var anzeigeJs = false;
    function anzeigeAktivieren() {
        if (anzeigeJs) return;
        anzeigeJs = true;
        anzeigeAuto = true;
        try { sessionStorage.setItem('pn.anzeige', 'auto'); } catch (e) {}
        document.documentElement.setAttribute('data-anzeige', 'auto');
        anzeigeCss();
        var sa = document.createElement('script');
        sa.src = '../shared/anzeige.js?v=7';
        document.head.appendChild(sa);
        // Display spät erkannt: Darstellung (Standard leicht) und Kern-Wert nachziehen
        dstAnwenden();
        dstAbgleichen();
        if (window.PanoptesDarstellung && PanoptesDarstellung.taktStarten) PanoptesDarstellung.taktStarten();
    }
    // Die App-Hülle setzt html[data-android-app] je nach Zeitpunkt erst nach dem Laden: dann nachträglich einschalten.
    function anzeigeStarten() {
        if (anzeigeAuto || document.documentElement.hasAttribute('data-android-app')) { anzeigeAktivieren(); return; }
        if (!window.MutationObserver) return;
        var mo = new MutationObserver(function () {
            if (document.documentElement.hasAttribute('data-android-app')) { mo.disconnect(); anzeigeAktivieren(); }
        });
        mo.observe(document.documentElement, { attributes: true, attributeFilter: ['data-android-app'] });
    }
    if (anzeigeAuto) {
        try { sessionStorage.setItem('pn.anzeige', 'auto'); } catch (e) {}
        document.documentElement.setAttribute('data-anzeige', 'auto');
        // Tag/Nacht wie das Auto, solange niemand selbst ein Design gewählt hat
        try {
            if (!localStorage.getItem('surfmate_theme')) {
                var hell = window.matchMedia && window.matchMedia('(prefers-color-scheme: light)').matches;
                document.documentElement.setAttribute('data-theme', hell ? 'light' : 'dark');
            }
        } catch (e) {}
        anzeigeCss();
    }

    // ---------------------------------------------------------------- Darstellung im Auto: leicht | voll
    // Gemessen 21.10. (Chrome 74-Niveau, CPU 6× gedrosselt, 1280×720): die 3D-Karte auf Start hält den
    // Hauptthread über 100 % (6 Bilder/s); in 2D ohne Dauer-Animationen 59 Bilder/s bei 14 %.
    // „Leicht“: Karten nur 2D (ohne Gelände/3D-Gebäude), kein backdrop-filter, Dauer-Animationen laufen
    // nur einmal, große 3D-Ansichten des Autos erst auf Tipp (die kleine Draufsicht bleibt).
    // Standard am Display „leicht“, an Handy/PC „voll“.
    // Am Display gilt die Kern-Einstellung anzeige.darstellung (sofern vorhanden), localStorage ist Spiegel;
    // Handy/PC speichern nur lokal. Wirkt sofort (Attribut html[data-darstellung] + Ereignis pn-darstellung).
    var DST_KEY = 'pn.darstellung', DST_FELD = 'anzeige.darstellung';
    var dstKern = null;   // null = unbekannt, false = Kern ohne Feld, true = Kern führt
    function dstDisplay() {
        return anzeigeAuto || /PanoptesDisplay/.test(navigator.userAgent || '')
            || document.documentElement.hasAttribute('data-android-app');
    }
    function dstLokal() {
        var v = null;
        try { v = localStorage.getItem(DST_KEY); } catch (e) { v = null; }
        return v === 'leicht' || v === 'voll' ? v : null;
    }
    function dstWert() { return dstLokal() || (dstDisplay() ? 'leicht' : 'voll'); }
    function dstCss() {
        if (document.getElementById('pnDstCss')) return;
        var s = document.createElement('style');
        s.id = 'pnDstCss';
        var L = 'html[data-darstellung="leicht"] ';
        s.textContent =
            L + '*,' + L + '*::before,' + L + '*::after{-webkit-backdrop-filter:none!important;backdrop-filter:none!important;' +
            'animation-iteration-count:1!important}' +
            'html[data-darstellung="leicht"][data-pn-shell] .sidebar.pn-rail,' + L + '.app-bar,' + L + '.bottom-tabs' +
            '{background:var(--bg-base,#0A2238)!important}' +
            '.pn-3d-tipp{position:absolute;top:0;right:0;bottom:0;left:0;display:flex;align-items:center;justify-content:center}' +
            '.pn-3d-tipp button{min-height:48px;padding:0 16px;border-radius:12px;border:1px solid var(--sm-line,rgba(255,255,255,.2));' +
            'background:rgba(7,26,43,.85);color:#e6f1f4;font-size:14px;font-weight:600;cursor:pointer}';
        (document.head || document.documentElement).appendChild(s);
    }
    function dstAnwenden() {
        var v = dstWert(), de = document.documentElement;
        if (de.getAttribute('data-darstellung') === v) return;
        de.setAttribute('data-darstellung', v);
        try {
            var ev = document.createEvent('CustomEvent');
            ev.initCustomEvent('pn-darstellung', false, false, { wert: v });
            window.dispatchEvent(ev);
        } catch (e) {}
    }
    function dstSpiegel(v) { try { localStorage.setItem(DST_KEY, v); } catch (e) {} }
    // allen = auch am Handy/PC lesen (für „Für das Auto-Display“ aus der Ferne, 0.1.38.7)
    function dstKernLesen(allen) {
        if (!window.fetch || (!allen && !dstDisplay())) return Promise.resolve(null);
        return fetch('/api/einstellungen', { cache: 'no-store', credentials: 'same-origin' })
            .then(function (r) { return r.ok ? r.json() : null; })
            .then(function (d) {
                if (!d || !d.werte) return null;
                var f = d.werte[DST_FELD];
                if (!f) { dstKern = false; return { etag: d.etag, wert: null }; }
                dstKern = true;
                return { etag: d.etag, wert: f.wert === 'voll' ? 'voll' : 'leicht' };
            })
            .catch(function () { return null; });
    }
    var dstAbgleich = null;
    function dstAbgleichen() {
        if (dstAbgleich) return dstAbgleich;
        dstAbgleich = dstKernLesen().then(function (r) {
            if (r && r.wert) { dstSpiegel(r.wert); dstAnwenden(); }
            return dstWert();
        });
        return dstAbgleich;
    }
    // Speichern. ziel „auto“ = im Kern (gilt für das Auto-Display, auch vom PC/Handy aus, PUT mit etag, danach
    // zurücklesen); ziel „geraet“ = nur in diesem Browser. Ohne Angabe: am Display Kern, sonst lokal (wie bisher).
    function dstSetzen(v, ziel) {
        if (v !== 'leicht' && v !== 'voll') return Promise.resolve(false);
        ziel = ziel || (dstDisplay() ? 'auto' : 'geraet');
        if (ziel === 'geraet') { dstSpiegel(v); dstAnwenden(); return Promise.resolve(dstWert() === v); }
        return dstKernLesen(true).then(function (r) {
            if (!r || r.wert === null) {
                // Auto ohne Kern-Feld (altes Panoptes): nur am Display lokal weiter
                if (dstDisplay()) { dstSpiegel(v); dstAnwenden(); return dstWert() === v; }
                return false;
            }
            var w = {}; w[DST_FELD] = v;
            return fetch('/api/einstellungen', {
                method: 'PUT', credentials: 'same-origin', headers: { 'Content-Type': 'application/json' },
                body: JSON.stringify({ etag: r.etag, werte: w })
            }).then(function () { return dstKernLesen(true); }).then(function (r2) {
                if (!r2 || r2.wert !== v) return false;
                if (dstDisplay()) { dstSpiegel(v); dstAnwenden(); }
                return true;
            });
        }).catch(function () { return false; });
    }
    function dstT(k, f) {
        try {
            if (window.BYD && BYD.i18n && BYD.i18n.t) { var x = BYD.i18n.t(k); if (x && x !== k) return x; }
        } catch (e) {}
        return f;
    }
    // Schalter „Darstellung im Auto: Leicht / Voll“. ziel „auto“: Kern (Auto-Display), „geraet“: nur dieser Browser.
    function dstWaehler(box, ziel) {
        if (!box) return Promise.resolve();
        ziel = ziel || (dstDisplay() ? 'auto' : 'geraet');
        if (ziel === 'auto' && !dstDisplay()) {
            return dstKernLesen(true).then(function (r) { dstZeichnen(box, ziel, r && r.wert ? r.wert : 'leicht'); });
        }
        dstZeichnen(box, ziel, dstWert());
        return Promise.resolve();
    }
    function dstZeichnen(box, ziel, akt) {
        box.innerHTML = '';
        var zeile = document.createElement('div');
        zeile.className = 'pn-dst-zeile';
        zeile.style.cssText = 'display:flex;flex-wrap:wrap;margin-top:8px';
        [['leicht', 'Leicht'], ['voll', 'Voll']].forEach(function (o) {
            var b = document.createElement('button');
            b.type = 'button';
            b.setAttribute('data-dst', o[0]);
            b.setAttribute('aria-pressed', akt === o[0] ? 'true' : 'false');
            b.textContent = dstT('settings.anzeige.darstellung.' + o[0], o[1]);
            b.style.cssText = 'min-height:48px;min-width:120px;margin:0 8px 8px 0;padding:0 18px;border-radius:12px;font-size:15px;' +
                'font-weight:600;cursor:pointer;border:1px solid var(--outline,#2a6474);' +
                (akt === o[0] ? 'background:var(--primary,#5FD6E6);color:var(--on-primary,#06283a)' : 'background:transparent;color:inherit');
            b.onclick = function () {
                b.disabled = true;
                dstSetzen(o[0], ziel).then(function (ok) {
                    dstWaehler(box, ziel);
                    if (!ok) {
                        var f = document.createElement('div');
                        f.className = 'sys-note';
                        f.textContent = dstT('darstellung.fehler', 'Speichern hat nicht geklappt. Die Darstellung ist unverändert.');
                        box.appendChild(f);
                    }
                });
            };
            zeile.appendChild(b);
        });
        box.appendChild(zeile);
        var h = document.createElement('div');
        h.className = 'sys-note';
        h.textContent = akt === 'voll'
            ? dstT('darstellung.voll_hinweis', 'Voll zeigt 3D-Karte, Effekte und Animationen. Am Bildschirm im Auto kostet das spürbar Leistung und kann ruckeln.')
            : dstT('darstellung.leicht_hinweis', 'Leicht: Karten in 2D, ohne Unschärfe-Effekte und Dauer-Animationen. So läuft die Oberfläche im Auto flüssig.');
        box.appendChild(h);
        var g = document.createElement('div');
        g.className = 'sys-note';
        g.textContent = ziel === 'auto'
            ? dstT('darstellung.auto_wirkt', 'Gilt für den Bildschirm im Auto. Das Auto übernimmt es in wenigen Sekunden.')
            : dstT('darstellung.nur_hier', 'Gilt nur für dieses Gerät bzw. diesen Browser, nicht im Auto.');
        box.appendChild(g);
    }
    // ---------------------------------------------------------------- weitere Auto-Display-Einstellungen im Kern (0.1.38.7)
    // Befehle-Ansicht (Seite Steuerung) und Fahrzeugseite (einfach/3D): Kern-Feld führt am Auto-Display, vom PC/Handy aus
    // änderbar; „nur dieses Gerät“ bleibt localStorage (pn.befehle.ansicht / vc.viewMode).
    var AZ = {
        befehleAnsicht: {
            feld: 'anzeige.befehleAnsicht', lokal: 'pn.befehle.ansicht', std: 'automatisch',
            opt: [['automatisch', 'befehle_automatisch', 'Automatisch'], ['auto', 'befehle_auto', 'Auto zeigen'], ['kacheln', 'befehle_kacheln', 'Kacheln']],
            titel: ['befehle_titel', 'Steuerung-Ansicht'],
            hilfe: ['befehle_hilfe', 'Auf der Seite Steuerung: Automatisch richtet sich nach der Bildschirmbreite. Auto zeigt das Auto, Kacheln zeigt große Kacheln.']
        },
        fahrzeugAnsicht: {
            feld: 'anzeige.fahrzeugAnsicht', lokal: 'vc.viewMode', std: 'lite',
            opt: [['lite', 'fahrzeug_lite', 'Einfach'], ['immersive', 'fahrzeug_immersive', '3D']],
            titel: ['fahrzeug_titel', 'Fahrzeugseite'],
            hilfe: ['fahrzeug_hilfe', 'Einfach zeigt nur die Bedienung. 3D lädt die 3D-Ansicht und kostet am Display spürbar Leistung.']
        }
    };
    function azGueltig(name, v) {
        var o = AZ[name].opt;
        for (var i = 0; i < o.length; i++) if (o[i][0] === v) return true;
        return false;
    }
    function azLokal(name) {
        var v = null;
        try { v = localStorage.getItem(AZ[name].lokal); } catch (e) { v = null; }
        if (name === 'befehleAnsicht') return v === 'auto' || v === 'kacheln' ? v : 'automatisch';
        return v === 'immersive' ? 'immersive' : 'lite';
    }
    function azEreignis(name, v) {
        try {
            var ev = document.createEvent('CustomEvent');
            ev.initCustomEvent('pn-' + name, false, false, { wert: v });
            window.dispatchEvent(ev);
        } catch (e) {}
    }
    function azSpiegel(name, v) {
        try {
            if (name === 'befehleAnsicht' && v === 'automatisch') localStorage.removeItem(AZ[name].lokal);
            else localStorage.setItem(AZ[name].lokal, v);
        } catch (e) {}
    }
    /** Display-Takt: neuen Kern-Wert spiegeln und anwenden. */
    function azUebernehmen(name, v) {
        if (!AZ[name] || !azGueltig(name, v)) return;
        if (azLokal(name) !== v) { azSpiegel(name, v); azEreignis(name, v); }
    }
    function azKern() {
        return fetch('/api/einstellungen', { cache: 'no-store', credentials: 'same-origin' })
            .then(function (r) { return r.ok ? r.json() : null; })
            .then(function (d) { return d && d.werte ? d : null; });
    }
    function azKernWert(name) {
        return azKern().then(function (d) {
            var f = d && d.werte[AZ[name].feld];
            return f && azGueltig(name, f.wert) ? f.wert : null;
        }).catch(function () { return null; });
    }
    function azSetzenKern(name, v) {
        if (!AZ[name] || !azGueltig(name, v) || !window.fetch) return Promise.resolve(false);
        return azKern().then(function (d) {
            if (!d || !d.werte[AZ[name].feld]) return false;
            var w = {}; w[AZ[name].feld] = v;
            return fetch('/api/einstellungen', {
                method: 'PUT', credentials: 'same-origin', headers: { 'Content-Type': 'application/json' },
                body: JSON.stringify({ etag: d.etag, werte: w })
            }).then(function () { return azKernWert(name); }).then(function (n) {
                if (n !== v) return false;
                if (dstDisplay()) azSpiegel(name, v);
                return true;
            });
        }).catch(function () { return false; });
    }
    function azSetzenLokal(name, v) {
        if (!AZ[name] || !azGueltig(name, v)) return Promise.resolve(false);
        azSpiegel(name, v); azEreignis(name, v);
        return Promise.resolve(azLokal(name) === v);
    }
    function azWaehler(box, name, ziel) {
        if (!box || !AZ[name]) return Promise.resolve();
        ziel = ziel || (dstDisplay() ? 'auto' : 'geraet');
        if (ziel === 'auto' && !dstDisplay()) {
            return azKernWert(name).then(function (w) { azZeichnen(box, name, ziel, w || AZ[name].std); });
        }
        azZeichnen(box, name, ziel, ziel === 'auto' ? azLokal(name) : azLokal(name));
        return Promise.resolve();
    }
    function azZeichnen(box, name, ziel, akt) {
        var def = AZ[name];
        box.innerHTML = '';
        var zeile = document.createElement('div');
        zeile.style.cssText = 'display:flex;flex-wrap:wrap;margin-top:8px';
        def.opt.forEach(function (o) {
            var b = document.createElement('button');
            b.type = 'button';
            b.setAttribute('data-az', o[0]);
            b.setAttribute('aria-pressed', akt === o[0] ? 'true' : 'false');
            b.textContent = dstT('display.' + o[1], o[2]);
            b.style.cssText = 'min-height:48px;min-width:120px;margin:0 8px 8px 0;padding:0 18px;border-radius:12px;font-size:15px;' +
                'font-weight:600;cursor:pointer;border:1px solid var(--outline,#2a6474);' +
                (akt === o[0] ? 'background:var(--primary,#5FD6E6);color:var(--on-primary,#06283a)' : 'background:transparent;color:inherit');
            b.onclick = function () {
                b.disabled = true;
                (ziel === 'auto' ? azSetzenKern(name, o[0]) : azSetzenLokal(name, o[0])).then(function (ok) {
                    azWaehler(box, name, ziel);
                    if (!ok) {
                        var f = document.createElement('div');
                        f.className = 'sys-note';
                        f.textContent = dstT('darstellung.fehler', 'Speichern hat nicht geklappt. Die Darstellung ist unverändert.');
                        box.appendChild(f);
                    }
                });
            };
            zeile.appendChild(b);
        });
        box.appendChild(zeile);
        var g = document.createElement('div');
        g.className = 'sys-note';
        g.textContent = ziel === 'auto'
            ? dstT('darstellung.auto_wirkt', 'Gilt für den Bildschirm im Auto. Das Auto übernimmt es in wenigen Sekunden.')
            : dstT('darstellung.nur_hier', 'Gilt nur für dieses Gerät bzw. diesen Browser, nicht im Auto.');
        box.appendChild(g);
    }
    window.PanoptesAnzeige = {
        display: dstDisplay, waehler: azWaehler, setzenKern: azSetzenKern, kernWert: azKernWert,
        lokal: azLokal, felder: AZ,
        titel: function (name) { return dstT('display.' + AZ[name].titel[0], AZ[name].titel[1]); },
        hilfe: function (name) { return dstT('display.' + AZ[name].hilfe[0], AZ[name].hilfe[1]); }
    };

    // 0.1.38.7: Das Auto-Display übernimmt Änderungen aus dem Kern (auch vom PC/Handy) ohne Neuladen:
    // alle 8 s drei kleine Werte (Darstellung, Startansicht, Hell/Dunkel), nur solange die Seite sichtbar ist.
    // 0.1.43.7 (Paket E, E2E_01436b H1): Nach install -r öffnet die App ihre Seite, während noch der alte Kern
    // antwortet – die erste Seite trug dann bis zum nächsten Seitenwechsel alte Dateien (theme.js Stand 13, app-shell.js Stand pn37).
    // Der Kern meldet eine kurze Kennung seiner ?v=-Zähler (Profil beim Laden, am Auto-Display im ohnehin laufenden
    // 8-s-Abgleich). Nur wenn sie neu ist, holt die Seite die Liste und vergleicht ihre eigenen Verweise; weicht einer ab,
    // lädt sie genau einmal neu. Kein eigenes Abfragen im Takt.
    // Schleifenschutz: je Kennung höchstens ein Neuladen, dazwischen mindestens 60 s; ohne sessionStorage nie.
    // 0.1.43.8 (Paket H, E2E_01437 H1-H3): Aufschub nur bei Texteingabe (nicht Checkbox/Radio/Knopf); ein Wechsel, den
    // die 60-s-Sperre zurückhält, wird beim nächsten Abgleich nachgeholt; app-shell.css (per @import) zählt mit.
    var STAND_KEY = 'pn.stand', STAND_NEU_KEY = 'pn.stand.neu';
    var standGeprueft = null, standLaeuft = false;
    function standMerken(m, u) {
        var r = /([\w.-]+\.(?:js|css))\?v=([\w.-]+)/.exec(u || '');
        if (r) m[r[1]] = r[2];
    }
    function standImporte(m, blatt, tiefe) {
        var regeln = null;
        try { regeln = blatt.cssRules; } catch (e) { return; }
        if (!regeln) return;
        for (var i = 0; i < regeln.length; i++) {
            if (regeln[i].type !== 3) continue;   // CSSImportRule
            standMerken(m, regeln[i].href);
            if (tiefe < 2 && regeln[i].styleSheet) standImporte(m, regeln[i].styleSheet, tiefe + 1);
        }
    }
    function standEigene() {
        var m = {}, els = document.querySelectorAll('script[src],link[href]');
        for (var i = 0; i < els.length; i++) standMerken(m, els[i].getAttribute('src') || els[i].getAttribute('href'));
        try {
            for (var j = 0; j < document.styleSheets.length; j++) standImporte(m, document.styleSheets[j], 0);
        } catch (e) {}
        return m;
    }
    function standAbweichung(eigene, kern) {
        for (var n in eigene) {
            if (!eigene.hasOwnProperty(n) || !kern.hasOwnProperty(n)) continue;
            if (kern[n] !== eigene[n]) return n + '?v=' + eigene[n] + ' -> ' + kern[n];
        }
        return null;
    }
    var STAND_KEIN_TEXT = { checkbox: 1, radio: 1, button: 1, submit: 1, reset: 1, range: 1, color: 1, file: 1, image: 1, hidden: 1 };
    function standTexteingabe() {
        var a = document.activeElement, tag = a && a.tagName;
        if (tag === 'TEXTAREA' || tag === 'SELECT') return true;
        if (tag === 'INPUT') return !STAND_KEIN_TEXT[String(a.getAttribute('type') || 'text').toLowerCase()];
        return !!(a && a.isContentEditable);
    }
    function standNeuLaden(kennung, grund) {
        if (standTexteingabe()) { standGeprueft = null; return false; }   // später, Eingabe nicht verlieren
        var jetzt = Date.now(), alt = null, ks = [];
        try {
            alt = JSON.parse(sessionStorage.getItem(STAND_NEU_KEY) || 'null');
            if (alt) ks = alt.ks || (alt.k ? [alt.k] : []);
            for (var i = 0; i < ks.length; i++) if (ks[i] === kennung) return false;   // je Kennung höchstens einmal
            if (alt && jetzt - (alt.t || 0) < 60000) { standGeprueft = null; return false; }   // Sperre: beim nächsten Abgleich nachholen
            ks.push(kennung);
            if (ks.length > 8) ks = ks.slice(ks.length - 8);
            sessionStorage.setItem(STAND_NEU_KEY, JSON.stringify({ ks: ks, t: jetzt }));
        } catch (e) { return false; }
        try { console.info('[Panoptes] Seite veraltet (' + grund + '), lade einmal neu'); } catch (e) {}
        location.reload();
        return true;
    }
    function standVergleichen(d) {
        if (!d || !d.kennung || !d.zaehler) return;
        standGeprueft = d.kennung;
        var grund = standAbweichung(standEigene(), d.zaehler);
        if (grund) standNeuLaden(d.kennung, grund);
    }
    function standPruefen(kennung) {
        if (standLaeuft || !window.fetch) return;
        if (kennung && kennung === standGeprueft) return;
        var gemerkt = null;
        try { gemerkt = JSON.parse(sessionStorage.getItem(STAND_KEY) || 'null'); } catch (e) {}
        if (kennung && gemerkt && gemerkt.kennung === kennung) { standVergleichen(gemerkt); return; }
        standLaeuft = true;
        fetch('/api/system/webstand', { cache: 'no-store', credentials: 'same-origin' })
            .then(function (r) { return r.ok ? r.json() : null; })
            .then(function (d) {
                standLaeuft = false;
                if (!d || !d.kennung) return;
                try { sessionStorage.setItem(STAND_KEY, JSON.stringify(d)); } catch (e) {}
                standVergleichen(d);
            }, function () { standLaeuft = false; });
    }
    // PC und Handy: beim Zurückkehren auf den Reiter (das Auto-Display prüft im Anzeige-Abgleich)
    try {
        document.addEventListener('visibilitychange', function () { if (!document.hidden && !dstDisplay()) standPruefen(null); });
    } catch (e) {}

    var anzeigeTaktId = null;
    function anzeigeAbfragen() {
        // 0.1.43.27 (Speicher): pnPausiert = App im Hintergrund (WebView 74 meldet hidden nicht sicher)
        if (document.hidden || window.pnPausiert || !window.fetch) return;
        fetch('/api/einstellungen/anzeige', { cache: 'no-store', credentials: 'same-origin' })
            .then(function (r) { return r.ok ? r.json() : null; })
            .then(function (d) {
                if (!d) return;
                if (d.webStand) standPruefen(d.webStand);
                if (d.darstellung === 'leicht' || d.darstellung === 'voll') {
                    if (dstLokal() !== d.darstellung) dstSpiegel(d.darstellung);
                    dstAnwenden();
                }
                if (window.PanoptesHomeLayout && PanoptesHomeLayout.uebernehmen) PanoptesHomeLayout.uebernehmen(d.startAnsicht);
                if (window.BYD && BYD.theme && BYD.theme.kernAnwenden) BYD.theme.kernAnwenden(d.thema);
                azUebernehmen('befehleAnsicht', d.befehleAnsicht);
                azUebernehmen('fahrzeugAnsicht', d.fahrzeugAnsicht);
            })
            .catch(function () { });
    }
    function anzeigeTaktStarten() {
        if (anzeigeTaktId || !dstDisplay() || !window.fetch) return;
        anzeigeTaktId = setInterval(anzeigeAbfragen, 8000);
        // gleich nach dem Laden einmal (Kern-Thema an die App melden), dann im Takt
        setTimeout(anzeigeAbfragen, 1500);
        try { document.addEventListener('visibilitychange', function () { if (!document.hidden) anzeigeAbfragen(); }); } catch (e) {}
    }
    dstCss();
    dstAnwenden();
    window.PanoptesDarstellung = {
        wert: dstWert, leicht: function () { return dstWert() === 'leicht'; },
        setzen: dstSetzen, abgleichen: dstAbgleichen, waehler: dstWaehler, display: dstDisplay, taktStarten: anzeigeTaktStarten
    };
    if (dstDisplay()) { dstAbgleichen(); anzeigeTaktStarten(); }

    // ---------------------------------------------------------------- Position in einer Karten-App öffnen (0.1.9)
    // Nur auf Klick. Android-Handy: geo:-Link (öffnet die Navi-App des Nutzers, kein Webdienst dazwischen).
    // Sonst (PC, iPhone, Display): Auswahl OpenStreetMap / Google Maps mit Hinweis, dass der Dienst die Position sieht.
    // art: 'ziel' (hinnavigieren) | 'zeigen' (Ort anzeigen). Links mit class="pn-navi-link" data-lat data-lng [data-art].
    function nlT(k, f, v) {
        var s = dstT(k, f);
        if (v) Object.keys(v).forEach(function (n) { s = s.split('{' + n + '}').join(String(v[n])); });
        return s;
    }
    function nlUrls(lat, lng, art) {
        var p = lat + ',' + lng;
        return {
            osm: art === 'ziel'
                ? 'https://www.openstreetmap.org/directions?route=%3B' + encodeURIComponent(p)
                : 'https://www.openstreetmap.org/?mlat=' + lat + '&mlon=' + lng + '#map=17/' + lat + '/' + lng,
            google: art === 'ziel'
                ? 'https://www.google.com/maps/dir/?api=1&destination=' + p + '&travelmode=driving'
                : 'https://www.google.com/maps/search/?api=1&query=' + p
        };
    }
    function nlOeffnen(lat, lng, art) {
        lat = Number(lat); lng = Number(lng);
        if (!isFinite(lat) || !isFinite(lng)) return;
        lat = Math.round(lat * 1e6) / 1e6; lng = Math.round(lng * 1e6) / 1e6;
        var ua = navigator.userAgent || '';
        if (/Android/i.test(ua) && !dstDisplay()) {
            window.location.href = 'geo:' + lat + ',' + lng + '?q=' + lat + ',' + lng;
            return;
        }
        var urls = nlUrls(lat, lng, art);
        var alt = document.getElementById('pnNaviWahl');
        if (alt) alt.parentNode.removeChild(alt);
        var hg = document.createElement('div');
        hg.id = 'pnNaviWahl';
        hg.setAttribute('role', 'dialog');
        hg.style.cssText = 'position:fixed;top:0;right:0;bottom:0;left:0;z-index:3000;display:flex;background:rgba(0,0,0,.45)';
        var box = document.createElement('div');
        box.style.cssText = 'margin:auto;max-width:420px;width:calc(100% - 32px);padding:18px;border-radius:16px;' +
            'background:var(--bg-surface,#0e2a3c);color:var(--on-surface,#e6f1f4);box-shadow:0 12px 32px rgba(0,0,0,.4);line-height:1.45';
        var h = document.createElement('div');
        h.style.cssText = 'font-weight:700;font-size:16px;margin-bottom:10px';
        h.textContent = art === 'ziel' ? nlT('navilink.titel_ziel', 'Hinnavigieren mit …') : nlT('navilink.titel_zeigen', 'Ort öffnen mit …');
        box.appendChild(h);
        [['osm', 'OpenStreetMap'], ['google', 'Google Maps']].forEach(function (o) {
            var b = document.createElement('button');
            b.type = 'button';
            b.setAttribute('data-dienst', o[0]);
            b.style.cssText = 'display:block;width:100%;text-align:left;min-height:48px;margin:0 0 8px;padding:10px 14px;border-radius:12px;' +
                'border:1px solid var(--outline,#2a6474);background:transparent;color:inherit;cursor:pointer';
            var n = document.createElement('b');
            n.style.cssText = 'display:block;font-size:15px';
            n.textContent = o[1];
            var s = document.createElement('span');
            s.style.cssText = 'display:block;font-size:14px;opacity:.8';
            s.textContent = nlT('navilink.hinweis', 'Öffnet {dienst}. Der Dienst sieht die Position.', { dienst: o[1] });
            b.appendChild(n); b.appendChild(s);
            b.onclick = function () { zu(); window.open(urls[o[0]], '_blank', 'noopener'); };
            box.appendChild(b);
        });
        var ab = document.createElement('button');
        ab.type = 'button';
        ab.textContent = nlT('navilink.abbrechen', 'Abbrechen');
        ab.style.cssText = 'min-height:48px;padding:0 18px;border-radius:12px;border:0;background:transparent;color:inherit;cursor:pointer';
        ab.onclick = zu;
        box.appendChild(ab);
        hg.appendChild(box);
        hg.addEventListener('click', function (e) { if (e.target === hg) zu(); });
        function zu() { if (hg.parentNode) hg.parentNode.removeChild(hg); }
        document.body.appendChild(hg);
    }
    window.PanoptesNaviLink = { oeffnen: nlOeffnen };

    // Knöpfe mit data-nur-display (z. B. Aufsperren) wirken nur am Bildschirm im Auto; der Kern sperrt sie
    // außerhalb ohnehin. Klick abfangen (vor den Seiten-Handlern) und sichtbar kennzeichnen.
    function nurDisplayMarkieren() {
        if (dstDisplay()) return;
        Array.prototype.forEach.call(document.querySelectorAll('[data-nur-display]'), function (el) {
            if (el.getAttribute('data-nur-display-markiert')) return;
            el.setAttribute('data-nur-display-markiert', '1');
            el.style.opacity = '.45';
            el.setAttribute('aria-disabled', 'true');
            el.title = dstT('nurdisplay.titel', 'Geht nur am Bildschirm im Auto');
        });
    }
    document.addEventListener('click', function (e) {
        var el = e.target && e.target.closest ? e.target.closest('[data-nur-display]') : null;
        if (el && !dstDisplay()) {
            e.preventDefault(); e.stopPropagation();
            if (e.stopImmediatePropagation) e.stopImmediatePropagation();
            var m = dstT('nurdisplay.hinweis', 'Das geht nur am Bildschirm im Auto.');
            if (window.BYD && BYD.utils && BYD.utils.toast) BYD.utils.toast(m, 'info'); else window.alert(m);
            return;
        }
        var nl = e.target && e.target.closest ? e.target.closest('a.pn-navi-link') : null;
        if (nl) {
            e.preventDefault();
            nlOeffnen(nl.getAttribute('data-lat'), nl.getAttribute('data-lng'), nl.getAttribute('data-art') || 'zeigen');
        }
    }, true);
    if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', nurDisplayMarkieren);
    else nurDisplayMarkieren();
    if (window.MutationObserver && !dstDisplay()) {
        new MutationObserver(function () { nurDisplayMarkieren(); })
            .observe(document.documentElement, { childList: true, subtree: true });
    }

    /*
     * Panoptes-Shell, Aufbau 0.1.37 (UI_AUFBAU_VORSCHLAG): sieben Hauptbereiche in einfacher Sprache.
     * DIE EINE SEITENLISTE: Leiste, Reiter, Seitentitel und Einstellungs-Suche lesen nur SECTIONS (MenueEineQuelleTest).
     * Jede Seite unter web/local/ steht genau einmal hier oder in VERSTECKT. Dateinamen bleiben, nur die Ordnung ändert sich.
     * teil: Seiten mit gleichem Teil teilen sich einen Reiter (TEILE) und bekommen oben einen Umschalter.
     * kurz: Wort für die schmale Leiste unten am Handy.
     * stufe (E4, 0.1.44): 'a' = braucht jeder (im Modus „Einfach“ sichtbar), 'b' = braucht mancher, 'c' = nur Experten.
     *   „Einfach“ zeigt nur Seiten mit stufe 'a' (und immer die gerade offene). Suche und Direktlinks finden alle Seiten.
     */
    var SECTIONS = [
        { id: 'start', label: 'Start', i18n: 'shell.sec_start', kurz: 'shell.kurz_start', icon: 'home', pages: [
            { href: 'index.html',           label: 'Übersicht',          i18n: 'shell.page_overview', stufe: 'a' },
            { href: 'assistant.html',       label: 'Assistent',          i18n: 'shell.page_ask', stufe: 'b' }
        ] },
        { id: 'drive', label: 'Navi & Fahrten', i18n: 'shell.sec_fahrten', kurz: 'shell.kurz_fahrten', icon: 'route', pages: [
            // 0.1.38.10: Navigation zuerst – ein Tipp auf den Bereich öffnet sie (Wunsch Alfred am Auto-Display, 04.11.)
            { href: 'navi.html',            label: 'Navigation',         i18n: 'shell.page_navi', stufe: 'a' },
            { href: 'trips.html',           label: 'Fahrten',            i18n: 'nav.trips', stufe: 'b' },
            { href: 'charging.html',        label: 'Unterwegs',          i18n: 'shell.page_laden_unterwegs', teil: 'laden', stufe: 'a' },
            { href: 'ladeplan.html',        label: 'Zu Hause laden',     i18n: 'shell.page_ladeplan', teil: 'laden', stufe: 'b' },
            { href: 'wallbox.html',         label: 'Wallbox einrichten', i18n: 'shell.page_wallbox', teil: 'laden', stufe: 'b' },
            { href: 'bericht.html',         label: 'Monatsbericht',      i18n: 'shell.page_report', stufe: 'b' },
            { href: 'road-sense.html',      label: 'Straßenzustand',     i18n: 'shell.page_road', stufe: 'b' }
        ] },
        { id: 'car', label: 'Steuerung', i18n: 'shell.sec_steuerung', kurz: 'shell.kurz_steuerung', icon: 'car', pages: [
            { href: 'vehicle-control.html', label: 'Steuerung',          i18n: 'shell.page_befehle', stufe: 'a' },
            { href: 'seat-positions.html',  label: 'Sitze',              i18n: 'shell.page_seats', stufe: 'b' },
            { href: 'key-mapping.html',     label: 'Tasten',             i18n: 'shell.page_keys', stufe: 'b' },
            { href: 'camping.html',         label: 'Camping',            i18n: 'shell.page_camping', stufe: 'b' },
            { href: 'tiermodus.html',       label: 'Tiermodus',          i18n: 'shell.page_tiermodus', stufe: 'b' }
        ] },
        { id: 'guard', label: 'Kameras & Wächter', i18n: 'shell.sec_kameras', kurz: 'shell.kurz_kameras', icon: 'eye', pages: [
            // 0.1.26.1: Live zuerst – ein Tipp auf den Bereich öffnet das Live-Bild (Wunsch Alfred)
            { href: 'live-view.html',       label: 'Kameras live',               i18n: 'shell.page_live', stufe: 'a' },
            { href: 'events.html',          label: 'Aufnahmen',          i18n: 'nav.recordings', stufe: 'a' },
            // Eine Wächter-Seite wie bei der Vorlage: Übersicht, dahinter Einstellungen und Aufnahmequalität
            { href: 'waechter.html',        label: 'Wächter',          i18n: 'shell.page_guard_home', teil: 'waechter', stufe: 'a' },
            { href: 'surveillance.html',    label: 'Wächter-Einstellungen', i18n: 'shell.page_guard_settings', teil: 'waechter', stufe: 'b' },
            { href: 'recording.html',       label: 'Aufnahmequalität',   i18n: 'shell.page_recording_quality', teil: 'waechter', stufe: 'b' },
            { href: 'parking.html',         label: 'Parken',             i18n: 'nav.parking', stufe: 'b' },
            { href: 'communicate.html',     label: 'Durchsage',          i18n: 'shell.page_durchsage', stufe: 'b' }
        ] },
        { id: 'auto', label: 'Regeln', i18n: 'shell.sec_automationen', kurz: 'shell.kurz_automationen', icon: 'bolt', pages: [
            { href: 'automations.html',     label: 'Wenn-dann-Regeln',   i18n: 'shell.page_wenn_dann', stufe: 'b' },
            { href: 'orte.html',            label: 'Orte',               i18n: 'shell.page_orte', stufe: 'b' },
            // 0.1.28: alle Benachrichtigungen auf einer Seite (Handy + Telegram je Thema), Verlauf und Telegram dahinter
            { href: 'meldungen.html',       label: 'Was gemeldet wird',          i18n: 'shell.page_meldungen_start', teil: 'meldungen', stufe: 'b' },
            { href: 'notifications.html',   label: 'Verlauf',            i18n: 'shell.page_meldungen_verlauf', teil: 'meldungen', stufe: 'b' },
            { href: 'telegram.html',        label: 'Telegram',           i18n: 'nav.telegram', teil: 'meldungen', stufe: 'b' }
        ] },
        { id: 'apps', label: 'Apps & Display', i18n: 'shell.sec_apps', kurz: 'shell.kurz_apps', icon: 'grid', pages: [
            { href: 'apps.html',            label: 'Apps nebeneinander', i18n: 'shell.page_apps', stufe: 'b' },
            { href: 'dateien.html',         label: 'Dateien',            i18n: 'shell.page_dateien', stufe: 'b' },
            // 0.1.43 (S3): die Seite zeigt den Panoptes-Bildschirm im Auto auf Handy/PC (nicht das Handy im Auto); am
            // Display selbst ohne Sinn (man sieht ihn ja schon) – fern: nur in der Fernbedienung als Reiter
            { href: 'remote-dev-view.html', label: 'Nur Panoptes ansehen', i18n: 'shell.page_bildschirm', fern: true, stufe: 'c' },
            // Fernansicht ganzes Display (05.12.): vom Handy/PC jede App sehen und im Stand bedienen; am Display zeigt
            // dieselbe Seite, ob jemand zusieht, mit „Beenden“ und der Dauer-Erlaubnis (ab Werk aus)
            { href: 'fernansicht.html',     label: 'Auto-Bildschirm am Handy', i18n: 'shell.page_fernansicht', stufe: 'b' },
            // 0.1.38: alles fürs Display im Auto auf einer Seite (Tacho, Hintergrund, Display-Sperre, Launcher)
            { href: 'display.html',         label: 'Display',            i18n: 'shell.page_display', stufe: 'a' },   // Hell/Dunkel nur hier
            // 0.1.38: Startbildschirm-App (Panoptes Launcher) einrichten, Recht „launcher“
            { href: 'launcher.html',        label: 'Launcher einrichten', i18n: 'shell.page_launcher', stufe: 'a' }
        ] },
        { id: 'system', label: 'Einstellungen', i18n: 'shell.sec_einstellungen', kurz: 'shell.kurz_einstellungen', icon: 'gear', pages: [
            { href: 'system.html',          label: 'Alle Einstellungen', i18n: 'shell.page_einstellungen_alle', stufe: 'a' },
            { href: 'network.html',         label: 'Hotspot & WLAN',     i18n: 'shell.page_hotspot', teil: 'verbindungen', stufe: 'b' },
            { href: 'byd-cloud.html',       label: 'BYD-Konto',          i18n: 'shell.page_byd_konto', teil: 'verbindungen', stufe: 'b' },
            { href: 'abrp.html',            label: 'Routenplaner (fremd)', i18n: 'shell.page_routenplaner_fremd', teil: 'verbindungen', stufe: 'c' },
            { href: 'mqtt.html',            label: 'Smart Home',         i18n: 'shell.page_smarthome', teil: 'verbindungen', stufe: 'c' },
            { href: 'wireguard.html',       label: 'Heimnetz',           i18n: 'shell.page_heimnetz', teil: 'verbindungen', hidden: true, stufe: 'c' },
            // 0.1.31 „Fehler melden“: zuerst unter „Hilfe & Info“, damit ihn jeder findet (REGEL DAU)
            { href: 'fehler-melden.html',   label: 'Problem oder Wunsch melden', i18n: 'shell.page_fehler', teil: 'hilfe', stufe: 'a' },
            { href: 'support-paket.html',   label: 'Support-Paket',      i18n: 'shell.page_support', teil: 'hilfe', stufe: 'b' },
            // 0.1.38.10 Modellabdeckung: was bei welchem Modell und welcher Firmware geht (Hilfe, nur Anzeige)
            { href: 'auto-funktionen.html', label: 'Was geht bei meinem Auto', i18n: 'shell.page_auto_funktionen', teil: 'hilfe', stufe: 'b' },
            { href: 'performance.html',     label: 'Gerätezustand',      i18n: 'shell.page_geraet', teil: 'hilfe', stufe: 'c' },
            { href: 'about.html',           label: 'Über',               i18n: 'shell.page_about', teil: 'hilfe', stufe: 'a' }
        ] }
    ];

    // Reiter, die mehrere Seiten zusammenfassen. Der Reiter öffnet die erste Seite des Teils.
    var TEILE = {
        waechter:     { label: 'Wächter',      i18n: 'shell.tab_waechter' },
        laden:        { label: 'Laden',        i18n: 'shell.page_charging' },
        meldungen:    { label: 'Meldungen',    i18n: 'shell.tab_meldungen' },
        verbindungen: { label: 'Verbindungen', i18n: 'shell.tab_verbindungen' },
        hilfe:        { label: 'Hilfe & Info', i18n: 'shell.tab_hilfe' }
    };

    // Seiten ohne Menüeintrag: Login kommt vor der Anmeldung, die Testseite ist absichtlich verborgen,
    // launcher-fahrzeug, launcher-fahrt und tacho-ansicht zeigen nur die nativen Ansichten (Launcher, Tacho-Activity).
    var VERSTECKT = ['login.html', 'testfunktionen.html', 'launcher-fahrzeug.html', 'launcher-fahrt.html', 'tacho-ansicht.html'];

    var ICONS = {
        hilfe: '<circle cx="12" cy="12" r="9"/><path d="M9.5 9.5a2.5 2.5 0 1 1 3.7 2.2c-.8.5-1.2 1-1.2 1.8"/><path d="M12 17h.01" stroke-linecap="round"/>',
        home:  '<path d="M3 11.5 12 4l9 7.5V20a1 1 0 0 1-1 1h-5v-6H9v6H4a1 1 0 0 1-1-1z" stroke-linejoin="round"/>',
        route: '<circle cx="6" cy="18" r="2.5"/><circle cx="18" cy="6" r="2.5"/><path d="M8.5 18H15a3.5 3.5 0 0 0 0-7H9a3.5 3.5 0 0 1 0-7h6.5" stroke-linecap="round"/>',
        eye:   '<path d="M2 12s3.5-7 10-7 10 7 10 7-3.5 7-10 7S2 12 2 12z"/><circle cx="12" cy="12" r="3"/>',
        car:   '<path d="M4 16v-3l2-5a2 2 0 0 1 1.9-1.4h8.2A2 2 0 0 1 18 8l2 5v3M3 16h18v3h-3v-1.5H6V19H3z" stroke-linejoin="round"/><circle cx="7.5" cy="13.5" r="1" fill="currentColor"/><circle cx="16.5" cy="13.5" r="1" fill="currentColor"/>',
        // 0.1.37: Automationen (Blitz) und Apps & Display (Raster), gleiche Strichstärke wie die übrigen
        bolt:  '<path d="M13 2.5 4.5 13.5H11l-1 8 8.5-11H12z" stroke-linejoin="round"/>',
        grid:  '<rect x="3.5" y="3.5" width="7" height="7" rx="1.6"/><rect x="13.5" y="3.5" width="7" height="7" rx="1.6"/><rect x="3.5" y="13.5" width="7" height="7" rx="1.6"/><rect x="13.5" y="13.5" width="7" height="7" rx="1.6"/>',
        // E4: „Alle Funktionen“ (Plus im Raster)
        mehr:  '<rect x="3.5" y="3.5" width="7" height="7" rx="1.6"/><rect x="13.5" y="3.5" width="7" height="7" rx="1.6"/><rect x="3.5" y="13.5" width="7" height="7" rx="1.6"/><path d="M17 13.5v7M13.5 17h7" stroke-linecap="round"/>',
        gear:  '<circle cx="12" cy="12" r="3.2"/><path d="M12 2.8v2.4M12 18.8v2.4M21.2 12h-2.4M5.2 12H2.8M18.5 5.5l-1.7 1.7M7.2 16.8l-1.7 1.7M18.5 18.5l-1.7-1.7M7.2 7.2 5.5 5.5" stroke-linecap="round"/>'
    };

    // Seiten ohne Kopfzeile (Vollbild-Video bzw. Fernansicht brauchen die Höhe).
    var NO_TOPBAR = { 'live-view.html': 1, 'remote-dev-view.html': 1 };

    // Anzeigenamen je vehicle.modelId (nur für die Kopfzeile, wenn kein eigener Name gesetzt ist).
    // 0.1.21: eine Quelle – das Modell-Manifest (nameEu vor name), keine eigene Liste mehr.
    var MODEL_NAMES = {};
    function ladeModellNamen() {
        fetch('../shared/models/manifest.json').then(function (r) { return r.json(); }).then(function (m) {
            var arr = (m && m.models) || [];
            for (var i = 0; i < arr.length; i++) {
                if (arr[i] && arr[i].id) MODEL_NAMES[arr[i].id] = arr[i].nameEu || arr[i].name || '';
            }
            renderProfile();
        }).catch(function () {});
    }

    function tr(key, fallback, vars) {
        try {
            if (window.BYD && BYD.i18n && BYD.i18n.t) {
                var v = BYD.i18n.t(key, vars);
                if (v && v !== key) return v;
            }
        } catch (e) {}
        if (vars) {
            for (var k in vars) fallback = fallback.split('{' + k + '}').join(vars[k]);
        }
        return fallback;
    }

    function esc(s) {
        return String(s == null ? '' : s).replace(/[&<>"]/g, function (c) {
            return c === '&' ? '&amp;' : c === '<' ? '&lt;' : c === '>' ? '&gt;' : '&quot;';
        });
    }

    function activeBasename() {
        var path = window.location.pathname || '';
        var idx = path.lastIndexOf('/');
        var base = idx >= 0 ? path.substring(idx + 1) : path;
        if (!base) base = 'index.html';
        return base;
    }

    function findSection(base) {
        for (var i = 0; i < SECTIONS.length; i++) {
            for (var j = 0; j < SECTIONS[i].pages.length; j++) {
                if (SECTIONS[i].pages[j].href === base) return { section: SECTIONS[i], page: SECTIONS[i].pages[j] };
            }
        }
        return { section: null, page: null };
    }

    // ---------------------------------------------------------------- E4: Modus „Einfach / Alle Funktionen“
    // Quelle ist die Kern-Einstellung anzeige.umfang (über /api/system/profile), localStorage nur Spiegel für den
    // ersten Aufbau. Ohne Wert gilt „alle“ – nie verschwindet still etwas.
    var UMFANG_KEY = 'pn.umfang';
    var umfang = (function () {
        try { return localStorage.getItem(UMFANG_KEY) === 'einfach' ? 'einfach' : 'alle'; } catch (e) { return 'alle'; }
    })();
    function istEinfach() { return umfang === 'einfach'; }
    function merkeUmfang(w) {
        umfang = w === 'einfach' ? 'einfach' : 'alle';
        try { localStorage.setItem(UMFANG_KEY, umfang); } catch (e) {}
    }
    // Sichtbar im Menü: im Modus „Alle“ jede Seite, im Modus „Einfach“ nur stufe 'a' – die offene Seite immer.
    function zeigeSeite(p, base) {
        return p.href === base || !istEinfach() || p.stufe === 'a';
    }
    function ersteSichtbare(s, base) {
        for (var i = 0; i < s.pages.length; i++) {
            var p = s.pages[i];
            if ((!seiteAus(p) || p.href === base) && zeigeSeite(p, base)) return p;
        }
        return null;
    }
    // Umschalten schreibt die Kern-Einstellung (Login/Recht wie jede Einstellung) und lädt die Seite neu.
    function setzeUmfang(w) {
        var wert = w === 'einfach' ? 'einfach' : 'alle';
        return fetch('/api/einstellungen', {
            method: 'PUT', headers: { 'Content-Type': 'application/json' },
            body: JSON.stringify({ werte: { 'anzeige.umfang': wert } })
        }).then(function (r) {
            return r.json().then(function (d) {
                if (!r.ok || !d || d.ok !== true) throw new Error('umfang');
                merkeUmfang(wert);
                try { window.location.reload(); } catch (e) {}
                return true;
            });
        });
    }
    function umfangKnopfGeklickt(a) {
        var lab = a.querySelector('.pn-lang');
        setzeUmfang(a.getAttribute('data-umfang')).then(null, function () {
            if (lab) lab.textContent = tr('shell.umfang_fehler', 'Ging nicht – bitte nochmal');
        });
    }

    function svgIcon(name) {
        return '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" aria-hidden="true">'
            + (ICONS[name] || '') + '</svg>';
    }

    function buildRail(active, base) {
        return '<a href="index.html" class="pn-brand" aria-label="Start">'
            + '<img src="../shared/app-icon-glyph-dark.webp" alt=""></a>'
            + '<nav class="pn-rail-nav" aria-label="Hauptbereiche">' + buildRailNav(active, base) + '</nav>'
            + buildLegacyStatus();
    }

    // E4: im Modus „Einfach“ nur Bereiche mit einer sichtbaren Seite (der offene Bereich immer) und am Ende gut
    // sichtbar „Alle Funktionen“. Im Modus „Alle“ wie bisher: jeder Bereich führt zu seiner ersten Seite.
    function buildRailNav(active, base) {
        var html = '';
        for (var i = 0; i < SECTIONS.length; i++) {
            var s = SECTIONS[i];
            var on = active && active.id === s.id;
            var ziel = ersteSichtbare(s, base);
            if (!ziel && !on) continue;
            if (s.id === 'system') html += '<div class="pn-rail-spacer"></div>';
            // im Modus „Alle“ ist ziel die erste Seite des Abschnitts
            var href = ziel ? ziel.href : s.pages[0].href;
            html += '<a href="' + href + '" class="pn-rail-link' + (on ? ' on' : '') + '"'
                + (on ? ' aria-current="page"' : '') + ' data-section="' + s.id + '">'
                + svgIcon(s.icon)
                + '<span class="pn-lang" data-i18n="' + s.i18n + '">' + esc(s.label) + '</span>'
                + '<span class="pn-kurz" data-i18n="' + s.kurz + '">' + esc(s.label) + '</span></a>';
        }
        if (istEinfach()) {
            html += '<a href="system.html#umfang" class="pn-rail-link pn-umfang" data-umfang="alle">'
                + svgIcon('mehr')
                + '<span class="pn-lang" data-i18n="shell.alle_funktionen">' + esc(tr('shell.alle_funktionen', 'Alle Funktionen')) + '</span>'
                + '<span class="pn-kurz" data-i18n="shell.kurz_alle">' + esc(tr('shell.kurz_alle', 'Alle')) + '</span></a>';
        }
        return html;
    }

    // Unsichtbare Status-Felder: core.js schreibt seit jeher in diese IDs. Die
    // Kopfzeilen-Pillen lesen sie mit, so braucht es keine zweite Abfrage.
    function buildLegacyStatus() {
        return '<div class="pn-legacy" hidden aria-hidden="true">'
            + '<span id="connDot"></span><span id="deviceId"></span><span id="appVersion"></span>'
            + '<span id="accValue"></span><span id="batteryValue"></span>'
            + '<span id="survStatus" class="status-value off"></span>'
            + '<span id="networkIcon"></span><span id="networkValue"></span>'
            + '<div id="evCard"><span id="evPercentValue"></span><span id="evRange"></span><span id="evPower"></span>'
            // evSohValue gehört nur der Kachel auf „Leistung“ (performance.html); doppelt traf getElementById das versteckte Feld
            + '<span id="evSohRow"></span><span id="evPersonalizedRow"></span>'
            + '<span id="evPersonalizedRange"></span><span id="evBatteryBar"></span><span id="evBatteryFill"></span></div>'
            + '<div id="fuelCard"><span id="fuelPercentValue"></span><span id="fuelBarFill"></span></div>'
            + '</div>';
    }

    function greeting() {
        var h = new Date().getHours();
        if (h < 5) return tr('shell.greet_night', 'Gute Nacht');
        if (h < 11) return tr('shell.greet_morning', 'Guten Morgen');
        if (h < 18) return tr('shell.greet_day', 'Guten Tag');
        return tr('shell.greet_evening', 'Guten Abend');
    }

    function buildTopbar(found, base) {
        var isHome = base === 'index.html';
        var title = isHome
            ? '<span id="pnGreet">' + esc(greeting()) + '</span><span id="pnName"></span>'
            : '<span' + (found.page ? ' data-i18n="' + found.page.i18n + '"' : '') + '>'
                + esc(found.page ? found.page.label : (document.title || '').split(' - ')[0]) + '</span>';
        // Seite eines Teils: der Teil steht vorn („Laden · Wallbox“). Rundgang U-13 (08.12.2026): auch die erste Seite
        // nennt ihren Menünamen („Laden · Unterwegs“), sonst heißt der Menüeintrag anders als die Seite.
        if (!isHome && found.page && found.page.teil) {
            var t = TEILE[found.page.teil];
            var gleich = found.page.label === t.label;
            title = '<span data-i18n="' + t.i18n + '">' + esc(t.label) + '</span>'
                + (gleich ? '' : '<span class="pn-top-teil"> · </span>' + title);
        }
        return '<header class="pn-top">'
            + '<div class="pn-top-text"><h1>' + title + '</h1>'
            + '<div class="pn-top-sub"><span id="pnVehicle">&nbsp;</span><span id="pnState"></span></div></div>'
            + '<div class="pn-top-grow"></div>'
            + '<div class="pn-pills">'
            // 0.1.43.63 (28.12.: „ich kann nicht mehr auf dunkel umschalten“): fester Knopf statt des schwebenden
            +   '<button type="button" class="pn-pill pn-thema" id="pnThema"></button>'
            +   '<a class="pn-pill" id="pnPillGuard" href="surveillance.html"><i class="pn-dot"></i><span>' + esc(tr('shell.pill_guard', 'Wächter')) + '</span></a>'
            +   '<a class="pn-pill" id="pnPillTail" href="system.html#tailscaleKarte"><i class="pn-dot"></i><span>' + esc(tr('shell.pill_fern', 'Fernzugang')) + '</span></a>'
            +   '<a class="pn-pill" id="pnPillNet" href="network.html" title="Netz"><span>' + esc(tr('shell.pill_net', 'Netz')) + '</span></a>'
            +   '<a class="pn-pill" id="pnPillReq" href="system.html#kopplung" hidden><i class="pn-dot warn"></i><span>' + esc(tr('system.req_pill', 'Gerät will sich verbinden')) + '</span></a>'
            + '</div></header>';
    }

    // Hell/Dunkel-Knopf der Kopfzeile: zeigt, wohin ein Tipp führt. Am Auto-Display gilt der Kern-Wert (anzeige.thema), an
    // Handy und PC nur dieses Gerät (BYD.theme.set merkt die eigene Wahl).
    var THEMA_BILD = {
        light: '<circle cx="12" cy="12" r="4.2"/><path d="M12 2.8v2.4M12 18.8v2.4M21.2 12h-2.4M5.2 12H2.8M18.5 5.5l-1.7 1.7M7.2 16.8l-1.7 1.7M18.5 18.5l-1.7-1.7M7.2 7.2 5.5 5.5" stroke-linecap="round"/>',
        dark: '<path d="M20 14.5A8.5 8.5 0 0 1 9.5 4a8.5 8.5 0 1 0 10.5 10.5z" stroke-linejoin="round"/>'
    };
    function themaZiel() { return document.documentElement.getAttribute('data-theme') === 'light' ? 'dark' : 'light'; }
    function themaKnopfZeigen() {
        var k = document.getElementById('pnThema');
        if (!k) return;
        var z = themaZiel(), hell = z === 'light';
        k.innerHTML = '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.9" aria-hidden="true">' + THEMA_BILD[z] + '</svg><span>'
            + esc(hell ? tr('display.thema_hell', 'Hell') : tr('display.thema_dunkel', 'Dunkel')) + '</span>';
        var name = hell ? tr('shell.thema_zu_hell', 'Auf hell umschalten') : tr('shell.thema_zu_dunkel', 'Auf dunkel umschalten');
        k.setAttribute('aria-label', name); k.title = name;
    }
    // Handy: die Reiter-Reihe scrollt, der offene Reiter muss zu sehen sein (nochmals, sobald Übersetzung und Schrift da sind)
    function reiterInSicht() {
        var reihe = document.querySelector('.pn-head .pn-subnav'), offen = reihe && reihe.querySelector('.pn-tab.on');
        if (!offen || reihe.scrollWidth <= reihe.clientWidth) return;
        reihe.scrollLeft += offen.getBoundingClientRect().left - reihe.getBoundingClientRect().left - (reihe.clientWidth - offen.offsetWidth) / 2;
    }
    function themaKnopfStarten() {
        var k = document.getElementById('pnThema');
        if (!k || !window.BYD || !BYD.theme) { if (k) k.hidden = true; return; }
        k.onclick = function () {
            var z = themaZiel();
            if (!dstDisplay()) { BYD.theme.set(z); return; }
            k.disabled = true;
            BYD.theme.kernSetzen(z).then(function (ok) {
                k.disabled = false;
                if (ok) { BYD.theme.kernAnwenden(z); return; }
                var t = tr('display.thema_fehler', 'Speichern hat nicht geklappt. Hell oder dunkel im Auto ist unverändert.');
                if (BYD.utils && BYD.utils.toast) BYD.utils.toast(t, 'error');
            });
        };
        themaKnopfZeigen();
        if (window.MutationObserver) new MutationObserver(themaKnopfZeigen)
            .observe(document.documentElement, { attributes: true, attributeFilter: ['data-theme'] });
    }

    // Ausgeblendet: versteckte Seiten, am Display auch die nur für die Fernbedienung (fern, 0.1.43 S3).
    function seiteAus(p) {
        return !!(p.hidden || (p.fern && dstDisplay()));
    }

    // Seiten eines Teils (sichtbar oder gerade offen), in Menü-Reihenfolge.
    function teilSeiten(section, teil, base) {
        var r = [];
        for (var i = 0; i < section.pages.length; i++) {
            var p = section.pages[i];
            if (p.teil === teil && (!seiteAus(p) || p.href === base) && zeigeSeite(p, base)) r.push(p);
        }
        return r;
    }

    function buildSubnav(found, base) {
        if (!found.section) return '';
        var pages = found.section.pages, html = '', n = 0, gesehen = {};
        for (var i = 0; i < pages.length; i++) {
            var p = pages[i];
            if (seiteAus(p) && p.href !== base) continue;
            if (!zeigeSeite(p, base)) continue;   // E4: Modus „Einfach“
            var label = p.label, key = p.i18n, on = p.href === base;
            // Web-Feinschliff 07.12.2026 (Befund C, höchstens 2 Ebenen): die Seiten eines Teils stehen direkt in dieser Reihe.
            // 0.1.43.63 (UI-Rundgang): bei JEDEM Teil, nicht nur beim offenen – sonst verschieben sich die Reiter beim Öffnen.
            if (p.teil) {
                var seiten = teilSeiten(found.section, p.teil, base);
                if (seiten.length > 1) {
                    if (gesehen[p.teil]) continue;
                    gesehen[p.teil] = 1;
                    for (var j = 0; j < seiten.length; j++) {
                        var q = seiten[j], qOn = q.href === base;
                        n++;
                        html += '<a href="' + q.href + '" class="pn-tab pn-tab-teil' + (qOn ? ' on' : '') + (j === 0 ? ' pn-tab-teil-erst' : '') + '"'
                            + (qOn ? ' aria-current="page"' : '') + '>'
                            + (j === 0 && TEILE[p.teil].label !== q.label ? '<span data-i18n="' + TEILE[p.teil].i18n + '">' + esc(TEILE[p.teil].label) + '</span><span> · </span>' : '')
                            + '<span data-i18n="' + q.i18n + '">' + esc(q.label) + '</span></a>';
                    }
                    continue;
                }
            }
            if (p.teil) {
                // Ein Reiter je Teil: führt zur ersten Seite, leuchtet auf jeder Seite des Teils
                if (gesehen[p.teil]) continue;
                gesehen[p.teil] = 1;
                var t = TEILE[p.teil];
                label = t.label; key = t.i18n;
                on = !!(found.page && found.page.teil === p.teil);
            }
            n++;
            html += '<a href="' + p.href + '" class="pn-tab' + (on ? ' on' : '') + '"'
                + (on ? ' aria-current="page"' : '') + ' data-i18n="' + key + '">' + esc(label) + '</a>';
        }
        return n > 1 ? '<nav class="pn-subnav" aria-label="' + esc(found.section.label) + '">' + html + '</nav>' : '';
    }

    function findMount() {
        var explicit = document.getElementById('app-shell-mount');
        if (explicit) return explicit;
        var layout = document.querySelector('.app-layout');
        if (!layout) return null;
        var holder = document.createElement('div');
        holder.id = 'app-shell-mount';
        layout.insertBefore(holder, layout.firstChild);
        return holder;
    }

    // Seiten rufen noch toggleSidebar() aus ihren alten Kopfzeilen auf. Die neue
    // Leiste ist immer sichtbar, deshalb reicht ein harmloser Platzhalter.
    function ensureToggleStub() {
        if (typeof window.toggleSidebar !== 'function') window.toggleSidebar = function () {};
    }

    // ---------------------------------------------------------------- Kopfzeile

    var profileState = { displayName: '', vehicleName: '', modelId: '', color: '' };

    function readCachedProfile() {
        try {
            var raw = sessionStorage.getItem('pn-profile');
            if (raw) profileState = JSON.parse(raw) || profileState;
        } catch (e) {}
    }

    function renderProfile() {
        var nameEl = document.getElementById('pnName');
        if (nameEl) nameEl.textContent = profileState.displayName ? ', ' + profileState.displayName : '';
        var vehEl = document.getElementById('pnVehicle');
        if (vehEl) {
            var model = MODEL_NAMES[profileState.modelId] || '';
            var parts = [];
            if (profileState.vehicleName) parts.push(profileState.vehicleName);
            if (model && model !== profileState.vehicleName) parts.push(model);
            // 0.1.21: ohne gewähltes Modell kein geratenes Modell, sondern ein Hinweis
            if (profileState.modellGewaehlt === false) {
                if (!parts.length) parts.push(tr('shell.my_car', 'Mein Auto'));
                parts.push(tr('shell.no_model', 'Kein Modell gewählt'));
            }
            vehEl.textContent = parts.length ? parts.join(' · ') : tr('shell.my_car', 'Mein Auto');
        }
    }

    function loadProfile() {
        readCachedProfile();
        renderProfile();
        ladeModellNamen();
        function store(p) {
            profileState = p;
            try { sessionStorage.setItem('pn-profile', JSON.stringify(p)); } catch (e) {}
            renderProfile();
            try {
                var ev = document.createEvent('Event');
                ev.initEvent('panoptes:profile', true, true);
                ev.profile = p;
                document.dispatchEvent(ev);
            } catch (e) {}
        }
        fetch('/api/system/profile', { cache: 'no-store' }).then(function (r) {
            if (!r.ok) throw new Error('HTTP ' + r.status);
            return r.json();
        }).then(function (p) {
            if (!p || p.success === false) throw new Error('profile');
            store({ displayName: p.displayName || '', vehicleName: p.vehicleName || '',
                    modelId: p.modelId || '', modellGewaehlt: p.modellGewaehlt, color: p.color || '',
                    batteryKwh: p.batteryKwh || 0 });
            umfangAbgleichen(p.umfang);
            // 0.1.43.6: Aussehen aus dem Kern (gilt für alle Geräte); fehlt der Wert (ältere App), bleibt alles, wie es ist
            if ((p.stil === 'panoptes' || p.stil === 'launcher') && window.BYD && BYD.stil) BYD.stil.anwenden(p.stil);
            // 0.1.43.7 (Paket E): Seite vom alten Kern? Dann einmal neu laden
            if (p.webStand) standPruefen(p.webStand);
        }).catch(function () {
            // Ältere App ohne Profil-Schnittstelle: wenigstens das Modell zeigen.
            fetch('/api/models/selected').then(function (r) { return r.json(); }).then(function (m) {
                var gew = !(m && m.modellGewaehlt === false);
                store({ displayName: '', vehicleName: '', modelId: gew ? ((m && m.modelId) || '') : '',
                        modellGewaehlt: m ? m.modellGewaehlt : undefined, color: (m && m.color) || '' });
            }).catch(function () {});
        });
    }
    window.PanoptesShell = {
        profile: function () { return profileState; },
        sections: SECTIONS,
        // 0.1.38.10: dieselbe Display-Erkennung für alle Seiten (navi.html: „Im Navi starten“ statt „Ziel ins Auto“)
        istDisplay: dstDisplay,
        // 0.1.43 (S3): ob eine Menüseite hier ausgeblendet ist (versteckt, oder „fern“ am Display)
        seiteAus: seiteAus,
        teile: TEILE,
        versteckt: VERSTECKT,
        // E4 (0.1.44): Modus „Einfach / Alle Funktionen“
        umfang: function () { return umfang; },
        setzeUmfang: setzeUmfang,
        modelName: function (id) { return MODEL_NAMES[id] || ''; },
        tr: tr
    };

    function setPill(id, text, dot) {
        var el = document.getElementById(id);
        if (!el) return;
        var span = el.querySelector('span');
        if (span && span.textContent !== text) span.textContent = text;
        var d = el.querySelector('.pn-dot');
        if (d) d.className = 'pn-dot' + (dot ? ' ' + dot : '');
    }

    // Der echte Wächter-Zustand kommt aus /api/surveillance/status. Das alte Feld
    // gpuSurveillance in /status meldet nach einem App-Neustart „aus“, obwohl der
    // Wächter läuft – es dient nur noch als Rückfall.
    var guardFromApi = false;
    function pollGuard() {
        function run() {
            if (document.hidden || window.pnPausiert) return;
            fetch('/api/surveillance/status', { cache: 'no-store' }).then(function (r) { return r.json(); })
                .then(function (d) {
                    var st = d && d.success && d.status;
                    if (!st) throw new Error('no status');
                    guardFromApi = true;
                    // Seit kern 71c1ca7: zustand = scharf|startet|unterdrueckt|aus, active = wirklich scharf.
                    if (st.safeZoneSuppressed || st.inSafeZone) setPill('pnPillGuard', tr('shell.pill_guard_safe', 'Wächter · Zuhause'), 'aq');
                    else if (st.zustand === 'startet') setPill('pnPillGuard', tr('shell.pill_guard_starting', 'Wächter startet'), 'warn');
                    else if (st.zustand === 'unterdrueckt') setPill('pnPillGuard', tr('shell.pill_guard_paused', 'Wächter pausiert'), 'aq');
                    else if (st.enabled && st.active) setPill('pnPillGuard', tr('shell.pill_guard_on', 'Wächter scharf'), 'ok');
                    // 0.1.43 (S2): „aus“ nur, wenn der Wächter in den Einstellungen aus ist (gewollt); bei Zündung an
                    // ist enabled immer false. Dieselbe Einstellung entscheidet, ob die Startkarte den Wächter führt.
                    else if (st.enabled || st.gewollt) setPill('pnPillGuard', tr('shell.pill_guard_ready', 'Wächter bereit'), 'aq');
                    else setPill('pnPillGuard', tr('shell.pill_guard_off', 'Wächter nicht scharf'), '');
                }).catch(function () {
                    // Gleich nach dem Laden (Anmeldung/Übersetzung noch unterwegs) kurz nachfassen.
                    if (!guardFromApi && retries++ < 3) setTimeout(run, 3000);
                });
        }
        var retries = 0;
        setTimeout(run, 800);
        setInterval(run, 30000);
    }

    function syncGuardPill() {
        if (guardFromApi) return;
        var s = document.getElementById('survStatus');
        if (!s) return;
        var cls = s.className || '';
        if (!s.textContent) return;
        if (cls.indexOf('safe') >= 0) setPill('pnPillGuard', tr('shell.pill_guard_safe', 'Wächter · Zuhause'), 'aq');
        else if (cls.indexOf(' on') >= 0) setPill('pnPillGuard', tr('shell.pill_guard_on', 'Wächter scharf'), 'ok');
        else setPill('pnPillGuard', tr('shell.pill_guard_off', 'Wächter nicht scharf'), '');
    }

    function syncNetPill() {
        var n = document.getElementById('networkValue');
        if (!n || !n.textContent || n.textContent === '--') return;
        // core.js schreibt „Name<span>IP</span>“ – in der Pille nur der Name.
        var ssid = n.querySelector('.net-ssid');
        var name = ssid ? ssid.textContent : n.textContent;
        // U-7: sichtbare Beschriftung + Titel + aria-label („WLAN: Name“), sonst nur „Netz: Name“
        var voll = ssid ? tr('shell.pill_net_wlan', 'WLAN: {name}', { name: name }) : tr('shell.pill_net_allg', 'Netz: {name}', { name: name });
        setPill('pnPillNet', voll, '');
        var pillNet = document.getElementById('pnPillNet');
        if (pillNet) { pillNet.setAttribute('title', voll); pillNet.setAttribute('aria-label', voll); }
    }

    function syncConnPill() {
        var dot = document.getElementById('connDot');
        var top = document.querySelector('.pn-top');
        if (!dot || !top) return;
        var ok = (dot.className || '').indexOf('connected') >= 0;
        if (ok) top.setAttribute('data-conn', 'ok');
        else if (top.getAttribute('data-conn') === 'ok') top.setAttribute('data-conn', 'lost');
    }

    function watchLegacy() {
        if (typeof MutationObserver === 'undefined') return;
        var map = { survStatus: syncGuardPill, networkValue: syncNetPill, connDot: syncConnPill };
        Object.keys(map).forEach(function (id) {
            var el = document.getElementById(id);
            if (!el) return;
            new MutationObserver(map[id]).observe(el, { childList: true, characterData: true, subtree: true, attributes: true });
        });
    }

    // Seiten ohne core.js-Abfrage (oder bevor sie startet): /status selbst lesen,
    // damit die Pillen nie leer bleiben.
    function fallbackStatusPoll() {
        function apply(st) {
            if (!st) return;
            var s = document.getElementById('survStatus');
            if (s) {
                var safe = st.safeZoneSuppressed || st.inSafeZone;
                s.className = 'status-value ' + (safe ? 'safe' : st.gpuSurveillance ? 'on' : 'off');
                s.textContent = safe ? 'safe' : st.gpuSurveillance ? 'on' : 'off';
            }
            var n = document.getElementById('networkValue');
            var net = st.network || {};
            if (n && (!n.textContent || n.textContent === '--')) {
                n.textContent = net.type === 'wifi' ? (net.ssid || 'WLAN')
                    : net.type === 'cellular' ? tr('shell.net_mobile', 'Mobilfunk')
                    : net.type === 'ethernet' ? 'Ethernet' : tr('shell.net_none', 'Kein Netz');
            }
            var c = document.getElementById('connDot');
            if (c && c.className.indexOf('connected') < 0) c.className = 'connected';
        }
        setTimeout(function tick() {
            var core = window.BYD && BYD.core;
            var coreRunning = core && (core.deviceId || core.tickInFlight || core.pollInterval);
            if (coreRunning) return;
            // 0.1.43.27 (Speicher): im Hintergrund nur weiterticken, nicht fragen
            if (document.hidden || window.pnPausiert) { setTimeout(tick, 30000); return; }
            fetch('/status', { cache: 'no-store' }).then(function (r) { return r.ok ? r.json() : null; })
                .then(apply).catch(function () {});
            setTimeout(tick, 30000);
        }, 3500);
    }

    // Offene Kopplungs-Anfrage (KOPPLUNG_ANFRAGE.md): Pille zum Erlauben auf allen Seiten.
    // Nur mit Login; 403/404 (Kopplungs-Zugang, älterer Daemon) beendet das Abfragen.
    function pollKopplung(seite) {
        if (seite === 'system.html') return;   // dort steht die Liste selbst
        var timer = null;
        function run() {
            if (document.hidden || window.pnPausiert) return;
            fetch('/api/kopplung/anfragen', { cache: 'no-store' }).then(function (r) {
                if (r.status === 403 || r.status === 404) { clearInterval(timer); return null; }
                return r.ok ? r.json() : null;
            }).then(function (d) {
                var el = document.getElementById('pnPillReq');
                if (el && d) el.hidden = !(d.anfragen && d.anfragen.length);
            }).catch(function () {});
        }
        run();
        timer = setInterval(run, 30000);   // 0.1.33: seltener, beim Zurückkommen sofort
        document.addEventListener('visibilitychange', run);
    }

    function pollTailnet() {
        function run() {
            if (document.hidden || window.pnPausiert) return;
            fetch('/api/system/tailscale', { cache: 'no-store' }).then(function (r) {
                // 0.1.43.28: 403 = diese Sitzung darf den Fernzugang nicht lesen (Web-Sitzung) – kein falsches „aus“
                return r.status === 403 ? { gesperrt: true } : r.json();
            })
                .then(function (t) {
                    // Web-Feinschliff 07.12.2026 (Befund B8): klar sagen, warum – und die Pille führt zur Anmeldung per Zugangscode
                    if (t && t.gesperrt) {
                        // 0.1.43.36: die Pille holt vollen Zugriff (fernvoll.js), sonst führt sie zur Anmeldung
                        setPill('pnPillTail', tr('shell.pill_tail_login', 'Fernzugang: nur mit vollem Zugriff'), '');
                        var pill = document.getElementById('pnPillTail');
                        if (pill && window.PanoptesGesperrt) {
                            pill.setAttribute('href', PanoptesGesperrt.loginUrl());
                            pill.setAttribute('title', tr('gesperrt.knopf', 'Vollzugriff holen'));
                            if (String(pill.className || '').indexOf('pn-gesperrt-holen') < 0) pill.className += ' pn-gesperrt-holen';
                        }
                    }
                    else if (t && t.success && t.online) setPill('pnPillTail', tr('shell.pill_tail_on', 'Fernzugang · verbunden'), 'aq');
                    else if (t && t.success) setPill('pnPillTail', tr('shell.pill_tail_wait', 'Fernzugang · getrennt'), 'warn');
                    else setPill('pnPillTail', tr('shell.pill_tail_off', 'Fernzugang aus'), '');
                }).catch(function () { setPill('pnPillTail', tr('shell.pill_tail_off', 'Fernzugang aus'), ''); });
        }
        run();
        setInterval(run, 60000);
    }

    // Fähigkeiten des Autos (GET /api/system/capabilities). Elemente mit
    // data-needs="cluster" bzw. "hud" sind ausgeblendet, solange das Auto es nicht kann.
    // Wert aus sessionStorage sofort setzen (kein Aufblitzen), dann frisch holen.
    function applyCaps(c) {
        var root = document.documentElement;
        root.setAttribute('data-cap-cluster', c && c.cluster ? '1' : '0');
        root.setAttribute('data-cap-hud', c && c.hud ? '1' : '0');
        window.PanoptesCaps = c || {};
        try {
            var ev = document.createEvent('Event');
            ev.initEvent('panoptes:caps', true, true);
            document.dispatchEvent(ev);
        } catch (e) {}
    }
    (function () {
        try { var c = JSON.parse(sessionStorage.getItem('pn-caps') || 'null'); if (c) applyCaps(c); } catch (e) {}
    })();
    // 0.1.20 Tempo: hinweise.js / neuigkeiten.js nur laden, solange sie in dieser Sitzung noch etwas zu zeigen haben
    // könnten (sessionStorage-Merker, gesetzt von den Bausteinen selbst). Eine neue App-Version bringt eine neue Sitzung.
    function sitzungMerker(k) { try { return window.sessionStorage.getItem(k) === '1'; } catch (e) { return false; } }
    function baustein(src, nachLaden) {
        var sc = document.createElement('script');
        sc.src = src;
        sc.onload = nachLaden;
        document.head.appendChild(sc);
    }
    function spaeteBausteine() {
        var laden = function () {
            if (!sitzungMerker('pn.hinweise.ok')) baustein('../shared/hinweise.js?v=pn12', function () {
                if (window.PanoptesHinweise) window.PanoptesHinweise.pruefen();
            });
            if (!sitzungMerker('pn.neu.ok')) baustein('../shared/neuigkeiten.js?v=5', function () {
                if (window.PanoptesNeu) window.PanoptesNeu.pruefen();
            });
            // 0.1.31 Regel 2: einmalige Frage zu Modell und DiLink, nur im Stand
            if (!sitzungMerker('pn.zaehlfrage.ok')) baustein('../shared/zaehlen-frage.js?v=2', function () {
                if (window.PanoptesZaehlFrage) window.PanoptesZaehlFrage.pruefen();
            });
        };
        var p = null;
        try { p = window.BYD && BYD.i18n && typeof BYD.i18n.init === 'function' ? BYD.i18n.init() : null; } catch (e) { p = null; }
        if (p && typeof p.then === 'function') p.then(laden, laden); else setTimeout(laden, 300);
    }

    function loadCaps() {
        fetch('/api/system/capabilities', { cache: 'no-store' }).then(function (r) { return r.ok ? r.json() : null; })
            .then(function (c) {
                if (!c || c.success === false) return;
                try { sessionStorage.setItem('pn-caps', JSON.stringify(c)); } catch (e) {}
                applyCaps(c);
            }).catch(function () {});
    }

    var mountStand = null;

    // E4: meldet der Kern einen anderen Umfang als der Spiegel, Leiste und Reiter neu zeichnen (ohne Neuladen).
    function umfangAbgleichen(w) {
        if (w !== 'einfach' && w !== 'alle') return;
        if (w === umfang) return;
        merkeUmfang(w);
        if (!mountStand) return;
        var nav = document.querySelector('#sidebar .pn-rail-nav');
        if (nav) nav.innerHTML = buildRailNav(mountStand.found.section, mountStand.base);
        var head = document.querySelector('.pn-head');
        if (head) {
            var alt = head.querySelectorAll('.pn-subnav, .pn-teilwahl');
            for (var i = 0; i < alt.length; i++) alt[i].parentNode.removeChild(alt[i]);
            var tmp = document.createElement('div');
            tmp.innerHTML = buildSubnav(mountStand.found, mountStand.base);
            while (tmp.firstChild) head.appendChild(tmp.firstChild);
        }
        try { if (window.BYD && BYD.i18n && BYD.i18n.hydrate) BYD.i18n.hydrate(document); } catch (e) {}
        try {
            var ev = document.createEvent('Event');
            ev.initEvent('panoptes:umfang', true, true);
            ev.umfang = umfang;
            document.dispatchEvent(ev);
        } catch (e) {}
    }

    // Rundgang U-13 (08.12.2026): Fenstertitel wie Menü und Kopfzeile, überall „Name – Panoptes“.
    function fensterTitel(found, base) {
        if (!found || !found.page) return;
        var name = base === 'index.html' ? tr('shell.sec_start', 'Start') : tr(found.page.i18n, found.page.label);
        if (base !== 'index.html' && found.page.teil && TEILE[found.page.teil]) {
            var t = TEILE[found.page.teil];
            var teil = tr(t.i18n, t.label);
            if (found.page.label !== t.label) name = teil + ' · ' + name;
            else name = teil;
        }
        var el = document.querySelector('title');
        if (el) el.removeAttribute('data-i18n');
        try { document.title = name + ' – Panoptes'; } catch (e) {}
    }

    // Rundgang U-6 (08.12.2026): Der Seitentitel steht in der Kopfzeile (.pn-top). Eine zweite Überschrift der Seite
    // (.page-header > .page-title) fällt weg; bleibt im Seitenkopf sonst nichts, verschwindet der ganze Kopf.
    function doppelteUeberschriftWeg(main) {
        var koepfe = main.querySelectorAll('.page-header');
        for (var i = 0; i < koepfe.length; i++) {
            var k = koepfe[i], h = k.querySelector('.page-title');
            if (!h) continue;
            h.style.display = 'none';
            var rest = false;
            for (var c = k.firstElementChild; c; c = c.nextElementSibling) {
                if (c !== h && !(c.contains && c.contains(h) && c.children.length === 1)) rest = true;
            }
            if (!rest) k.style.display = 'none';
        }
    }

    function mount() {
        var holder = findMount();
        if (!holder) return;
        var base = activeBasename();
        var found = findSection(base);

        var aside = document.createElement('aside');
        aside.className = 'sidebar pn-rail';
        aside.id = 'sidebar';
        aside.innerHTML = buildRail(found.section, base);
        if (holder.parentNode) holder.parentNode.replaceChild(aside, holder);
        mountStand = { found: found, base: base };
        aside.addEventListener('click', function (ev) {
            var a = ev.target && ev.target.closest ? ev.target.closest('[data-umfang]') : null;
            if (!a) return;
            ev.preventDefault();
            umfangKnopfGeklickt(a);
        });

        document.documentElement.setAttribute('data-pn-shell', '1');
        if (document.body) document.body.setAttribute('data-app-shell', '1');
        ensureToggleStub();

        var main = document.querySelector('.main-content');
        if (main) {
            var wrap = document.createElement('div');
            wrap.className = 'pn-head';
            wrap.innerHTML = (NO_TOPBAR[base] ? '' : buildTopbar(found, base)) + buildSubnav(found, base);
            if (wrap.innerHTML) main.insertBefore(wrap, main.firstChild);
            if (!NO_TOPBAR[base]) doppelteUeberschriftWeg(main);
            themaKnopfStarten();
            reiterInSicht();
            window.addEventListener('load', reiterInSicht);
        }
        fensterTitel(found, base);

        try { if (window.BYD && window.BYD.theme && window.BYD.theme.applyIcons) window.BYD.theme.applyIcons(); } catch (e) {}

        loadCaps();
        if (!NO_TOPBAR[base]) {
            loadProfile();
            watchLegacy();
            fallbackStatusPoll();
            pollTailnet();
            pollGuard();
            pollKopplung(base);
            // Anzeige-Modus (Auto-Display): Bausteine nachladen, auch wenn die Hülle das Attribut erst später setzt.
            anzeigeStarten();
            // Haftungshinweise (einmal je Textversion, DISCLAIMER.md) und „Was ist neu“ (H10, wartet selbst auf die
            // Hinweise). Nicht auf der Über-Seite. 0.1.20 Tempo: beide zusammen, sobald die Texte da sind (statt fester
            // 1,5/2,5 s), und nur, bis sie in dieser Sitzung einmal „nichts zu zeigen“ gemeldet haben.
            if (base !== 'about.html') spaeteBausteine();
        }

        try {
            var ev = document.createEvent('Event');
            ev.initEvent('app-shell:ready', true, true);
            document.dispatchEvent(ev);
        } catch (e) { /* ignore — older browsers */ }

        if (window.BYD && window.BYD.i18n && typeof window.BYD.i18n.hydrate === 'function') {
            try { window.BYD.i18n.hydrate(aside.parentNode || document); } catch (e) {}
        }
        // Gruß + Pillen nach dem Laden der Übersetzung neu setzen.
        if (window.BYD && BYD.i18n && typeof BYD.i18n.onChange === 'function') {
            BYD.i18n.onChange(function () {
                var g = document.getElementById('pnGreet');
                if (g) g.textContent = greeting();
                fensterTitel(found, base);
                renderProfile();
                themaKnopfZeigen();
                reiterInSicht();
                syncGuardPill();
            });
        }
    }

    // ============================================================
    // Vehicle selection → EV card visualization
    // ============================================================

    // Lazy-loaded EV-card 3D scene. Created on first setEvCardAppearance
    // call once the GLB renderer module has loaded. setModel/setColor on
    // the instance is safe even before vendor JS lands — pending values
    // are queued and applied when the renderer is ready.
    //
    // Sprite-cache fast path:
    //   On every page navigation the sidebar mounts the same #evCardCanvas.
    //   If a webp sprite for the user's (model, colour, view, dpr) is
    //   already in IndexedDB, paint it into the canvas immediately and
    //   skip the three.js + GLB load entirely. The 3D pipeline still
    //   runs once on first cold load (or after the user picks a colour
    //   we haven't seen before) — and at the end of that render we snap
    //   the canvas back into the cache for the next page visit.
    //
    //   Cache ownership: the cache key includes a SPRITE_VERSION constant
    //   in ev-card-sprite-cache.js, so a pipeline change (lighting rig,
    //   camera framing) invalidates everything in one go. Per-key
    //   invalidation also runs when the user changes their selection.
    var ev3dInstance = null;
    var ev3dLoadStarted = false;
    var spriteCacheLoadStarted = false;
    // True once the sidebar canvas has been painted from the sprite
    // cache. A canvas can hold a 2D context OR a WebGL context, never
    // both — so if a later setEvCardAppearance call has to fall back to
    // the live 3D pipeline (cache miss after a previous hit), we have
    // to swap in a fresh <canvas> element first.
    var sidebarPaintedFromSprite = false;
    // Per-canvas, per-key flag so we only snapshot the FIRST render
    // after a (model, colour) change — subsequent identical-key renders
    // (resize, visibility flip) shouldn't keep rewriting the same blob.
    var snapshotsTaken = {};

    // Replace #evCardCanvas with a fresh clone. Used when transitioning
    // from a 2D-painted sprite to the live WebGL pipeline within the
    // same page session — the existing 2D context permanently locks the
    // canvas out of WebGL, so we have to swap the element. References
    // held elsewhere (battery overlay, charge SVG) sit on adjacent DOM
    // and are unaffected.
    function swapSidebarCanvasForFresh() {
        var old = document.getElementById('evCardCanvas');
        if (!old || !old.parentNode) return null;
        var fresh = old.cloneNode(false);
        old.parentNode.replaceChild(fresh, old);
        sidebarPaintedFromSprite = false;
        return fresh;
    }

    function ensureSpriteCacheModule(cb) {
        if (typeof window.SurfMateEvSpriteCache === 'object') { cb(window.SurfMateEvSpriteCache); return; }
        if (spriteCacheLoadStarted) {
            // Poll briefly for the global to land.
            var tries = 0;
            var iv = setInterval(function () {
                tries++;
                if (typeof window.SurfMateEvSpriteCache === 'object') {
                    clearInterval(iv);
                    cb(window.SurfMateEvSpriteCache);
                } else if (tries > 60) {
                    clearInterval(iv);
                    cb(null);
                }
            }, 50);
            return;
        }
        spriteCacheLoadStarted = true;
        var s = document.createElement('script');
        s.src = '../shared/ev-card-sprite-cache.js';
        s.async = true;
        s.onload = function () { cb(window.SurfMateEvSpriteCache || null); };
        s.onerror = function () { cb(null); };
        document.head.appendChild(s);
    }

    // Try to paint a cached sprite into `canvasEl` for the given key
    // tuple. On success the 3D pipeline can be skipped for this canvas
    // until the user changes selection. Calls `cb(true|false)`.
    function tryPaintFromSpriteCache(canvasEl, modelId, color, view, cb) {
        if (!canvasEl || !modelId || !color) { cb(false); return; }
        ensureSpriteCacheModule(function (cache) {
            if (!cache) { cb(false); return; }
            cache.get(modelId, color, view, canvasEl).then(function (entry) {
                if (!entry || !entry.blob) { cb(false); return; }
                cache.paintInto(canvasEl, entry).then(cb);
            }, function () { cb(false); });
        });
    }

    // Schedule a one-shot post-render snapshot into the sprite cache.
    // The 3D instance fires `onceAfterRender` after the next paint that
    // includes both the GLB and the requested colour, so the captured
    // canvas contents reflect the correct (model, colour) tuple.
    function scheduleSpriteSnapshot(inst, canvasEl, modelId, color, view) {
        if (!inst || !canvasEl || !modelId || !color) return;
        ensureSpriteCacheModule(function (cache) {
            if (!cache) return;
            var key = cache.buildKey(modelId, color, view, canvasEl);
            if (snapshotsTaken[key]) return;
            snapshotsTaken[key] = true;
            inst.onceAfterRender(function () {
                cache.snapshot(canvasEl).then(function (blob) {
                    if (!blob) { delete snapshotsTaken[key]; return; }
                    cache.put(modelId, color, view, canvasEl, blob,
                              canvasEl.width, canvasEl.height);
                });
            });
        });
    }

    // Clear a previously-set snapshotsTaken flag so a later attempt
    // (different page in the same session, or a re-mount) can take a
    // fresh snapshot. Called when a pendingSidebarSnapshot is dropped
    // before its render callback ran.
    function clearSnapshotFlag(modelId, color, view, canvasEl) {
        if (!modelId || !color) return;
        ensureSpriteCacheModule(function (cache) {
            if (!cache) return;
            delete snapshotsTaken[cache.buildKey(modelId, color, view, canvasEl)];
        });
    }

    function ensureEv3d() {
        if (ev3dInstance) return ev3dInstance;
        var canvas = document.getElementById('evCardCanvas');
        if (!canvas) return null;
        if (ev3dLoadStarted) return null; // load is in flight
        ev3dLoadStarted = true;

        // Defer the script load until the page has had a chance to render
        // its primary content. requestIdleCallback is ideal; fall back to
        // a setTimeout for browsers without it (notably Safari ≤14).
        function instantiate() {
            if (ev3dInstance) return;
            if (typeof window.SurfMateEvCard3D !== 'function') return;
            // The native shell hides #sidebar after page load. The script may
            // still be needed by a visible aux canvas, but never bind WebGL
            // to the hidden sidebar canvas in that environment.
            if (embeddedInNativeApp) return;
            try {
                ev3dInstance = new window.SurfMateEvCard3D(canvas);
                // Replay the most recent (model, colour) pair. SOC +
                // charging state are painted on the DOM battery overlay
                // independently so they need no replay here.
                if (lastEv3dColor) ev3dInstance.setColor(lastEv3dColor);
                if (lastEv3dModel) ev3dInstance.setModel(lastEv3dModel);
                // If a setEvCardAppearance call hit the sprite-cache miss
                // path before the renderer module finished loading, we
                // owe a snapshot for that key. Replay it now.
                if (pendingSidebarSnapshot) {
                    var p = pendingSidebarSnapshot;
                    pendingSidebarSnapshot = null;
                    if (p.modelId && p.color) {
                        scheduleSpriteSnapshot(ev3dInstance, canvas,
                                               p.modelId, p.color, 'side');
                    }
                }
            } catch (e) {
                if (window.console) console.warn('[app-shell] ev-card-3d init failed:', e);
            }
        }

        function inject() {
            // Skip on pages that explicitly opt out (e.g. login.html could
            // set window.SurfMateDisableEvCard3D = true).
            if (window.SurfMateDisableEvCard3D) return;

            // If the global is already present (vehicle-control bundles
            // its own three.js + we got loaded second; or ev-map-sprite.js
            // got there first on a map page), instantiate immediately.
            if (typeof window.SurfMateEvCard3D === 'function') {
                instantiate();
                return;
            }

            // If a previous caller has already inserted the <script>,
            // don't insert a duplicate — just poll for the global to
            // appear once that load completes.
            if (document.querySelector('script[data-surfmate-ev-card-3d]')) {
                var pollTries = 0;
                var pollIv = setInterval(function () {
                    pollTries++;
                    if (typeof window.SurfMateEvCard3D === 'function') {
                        clearInterval(pollIv);
                        instantiate();
                    } else if (pollTries > 60) {
                        clearInterval(pollIv);
                    }
                }, 100);
                return;
            }

            var s = document.createElement('script');
            s.src = '../shared/ev-card-3d.js';
            s.async = true;
            s.setAttribute('data-surfmate-ev-card-3d', '1');
            s.onload = instantiate;
            s.onerror = function () {
                if (window.console) console.warn('[app-shell] ev-card-3d.js load failed');
            };
            document.head.appendChild(s);
        }
        if (typeof window.requestIdleCallback === 'function') {
            window.requestIdleCallback(inject, { timeout: 1500 });
        } else {
            setTimeout(inject, 200);
        }
        return null;
    }

    // Most-recent values applied to the 3D card. Used when the renderer
    // module finishes loading after one or more setEvCardAppearance calls
    // — replay these so the deferred mount is already correctly painted.
    var lastEv3dModel = null;
    var lastEv3dColor = null;
    // Holds the (modelId, colour) for which we owe the sidebar a
    // snapshot once the renderer module finishes loading. ensureEv3d()'s
    // instantiate() callback drains this. Hoisted up here (not down by
    // applyToAux) so the relationship to lastEv3dModel/lastEv3dColor is
    // visible at a glance.
    var pendingSidebarSnapshot = null;
    // Extra SurfMateEvCard3D instances mounted by other surfaces on the
    // same page (currently: Live View's top-down camera selector). These
    // share the same model/colour as the sidebar card and stay in sync
    // when the user changes their selection on vehicle-control.html.
    var auxEv3dInstances = [];
    // Aux canvases can mount as soon as app-shell:ready fires, while the
    // selected vehicle is still being fetched asynchronously. Treating
    // that short "unknown selection" window as a sprite-cache miss forces
    // every page visit through three.js + the full GLB, even when a cached
    // sprite exists. Hold those mounts until setEvCardAppearance resolves
    // either the saved selection or the normal fallback.
    var vehicleSelectionWaiters = [];
    var FALLBACK_MODEL_ID = 'seagull';
    var FALLBACK_MODEL_COLOR = '#E8E8EC';

    function setEvCardAppearance(modelId, hexColor) {
        // Forward the user's selection to the 3D card. ev-card-3d.js
        // queues setModel/setColor calls if the renderer hasn't loaded
        // yet, so the deferred mount lands on the right (model, colour).
        var prevModel = lastEv3dModel;
        var prevColor = lastEv3dColor;
        lastEv3dModel = modelId;
        lastEv3dColor = hexColor;

        // Sidebar canvas — try the sprite-cache fast path first. Only
        // injects the 3D pipeline on a miss, so subsequent page loads
        // paint the EV card from a ~30KB webp instead of a 600KB
        // three.js + 1.6MB GLB cold parse.
        var sidebarCanvas = embeddedInNativeApp
            ? null
            : document.getElementById('evCardCanvas');
        if (sidebarCanvas && modelId && hexColor) {
            tryPaintFromSpriteCache(sidebarCanvas, modelId, hexColor, 'side', function (hit) {
                if (hit) {
                    sidebarPaintedFromSprite = true;
                    // Cache hit — the canvas is already painted. Don't
                    // touch the 3D instance unless one already exists
                    // (e.g. the user is on vehicle-control.html where
                    // the live three.js scene is wanted anyway).
                    if (ev3dInstance) {
                        if (modelId)  ev3dInstance.setModel(modelId);
                        if (hexColor) ev3dInstance.setColor(hexColor);
                    }
                    return;
                }
                // Miss — fall through to the 3D pipeline AND register a
                // snapshot for the next page that lands on this key.
                // If we've already painted the canvas in 2D from a
                // prior cache hit, the canvas is locked out of WebGL;
                // swap it for a fresh clone first.
                var canvasForLive = sidebarCanvas;
                if (sidebarPaintedFromSprite && !ev3dInstance) {
                    canvasForLive = swapSidebarCanvasForFresh() || sidebarCanvas;
                }
                var inst = ensureEv3d();
                if (inst) {
                    if (modelId)  inst.setModel(modelId);
                    if (hexColor) inst.setColor(hexColor);
                    scheduleSpriteSnapshot(inst, canvasForLive, modelId, hexColor, 'side');
                } else {
                    // Renderer module is in flight. Schedule the
                    // snapshot once it lands — ensureEv3d's instantiate
                    // callback drains pendingSidebarSnapshot.
                    //
                    // Two rapid misses before the renderer instantiates
                    // would overwrite an earlier pending snapshot here.
                    // That's fine semantically (last-write-wins matches
                    // the user's most recent selection), but if the
                    // earlier (model,colour) had already set its
                    // snapshotsTaken flag we need to clear it so a
                    // future page navigation can still snapshot it.
                    if (pendingSidebarSnapshot
                            && (pendingSidebarSnapshot.modelId !== modelId
                                || pendingSidebarSnapshot.color !== hexColor)) {
                        clearSnapshotFlag(pendingSidebarSnapshot.modelId,
                                          pendingSidebarSnapshot.color, 'side',
                                          sidebarCanvas);
                    }
                    pendingSidebarSnapshot = { modelId: modelId, color: hexColor };
                }
            });
        } else if (!embeddedInNativeApp) {
            // Fallback for callers that don't have the canvas or only
            // have one of (model, colour) — preserve the original
            // behaviour so login.html and friends still work.
            var inst = ensureEv3d();
            if (inst) {
                if (modelId)  inst.setModel(modelId);
                if (hexColor) inst.setColor(hexColor);
            }
        }

        // Aux canvases (Live View top-down selector, map markers).
        // Iterate backwards so we can splice disposed instances out as
        // we go without confusing the index. Trip-map remounts churn
        // these — without the splice the array would grow each time
        // the user opens a different trip and stale entries would
        // throw on setColor (carModel/scene set to null in dispose()).
        for (var i = auxEv3dInstances.length - 1; i >= 0; i--) {
            var aux = auxEv3dInstances[i];
            if (aux._disposed) {
                auxEv3dInstances.splice(i, 1);
                continue;
            }
            applyToAux(aux, modelId, hexColor);
        }

        // Drain deferred aux mounts only after the existing aux iteration.
        // A callback can add a sprite-only/live entry to auxEv3dInstances;
        // deferring the drain avoids applying the same selection twice in
        // this pass and issuing duplicate cache lookups.
        if (modelId && hexColor && vehicleSelectionWaiters.length) {
            var waiters = vehicleSelectionWaiters.slice();
            vehicleSelectionWaiters = [];
            for (var w = 0; w < waiters.length; w++) {
                try { waiters[w](); } catch (e) {
                    if (window.console) console.warn('[app-shell] deferred vehicle canvas mount failed:', e);
                }
            }
        }

        // If the user actually changed their selection (vehicle-control
        // calls refreshVehicle() after a save), surface a
        // vehicle-changed event so other surfaces (map markers, custom
        // pages) can react without re-polling the daemon. Includes the
        // previous values so listeners that maintain their own caches
        // can invalidate the right entries.
        //
        // Suppress the synthetic "null → first value" diff that fires
        // on the initial applyVehicleSelection — listeners only care
        // about user-driven changes, not the first hydration.
        var hadPrior = (prevModel !== null) || (prevColor !== null);
        if (hadPrior && (prevModel !== modelId || prevColor !== hexColor)) {
            try {
                var ev;
                if (typeof CustomEvent === 'function') {
                    ev = new CustomEvent('surfmate:vehicle-changed', {
                        detail: {
                            modelId: modelId,  color: hexColor,
                            prevModelId: prevModel, prevColor: prevColor
                        }
                    });
                } else {
                    ev = document.createEvent('CustomEvent');
                    ev.initCustomEvent('surfmate:vehicle-changed', true, true, {
                        modelId: modelId,  color: hexColor,
                        prevModelId: prevModel, prevColor: prevColor
                    });
                }
                document.dispatchEvent(ev);
            } catch (e) {}
        }
    }

    // Apply (model, colour) to an aux instance. Sprite-only auxes
    // (created when mountVehicleCanvas hit the cache) re-attempt the
    // cache for the new key inside their own setModel/setColor; live
    // 3D auxes update their scene and queue a snapshot for the new key
    // so the next page that mounts the same aux gets a fast paint.
    //
    // CRITICAL: must NOT call tryPaintFromSpriteCache on a canvas that's
    // already bound to a WebGL context (live aux) — getContext('2d')
    // would fail and the call would be a no-op anyway. The sprite-only
    // path is opt-in via aux._spriteOnly; live auxes route through the
    // 3D state and snapshot AFTER their next render.
    function applyToAux(aux, modelId, hexColor) {
        if (!aux || !modelId || !hexColor) {
            if (aux) {
                if (modelId)  aux.setModel(modelId);
                if (hexColor) aux.setColor(hexColor);
            }
            return;
        }
        // Preserve the aux's actual view ('top' | 'three-quarter' | 'side')
        // so the sprite-cache key here matches the one mountVehicleCanvas
        // filed the snapshot under. Collapsing to a 'top'|'side' binary
        // mis-keyed the dashboard hero's 'three-quarter' canvas as 'side',
        // so every colour change missed the cache and re-rendered WebGL +
        // orphaned a sprite under the wrong key.
        var view = (aux.view === 'top' || aux.view === 'three-quarter') ? aux.view : 'side';
        if (aux._spriteOnly) {
            // Sprite-only aux: setModel/setColor on the pseudo-instance
            // re-try the cache. On miss they upgrade to a live mount,
            // which in turn schedules its own snapshot.
            aux.setModel(modelId);
            aux.setColor(hexColor);
            return;
        }
        // Live 3D aux. Update the scene; snapshot the next render into
        // the cache so a future page can take the fast path.
        aux.setModel(modelId);
        aux.setColor(hexColor);
        if (aux.canvas) {
            scheduleSpriteSnapshot(aux, aux.canvas, modelId, hexColor, view);
        }
    }


    function applyVehicleSelection() {
        // No-op if the EV card isn't mounted (login.html, dev-only pages).
        if (!document.getElementById('evCardCanvas')) return;
        function applyFallbackAppearance() {
            setEvCardAppearance(FALLBACK_MODEL_ID, FALLBACK_MODEL_COLOR);
        }
        try {
            var xhr = new XMLHttpRequest();
            xhr.open('GET', '/api/models/selected', true);
            xhr.timeout = 4000;
            xhr.onload = function () {
                if (xhr.status < 200 || xhr.status >= 300) {
                    applyFallbackAppearance();
                    return;
                }
                var data;
                try { data = JSON.parse(xhr.responseText) || {}; }
                catch (e) {
                    applyFallbackAppearance();
                    return;
                }
                setEvCardAppearance(data.modelId || FALLBACK_MODEL_ID,
                    data.color || FALLBACK_MODEL_COLOR);
            };
            xhr.onerror = function () { applyFallbackAppearance(); };
            xhr.ontimeout = function () { applyFallbackAppearance(); };
            xhr.send();
        } catch (e) { applyFallbackAppearance(); }
    }

    // ============================================================
    // Sidebar group collapse
    // ============================================================
    //
    // Each .nav-group-header (Integrations / Diagnostics / Settings) becomes
    // a tappable summary that toggles every .nav-link between it and the
    // next group-header / nav-divider.
    //
    // Implementation: walk the .sidebar-nav once, for each group-header
    //  - inject a chevron at the trailing edge,
    //  - record the .nav-link siblings up to the next break,
    //  - on click, toggle a `data-collapsed` attribute on the group-header
    //    and apply [hidden] to its children. Persist to localStorage.
    //
    // The persistence key uses the group's i18n slug (e.g. "integrations_group")
    // so it survives label translation.
    function wireGroupCollapse(aside) {
        var nav = aside.querySelector('.sidebar-nav');
        if (!nav) return;
        // Cache the nav so external callers (update-flow.js after it injects
        // its sidebar entry) can re-run wiring on the same DOM.
        wireGroupCollapse._lastAside = aside;
        var children = nav.children;
        // Collect group definitions: { headerEl, slug, members: [linkEl,…] }.
        var groups = [];
        var currentGroup = null;
        for (var i = 0; i < children.length; i++) {
            var el = children[i];
            if (el.classList.contains('nav-group-header')) {
                if (currentGroup) groups.push(currentGroup);
                var labelEl = el.querySelector('.nav-group-label');
                var slug = labelEl && labelEl.getAttribute('data-i18n')
                    ? labelEl.getAttribute('data-i18n')
                    : (labelEl ? labelEl.textContent.trim().toLowerCase() : 'group-' + i);
                currentGroup = { headerEl: el, slug: slug, members: [] };
            } else if (el.classList.contains('nav-divider')) {
                // Bare hairline closes the current group.
                if (currentGroup) { groups.push(currentGroup); currentGroup = null; }
            } else if (currentGroup) {
                // Anything else (.nav-link) between headers belongs to the group.
                currentGroup.members.push(el);
            }
        }
        if (currentGroup) groups.push(currentGroup);

        function readState(slug) {
            try { return localStorage.getItem('surfmate.navGroup.' + slug) === '1'; }
            catch (e) { return false; }
        }
        function writeState(slug, collapsed) {
            try { localStorage.setItem('surfmate.navGroup.' + slug, collapsed ? '1' : '0'); }
            catch (e) { /* ignore */ }
        }

        for (var g = 0; g < groups.length; g++) {
            (function (group) {
                var header = group.headerEl;

                // Determine whether this group is currently collapsed — we
                // need to apply that state to ALL current members (including
                // freshly-injected ones), even if the header itself is
                // already wired from a prior call.
                var alreadyWired = header.hasAttribute('data-group-wired');
                var collapsed;
                if (alreadyWired) {
                    collapsed = header.getAttribute('data-collapsed') === 'true';
                } else {
                    var hasActive = false;
                    for (var k = 0; k < group.members.length; k++) {
                        if (group.members[k].classList.contains('active') ||
                            group.members[k].getAttribute('aria-current') === 'page') {
                            hasActive = true; break;
                        }
                    }
                    collapsed = hasActive ? false : readState(group.slug);
                }

                // Apply state to every tracked member — re-runs reach newly
                // injected links so they pick up the current collapsed state.
                if (collapsed) header.setAttribute('data-collapsed', 'true');
                else header.removeAttribute('data-collapsed');
                header.setAttribute('aria-expanded', collapsed ? 'false' : 'true');
                for (var m = 0; m < group.members.length; m++) {
                    if (collapsed) group.members[m].setAttribute('hidden', '');
                    else group.members[m].removeAttribute('hidden');
                }

                // Skip the click/keydown bind on re-runs to avoid duplicate
                // handlers firing the toggle twice per click.
                if (alreadyWired) return;
                header.setAttribute('data-group-wired', '1');

                // Add chevron + interactive affordance.
                header.classList.add('nav-group-header-collapsible');
                header.setAttribute('role', 'button');
                header.setAttribute('tabindex', '0');
                if (!header.querySelector('.nav-group-chevron')) {
                    var chev = document.createElement('span');
                    chev.className = 'nav-group-chevron';
                    chev.setAttribute('aria-hidden', 'true');
                    chev.innerHTML = '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><polyline points="6 9 12 15 18 9"/></svg>';
                    header.appendChild(chev);
                }

                function toggle() {
                    var nowCollapsed = header.getAttribute('data-collapsed') !== 'true';
                    if (nowCollapsed) header.setAttribute('data-collapsed', 'true');
                    else header.removeAttribute('data-collapsed');
                    header.setAttribute('aria-expanded', nowCollapsed ? 'false' : 'true');
                    // Walk siblings live each click — handles members injected
                    // after the initial wire (e.g. update-flow.js's link).
                    for (var s2 = header.nextElementSibling; s2; s2 = s2.nextElementSibling) {
                        if (s2.classList.contains('nav-group-header') ||
                            s2.classList.contains('nav-divider')) break;
                        if (nowCollapsed) s2.setAttribute('hidden', '');
                        else s2.removeAttribute('hidden');
                    }
                    writeState(group.slug, nowCollapsed);
                }
                header.addEventListener('click', toggle);
                header.addEventListener('keydown', function (ev) {
                    if (ev.key === 'Enter' || ev.key === ' ' || ev.keyCode === 13 || ev.keyCode === 32) {
                        ev.preventDefault();
                        toggle();
                    }
                });
            }(groups[g]));
        }
    }

    // Re-apply on demand (for pages that change the selection live, like
    // vehicle-control.html itself). Pages can call:
    //     window.SurfMateAppShell.refreshVehicle()
    // after they save a new model/colour to /api/models/selected.
    window.SurfMateAppShell = window.SurfMateAppShell || {};
    window.SurfMateAppShell.refreshVehicle = applyVehicleSelection;

    // Mount an additional SurfMateEvCard3D on a custom canvas (e.g. the
    // Live View camera selector). Reuses the sidebar's vendor download —
    // ev-card-3d.js is idempotent and adopts already-loaded THREE — and
    // tracks whatever (model, colour) the user has selected, replaying
    // the latest values once the renderer module is in place.
    window.SurfMateAppShell.mountVehicleCanvas = function (canvasEl, opts) {
        if (!canvasEl) return null;
        var view = 'side';
        if (opts && opts.view === 'top') view = 'top';
        else if (opts && opts.view === 'three-quarter') view = 'three-quarter';
        var readyNotified = false;

        // Surfaces may keep an inexpensive placeholder visible until this
        // callback fires. A cache hit and the first complete WebGL render
        // both count as ready; notify at most once for the initial mount.
        function notifyReady(source) {
            if (readyNotified) return;
            readyNotified = true;
            if (opts && typeof opts.onReady === 'function') {
                try { opts.onReady({ source: source }); } catch (e) {
                    if (window.console) console.warn('[app-shell] vehicle canvas onReady failed:', e);
                }
            }
        }

        // Sprite-cache fast path. If we have a webp for this
        // (model, colour, view), paint the canvas in 2D and stop.
        // CRITICAL: a single HTMLCanvasElement can hold either a 2D
        // context OR a WebGL context, never both — once getContext('2d')
        // succeeds, a subsequent getContext('webgl') returns null. So
        // for aux canvases we have to commit to one path. Sprite path
        // is the right default for non-interactive surfaces (map
        // markers, top-down hotspot art); it gives the same perf win
        // the sidebar already enjoys.
        function tryCache(cb) {
            if (!lastEv3dModel || !lastEv3dColor) { cb(false); return; }
            tryPaintFromSpriteCache(canvasEl, lastEv3dModel, lastEv3dColor, view, cb);
        }

        var instance = null;
        function instantiate() {
            if (instance) return instance;
            if (typeof window.SurfMateEvCard3D !== 'function') return null;
            try {
                instance = new window.SurfMateEvCard3D(canvasEl, opts || {});
                auxEv3dInstances.push(instance);
                if (lastEv3dColor) instance.setColor(lastEv3dColor);
                if (lastEv3dModel) instance.setModel(lastEv3dModel);
                if (lastEv3dModel && lastEv3dColor) {
                    instance.onceAfterRender(function () { notifyReady('render'); });
                    scheduleSpriteSnapshot(instance, canvasEl,
                                           lastEv3dModel, lastEv3dColor, view);
                }
            } catch (e) {
                if (window.console) console.warn('[app-shell] aux ev-card-3d init failed:', e);
            }
            return instance;
        }

        // Track this canvas in auxEv3dInstances even when we satisfy it
        // from the sprite cache, so a later setEvCardAppearance can
        // re-paint it on user selection change. We use a lightweight
        // pseudo-instance — not a real SurfMateEvCard3D — exposing the
        // minimum the iteration loop needs (canvas, view, _disposed,
        // setModel/setColor that re-attempt the cache).
        function makeSpriteOnlyAux() {
            var aux = {
                canvas: canvasEl,
                view: view,
                _disposed: false,
                _spriteOnly: true,
                setModel: function (m) {
                    if (!m || !lastEv3dColor) return;
                    tryPaintFromSpriteCache(canvasEl, m, lastEv3dColor, view, function (hit) {
                        if (!hit) upgradeToLive(aux);
                    });
                },
                setColor: function (c) {
                    if (!c || !lastEv3dModel) return;
                    tryPaintFromSpriteCache(canvasEl, lastEv3dModel, c, view, function (hit) {
                        if (!hit) upgradeToLive(aux);
                    });
                }
            };
            auxEv3dInstances.push(aux);
            return aux;
        }

        // Sprite-only auxes upgrade to a real WebGL instance the first
        // time the user selects a (model, colour) we don't have a
        // sprite for — at that point we can't paint anything from the
        // cache, so we have to render live. Splice the sprite-only
        // entry out before mounting (it shares the canvas, and the
        // WebGL context will own it from now on).
        function upgradeToLive(spriteAux) {
            spriteAux._disposed = true;
            // Reset the canvas: dropping its parent and reinserting
            // gives us a fresh element. Cheap if simply replaceChildren
            // — but we can't replace the canvas itself without breaking
            // existing references in the page (Leaflet marker, hotspot
            // overlay). Instead clear the 2D context and let three.js
            // attach. WebGL will refuse if a 2D context exists, so we
            // null out the canvas's getContext result by reassigning
            // width — this DOES NOT release the 2D context. The only
            // safe way is to swap the <canvas> for a fresh one.
            var fresh = canvasEl.cloneNode(false);
            if (canvasEl.parentNode) canvasEl.parentNode.replaceChild(fresh, canvasEl);
            canvasEl = fresh;
            instantiate();
        }

        // Wait for vehicle selection, then try the cache before loading
        // the renderer. This makes warm navigations a sprite-only path.
        function mountResolvedSelection() {
            tryCache(function (hit) {
                if (hit) {
                    makeSpriteOnlyAux();
                    notifyReady('cache');
                    return;
                }
                // Darstellung „leicht“: großes WebGL-Auto erst auf Tipp. Die kleine Draufsicht (Kamera-Auswahl,
                // Kartenmarkierung) bleibt, sonst verdeckte der Knopf die Kamera-Knöpfe bzw. die Markierung fehlte.
                if (window.PanoptesDarstellung && PanoptesDarstellung.leicht() && view !== 'top' && !(opts && opts.sofort)) {
                    var huelle = canvasEl.parentNode;
                    if (huelle) {
                        try { if (window.getComputedStyle(huelle).position === 'static') huelle.style.position = 'relative'; } catch (e) {}
                        var tipp = document.createElement('div');
                        tipp.className = 'pn-3d-tipp';
                        var tb = document.createElement('button');
                        tb.type = 'button';
                        tb.textContent = dstT('darstellung.3d_laden', '3D-Ansicht laden');
                        tb.onclick = function (ev) {
                            if (ev && ev.stopPropagation) ev.stopPropagation();
                            if (tipp.parentNode) tipp.parentNode.removeChild(tipp);
                            liveStarten();
                        };
                        tipp.appendChild(tb);
                        huelle.appendChild(tipp);
                        notifyReady('tipp');
                        return;
                    }
                }
                liveStarten();
            });
        }

        function liveStarten() {
            (function () {
                ensureEv3d();
                if (typeof window.SurfMateEvCard3D === 'function') {
                    instantiate();
                    return;
                }
                // Vendor still in flight — poll for the global the same way
                // ensureEv3d() does for its own canvas.
                var tries = 0;
                var iv = setInterval(function () {
                    tries++;
                    if (typeof window.SurfMateEvCard3D === 'function') {
                        clearInterval(iv);
                        instantiate();
                    } else if (tries > 80) {
                        clearInterval(iv);
                    }
                }, 100);
            })();
        }

        if (lastEv3dModel && lastEv3dColor) {
            mountResolvedSelection();
        } else {
            vehicleSelectionWaiters.push(mountResolvedSelection);
        }

        return null;
    };

    // Battery strip driver. The bar lives at the base of the 3D body
    // (see CSS .ev-battery-body-overlay). Single solid colour by SOC
    // band — green when healthy, amber when low, red when critical, no
    // multi-colour ramp. data-soc-state on the wrapper picks the
    // gradient; SOC also sets the WIDTH of the visible portion.
    function socStateFor(pct) {
        if (pct <= 20) return 'critical';
        if (pct <= 50) return 'warning';
        return 'healthy';
    }
    window.SurfMateAppShell.setSoc = function (pct) {
        var fill = document.getElementById('evBatteryFill');
        var bar  = document.getElementById('evBatteryBar');
        var clamped = Math.max(0, Math.min(100, pct));
        if (fill) fill.style.width = clamped + '%';
        if (bar)  bar.setAttribute('data-soc-state', socStateFor(clamped));
    };
    // Map charging power (kW) to fill-up animation duration. Slow AC L1
    // crawls (5s/cycle) → fast DC charging visibly snaps (~0.8s/cycle).
    // The mapping is piecewise so the visual differentiation lines up
    // with the user's mental model: trickle, AC, DC, ultra-fast.
    function fillupDurationForKw(kw) {
        if (!kw || kw <= 0) return 2.4;          // unknown → default
        if (kw <= 3.6)   return 5.0;              // L1 trickle
        if (kw <= 11)    return 3.6;              // AC L2
        if (kw <= 22)    return 2.6;              // AC fast L2
        if (kw <= 50)    return 1.6;              // DC fast
        if (kw <= 150)   return 1.0;              // DC hyper
        return 0.8;                                // ultra-rapid (>150 kW)
    }
    window.SurfMateAppShell.setCharging = function (on, powerKw) {
        // The .charging class on the EV card root gates the CSS keyframes
        // (battery sweep + bolt icon scale-in). core.js already toggles
        // this class before calling us — forwarding here keeps the
        // contract intact for any direct callers. powerKw is optional;
        // when supplied, the fill-up cycle speed scales with charging
        // power (set as a CSS var on the card root so the keyframe
        // animation-duration follows live).
        var card = document.getElementById('evCard');
        if (!card) return;
        if (on) card.classList.add('charging');
        else    card.classList.remove('charging');
        var dur = fillupDurationForKw(powerKw);
        card.style.setProperty('--ev-charge-fillup-duration', dur + 's');
    };

    // Re-run group-collapse wiring after dynamic nav links land (e.g.
    // update-flow.js's "Check for Updates" link). The function is
    // idempotent — already-wired headers skip the click bind, and every
    // run re-applies the persisted collapsed state to current members.
    window.SurfMateAppShell.rewireNavGroups = function () {
        var aside = wireGroupCollapse._lastAside ||
                    document.getElementById('sidebar') ||
                    document.querySelector('.sidebar');
        if (aside) wireGroupCollapse(aside);
    };

    // Auto-load the collapsible-card script so every page that includes
    // app-shell.js gets the collapse behavior without needing a per-page
    // <script> tag. Idempotent: a second injection is a no-op via the
    // data-surfmate-collapse marker.
    function ensureCollapseScript() {
        if (document.querySelector('script[data-surfmate-collapse]')) return;
        var s = document.createElement('script');
        s.src = '../shared/app-collapse.js?v=3';   // 0.1.38.4: standardmäßig eingeklappt, nur einer offen
        s.setAttribute('data-surfmate-collapse', '1');
        s.async = false;
        // Place it next to app-shell.js so the relative path resolves the
        // same way as the page's other shared imports.
        var ref = document.querySelector('script[src*="app-shell.js"]');
        if (ref && ref.parentNode) ref.parentNode.insertBefore(s, ref.nextSibling);
        else document.head.appendChild(s);
    }
    ensureCollapseScript();

    // 0.1.38.2 Demo-Profil (DemoProfil.java): nur wenn der Kern „aktiv“ meldet, deutliches Band „Musterdaten“.
    // Am Auto ab Werk nie aktiv. PanoptesDemo.stand() nutzt auch die Karte (Musterkarte ohne Netz).
    var demoStand = null;
    function demoLesen() {
        if (demoStand) return demoStand;
        demoStand = (window.fetch && window.Promise)
            ? fetch('/api/demo', { credentials: 'same-origin' })
                .then(function (r) { return r.ok ? r.json() : null; })
                .catch(function () { return null; })
            : { then: function (f) { f(null); } };
        return demoStand;
    }
    window.PanoptesDemo = { stand: demoLesen };
    function demoBand() {
        demoLesen().then(function (d) {
            if (!d || !d.aktiv || !document.body || document.getElementById('pnDemoBand')) return;
            var b = document.createElement('div');
            b.id = 'pnDemoBand';
            b.setAttribute('role', 'status');
            b.textContent = dstT('shell.demo_band', 'Musterdaten – keine echten Fahrten, Orte oder Befehle');
            b.style.cssText = 'position:fixed;left:0;right:0;top:0;z-index:2147483000;padding:5px 12px;'
                + 'text-align:center;font:700 15px/1.3 system-ui,sans-serif;letter-spacing:.03em;color:#111;'
                + 'background:repeating-linear-gradient(135deg,#FFC93C 0 18px,#FFB703 18px 36px);pointer-events:none;'
                + 'box-shadow:0 2px 6px rgba(0,0,0,.35)';
            document.body.appendChild(b);
            // Höhe je nach Zeilenumbruch (Handy zwei Zeilen), damit nichts darunter verschwindet
            document.body.style.paddingTop = (b.offsetHeight || 30) + 'px';
            document.documentElement.setAttribute('data-pn-demo', '1');
        });
    }

    if (document.readyState === 'loading') {
        document.addEventListener('DOMContentLoaded', mount);
        document.addEventListener('DOMContentLoaded', demoBand);
    } else {
        mount();
        demoBand();
    }
}());
