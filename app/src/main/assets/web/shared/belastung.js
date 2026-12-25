/**
 * Panoptes — „So stark belasten deine Einstellungen das Auto“ (Leistung → System, 0.1.43.51).
 * Liest das Feld belastung aus GET /api/performance (monitor/Belastung.java), nur solange die Karte zu sehen ist.
 */
(function () {
    'use strict';
    var TAKT_MS = 5000;
    function el(id) { return document.getElementById(id); }
    function t(k, v) {
        var s = window.BYD && BYD.i18n ? BYD.i18n.t('performance.belastung.' + k) : '';
        if (!s || s === 'performance.belastung.' + k) s = '';
        return v == null ? s : s.replace('{n}', v);
    }
    function zeile(p) {
        var r = document.createElement('div'), l = document.createElement('span'), w = document.createElement('strong');
        r.className = 'bel-zeile';
        l.textContent = t('p_' + p.id) + ' · ' + t(p.wann);
        w.className = 'bel-' + p.stufe;
        w.textContent = t(p.stufe);
        r.appendChild(l);
        r.appendChild(w);
        return r;
    }
    function zeige(b) {
        if (!b || !b.posten) return;
        var gemessen = typeof b.anteil === 'number';
        el('belStufe').textContent = gemessen ? t(b.stufe) : '–';
        el('belStufe').className = 'metric-value' + (gemessen ? ' bel-' + b.stufe : '');
        el('belText').textContent = gemessen ? t('gemessen', String(b.anteil).replace('.', ',')) : t('misst');
        var liste = el('belListe');
        liste.innerHTML = '';
        b.posten.forEach(function (p) { if (t('p_' + p.id)) liste.appendChild(zeile(p)); });
        if (!liste.firstChild) liste.textContent = t('nichts');
    }
    function laden() {
        var k = el('belastungKarte');
        if (!k || k.hidden || document.hidden) return;
        fetch('/api/performance', { cache: 'no-store' }).then(function (r) { return r.json(); })
            .then(function (d) { zeige(d && d.belastung); }).catch(function () { });
    }
    window.PanoptesBelastung = { zeige: zeige };
    document.addEventListener('DOMContentLoaded', function () {
        laden();
        setInterval(laden, TAKT_MS);
    });
})();
