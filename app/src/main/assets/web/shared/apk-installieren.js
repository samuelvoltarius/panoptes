/*
 * 0.1.43.30 Apps aufs Zentraldisplay installieren (05.12., Opt-in). Karte #apkInstallieren auf apps.html.
 * Hochladen vom Handy/Web (Recht „apps_installieren“), Prüfergebnis anzeigen, am Autobildschirm „Installieren“ –
 * danach fragt Android selbst noch einmal. Dazu die kuratierte Liste mit Links zu offiziellen Quellen.
 * Alles über /api/apk; der Server entscheidet, die Seite zeigt nur an.
 */
(function () {
    'use strict';
    var box = document.getElementById('apkInstallieren');
    if (!box) return;

    function t(k, f, v) {
        var s = null;
        try { if (window.BYD && BYD.i18n && BYD.i18n.t) { s = BYD.i18n.t(k); if (s === k) s = null; } } catch (e) { s = null; }
        s = s || f;
        return String(s).replace(/\{(\w+)\}/g, function (m, n) { return v && v[n] != null ? v[n] : m; });
    }
    function el(tag, cls, text) {
        var e = document.createElement(tag);
        if (cls) e.className = cls;
        if (text != null) e.textContent = text;
        return e;
    }
    function knopf(text, primaer) {
        var b = el('button', primaer ? 'btn btn-primary' : 'btn', text);
        b.type = 'button';
        b.style.minHeight = '48px';
        return b;
    }
    function holeJson(url, opt) {
        return fetch(url, Object.assign({ credentials: 'same-origin', cache: 'no-store' }, opt || {}))
            .then(function (r) { return r.json().catch(function () { return {}; }).then(function (d) { d.status = r.status; return d; }); })
            .catch(function () { return { ok: false, grund: 'netz' }; });
    }
    function post(url, body) {
        return holeJson(url, { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body || {}) });
    }
    function mb(b) { return (Math.round(b / 104857.6) / 10).toString().replace('.', t('apk.komma', ',')) + ' MB'; }

    var GRUND = {
        aus: t('apk.g_aus', 'Apps installieren ist am Autobildschirm ausgeschaltet.'),
        zu_gross: t('apk.g_zu_gross', 'Die APK ist größer als 150 MB.'),
        leer: t('apk.g_leer', 'Die Datei ist leer.'),
        kein_apk: t('apk.g_kein_apk', 'Das ist keine Android-App (APK).'),
        zip_doppelt: t('apk.g_zip_doppelt', 'Die APK ist auffällig gebaut (doppelte Einträge) und wird nicht angenommen.'),
        manifest: t('apk.g_manifest', 'Die App-Angaben in der APK lassen sich nicht lesen.'),
        split_apk: t('apk.g_split', 'Geteilte Apps (APKS, XAPK, Split-APK) gehen nicht. Bitte eine einzelne APK nehmen.'),
        name_ungueltig: t('apk.g_name', 'Der Paketname ist ungültig.'),
        geschuetzt: t('apk.g_geschuetzt', 'Panoptes, der Launcher, BYD- und System-Apps werden nie ersetzt.'),
        system_uid: t('apk.g_system_uid', 'Die App will Systemrechte. Das wird nicht installiert.'),
        signatur_unlesbar: t('apk.g_signatur', 'Die Signatur lässt sich nicht lesen (nur APK-Signatur v2/v3 mit einem Unterzeichner).'),
        version_fehlt: t('apk.g_version', 'Die APK nennt keine Version.'),
        android_zu_alt: t('apk.g_android', 'Die App braucht ein neueres Android als das Auto hat.'),
        stand_unbekannt: t('apk.g_stand', 'Panoptes konnte nicht lesen, was im Auto installiert ist. Sicherheitshalber abgelehnt.'),
        system_app: t('apk.g_system_app', 'Diese App ist im Auto eine System-App und wird nicht ersetzt.'),
        signatur_installiert_unlesbar: t('apk.g_signatur_inst', 'Die Signatur der installierten App lässt sich nicht lesen. Sicherheitshalber abgelehnt.'),
        fremde_signatur: t('apk.g_fremde_signatur', 'Diese APK ist von jemand anderem signiert als die installierte App. Ein Update darüber wird nicht installiert.'),
        aelter: t('apk.g_aelter', 'Im Auto ist schon eine neuere Version installiert.'),
        zu_viele: t('apk.g_zu_viele', 'Es warten schon drei Apps. Erst installieren oder verwerfen.'),
        nur_display: t('apk.g_nur_display', 'Das geht nur am Autobildschirm.'),
        nicht_in_p: t('apk.g_nicht_in_p', 'Installieren geht nur, wenn das Auto steht (P).'),
        laeuft: t('apk.g_laeuft', 'Die Installation läuft schon.'),
        unbekannt: t('apk.g_unbekannt', 'Diese App wartet nicht mehr (abgelaufen oder verworfen).'),
        datei: t('apk.g_datei', 'Die Datei hat sich verändert. Bitte neu schicken.'),
        app: t('apk.g_app', 'Die Panoptes-App am Display antwortet nicht. Bitte Panoptes öffnen und nochmal versuchen.'),
        kein_platz: t('apk.g_kein_platz', 'Im Auto ist zu wenig Platz frei.'),
        netz: t('apk.g_netz', 'Keine Verbindung zum Auto.'),
        nicht_erlaubt: t('apk.recht_fehlt', 'Dafür braucht dieses Gerät das Recht „Apps installieren“. Das kann nur der Autobildschirm einschalten (Gekoppelte Geräte).')
    };
    var WARNUNG = {
        herkunft_unbekannt: t('apk.w_herkunft', 'Herkunft unbekannt: Panoptes kann nicht prüfen, wer die App gebaut hat. Installiere nur Apps aus einer Quelle, der du vertraust.'),
        rechte: t('apk.w_rechte', 'Die App fragt nach heiklen Rechten (unten aufgelistet).'),
        google_dienste: t('apk.w_google', 'Die App nennt Google-Dienste. Die hat das Auto nicht – Teile der App gehen dann vielleicht nicht.'),
        altes_android: t('apk.w_alt', 'Die App ist für ein sehr altes Android gebaut.'),
        gleiche_version: t('apk.w_gleich', 'Genau diese Version ist schon installiert.')
    };
    var ERGEBNIS = {
        installiert: t('apk.e_installiert', 'installiert'),
        abgebrochen: t('apk.e_abgebrochen', 'abgebrochen'),
        fehler: t('apk.e_fehler', 'nicht installiert (Fehler)'),
        unbelegt: t('apk.e_unbelegt', 'Android meldete Erfolg, aber die App ist nicht zu sehen')
    };
    function grund(d) { return GRUND[d && d.grund] || t('apk.g_sonst', 'Hat nicht geklappt ({g}).', { g: (d && d.grund) || '?' }); }

    var statusZeile = el('div', 'setting-desc');
    statusZeile.setAttribute('role', 'status');
    statusZeile.setAttribute('aria-live', 'polite');
    function status(text, art) {
        statusZeile.textContent = text || '';
        statusZeile.style.color = art === 'error' ? 'var(--status-error)' : art === 'success' ? 'var(--status-success)' : '';
    }

    var inhalt = el('div');
    var katalogBox = el('div');
    box.appendChild(inhalt);
    box.appendChild(statusZeile);
    box.appendChild(katalogBox);
    var abfrage = null;

    function auftragKarte(a, d) {
        var k = el('div', 'card');
        k.style.margin = '10px 0';
        k.style.padding = '12px';
        k.appendChild(el('div', 'card-title', a.paket));
        var v = a.versionName ? a.versionName + ' (' + a.versionCode + ')' : String(a.versionCode);
        k.appendChild(el('div', 'setting-desc', t('apk.version', 'Version {v} · {mb}', { v: v, mb: mb(a.groesse) })));
        if (a.update) k.appendChild(el('div', 'setting-desc', t('apk.update', 'Ersetzt die installierte Version {v} (gleiche Signatur).', { v: a.installiertVersion })));
        var z = el('div', 'setting-desc', t('apk.zertifikat', 'Signatur-Zertifikat (SHA-256): {z}', { z: (a.zertifikat || '').replace(/(.{8})/g, '$1 ').trim() }));
        z.style.wordBreak = 'break-all';
        k.appendChild(z);
        k.appendChild(el('div', 'setting-desc', t('apk.von_' + a.von, t('apk.von', 'Geschickt von: {w}', { w: a.von }))));
        if (a.katalog) k.appendChild(el('div', 'setting-desc', t('apk.im_katalog', 'Steht in der Panoptes-Liste unten. Prüfe trotzdem, dass die APK von der dort genannten Quelle kommt.')));
        (a.warnungen || []).forEach(function (w) {
            var x = el('div', 'setting-desc', '⚠ ' + (WARNUNG[w] || w));
            x.style.color = 'var(--status-warning, var(--status-error))';
            k.appendChild(x);
        });
        if (a.rechte && a.rechte.length) {
            k.appendChild(el('div', 'setting-desc', a.rechte.map(function (r) { return r.replace('android.permission.', ''); }).join(', ')));
        }
        var reihe = el('div');
        reihe.style.display = 'flex';
        reihe.style.gap = '8px';
        reihe.style.flexWrap = 'wrap';
        reihe.style.marginTop = '8px';
        if (d.amDisplay && a.zustand === 'wartet') {
            var inst = knopf(t('apk.installieren', 'Installieren'), true);
            if (!d.imStand) { inst.disabled = true; k.appendChild(el('div', 'setting-desc', GRUND.nicht_in_p)); }
            inst.addEventListener('click', function () {
                if (!window.confirm(t('apk.installieren_confirm', '{p} installieren? Danach fragt Android noch einmal – erst dort wird installiert.', { p: a.paket }))) return;
                inst.disabled = true;
                post('/api/apk/installieren', { id: a.id }).then(function (r) {
                    if (r.ok) {
                        status(t('apk.android_fragt', 'Android fragt jetzt am Bildschirm nach. Dort „Installieren“ tippen.'), 'success');
                        beobachten();
                    } else {
                        status(grund(r), 'error');
                    }
                    laden();
                });
            });
            reihe.appendChild(inst);
        } else if (a.zustand === 'laeuft') {
            reihe.appendChild(el('div', 'setting-desc', t('apk.laeuft', 'Installation läuft – Android fragt am Autobildschirm nach.')));
        } else {
            reihe.appendChild(el('div', 'setting-desc', t('apk.wartet', 'Wartet auf Bestätigung am Autobildschirm (höchstens 30 Minuten).')));
        }
        var weg = knopf(t('apk.verwerfen', 'Verwerfen'), false);
        weg.addEventListener('click', function () {
            weg.disabled = true;
            post('/api/apk/verwerfen', { id: a.id }).then(function (r) { if (!r.ok) status(grund(r), 'error'); laden(); });
        });
        reihe.appendChild(weg);
        k.appendChild(reihe);
        return k;
    }

    function beobachten() {
        if (abfrage) clearInterval(abfrage);
        var bis = Date.now() + 5 * 60 * 1000;
        abfrage = setInterval(function () { if (Date.now() > bis) { clearInterval(abfrage); abfrage = null; } laden(); }, 3000);
    }

    function hochladen(datei) {
        if (!datei) return;
        if (!/\.apk$/i.test(datei.name)) { status(t('apk.nur_apk', 'Bitte eine .apk-Datei wählen.'), 'error'); return; }
        status(t('apk.lade', 'Wird ins Auto geschickt … {p} %', { p: 0 }));
        post('/api/apk/start', { groesse: datei.size }).then(function (s) {
            if (!s.ok) { status(grund(s.status === 403 ? { grund: 'nicht_erlaubt' } : s), 'error'); return; }
            var teil = s.teilBytes || 2097152, nr = 0, anzahl = Math.ceil(datei.size / teil);
            function weiter() {
                if (nr >= anzahl) {
                    status(t('apk.pruefe', 'Wird geprüft …'));
                    post('/api/apk/fertig', { id: s.id }).then(function (f) {
                        if (f.ok) status(t('apk.angekommen', 'Angekommen. Installiert wird erst nach Bestätigung am Autobildschirm.'), 'success');
                        else status(grund(f), 'error');
                        laden();
                    });
                    return;
                }
                var r = new FileReader();
                r.onload = function () {
                    var b64 = String(r.result).split(',')[1] || '';
                    post('/api/apk/teil', { id: s.id, nr: nr, daten: b64 }).then(function (x) {
                        if (!x.ok) { status(grund(x), 'error'); post('/api/apk/abbrechen', { id: s.id }); return; }
                        nr++;
                        status(t('apk.lade', 'Wird ins Auto geschickt … {p} %', { p: Math.round(nr * 100 / anzahl) }));
                        weiter();
                    });
                };
                r.onerror = function () { status(t('apk.lesefehler', 'Datei ließ sich nicht lesen.'), 'error'); };
                r.readAsDataURL(datei.slice(nr * teil, Math.min(datei.size, (nr + 1) * teil)));
            }
            weiter();
        });
    }

    function zeichnen(d) {
        inhalt.innerHTML = '';
        if (d.status === 403 || d.grund === 'nicht_erlaubt') { inhalt.appendChild(el('p', 'setting-desc', GRUND.nicht_erlaubt)); return; }
        if (!d.ok) { inhalt.appendChild(el('p', 'setting-desc', grund(d))); return; }
        inhalt.appendChild(el('p', 'setting-desc', t('apk.lead', 'Eine App (APK) vom Handy oder Computer ins Auto schicken. Installiert wird nur, wenn du am Autobildschirm „Installieren“ tippst und Android danach noch einmal bestätigst. Panoptes, Launcher, BYD- und System-Apps werden nie ersetzt, Updates nur mit gleicher Signatur.')));
        if (d.amDisplay) {
            var sch = knopf(d.an ? t('apk.ausschalten', 'Apps installieren ausschalten') : t('apk.einschalten', 'Apps installieren einschalten'), !d.an);
            sch.addEventListener('click', function () {
                if (!d.an && !window.confirm(t('apk.einschalten_confirm', 'Dann können Geräte mit dem Recht „Apps installieren“ APKs ins Auto schicken. Installiert wird trotzdem nur nach deiner Bestätigung hier und im Android-Installer. Fremde Apps können Daten lesen oder das System stören – installiere nur, was du kennst. Einschalten?'))) return;
                sch.disabled = true;
                post('/api/apk/schalter', { an: !d.an }).then(function (r) { if (!r.ok) status(grund(r), 'error'); laden(); });
            });
            inhalt.appendChild(sch);
        }
        if (!d.an) {
            inhalt.appendChild(el('p', 'setting-desc', d.amDisplay ? t('apk.aus_display', 'Ausgeschaltet (Standard).') : GRUND.aus));
        } else {
            var wahl = document.createElement('input');
            wahl.type = 'file';
            wahl.accept = '.apk,application/vnd.android.package-archive';
            wahl.style.display = 'none';
            wahl.addEventListener('change', function () { hochladen(wahl.files && wahl.files[0]); wahl.value = ''; });
            var hoch = knopf(t('apk.waehlen', 'APK wählen und ins Auto schicken'), false);
            hoch.style.marginLeft = d.amDisplay ? '8px' : '';
            hoch.addEventListener('click', function () { wahl.click(); });
            inhalt.appendChild(hoch);
            inhalt.appendChild(wahl);
            inhalt.appendChild(el('p', 'setting-desc', t('apk.grenzen', 'Eine einzelne APK, höchstens 150 MB, Signatur v2 oder v3. Höchstens drei warten gleichzeitig, jede 30 Minuten.')));
        }
        (d.auftraege || []).forEach(function (a) { inhalt.appendChild(auftragKarte(a, d)); });
        if (d.letzte && d.letzte.length) {
            inhalt.appendChild(el('div', 'card-title', t('apk.letzte', 'Zuletzt')));
            d.letzte.forEach(function (l) {
                inhalt.appendChild(el('div', 'setting-desc', l.paket + ' ' + (l.versionName || '') + ': ' + (ERGEBNIS[l.ergebnis] || l.ergebnis)));
            });
        }
    }

    function katalog() {
        holeJson('/api/apk/katalog').then(function (d) {
            katalogBox.innerHTML = '';
            if (!d.ok) return;
            katalogBox.appendChild(el('div', 'card-title', t('apk.katalog_titel', 'Empfohlene Apps (Links zu den offiziellen Seiten)')));
            katalogBox.appendChild(el('p', 'setting-desc', t('apk.katalog_lead', 'Panoptes lädt hier nichts selbst herunter und bietet keine fremden APKs an. Lade die APK am Handy von der verlinkten Seite und schick sie dann oben ins Auto. Alle Apps der Liste laufen ohne Google-Dienste.')));
            katalogBox.appendChild(el('p', 'setting-desc', t('apk.google_hinweis', 'Das Auto hat keine Google-Dienste. Apps aus Google Play, die Google-Anmeldung, Google-Karten oder Push brauchen, laufen dort meist nicht oder nur teilweise. Panoptes holt nichts aus Google Play.')));
            (d.apps || []).forEach(function (a) {
                var z = el('div', 'setting-desc');
                z.style.margin = '8px 0';
                var n = el('strong', null, a.name);
                z.appendChild(n);
                z.appendChild(document.createTextNode(' – ' + t('apk.katalog_' + a.id, a.paket)
                    + (a.nurImStand ? ' ' + t('apk.nur_im_stand', '(Video: nur wenn das Auto steht)') : '')));
                [['fdroid', 'F-Droid'], ['hersteller', t('apk.hersteller', 'Herstellerseite')]].forEach(function (q) {
                    if (!a[q[0]]) return;
                    z.appendChild(document.createTextNode(' · '));
                    var l = el('a', null, q[1]);
                    l.href = a[q[0]];
                    l.target = '_blank';
                    l.rel = 'noopener noreferrer';
                    z.appendChild(l);
                });
                katalogBox.appendChild(z);
            });
        });
    }

    function laden() { holeJson('/api/apk').then(zeichnen); }
    laden();
    katalog();
})();
