/*
 * 0.1.43.39 (Rundgang V-8, glossar.json „melden“): Karte „Wunsch oder Idee“ auf der Seite „Problem oder Wunsch melden“.
 * Schickt nur den Text über POST /api/rueckmeldung/wunsch; das Auto leitet ihn an byd.serveone.at/api/wunsch weiter
 * (dieselbe Stelle wie das Formular der Website, App „panoptes“). Nichts im Hintergrund, nichts gemerkt.
 */
(function () {
    'use strict';
    function $(id) { return document.getElementById(id); }
    function tx(key, fb) {
        try {
            if (window.BYD && BYD.i18n && typeof BYD.i18n.t === 'function') {
                var v = BYD.i18n.t(key);
                if (v && v !== key) return v;
            }
        } catch (e) { console.warn('wunsch-melden: Übersetzung fehlt', key); }
        return fb;
    }
    var TEXTE = {
        gesendet: ['rueckmeldung.wunsch_danke', 'Danke! Wir lesen jeden Wunsch.'],
        leer: ['rueckmeldung.wunsch_leer', 'Bitte schreib zuerst deinen Wunsch.'],
        zuviel: ['rueckmeldung.wunsch_zuviel', 'Heute sind schon mehrere Wünsche gekommen. Bitte morgen wieder.'],
        kein_netz: ['rueckmeldung.wunsch_kein_netz', 'Keine Verbindung. Bitte später noch einmal.'],
        fahrt: ['rueckmeldung.fahrt', 'Bitte erst anhalten. Melden geht im Stand.'],
        fehler: ['rueckmeldung.wunsch_fehler', 'Das Senden hat nicht geklappt. Bitte später noch einmal.']
    };
    function start() {
        var knopf = $('wmSenden'), feld = $('wmText'), meldung = $('wmMeldung');
        if (!knopf || !feld || !meldung) return;
        knopf.addEventListener('click', function () {
            var text = (feld.value || '').trim();
            if (!text) { meldung.textContent = tx(TEXTE.leer[0], TEXTE.leer[1]); feld.focus(); return; }
            knopf.disabled = true; meldung.textContent = '';
            fetch('/api/rueckmeldung/wunsch', {
                method: 'POST', credentials: 'same-origin',
                headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ text: text })
            }).then(function (r) { return r.json(); }).then(function (d) {
                var t = TEXTE[d && d.stand] || TEXTE.fehler;
                meldung.textContent = tx(t[0], t[1]);
                if (d && d.ok) { feld.value = ''; } else { knopf.disabled = false; }
                if (d && d.ok) { setTimeout(function () { knopf.disabled = false; }, 3000); }
            }).catch(function () {
                meldung.textContent = tx(TEXTE.kein_netz[0], TEXTE.kein_netz[1]);
                knopf.disabled = false;
            });
        });
    }
    if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', start); else start();
})();
