/**
 * Panoptes — „Kamera & Video im Tacho“ (0.1.42, T3). Unter Display → Tacho. Alles ab Werk aus, alles abschaltbar.
 *
 *   GET /api/tacho/kamera            → { wahl, imStand }
 *   PUT /api/tacho/kamera {schalter} → { ok, grund, wahl }   (einschalten nur im Stand, ausschalten immer)
 *
 * Die Regeln gelten im Kern (TachoKameraAnsicht.java), nicht hier:
 *  - Rückwärtsgang: Heckbild nur mit Bestätigung „mein Tacho zeigt kein eigenes Rückfahrbild“; im Zweifel nichts.
 *  - Blinker: Seitenblick links/rechts, nie im Rückwärtsgang, nicht bei Warnblinker, weg 0,8 s nach dem Blinken.
 *  - Rundumsicht nur in P; Video einer gewählten Aufnahme nur in P bei 0 km/h, ohne Ton, beim Gang-Wechsel sofort weg.
 *  - 0.1.43.30: „auch am Mittelbildschirm“ (kameraMitte) für die Tacho-Ansicht in der Mitte (z. B. Dolphin Surf), gleiche
 *    Regeln, nie Video; läuft der Tacho im Fahrerdisplay, gehört die Kamera dem. Außerhalb des Stands lassen sich
 *    Schalter nur ausschalten (die Seite sperrt das Einschalten sichtbar, der Kern prüft es trotzdem).
 *  - 0.1.43.30: Wächter-Meldung im Tacho (GET/PUT /api/tacho/optionen, waechterHinweis, Standard an).
 * ES5 (WebView 74 am Auto).
 *
 *   <div id="tachoAnsichten"></div>
 */
(function () {
    'use strict';
    function t(k, f) { return window.PanoptesShell && PanoptesShell.tr ? PanoptesShell.tr(k, f) : f; }
    function el(tag, css, text) {
        var e = document.createElement(tag);
        if (css) e.style.cssText = css;
        if (text != null) e.textContent = text;
        return e;
    }
    var NOTIZ = 'font-size:15px;line-height:1.5;margin:0 0 8px;opacity:.85;';
    var ZEILE = 'display:flex;align-items:center;min-height:56px;margin:4px 0;font-size:17px;cursor:pointer;';
    var SCHALTER = [
        { k: 'kameraAn', t: 'tacho_ansichten.kamera', f: 'Kamera im Tacho' },
        { k: 'kameraSeite', t: 'tacho_ansichten.seite', f: 'Seitenblick beim Blinken', unter: 'kameraAn' },
        { k: 'kameraHeck', t: 'tacho_ansichten.heck', f: 'Heckbild im Rückwärtsgang', unter: 'kameraAn' },
        { k: 'kameraHeckOhneByd', t: 'tacho_ansichten.heck_ohne_byd', f: 'Mein Tacho zeigt beim Rückwärtsfahren kein eigenes BYD-Bild', unter: 'kameraHeck' },
        { k: 'kameraRundum', t: 'tacho_ansichten.rundum', f: 'Rundumsicht im Stand (nur in P)', unter: 'kameraAn' },
        { k: 'kameraMitte', t: 'tacho_ansichten.mitte', f: 'Auch in der Tacho-Ansicht am Mittelbildschirm', unter: 'kameraAn',
            hilfe: ['tacho_ansichten.mitte_hilfe', 'Für Autos, deren Fahrerdisplay Panoptes nicht erreicht (z. B. Dolphin Surf). Gleiche Regeln, nie Video. Läuft der Panoptes-Tacho im Fahrerdisplay, zeigt nur dieser die Kamera.'] },
        { k: 'videoAn', t: 'tacho_ansichten.video', f: 'Video im Tacho (nur in P bei 0 km/h)' }
    ];
    var wahl = {}, box = null, meldung = null, laeuft = false, imStand = true, optionen = null;

    function api(methode, body) {
        var o = { method: methode, cache: 'no-store', headers: { 'Content-Type': 'application/json' } };
        if (body) o.body = JSON.stringify(body);
        return fetch('/api/tacho/kamera', o).then(function (r) {
            return r.json().then(function (j) { return { ok: r.ok && j && j.ok !== false, j: j || {} }; },
                function () { return { ok: false, j: {} }; });
        });
    }
    function sage(text, schlecht) {
        if (!meldung) return;
        meldung.textContent = text || '';
        meldung.style.color = schlecht ? 'var(--status-danger)' : '';
    }
    function grundText(g) {
        if (g === 'nur_im_stand') return t('tacho_ansichten.nur_im_stand', 'Einschalten geht nur im Stand (P).');
        return t('tacho_ansichten.fehler', 'Nicht gespeichert.');
    }
    function setze(teil) {
        if (laeuft) return;
        laeuft = true;
        sage('');
        api('PUT', teil).then(function (r) {
            laeuft = false;
            if (r.j && r.j.wahl) wahl = r.j.wahl;
            if (!r.ok) sage(grundText(r.j.grund), true);
            zeichne();
        }, function () { laeuft = false; sage(grundText(''), true); });
    }
    function sichtbar(s) {
        var u = s.unter;
        while (u) {
            if (!wahl[u]) return false;
            var weiter = null;
            for (var i = 0; i < SCHALTER.length; i++) if (SCHALTER[i].k === u) weiter = SCHALTER[i].unter;
            u = weiter;
        }
        return true;
    }
    function aufnahmen(sel) {
        fetch('/api/recordings', { cache: 'no-store' }).then(function (r) { return r.json(); }).then(function (j) {
            var liste = (j && j.recordings) || [];
            for (var i = 0; i < liste.length && i < 30; i++) {
                var rec = liste[i];
                if (!rec || !rec.id || !/^[a-f0-9]{32}$/i.test(rec.id)) continue;
                var o = el('option', null, rec.filename || rec.id);
                o.value = String(rec.id).toLowerCase();
                if (o.value === wahl.videoId) o.selected = true;
                sel.appendChild(o);
            }
        }, function () { });
    }
    function zeichne() {
        if (!box) return;
        while (box.firstChild) box.removeChild(box.firstChild);
        box.appendChild(el('div', 'font-size:17px;font-weight:700;margin:18px 0 6px;', t('tacho_ansichten.titel', 'Kamera & Video im Tacho')));
        box.appendChild(el('p', NOTIZ, t('tacho_ansichten.hilfe',
            'Ab Werk aus. Die Kamera kommt über den Panoptes-Kamera-Weg. Läuft der Panoptes-Seitenblick, zeigt der Tacho keine Kamera.')));
        box.appendChild(el('p', NOTIZ, t('tacho_ansichten.ehrlich',
            'Ersetzt weder Spiegel noch Schulterblick. Das Bild kann kurz verzögert sein. Zeigt BYD beim Rückwärtsfahren selbst ein Bild, hat das Vorrang.')));
        if (!imStand) box.appendChild(el('p', NOTIZ + 'color:var(--status-warning);', t('tacho_ansichten.nicht_im_stand',
            'Gerade nicht im Stand: Einschalten geht erst in P, Ausschalten geht immer.')));
        SCHALTER.forEach(function (s) {
            if (!sichtbar(s)) return;
            var z = el('label', ZEILE + (s.unter ? 'padding-left:24px;' : ''));
            var c = el('input', 'width:28px;height:28px;margin:0 12px 0 0;');
            c.type = 'checkbox';
            c.checked = !!wahl[s.k];
            // Einschalten nur im Stand (der Kern prüft es ohnehin); ausschalten immer
            c.disabled = !imStand && !c.checked;
            c.setAttribute('data-schalter', s.k);
            c.onchange = function () { var teil = {}; teil[s.k] = c.checked; setze(teil); };
            z.appendChild(c);
            z.appendChild(el('span', null, t(s.t, s.f)));
            box.appendChild(z);
            if (s.hilfe) box.appendChild(el('p', NOTIZ + 'padding-left:' + (s.unter ? 64 : 40) + 'px;', t(s.hilfe[0], s.hilfe[1])));
        });
        if (wahl.videoAn) {
            var sel = el('select', 'width:100%;margin:6px 0;padding:12px;font-size:16px;border-radius:10px;'
                + 'background:var(--bg-elevated);color:var(--text-primary);border:1px solid var(--border-default);');
            var leer = el('option', null, t('tacho_ansichten.video_waehlen', 'Aufnahme wählen …'));
            leer.value = '';
            sel.appendChild(leer);
            sel.onchange = function () { setze({ videoId: sel.value }); };
            box.appendChild(sel);
            aufnahmen(sel);
            box.appendChild(el('p', NOTIZ, t('tacho_ansichten.video_hilfe',
                'Ohne Ton. Sobald du aus P schaltest oder losfährst, ist das Video sofort weg.')));
        }
        waechterTeil();
        meldung = el('p', NOTIZ);
        box.appendChild(meldung);
    }
    /** 0.1.43.30: Wächter-Meldung im Tacho (Hinweiszeile in P; Element mit Vorschaubild über „Tacho gestalten“). */
    function waechterTeil() {
        if (!optionen) return;
        box.appendChild(el('div', 'font-size:17px;font-weight:700;margin:18px 0 6px;', t('tacho_ansichten.waechter_titel', 'Wächter-Meldung im Tacho')));
        var z = el('label', ZEILE);
        var c = el('input', 'width:28px;height:28px;margin:0 12px 0 0;');
        c.type = 'checkbox';
        c.checked = optionen.waechterHinweis !== false;
        c.setAttribute('data-schalter', 'waechterHinweis');
        c.onchange = function () {
            fetch('/api/tacho/optionen', { method: 'PUT', cache: 'no-store', headers: { 'Content-Type': 'application/json' },
                body: JSON.stringify({ waechterHinweis: c.checked }) }).then(function (r) { return r.json(); }).then(function (j) {
                if (j && typeof j.waechterHinweis === 'boolean') optionen = j;
                if (!j || j.ok === false) sage(grundText(''), true);
                zeichne();
            }, function () { sage(grundText(''), true); });
        };
        z.appendChild(c);
        z.appendChild(el('span', null, t('tacho_ansichten.waechter', 'Nach dem Parken „Während du weg warst“ im Tacho zeigen')));
        box.appendChild(z);
        box.appendChild(el('p', NOTIZ, t('tacho_ansichten.waechter_hilfe',
            'Nur wenn der Wächter beim Parken aufgenommen hat: ruhige Zeile mit der Zahl der Aufnahmen, nur in P, 20 Minuten lang. Mit Vorschaubild als Element „Wächter“ unter „Tacho gestalten“. Am Mittelbildschirm kommt zusätzlich die Rückkehr-Karte mit Vorschaubild.')));
    }
    function start() {
        box = document.getElementById('tachoAnsichten');
        if (!box) return;
        api('GET').then(function (r) {
            wahl = (r.j && r.j.wahl) || {};
            imStand = !(r.j && r.j.imStand === false);
            zeichne();
        }, function () { zeichne(); });
        fetch('/api/tacho/optionen', { cache: 'no-store' }).then(function (r) { return r.json(); }).then(function (j) {
            if (j && typeof j === 'object') { optionen = j; zeichne(); }
        }, function () { });
    }
    if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', start);
    else start();
})();
