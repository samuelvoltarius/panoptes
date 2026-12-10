/**
 * Panoptes – „Geplant gegen tatsächlich“ (0.1.43.44, PlanIst).
 *
 *   PanoptesPlanIst.detail(box, s) → kurze Karte in der Ladungs-Ansicht, nur wenn s.planIst da ist
 *
 * s.planIst kommt vom Auto (/api/charging/{id}): Die Ladung passt zu einem Ladestopp der angenommenen
 * Planer-Route (gleiche Säule oder höchstens 150 m entfernt). Ohne Zuordnung bleibt die Karte unsichtbar.
 * Keine Koordinaten, nur Werte. ES5 (WebView 74).
 */
(function () {
    'use strict';

    var DE = {
        titel: 'Geplant gegen tatsächlich',
        geplant: 'Geplant',
        ist: 'Tatsächlich',
        per_id: 'Ladestopp {nr} der Planer-Route · gleiche Säule',
        per_naehe: 'Ladestopp {nr} der Planer-Route · {m} m entfernt'
    };

    function T(k, vars) {
        var key = 'laden.planist.' + k, s = null;
        try { if (window.BYD && BYD.i18n && BYD.i18n.t) { var v = BYD.i18n.t(key, vars); if (v && v !== key) s = v; } } catch (e) {}
        s = s || DE[k] || k;
        if (vars) for (var n in vars) if (vars.hasOwnProperty(n)) s = s.split('{' + n + '}').join(vars[n]);
        return s;
    }
    function lang() { return (window.BYD && BYD.i18n && BYD.i18n.getLang && BYD.i18n.getLang()) || 'de'; }
    function zahl(v, d) {
        try { return Number(v).toLocaleString(lang(), { minimumFractionDigits: d, maximumFractionDigits: d }); }
        catch (e) { return Number(v).toFixed(d); }
    }
    function da(v) { return v != null && v !== '' && isFinite(Number(v)); }
    function el(tag, cls, txt) { var e = document.createElement(tag); if (cls) e.className = cls; if (txt != null) e.textContent = txt; return e; }

    /** „18,4 kWh · 25 min · 9,80 € · 24 → 70 %“; fehlende Werte fallen weg. */
    function zeile(w) {
        var t = [];
        if (!w) return '';
        if (da(w.kwh)) t.push(zahl(w.kwh, 1) + ' kWh');
        if (da(w.dauerMin)) t.push(Math.round(Number(w.dauerMin)) + ' min');
        if (da(w.preis)) {
            var c = w.waehrung || 'EUR';
            t.push(zahl(w.preis, 2) + (c === 'EUR' ? ' €' : ' ' + c));
        }
        if (da(w.socAn) && da(w.socAb)) t.push(Math.round(Number(w.socAn)) + ' → ' + Math.round(Number(w.socAb)) + ' %');
        return t.join(' · ');
    }

    function detail(box, s) {
        if (!box) return;
        box.innerHTML = '';
        var p = s && s.planIst;
        if (!p || s.inProgress || !p.geplant) { box.style.display = 'none'; return; }
        var g = zeile(p.geplant), i = zeile(p.ist);
        if (!g && !i) { box.style.display = 'none'; return; }
        box.style.display = '';
        box.appendChild(el('div', 'ch-detail-kicker', T('titel')));
        var z1 = el('div', 'ch-detail-value', T('geplant') + ': ' + (g || '--'));
        z1.style.fontSize = '15px';
        box.appendChild(z1);
        var z2 = el('div', 'ch-detail-value', T('ist') + ': ' + (i || '--'));
        z2.style.fontSize = '15px';
        box.appendChild(z2);
        var nr = p.stopp != null ? String(p.stopp) : '';
        var hinweis = p.art === 'id' ? T('per_id', { nr: nr })
            : T('per_naehe', { nr: nr, m: da(p.abstandM) ? String(Math.round(Number(p.abstandM))) : '–' });
        box.appendChild(el('div', 'ch-detail-caption', hinweis));
    }

    window.PanoptesPlanIst = { detail: detail, zeile: zeile, DE: DE };
})();
