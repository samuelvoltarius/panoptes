/**
 * Panoptes — Sprache über die Cloud (eigener Schlüssel, BYOK). In Einstellungen → Alle Einstellungen → Datenfreigaben,
 * unter dem Sprachmodell. Nur am Autobildschirm (der Kern lässt nur die Panoptes-App direkt am Auto zu).
 *
 *   GET  /api/sprache/v1/cloud  → {stt, tts, freigabe[], schluesselGesetzt{}, standort{}, openaiEu, Modelle, Stimmen,
 *                                  sttBereit, ttsBereit, befehle, weckwort, zaehler{monat, sttSekunden, ttsZeichen}}
 *   POST /api/sprache/v1/cloud  {stt?, tts?, freigabe?, schluessel?{anbieter: text}, schluesselLoeschen?[], openaiEu?,
 *                                 openaiSttModell?, openaiTtsModell?, openaiStimme?, minimaxTtsModell?, minimaxStimme?}
 *   POST /api/sprache/v1/cloud  {weckwort: true|false}  bzw.  {fragPanoptesModell: id}
 *   POST /api/sprache/v1/modelle {anbieter, zweck: stt|tts|chat} → {modelle[{id, abschaltung?}], stimmen?[{id,name}],
 *                                 quelle: anbieter|liste, stand?}  (Abruf im Kern mit dem gespeicherten Schlüssel)
 *
 * Schlüssel: nur setzen oder löschen, nie anzeigen (der Kern gibt ihn nie heraus). Ab Werk ist alles aus; ein Anbieter
 * geht nur mit Freigabe seines Datenstandorts. ES5 (WebView 74).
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
    var KNOPF = 'min-height:56px;padding:10px 16px;font-size:17px;font-weight:700;border-radius:12px;cursor:pointer;margin:6px 8px 0 0;'
        + 'border:2px solid var(--border-default, var(--outline-variant));background:var(--bg-elevated, var(--surface-container));'
        + 'color:var(--text-primary, var(--on-surface));';
    var FELD = 'min-height:48px;padding:8px 12px;font-size:17px;border-radius:10px;width:100%;box-sizing:border-box;margin:4px 0;'
        + 'border:2px solid var(--border-default, var(--outline-variant));background:var(--bg-elevated, var(--surface-container));'
        + 'color:var(--text-primary, var(--on-surface));';
    var PFAD = '/api/sprache/v1/cloud';
    var MODELLE = '/api/sprache/v1/modelle';
    var ANBIETER = ['openai', 'minimax'];
    var NAMEN = { openai: 'OpenAI', minimax: 'MiniMax' };

    function api(methode, body, pfad) {
        var o = { method: methode, cache: 'no-store', headers: { 'Content-Type': 'application/json' } };
        if (body) o.body = JSON.stringify(body);
        return fetch(pfad || PFAD, o).then(function (r) {
            return r.json().then(function (j) { return { status: r.status, j: j || {} }; },
                function () { return { status: r.status, j: {} }; });
        });
    }

    function fehlerText(g) {
        if (g === 'freigabe_fehlt') return t('spracheCloud.fehler_freigabe', 'Bitte zuerst den Datenstandort erlauben.');
        if (g === 'schluessel_schutz') return t('spracheCloud.fehler_schutz', 'Der Schlüssel konnte auf diesem Gerät nicht geschützt werden. Er wurde nicht gespeichert.');
        if (g === 'schalter_aus') return t('spracheCloud.befehle_aus', 'Zuerst „Sprachbefehle (offline)“ einschalten.');
        if (g === 'nicht_app' || g === 'nicht_lokal') return t('spracheCloud.nur_am_auto', 'Das geht nur hier am Autobildschirm.');
        if (g === 'netz' || g === 'anbieter' || g === 'anbieter_antwort') return t('spracheCloud.fehler_netz', 'Liste nicht geladen (Internet?). Die bisherige Wahl bleibt.');
        if (g === 'anbieter_schluessel') return t('spracheCloud.fehler_schluessel', 'Der Anbieter lehnt den Schlüssel ab. Die bisherige Wahl bleibt.');
        if (g === 'anbieter_limit') return t('spracheCloud.fehler_netz', 'Liste nicht geladen (Internet?). Die bisherige Wahl bleibt.');
        if (g === 'kein_schluessel') return t('spracheCloud.kein_schluessel', 'Dafür fehlt ein Schlüssel.');
        if (g === 'nicht_unterstuetzt') return t('spracheCloud.nicht_unterstuetzt', 'Für diesen Anbieter gibt es keine Liste.');
        return t('spracheCloud.fehler', 'Speichern hat nicht geklappt.');
    }

    function haken(text, an) {
        var l = el('label', 'display:flex;align-items:center;gap:12px;min-height:48px;font-size:17px;cursor:pointer;');
        var c = el('input');
        c.type = 'checkbox';
        c.checked = !!an;
        c.style.cssText = 'width:28px;height:28px;flex:none;';
        l.appendChild(c);
        l.appendChild(el('span', '', text));
        return { box: l, c: c };
    }

    function auswahl(wert) {
        var s = el('select', FELD);
        var werte = [['aus', t('spracheCloud.aus', 'Aus (nur offline)')], ['openai', 'OpenAI'], ['minimax', 'MiniMax']];
        for (var i = 0; i < werte.length; i++) {
            var o = el('option', '', werte[i][1]);
            o.value = werte[i][0];
            s.appendChild(o);
        }
        s.value = wert || 'aus';
        return s;
    }

    function textFeld(wert, platz, art) {
        var f = el('input', FELD);
        f.type = art || 'text';
        f.value = wert || '';
        f.setAttribute('autocomplete', 'off');
        f.setAttribute('autocapitalize', 'off');
        f.setAttribute('spellcheck', 'false');
        if (platz) f.placeholder = platz;
        return f;
    }

    function datum(iso) {
        var m = /^(\d{4})-(\d{2})-(\d{2})/.exec(iso || '');
        return m ? m[3] + '.' + m[2] + '.' + m[1] : (iso || '');
    }

    /** Knopf „Modelle laden“ + Liste zum Antippen. waehle(id, art) speichert; art = 'modell' | 'stimme'. */
    function modellWahl(anbieter, zweck, meld, waehle) {
        var w = el('div', 'margin-top:6px;');
        var k = el('button', KNOPF, t('spracheCloud.modelle_laden', 'Modelle laden'));
        k.type = 'button';
        var liste = el('div', 'display:flex;flex-wrap:wrap;margin-top:4px;');
        w.appendChild(k);
        w.appendChild(liste);
        function chip(text, auswahl) {
            var c = el('button', KNOPF + 'min-height:48px;font-weight:400;', text);
            c.type = 'button';
            c.onclick = auswahl;
            liste.appendChild(c);
        }
        k.onclick = function () {
            liste.textContent = '';
            api('POST', { anbieter: anbieter, zweck: zweck }, MODELLE).then(function (x) {
                if (x.status !== 200) { meld.textContent = fehlerText(x.j.grund); return; }
                meld.textContent = x.j.quelle === 'liste'
                    ? t('spracheCloud.liste_stand', 'Liste aus der Doku, Stand {datum}').replace('{datum}', datum(x.j.stand)) : '';
                var m = x.j.modelle || [];
                for (var i = 0; i < m.length; i++) {
                    (function (e) {
                        chip(e.id + (e.abschaltung ? ' – ' + t('spracheCloud.endet', 'endet {datum}').replace('{datum}', datum(e.abschaltung)) : ''),
                            function () { waehle(e.id, 'modell'); });
                    })(m[i]);
                }
                var s = x.j.stimmen || [];
                if (s.length) liste.appendChild(el('div', 'width:100%;font-size:14px;margin-top:6px;', t('spracheCloud.stimmen', 'Stimmen')));
                for (var j = 0; j < s.length; j++) {
                    (function (e) { chip(e.name && e.name !== e.id ? e.name + ' (' + e.id + ')' : e.id, function () { waehle(e.id, 'stimme'); }); })(s[j]);
                }
            }, function () { meld.textContent = fehlerText('netz'); });
        };
        return w;
    }

    function mount(box) {
        var stand = null;
        var inhalt = el('div');
        var meld = el('div', 'font-size:15px;margin-top:8px;min-height:20px;');
        box.appendChild(el('div', 'font-size:17px;font-weight:700;margin:6px 0;', t('spracheCloud.titel', 'Sprache über die Cloud (eigener Schlüssel)')));
        box.appendChild(el('div', 'font-size:15px;line-height:1.5;opacity:.85;', t('spracheCloud.lead',
            'Freiwillig. Ohne Cloud erkennt Panoptes feste Befehle ohne Internet. Mit Cloud versteht es mehr und spricht Antworten aus. Dafür brauchst du einen eigenen Schlüssel beim Anbieter; die Kosten trägst du selbst.')));
        box.appendChild(inhalt);
        box.appendChild(meld);

        function zeichne(s) {
            stand = s;
            inhalt.textContent = '';
            meld.textContent = '';

            // Weckwort (nur mit Sprachbefehlen)
            var w = haken(t('spracheCloud.weckwort', 'Weckwort „Hallo Auto“ erlauben'), s.weckwort);
            w.c.disabled = !s.befehle && !s.weckwort;
            w.c.onchange = function () {
                api('POST', { weckwort: w.c.checked }).then(function (x) {
                    if (x.status === 200) zeichne(x.j); else { meld.textContent = fehlerText(x.j.grund); w.c.checked = !w.c.checked; }
                }, function () { meld.textContent = fehlerText(); });
            };
            inhalt.appendChild(w.box);
            inhalt.appendChild(el('div', 'font-size:14px;opacity:.8;margin:-4px 0 8px 40px;', s.befehle
                ? t('spracheCloud.weckwort_hilfe', 'Das Mikrofon hört nur im Auto und erst, wenn du im Sprachfenster „Auf „Hallo Auto“ hören“ tippst.')
                : t('spracheCloud.befehle_aus', 'Zuerst „Sprachbefehle (offline)“ einschalten.')));

            // Anbieter je Stufe
            var sttWahl = auswahl(s.stt), ttsWahl = auswahl(s.tts);
            inhalt.appendChild(el('div', 'font-weight:700;margin-top:10px;', t('spracheCloud.stt', 'Spracherkennung') + ' – '
                + (s.sttBereit ? t('spracheCloud.bereit', 'bereit') : t('spracheCloud.nicht_bereit', 'nicht bereit'))));
            inhalt.appendChild(sttWahl);
            inhalt.appendChild(el('div', 'font-weight:700;margin-top:10px;', t('spracheCloud.tts', 'Sprachausgabe') + ' – '
                + (s.ttsBereit ? t('spracheCloud.bereit', 'bereit') : t('spracheCloud.nicht_bereit', 'nicht bereit'))));
            inhalt.appendChild(ttsWahl);

            // Je Anbieter: Datenstandort-Freigabe, Schlüssel, Modelle, Stimme
            var teile = {};
            var reihe = s.fragPanoptesMinimax ? ['minimax', 'openai'] : ANBIETER;
            for (var i = 0; i < reihe.length; i++) {
                var a = reihe[i];
                var kasten = el('div', 'margin-top:14px;padding:12px;border-radius:12px;border:1px solid var(--border-default, var(--outline-variant));');
                kasten.appendChild(el('div', 'font-weight:700;font-size:17px;', NAMEN[a]));
                var frei = haken(t('spracheCloud.freigabe', 'Ich erlaube, dass Ton und Text an {anbieter} gehen.').replace('{anbieter}', NAMEN[a]),
                    (s.freigabe || []).indexOf(a) >= 0);
                kasten.appendChild(frei.box);
                kasten.appendChild(el('div', 'font-size:14px;margin:-4px 0 6px 40px;' + (a === 'minimax' ? 'color:var(--status-warning, var(--status-error));font-weight:700;' : 'opacity:.8;'),
                    a === 'minimax' ? t('spracheCloud.standort_minimax', 'Server außerhalb der EU.')
                        : t('spracheCloud.standort_openai', 'Server in den USA. Mit „EU-Server“ verarbeitet OpenAI in der EU.')));
                if (a === 'minimax') {
                    kasten.appendChild(el('div', 'font-size:14px;margin:0 0 6px 40px;opacity:.85;', t('spracheCloud.freigabe_minimax_hilfe',
                        'Bisher gingen nur die Texte von „Frag Panoptes“ an MiniMax. Mit dieser Freigabe geht auch deine Stimme dorthin, wenn du sprichst. Ohne Haken bleibt es wie bisher.')));
                }
                var fp = null;
                if (a === 'minimax' && s.fragPanoptesMinimax) {
                    fp = haken(t('spracheCloud.frag_panoptes_schluessel', 'Schlüssel von „Frag Panoptes“ verwenden'), s.minimaxVonFragPanoptes);
                    kasten.appendChild(fp.box);
                    kasten.appendChild(el('div', 'font-size:14px;margin:-4px 0 6px 40px;opacity:.8;', t('spracheCloud.frag_panoptes_schluessel_hilfe',
                        'Dein MiniMax-Schlüssel aus „Frag Panoptes“ wird mitbenutzt. Er bleibt verschlüsselt im Auto. Ein eigener Schlüssel unten ist nur der Ausweich.')));
                }
                var gesetzt = a === 'minimax' && s.fragPanoptesMinimax ? s.minimaxEigenerSchluessel : (s.schluesselGesetzt && s.schluesselGesetzt[a]);
                kasten.appendChild(el('div', 'font-size:15px;margin-top:6px;', gesetzt
                    ? t('spracheCloud.schluessel_gesetzt', 'Schlüssel ist gespeichert (wird nie angezeigt).')
                    : t('spracheCloud.schluessel_fehlt', 'Kein Schlüssel gespeichert.')));
                var schl = textFeld('', t('spracheCloud.schluessel_platz', 'Neuen Schlüssel einfügen'), 'password');
                kasten.appendChild(schl);
                var loeschen = null;
                if (gesetzt) {
                    loeschen = el('button', KNOPF, t('spracheCloud.schluessel_loeschen', 'Schlüssel löschen'));
                    loeschen.type = 'button';
                    kasten.appendChild(loeschen);
                }
                var t1 = { frei: frei.c, schl: schl, loeschen: loeschen, fp: fp ? fp.c : null };
                if (a === 'openai') {
                    var eu = haken(t('spracheCloud.eu', 'EU-Server verwenden'), s.openaiEu);
                    kasten.appendChild(eu.box);
                    t1.eu = eu.c;
                    kasten.appendChild(el('div', 'font-size:14px;', t('spracheCloud.modell_stt', 'Modell Erkennung')));
                    t1.sttModell = textFeld(s.openaiSttModell);
                    kasten.appendChild(t1.sttModell);
                    kasten.appendChild(el('div', 'font-size:14px;', t('spracheCloud.modell_tts', 'Modell Sprache')));
                    t1.ttsModell = textFeld(s.openaiTtsModell);
                    kasten.appendChild(t1.ttsModell);
                    kasten.appendChild(el('div', 'font-size:14px;', t('spracheCloud.stimme', 'Stimme')));
                    t1.stimme = textFeld(s.openaiStimme);
                    kasten.appendChild(t1.stimme);
                    kasten.appendChild(modellWahl('openai', 'stt', meld, (function (x) {
                        return function (id) { x.sttModell.value = id; senden(null); };
                    })(t1)));
                    kasten.appendChild(modellWahl('openai', 'tts', meld, (function (x) {
                        return function (id, art) { if (art === 'stimme') x.stimme.value = id; else x.ttsModell.value = id; senden(null); };
                    })(t1)));
                } else {
                    kasten.appendChild(el('div', 'font-size:14px;', t('spracheCloud.modell_tts', 'Modell Sprache')));
                    t1.ttsModell = textFeld(s.minimaxTtsModell);
                    kasten.appendChild(t1.ttsModell);
                    kasten.appendChild(el('div', 'font-size:14px;', t('spracheCloud.stimme', 'Stimme')));
                    t1.stimme = textFeld(s.minimaxStimme);
                    kasten.appendChild(t1.stimme);
                    kasten.appendChild(modellWahl('minimax', 'tts', meld, (function (x) {
                        return function (id, art) { if (art === 'stimme') x.stimme.value = id; else x.ttsModell.value = id; senden(null); };
                    })(t1)));
                }
                teile[a] = t1;
                inhalt.appendChild(kasten);
            }

            // Verstehen (Frag Panoptes): Anbieter und Modell, Liste zum Antippen; Schlüssel bleibt im Auto
            var v = s.verstehen || {};
            var vk = el('div', 'margin-top:14px;padding:12px;border-radius:12px;border:1px solid var(--border-default, var(--outline-variant));');
            vk.appendChild(el('div', 'font-weight:700;font-size:17px;', t('spracheCloud.verstehen', 'Verstehen (Frag Panoptes)')));
            if (v.an) {
                vk.appendChild(el('div', 'font-size:15px;', (v.minimax ? 'MiniMax' : (v.anbieter || '')) + ' – '
                    + t('spracheCloud.modell_aktuell', 'Aktuell: {modell}').replace('{modell}', v.modell || '–')));
                vk.appendChild(modellWahl(v.minimax ? 'minimax' : v.anbieter, 'chat', meld, function (id) {
                    api('POST', { fragPanoptesModell: id }).then(function (r) {
                        if (r.status === 200) { zeichne(r.j); meld.textContent = t('spracheCloud.gespeichert', 'Gespeichert.'); }
                        else meld.textContent = fehlerText(r.j.grund);
                    }, function () { meld.textContent = fehlerText(); });
                }));
            } else {
                vk.appendChild(el('div', 'font-size:15px;', t('spracheCloud.verstehen_aus', '„Frag Panoptes“ ist nicht eingerichtet.')));
            }
            inhalt.appendChild(vk);

            // Kostenzähler
            var z = s.zaehler || {};
            inhalt.appendChild(el('div', 'font-size:15px;margin-top:12px;', t('spracheCloud.zaehler',
                'Diesen Monat: {min} min Spracherkennung, {zeichen} Zeichen Sprachausgabe')
                .replace('{min}', String(Math.ceil((z.sttSekunden || 0) / 60))).replace('{zeichen}', String(z.ttsZeichen || 0))));
            inhalt.appendChild(el('div', 'font-size:14px;opacity:.8;', t('spracheCloud.zaehler_hinweis',
                'Gezählt wird nur, was über die Cloud ging. Den Preis nennt dein Anbieter.')));

            var speichern = el('button', KNOPF, t('spracheCloud.speichern', 'Speichern'));
            speichern.type = 'button';
            inhalt.appendChild(speichern);

            function senden(extra) {
                var body = { stt: sttWahl.value, tts: ttsWahl.value, freigabe: [], schluessel: {} };
                for (var i = 0; i < ANBIETER.length; i++) {
                    var a = ANBIETER[i], x = teile[a];
                    if (x.frei.checked) body.freigabe.push(a);
                    if (x.schl.value.trim()) body.schluessel[a] = x.schl.value.trim();
                }
                body.openaiEu = teile.openai.eu.checked;
                if (teile.minimax.fp) body.minimaxVonFragPanoptes = teile.minimax.fp.checked;
                body.openaiSttModell = teile.openai.sttModell.value.trim();
                body.openaiTtsModell = teile.openai.ttsModell.value.trim();
                body.openaiStimme = teile.openai.stimme.value.trim();
                body.minimaxTtsModell = teile.minimax.ttsModell.value.trim();
                body.minimaxStimme = teile.minimax.stimme.value.trim();
                if (extra) for (var k in extra) if (Object.prototype.hasOwnProperty.call(extra, k)) body[k] = extra[k];
                api('POST', body).then(function (r) {
                    // Klartext sofort aus den Feldern, egal wie es ausging
                    for (var i = 0; i < ANBIETER.length; i++) teile[ANBIETER[i]].schl.value = '';
                    if (r.status === 200) { zeichne(r.j); meld.textContent = t('spracheCloud.gespeichert', 'Gespeichert.'); }
                    else meld.textContent = fehlerText(r.j.grund);
                }, function () { meld.textContent = fehlerText(); });
            }
            speichern.onclick = function () { senden(null); };
            for (var j = 0; j < ANBIETER.length; j++) {
                (function (a) {
                    if (teile[a].loeschen) teile[a].loeschen.onclick = function () { senden({ schluesselLoeschen: [a] }); };
                })(ANBIETER[j]);
            }
        }

        api('GET').then(function (x) {
            if (x.status === 200) zeichne(x.j);
            else meld.textContent = fehlerText(x.j.grund);
        }, function () { meld.textContent = fehlerText(); });
    }

    function boot() {
        var box = document.getElementById('spracheCloud');
        if (box && !box.childNodes.length) mount(box);
    }
    if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', boot);
    else boot();
})();
