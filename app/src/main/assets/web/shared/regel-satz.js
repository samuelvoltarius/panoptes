/*
 * Rundgang U-13 (08.12.2026): Regel als ganzer Satz.
 * „Werktags um 7:15 Uhr: Klimaanlage an, 22 °C, 15 Minuten.“ statt „und wenn Zeit ist gleich 07:15 UND (Tag …)“.
 *
 * Rein rechnend, ohne DOM: PanoptesRegelSatz.satz(regel, schema, hilfe) gibt fertiges HTML (alles maskiert) oder ''.
 *   hilfe.t(schluessel, deutsch, werte)  Text aus web/i18n (Schlüssel unter automation.*), sonst die deutsche Vorlage
 *   hilfe.wert(spec, roh)                Klartext eines Werts (Schema-Beschriftung), NICHT maskiert
 *   hilfe.ersatz(eintrag, optionen)      bisherige lesbare Form (HTML) für Arten ohne eigene Satzvorlage
 * Unbekannte Arten fallen auf die bisherige lesbare Form zurück; die technische Form bleibt im Aufklapper „Erweitert“.
 * ES5, keine Pfeilfunktionen.
 */
(function (root) {
    'use strict';

    var TAGE = ['monday', 'tuesday', 'wednesday', 'thursday', 'friday', 'saturday', 'sunday'];
    var LUECKE = '\u0001';

    function esc(v) {
        return String(v == null ? '' : v)
            .replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;')
            .replace(/"/g, '&quot;').replace(/'/g, '&#39;');
    }

    function finde(liste, id) {
        if (!liste) return null;
        for (var i = 0; i < liste.length; i++) if (liste[i] && liste[i].id === id) return liste[i];
        return null;
    }

    function zahl(v) {
        if (v === null || v === undefined || v === '') return null;
        var n = Number(v);
        return isNaN(n) ? null : n;
    }

    function uhrzeit(minuten) {
        var h = Math.floor(minuten / 60), m = minuten % 60;
        return h + ':' + (m < 10 ? '0' : '') + m;
    }

    // Liste „A, B und C“.
    function liste(teile, und) {
        if (teile.length <= 1) return teile.join('');
        return teile.slice(0, teile.length - 1).join(', ') + ' ' + und + ' ' + teile[teile.length - 1];
    }

    function erstGross(html) {
        var m = /^((?:<[^>]*>)*)([a-zäöüàâçéèêëîïôûù])/.exec(html);
        if (!m) return html;
        return m[1] + m[2].toUpperCase() + html.substring(m[0].length);
    }

    function Satz(regel, schema, hilfe) {
        this.r = regel || {};
        this.s = schema || [];
        this.h = hilfe;
    }

    Satz.prototype.t = function (k, de, werte) {
        return String(this.h.t('automation.' + k, de, werte));
    };

    // HTML-Vorlage mit einer Lücke, in die schon fertiges HTML kommt.
    Satz.prototype.mitHtml = function (k, de, name, html) {
        var w = {};
        w[name] = LUECKE;
        return esc(this.t(k, de, w)).replace(LUECKE, html);
    };

    Satz.prototype.wert = function (spec, roh) {
        var w = this.h.wert(spec, roh);
        return w == null ? '' : String(w);
    };

    // Variable eines Eintrags als Klartext (Schema-Beschriftung), ohne Maskierung.
    Satz.prototype.variable = function (opt, eintrag, id) {
        var spec = finde(opt && opt.variables, id);
        var roh = eintrag && eintrag.variables ? eintrag.variables[id] : undefined;
        if (roh === undefined || roh === null || roh === '') return '';
        return spec ? this.wert(spec, roh) : String(roh);
    };

    Satz.prototype.ersatz = function (eintrag, optionen) {
        var h = this.h.ersatz(eintrag, optionen || []);
        return String(h == null ? '' : h).replace(/^\s+|\s+$/g, '');
    };

    // ── Bedingungen ───────────────────────────────────────────────────────
    Satz.prototype.bedingung = function (c, optionen) {
        var typ = c.type, cmp = c.comparator, v = c.value, n = zahl(v), x = null;
        if (typ === 'power' && cmp === 'eq' && (v === 'on' || v === 'off')) {
            return esc(v === 'on' ? this.t('satz_auto_an', 'das Auto an ist') : this.t('satz_auto_aus', 'das Auto aus ist'));
        }
        if (typ === 'lock' && cmp === 'eq' && (v === 'locked' || v === 'unlocked')) {
            return esc(v === 'locked' ? this.t('satz_zugesperrt', 'das Auto zugesperrt ist')
                : this.t('satz_aufgesperrt', 'das Auto aufgesperrt ist'));
        }
        if (typ === 'chargingState' && cmp === 'eq' && (v === 'on' || v === 'off')) {
            return esc(v === 'on' ? this.t('satz_laedt', 'das Auto lädt') : this.t('satz_laedt_nicht', 'das Auto nicht lädt'));
        }
        if ((typ === 'outsideTemp' || typ === 'temperature') && n !== null) {
            var aussen = typ === 'outsideTemp';
            var wo = aussen ? 'draussen' : 'innen', deWo = aussen ? 'draußen' : 'innen';
            if (cmp === 'lt') x = this.t('satz_' + wo + '_lt', 'es ' + deWo + ' kälter als {n} °C ist', { n: n });
            else if (cmp === 'gt') x = this.t('satz_' + wo + '_gt', 'es ' + deWo + ' wärmer als {n} °C ist', { n: n });
            else if (cmp === 'lte') x = this.t('satz_' + wo + '_lte', 'es ' + deWo + ' höchstens {n} °C hat', { n: n });
            else if (cmp === 'gte') x = this.t('satz_' + wo + '_gte', 'es ' + deWo + ' mindestens {n} °C hat', { n: n });
            if (x) return esc(x);
        }
        return this.ersatz(c, optionen);
    };

    // Zeit-Bedingung → „um 7:15 Uhr“; null, wenn keine passende Vorlage.
    Satz.prototype.zeit = function (c) {
        var n = zahl(c.value);
        if (c.type !== 'time' || n === null) return null;
        var z = { zeit: uhrzeit(n) };
        if (c.comparator === 'eq') return this.t('satz_um', 'um {zeit} Uhr', z);
        if (c.comparator === 'gte') return this.t('satz_ab', 'ab {zeit} Uhr', z);
        if (c.comparator === 'gt') return this.t('satz_nach_zeit', 'nach {zeit} Uhr', z);
        if (c.comparator === 'lte') return this.t('satz_bis', 'bis {zeit} Uhr', z);
        if (c.comparator === 'lt') return this.t('satz_vor', 'vor {zeit} Uhr', z);
        return null;
    };

    // Wochentage → „werktags“, „am Wochenende“, „täglich“, „am Montag und Mittwoch“.
    Satz.prototype.tage = function (ids, optionen) {
        var an = {}, i, n = 0;
        for (i = 0; i < ids.length; i++) if (!an[ids[i]]) { an[ids[i]] = true; n++; }
        if (n === 7) return this.t('satz_taeglich', 'täglich');
        if (n === 5 && an.monday && an.tuesday && an.wednesday && an.thursday && an.friday) {
            return this.t('satz_werktags', 'werktags');
        }
        if (n === 2 && an.saturday && an.sunday) return this.t('satz_wochenende', 'am Wochenende');
        var opt = finde(optionen, 'day'), spec = opt ? opt.value : null, namen = [];
        for (i = 0; i < TAGE.length; i++) if (an[TAGE[i]]) namen.push(spec ? this.wert(spec, TAGE[i]) : TAGE[i]);
        return this.t('satz_am_tag', 'am {tage}', { tage: liste(namen, this.t('satz_und', 'und')) });
    };

    function nurTage(conds) {
        if (!conds || !conds.length) return null;
        var ids = [];
        for (var i = 0; i < conds.length; i++) {
            var c = conds[i] || {};
            if (c.type !== 'day' || c.comparator !== 'eq' || TAGE.indexOf(c.value) < 0) return null;
            ids.push(c.value);
        }
        return ids;
    }

    // ── Aktionen ──────────────────────────────────────────────────────────
    Satz.prototype.aktion = function (a, optionen) {
        var opt = finde(optionen, a.type), vars = a.variables || {}, teile;
        if (!opt) return this.ersatz(a, optionen);
        if (a.type === 'setAc' && (vars.action === 'on' || vars.action === 'off')) {
            if (vars.action === 'off') return esc(this.t('satz_klima_aus', 'Klimaanlage aus'));
            teile = [this.t('satz_klima_an', 'Klimaanlage an')];
            var grad = zahl(vars.temp);
            if (grad !== null) teile.push(this.t('satz_grad', '{n} °C', { n: grad }));
            var dauer = zahl(vars.remoteDurationMinutes);
            if (dauer !== null && dauer > 0) teile.push(this.t('satz_minuten', '{n} Minuten', { n: dauer }));
            return esc(teile.join(', '));
        }
        if (a.type === 'seat' && (vars.type === 'heat' || vars.type === 'vent') && vars.area && vars.payload) {
            var art = vars.type === 'heat' ? this.t('satz_sitzheizung', 'Sitzheizung') : this.t('satz_sitzlueftung', 'Sitzlüftung');
            var sitz = this.variable(opt, a, 'area');
            if (vars.payload === 'off') return esc(this.t('satz_sitz_aus', '{art} {sitz} aus', { art: art, sitz: sitz }));
            return esc(this.t('satz_sitz_stufe', '{art} {sitz} auf {stufe}',
                { art: art, sitz: sitz, stufe: this.variable(opt, a, 'payload').toLowerCase() }));
        }
        if (a.type === 'notification' && vars.message) {
            return esc(this.t('satz_meldung', 'Meldung „{text}“', { text: String(vars.message) }));
        }
        if (a.type === 'surveillance' && (vars.action === 'enable' || vars.action === 'disable')) {
            return esc(vars.action === 'enable' ? this.t('satz_waechter_an', 'Wächter scharf schalten')
                : this.t('satz_waechter_aus', 'Wächter ausschalten'));
        }
        return this.ersatz(a, optionen);
    };

    Satz.prototype.aktionen = function (eintraege, optionen) {
        var aus = [];
        for (var i = 0; i < (eintraege || []).length; i++) {
            var x = this.aktion(eintraege[i] || {}, optionen);
            if (x) aus.push(x);
        }
        return aus.join('; ');
    };

    // ── Ganzer Satz ───────────────────────────────────────────────────────
    Satz.prototype.bauen = function () {
        var r = this.r;
        var ausl = finde(this.s, 'triggers'), bed = finde(this.s, 'conditions');
        var akt = finde(this.s, 'actions'), sonst = finde(this.s, 'elseActions');
        if (!akt) return '';
        var bOpt = bed ? bed.options : [], aOpt = akt.options || [];
        var conds = Array.isArray(r.conditions) ? r.conditions : [];
        var gruppen = Array.isArray(r.conditionGroups) ? r.conditionGroups : [];
        var oder = String(r.conditionLogic || 'AND').toUpperCase() === 'OR';
        var wort = oder ? this.t('satz_oder', 'oder') : this.t('satz_und', 'und');
        var tagIds = null, zeitText = null, rest = [], i, j, c;

        // Tag und Uhrzeit nach vorn nur bei UND (bei ODER wäre „werktags um 7:15“ falsch).
        for (i = 0; i < conds.length; i++) {
            c = conds[i] || {};
            if (!oder && zeitText === null && this.zeit(c) !== null) { zeitText = this.zeit(c); continue; }
            if (!oder && tagIds === null && nurTage([c])) { tagIds = [c.value]; continue; }
            rest.push(this.bedingung(c, bOpt));
        }
        for (i = 0; i < gruppen.length; i++) {
            var g = gruppen[i] || {}, gc = Array.isArray(g.conditions) ? g.conditions : [];
            if (!gc.length) continue;
            var gOder = String(g.logic || 'AND').toUpperCase() === 'OR';
            var tage = nurTage(gc);
            if (tage && !oder && tagIds === null && (gOder || tage.length === 1)) { tagIds = tage; continue; }
            var gt = [];
            for (j = 0; j < gc.length; j++) gt.push(this.bedingung(gc[j] || {}, bOpt));
            var gw = gOder ? this.t('satz_oder', 'oder') : this.t('satz_und', 'und');
            rest.push(gt.length > 1 ? '(' + gt.join(' ' + esc(gw) + ' ') + ')' : gt[0]);
        }

        // Auslöser ohne Bedingung derselben Art: „sobald sich … ändert“.
        var arten = {};
        for (i = 0; i < conds.length; i++) if (conds[i]) arten[conds[i].type] = true;
        for (i = 0; i < gruppen.length; i++) {
            var gg = gruppen[i] && gruppen[i].conditions;
            for (j = 0; gg && j < gg.length; j++) if (gg[j]) arten[gg[j].type] = true;
        }
        var sobald = [], trig = Array.isArray(r.triggers) ? r.triggers : [];
        for (i = 0; i < trig.length; i++) {
            var tr = trig[i] || {};
            // Der Auslöser „Zeit“ ist nur der Minutentakt, Tag und Uhrzeit sagen die Bedingungen
            if (arten[tr.type] || tr.type === 'time') continue;
            var tx = this.ersatz(tr, ausl ? ausl.options : []);
            if (tx) sobald.push(tx);
        }

        var wann = [];
        if (tagIds) wann.push(esc(this.tage(tagIds, bOpt)));
        if (zeitText) wann.push(esc(zeitText));
        var vorn = wann.join(' ');
        if (sobald.length) {
            var sb = this.mitHtml('satz_sobald', 'sobald sich {was} ändert', 'was',
                sobald.join(' ' + esc(this.t('satz_oder', 'oder')) + ' '));
            vorn = vorn ? vorn + ', ' + sb : sb;
        }
        if (rest.length) {
            var wenn = this.mitHtml('satz_wenn', 'wenn {bedingung}', 'bedingung', rest.join(' ' + esc(wort) + ' '));
            vorn = vorn ? vorn + ', ' + wenn : wenn;
        }

        var tun = this.aktionen(r.actions, aOpt);
        if (!tun) return '';
        var warte = zahl(r.delay);
        if (warte !== null && warte > 0) {
            tun = esc(warte === 1 ? this.t('satz_nach_sekunde', 'nach 1 Sekunde')
                : this.t('satz_nach_sekunden', 'nach {n} Sekunden', { n: warte })) + ' ' + tun;
        }
        var satz = erstGross((vorn ? vorn + ': ' : '') + tun) + '.';
        var sOpt = sonst && sonst.options && sonst.options.length ? sonst.options : aOpt;
        var sonstTun = this.aktionen(r.elseActions, sOpt);
        if (sonstTun) satz += ' ' + esc(this.t('satz_sonst', 'Sonst')) + ': ' + sonstTun + '.';
        return satz.replace(/([.!?])\./g, '$1');
    };

    root.PanoptesRegelSatz = {
        satz: function (regel, schema, hilfe) {
            if (!regel || !Array.isArray(schema) || !schema.length || !hilfe) return '';
            try { return new Satz(regel, schema, hilfe).bauen(); } catch (e) { return ''; }
        },
        uhrzeit: uhrzeit
    };
})(typeof window !== 'undefined' ? window : this);
