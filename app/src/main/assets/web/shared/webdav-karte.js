/**
 * Panoptes – behaltene Aufnahmen auf den eigenen Speicher kopieren (WebDAV, 0.1.43.51).
 * GET/POST /api/aufnahmen/webdav. Ab Werk aus. Das Passwort wird nur gesetzt, nie angezeigt.
 * Kein Zugriff (Handy-Web) oder älterer Daemon: die Karte bleibt ausgeblendet. ES5.
 */
(function () {
    'use strict';
    var API = '/api/aufnahmen/webdav';

    function t(k, f, v) { return window.PanoptesShell ? PanoptesShell.tr('webdav.' + k, f, v) : f; }
    function toast(m, ok) { if (window.BYD && BYD.utils && BYD.utils.toast) BYD.utils.toast(m, ok ? 'success' : 'error'); }

    function el(tag, attrs, kinder) {
        var e = document.createElement(tag);
        Object.keys(attrs || {}).forEach(function (k) {
            if (k === 'text') e.textContent = attrs[k];
            else if (k === 'class') e.className = attrs[k];
            else e.setAttribute(k, attrs[k]);
        });
        (kinder || []).forEach(function (c) { if (c) e.appendChild(c); });
        return e;
    }

    var GRUND = {
        anmeldung: 'Der Speicher lehnt Benutzer oder Passwort ab.',
        ordner: 'Den Ordner gibt es dort nicht. Bitte lege ihn an oder prüfe die Adresse.',
        voll: 'Der Speicher ist voll oder nimmt so große Dateien nicht an.',
        umleitung: 'Die Adresse leitet weiter. Bitte trage die endgültige Adresse ein.',
        server: 'Der Speicher meldet einen Fehler. Panoptes versucht es später noch einmal.',
        verbindung: 'Der Speicher ist nicht erreichbar. Panoptes versucht es später noch einmal.',
        eigenes_netz: 'Diese Adresse liegt im Heimnetz. Das Auto erreicht nur Adressen im Internet.',
        unvollstaendig: 'Bitte trage Adresse, Benutzer und Passwort ein.',
        adresse: 'Bitte gib eine Adresse mit https:// und Rechnername ein.'
    };

    function grundText(g) {
        if (GRUND[g]) return t('grund_' + g, GRUND[g]);
        if (/^(nur_https|ungueltig|ip_als_ziel|benutzerdaten_in_url|keine_url|zu_gross)$/.test(g || '')) return t('grund_adresse', GRUND.adresse);
        return t('fehler', 'Konnte nicht speichern.');
    }

    function senden(daten) {
        return fetch(API, {
            method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(daten), cache: 'no-store'
        }).then(function (r) { return r.json(); }).then(function (j) {
            if (!j.ok) throw new Error(j.grund || '');
            return j;
        });
    }

    function zeile(name, hilfe, feld) {
        return el('label', { class: feld.tagName === 'INPUT' ? 'setting-stack' : 'setting-row' }, [
            el('div', { class: 'setting-info' }, [
                el('div', { class: 'setting-name', text: name }), hilfe ? el('div', { class: 'setting-desc', text: hilfe }) : null
            ]),
            el('div', { class: 'setting-control' }, [feld])
        ]);
    }

    function eingabe(id, typ, wert, platz) {
        var e = el('input', { id: id, type: typ, class: 'text-input', placeholder: platz || '', autocomplete: 'off', autocapitalize: 'off', spellcheck: 'false' });
        e.value = wert == null ? '' : wert;
        return e;
    }

    function auswahl(id, werte, wert) {
        var s = el('select', { id: id, class: 'text-input' });
        if (werte.indexOf(wert) < 0) werte = werte.concat([wert]).sort(function (a, b) { return a - b; });
        werte.forEach(function (w) { s.appendChild(el('option', { value: String(w), text: w >= 1000 ? (w / 1000) + ' GB' : w + ' MB' })); });
        s.value = String(wert);
        return s;
    }

    function zeichnen(box, d) {
        box.innerHTML = '';
        var schalter = el('input', { type: 'checkbox', id: 'wdAktiv' });
        schalter.checked = !!d.aktiv;
        var adresse = eingabe('wdAdresse', 'url', d.adresse, 'https://cloud.beispiel.org/dav/Panoptes/');
        var benutzer = eingabe('wdBenutzer', 'text', d.benutzer);
        var passwort = eingabe('wdPasswort', 'password', '', d.passwortGesetzt ? t('gespeichert', 'gespeichert') : '');
        passwort.setAttribute('autocomplete', 'new-password');
        var monat = auswahl('wdMonat', [100, 250, 500, 1000, 2000, 5000], d.monatMb);
        var datei = auswahl('wdDatei', [25, 50, 100, 250, 500], d.dateiMb);

        function felder() {
            var f = { benutzer: benutzer.value, monatMb: parseInt(monat.value, 10), dateiMb: parseInt(datei.value, 10) };
            if (adresse.value !== d.adresse) f.adresse = adresse.value;
            if (passwort.value) f.passwort = passwort.value;
            return f;
        }
        function speichern(f, danach) {
            senden(f).then(function (j) { zeichnen(box, j); danach(); })
                .catch(function (e) { schalter.checked = !!d.aktiv; toast(grundText(e.message)); });
        }

        schalter.addEventListener('change', function () {
            if (!schalter.checked) { speichern({ aktiv: false }, function () {}); return; }
            if (!window.confirm(t('frage', 'Panoptes schickt dann deine behaltenen Aufnahmen über das Mobilfunknetz des Autos an diesen Speicher. Einschalten?'))) {
                schalter.checked = false;
                return;
            }
            var f = felder();
            f.aktiv = true;
            speichern(f, function () { toast(t('an', 'Eingeschaltet.'), true); });
        });
        box.appendChild(el('div', { class: 'setting-row' }, [
            el('div', { class: 'setting-info' }, [el('div', { class: 'setting-name', text: t('schalter', 'Behaltene Aufnahmen kopieren') })]),
            el('div', { class: 'setting-control' }, [
                el('label', { class: 'toggle-switch' }, [schalter, el('span', { class: 'toggle-slider' })])])
        ]));
        box.appendChild(zeile(t('adresse', 'Adresse des Ordners'), t('adresse_hilfe', 'Beginnt mit https:// und muss aus dem Internet erreichbar sein.'), adresse));
        box.appendChild(zeile(t('benutzer', 'Benutzer'), '', benutzer));
        box.appendChild(zeile(t('passwort', 'Passwort'), t('passwort_hilfe', 'Am besten ein eigenes App-Passwort. Es wird verschlüsselt gespeichert und nie angezeigt.'), passwort));
        box.appendChild(zeile(t('monat', 'Höchstens im Monat'), t('monat_hilfe', 'Schützt dein Datenvolumen. Danach geht es im nächsten Monat weiter.'), monat));
        box.appendChild(zeile(t('datei', 'Höchstens je Aufnahme'), t('datei_hilfe', 'Größere Aufnahmen bleiben nur im Auto.'), datei));

        var sichern = el('button', { class: 'gbtn lime', type: 'button', text: t('speichern', 'Speichern') });
        sichern.addEventListener('click', function () {
            if (!benutzer.value) { toast(grundText('unvollstaendig')); return; }
            speichern(felder(), function () { toast(t('gesichert', 'Gespeichert.'), true); });
        });
        var pruefen = el('button', { class: 'gbtn', type: 'button', text: t('pruefen', 'Verbindung prüfen') });
        pruefen.addEventListener('click', function () {
            pruefen.disabled = true;
            senden({ test: true }).then(function () { toast(t('geht', 'Verbindung klappt.'), true); })
                .catch(function (e) { toast(GRUND[e.message] ? grundText(e.message) : grundText('verbindung')); })
                .then(function () { pruefen.disabled = false; });
        });
        box.appendChild(el('div', { class: 'actions' }, [sichern, d.adresse && d.passwortGesetzt ? pruefen : null]));

        if (d.aktiv || d.kopiert) {
            box.appendChild(el('p', { class: 'note', text: t('stand', 'Kopiert: {kopiert}, noch offen: {offen}. Diesen Monat {mb} von {max} MB verbraucht.',
                { kopiert: d.kopiert, offen: d.offen, mb: d.verbrauchtMb, max: d.monatMb }) }));
            if (d.zuGross) box.appendChild(el('p', { class: 'note', text: t('zu_gross', 'Zu groß und darum nur im Auto: {n}', { n: d.zuGross }) }));
            if (d.aufgegeben) box.appendChild(el('p', { class: 'note warn', text: t('aufgegeben', 'Dreimal nicht geklappt: {n}. Mit „Speichern“ versucht Panoptes es erneut.', { n: d.aufgegeben }) }));
            if (d.aktiv && d.grund) box.appendChild(el('p', { class: 'note warn', text: grundText(d.grund) }));
        }
    }

    function laden() {
        var box = document.getElementById('webdavBox');
        if (!box) return;
        fetch(API, { cache: 'no-store' }).then(function (r) { return r.json(); }).then(function (d) {
            if (!d || !d.ok) return;
            zeichnen(box, d);
            document.getElementById('webdavTeil').hidden = false;
        }).catch(function () {});
    }

    function start() {
        laden();
        if (window.BYD && BYD.i18n && BYD.i18n.onChange) BYD.i18n.onChange(laden);   // Sprache da oder gewechselt
    }
    if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', start);
    else start();
})();
