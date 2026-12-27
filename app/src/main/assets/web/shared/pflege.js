/*
 * 0.1.43.51 Pflege (GET /api/pflege, POST /api/pflege/…): Wartung und Pickerl nach Datum oder Kilometern, Radsätze mit
 * Kilometern. Ab Werk leer. Freitext kommt nur über textContent/value in die Seite. ES2017 ohne spätere Syntax.
 */
(function () {
    'use strict';

    function t(k, v, d) {
        var s = window.BYD && BYD.i18n ? BYD.i18n.t('pflege.' + k, v) : null;
        return s && s !== 'pflege.' + k ? s : d;
    }

    function sprache() { return window.BYD && BYD.i18n && BYD.i18n.getLang ? BYD.i18n.getLang() : 'de'; }

    function el(tag, stil, text) {
        var e = document.createElement(tag);
        if (stil) e.style.cssText = stil;
        if (text !== undefined) e.textContent = text;
        return e;
    }

    function zahl(v) { return Number(v).toLocaleString(sprache(), { maximumFractionDigits: 0 }); }

    function tag(s) {
        var p = String(s).split('-');
        return new Date(Number(p[0]), Number(p[1]) - 1, Number(p[2])).toLocaleDateString(sprache(), { day: '2-digit', month: '2-digit', year: 'numeric' });
    }

    function knopf(text, haupt, tun) {
        var b = el('button', 'min-height:48px;font-size:16px;margin:8px 8px 0 0;', text);
        b.type = 'button';
        b.className = haupt ? 'btn btn-primary' : 'btn';
        b.onclick = tun;
        return b;
    }

    function feld(name, art, wert) {
        var l = el('label', 'display:block;margin-top:10px;font-size:15px;color:var(--text-secondary);', name);
        var i = el('input', 'display:block;width:100%;box-sizing:border-box;margin-top:4px;font-size:16px;padding:10px;min-height:48px;'
            + 'border-radius:10px;border:1px solid var(--border-color,#333);background:var(--bg-elevated,transparent);color:var(--text-primary);');
        i.type = art === 'zahl' ? 'text' : art;
        if (art === 'zahl') i.inputMode = 'numeric';
        if (art === 'text') i.maxLength = 60;
        i.value = wert || '';
        l.appendChild(i);
        return { zeile: l, ein: i };
    }

    /** Ganze Zahl aus der Eingabe, auch „12.000“; leer = 0, Unsinn = null. */
    function lies(f) {
        var s = f.ein.value.replace(/[\s.,’']/g, '');
        return s === '' ? 0 : /^\d+$/.test(s) ? Number(s) : null;
    }

    function karte(k) {
        if (!k) return;
        var daten = null, offen = null;   // offen: {art, id} des Formulars

        function toast(s, art) { if (window.BYD && BYD.utils && BYD.utils.toast) BYD.utils.toast(s, art); }

        async function hole(was, body) {
            try {
                var r = await fetch('/api/pflege' + (was ? '/' + was : ''), was ? { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body) }
                    : { cache: 'no-store' });
                var d = await r.json();
                if (d.grund === 'km_fehlt') {
                    var ein = window.prompt(t('km_fragen', null, 'Der Kilometerstand ist gerade nicht lesbar. Wie viele Kilometer stehen im Tacho?'));
                    var n = ein === null ? null : Number(String(ein).replace(/[\s.,’']/g, ''));
                    if (n > 0) { body.kmStand = n; return hole(was, body); }
                    return;
                }
                if (!r.ok || !d.ok) throw new Error('status ' + r.status);
                daten = d;
                offen = null;
                if (was) toast(t('gespeichert', null, 'Gespeichert'), 'success');
                zeichne();
            } catch (e) {
                if (was) toast(t('fehler', null, 'Nicht gespeichert. Bitte die Eingaben prüfen.'), 'error');
                else k.textContent = t('nicht_da', null, 'Die Liste lässt sich gerade nicht laden.');
            }
        }

        function karteKopf(titel, hinweis) {
            var x = el('div', 'margin-bottom:20px;');
            x.className = 'summary-card';
            x.appendChild(el('div', 'font-size:18px;font-weight:600;', titel));
            x.appendChild(el('p', 'font-size:14px;color:var(--text-secondary);margin:6px 0 10px;', hinweis));
            return x;
        }

        function formular(art, o) {
            var x = el('div', 'padding:10px 0;');
            var name = feld(t('name', null, 'Name'), 'text', o.name);
            x.appendChild(name.zeile);
            var felder = {};
            function dazu(schluessel, text, typ, wert) { felder[schluessel] = feld(text, typ, wert); x.appendChild(felder[schluessel].zeile); }
            if (art === 'eintrag') {
                dazu('datum', t('datum', null, 'Fällig am'), 'date', o.datum);
                dazu('km', t('km', null, 'Oder fällig bei Kilometerstand'), 'zahl', o.km ? String(o.km) : '');
                dazu('monate', t('monate', null, 'Danach wieder alle … Monate'), 'zahl', o.monate ? String(o.monate) : '');
                dazu('kmIntervall', t('km_intervall', null, 'Danach wieder alle … Kilometer'), 'zahl', o.kmIntervall ? String(o.kmIntervall) : '');
            } else {
                dazu('km', t('rad_km', null, 'Bisher gefahrene Kilometer'), 'zahl', o.km ? String(o.km) : '');
            }
            x.appendChild(knopf(t('speichern', null, 'Speichern'), true, function () {
                var b = { name: name.ein.value };
                if (o.id) b.id = o.id;
                for (var s in felder) {
                    var w = s === 'datum' ? felder[s].ein.value : lies(felder[s]);
                    if (w === null) { toast(t('fehler', null, 'Nicht gespeichert. Bitte die Eingaben prüfen.'), 'error'); return; }
                    if (art === 'rad' && o.id && w === o.km) continue;   // unverändert: laufende Kilometer nicht anfassen
                    b[s] = w;
                }
                hole(art, b);
            }));
            x.appendChild(knopf(t('abbrechen', null, 'Abbrechen'), false, function () { offen = null; zeichne(); }));
            if (o.id) {
                x.appendChild(knopf(t('loeschen', null, 'Löschen'), false, function () {
                    if (window.confirm(t('loeschen_frage', { name: o.name }, o.name + ' löschen?'))) hole(art === 'rad' ? 'rad-loeschen' : 'loeschen', { id: o.id });
                }));
            }
            return x;
        }

        function istOffen(art, id) { return offen && offen.art === art && offen.id === id; }

        function wann(e) {
            var l = [];
            if (e.datum) l.push(tag(e.datum));
            if (e.km) l.push(zahl(e.km) + ' km');
            if (!l.length) return t('ohne_termin', null, 'Kein Termin');
            var s = l.join(' ' + t('oder', null, 'oder') + ' ');
            if (e.restKm !== null && e.restKm > 0) s += ' · ' + t('noch_km', { km: zahl(e.restKm) }, 'noch ' + zahl(e.restKm) + ' km');
            return s;
        }

        function eintraege() {
            var x = karteKopf(t('wartung', null, 'Wartung und Pickerl'), t('wartung_hinweis', null,
                'Trag ein, was fällig wird. Panoptes erinnert dich am Handy, einmal 30 Tage oder 1.000 km vorher und einmal zum Termin.'));
            var rang = { faellig: 0, bald: 1, ok: 2, offen: 3 };
            daten.eintraege.slice().sort(function (a, b) { return rang[a.stufe] - rang[b.stufe]; }).forEach(function (e) {
                var z = el('div', 'padding:12px 0;border-top:1px solid var(--border-subtle,#333);');
                if (istOffen('eintrag', e.id)) { z.appendChild(formular('eintrag', e)); x.appendChild(z); return; }
                z.appendChild(el('div', 'font-size:17px;font-weight:600;overflow-wrap:anywhere;', e.name));
                if (e.stufe === 'faellig') z.appendChild(el('div', 'font-size:15px;font-weight:600;color:var(--status-danger,#ff6f5e);', t('faellig', null, 'Fällig')));
                if (e.stufe === 'bald') z.appendChild(el('div', 'font-size:15px;font-weight:600;color:var(--status-warning,#f59e0b);', t('bald', null, 'Bald fällig')));
                z.appendChild(el('div', 'font-size:15px;color:var(--text-secondary);', wann(e)));
                if (e.zuletztDatum) z.appendChild(el('div', 'font-size:14px;color:var(--text-muted);', t('zuletzt', { datum: tag(e.zuletztDatum) }, 'Zuletzt am ' + tag(e.zuletztDatum))
                    + (e.zuletztKm ? ' · ' + zahl(e.zuletztKm) + ' km' : '')));
                z.appendChild(knopf(t('erledigt', null, 'Erledigt'), e.stufe === 'faellig', function () { hole('erledigt', { id: e.id }); }));
                z.appendChild(knopf(t('aendern', null, 'Ändern'), false, function () { offen = { art: 'eintrag', id: e.id }; zeichne(); }));
                x.appendChild(z);
            });
            if (istOffen('eintrag', '')) {
                x.appendChild(formular('eintrag', { name: offen.name || '', monate: offen.monate || 0 }));
            } else {
                x.appendChild(el('div', 'font-size:15px;color:var(--text-secondary);margin-top:12px;', t('dazu', null, 'Hinzufügen')));
                [[t('v_pickerl', null, 'Pickerl / TÜV'), 12], [t('v_service', null, 'Service'), 12], [t('v_reifen', null, 'Reifenwechsel'), 6], [t('v_anderes', null, 'Etwas anderes'), 0]].forEach(function (v, i) {
                    x.appendChild(knopf(v[0], false, function () { offen = { art: 'eintrag', id: '', name: i === 3 ? '' : v[0], monate: v[1] }; zeichne(); }));
                });
            }
            return x;
        }

        /** 0.1.43.59: Resttage und Rest-Kilometer laut Auto; ohne sicheren Wert gibt es die Karte nicht. */
        function service() {
            var s = daten.service;
            if (!s) return null;
            var x = karteKopf(t('service_titel', null, 'Service laut Auto'), t('service_hinweis', null,
                'So viel ist es laut Auto noch bis zum nächsten Service. Was zuerst kommt, zählt.'));
            if (s.stufe === 'faellig') x.appendChild(el('div', 'font-size:15px;font-weight:600;color:var(--status-danger,#ff6f5e);', t('faellig', null, 'Fällig')));
            if (s.stufe === 'bald') x.appendChild(el('div', 'font-size:15px;font-weight:600;color:var(--status-warning,#f59e0b);', t('bald', null, 'Bald fällig')));
            if (s.restTage !== null) x.appendChild(el('div', 'font-size:17px;font-weight:600;', t('service_tage', { tage: zahl(s.restTage) }, 'Noch ' + zahl(s.restTage) + ' Tage')));
            if (s.restKm !== null) x.appendChild(el('div', 'font-size:17px;font-weight:600;', t('service_km', { km: zahl(s.restKm) }, 'Noch ' + zahl(s.restKm) + ' km')));
            var am = new Date(s.stand).toLocaleDateString(sprache(), { day: '2-digit', month: '2-digit', year: 'numeric' });
            x.appendChild(el('div', 'font-size:14px;color:var(--text-muted);margin-top:4px;', t('service_stand', { datum: am }, 'Vom Auto gelesen am ' + am)));
            var l = el('label', 'display:flex;align-items:center;gap:12px;min-height:48px;margin-top:8px;font-size:16px;');
            var c = el('input', 'width:24px;height:24px;flex:none;');
            c.type = 'checkbox';
            c.checked = daten.serviceErinnern === true;
            c.onchange = function () { hole('service', { an: c.checked }).then(function () { c.checked = daten.serviceErinnern === true; }); };
            l.appendChild(c);
            l.appendChild(el('span', '', t('service_erinnern', null, 'Am Handy erinnern')));
            x.appendChild(l);
            x.appendChild(el('div', 'font-size:14px;color:var(--text-secondary);', t('service_erinnern_hinweis', null,
                'Einmal 30 Tage oder 1.000 km vorher und einmal, wenn der Service fällig ist.')));
            return x;
        }

        function raeder() {
            var x = karteKopf(t('raeder', null, 'Räder'), t('raeder_hinweis', null,
                'Leg deine Radsätze an und tipp nach dem Wechsel auf „Montiert“. Panoptes zählt die Kilometer je Satz.'));
            daten.raeder.forEach(function (r) {
                var z = el('div', 'padding:12px 0;border-top:1px solid var(--border-subtle,#333);');
                if (istOffen('rad', r.id)) { z.appendChild(formular('rad', r)); x.appendChild(z); return; }
                z.appendChild(el('div', 'font-size:17px;font-weight:600;overflow-wrap:anywhere;', r.name));
                z.appendChild(el('div', 'font-size:15px;color:var(--text-secondary);', zahl(r.km) + ' km'
                    + (r.montiert && r.seitDatum ? ' · ' + t('seit', { datum: tag(r.seitDatum) }, 'montiert seit ' + tag(r.seitDatum)) : '')));
                if (!r.montiert) z.appendChild(knopf(t('montiert', null, 'Montiert'), true, function () { hole('rad-montieren', { id: r.id }); }));
                z.appendChild(knopf(t('aendern', null, 'Ändern'), false, function () { offen = { art: 'rad', id: r.id }; zeichne(); }));
                x.appendChild(z);
            });
            if (istOffen('rad', '')) x.appendChild(formular('rad', {}));
            else x.appendChild(knopf(t('rad_dazu', null, 'Radsatz hinzufügen'), false, function () { offen = { art: 'rad', id: '' }; zeichne(); }));
            return x;
        }

        function zeichne() {
            k.textContent = '';
            k.appendChild(el('div', 'font-size:16px;margin:4px 0 14px;', t('stand', null, 'Kilometerstand') + ': '
                + (daten.km === null ? t('unbekannt', null, 'gerade nicht lesbar') : zahl(daten.km) + ' km')));
            var s = service();
            if (s) k.appendChild(s);
            k.appendChild(eintraege());
            k.appendChild(raeder());
        }

        hole();
    }

    window.Pflege = { karte: karte };
})();
