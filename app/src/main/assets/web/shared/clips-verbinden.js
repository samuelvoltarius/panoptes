/**
 * Panoptes — mehrere Aufnahmen zu einem Video verbinden (0.1.43.55).
 *
 * Nutzt die Mehrfachauswahl der Aufnahmen-Liste (events.js). Das Auto arbeitet im Hintergrund, hier stehen nur
 * Fortschritt, Abbrechen und das Ergebnis. API: GET/POST /api/recordings/verbinden, POST …/verbinden/abbrechen.
 * Ohne die API oder ohne Recht (GET schlägt fehl) bleibt der Knopf verborgen. ES5, Texte unter events.verb_*.
 */
(function () {
    'use strict';

    var PFAD = '/api/recordings/verbinden';
    var GRUENDE = ['zu_wenige', 'zu_viele', 'zu_lang', 'zu_gross', 'codec', 'aufloesung', 'bildkopf', 'ton', 'ton_gemischt',
        'schluesselbild', 'doppelt', 'ereignis', 'unlesbar', 'faehrt', 'laeuft_schon', 'platz', 'summe', 'reserviert',
        'veraendert', 'schreiben', 'weg'];
    var ev, knopf, karte, takt = null, lief = false, da = false;

    function t(k, p) { return BYD.i18n.t('events.verb_' + k, p); }

    function ids() {
        return Array.from(ev.selectedFiles).filter(function (k) { return /^[0-9a-f]{32}$/.test(k); });
    }

    function zeit(datei) {
        var m = /_(\d{4})(\d{2})(\d{2})_(\d{2})(\d{2})/.exec(datei || '');
        if (!m) return '';
        return new Date(+m[1], m[2] - 1, +m[3], +m[4], +m[5]).toLocaleString(BYD.i18n.getLang(),
            { day: 'numeric', month: 'short', hour: '2-digit', minute: '2-digit' });
    }

    function grundText(s) {
        var g = GRUENDE.indexOf(s.grund) >= 0 ? s.grund : 'schreiben';
        var z = zeit(s.datei);
        return t('grund_' + g) + (z ? ' ' + t('betrifft', { zeit: z }) : '');
    }

    function rufe(pfad, body) {
        var o = body === undefined ? {} : { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body) };
        return fetch(pfad, o).then(function (r) {
            return r.json().then(function (j) {
                if (!r.ok && !j.grund) throw new Error('HTTP ' + r.status);
                return j;
            });
        });
    }

    function element(art, text, klick) {
        var e = document.createElement(art);
        e.textContent = text;
        if (klick) {
            e.className = 'select-action-btn';
            e.type = 'button';
            e.addEventListener('click', klick);
        }
        return e;
    }

    function zeige(text, prozent, knoepfe) {
        karte.textContent = '';
        karte.appendChild(element('span', text));
        if (prozent !== null) {
            var p = document.createElement('progress');
            p.max = 100;
            p.value = prozent;
            p.setAttribute('aria-label', text);
            karte.appendChild(p);
        }
        knoepfe.forEach(function (k) { karte.appendChild(k); });
        karte.hidden = false;
    }

    function zu() { return element('button', BYD.i18n.t('common.close'), function () { karte.hidden = true; }); }

    function oeffne(datei, laden) {
        ev.selectedDate = null;
        ev.updateCalendarButton();
        ev.setFilter('verbunden');
        var versuche = 0;
        (function warte() {
            var rec = ev.recordings.find(function (r) { return r.filename === datei; });
            if (rec) return laden ? ev.downloadVideo(ev.recordingKey(rec)) : ev.playVideo(ev.recordingKey(rec));
            if (versuche++ < 20) setTimeout(warte, 300);
        })();
    }

    function stand(s) {
        if (takt) { clearTimeout(takt); takt = null; }
        var laeuft = s.zustand === 'laeuft' || s.zustand === 'wartet';
        if (laeuft) {
            zeige(s.zustand === 'wartet' ? t('wartet') : t('laeuft', { prozent: s.prozent }), s.prozent,
                [element('button', BYD.i18n.t('common.cancel'), function () { rufe(PFAD + '/abbrechen', {}).then(stand).catch(frage); })]);
            takt = setTimeout(frage, 2000);
        } else if (lief && s.zustand === 'fertig') {
            zeige(t('fertig'), null, [
                element('button', t('ansehen'), function () { oeffne(s.datei, false); }),
                element('button', BYD.i18n.t('common.download'), function () { oeffne(s.datei, true); }), zu()]);
            ev.loadStorageStats();
            ev.loadRecordings();
        } else if (lief && s.zustand === 'fehler') {
            zeige(grundText(s), null, [zu()]);
        } else if (lief) {
            zeige(t('abgebrochen'), null, [zu()]);
        }
        lief = laeuft;
        knoepfe();
    }

    function frage() {
        takt = null;
        if (document.hidden) return;
        rufe(PFAD).then(stand).catch(function () { if (lief) takt = setTimeout(frage, 5000); });
    }

    function knoepfe() {
        knopf.hidden = !da;
        knopf.disabled = lief || ids().length < 2;
    }

    function start() {
        rufe(PFAD, { ids: ids() }).then(function (s) {
            if (s.ok) {
                lief = true;
                ev.exitSelectMode();
                stand(s);
            } else {
                zeige(grundText(s), null, [zu()]);
            }
        }).catch(function () { zeige(t('grund_schreiben'), null, [zu()]); });
    }

    window.PanoptesVerbinden = {
        init: function (o) {
            ev = o.events;
            knopf = o.knopf;
            karte = o.karte;
            if (!ev || !knopf || !karte) return;
            var alt = ev.updateSelectUI;
            ev.updateSelectUI = function () { alt.call(ev); knoepfe(); };
            knopf.addEventListener('click', start);
            document.addEventListener('visibilitychange', function () { if (!document.hidden && lief && !takt) frage(); });
            rufe(PFAD).then(function (s) {
                da = !!s.ok && typeof s.zustand === 'string';
                knoepfe();
                if (da) stand(s);
            }).catch(function () { knoepfe(); });
        }
    };
})();
