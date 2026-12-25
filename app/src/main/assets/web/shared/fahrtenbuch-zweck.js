/*
 * 0.1.43.51 Fahrtenbuch mit Zweck (Kern: trips/FahrtenbuchApi.java).
 *
 *   FahrtenbuchZweck.zeigen(trip, nochAktuell)  Kasten in der Fahrt-Ansicht: privat/dienstlich, Zweck, Start und Ziel
 *   FahrtenbuchZweck.karte(el)                  Karte „Fahrtenbuch mit Zweck“: offene Fahrten, Lücken, Summen, Datei
 *
 * Start und Ziel erscheinen nur, wenn der Schalter an ist (ab Werk aus). Freitext kommt nur über textContent/value in die
 * Seite. ES2017 ohne spätere Syntax (WebView 74).
 */
(function () {
    'use strict';

    function t(k, v, d) {
        var s = window.BYD && BYD.i18n ? BYD.i18n.t('fahrtenbuch_zweck.' + k, v) : null;
        return s && s !== 'fahrtenbuch_zweck.' + k ? s : d;
    }

    function sprache() {
        return window.BYD && BYD.i18n && BYD.i18n.getLang ? BYD.i18n.getLang() : 'de';
    }

    function el(tag, stil, text) {
        var e = document.createElement(tag);
        if (stil) e.style.cssText = stil;
        if (text !== undefined && text !== null) e.textContent = text;
        return e;
    }

    function knopf(text, haupt, tun) {
        var b = el('button', 'min-height:48px;font-size:16px;margin:0 8px 8px 0;', text);
        b.type = 'button';
        b.className = haupt ? 'btn btn-primary' : 'btn';
        b.onclick = tun;
        return b;
    }

    function feld(name, wert, max) {
        var l = el('label', 'display:block;margin-top:10px;font-size:15px;color:var(--text-secondary);', name);
        var i = el('input', 'display:block;width:100%;box-sizing:border-box;margin-top:4px;font-size:16px;padding:10px;min-height:48px;'
            + 'border-radius:10px;border:1px solid var(--border-color,#333);background:var(--bg-elevated,transparent);color:var(--text-primary);');
        i.type = 'text';
        i.maxLength = max;
        i.value = wert || '';
        l.appendChild(i);
        return { zeile: l, ein: i };
    }

    function zahl(v, n) {
        try { return Number(v).toLocaleString(sprache(), { minimumFractionDigits: n, maximumFractionDigits: n }); } catch (e) { return Number(v).toFixed(n); }
    }

    function zeit(ms, mitJahr) {
        return new Date(ms).toLocaleString(sprache(), mitJahr
            ? { day: '2-digit', month: '2-digit', year: 'numeric', hour: '2-digit', minute: '2-digit' }
            : { weekday: 'short', day: '2-digit', month: '2-digit', hour: '2-digit', minute: '2-digit' });
    }

    async function hole(pfad, body) {
        var r = await fetch(pfad, body === undefined ? { cache: 'no-store' }
            : { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body) });
        var j = await r.json();
        if (!r.ok || !j.ok) throw new Error('status ' + r.status);
        return j;
    }

    function meldung(gut) {
        var s = gut ? t('gespeichert', null, 'Gespeichert') : t('fehler', null, 'Nicht gespeichert. Bitte noch einmal versuchen.');
        if (window.BYD && BYD.utils && BYD.utils.toast) BYD.utils.toast(s, gut ? 'success' : 'error');
    }

    function artName(a) {
        return a === 'dienstlich' ? t('dienstlich', null, 'Dienstlich') : a === 'privat' ? t('privat', null, 'Privat') : '–';
    }

    // ------------------------------------------------------------------ Fahrt-Ansicht

    var lauf = 0, karteNeu = null;

    function leeren() {
        lauf++;
        var k = document.getElementById('detailZweck');
        if (k) k.textContent = '';
    }

    async function zeigen(trip, nochAktuell) {
        leeren();
        var mein = lauf, id = Number(trip && trip.id), detail = document.getElementById('tripDetail');
        if (!detail || !(id > 0)) return;
        var k = document.getElementById('detailZweck');
        if (!k) {
            k = el('div', 'margin-top:16px;');
            k.id = 'detailZweck';
            k.className = 'detail-section';
            detail.appendChild(k);
        }
        var d;
        try { d = await hole('/api/trips/' + id + '/zweck'); } catch (e) { return; }
        if (mein !== lauf || (typeof nochAktuell === 'function' && !nochAktuell())) return;
        zeichneFahrt(k, id, d, mein);
    }

    function zeichneFahrt(k, id, d, mein) {
        var a = d.angaben;
        async function sende(was) {
            try {
                var n = await hole('/api/trips/' + id + '/zweck', was);
                if (mein === lauf) zeichneFahrt(k, id, n, mein);
                meldung(true);
                if (karteNeu) karteNeu();
            } catch (e) { meldung(false); }
        }
        k.textContent = '';
        k.appendChild(el('div', 'font-size:15px;font-weight:600;color:var(--text-primary);margin-bottom:8px;', t('frage', null, 'Privat oder dienstlich?')));
        var zeile = el('div');
        ['privat', 'dienstlich'].forEach(function (art) {
            var an = a.art === art;
            var b = knopf(artName(art), an, function () { sende({ art: an ? '' : art }); });
            b.setAttribute('aria-pressed', an ? 'true' : 'false');
            zeile.appendChild(b);
        });
        k.appendChild(zeile);
        if (a.art === 'dienstlich') {
            var zw = feld(t('zweck', null, 'Zweck der Fahrt'), a.zweck, 200), von = null, nach = null;
            k.appendChild(zw.zeile);
            var frueher = el('div', 'margin-top:8px;');
            (d.zwecke || []).forEach(function (z) {
                if (z === a.zweck) return;
                var b = knopf(z, false, function () { zw.ein.value = z; });
                b.style.maxWidth = '100%';
                b.style.overflowWrap = 'anywhere';
                frueher.appendChild(b);
            });
            k.appendChild(frueher);
            if (d.orte) {
                von = feld(t('von', null, 'Start'), a.von || d.vorschlagVon, 120);
                nach = feld(t('nach', null, 'Ziel'), a.nach || d.vorschlagNach, 120);
                k.appendChild(von.zeile);
                k.appendChild(nach.zeile);
            }
            var s = knopf(t('speichern', null, 'Speichern'), true, function () {
                var was = { zweck: zw.ein.value };
                if (von) { was.von = von.ein.value; was.nach = nach.ein.value; }
                sende(was);
            });
            s.style.marginTop = '12px';
            k.appendChild(s);
        }
        if (d.protokoll && d.protokoll.length) k.appendChild(protokoll(d.protokoll));
        if (d.gpx) {
            var g = knopf(t('gpx', null, 'Strecke als GPX speichern'), false, function () { window.location.href = '/api/trips/' + id + '/gpx'; });
            g.style.marginTop = '12px';
            k.appendChild(g);
            k.appendChild(el('p', 'font-size:14px;color:var(--text-secondary);margin:0;', t('gpx_hinweis', null,
                'Die Datei zeigt genau, wo du gefahren bist. Gib sie nur weiter, wenn du das willst.')));
        }
    }

    function protokoll(l) {
        var x = el('details', 'margin-top:8px;font-size:14px;color:var(--text-secondary);');
        x.appendChild(el('summary', 'min-height:44px;line-height:44px;cursor:pointer;', t('aenderungen', null, 'Änderungen')));
        var namen = { art: t('art', null, 'Art'), zweck: t('zweck', null, 'Zweck der Fahrt'), von: t('von', null, 'Start'), nach: t('nach', null, 'Ziel') };
        l.forEach(function (p) {
            var w = p.feld === 'art' ? artName : function (s) { return s || '–'; };
            x.appendChild(el('div', 'padding:4px 0;overflow-wrap:anywhere;', zeit(p.zeit, true) + ' · ' + (namen[p.feld] || p.feld) + ': ' + w(p.alt) + ' → ' + w(p.neu)));
        });
        return x;
    }

    // ------------------------------------------------------------------ Karte mit Monat

    function karte(k) {
        if (!k) return;
        var h = new Date();
        var monat = h.getFullYear() + '-' + (h.getMonth() < 9 ? '0' : '') + (h.getMonth() + 1);
        var alleZeigen = false, daten = null;

        function link(format, jahr) {
            return '/api/trips/fahrtenbuch?' + (jahr ? 'jahr=' + monat.slice(0, 4) : 'monat=' + monat) + '&format=' + format
                + '&sprache=' + sprache().slice(0, 2);
        }

        async function laden() {
            var fuer = monat;
            try {
                var d = await hole('/api/trips/zweck?monat=' + monat);
                if (fuer !== monat) return;
                daten = d;
            } catch (e) { daten = null; }
            zeichne();
        }

        async function setze(id, art) {
            try {
                await hole('/api/trips/' + id + '/zweck', { art: art });
                if (art === 'dienstlich' && window.TRIPS && TRIPS.showDetail) TRIPS.showDetail(id);   // Zweck gleich eintragen
            } catch (e) { meldung(false); }
            laden();
        }

        async function einstellung(was) {
            try {
                await hole('/api/trips/zweck/einstellungen', was);
                meldung(true);
            } catch (e) { meldung(false); }
            laden();
        }

        function summenZeile(name, wert) {
            var z = el('div', 'display:flex;justify-content:space-between;padding:6px 0;font-size:16px;border-top:1px solid var(--border-subtle,#333);');
            z.appendChild(el('span', 'color:var(--text-secondary);', name));
            z.appendChild(el('span', 'font-weight:600;margin-left:12px;text-align:right;', wert));
            return z;
        }

        function zeichne() {
            k.textContent = '';
            var l = el('label', 'display:block;font-size:16px;margin-bottom:12px;', t('monat', null, 'Monat') + ' ');
            var m = el('input', 'font-size:16px;padding:8px;min-height:44px;margin-left:8px;');
            m.type = 'month';
            m.value = monat;
            m.onchange = function () { if (m.value) { monat = m.value; alleZeigen = false; laden(); } };
            l.appendChild(m);
            k.appendChild(l);
            if (!daten) {
                k.appendChild(el('p', 'font-size:15px;color:var(--text-secondary);', t('nicht_da', null, 'Das Fahrtenbuch lässt sich gerade nicht laden.')));
                return;
            }
            var s = daten.summe, e = daten.einstellung;
            k.appendChild(summenZeile(t('dienstlich', null, 'Dienstlich'), zahl(s.dienstlich, 1) + ' km'));
            k.appendChild(summenZeile(t('privat', null, 'Privat'), zahl(s.privat, 1) + ' km'));
            k.appendChild(summenZeile(t('offen', null, 'Noch offen'), zahl(s.offen, 1) + ' km'));
            if (s.luecke > 0) k.appendChild(summenZeile(t('luecke', null, 'Nicht aufgezeichnet'), zahl(s.luecke, 1) + ' km'));
            k.appendChild(summenZeile(t('geld', { satz: zahl(e.satz, 2) + ' ' + e.waehrung }, 'Kilometergeld (' + zahl(e.satz, 2) + ' ' + e.waehrung + ' je km)'),
                zahl(s.geld, 2) + ' ' + e.waehrung));

            var offen = daten.fahrten.filter(function (f) { return !f.angaben.art; });
            if (offen.length) {
                k.appendChild(el('div', 'font-size:16px;font-weight:600;margin:16px 0 4px;', t('offene', { n: offen.length }, 'Noch offene Fahrten: ' + offen.length)));
                offen.slice(0, alleZeigen ? offen.length : 5).forEach(function (f) {
                    var z = el('div', 'padding:10px 0 2px;border-top:1px solid var(--border-subtle,#333);');
                    z.appendChild(el('div', 'font-size:16px;margin-bottom:8px;', zeit(f.start) + ' · ' + zahl(f.km, 1) + ' km'));
                    z.appendChild(knopf(t('privat', null, 'Privat'), false, function () { setze(f.id, 'privat'); }));
                    z.appendChild(knopf(t('dienstlich', null, 'Dienstlich'), false, function () { setze(f.id, 'dienstlich'); }));
                    k.appendChild(z);
                });
                if (!alleZeigen && offen.length > 5) k.appendChild(knopf(t('alle', null, 'Alle zeigen'), false, function () { alleZeigen = true; zeichne(); }));
            }

            if (daten.luecken.length) {
                k.appendChild(el('div', 'font-size:16px;font-weight:600;margin:16px 0 4px;', t('luecken', null, 'Nicht aufgezeichnete Kilometer')));
                k.appendChild(el('p', 'font-size:14px;color:var(--text-secondary);margin:0 0 6px;', t('luecken_warum', null,
                    'Der Kilometerstand ist weitergelaufen. Panoptes lief da nicht, oder die Fahrt wurde gelöscht.')));
                daten.luecken.forEach(function (x) {
                    k.appendChild(el('div', 'font-size:15px;padding:4px 0;', zahl(x.km, 1) + ' km · ' + zeit(x.von) + ' – ' + zeit(x.bis)));
                });
            }

            var datei = el('div', 'margin-top:16px;');
            datei.appendChild(knopf(t('tabelle', null, 'Als Tabelle speichern'), true, function () { window.location.href = link('csv'); }));
            datei.appendChild(knopf(t('drucken', null, 'Drucken / PDF'), false, function () { window.open(link('druck'), '_blank'); }));
            datei.appendChild(knopf(t('jahr', { jahr: monat.slice(0, 4) }, 'Ganzes Jahr ' + monat.slice(0, 4)), false, function () { window.location.href = link('csv', true); }));
            datei.appendChild(knopf(t('protokoll', null, 'Änderungen speichern'), false, function () { window.location.href = link('protokoll', true); }));
            k.appendChild(datei);
            k.appendChild(einstellungen(e));
        }

        function einstellungen(e) {
            var x = el('details', 'margin-top:8px;font-size:15px;');
            x.appendChild(el('summary', 'min-height:48px;line-height:48px;cursor:pointer;', t('einstellungen', null, 'Kilometergeld und Orte einstellen')));
            var satz = feld(t('satz', null, 'Kilometergeld je km'), String(e.satz), 8), w = feld(t('waehrung', null, 'Währung'), e.waehrung, 8);
            satz.ein.inputMode = 'decimal';
            x.appendChild(satz.zeile);
            x.appendChild(w.zeile);
            x.appendChild(el('p', 'font-size:14px;color:var(--text-secondary);', t('satz_hinweis', null,
                'Vorgabe 0,50 € wie in Österreich (dort höchstens 30.000 km im Jahr). Trag ein, was bei dir gilt.')));
            var s = knopf(t('speichern', null, 'Speichern'), true, function () {
                einstellung({ satz: Number(satz.ein.value.replace(',', '.')), waehrung: w.ein.value });
            });
            x.appendChild(s);
            var l = el('label', 'display:flex;align-items:center;min-height:48px;margin-top:8px;font-size:16px;');
            var c = el('input', 'width:24px;height:24px;margin-right:12px;flex:none;');
            c.type = 'checkbox';
            c.checked = e.orte;
            c.onchange = function () { einstellung({ orte: c.checked }); };
            l.appendChild(c);
            l.appendChild(el('span', '', t('orte', null, 'Start und Ziel bei dienstlichen Fahrten eintragen')));
            x.appendChild(l);
            x.appendChild(el('p', 'font-size:14px;color:var(--text-secondary);', t('orte_hinweis', null,
                'Orte stehen nur im Auto und in deiner Datei, nie in der Sicherung.')));
            x.appendChild(knopf(t('orte_loeschen', null, 'Eingetragene Orte löschen'), false, async function () {
                if (!window.confirm(t('orte_loeschen_frage', null, 'Alle eingetragenen Orte aus dem Fahrtenbuch löschen?'))) return;
                try { await hole('/api/trips/zweck/orte-loeschen', {}); meldung(true); } catch (err) { meldung(false); }
            }));
            return x;
        }

        karteNeu = laden;
        laden();
    }

    window.FahrtenbuchZweck = { zeigen: zeigen, leeren: leeren, karte: karte };
})();
