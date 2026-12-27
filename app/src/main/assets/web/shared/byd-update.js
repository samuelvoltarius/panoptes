/**
 * Panoptes – Software-Update von BYD fürs Auto (0.1.43.59). Nur Anzeige: startet und bestätigt nie ein Update.
 *
 *   PanoptesBydUpdate.zeigen(status)        Karte auf „BYD-Konto“, Reiter „Stand“ (GET /api/bydcloud/status)
 *   PanoptesBydUpdate.start(el, bydCloud)   ruhige Karte auf der Startseite (Block bydCloud aus /api/vehicle/state)
 *
 * Alle Texte von BYD sind fremd: nur textContent, nie innerHTML. ES5.
 */
(function () {
    'use strict';

    var MERKER = 'pn.bydUpdate.gesehen';
    var laeuft = false;

    function T(k, fb, vars) {
        var v = null;
        try {
            var x = window.BYD && BYD.i18n && BYD.i18n.t('byd_cloud.' + k, vars);
            if (x && x !== 'byd_cloud.' + k) v = x;
        } catch (e) {}
        if (!v) {
            v = fb;
            if (vars) for (var n in vars) if (vars.hasOwnProperty(n)) v = v.split('{' + n + '}').join(vars[n]);
        }
        return v;
    }
    function $(id) { return document.getElementById(id); }
    function el(art, text, stil) {
        var e = document.createElement(art);
        if (text) e.textContent = text;
        if (stil) e.style.cssText = stil;
        return e;
    }
    function hinweis() {
        return T('update_hinweis', 'Das Update startest du selbst, am Autobildschirm oder in der BYD-App. Schau danach, ob Panoptes noch läuft.');
    }

    function zeigen(status) {
        var karte = $('bydUpdateCard'), box = $('bydUpdateInhalt'), schalter = $('bydUpdateMeldung');
        if (!karte || !box) return;
        if (!status || !status.verified) { karte.style.display = 'none'; return; }
        karte.style.display = '';
        if (schalter && !laeuft) {
            schalter.checked = !!(status.cloudPush && status.cloudPush.updateMeldung);
            schalter.disabled = false;
        }
        while (box.firstChild) box.removeChild(box.firstChild);
        var u = status.bydUpdate, klein = 'font-size:14px;color:var(--text-muted);margin-top:6px;';
        if (!u) {
            box.appendChild(el('div', T('update_unbekannt', 'Noch nicht abgefragt. Panoptes fragt einmal am Tag.')));
            return;
        }
        box.appendChild(el('b', u.da ? T('update_da', 'BYD hat ein Update für dein Auto')
            : T('update_keins', 'Kein neues Update von BYD')));
        if (u.da) box.appendChild(el('div', T('update_version', 'Neue Version: {v}', { v: u.neu }), 'margin-top:6px;'));
        if (u.aktuell) box.appendChild(el('div', T('update_jetzt', 'Jetzt im Auto: {v}', { v: u.aktuell }), klein));
        var worte = { geplant: 'Das Update ist schon geplant.', laeuft: 'Das Update läuft gerade.', bereit: 'Das Update ist bereit.' };
        if (worte.hasOwnProperty(u.status)) box.appendChild(el('div', T('update_status_' + u.status, worte[u.status]), klein));
        if (u.da && u.dauerMin > 0) box.appendChild(el('div', T('update_dauer', 'Dauert laut BYD etwa {n} Minuten.', { n: u.dauerMin }), klein));
        if (u.da && u.neues && u.neues.length) {
            var d = el('details', '', 'margin-top:10px;');
            d.appendChild(el('summary', T('update_neues', 'Was ist neu? (Text von BYD)'), 'cursor:pointer;min-height:44px;line-height:44px;'));
            for (var i = 0; i < u.neues.length; i++) {
                d.appendChild(el('p', String(u.neues[i]), 'white-space:pre-line;overflow-wrap:anywhere;margin:6px 0;'));
            }
            box.appendChild(d);
        }
        if (u.da) box.appendChild(el('div', hinweis(), 'margin-top:10px;'));
        if (u.stand) {
            var zeit = '';
            try { zeit = new Date(u.stand).toLocaleString(BYD.i18n.getLang()); } catch (e) { zeit = new Date(u.stand).toLocaleString(); }
            box.appendChild(el('div', T('update_stand', 'Abgefragt: {zeit}', { zeit: zeit }), klein));
        }
    }

    /** Schalter „Meldung schicken“ (ab Werk aus); bei einem Fehler springt er zurück. */
    function meldung(an) {
        var schalter = $('bydUpdateMeldung');
        laeuft = true;
        if (schalter) schalter.disabled = true;
        fetch('/api/bydcloud/settings', { method: 'POST', headers: { 'Content-Type': 'application/json' },
            body: JSON.stringify({ updateMeldung: !!an }) })
            .then(function (r) { return r.json().then(function (d) { return r.ok && d && d.success === true; }); })
            .catch(function () { return false; })
            .then(function (ok) {
                laeuft = false;
                if (schalter) { schalter.disabled = false; schalter.checked = ok ? !!an : !an; }
                if (!ok && window.BYD && BYD.utils && BYD.utils.toast) {
                    BYD.utils.toast(BYD.i18n.t('system.handy_fehler'), 'error');
                }
            });
    }

    function gesehen() { try { return localStorage.getItem(MERKER) || ''; } catch (e) { return ''; } }

    function start(karte, block) {
        if (!karte) return;
        var u = block && block.update;
        if (!u || !u.neu || gesehen() === u.neu) { karte.style.display = 'none'; return; }
        if (karte.getAttribute('data-version') === u.neu) { karte.style.display = ''; return; }
        karte.setAttribute('data-version', u.neu);
        while (karte.firstChild) karte.removeChild(karte.firstChild);
        karte.appendChild(el('b', T('update_da', 'BYD hat ein Update für dein Auto')));
        karte.appendChild(el('p', T('update_version', 'Neue Version: {v}', { v: u.neu }) + '. ' + hinweis(), 'margin:6px 0 10px;overflow-wrap:anywhere;'));
        var mehr = el('a', T('update_mehr', 'Mehr dazu'));
        mehr.className = 'act';
        mehr.href = 'byd-cloud.html#status';
        var weg = el('button', T('update_weg', 'Verstanden'));
        weg.type = 'button';
        weg.className = 'act';
        weg.onclick = function () {
            try { localStorage.setItem(MERKER, u.neu); } catch (e) {}
            karte.style.display = 'none';
        };
        var reihe = el('div', '', 'display:flex;flex-wrap:wrap;gap:8px;');
        mehr.style.cssText = weg.style.cssText = 'min-height:48px;padding:10px 18px;justify-content:center;';
        reihe.appendChild(mehr);
        reihe.appendChild(weg);
        karte.appendChild(reihe);
        karte.style.display = '';
    }

    window.PanoptesBydUpdate = { zeigen: zeigen, meldung: meldung, start: start };
})();
