/**
 * Panoptes – Fern-Vollzugriff (07.12.2026, KONZEPT_BESITZER_VOLLZUGRIFF).
 *
 *   PanoptesFernvoll.stand()            Promise<{schalter, telegram, voll, anfragbar, sitzungen?…}> (GET /api/fernvoll/stand)
 *   PanoptesFernvoll.knopf(container)   Knopf „Vollzugriff anfragen“ (nur wenn anfragbar), öffnet den Zahlenabgleich
 *   PanoptesFernvoll.beiSperre(antwort, container)
 *                                       403 nur_auto_oder_pin mit {vollzugriff:true} → Knopf in die gesperrte Karte
 *   PanoptesFernvoll.anfragen()         Zahlenabgleich über Telegram, danach Seite neu laden
 *   PanoptesFernvoll.abmelden()         eigene Vollzugriff-Sitzung beenden
 *   PanoptesFernvoll.karte(el)          Karte in system.html: Schalter, aktive Sitzungen, Widerrufen
 *
 * Wird von app-shell.js auf jeder Seite geladen; zeigt bei aktivem Vollzugriff ein schmales Band oben. ES5.
 */
(function () {
    'use strict';
    if (window.PanoptesFernvoll) return;

    function T(k, fb, vars) {
        var s = null;
        try { if (window.BYD && BYD.i18n && BYD.i18n.t) { var v = BYD.i18n.t(k, vars); if (v && v !== k) s = v; } } catch (e) {}
        s = s || fb;
        if (vars) for (var n in vars) if (vars.hasOwnProperty(n)) s = s.split('{' + n + '}').join(vars[n]);
        return s;
    }
    function el(tag, cls, txt) { var e = document.createElement(tag); if (cls) e.className = cls; if (txt != null) e.textContent = txt; return e; }
    function jwt() {
        try { var l = localStorage.getItem('byd_jwt'); if (l) return l; } catch (e) {}
        var m = document.cookie.match(/(?:^|;\s*)byd_session=([^;]+)/);
        return m ? m[1] : null;
    }
    function api(methode, pfad, rumpf) {
        var h = { 'Content-Type': 'application/json' };
        var j = jwt();
        if (j) h.Authorization = 'Bearer ' + j;
        return fetch(pfad, { method: methode, headers: h, cache: 'no-store', credentials: 'same-origin',
            body: rumpf == null ? undefined : JSON.stringify(rumpf) })
            .then(function (r) { return r.json().catch(function () { return {}; }).then(function (d) { d._status = r.status; return d; }); });
    }
    function zeit(ms) {
        try { return new Date(ms).toLocaleString([], { day: '2-digit', month: '2-digit', hour: '2-digit', minute: '2-digit' }); }
        catch (e) { return String(ms); }
    }
    function wegText(w) {
        return w === 'handy' ? T('fernvoll.weg_handy', 'Besitzer-Handy') : T('fernvoll.weg_telegram', 'Telegram');
    }

    var standCache = null;
    function stand(neu) {
        if (!standCache || neu) {
            standCache = api('GET', '/api/fernvoll/stand').then(function (d) { return d && d.ok ? d : { ok: false }; },
                function () { return { ok: false }; });
        }
        return standCache;
    }

    // ------------------------------------------------------------------ Zahlenabgleich (Overlay)

    var timer = null;
    function overlay() {
        var o = document.getElementById('pnFernvollOverlay');
        if (o) return o;
        o = el('div');
        o.id = 'pnFernvollOverlay';
        o.setAttribute('role', 'dialog');
        o.style.cssText = 'position:fixed;top:0;left:0;right:0;bottom:0;z-index:10050;background:rgba(0,0,0,.55);display:flex;align-items:center;'
            + 'justify-content:center;padding:16px;';
        var box = el('div', 'card');
        box.style.cssText = 'max-width:420px;width:100%;padding:20px;';
        box.appendChild(el('div', 'card-title', T('fernvoll.anfrage_titel', 'Vollzugriff anfragen')));
        var txt = el('p', 'sys-note', '');
        txt.id = 'pnFvText';
        box.appendChild(txt);
        var zahl = el('div', '', '');
        zahl.id = 'pnFvZahl';
        zahl.style.cssText = 'font:700 44px/1.2 var(--family-display, monospace);letter-spacing:.15em;text-align:center;margin:12px 0;';
        box.appendChild(zahl);
        var zu = el('button', 'btn btn-secondary', T('fernvoll.abbrechen', 'Abbrechen'));
        zu.type = 'button';
        zu.onclick = schliessen;
        box.appendChild(zu);
        o.appendChild(box);
        document.body.appendChild(o);
        return o;
    }
    function schliessen() {
        if (timer) clearTimeout(timer);
        timer = null;
        var o = document.getElementById('pnFernvollOverlay');
        if (o && o.parentNode) o.parentNode.removeChild(o);
    }
    function zeige(text, zahl) {
        overlay();
        document.getElementById('pnFvText').textContent = text;
        document.getElementById('pnFvZahl').textContent = zahl || '';
    }

    function anfragen() {
        zeige(T('fernvoll.frage_laeuft', 'Anfrage wird gesendet …'), '');
        return fetch('/auth/telegram/anfrage', { method: 'POST', headers: { 'Content-Type': 'application/json' },
            body: JSON.stringify({ voll: true }) })
            .then(function (r) { return r.json().catch(function () { return {}; }); })
            .then(function (d) {
                if (!d.ok) {
                    var g = d.grund || '';
                    zeige(g === 'vollzugriff_aus' ? T('fernvoll.aus_text', 'Fernvollzugriff ist ausgeschaltet. Einschalten geht nur am Auto oder mit dem Zugangscode.')
                        : g === 'kein_telegram' ? T('fernvoll.kein_telegram', 'Telegram ist am Auto nicht eingerichtet.')
                        : g === 'gesperrt' ? T('fernvoll.gesperrt', 'Nach einer falschen Zahl sind Anfragen für kurze Zeit gesperrt.')
                        : g === 'ratenlimit' || g === 'zu_viele_offen' ? T('fernvoll.limit', 'Zu viele Anfragen. Bitte später noch einmal.')
                        : T('fernvoll.fehler', 'Das hat nicht geklappt. Bitte noch einmal.'), '');
                    return;
                }
                zeige(T('fernvoll.zahl_text', 'Tippe in Telegram genau diese Zahl. Eine falsche Zahl lehnt ab und sperrt kurz.'), d.pruefzahl);
                warten(d.id);
            }, function () { zeige(T('fernvoll.fehler', 'Das hat nicht geklappt. Bitte noch einmal.'), ''); });
    }
    function warten(id) {
        timer = setTimeout(function () {
            fetch('/auth/telegram/abholen?id=' + encodeURIComponent(id), { cache: 'no-store', credentials: 'same-origin' })
                .then(function (r) { return r.json().catch(function () { return {}; }).then(function (d) { d._s = r.status; return d; }); })
                .then(function (d) {
                    var s = d.status || '';
                    if (s === 'erlaubt') {
                        var m = document.cookie.match(/(?:^|;\s*)byd_session=([^;]+)/);
                        if (m) { try { localStorage.setItem('byd_jwt', m[1]); } catch (e) {} }
                        zeige(T('fernvoll.erlaubt', 'Vollzugriff aktiv. Die Seite lädt neu.'), '');
                        setTimeout(function () { location.reload(); }, 600);
                        return;
                    }
                    if (s === 'abgelehnt') return zeige(T('fernvoll.abgelehnt', 'Abgelehnt.'), '');
                    if (s === 'abgelaufen' || s === 'abgeholt' || s === 'unbekannt' || d._s === 404 || d._s === 410) {
                        return zeige(T('fernvoll.abgelaufen', 'Die Anfrage ist abgelaufen. Bitte neu anfragen.'), '');
                    }
                    warten(id);
                }, function () { warten(id); });
        }, 2000);
    }

    // ------------------------------------------------------------------ Knopf für gesperrte Karten

    function knopf(container) {
        if (!container) return;
        stand().then(function (s) {
            if (!s.anfragbar || container.querySelector('.pn-fernvoll-knopf')) return;
            var b = el('button', 'btn btn-secondary pn-fernvoll-knopf', T('fernvoll.anfragen', 'Vollzugriff anfragen'));
            b.type = 'button';
            b.style.marginTop = '10px';
            b.onclick = anfragen;
            container.appendChild(b);
        });
    }
    function beiSperre(antwort, container) {
        if (antwort && antwort.grund === 'nur_auto_oder_pin' && antwort.vollzugriff) knopf(container);
    }

    // ------------------------------------------------------------------ Band + Abmelden

    function abmelden() {
        return api('POST', '/api/fernvoll/abmelden', {}).then(function () {
            try { localStorage.removeItem('byd_jwt'); } catch (e) {}
            location.href = '/login.html';
        });
    }
    function band() {
        stand().then(function (s) {
            if (!s.voll || document.getElementById('pnFernvollBand')) return;
            var b = el('div');
            b.id = 'pnFernvollBand';
            b.setAttribute('role', 'status');
            b.style.cssText = 'position:fixed;left:50%;transform:translateX(-50%);bottom:8px;z-index:10040;'
                + 'background:var(--warning, #b26a00);color:#fff;border-radius:999px;padding:6px 14px;font-size:13px;'
                + 'display:flex;gap:10px;align-items:center;box-shadow:0 2px 8px rgba(0,0,0,.3);';
            b.appendChild(el('span', '', T('fernvoll.band', 'Vollzugriff aus der Ferne aktiv')));
            var a = el('button', '', T('fernvoll.abmelden', 'Abmelden'));
            a.type = 'button';
            a.style.cssText = 'background:transparent;border:1px solid #fff;color:#fff;border-radius:999px;padding:2px 10px;cursor:pointer;';
            a.onclick = abmelden;
            b.appendChild(a);
            document.body.appendChild(b);
        });
    }

    // ------------------------------------------------------------------ Karte in system.html

    function karte(inhalt) {
        if (!inhalt) return;
        stand(true).then(function (s) {
            inhalt.innerHTML = '';
            if (!s.ok) { inhalt.appendChild(el('p', 'sys-note', T('fernvoll.nicht_verfuegbar', 'Nur am Auto oder mit Anmeldung.'))); return; }
            inhalt.appendChild(el('p', 'sys-note', T('fernvoll.erklaerung',
                'Erlaubt dir aus der Ferne alles wie mit dem Zugangscode: per Telegram mit Zahlenabgleich oder vom Besitzer-Handy mit Fingerabdruck. Gilt bis zum Widerruf. Nicht erlaubt bleiben: Sicherung, Telegram-Einrichtung und alles, was nur am Autobildschirm geht.')));
            var zeile = el('div');
            zeile.style.cssText = 'display:flex;align-items:center;gap:12px;margin:10px 0;';
            var cb = el('input');
            cb.type = 'checkbox';
            cb.id = 'pnFvSchalter';
            cb.checked = !!s.schalter;
            // Einschalten nur am Auto oder mit Zugangscode; Ausschalten auch aus einer Vollzugriff-Sitzung
            cb.disabled = !(s.darfEinschalten || (s.darfVerwalten && s.schalter));
            var lb = el('label', '', T('fernvoll.schalter', 'Fernvollzugriff erlauben'));
            lb.htmlFor = 'pnFvSchalter';
            zeile.appendChild(cb);
            zeile.appendChild(lb);
            inhalt.appendChild(zeile);
            cb.onchange = function () {
                var an = cb.checked;
                if (!an && s.voll && !confirm(T('fernvoll.aus_frage', 'Ausschalten beendet alle Vollzugriff-Sitzungen, auch diese. Weiter?'))) {
                    cb.checked = true;
                    return;
                }
                api('POST', '/api/fernvoll/schalter', { an: an }).then(function (d) {
                    if (d._status === 200 && s.voll && !an) { location.href = '/login.html'; return; }
                    karte(inhalt);
                });
            };
            if (!s.darfEinschalten && !s.schalter) {
                inhalt.appendChild(el('p', 'sys-note', T('fernvoll.nur_am_auto', 'Einschalten geht nur am Autobildschirm oder mit dem Zugangscode.')));
            }
            if (s.gesperrtBis) {
                inhalt.appendChild(el('p', 'sys-note', T('fernvoll.gesperrt_bis', 'Nach einer falschen Zahl gesperrt bis {zeit}.', { zeit: zeit(s.gesperrtBis) })));
            }
            if (!s.darfVerwalten) { knopf(inhalt); return; }
            var liste = s.sitzungen || [];
            inhalt.appendChild(el('div', 'sys-name', T('fernvoll.sitzungen', 'Aktive Sitzungen')));
            if (!liste.length) inhalt.appendChild(el('p', 'sys-note', T('fernvoll.keine', 'Keine.')));
            liste.forEach(function (x) {
                var r = el('div', 'sys-row');
                r.style.cssText = 'display:flex;justify-content:space-between;align-items:center;gap:8px;padding:6px 0;';
                var t = el('div', '', wegText(x.weg) + ' · ' + (x.name || '?') + (x.ich ? ' · ' + T('fernvoll.diese', 'diese Sitzung') : ''));
                t.appendChild(el('div', 'sys-note', T('fernvoll.seit', 'seit {seit}, zuletzt {zuletzt}', { seit: zeit(x.seit), zuletzt: zeit(x.zuletzt) })));
                var w = el('button', 'btn btn-secondary', T('fernvoll.widerrufen', 'Widerrufen'));
                w.type = 'button';
                w.onclick = function () {
                    api('POST', '/api/fernvoll/widerrufen', { sid: x.sid }).then(function () {
                        if (x.ich) { try { localStorage.removeItem('byd_jwt'); } catch (e) {} location.href = '/login.html'; return; }
                        karte(inhalt);
                    });
                };
                r.appendChild(t);
                r.appendChild(w);
                inhalt.appendChild(r);
            });
        });
    }

    window.PanoptesFernvoll = { stand: stand, knopf: knopf, beiSperre: beiSperre, anfragen: anfragen, abmelden: abmelden, karte: karte };

    function start() {
        band();
        var k = document.getElementById('fernvollInhalt');
        if (k) karte(k);
    }
    if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', start);
    else start();
})();
