/**
 * Panoptes — Tacho-Ausbau 0.1.43.28 auf der Seite Display → Tacho:
 *   1. „3 Abschnitte“ (einfacher Kachel-Modus): links, Mitte, rechts je ein Inhalt aus einer festen Liste.
 *        GET  /api/tacho/abschnitte                         → { wahl, liste, gespeichert, gewaehlt, imStand }
 *        PUT  /api/tacho/abschnitte {links, mitte, rechts, waehlen} → { ok, wahl, warnungen }  (nur im Stand)
 *   2. Warnhinweise im Tacho (Reifendruck, Akku, Tempo über Limit): je abschaltbar, Reifen-Grenze in bar.
 *   3. Panoptes-Tacho am Mittelbildschirm (Standard aus), „nach der Zündung zeigen“ (Standard aus), „Jetzt öffnen“.
 *   4. Kartenstil im Tacho-Kasten: automatisch (Sonnenstand), Tag, Nacht.
 *        GET/PUT /api/tacho/optionen, POST /api/tacho/mitte/oeffnen
 *        0.1.43.30: Navi im Tacho (naviFremd, blitzerAnzeigen; Benachrichtigungszugriff nur über die Android-Seite)
 * Regeln für „3 Abschnitte“ aus PanoptesTacho.abschnittePruefen (tacho-designs.js), im Kern TachoAbschnitte.java.
 * ES5 (WebView 74 am Auto). Große Knöpfe (REGEL 50+).
 *
 *   <section id="tachoAusbau"></section>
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
    var KNOPF = 'min-height:56px;padding:10px 16px;font-size:17px;font-weight:700;border-radius:12px;cursor:pointer;'
        + 'border:2px solid var(--border-default, var(--outline-variant));background:var(--bg-elevated, var(--surface-container));'
        + 'color:var(--text-primary, var(--on-surface));margin:6px 8px 0 0;';
    var TITEL = 'font-size:18px;font-weight:700;margin:18px 0 6px;';
    var NOTIZ = 'font-size:15px;line-height:1.5;margin:0 0 8px;opacity:.85;';
    var GRUEN = '#B5F23D';

    function api(methode, pfad, body) {
        var o = { method: methode, cache: 'no-store', headers: { 'Content-Type': 'application/json' } };
        if (body) o.body = JSON.stringify(body);
        return fetch(pfad, o).then(function (r) {
            return r.json().then(function (j) { return { ok: r.ok && j && j.ok !== false, status: r.status, j: j || {} }; },
                function () { return { ok: false, status: r.status, j: {} }; });
        });
    }

    function knopf(text, beiKlick, extra) {
        var b = el('button', KNOPF + (extra || ''), text);
        b.type = 'button';
        b.onclick = beiKlick;
        return b;
    }

    function schalter(text, an, beiWechsel) {
        var l = el('label', 'display:flex;align-items:center;gap:12px;min-height:56px;font-size:17px;cursor:pointer;');
        var c = el('input', 'width:28px;height:28px;');
        c.type = 'checkbox';
        c.checked = !!an;
        c.onchange = function () { beiWechsel(c.checked); };
        l.appendChild(c);
        l.appendChild(el('span', '', text));
        return { label: l, box: c };
    }

    var INHALT = {
        tempo: ['ta.i_tempo', 'Tempo'],
        karte: ['ta.i_karte', 'Minikarte'],
        navi: ['ta.i_navi', 'Navi-Pfeil'],
        medien: ['ta.i_medien', 'Läuft gerade'],
        reifen: ['ta.i_reifen', 'Reifendruck'],
        verbrauch: ['ta.i_verbrauch', 'Verbrauch'],
        uhr: ['ta.i_uhr', 'Uhr und Reichweite']
    };
    var PLATZ = { links: ['ta.p_links', 'Links'], mitte: ['ta.p_mitte', 'Mitte'], rechts: ['ta.p_rechts', 'Rechts'] };
    function n(par) { return t('tacho_ausbau.' + par[0].slice(3), par[1]); }

    function warnText(w) {
        var m = {
            tempo_mitte: t('tacho_ausbau.warn_tempo_mitte', 'Das Tempo muss immer zu sehen sein. Es steht jetzt in der Mitte.'),
            tempo_einmal: t('tacho_ausbau.warn_tempo_einmal', 'Das Tempo gibt es nur einmal. Der zweite Platz zeigt die Uhr.'),
            karte_einmal: t('tacho_ausbau.warn_karte_einmal', 'Die Karte gibt es nur einmal. Der zweite Platz zeigt den Navi-Pfeil.'),
            unbekannt: t('tacho_ausbau.warn_unbekannt', 'Ein Inhalt war unbekannt und wurde ersetzt.')
        };
        return m[w] || '';
    }

    function mount(box) {
        var T = window.PanoptesTacho;
        if (!T || !T.abschnittePruefen) return;
        var stand = { imStand: false };
        var wahl = { links: 'navi', mitte: 'tempo', rechts: 'reifen' };
        var opt = null, vorschau = null, takt = null, start = Date.now();

        // ---------------------------------------------------------------- 1. „3 Abschnitte“
        box.appendChild(el('div', TITEL, t('tacho_ausbau.titel', 'Einfach: Tacho in 3 Abschnitten')));
        box.appendChild(el('p', NOTIZ, t('tacho_ausbau.lead',
            'Wähle für links, Mitte und rechts, was der Tacho zeigt. Das Tempo bleibt immer sichtbar.')));
        var sperre = el('div', 'padding:12px;border-radius:12px;font-size:16px;font-weight:700;line-height:1.5;'
            + 'border:2px solid var(--status-warning, #FFB547);margin-bottom:10px;',
            t('tacho_ausbau.fahrsperre', 'Während der Fahrt nicht änderbar. Halte an und lege Gang P ein.'));
        sperre.hidden = true;
        box.appendChild(sperre);
        // Höhe per Skript (WebView 74 kennt das CSS-Seitenverhältnis nicht): Format des Fahrerdisplays 1000 × 450
        var cv = el('canvas', 'display:block;width:100%;height:200px;background:#000;border-radius:12px;');
        box.appendChild(cv);
        function hoehe() { if (cv.clientWidth) cv.style.height = Math.round(cv.clientWidth * 0.45) + 'px'; }
        window.addEventListener('resize', hoehe);
        var reihen = el('div', '');
        box.appendChild(reihen);
        var meldung = el('div', 'font-size:16px;margin-top:8px;min-height:22px;');
        meldung.setAttribute('aria-live', 'polite');
        var speichern = knopf(t('tacho_ausbau.speichern', 'Speichern und im Tacho zeigen'), function () {
            if (!stand.imStand) { zeigeSperre(); return; }
            var b = { links: wahl.links, mitte: wahl.mitte, rechts: wahl.rechts, waehlen: true };
            api('PUT', '/api/tacho/abschnitte', b).then(function (r) {
                if (r.ok) {
                    var w = (r.j.warnungen || []).map(warnText).filter(Boolean);
                    meldung.textContent = t('tacho_ausbau.gespeichert', 'Gespeichert.') + (w.length ? ' ' + w.join(' ') : '');
                } else if (r.status === 409) {
                    stand.imStand = false; zeigeSperre();
                } else {
                    meldung.textContent = t('tacho_ausbau.fehler', 'Konnte nicht speichern. Bitte noch einmal versuchen.');
                }
            });
        }, 'border-color:' + GRUEN + ';');
        speichern.id = 'taSpeichern';
        box.appendChild(speichern);
        box.appendChild(meldung);

        function zeigeSperre() {
            sperre.hidden = stand.imStand;
            speichern.disabled = !stand.imStand;
            speichern.style.opacity = stand.imStand ? '1' : '.5';
        }

        function reihenZeigen() {
            var g = T.abschnittePruefen(wahl);
            wahl = g.wahl;
            reihen.innerHTML = '';
            ['links', 'mitte', 'rechts'].forEach(function (p) {
                reihen.appendChild(el('div', 'font-size:16px;font-weight:700;margin:12px 0 0;', n(PLATZ[p])));
                var r = el('div', 'display:flex;flex-wrap:wrap;');
                T.ABSCHNITTE_WAHL.forEach(function (w) {
                    var b = knopf(n(INHALT[w]), function () {
                        var neu = { links: wahl.links, mitte: wahl.mitte, rechts: wahl.rechts };
                        neu[p] = w;
                        var g2 = T.abschnittePruefen(neu);
                        wahl = g2.wahl;
                        meldung.textContent = g2.warnungen.map(warnText).filter(Boolean).join(' ');
                        reihenZeigen();
                    }, w === wahl[p] ? 'border-color:' + GRUEN + ';' : '');
                    b.setAttribute('aria-pressed', w === wahl[p] ? 'true' : 'false');
                    r.appendChild(b);
                });
                reihen.appendChild(r);
            });
            if (vorschau) vorschau.abschnitte(wahl);
        }

        // ---------------------------------------------------------------- 2. Warnhinweise
        box.appendChild(el('div', TITEL, t('tacho_ausbau.warn_titel', 'Warnhinweise im Tacho')));
        box.appendChild(el('p', NOTIZ + 'font-weight:700;', t('tacho_ausbau.warn_ehrlich',
            'Ersetzt keine BYD-Warnung. Nichts blinkt, kein Ton. Ein Wert wird erst nach 10 Sekunden markiert und erst nach 10 Sekunden wieder normal.')));
        var wReifen = schalter(t('tacho_ausbau.w_reifen', 'Reifendruck niedrig'), true, function (v) { setze({ warnReifen: v }); });
        var wAkku = schalter(t('tacho_ausbau.w_akku', 'Akku unter 15 %'), true, function (v) { setze({ warnAkku: v }); });
        var wTempo = schalter(t('tacho_ausbau.w_tempo', 'Tempo über dem Limit (mehr als 5 km/h)'), true, function (v) { setze({ warnTempo: v }); });
        box.appendChild(wReifen.label);
        var grenze = el('div', 'display:flex;align-items:center;flex-wrap:wrap;margin:0 0 6px 40px;font-size:16px;');
        var grenzeText = el('span', 'margin-right:8px;', '');
        grenze.appendChild(grenzeText);
        grenze.appendChild(knopf('−', function () { if (opt) setze({ warnReifenBar: Math.round((opt.warnReifenBar - 0.1) * 10) / 10 }); }, 'min-width:56px;'));
        grenze.appendChild(knopf('+', function () { if (opt) setze({ warnReifenBar: Math.round((opt.warnReifenBar + 0.1) * 10) / 10 }); }, 'min-width:56px;'));
        box.appendChild(grenze);
        box.appendChild(wAkku.label);
        box.appendChild(wTempo.label);

        // ---------------------------------------------------------------- 3. Mittelbildschirm
        box.appendChild(el('div', TITEL, t('tacho_ausbau.mitte_titel', 'Panoptes-Tacho am Mittelbildschirm')));
        box.appendChild(el('p', NOTIZ, t('tacho_ausbau.mitte_lead',
            'Zeigt denselben Tacho hier am großen Bildschirm, mit Knopf zum Schließen. Ohne Kamera und Video. Sinnvoll, wenn der Tacho deines Autos nicht erreichbar ist (z. B. Dolphin Surf).')));
        var mAn = schalter(t('tacho_ausbau.m_an', 'Tacho am Mittelbildschirm erlauben'), false, function (v) { setze({ mitteAn: v }); });
        var mZ = schalter(t('tacho_ausbau.m_zuendung', 'Nach der Zündung von selbst zeigen'), false, function (v) { setze({ mitteNachZuendung: v }); });
        box.appendChild(mAn.label);
        box.appendChild(mZ.label);
        var oeffnen = knopf(t('tacho_ausbau.m_oeffnen', 'Jetzt öffnen'), function () {
            api('POST', '/api/tacho/mitte/oeffnen').then(function (r) {
                mMeldung.textContent = r.ok ? '' : t('tacho_ausbau.m_fehler', 'Ging nicht. Ist „erlauben“ eingeschaltet?');
            });
        });
        box.appendChild(oeffnen);
        var mMeldung = el('div', 'font-size:16px;margin-top:6px;min-height:22px;');
        box.appendChild(mMeldung);

        // ---------------------------------------------------------------- 6. Navi im Tacho (0.1.43.30)
        box.appendChild(el('div', TITEL, t('tacho_ausbau.navi_titel', 'Navi im Tacho (Google Maps, Waze)')));
        box.appendChild(el('p', NOTIZ, t('tacho_ausbau.navi_lead',
            'Zeigt Abbiegepfeil, Entfernung und Straßenname aus Google Maps oder Waze im Panoptes-Tacho, am Fahrerdisplay und am Mittelbildschirm. Ein Tempolimit kommt nur mit, wenn Maps oder Waze es selbst meldet. Alles bleibt im Auto. Die eigene Panoptes-Navigation hat Vorrang.')));
        function zugang() {
            if (!window.AndroidBridge || typeof AndroidBridge.notificationAccessStatus !== 'function') return 'nobridge';
            try { return String(AndroidBridge.notificationAccessStatus() || 'error'); } catch (x) { return 'error'; }
        }
        function zugangOeffnen() {
            if (!window.AndroidBridge || typeof AndroidBridge.openNotificationAccessSettings !== 'function') return 'nobridge';
            try { return String(AndroidBridge.openNotificationAccessSettings() || 'error'); } catch (x) { return 'error'; }
        }
        var nFremd = schalter(t('tacho_ausbau.navi_an', 'Hinweise aus Google Maps und Waze im Tacho zeigen'), false, function (v) {
            if (v && !window.confirm(t('tacho_ausbau.navi_frage',
                'Dafür braucht Panoptes den Android-Benachrichtigungszugriff. Den erteilst du selbst in den Android-Einstellungen. Panoptes liest davon nur Google Maps und Waze. Einschalten und die Einstellung öffnen?'))) {
                nFremd.box.checked = false;
                return;
            }
            setze({ naviFremd: v });
            if (v && zugang() !== 'granted') zugangOeffnen();
        });
        box.appendChild(nFremd.label);
        var nStand = el('div', 'font-size:15px;margin:0 0 6px 40px;opacity:.85;', '');
        box.appendChild(nStand);
        var nOeffnen = knopf(t('tacho_ausbau.navi_zugang_knopf', 'Benachrichtigungszugriff öffnen'), function () {
            var z = zugangOeffnen();
            if (z !== 'ok') nStand.textContent = zugangText(z);
        }, 'margin-left:40px;');
        box.appendChild(nOeffnen);
        function zugangText(z) {
            return z === 'granted' ? t('tacho_ausbau.navi_zugang_ja', 'Benachrichtigungszugriff ist erteilt.')
                : z === 'missing' ? t('tacho_ausbau.navi_zugang_fehlt', 'Benachrichtigungszugriff fehlt noch. Ohne ihn bleibt das Navi-Feld leer.')
                : z === 'unavailable' ? t('tacho_ausbau.navi_zugang_keine_seite', 'Dieses Auto hat keine Android-Seite für den Benachrichtigungszugriff. Dann geht es hier leider nicht.')
                : z === 'nobridge' ? t('tacho_ausbau.navi_zugang_nur_auto', 'Den Zugriff kannst du nur am Autobildschirm erteilen.')
                : t('tacho_ausbau.navi_zugang_unbekannt', 'Stand des Benachrichtigungszugriffs unbekannt.');
        }
        var nBlitzer = schalter(t('tacho_ausbau.blitzer_an', 'Blitzer im Tacho zeigen'), false, function (v) { setze({ blitzerAnzeigen: v }); });
        box.appendChild(nBlitzer.label);
        box.appendChild(el('p', NOTIZ + 'margin-left:40px;', t('tacho_ausbau.blitzer_lead',
            'Nur während einer Blitzer-Warnung und nur, wenn die Blitzer-Warnung selbst eingeschaltet ist. Es gelten dieselben Regeln: nur in Österreich, Daten von OpenStreetMap.')));

        // ---------------------------------------------------------------- 5. HUD-Pfeile (DashCast Nr. 6, inoffiziell)
        box.appendChild(el('div', TITEL, t('tacho_ausbau.hud_titel', 'Abbiegepfeile im Head-up-Display (inoffiziell)')));
        box.appendChild(el('p', NOTIZ + 'font-weight:700;border-left:4px solid var(--status-warning, #FFB547);padding-left:10px;',
            t('tacho_ausbau.hud_warn', 'Inoffiziell: nutzt einen nicht freigegebenen BYD-Weg, auf eigenes Risiko. Nur DiLink 3 und nur bei Autos, die in der geprüften Liste stehen. Bei einem Fehler schaltet es sich sofort ab.')));
        var hud = schalter(t('tacho_ausbau.hud_an', 'Pfeile ins Head-up-Display schicken'), false, function (v) {
            var b = { an: v };
            if (v) {
                if (!window.confirm(t('tacho_ausbau.hud_frage', 'Inoffizieller BYD-Weg, auf eigenes Risiko. Trotzdem einschalten?'))) { hud.box.checked = false; return; }
                b.risikoVerstanden = true;
            }
            api('PUT', '/api/tacho/hud', b).then(function (r) { hudZeigen(r.j); });
        });
        box.appendChild(hud.label);
        var hudStand = el('div', 'font-size:15px;margin:0 0 6px 40px;opacity:.85;', '');
        box.appendChild(hudStand);
        function hudZeigen(j) {
            if (!j) return;
            hud.box.checked = !!j.schalter;
            var g = j.grund || '';
            hudStand.textContent = g === 'aktiv' ? t('tacho_ausbau.hud_aktiv', 'Pfeile werden gerade gesendet.')
                : g === 'nicht_freigegeben' ? t('tacho_ausbau.hud_nicht', 'Bei diesem Auto nicht freigegeben (nur DiLink 3 aus der geprüften Liste).')
                : g === 'fehler_gesperrt' ? t('tacho_ausbau.hud_fehler', 'Nach einem Fehler abgeschaltet. Aus- und wieder einschalten, um es erneut zu versuchen.')
                : '';
        }

        // ---------------------------------------------------------------- 4. Kartenstil
        box.appendChild(el('div', TITEL, t('tacho_ausbau.stil_titel', 'Karte im Tacho')));
        var stilReihe = el('div', 'display:flex;flex-wrap:wrap;');
        box.appendChild(stilReihe);
        var STIL = { auto: t('tacho_ausbau.stil_auto', 'Automatisch (Sonnenstand)'), tag: t('tacho_ausbau.stil_tag', 'Immer hell'),
            nacht: t('tacho_ausbau.stil_nacht', 'Immer dunkel') };

        function optZeigen() {
            if (!opt) return;
            wReifen.box.checked = !!opt.warnReifen;
            wAkku.box.checked = !!opt.warnAkku;
            wTempo.box.checked = !!opt.warnTempo;
            grenzeText.textContent = t('tacho_ausbau.w_grenze', 'Grenze') + ': ' + String(opt.warnReifenBar).replace('.', ',') + ' bar';
            mAn.box.checked = !!opt.mitteAn;
            mZ.box.checked = !!opt.mitteNachZuendung;
            mZ.box.disabled = !opt.mitteAn;
            mZ.label.style.opacity = opt.mitteAn ? '1' : '.5';
            oeffnen.disabled = !opt.mitteAn;
            oeffnen.style.opacity = opt.mitteAn ? '1' : '.5';
            // 0.1.43.30 Navi im Tacho
            nFremd.box.checked = !!opt.naviFremd;
            nBlitzer.box.checked = !!opt.blitzerAnzeigen;
            var z = zugang();
            nStand.textContent = opt.naviFremd ? zugangText(z) : '';
            nOeffnen.style.display = opt.naviFremd && z !== 'granted' && z !== 'nobridge' && z !== 'unavailable' ? '' : 'none';
            stilReihe.innerHTML = '';
            ['auto', 'tag', 'nacht'].forEach(function (s) {
                var b = knopf(STIL[s], function () { setze({ karteStil: s }); }, s === opt.karteStil ? 'border-color:' + GRUEN + ';' : '');
                b.setAttribute('aria-pressed', s === opt.karteStil ? 'true' : 'false');
                stilReihe.appendChild(b);
            });
        }

        function setze(teil) {
            api('PUT', '/api/tacho/optionen', teil).then(function (r) {
                if (r.j && r.j.warnReifen !== undefined) opt = r.j;
                optZeigen();
            });
        }

        function laden() {
            api('GET', '/api/tacho/abschnitte').then(function (r) {
                if (!r.ok) return;
                stand.imStand = !!r.j.imStand;
                if (r.j.wahl && !laden.einmal) { wahl = r.j.wahl; laden.einmal = true; reihenZeigen(); }
                zeigeSperre();
            });
            api('GET', '/api/tacho/optionen').then(function (r) {
                if (r.ok) { opt = r.j; optZeigen(); }
            });
            api('GET', '/api/tacho/hud').then(function (r) { if (r.ok) hudZeigen(r.j); });
        }

        hoehe();
        vorschau = T.create(cv, { design: T.ABSCHNITTE });
        reihenZeigen();
        var tick = function () {
            var d = T.demo((Date.now() - start) / 1000);
            d.design = T.ABSCHNITTE;
            vorschau.setze(d);
        };
        tick();
        var k = 0;
        takt = setInterval(function () {
            if (document.hidden) return;
            tick();
            if (++k % 10 === 0) laden();
        }, 500);
        zeigeSperre();
        laden();
    }

    function boot() {
        var box = document.getElementById('tachoAusbau');
        if (box && !box.childNodes.length) mount(box);
    }
    if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', boot);
    else boot();
})();
