/**
 * Panoptes — Tacho-Seiten (P2, 06.12.2026) auf der Seite Display → Tacho: Seiten-Reiter des Designs „Zwilling“.
 *   GET  /api/tacho/seite                       → { seite, seiten, design, designAktiv, umgebungAn }
 *   POST /api/tacho/seite {seite}               → Seite wählen (tacho, umgebung, steigung, navi)
 *   POST /api/tacho/seite {umgebung: true|false} → Schalter Live-Umgebung (derselbe wie im Launcher, ab Werk aus)
 *   POST /api/tacho/ansicht {design: 'zwilling'} → Design wählen (vorhandener Weg)
 * Das Fahrerdisplay hat keinen Touch; eine Regel mit der Aktion „Tacho-Seite wechseln“ kann die Seite auch über eine
 * Lenkradtaste wechseln. Nur am Auto oder mit Login (Handy-Web gesperrt im Kern).
 * ES5 (WebView 74 am Auto). Große Knöpfe.
 *
 *   <section id="tachoSeiten"></section>
 */
(function () {
    'use strict';
    function t(k, f) { return window.PanoptesShell && PanoptesShell.tr ? PanoptesShell.tr('p2_cluster.' + k, f) : f; }
    function el(tag, css, text) {
        var e = document.createElement(tag);
        if (css) e.style.cssText = css;
        if (text != null) e.textContent = text;
        return e;
    }
    var KNOPF = 'min-height:56px;padding:10px 16px;font-size:17px;font-weight:700;border-radius:12px;cursor:pointer;'
        + 'border:2px solid var(--border-default, var(--outline-variant));background:var(--bg-elevated, var(--surface-container));'
        + 'color:var(--text-primary, var(--on-surface));margin:6px 8px 0 0;';
    var AKTIV = 'border-color:#36D6E8;';
    var TITEL = 'font-size:18px;font-weight:700;margin:18px 0 6px;';
    var NOTIZ = 'font-size:15px;line-height:1.5;margin:0 0 8px;opacity:.85;';
    var NAMEN = {
        tacho: ['seite_tacho', 'Tacho'], umgebung: ['seite_umgebung', 'Umgebung'],
        steigung: ['seite_steigung', 'Steigung'], navi: ['seite_navi', 'Navi']
    };

    function api(methode, pfad, body) {
        var o = { method: methode, cache: 'no-store', headers: { 'Content-Type': 'application/json' } };
        if (body) o.body = JSON.stringify(body);
        return fetch(pfad, o).then(function (r) {
            return r.json().then(function (j) { return { ok: r.ok && j && j.ok !== false, j: j || {} }; },
                function () { return { ok: false, j: {} }; });
        }, function () { return { ok: false, j: {} }; });
    }

    function knopf(text, beiKlick, extra) {
        var b = el('button', KNOPF + (extra || ''), text);
        b.type = 'button';
        b.onclick = beiKlick;
        return b;
    }

    function start() {
        var wurzel = document.getElementById('tachoSeiten');
        if (!wurzel) return;
        var meldung = el('div', NOTIZ);
        meldung.setAttribute('aria-live', 'polite');

        function zeige(s) {
            wurzel.textContent = '';
            wurzel.appendChild(el('div', TITEL, t('titel', 'Tacho-Seiten (Design „Zwilling“)')));
            wurzel.appendChild(el('p', NOTIZ, t('info', 'Das Design „Zwilling“ hat vier Seiten. Wähle hier, welche das Fahrerdisplay zeigt.')));
            if (s.designAktiv) wurzel.appendChild(el('p', NOTIZ, t('design_aktiv', 'Design „Zwilling“ ist gewählt.')));
            else wurzel.appendChild(knopf(t('design_waehlen', 'Design „Zwilling“ wählen'), function () {
                api('POST', '/api/tacho/ansicht', { design: s.design || 'zwilling' }).then(fertig);
            }));
            var reihe = el('div', 'display:flex;flex-wrap:wrap;margin-top:4px;');
            (s.seiten || []).forEach(function (n) {
                var name = NAMEN[n] ? t(NAMEN[n][0], NAMEN[n][1]) : n;
                var b = knopf(name, function () { api('POST', '/api/tacho/seite', { seite: n }).then(fertig); },
                    n === s.seite ? AKTIV : '');
                b.setAttribute('aria-pressed', n === s.seite ? 'true' : 'false');
                reihe.appendChild(b);
            });
            wurzel.appendChild(reihe);
            var l = el('label', 'display:flex;align-items:center;gap:12px;min-height:56px;font-size:17px;cursor:pointer;margin-top:10px;');
            var c = el('input', 'width:28px;height:28px;');
            c.type = 'checkbox';
            c.checked = !!s.umgebungAn;
            c.onchange = function () { api('POST', '/api/tacho/seite', { umgebung: c.checked }).then(fertig); };
            l.appendChild(c);
            l.appendChild(el('span', '', t('umgebung_schalter', 'Live-Umgebung (Kameras, nur im Auto ausgewertet)')));
            wurzel.appendChild(l);
            wurzel.appendChild(el('p', NOTIZ, t('umgebung_info', 'Nur Anzeige, keine Warnung.')));
            wurzel.appendChild(el('p', NOTIZ, t('steigung_info', 'Steigung kommt vom Sensor des Autos.')));
            wurzel.appendChild(meldung);
        }
        function fertig(r) {
            meldung.textContent = r.ok ? t('gespeichert', 'Gespeichert') : t('fehler', 'Das hat nicht geklappt.');
            laden();
        }
        function laden() {
            api('GET', '/api/tacho/seite').then(function (r) {
                if (r.ok) { var m = meldung.textContent; zeige(r.j); meldung.textContent = m; }
            });
        }
        laden();
    }
    if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', start); else start();
})();
