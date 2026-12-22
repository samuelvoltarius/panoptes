/*
 * P4 Wächter-Radar (06.12.2026, VERTRAG_P4): Was der Wächter erkannt hat, als Punkte rund um das Auto, dazu
 * „Moment markieren“. Quelle `GET /api/waechter/radar?stunden=`, `GET|POST /api/waechter/moment`.
 *
 * Ehrlich: Die Richtung ist geschätzt (Kamera + Lage im Bild), keine Messung. Nichts wird hier gespeichert.
 * ES5 für die WebView 74 (kein ?., ??, Pfeilfunktionen).
 */
(function () {
    'use strict';

    var NS = 'http://www.w3.org/2000/svg';
    var GROESSE = 300, MITTE = 150, RADIUS = 128;
    var FARBEN = { person: '#4fc3f7', tier: '#ffb74d', fahrzeug: '#81c784', rad: '#81c784' };
    var stunden = 24;
    var wurzel = null;

    function t(k, f, v) {
        if (window.PanoptesShell) return PanoptesShell.tr(k, f, v);
        return String(f).replace(/\{(\w+)\}/g, function (m, n) { return v && v[n] != null ? v[n] : m; });
    }

    function el(tag, attr, text) {
        var e = document.createElement(tag);
        if (attr) for (var a in attr) if (attr.hasOwnProperty(a)) e.setAttribute(a, attr[a]);
        if (text != null) e.textContent = text;
        return e;
    }

    function sv(tag, attr) {
        var e = document.createElementNS(NS, tag);
        for (var a in attr) if (attr.hasOwnProperty(a)) e.setAttribute(a, attr[a]);
        return e;
    }

    /** Winkel (0 = vorne, im Uhrzeigersinn) und Nähe (1 = am Auto) → Punkt im SVG. Rein, für Tests. */
    function lage(winkel, naehe) {
        var n = typeof naehe === 'number' && isFinite(naehe) ? naehe : 0.6;
        n = Math.max(0, Math.min(1, n));
        var r = 26 + (1 - n) * (RADIUS - 30);
        var rad = (Number(winkel) || 0) * Math.PI / 180;
        return { x: Math.round((MITTE + Math.sin(rad) * r) * 10) / 10, y: Math.round((MITTE - Math.cos(rad) * r) * 10) / 10 };
    }

    function kegelPfad(winkel, breite) {
        var a0 = (winkel - breite / 2) * Math.PI / 180, a1 = (winkel + breite / 2) * Math.PI / 180;
        var x0 = MITTE + Math.sin(a0) * RADIUS, y0 = MITTE - Math.cos(a0) * RADIUS;
        var x1 = MITTE + Math.sin(a1) * RADIUS, y1 = MITTE - Math.cos(a1) * RADIUS;
        return 'M' + MITTE + ' ' + MITTE + ' L' + x0.toFixed(1) + ' ' + y0.toFixed(1)
            + ' A' + RADIUS + ' ' + RADIUS + ' 0 0 1 ' + x1.toFixed(1) + ' ' + y1.toFixed(1) + ' Z';
    }

    function artText(a) {
        if (a === 'person') return t('p4_waechter.art_person', 'Person');
        if (a === 'tier') return t('p4_waechter.art_tier', 'Tier');
        if (a === 'fahrzeug' || a === 'rad') return t('p4_waechter.art_fahrzeug', 'Fahrzeug');
        return t('p4_waechter.art_anderes', 'Anderes');
    }

    function uhr(ms) {
        var d = new Date(ms), h = d.getHours(), m = d.getMinutes();
        return (h < 10 ? '0' : '') + h + ':' + (m < 10 ? '0' : '') + m;
    }

    function zeichnen(svg, d) {
        while (svg.firstChild) svg.removeChild(svg.firstChild);
        var ringe = [RADIUS, RADIUS * 0.66, RADIUS * 0.33];
        for (var i = 0; i < ringe.length; i++) {
            svg.appendChild(sv('circle', { cx: MITTE, cy: MITTE, r: ringe[i].toFixed(1), fill: 'none',
                stroke: 'rgba(255,255,255,.14)', 'stroke-width': 1 }));
        }
        if (d && d.kegel && typeof d.kegel.winkel === 'number') {
            svg.appendChild(sv('path', { d: kegelPfad(d.kegel.winkel, d.kegel.breite || 90),
                fill: 'rgba(79,195,247,.16)', stroke: 'none' }));
        }
        svg.appendChild(sv('rect', { x: MITTE - 13, y: MITTE - 24, width: 26, height: 48, rx: 10,
            fill: 'rgba(255,255,255,.18)', stroke: 'rgba(255,255,255,.35)' }));
        var marken = [['p4_waechter.vorne', 'vorne', MITTE, 14, 'middle'], ['p4_waechter.hinten', 'hinten', MITTE, GROESSE - 6, 'middle'],
            ['p4_waechter.links', 'links', 2, MITTE + 4, 'start'], ['p4_waechter.rechts', 'rechts', GROESSE - 2, MITTE + 4, 'end']];
        for (var m = 0; m < marken.length; m++) {
            var tx = sv('text', { x: marken[m][2], y: marken[m][3], 'text-anchor': marken[m][4], 'font-size': 10,
                fill: 'rgba(255,255,255,.55)' });
            tx.textContent = t(marken[m][0], marken[m][1]).toUpperCase();
            svg.appendChild(tx);
        }
        var p = (d && d.punkte) || [];
        for (var j = p.length - 1; j >= 0; j--) {   // älteste zuerst, neueste oben
            var q = p[j], l = lage(q.winkel, q.naehe);
            var c = sv('circle', { cx: l.x, cy: l.y, r: j === 0 ? 6 : 4.5, fill: FARBEN[q.art] || '#bdbdbd',
                'fill-opacity': j === 0 ? 1 : 0.8 });
            var ti = sv('title', {});
            ti.textContent = artText(q.art) + ' · ' + uhr(q.zeit);
            c.appendChild(ti);
            svg.appendChild(c);
        }
    }

    function laden() {
        if (!wurzel) return;
        fetch('/api/waechter/radar?stunden=' + stunden, { cache: 'no-store' }).then(function (r) {
            return r.ok ? r.json() : null;
        }).then(function (d) {
            var leer = !d || !d.punkte || !d.punkte.length;
            zeichnen(wurzel.querySelector('svg'), d);
            var info = wurzel.querySelector('.p4-info');
            info.textContent = leer ? t('p4_waechter.leer', 'Keine Erkennungen in diesem Zeitraum.')
                : t('p4_waechter.anzahl', '{n} Erkennungen, zuletzt {zeit}', { n: d.punkte.length, zeit: uhr(d.punkte[0].zeit) });
        }).catch(function () {
            zeichnen(wurzel.querySelector('svg'), null);
            wurzel.querySelector('.p4-info').textContent = t('p4_waechter.fehler', 'Radar gerade nicht erreichbar.');
        });
    }

    function statusText(s) {
        if (s === 'geschuetzt') return t('p4_waechter.m_geschuetzt', 'geschützt');
        if (s === 'kein_clip') return t('p4_waechter.m_kein_clip', 'keine Aufnahme zu diesem Zeitpunkt');
        return t('p4_waechter.m_wartet', 'wird gesichert …');
    }

    function momenteLaden() {
        fetch('/api/waechter/moment', { cache: 'no-store' }).then(function (r) { return r.ok ? r.json() : null; })
            .then(function (d) {
                var ul = wurzel.querySelector('.p4-momente');
                while (ul.firstChild) ul.removeChild(ul.firstChild);
                var l = (d && d.momente) || [];
                for (var i = 0; i < l.length && i < 3; i++) {
                    ul.appendChild(el('li', null, uhr(l[i].zeit) + ' – ' + statusText(l[i].status)));
                }
            }).catch(function () { });
    }

    function markieren(knopf) {
        knopf.disabled = true;
        var st = wurzel.querySelector('.p4-mstatus');
        fetch('/api/waechter/moment', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: '{}' })
            .then(function (r) { return r.json().then(function (j) { return { code: r.status, j: j }; }); })
            .then(function (x) {
                if (x.j && x.j.ok) {
                    st.textContent = x.j.status === 'aufnahme'
                        ? t('p4_waechter.m_aufnahme', 'Gemerkt – ein Clip von 20 s davor bis 10 s danach wird gesichert.')
                        : t('p4_waechter.m_gemerkt', 'Gemerkt – die Aufnahme zu diesem Zeitpunkt wird geschützt.');
                } else if (x.j && x.j.fehler === 'ratenlimit') {
                    st.textContent = t('p4_waechter.m_limit', 'Gerade schon mehrmals markiert. Bitte kurz warten.');
                } else {
                    st.textContent = t('p4_waechter.m_fehler', 'Markieren hat nicht geklappt.');
                }
                momenteLaden();
            }).catch(function () {
                st.textContent = t('p4_waechter.m_fehler', 'Markieren hat nicht geklappt.');
            }).then(function () {
                setTimeout(function () { knopf.disabled = false; }, 3000);
            });
    }

    function bauen(ziel) {
        wurzel = ziel;
        ziel.appendChild(el('h2', null, t('p4_waechter.titel', 'Radar')));
        var chips = el('div', { 'class': 'actions' });
        [[1, t('p4_waechter.h1', '1 Std.')], [24, t('p4_waechter.h24', '24 Std.')], [72, t('p4_waechter.h72', '3 Tage')]]
            .forEach(function (x) {
                var b = el('button', { type: 'button', 'class': 'gbtn small' + (x[0] === stunden ? ' lime' : '') }, x[1]);
                b.addEventListener('click', function () {
                    stunden = x[0];
                    var alle = chips.querySelectorAll('button');
                    for (var i = 0; i < alle.length; i++) alle[i].className = 'gbtn small';
                    b.className = 'gbtn small lime';
                    laden();
                });
                chips.appendChild(b);
            });
        ziel.appendChild(chips);
        var svg = sv('svg', { viewBox: '0 0 ' + GROESSE + ' ' + GROESSE, width: '100%', role: 'img',
            'aria-label': t('p4_waechter.titel', 'Radar') });
        svg.setAttribute('style', 'max-width:320px;display:block;margin:10px auto');
        ziel.appendChild(svg);
        var leg = el('div', { 'class': 'sub', style: 'text-align:center' });
        ['person', 'tier', 'fahrzeug'].forEach(function (a) {
            var s = el('span', { style: 'margin:0 8px;white-space:nowrap' });
            s.appendChild(el('span', { style: 'display:inline-block;width:9px;height:9px;border-radius:50%;margin-right:5px;background:' + FARBEN[a] }));
            s.appendChild(document.createTextNode(artText(a)));
            leg.appendChild(s);
        });
        ziel.appendChild(leg);
        ziel.appendChild(el('p', { 'class': 'sub p4-info' }, ' '));
        ziel.appendChild(el('p', { 'class': 'note' }, t('p4_waechter.hinweis',
            'Die Richtung ist aus dem Kamerabild geschätzt (welche Kamera, wo im Bild). Keine genaue Position, keine Entfernung in Metern.')));
        var akt = el('div', { 'class': 'actions' });
        var knopf = el('button', { type: 'button', 'class': 'gbtn lime' }, t('p4_waechter.markieren', 'Moment markieren'));
        knopf.addEventListener('click', function () { markieren(knopf); });
        akt.appendChild(knopf);
        ziel.appendChild(akt);
        ziel.appendChild(el('p', { 'class': 'sub p4-mstatus' }, t('p4_waechter.m_lead',
            'Sichert die Aufnahme dieses Augenblicks, damit sie nicht automatisch gelöscht wird.')));
        ziel.appendChild(el('ul', { 'class': 'sub p4-momente', style: 'margin:4px 0 0;padding-left:18px' }));
        laden();
        momenteLaden();
        setInterval(function () { if (document.hidden || window.pnPausiert) return; laden(); }, 30000);
    }

    window.PanoptesWaechterRadar = { lage: lage, kegelPfad: kegelPfad };

    function start() {
        var z = document.getElementById('wRadar');
        if (z) bauen(z);
    }
    if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', start);
    else start();
})();
