/*
 * 0.1.43.51 Trip 1 / Trip 2 (GET|POST /api/trips/zaehler): Karte unter „Auswertung“. Zählt ab „Neu starten“, die letzte
 * Nullstellung lässt sich zurücknehmen. Unbekannte Werte stehen als „–“, nie als 0. ES2017 ohne spätere Syntax.
 */
(function () {
    'use strict';

    function t(k, v, d) {
        var s = window.BYD && BYD.i18n ? BYD.i18n.t('trip_zaehler.' + k, v) : null;
        return s && s !== 'trip_zaehler.' + k ? s : d;
    }

    function sprache() { return window.BYD && BYD.i18n && BYD.i18n.getLang ? BYD.i18n.getLang() : 'de'; }

    function el(tag, stil, text) {
        var e = document.createElement(tag);
        if (stil) e.style.cssText = stil;
        if (text !== undefined) e.textContent = text;
        return e;
    }

    function zahl(v, n) {
        if (v === null || v === undefined) return '–';
        return Number(v).toLocaleString(sprache(), { minimumFractionDigits: n, maximumFractionDigits: n });
    }

    function karte(k) {
        if (!k) return;

        async function hole(body) {
            try {
                var r = await fetch('/api/trips/zaehler', body ? { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body) }
                    : { cache: 'no-store' });
                var d = await r.json();
                if (!r.ok || !d.ok) throw new Error('status ' + r.status);
                zeichne(d);
            } catch (e) {
                if (body && window.BYD && BYD.utils && BYD.utils.toast) BYD.utils.toast(t('fehler', null, 'Das hat nicht geklappt. Bitte noch einmal versuchen.'), 'error');
                else if (!body) k.textContent = t('nicht_da', null, 'Trip 1 und Trip 2 lassen sich gerade nicht laden.');
            }
        }

        function zeile(name, wert) {
            var z = el('div', 'display:flex;justify-content:space-between;padding:6px 0;font-size:16px;border-top:1px solid var(--border-subtle,#333);');
            z.appendChild(el('span', 'color:var(--text-secondary);', name));
            z.appendChild(el('span', 'font-weight:600;margin-left:12px;text-align:right;', wert));
            return z;
        }

        function knopf(text, haupt, tun) {
            var b = el('button', 'min-height:48px;font-size:16px;margin:10px 8px 0 0;', text);
            b.type = 'button';
            b.className = haupt ? 'btn btn-primary' : 'btn';
            b.onclick = tun;
            return b;
        }

        function zeichne(d) {
            k.textContent = '';
            [1, 2].forEach(function (nr) {
                var x = d['trip' + nr], b = el('div', 'margin-top:14px;');
                b.appendChild(el('div', 'font-size:17px;font-weight:600;margin-bottom:6px;', 'Trip ' + nr));
                if (!x.seit) {
                    b.appendChild(el('div', 'font-size:15px;color:var(--text-secondary);', t('aus', null, 'Noch nicht gestartet')));
                    b.appendChild(knopf(t('start', null, 'Starten'), true, function () { hole({ nr: nr, was: 'start' }); }));
                } else {
                    b.appendChild(el('div', 'font-size:14px;color:var(--text-secondary);margin-bottom:6px;', t('seit', { zeit: zeit(x.seit) }, 'Seit ' + zeit(x.seit))));
                    b.appendChild(zeile(t('strecke', null, 'Strecke'), zahl(x.km, 1) + ' km'));
                    b.appendChild(zeile(t('fahrten', null, 'Fahrten'), zahl(x.fahrten, 0)));
                    b.appendChild(zeile(t('fahrzeit', null, 'Fahrzeit'), zahl(x.sekunden / 3600, 1) + ' h'));
                    b.appendChild(zeile(t('verbraucht', null, 'Verbraucht'), zahl(x.kwh, 1) + ' kWh'));
                    b.appendChild(zeile(t('verbrauch', null, 'Verbrauch'), zahl(x.kwhPro100km, 1) + ' kWh/100 km'));
                    b.appendChild(zeile(t('kosten', null, 'Kosten'), x.kosten === null ? '–' : zahl(x.kosten, 2) + ' ' + x.waehrung));
                    if (x.ohnePreis > 0) b.appendChild(el('div', 'font-size:14px;color:var(--text-muted);', t('ohne_preis', { n: x.ohnePreis }, 'Fahrten ohne Preis: ' + x.ohnePreis)));
                    b.appendChild(knopf(t('neu', null, 'Neu starten'), false, function () {
                        if (window.confirm(t('neu_frage', { nr: nr }, 'Trip ' + nr + ' auf null setzen?'))) hole({ nr: nr, was: 'start' });
                    }));
                    if (x.rueckgaengig) b.appendChild(knopf(t('zurueck', null, 'Rückgängig'), false, function () { hole({ nr: nr, was: 'zurueck' }); }));
                }
                k.appendChild(b);
            });
        }

        function zeit(ms) {
            return new Date(ms).toLocaleString(sprache(), { day: '2-digit', month: '2-digit', year: 'numeric', hour: '2-digit', minute: '2-digit' });
        }

        hole();
    }

    window.TripZaehler = { karte: karte };
})();
