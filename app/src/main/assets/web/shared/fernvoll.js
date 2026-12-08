/**
 * Panoptes – Fern-Vollzugriff, einfach (0.1.43.36, KONZEPT_FERNVOLL_EINFACH; zuerst 0.1.43.35).
 *
 *   PanoptesFernvoll.stand()            Promise<{schalter, telegram, voll, …}> (GET /api/fernvoll/stand)
 *   PanoptesFernvoll.holen()            „Vollzugriff holen“: sagt in einem Satz, was zu tun ist, und schickt gleich die
 *                                       Telegram-Nachricht „bist du das?“ los (falls Telegram eingerichtet ist)
 *   PanoptesFernvoll.beiSperre(antwort, container)
 *                                       Rückwärts-Kompatibilität: Knopf „Vollzugriff holen“ in einen eigenen Hinweis
 *   PanoptesFernvoll.abmelden()         eigene Vollzugriff-Sitzung beenden
 *   PanoptesFernvoll.karte(el)          Karte auf system.html: Schalter, angemeldete Geräte, Abmelden
 *   PanoptesFernvoll.frage()            Einmal-Frage am Autobildschirm („Willst du dein Auto auch vom Handy und PC aus
 *                                       komplett steuern?“) – der Server sagt, ob sie dran ist (nur am Auto, im Stand)
 *
 * Wird von app-shell.js auf jeder Seite außer der Anmeldung geladen. Keine Fachwörter in der Oberfläche. ES5.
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
        try { return new Date(ms).toLocaleString((window.BYD && BYD.i18n && BYD.i18n.getLang && BYD.i18n.getLang()) || 'de', { day: '2-digit', month: '2-digit', hour: '2-digit', minute: '2-digit' }); }
        catch (e) { return String(ms); }
    }
    function wegText(w) {
        return w === 'handy' ? T('fernvoll.weg_handy', 'Panoptes-App') : T('fernvoll.weg_telegram', 'Telegram');
    }

    var standCache = null;
    function stand(neu) {
        if (!standCache || neu) {
            standCache = api('GET', '/api/fernvoll/stand').then(function (d) { return d && d.ok ? d : { ok: false }; },
                function () { return { ok: false }; });
        }
        return standCache;
    }

    // ------------------------------------------------------------------ Fenster (ein Satz + Knöpfe)

    var timer = null;
    function fenster(titel) {
        var o = document.getElementById('pnFernvollOverlay');
        if (!o) {
            o = el('div');
            o.id = 'pnFernvollOverlay';
            o.setAttribute('role', 'dialog');
            o.setAttribute('aria-modal', 'true');
            o.style.cssText = 'position:fixed;top:0;left:0;right:0;bottom:0;z-index:10050;background:rgba(0,0,0,.55);display:flex;'
                + 'align-items:center;justify-content:center;padding:16px;';
            var box = el('div', 'card');
            box.id = 'pnFvBox';
            box.style.cssText = 'max-width:460px;width:100%;padding:22px;';
            o.appendChild(box);
            document.body.appendChild(o);
        }
        var b = document.getElementById('pnFvBox');
        b.innerHTML = '';
        b.appendChild(el('div', 'card-title', titel));
        return b;
    }
    function satz(box, text) {
        var p = el('p', 'sys-note', text);
        p.style.cssText = 'font-size:16px;line-height:1.5;margin:10px 0 16px;';
        box.appendChild(p);
        return p;
    }
    function knoepfe(box, liste) {
        var z = el('div');
        z.style.cssText = 'display:flex;gap:10px;flex-wrap:wrap;justify-content:flex-end;';
        for (var i = 0; i < liste.length; i++) {
            var b = el('button', liste[i][2] ? 'btn btn-primary' : 'btn btn-secondary', liste[i][0]);
            b.type = 'button';
            b.onclick = liste[i][1];
            z.appendChild(b);
        }
        box.appendChild(z);
    }
    function schliessen() {
        if (timer) clearTimeout(timer);
        timer = null;
        var o = document.getElementById('pnFernvollOverlay');
        if (o && o.parentNode) o.parentNode.removeChild(o);
    }
    function nurSatz(titel, text) {
        var box = fenster(titel);
        satz(box, text);
        knoepfe(box, [[T('fernvoll.ok', 'OK'), schliessen, true]]);
    }

    // ------------------------------------------------------------------ Vollzugriff holen

    function titel() { return T('fernvoll.holen_titel', 'Vollen Zugriff holen'); }

    function holen() {
        var box = fenster(titel());
        satz(box, T('fernvoll.einen_moment', 'Einen Moment …'));
        stand(true).then(function (s) {
            if (s.voll) return nurSatz(titel(), T('fernvoll.nur_am_auto_text', 'Das geht nur direkt am Autobildschirm.'));
            if (!s.schalter) return nurSatz(titel(), T('fernvoll.erst_am_auto', 'Erlaube das einmal am Autobildschirm.'));
            if (!s.telegram) return nurSatz(titel(), T('fernvoll.nur_app', 'Tippe in der Panoptes-App auf „Im Browser öffnen“.'));
            telegramFragen();
        });
    }

    function telegramFragen() {
        var box = fenster(titel());
        satz(box, T('fernvoll.so_gehts', 'Tippe in der Panoptes-App auf „Im Browser öffnen“ – oder bestätige die Telegram-Nachricht.'));
        knoepfe(box, [[T('fernvoll.abbrechen', 'Abbrechen'), schliessen]]);
        fetch('/auth/telegram/anfrage', { method: 'POST', headers: { 'Content-Type': 'application/json' },
            body: JSON.stringify({ voll: true }) })
            .then(function (r) { return r.json().catch(function () { return {}; }); })
            .then(function (d) {
                if (!document.getElementById('pnFernvollOverlay')) return;   // abgebrochen
                if (d.ok) return warten(d.id);
                var g = d.grund || '';
                // Telegram geht gerade nicht – die App geht trotzdem
                nurSatz(titel(), g === 'vollzugriff_aus' ? T('fernvoll.erst_am_auto', 'Erlaube das einmal am Autobildschirm.')
                    : g === 'ratenlimit' || g === 'zu_viele_offen'
                        ? T('fernvoll.telegram_genug', 'Für heute keine weitere Telegram-Nachricht. Tippe in der Panoptes-App auf „Im Browser öffnen“.')
                        : T('fernvoll.nur_app', 'Tippe in der Panoptes-App auf „Im Browser öffnen“.'));
            }, function () { nurSatz(titel(), T('fernvoll.fehler', 'Das hat nicht geklappt. Bitte noch einmal.')); });
    }

    function warten(id) {
        timer = setTimeout(function () {
            fetch('/auth/telegram/abholen?id=' + encodeURIComponent(id), { cache: 'no-store', credentials: 'same-origin' })
                .then(function (r) { return r.json().catch(function () { return {}; }).then(function (d) { d._s = r.status; return d; }); })
                .then(function (d) {
                    if (!document.getElementById('pnFernvollOverlay')) return;   // abgebrochen
                    var s = d.status || '';
                    if (s === 'erlaubt') {
                        var m = document.cookie.match(/(?:^|;\s*)byd_session=([^;]+)/);
                        if (m) { try { localStorage.setItem('byd_jwt', m[1]); } catch (e) {} }
                        satz(fenster(titel()), T('fernvoll.erlaubt', 'Geschafft. Die Seite lädt neu.'));
                        setTimeout(function () { location.reload(); }, 700);
                        return;
                    }
                    if (s === 'abgelehnt') return nurSatz(titel(), T('fernvoll.abgelehnt', 'In Telegram abgelehnt.'));
                    if (s === 'abgelaufen' || s === 'abgeholt' || s === 'unbekannt' || d._s === 404 || d._s === 410) {
                        var box = fenster(titel());
                        satz(box, T('fernvoll.abgelaufen', 'Keine Antwort in Telegram.'));
                        knoepfe(box, [[T('fernvoll.abbrechen', 'Abbrechen'), schliessen],
                            [T('fernvoll.nochmal', 'Noch einmal'), telegramFragen, true]]);
                        return;
                    }
                    warten(id);
                }, function () { warten(id); });
        }, 2000);
    }

    /** Knopf „Vollzugriff holen“ (für Hinweise, die nicht aus app-shell.js kommen). */
    function knopf(container) {
        if (!container || container.querySelector('.pn-fernvoll-knopf')) return;
        var b = el('button', 'btn btn-primary pn-fernvoll-knopf', T('fernvoll.holen', 'Vollzugriff holen'));
        b.type = 'button';
        b.style.marginTop = '10px';
        b.onclick = holen;
        container.appendChild(b);
    }
    function beiSperre(antwort, container) {
        // app-shell.js zeigt den Knopf seit 0.1.43.36 selbst; hier nur, falls ein Hinweis ihn noch nicht hat
        if (!container || container.querySelector('.pn-fernvoll-knopf')) return;
        if (antwort && antwort.grund === 'nur_auto_oder_pin') knopf(container);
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
                + 'background:var(--warning, #b26a00);color:#fff;border-radius:999px;padding:6px 14px;font-size:14px;'
                + 'display:flex;gap:10px;align-items:center;box-shadow:0 2px 8px rgba(0,0,0,.3);';
            b.appendChild(el('span', '', T('fernvoll.band', 'Voller Zugriff aus der Ferne')));
            var a = el('button', '', T('fernvoll.abmelden', 'Abmelden'));
            a.type = 'button';
            a.style.cssText = 'background:transparent;border:1px solid #fff;color:#fff;border-radius:999px;padding:2px 10px;cursor:pointer;';
            a.onclick = abmelden;
            b.appendChild(a);
            document.body.appendChild(b);
        });
    }

    // ------------------------------------------------------------------ Einmal-Frage am Autobildschirm

    function frage() {
        if (document.getElementById('pnFernvollOverlay')) return;
        api('GET', '/api/fernvoll/frage').then(function (d) {
            if (!d || !d.zeigen || document.getElementById('pnFernvollOverlay')) return;
            var box = fenster(T('fernvoll.frage_titel', 'Auch vom Handy und PC aus?'));
            satz(box, T('fernvoll.frage_text', 'Willst du dein Auto auch vom Handy und PC aus komplett steuern? Das geht dann über die Panoptes-App oder mit einer Bestätigung in Telegram. Du kannst es jederzeit wieder ausschalten (Seite „System“).'));
            knoepfe(box, [
                [T('fernvoll.frage_spaeter', 'Nein, später'), function () { antwort(false); }],
                [T('fernvoll.frage_ja', 'Ja'), function () { antwort(true); }, true]
            ]);
        }, function () { /* still */ });
    }
    function antwort(ja) {
        api('POST', '/api/fernvoll/frage', { ja: ja }).then(function (d) {
            if (ja && d && d.schalter) {
                nurSatz(T('fernvoll.frage_titel', 'Auch vom Handy und PC aus?'),
                    T('fernvoll.frage_fertig', 'Erledigt. Tippe in der Panoptes-App auf „Im Browser öffnen“ – oder melde dich im Browser über Telegram an.'));
                var k = document.getElementById('fernvollInhalt');
                if (k) karte(k);
                return;
            }
            schliessen();
        }, schliessen);
    }

    // ------------------------------------------------------------------ Karte auf system.html

    function karte(inhalt) {
        if (!inhalt) return;
        stand(true).then(function (s) {
            inhalt.innerHTML = '';
            if (!s.ok) { inhalt.appendChild(el('p', 'sys-note', T('fernvoll.nicht_verfuegbar', 'Nur am Autobildschirm.'))); return; }
            inhalt.appendChild(el('p', 'sys-note', T('fernvoll.erklaerung',
                'Damit steuerst du dein Auto vom Handy oder PC aus komplett: über die Panoptes-App oder mit einer Bestätigung in Telegram. Auch dann nicht möglich: Sicherung, Telegram einrichten und alles, was nur am Autobildschirm geht.')));
            var zeile = el('div');
            zeile.style.cssText = 'display:flex;align-items:center;gap:12px;margin:10px 0;';
            var cb = el('input');
            cb.type = 'checkbox';
            cb.id = 'pnFvSchalter';
            cb.checked = !!s.schalter;
            // Einschalten nur am Auto; Ausschalten auch aus der Ferne
            cb.disabled = !(s.darfEinschalten || (s.darfVerwalten && s.schalter));
            var lb = el('label', '', T('fernvoll.schalter', 'Vom Handy und PC aus komplett steuern'));
            lb.htmlFor = 'pnFvSchalter';
            zeile.appendChild(cb);
            zeile.appendChild(lb);
            inhalt.appendChild(zeile);
            cb.onchange = function () {
                var an = cb.checked;
                if (!an && s.voll && !confirm(T('fernvoll.aus_frage', 'Ausschalten meldet alle Geräte ab, auch dieses. Weiter?'))) {
                    cb.checked = true;
                    return;
                }
                api('POST', '/api/fernvoll/schalter', { an: an }).then(function (d) {
                    if (d._status === 200 && s.voll && !an) { location.href = '/login.html'; return; }
                    karte(inhalt);
                });
            };
            if (!s.darfEinschalten && !s.schalter) {
                inhalt.appendChild(el('p', 'sys-note', T('fernvoll.nur_am_auto', 'Einschalten geht nur am Autobildschirm.')));
            }
            if (!s.darfVerwalten) { knopf(inhalt); return; }
            var liste = s.sitzungen || [];
            inhalt.appendChild(el('div', 'sys-name', T('fernvoll.sitzungen', 'Angemeldete Geräte')));
            if (!liste.length) inhalt.appendChild(el('p', 'sys-note', T('fernvoll.keine', 'Keine.')));
            liste.forEach(function (x) {
                var r = el('div', 'sys-row');
                r.style.cssText = 'display:flex;justify-content:space-between;align-items:center;gap:8px;padding:6px 0;';
                var t = el('div', '', wegText(x.weg) + ' · ' + (x.name || '?') + (x.ich ? ' · ' + T('fernvoll.diese', 'dieses Gerät') : ''));
                t.appendChild(el('div', 'sys-note', T('fernvoll.seit', 'seit {seit}, zuletzt {zuletzt}', { seit: zeit(x.seit), zuletzt: zeit(x.zuletzt) })));
                var w = el('button', 'btn btn-secondary', T('fernvoll.widerrufen', 'Abmelden'));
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

    window.PanoptesFernvoll = { stand: stand, holen: holen, knopf: knopf, beiSperre: beiSperre, anfragen: holen,
        abmelden: abmelden, karte: karte, frage: frage };

    function start() {
        band();
        var k = document.getElementById('fernvollInhalt');
        if (k) karte(k);
        frage();
    }
    if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', start);
    else start();
})();
