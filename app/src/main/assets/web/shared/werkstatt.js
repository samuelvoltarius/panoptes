/**
 * Panoptes – Werkstattmodus (0.1.43.55, /api/werkstatt).
 *
 *   PanoptesWerkstatt.karte(el)   Karte auf display.html: einschalten mit PIN und Dauer, Bildschirm öffnen, beenden
 *
 * Wird von app-shell.js auf jeder Seite geladen. Läuft der Modus, steht auf jeder Seite ein Band; private Seiten zeigen am
 * Autobildschirm statt leerer Kästen einen Satz und das PIN-Feld. Was zu ist, entscheidet allein der Server
 * (WerkstattGuard), diese Datei zeigt es nur an. Eine Abfrage je Seitenaufruf, kein eigener Takt. ES5.
 */
(function () {
    'use strict';
    if (window.PanoptesWerkstatt) return;

    /** Seiten, deren Inhalt auch ohne PIN geht. Alle anderen zeigen den Hinweis. */
    var OFFENE_SEITEN = ['', 'index.html', 'display.html', 'vehicle-control.html', 'live-view.html', 'camping.html',
        'tiermodus.html', 'about.html', 'performance.html', 'seat-positions.html', 'fernansicht.html', 'auto-funktionen.html'];
    var STUNDEN = [2, 4, 8, 24, 48, 72];

    function T(k, fb, vars) {
        var s = null;
        try { if (window.BYD && BYD.i18n && BYD.i18n.t) { var v = BYD.i18n.t('display.' + k, vars); if (v && v !== 'display.' + k) s = v; } } catch (e) {}
        s = s || fb;
        if (vars) for (var n in vars) if (vars.hasOwnProperty(n)) s = s.split('{' + n + '}').join(vars[n]);
        return s;
    }
    function el(tag, cls, txt) { var e = document.createElement(tag); if (cls) e.className = cls; if (txt != null) e.textContent = txt; return e; }
    function api(methode, pfad, rumpf) {
        var h = { 'Content-Type': 'application/json' };
        try { var j = localStorage.getItem('byd_jwt'); if (j) h.Authorization = 'Bearer ' + j; } catch (e) {}
        return fetch('/api/werkstatt' + pfad, { method: methode, headers: h, cache: 'no-store', credentials: 'same-origin',
            body: rumpf == null ? undefined : JSON.stringify(rumpf) })
            .then(function (r) { return r.json(); })
            .catch(function () { return { ok: false, grund: 'netz' }; });
    }
    function zeit(ms) {
        var d = new Date(ms), z = function (n) { return ('0' + n).slice(-2); };
        return z(d.getDate()) + '.' + z(d.getMonth() + 1) + '. ' + z(d.getHours()) + ':' + z(d.getMinutes());
    }
    function grund(d) {
        var m = {
            pin_ungueltig: T('grund_pin', 'Die PIN muss 4 bis 8 Ziffern haben.'),
            falsch: T('valet_falsch', 'PIN falsch.'),
            warten: T('werkstatt_warten', 'Zu viele Versuche. Bitte {s} Sekunden warten.', { s: d.wartenS || 10 }),
            schon_an: T('werkstatt_schon_an', 'Der Werkstattmodus ist schon an.'),
            nur_besitzer: T('werkstatt_nur_besitzer', 'Das darf nur das Handy des Besitzers oder ein voller Login.')
        };
        return m[d.grund] || T('grund_fehler', 'Das hat nicht geklappt. Bitte nochmal versuchen.');
    }
    function pinFeld(name) {
        var i = el('input', 'pn-werkstatt-pin');
        i.type = 'password';
        i.setAttribute('inputmode', 'numeric');
        i.setAttribute('autocomplete', 'off');
        i.maxLength = 8;
        i.placeholder = name;
        i.setAttribute('aria-label', name);
        i.style.cssText = 'min-height:44px;padding:8px 12px;font-size:18px;width:160px;max-width:100%;border-radius:10px;'
            + 'background:var(--bg-input, transparent);color:var(--text-primary);border:1px solid var(--border-default);';
        return i;
    }
    function knopf(text, haupt, tun) {
        var b = el('button', haupt ? 'btn btn-primary' : 'btn btn-secondary', text);
        b.type = 'button';
        b.style.minHeight = '44px';
        b.onclick = function () { tun(b); };
        return b;
    }
    function zeile() {
        var z = el('div');
        z.style.cssText = 'display:flex;flex-wrap:wrap;align-items:center;margin:8px -4px;';
        z.dazu = function (e) { e.style.margin = '4px'; z.appendChild(e); return e; };
        return z;
    }
    function neuLaden() { location.reload(); }

    /** PIN-Feld mit „Öffnen“ und „Werkstattmodus beenden“ für den Autobildschirm. */
    function pinZeile(box, status) {
        var z = zeile(), pin = z.dazu(pinFeld(T('werkstatt_pin', 'PIN')));
        function schicke(pfad, b) {
            b.disabled = true;
            api('POST', pfad, { pin: pin.value }).then(function (d) {
                pin.value = '';
                b.disabled = false;
                if (d.ok) neuLaden(); else status.textContent = grund(d);
            });
        }
        z.dazu(knopf(T('werkstatt_oeffnen', '10 Minuten öffnen'), true, function (b) { schicke('/entsperren', b); }));
        z.dazu(knopf(T('werkstatt_beenden', 'Werkstattmodus beenden'), false, function (b) { schicke('/aus', b); }));
        box.appendChild(z);
        box.appendChild(el('p', 'sys-note', T('werkstatt_vergessen', 'PIN vergessen? Der Besitzer beendet den Modus am Handy oder PC auf der Seite „Display“. Sonst endet er von selbst.')));
    }
    function statusZeile() {
        var s = el('p', 'sys-note');
        s.setAttribute('role', 'status');
        s.setAttribute('aria-live', 'polite');
        return s;
    }

    // ------------------------------------------------------------------ Band und Hinweis auf jeder Seite

    function band(d) {
        if (document.getElementById('pnWerkstattBand') || !document.querySelector('.main-content')) return;
        var b = el('div');
        b.id = 'pnWerkstattBand';
        b.setAttribute('role', 'status');
        b.style.cssText = 'display:flex;flex-wrap:wrap;align-items:center;justify-content:center;padding:8px 14px;margin:8px;'
            + 'border-radius:12px;border:1px solid var(--border-default);background:var(--bg-surface, transparent);'
            + 'color:var(--text-primary);font-size:15px;';
        var text = el('span', null, d.gesperrt
            ? T('werkstatt_band_zu', 'Werkstattmodus bis {zeit}. Private Angaben sind gesperrt.', { zeit: zeit(d.bis) })
            : T('werkstatt_band', 'Werkstattmodus bis {zeit}. Warnungen sind still.', { zeit: zeit(d.bis) }));
        text.style.margin = '4px';
        b.appendChild(text);
        var k = null;
        if (d.amBildschirm && !d.gesperrt) {
            k = knopf(T('werkstatt_sperren', 'Wieder sperren'), false, function () { api('POST', '/sperren', {}).then(neuLaden); });
        } else if (!/display\.html$/.test(location.pathname)) {
            k = el('a', 'btn btn-secondary', T('werkstatt_mehr', 'Öffnen oder beenden'));
            k.href = 'display.html#werkstatt';
        }
        if (k) { k.style.margin = '4px'; b.appendChild(k); }
        var main = document.querySelector('.main-content');
        main.insertBefore(b, main.firstChild);
    }
    function privateSeite(d) {
        var seite = location.pathname.split('/').pop();
        if (!d.gesperrt || OFFENE_SEITEN.indexOf(seite) >= 0 || document.getElementById('pnWerkstattHinweis')) return;
        var main = document.querySelector('.main-content'), inhalt = main && main.querySelector('.page-body');
        if (!main) return;
        if (inhalt) inhalt.style.display = 'none';
        else {
            for (var i = 0; i < main.children.length; i++) {
                var e = main.children[i];
                if (!/^(HEADER|NAV|SCRIPT|STYLE)$/.test(e.tagName) && !/header|tabs|reiter/.test(e.className) && e.id !== 'pnWerkstattBand') {
                    e.style.display = 'none';
                }
            }
        }
        var c = el('div', 'card'), k = el('div', 'card-body'), s = statusZeile();
        c.id = 'pnWerkstattHinweis';
        c.style.margin = '16px';
        k.appendChild(el('div', 'card-title', T('werkstatt_zu_titel', 'Im Werkstattmodus gesperrt')));
        k.appendChild(el('p', null, T('werkstatt_zu_text', 'Diese Seite zeigt private Angaben. Mit der PIN geht sie auf. Klima, Kameras und die Steuerung des Autos gehen auch so.')));
        pinZeile(k, s);
        k.appendChild(s);
        c.appendChild(k);
        if (inhalt) inhalt.parentNode.insertBefore(c, inhalt); else main.appendChild(c);
    }

    // ------------------------------------------------------------------ Karte auf display.html

    function karte(mount) {
        api('GET', '').then(function (d) { malen(mount, d); });
    }
    function malen(mount, d) {
        mount.textContent = '';
        var s = statusZeile();
        mount.appendChild(el('p', 'sys-note', T('werkstatt_hilfe', 'Fürs Service: Fahrten, Karte, Orte, Aufnahmen, Einstellungen und Kopplungen gehen am Autobildschirm nur mit PIN. Die Warnungen am geparkten Auto sind still, danach kommt eine Zusammenfassung. Aufgenommen wird weiter wie eingestellt. Klima, Kameras, Notruf, Updates und Fernzugang bleiben frei.')));
        if (!d.ok) { s.textContent = grund(d); mount.appendChild(s); return; }
        if (d.aktiv) {
            mount.appendChild(el('p', null, T('werkstatt_laeuft', 'An bis {zeit}. Danach ist alles wieder normal.', { zeit: zeit(d.bis) })));
            if (d.amBildschirm) pinZeile(mount, s);
            else if (d.darf) {
                mount.appendChild(knopf(T('werkstatt_beenden', 'Werkstattmodus beenden'), true, function (b) {
                    if (!window.confirm(T('werkstatt_frage', 'Werkstattmodus jetzt beenden? Am Autobildschirm ist dann wieder alles offen.'))) return;
                    b.disabled = true;
                    api('POST', '/aus', { bestaetigt: true }).then(function (r) {
                        if (r.ok) neuLaden(); else { b.disabled = false; s.textContent = grund(r); }
                    });
                }));
            } else s.textContent = grund({ grund: 'nur_besitzer' });
            mount.appendChild(s);
            return;
        }
        if (!d.darf) { s.textContent = grund({ grund: 'nur_besitzer' }); mount.appendChild(s); return; }
        var z = zeile(), wahl = el('select'), pin = pinFeld(T('werkstatt_pin_neu', 'Neue PIN')),
            pin2 = pinFeld(T('werkstatt_pin_nochmal', 'PIN nochmal'));
        wahl.setAttribute('aria-label', T('werkstatt_dauer', 'Dauer'));
        wahl.style.cssText = pin.style.cssText;
        STUNDEN.forEach(function (h) {
            var o = el('option', null, h < 48 ? T('werkstatt_stunden', '{n} Stunden', { n: h }) : T('werkstatt_tage', '{n} Tage', { n: h / 24 }));
            o.value = h * 60;
            if (h === 8) o.selected = true;
            wahl.appendChild(o);
        });
        z.dazu(wahl); z.dazu(pin); z.dazu(pin2);
        z.dazu(knopf(T('werkstatt_an', 'Werkstattmodus einschalten'), true, function (b) {
            if (pin.value !== pin2.value) { s.textContent = T('sp_ungleich', 'Die zwei Eingaben sind nicht gleich.'); return; }
            b.disabled = true;
            api('POST', '/an', { pin: pin.value, minuten: Number(wahl.value) }).then(function (r) {
                pin.value = ''; pin2.value = '';
                b.disabled = false;
                if (r.ok) neuLaden(); else s.textContent = grund(r);
            });
        }));
        mount.appendChild(z);
        mount.appendChild(s);
    }

    window.PanoptesWerkstatt = { karte: karte };

    function zeigen(d) {
        var mount = document.getElementById('werkstattKarte');
        if (mount) malen(mount, d);
        if (!d || !d.ok || !d.aktiv) return;
        ['pnWerkstattBand', 'pnWerkstattHinweis'].forEach(function (id) {
            var alt = document.getElementById(id);
            if (alt) alt.parentNode.removeChild(alt);
        });
        band(d);
        privateSeite(d);
    }
    function tippt() {
        var f = document.querySelectorAll('.pn-werkstatt-pin');
        for (var i = 0; i < f.length; i++) if (f[i].value) return true;
        return false;
    }
    function start() {
        api('GET', '').then(function (d) {
            zeigen(d);
            // Texte kommen oft erst nach dem ersten Bild: dann neu zeichnen, außer jemand tippt schon
            if (window.BYD && BYD.i18n && typeof BYD.i18n.onChange === 'function') {
                BYD.i18n.onChange(function () { if (!tippt()) zeigen(d); });
            }
            // Nach zehn Minuten sperrt der Server; dann verschwinden auch die schon geladenen Angaben.
            if (d.aktiv && d.amBildschirm && !d.gesperrt && d.freiS > 0) setTimeout(neuLaden, d.freiS * 1000 + 500);
        });
    }
    if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', start);
    else start();
})();
