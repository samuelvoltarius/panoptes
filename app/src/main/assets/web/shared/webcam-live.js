/**
 * Panoptes – zusätzliche USB-Webcam in „Kameras live“ (0.1.43.30).
 *
 *   PanoptesWebcam.init(railEl)
 *
 * Liest GET /api/webcam/status. Ist der Schalter webcam.aktiv aus oder gar keine Webcam da, bleibt die Karte
 * unsichtbar. Das Bild läuft erst nach Tippen auf „Bild zeigen“: dann holt die Seite /api/webcam/bild in Folge (etwa
 * 5/s am Display, 2/s übers Handy). Der Kern liefert Bilder nur, solange jemand so abholt; nach 15 s ohne Abruf geht die
 * Webcam wieder zu. Über die Brücke (Handy) braucht es das Recht „Kamera“. ES5.
 */
(function () {
    'use strict';

    var DE = {
        titel: 'USB-Webcam',
        zeigen: 'Bild zeigen',
        stopp: 'Bild stoppen',
        keine_kamera: 'Keine USB-Webcam angesteckt.',
        berechtigung_fehlt: 'Bitte am Display die Frage zur USB-Erlaubnis bestätigen.',
        wartet_auf_stand: 'Die Frage zur USB-Erlaubnis kommt, sobald das Auto steht.',
        bereit: 'Bereit.',
        startet: 'Webcam startet …',
        laeuft: 'Live',
        fehler: 'Die Webcam liefert kein Bild ({grund}).',
        nicht_unterstuetzt: 'Diese Webcam sendet kein MJPEG oder YUY2.',
        kein_usb_host: 'Dieses Display kann keine USB-Geräte als Host lesen.',
        app_meldet_nicht: 'Die Panoptes-App meldet sich gerade nicht.',
        kein_recht: 'Für das Bild am Handy fehlt das Recht „Kamera“ (Gekoppelte Geräte).',
        kein_bild: 'Warte auf das erste Bild …'
    };

    function T(k, vars) {
        var v = null;
        try {
            var x = window.BYD && BYD.i18n && BYD.i18n.t('webcam.' + k, vars);
            if (x && x !== 'webcam.' + k) v = x;
        } catch (e) {}
        if (!v) {
            v = DE[k] || k;
            if (vars) for (var n in vars) if (vars.hasOwnProperty(n)) v = v.split('{' + n + '}').join(vars[n]);
        }
        return v;
    }

    var amHandy = !/^(localhost|127\.0\.0\.1|\[::1\])$/.test(location.hostname);
    var karte, bild, text, knopf, laeuft = false, fehlerInFolge = 0;

    function bauen(rail) {
        karte = document.createElement('section');
        karte.className = 'live-location-card webcam-card';
        karte.id = 'webcamKarte';
        karte.hidden = true;
        karte.setAttribute('aria-label', T('titel'));
        karte.innerHTML =
            '<div class="selector-card-header"><h2></h2></div>' +
            '<div class="webcam-body" style="padding:12px;display:flex;flex-direction:column;gap:8px">' +
            '<img class="webcam-bild" alt="" hidden style="width:100%;border-radius:8px;background:#000;aspect-ratio:4/3;object-fit:contain">' +
            '<span class="webcam-text" style="opacity:.8"></span>' +
            '<button type="button" class="webcam-knopf btn-toggle"></button></div>';
        karte.querySelector('h2').textContent = T('titel');
        bild = karte.querySelector('.webcam-bild');
        text = karte.querySelector('.webcam-text');
        knopf = karte.querySelector('.webcam-knopf');
        knopf.textContent = T('zeigen');
        knopf.onclick = function () { laeuft ? stoppen() : starten(); };
        rail.appendChild(karte);
    }

    function zustandText(s) {
        var z = s.zustand || '';
        if (z === 'berechtigung_fehlt' && s.grund === 'wartet_auf_stand') return T('wartet_auf_stand');
        if (z === 'laeuft') {
            var d = s.breite ? ' · ' + s.breite + '×' + s.hoehe + (s.fps ? ' · ' + s.fps + ' fps' : '') : '';
            return T('laeuft') + d;
        }
        if (z === 'fehler') return T('fehler', { grund: s.grund || '?' });
        return DE[z] ? T(z) : z;
    }

    function status() {
        fetch('/api/webcam/status', { cache: 'no-store', credentials: 'same-origin' })
            .then(function (r) {
                if (r.status === 403) { zeigeRechtFehlt(); return null; }
                return r.ok ? r.json() : null;
            })
            .then(function (s) {
                if (!s) return;
                var sichtbar = !!s.aktiv && s.zustand !== 'keine_kamera' && s.zustand !== 'aus';
                karte.hidden = !sichtbar && !laeuft;
                if (!sichtbar) { if (laeuft) stoppen(); return; }
                knopf.hidden = !(s.zustand === 'bereit' || s.zustand === 'laeuft' || s.zustand === 'startet' || laeuft);
                text.textContent = zustandText(s);
            })
            .catch(function () {});
    }

    function zeigeRechtFehlt() {
        karte.hidden = false;
        knopf.hidden = true;
        text.textContent = T('kein_recht');
        if (laeuft) stoppen();
    }

    function naechstes() {
        if (!laeuft) return;
        var abstand = amHandy ? 500 : 200;
        var x = new Image();
        x.onload = function () {
            fehlerInFolge = 0;
            bild.src = x.src;
            bild.hidden = false;
            setTimeout(naechstes, abstand);
        };
        x.onerror = function () {
            fehlerInFolge++;
            if (fehlerInFolge === 1) text.textContent = T('kein_bild');
            if (fehlerInFolge > 40) { stoppen(); status(); return; }   // ~20 s ohne Bild: aufgeben
            setTimeout(naechstes, 500);
        };
        x.src = '/api/webcam/bild?t=' + Date.now();
    }

    function starten() {
        if (laeuft) return;
        laeuft = true;
        fehlerInFolge = 0;
        knopf.textContent = T('stopp');
        naechstes();
    }

    function stoppen() {
        laeuft = false;
        knopf.textContent = T('zeigen');
        bild.hidden = true;
        bild.removeAttribute('src');
    }

    window.PanoptesWebcam = {
        init: function (rail) {
            if (!rail || karte) return;
            bauen(rail);
            status();
            setInterval(function () { if (!document.hidden) status(); }, 5000);
            document.addEventListener('visibilitychange', function () { if (document.hidden && laeuft) stoppen(); });
        }
    };
})();
