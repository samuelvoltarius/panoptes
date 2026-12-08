/*
 * V-5 „Ankunft teilen“ (0.1.43.39) auf navi.html: sichtbar nur, solange die Panoptes-Führung läuft
 * (GET /api/navi/ankunft → fuehrung). Erst der Tipp auf „Ankunft teilen“ schickt Ziel-Name, Ankunftszeit und
 * den nächsten Stopp an den Planer (keine Position); der Link erscheint als Text und QR-Code (lokal erzeugt,
 * vendor/qrcode-generator). „Nicht mehr teilen“ beendet den Link. ES5, läuft bis Chromium 74.
 */
(function () {
    'use strict';
    var BOX_ID = 'nAnk';
    var zuletzt = null, laeuft = false;

    function t(key, fallback, vars) { return window.PanoptesShell ? PanoptesShell.tr(key, fallback, vars) : fallback; }
    function esc(s) { var d = document.createElement('div'); d.textContent = s == null ? '' : String(s); return d.innerHTML; }
    function uhr(iso) {
        try {
            var d = new Date(iso);
            if (isNaN(d.getTime())) return '';
            return ('0' + d.getHours()).slice(-2) + ':' + ('0' + d.getMinutes()).slice(-2);
        } catch (e) { return ''; }
    }
    function qr(link) {
        if (typeof window.qrcode !== 'function' || !link) return '';
        try {
            var q = window.qrcode(0, 'M');
            q.addData(link);
            q.make();
            return '<div class="ank-qr" style="display:inline-block;background:#fff;padding:12px;border-radius:12px;line-height:0;">'
                + q.createSvgTag(5, 0) + '</div>';
        } catch (e) { return ''; }
    }
    function grundText(g) {
        if (g === 'kein_schluessel') return t('navi.ank_kein_schluessel', 'Zum Teilen das Auto zuerst mit dem Routenplaner verbinden (Einstellungen → Navigation).');
        if (g === 'kein_netz') return t('navi.ank_kein_netz', 'Keine Verbindung zum Routenplaner. Bitte später nochmal versuchen.');
        if (g === 'keine_fuehrung') return t('navi.ank_keine_fuehrung', 'Gerade läuft keine Führung.');
        if (g === 'nur_auto_oder_pin') return t('navi.ank_gesperrt', 'Nur am Display oder mit vollem Login.');
        return t('navi.ank_fehler', 'Das Teilen hat nicht geklappt.');
    }

    function zeichnen(st, meldung) {
        var box = document.getElementById(BOX_ID);
        if (!box) return;
        if (!st || !st.fuehrung) { box.hidden = true; box.innerHTML = ''; return; }
        var h = '<div class="hd"><span>' + esc(t('navi.ank_titel', 'Ankunft teilen')) + '</span></div>';
        var an = uhr(st.ankunft);
        if (an) h += '<div class="big">' + esc(t('navi.ank_an', 'Ankunft ca. {zeit}', { zeit: an })) + '</div>';
        if (st.teilt && st.link) {
            h += '<p class="ank-hinweis">' + esc(t('navi.ank_link_hinweis', 'Diesen Link können andere öffnen. Er zeigt Ziel und Ankunftszeit, keine Position.')) + '</p>'
                + '<div class="ank-link" style="word-break:break-all;margin:6px 0;">' + esc(st.link) + '</div>'
                + qr(st.link)
                + '<div class="pr-act"><button class="nbtn" type="button" data-ank="beenden">' + esc(t('navi.ank_beenden', 'Nicht mehr teilen')) + '</button></div>';
        } else {
            h += '<p class="ank-hinweis">' + esc(t('navi.ank_frage', 'Gesendet werden nur Ziel-Name, Ankunftszeit und nächster Stopp – keine Position.')) + '</p>'
                + '<div class="pr-act"><button class="nbtn lime" type="button" data-ank="teilen">' + esc(t('navi.ank_teilen', 'Ankunft teilen')) + '</button></div>';
        }
        if (meldung) h += '<p class="ank-meldung" role="status">' + esc(meldung) + '</p>';
        box.innerHTML = h;
        box.hidden = false;
        var k = box.querySelector('[data-ank]');
        if (k) k.onclick = function () { aktion(k.getAttribute('data-ank'), k); };
    }

    function aktion(was, knopf) {
        if (laeuft) return;
        laeuft = true;
        if (knopf) knopf.disabled = true;
        fetch('/api/navi/ankunft', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ aktion: was }) })
            .then(function (r) { return r.json().catch(function () { return { ok: false, grund: r.status === 403 ? 'nur_auto_oder_pin' : 'fehler' }; }); })
            .then(function (st) {
                laeuft = false;
                zuletzt = null;
                zeichnen(st, st && st.ok === false ? grundText(st.grund) : null);
            })
            .catch(function () { laeuft = false; zuletzt = null; zeichnen({ fuehrung: true }, grundText('kein_netz')); });
    }

    function laden() {
        if (document.hidden || laeuft || window.pnPausiert) return;
        fetch('/api/navi/ankunft', { cache: 'no-store' })
            .then(function (r) { return r.ok ? r.json() : null; })
            .then(function (st) {
                var key = st ? JSON.stringify([st.fuehrung, st.teilt, st.link, st.ankunft, st.fehler]) : '';
                if (key === zuletzt) return;
                zuletzt = key;
                zeichnen(st, st && st.teilt && st.fehler ? grundText(st.fehler) : null);
            })
            .catch(function () { /* still: ohne Kern kein Band */ });
    }

    function start() {
        if (!document.getElementById(BOX_ID)) return;
        laden();
        setInterval(laden, 15000);
        document.addEventListener('visibilitychange', function () { if (!document.hidden) { zuletzt = null; laden(); } });
    }

    window.PanoptesAnkunft = { laden: laden, zeichnen: zeichnen };
    if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', start);
    else start();
})();
