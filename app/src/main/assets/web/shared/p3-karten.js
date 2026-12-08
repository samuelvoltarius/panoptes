/**
 * P3 (06.12.2026): Karten in system.html
 *   #p3Sim         GET/POST /api/sim          Mobile Daten (selbst gezählt; Rest beim Anbieter: nicht verfügbar)
 *   #p3Innenklang  GET/POST /api/innenklang   Innenraum-Motorsound (ab Werk aus, Medienlautstärke)
 *   #p3Uebergabe   /api/uebergabe…            Fahrzeug-Übergabe beim Verkauf (nur am Autobildschirm, doppelt bestätigt)
 * Ohne Antwort des Kerns bleibt die jeweilige Karte verborgen. ES5-nah (WebView 74).
 */
(function () {
    'use strict';

    function t(k, f) {
        try {
            if (window.BYD && BYD.i18n && typeof BYD.i18n.t === 'function') {
                var v = BYD.i18n.t(k);
                if (v && v !== k) return v;
            }
        } catch (e) {}
        return f;
    }
    function el(tag, css, text) {
        var e = document.createElement(tag);
        if (css) e.style.cssText = css;
        if (text != null) e.textContent = text;
        return e;
    }
    var KNOPF = 'min-height:56px;padding:10px 16px;font-size:17px;font-weight:700;border-radius:12px;cursor:pointer;margin:6px 8px 0 0;'
        + 'border:2px solid var(--border-default, var(--outline-variant));background:var(--bg-elevated, var(--surface-container));'
        + 'color:var(--text-primary, var(--on-surface));';
    var GEFAHR = KNOPF + 'border-color:#c62828;color:#c62828;';
    var FELD = 'min-height:48px;padding:8px 12px;font-size:17px;border-radius:10px;width:100%;box-sizing:border-box;margin:4px 0;'
        + 'border:2px solid var(--border-default, var(--outline-variant));background:var(--bg-elevated, var(--surface-container));'
        + 'color:var(--text-primary, var(--on-surface));';
    var NOTIZ = 'font-size:15px;opacity:.85;margin:6px 0;';

    function api(methode, pfad, body) {
        var o = { method: methode, cache: 'no-store', headers: { 'Content-Type': 'application/json' } };
        if (body) o.body = JSON.stringify(body);
        return fetch(pfad, o).then(function (r) {
            return r.json().then(function (j) { return { status: r.status, j: j || {} }; },
                function () { return { status: r.status, j: {} }; });
        });
    }

    function karte(id, titel) {
        var k = document.getElementById(id);
        if (!k) return null;
        k.innerHTML = '';
        var kopf = el('div');
        kopf.className = 'card-header';
        var ti = el('div');
        ti.className = 'card-title';
        ti.appendChild(el('span', null, titel));
        kopf.appendChild(ti);
        var rumpf = el('div');
        rumpf.className = 'card-body';
        k.appendChild(kopf);
        k.appendChild(rumpf);
        k.style.display = '';
        return rumpf;
    }

    function mb(bytes) {
        if (bytes == null) return '–';
        var m = bytes / (1024 * 1024);
        return m >= 1024 ? (m / 1024).toFixedL(2) + ' GB' : Math.round(m) + ' MB';
    }

    // ───────────── SIM ─────────────
    function simZeichnen(s) {
        var b = karte('p3Sim', t('p3.sim_titel', 'Mobile Daten'));
        if (!b) return;
        var simText = { bereit: t('p3.sim_bereit', 'SIM bereit'), fehlt: t('p3.sim_fehlt', 'Keine SIM erkannt'),
            gesperrt: t('p3.sim_gesperrt', 'SIM gesperrt (PIN/PUK)'), unbekannt: t('p3.sim_unbekannt', 'SIM-Zustand unbekannt') };
        b.appendChild(el('div', 'font-size:17px;font-weight:700;', (simText[s.sim] || simText.unbekannt)
            + (s.betreiber ? ' · ' + s.betreiber : '')));
        b.appendChild(el('div', NOTIZ, t('p3.sim_anbieter_nicht', 'Restvolumen beim Anbieter: nicht verfügbar. Das System des Autos gibt es nicht heraus.')));
        if (!s.zaehlbar) {
            b.appendChild(el('div', NOTIZ, t('p3.sim_nicht_zaehlbar', 'Das Auto meldet keine mobilen Datenzähler.')));
        } else {
            b.appendChild(el('div', 'font-size:17px;margin-top:8px;', t('p3.sim_verbraucht', 'Verbraucht in diesem Zeitraum') + ': ' + mb(s.verbrauchtBytes)));
            if (s.restGeschaetztBytes != null) {
                b.appendChild(el('div', 'font-size:17px;', t('p3.sim_rest', 'Rest (geschätzt)') + ': ' + mb(s.restGeschaetztBytes)
                    + ' / ' + mb(s.volumenMb * 1024 * 1024)));
            }
            if (s.seitMs) {
                b.appendChild(el('div', NOTIZ, t('p3.sim_seit', 'Gezählt seit') + ' ' + (window.BYD && BYD.fmt ? BYD.fmt.date(s.seitMs) : new Date(s.seitMs).toLocaleDateString())));
            }
        }
        var vol = el('input', FELD);
        vol.type = 'number'; vol.min = '0'; vol.placeholder = t('p3.sim_volumen', 'Datenvolumen pro Monat in MB (0 = unbekannt)');
        vol.value = s.volumenMb || '';
        var tag = el('input', FELD);
        tag.type = 'number'; tag.min = '1'; tag.max = '28'; tag.value = s.stichtag || 1;
        b.appendChild(el('div', NOTIZ, t('p3.sim_volumen', 'Datenvolumen pro Monat in MB (0 = unbekannt)')));
        b.appendChild(vol);
        b.appendChild(el('div', NOTIZ, t('p3.sim_stichtag', 'Abrechnung beginnt am Tag (1–28)')));
        b.appendChild(tag);
        var k = el('button', KNOPF, t('p3.speichern', 'Speichern'));
        k.type = 'button';
        k.onclick = function () {
            api('POST', '/api/sim', { volumenMb: parseInt(vol.value || '0', 10) || 0, stichtag: parseInt(tag.value || '1', 10) || 1 })
                .then(function (r) { if (r.j.ok) simZeichnen(r.j); });
        };
        b.appendChild(k);
    }

    // ───────────── Innenklang ─────────────
    function klangZeichnen(s) {
        var b = karte('p3Innenklang', t('p3.klang_titel', 'Motorsound im Innenraum'));
        if (!b) return;
        b.appendChild(el('div', NOTIZ, t('p3.klang_text', 'Ein eigener, im Auto erzeugter Fahrklang über die Lautsprecher innen (Medienlautstärke). Draußen hört man nichts davon. Nur in D und R.')));
        var an = el('button', KNOPF, s.aktiv ? t('p3.klang_aus', 'Ausschalten') : t('p3.klang_an', 'Einschalten'));
        an.type = 'button';
        an.onclick = function () { api('POST', '/api/innenklang', { aktiv: !s.aktiv }).then(function (r) { if (r.j.ok) klangZeichnen(r.j); }); };
        b.appendChild(an);
        var namen = { sanft: t('p3.klang_sanft', 'Sanft'), kraftvoll: t('p3.klang_kraftvoll', 'Kraftvoll'), zukunft: t('p3.klang_zukunft', 'Zukunft') };
        var zeile = el('div', 'margin-top:8px;');
        (s.klaenge || ['sanft', 'kraftvoll', 'zukunft']).forEach(function (k) {
            var kn = el('button', KNOPF + (k === s.klang ? 'border-color:var(--accent, #1e88e5);' : ''), namen[k] || k);
            kn.type = 'button';
            kn.onclick = function () { api('POST', '/api/innenklang', { klang: k }).then(function (r) { if (r.j.ok) klangZeichnen(r.j); }); };
            zeile.appendChild(kn);
        });
        b.appendChild(zeile);
        b.appendChild(el('div', NOTIZ, t('p3.klang_lautstaerke', 'Lautstärke') + ': ' + s.lautstaerke + ' %'));
        var regler = el('input', 'width:100%;min-height:40px;');
        regler.type = 'range'; regler.min = '0'; regler.max = '100'; regler.step = '5'; regler.value = s.lautstaerke;
        regler.onchange = function () {
            api('POST', '/api/innenklang', { lautstaerke: parseInt(regler.value, 10) }).then(function (r) { if (r.j.ok) klangZeichnen(r.j); });
        };
        b.appendChild(regler);
    }

    // ───────────── Übergabe ─────────────
    var TEIL_NAMEN = {
        kopplungen: ['p3.ueb_kopplungen', 'Gekoppelte Handys, PC, Home Assistant und Schlüssel'],
        konten: ['p3.ueb_konten', 'Konten und Zugangsdaten (BYD-Cloud, Telegram, KI-Schlüssel, PIN …)'],
        fahrten: ['p3.ueb_fahrten', 'Fahrten und Fahrtenbuch'],
        laden: ['p3.ueb_laden', 'Ladeverlauf und Ladepläne'],
        orte: ['p3.ueb_orte', 'Gespeicherte Orte und Ruhezonen'],
        aufnahmen: ['p3.ueb_aufnahmen', 'Aufnahmen und Ereignis-Clips'],
        regeln: ['p3.ueb_regeln', 'Regeln und Aktionsgruppen'],
        sitz: ['p3.ueb_sitz', 'Sitzpositionen'],
        protokolle: ['p3.ueb_protokolle', 'Protokolle, Meldungen und Dateiablage']
    };
    var OFFEN_TEXT = {
        byd_konto_im_auto: ['p3.ueb_offen_byd', 'BYD-Konto im Infotainment: in den BYD-Einstellungen abmelden.'],
        tailscale_geraet_entfernen: ['p3.ueb_offen_tailscale', 'Fernzugang (Tailscale): das Auto in deiner Tailscale-Verwaltung entfernen.'],
        hotspot_passwort_aendern: ['p3.ueb_offen_hotspot', 'Hotspot des Autos: ein neues Passwort setzen.'],
        tarife_mit_ort: ['p3.ueb_offen_tarife', 'Tarife mit Ort in den Lade-Einstellungen prüfen.'],
        karte_suchverlauf_app: ['p3.ueb_offen_karte', 'Gespeicherte Ziele der Karte: in Android unter Apps › Panoptes › Speicher leeren.']
    };
    function teilName(k) { var n = TEIL_NAMEN[k]; return n ? t(n[0], n[1]) : k; }

    function uebergabeZeichnen(s) {
        var b = karte('p3Uebergabe', t('p3.ueb_titel', 'Auto verkaufen oder übergeben'));
        if (!b) return;
        b.appendChild(el('div', NOTIZ, t('p3.ueb_text', 'Löscht deine persönlichen Daten aus Panoptes, damit der nächste Besitzer sauber anfangen kann. Das kann man nicht rückgängig machen.')));
        if (!s.amAuto) {
            b.appendChild(el('div', 'font-size:17px;font-weight:700;', t('p3.ueb_nur_auto', 'Das geht nur direkt am Autobildschirm.')));
            return;
        }
        var haken = {};
        (s.pflicht || []).concat(s.waehlbar || []).forEach(function (k) {
            var z = el('label', 'display:flex;align-items:center;gap:10px;min-height:44px;font-size:17px;');
            var c = el('input');
            c.type = 'checkbox'; c.checked = true;
            c.style.cssText = 'width:26px;height:26px;';
            if ((s.pflicht || []).indexOf(k) >= 0) c.disabled = true;
            haken[k] = c;
            z.appendChild(c);
            z.appendChild(el('span', null, teilName(k)));
            b.appendChild(z);
        });
        var los = el('button', GEFAHR, t('p3.ueb_start', 'Daten löschen …'));
        los.type = 'button';
        var bereich = el('div', 'margin-top:10px;');
        los.onclick = function () {
            if (!s.imStand) { window.alert(t('p3.ueb_stand', 'Nur im Stand mit Gang P.')); return; }
            if (!window.confirm(t('p3.ueb_frage1', 'Wirklich alle gewählten Daten endgültig löschen?'))) return;
            var gewaehlt = (s.waehlbar || []).filter(function (k) { return haken[k] && haken[k].checked; });
            api('POST', '/api/uebergabe/vorbereiten', { teile: gewaehlt }).then(function (r) {
                if (!r.j.ok) { bereich.textContent = t('p3.ueb_fehler', 'Nicht möglich') + ': ' + (r.j.grund || r.status); return; }
                schrittZwei(bereich, r.j);
            });
        };
        b.appendChild(los);
        b.appendChild(bereich);
    }

    function schrittZwei(bereich, v) {
        bereich.innerHTML = '';
        bereich.appendChild(el('div', NOTIZ, t('p3.ueb_code_text', 'Tippe zur Bestätigung diesen Code und den Satz darunter ein. Gültig 3 Minuten.')));
        bereich.appendChild(el('div', 'font-size:34px;font-weight:800;letter-spacing:6px;margin:6px 0;', v.code));
        var code = el('input', FELD);
        code.inputMode = 'numeric'; code.maxLength = 6; code.placeholder = t('p3.ueb_code', 'Code');
        var satz = el('input', FELD);
        satz.placeholder = v.satz;
        bereich.appendChild(code);
        bereich.appendChild(el('div', NOTIZ, t('p3.ueb_satz', 'Satz') + ': ' + v.satz));
        bereich.appendChild(satz);
        var end = el('button', GEFAHR, t('p3.ueb_endgueltig', 'Endgültig löschen'));
        end.type = 'button';
        end.onclick = function () {
            end.disabled = true;
            api('POST', '/api/uebergabe/ausfuehren', { kennung: v.kennung, code: code.value, satz: satz.value }).then(function (r) {
                end.disabled = false;
                if (!r.j.ok) {
                    var g = r.j.grund || r.status;
                    var txt = { code_falsch: t('p3.ueb_code_falsch', 'Code falsch.'), satz_falsch: t('p3.ueb_satz_falsch', 'Satz stimmt nicht.'),
                        abgelaufen: t('p3.ueb_abgelaufen', 'Zeit abgelaufen, bitte neu beginnen.'),
                        zu_viele_fehlversuche: t('p3.ueb_gesperrt', 'Zu viele Fehlversuche, bitte neu beginnen.') }[g];
                    window.alert(txt || (t('p3.ueb_fehler', 'Nicht möglich') + ': ' + g));
                    return;
                }
                ergebnis(bereich, r.j.ergebnis || {});
            });
        };
        bereich.appendChild(end);
    }

    function ergebnis(bereich, e) {
        bereich.innerHTML = '';
        bereich.appendChild(el('div', 'font-size:19px;font-weight:800;', t('p3.ueb_fertig', 'Erledigt. Ergebnis:')));
        var offen = [];
        Object.keys(e).forEach(function (k) {
            var o = e[k] || {};
            bereich.appendChild(el('div', 'font-size:17px;margin-top:6px;', (o.ok ? '✓ ' : '⚠ ') + teilName(k)
                + (o.fehler && o.fehler.length ? ' – ' + t('p3.ueb_teilweise', 'teilweise nicht gelöscht') + ': ' + o.fehler.join(', ') : '')));
            (o.offen || []).forEach(function (x) { offen.push(x); });
        });
        if (offen.length) {
            bereich.appendChild(el('div', 'font-size:17px;font-weight:700;margin-top:12px;', t('p3.ueb_offen', 'Bitte noch selbst erledigen:')));
            offen.forEach(function (x) {
                var n = OFFEN_TEXT[x];
                bereich.appendChild(el('div', NOTIZ, '• ' + (n ? t(n[0], n[1]) : x)));
            });
        }
    }

    function start() {
        if (document.getElementById('p3Sim')) {
            api('GET', '/api/sim').then(function (r) { if (r.j.ok) simZeichnen(r.j); }, function () {});
        }
        if (document.getElementById('p3Innenklang')) {
            api('GET', '/api/innenklang').then(function (r) { if (r.j.ok) klangZeichnen(r.j); }, function () {});
        }
        if (document.getElementById('p3Uebergabe')) {
            api('GET', '/api/uebergabe').then(function (r) { if (r.j.ok) uebergabeZeichnen(r.j); }, function () {});
        }
    }

    if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', start);
    else start();
})();
